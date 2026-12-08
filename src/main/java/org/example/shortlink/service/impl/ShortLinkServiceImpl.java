package org.example.shortlink.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.common.exception.BizException;
import org.example.shortlink.common.result.ResultCode;
import org.example.shortlink.domai.dto.ShortLinkCreateRequest;
import org.example.shortlink.domai.dto.ShortLinkCreateResponse;
import org.example.shortlink.domain.entity.ShortLinkDO;
import org.example.shortlink.mapper.ShortLinkMapper;
import org.example.shortlink.service.ShortLinkService;
import org.example.shortlink.support.BloomFilterManager;
import org.example.shortlink.support.SlidingWindowRateLimiter;
import org.example.shortlink.uitl.Base62Util;
import org.example.shortlink.uitl.SnowflakeIdGenerator;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 创建短链接的核心实现。
 *
 * <p>执行流程：</p>
 * <ol>
 *   <li>滑动窗口限流（按 IP）</li>
 *   <li>Redisson 分布式锁（按 URL，防止并发重复创建）</li>
 *   <li>雪花算法生成 ID，Base62 编码为短码</li>
 *   <li>事务内写入 MySQL</li>
 *   <li>事务提交后写 Redis 缓存（TTL + 随机偏移防雪崩）</li>
 *   <li>将短码加入布隆过滤器</li>
 * </ol>
 */
@Slf4j
@Service
public class ShortLinkServiceImpl implements ShortLinkService {

    // ==================== 依赖 ====================
    private final ShortLinkMapper shortLinkMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final SlidingWindowRateLimiter rateLimiter;
    private final BloomFilterManager bloomFilterManager;
    private final TransactionTemplate transactionTemplate;

    /** 雪花 ID 生成器单例（上一轮已实现的工具类） */
    private final SnowflakeIdGenerator idGenerator = SnowflakeIdGenerator.getInstance();

    // ==================== 配置 ====================
    @Value("${short-link.domain:http://localhost:8080}")
    private String domain;

    @Value("${short-link.default-expire-days:30}")
    private int defaultExpireDays;//默认过期天数。

    @Value("${short-link.cache.ttl-seconds:3600}")
    private long cacheTtlSeconds;//缓存基础 TTL。

    @Value("${short-link.rate-limit.create-per-minute:30}")
    private int createRateLimitPerMinute;//每分钟创建次数限制。

    @Value("${short-link.lock.wait-time-ms:3000}")
    private long lockWaitTimeMs;//获取锁最大等待时间。

    @Value("${short-link.lock.lease-time-ms:10000}")
    private long lockLeaseTimeMs;//锁租约时间，超时自动释放。

    /** 显式构造器：手动 new TransactionTemplate 避免依赖自动配置 */
    public ShortLinkServiceImpl(ShortLinkMapper shortLinkMapper,
                                StringRedisTemplate stringRedisTemplate,
                                RedissonClient redissonClient,
                                SlidingWindowRateLimiter rateLimiter,
                                BloomFilterManager bloomFilterManager,
                                PlatformTransactionManager txManager) {
        this.shortLinkMapper = shortLinkMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;
        this.rateLimiter = rateLimiter;
        this.bloomFilterManager = bloomFilterManager;
        this.transactionTemplate = new TransactionTemplate(txManager);
    }

    // ==================== 主流程 ====================


    public ShortLinkCreateResponse create(ShortLinkCreateRequest request, String clientIp) {
        LocalDateTime now = LocalDateTime.now();
        // ---------- 1. 滑动窗口限流 ----------
        String rateLimitKey = RedisKeyConstant.RATE_LIMIT_CREATE_PREFIX + clientIp;
        boolean allowed = rateLimiter.tryAcquire(rateLimitKey, createRateLimitPerMinute, 60_000L);
        if (!allowed) {
            throw new BizException(ResultCode.RATE_LIMIT);
        }

        LambdaQueryWrapper<ShortLinkDO> preWrapper = Wrappers.lambdaQuery();
        preWrapper.eq(ShortLinkDO::getOriginalUrl, request.getOriginalUrl())
                .and(w -> w.isNull(ShortLinkDO::getExpireTime).or().gt(ShortLinkDO::getExpireTime, now))
                .last("LIMIT 1");
        ShortLinkDO preExist = shortLinkMapper.selectOne(preWrapper);
        if (preExist!=null){
            return buildResponse(preExist);
        }

        // ---------- 2. 分布式锁（按 URL 加锁） ----------
        String lockKey = RedisKeyConstant.CREATE_LOCK_PREFIX + md5Hex(request.getOriginalUrl());
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        try {
            locked = lock.tryLock(lockWaitTimeMs, lockLeaseTimeMs, TimeUnit.MILLISECONDS);
            if (!locked) {
                log.warn("获取分布式锁失败 | lockKey={}", lockKey);
                throw new BizException(ResultCode.LOCK_FAILED);
            }
            LambdaQueryWrapper<ShortLinkDO> realWrapper = Wrappers.lambdaQuery();
            realWrapper.eq(ShortLinkDO::getOriginalUrl, request.getOriginalUrl())
                    .and(w -> w.isNull(ShortLinkDO::getExpireTime).or().gt(ShortLinkDO::getExpireTime, now))
                    .last("LIMIT 1");
            ShortLinkDO realExist = shortLinkMapper.selectOne(preWrapper);
            if (realExist!=null){
                return buildResponse(realExist);
            }

            // ---------- 3~7. 核心创建逻辑 ----------
            return doCreate(request);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ResultCode.SYSTEM_ERROR, "获取锁被中断");
        } finally {
            // 只释放当前线程持有的锁，避免误释放
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    // ==================== 核心逻辑 ====================

    /**
     * 在持锁上下文内执行创建流程。
     */
    private ShortLinkCreateResponse doCreate(ShortLinkCreateRequest request) {
        // ---------- 3. 生成短码 ----------
        long id = idGenerator.nextId();
        String shortCode = Base62Util.encode(id);

        // ---------- 4. 计算过期时间 ----------
        LocalDateTime expireTime = resolveExpireTime(request.getExpireTime());

        // ---------- 5. 事务内写 MySQL ----------
        ShortLinkDO entity = buildEntity(shortCode, request.getOriginalUrl(), expireTime);
        ShortLinkDO saved = transactionTemplate.execute(status -> {
            int rows = shortLinkMapper.insert(entity);
            if (rows != 1) {
                // 触发事务回滚
                throw new BizException(ResultCode.CREATE_FAILED);
            }
            return entity;
        });
        if (saved == null) {
            // 理论上不会发生，TransactionTemplate 已包含异常传播逻辑
            throw new BizException(ResultCode.CREATE_FAILED);
        }

        // ---------- 6. 事务已提交，写 Redis 缓存 ----------
        try {
            writeCache(saved);
        } catch (Exception e) {
            // 缓存写失败不回滚：DB 是权威数据源，后续访问会回源 DB 并重建缓存
            log.error("写入短链缓存失败 | shortCode={}", saved.getShortCode(), e);
        }

        // ---------- 7. 加入布隆过滤器 ----------
        try {
            bloomFilterManager.add(saved.getShortCode());
        } catch (Exception e) {
            // 布隆过滤器失败仅影响后续防护能力，不影响本次创建结果
            log.error("加入布隆过滤器失败 | shortCode={}", saved.getShortCode(), e);
        }

        log.info("创建短链接成功 | shortCode={} | originalUrl={} | expireTime={}",
                saved.getShortCode(), saved.getOriginalUrl(), saved.getExpireTime());

        return buildResponse(saved);
    }

    // ==================== 辅助方法 ====================

    /**
     * 计算最终过期时间。
     * <p>入参为 null 时按默认天数计算；默认天数 &lt;= 0 视为永久有效。</p>
     */
    private LocalDateTime resolveExpireTime(LocalDateTime requested) {
        if (requested != null) {
            return requested;
        }
        if (defaultExpireDays <= 0) {
            return null;
        }
        return LocalDateTime.now().plusDays(defaultExpireDays);
    }

    /** 构建待入库实体 */
    private ShortLinkDO buildEntity(String shortCode, String originalUrl, LocalDateTime expireTime) {
        ShortLinkDO entity = new ShortLinkDO();
        entity.setShortCode(shortCode);
        entity.setOriginalUrl(originalUrl);
        entity.setExpireTime(expireTime);
        entity.setStatus(1);
        return entity;
    }

    /**
     * 写入 Redis 缓存。
     *
     * <p><b>TTL 计算逻辑：</b></p>
     * <ul>
     *   <li>链接永久有效：TTL = 配置的 cacheTtlSeconds + 随机偏移</li>
     *   <li>链接有剩余时间且 &lt; cacheTtlSeconds：TTL = 剩余秒数（不加偏移，避免超过链接有效期）</li>
     *   <li>链接有剩余时间且 &gt; cacheTtlSeconds：TTL = cacheTtlSeconds + 随机偏移</li>
     * </ul>
     *
     * <p><b>随机偏移防雪崩：</b>同一批创建的 Key 若 TTL 完全相同，会在同一时刻集中失效，
     * 大量请求同时回源 DB 造成雪崩。加入 [0, 300) 秒的随机值可将失效时间打散。</p>
     */
    private void writeCache(ShortLinkDO entity) {
        String cacheKey = RedisKeyConstant.SHORT_LINK_MAP_PREFIX + entity.getShortCode();

        long finalTtl;
        if (entity.getExpireTime() == null) {
            // 永久链接：基础 TTL + 随机偏移
            finalTtl = cacheTtlSeconds + randomOffsetSeconds();
        } else {
            long remainSeconds = java.time.Duration.between(
                    LocalDateTime.now(), entity.getExpireTime()).getSeconds();
            if (remainSeconds <= 0) {
                // 已过期不写缓存
                return;
            }
            if (remainSeconds <= cacheTtlSeconds) {
                // 链接有效期短于缓存 TTL：以链接剩余时间为准，不加偏移
                finalTtl = remainSeconds;
            } else {
                finalTtl = cacheTtlSeconds + randomOffsetSeconds();
            }
        }

        stringRedisTemplate.opsForValue().set(
                cacheKey,
                entity.getOriginalUrl(),
                finalTtl,
                TimeUnit.SECONDS
        );
    }

    /** 生成 [0, 300) 秒的随机偏移，用于打散缓存失效时间 */
    private long randomOffsetSeconds() {
        return ThreadLocalRandom.current().nextLong(RedisKeyConstant.CACHE_TTL_RANDOM_BOUND_SECONDS);
    }

    /** 构建响应体 */
    private ShortLinkCreateResponse buildResponse(ShortLinkDO entity) {
        return ShortLinkCreateResponse.builder()
                .shortCode(entity.getShortCode())
                .shortUrl(buildShortUrl(entity.getShortCode()))
                .originalUrl(entity.getOriginalUrl())
                .expireTime(entity.getExpireTime())
                .build();
    }

    /** 拼接完整短链接 URL */
    private String buildShortUrl(String shortCode) {
        String base = domain.endsWith("/") ? domain.substring(0, domain.length() - 1) : domain;
        return base + "/" + shortCode;
    }

    /**
     * 计算 MD5 十六进制摘要。
     * <p>使用 JDK 17+ 的 {@link HexFormat} 简化字节到十六进制的转换。</p>
     */
    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // JDK 保证 MD5 一定存在，此异常仅作为防御性编程
            throw new IllegalStateException("MD5 算法不可用", e);
        }
    }
}