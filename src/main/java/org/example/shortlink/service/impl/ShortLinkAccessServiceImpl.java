package org.example.shortlink.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.common.exception.BizException;
import org.example.shortlink.common.result.ResultCode;
import org.example.shortlink.domain.entity.ShortLinkDO;
import org.example.shortlink.domain.message.ShortLinkAccessMessage;
import org.example.shortlink.mapper.ShortLinkMapper;
import org.example.shortlink.mq.ShortLinkAccessProducer;
import org.example.shortlink.service.ShortLinkAccessService;
import org.example.shortlink.support.BloomFilterManager;
import org.example.shortlink.uitl.Base62Util;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 短链接访问跳转实现。
 *
 * <p><b>执行流程</b>：</p>
 * <ol>
 *   <li>布隆过滤器判空：不存在直接抛 NOT_FOUND；</li>
 *   <li>查 Redis 缓存：
 *     <ul>
 *       <li>命中有效 URL → 投递 MQ，返回 URL；</li>
 *       <li>命中空值/过期标记 → 抛对应业务异常；</li>
 *       <li>未命中 → 走步骤 3；</li>
 *     </ul>
 *   </li>
 *   <li>加分布式锁（按短码）防击穿 → 双重检查缓存 → 查 MySQL；</li>
 *   <li>DB 存在且有效 → 回填缓存 → 投递 MQ → 返回 URL；</li>
 *   <li>DB 不存在/过期/禁用 → 写空值/过期标记 → 抛对应业务异常。</li>
 * </ol>
 *
 * <p><b>为什么缓存未命中要加锁？</b></p>
 * <p>热点短链接缓存失效瞬间，大量并发请求会同时打到 DB（缓存击穿）。
 * 加锁后只有一个线程查 DB 并回填缓存，其他线程阻塞等待锁释放后再次读缓存。</p>
 */
@Slf4j
@Service
public class ShortLinkAccessServiceImpl implements ShortLinkAccessService {

    // ==================== 依赖 ====================
    private final ShortLinkMapper shortLinkMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final BloomFilterManager bloomFilterManager;
    private final ShortLinkAccessProducer accessProducer;


    public ShortLinkAccessServiceImpl(ShortLinkMapper shortLinkMapper,
                                      StringRedisTemplate stringRedisTemplate,
                                      RedissonClient redissonClient,
                                      BloomFilterManager bloomFilterManager,
                                      ShortLinkAccessProducer accessProducer
                                      ) {
        this.shortLinkMapper = shortLinkMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;
        this.bloomFilterManager = bloomFilterManager;
        this.accessProducer = accessProducer;

    }

    // ==================== 配置 ====================
    @Value("${short-link.cache.ttl-seconds:3600}")
    private long cacheTtlSeconds;

    @Value("${short-link.cache.null-ttl-seconds:60}")
    private long nullCacheTtlSeconds;

    @Value("${short-link.lock.wait-time-ms:3000}")
    private long lockWaitTimeMs;

    @Value("${short-link.lock.lease-time-ms:10000}")
    private long lockLeaseTimeMs;

    // ==================== 主流程 ====================

    @Override
    public String access(String shortCode, HttpServletRequest request) {
        // ---------- 0. 短码合法性前置校验 ----------
        // 虽然 Controller 用了正则约束路径，这里再做一次防御性编程，
        // 避免其他内部调用绕过正则
        if (!Base62Util.isValid(shortCode)) {
            log.warn("非法短码格式 | shortCode={}", shortCode);
            throw new BizException(ResultCode.NOT_FOUND, "链接不存在");
        }

        // ---------- 1. 布隆过滤器判空 ----------
        if (!bloomFilterManager.mightContain(shortCode)) {
            log.debug("布隆过滤器判定不存在 | shortCode={}", shortCode);
            throw new BizException(ResultCode.NOT_FOUND, "链接不存在");
        }

        String cacheKey = RedisKeyConstant.SHORT_LINK_MAP_PREFIX + shortCode;

        // ---------- 2. 查缓存 ----------
        String cached = stringRedisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            // 2.1 命中空值/过期标记
            if (RedisKeyConstant.CACHE_NULL_MARKER.equals(cached)) {
                log.debug("命中空值缓存 | shortCode={}", shortCode);
                throw new BizException(ResultCode.NOT_FOUND, "链接不存在");
            }
            if (RedisKeyConstant.CACHE_EXPIRED_MARKER.equals(cached)) {
                log.debug("命中过期缓存 | shortCode={}", shortCode);
                throw new BizException(ResultCode.URL_EXPIRED, "链接已失效");
            }

            // 2.2 命中有效 URL，投递 MQ 后直接返回
            log.debug("命中缓存 | shortCode={}", shortCode);
            asyncReportAccess(shortCode, cached, request);
            return cached;
        }

        // ---------- 3. 缓存未命中：加锁防击穿 ----------
        return loadFromDbWithLock(shortCode, cacheKey, request);
    }

    // ==================== 缓存回源 ====================

    /**
     * 加分布式锁后回源 DB，防止缓存击穿。
     */
    private String loadFromDbWithLock(String shortCode, String cacheKey, HttpServletRequest request) {
        String lockKey = RedisKeyConstant.ACCESS_LOCK_PREFIX + shortCode;
        RLock lock = redissonClient.getLock(lockKey);

        boolean locked = false;
        try {
            locked = lock.tryLock(lockWaitTimeMs, lockLeaseTimeMs, TimeUnit.MILLISECONDS);

            if (!locked) {
                // 拿不到锁：说明另一个线程正在回源，稍等后重试读一次缓存（此时对方大概率已写入）
                log.warn("获取访问锁失败，尝试读取缓存 | shortCode={}", shortCode);
                return readCacheAfterLockFail(shortCode, cacheKey, request);
            }

            // ---------- 3.1 双重检查：拿锁期间可能已被其他线程回填 ----------
            String recheck = stringRedisTemplate.opsForValue().get(cacheKey);
            if (recheck != null && !RedisKeyConstant.CACHE_NULL_MARKER.equals(recheck)
                    && !RedisKeyConstant.CACHE_EXPIRED_MARKER.equals(recheck)) {
                log.debug("双重检查命中缓存 | shortCode={}", shortCode);
                asyncReportAccess(shortCode, recheck, request);
                return recheck;
            }

            // ---------- 3.2 查询 MySQL ----------
            ShortLinkDO entity = shortLinkMapper.selectOne(
                    new LambdaQueryWrapper<ShortLinkDO>()
                            .eq(ShortLinkDO::getShortCode, shortCode)
                            .last("LIMIT 1")
            );

            // 3.3 DB 不存在（或已被软删除）
            if (entity == null) {
                log.info("短码在 DB 中不存在 | shortCode={}", shortCode);
                writeMarker(cacheKey, RedisKeyConstant.CACHE_NULL_MARKER);
                throw new BizException(ResultCode.NOT_FOUND, "链接不存在");
            }

            // 3.4 状态被禁用
            if (entity.getStatus() == null || entity.getStatus() != 1) {
                log.info("短链已被禁用 | shortCode={}", shortCode);
                writeMarker(cacheKey, RedisKeyConstant.CACHE_NULL_MARKER);
                throw new BizException(ResultCode.URL_DISABLED, "链接已被禁用");
            }

            // 3.5 过期判断
            if (isExpired(entity)) {
                log.info("短链已过期 | shortCode={} | expireTime={}", shortCode, entity.getExpireTime());
                writeMarker(cacheKey, RedisKeyConstant.CACHE_EXPIRED_MARKER);
                throw new BizException(ResultCode.URL_EXPIRED, "链接已失效");
            }

            // ---------- 3.6 回填缓存 ----------
            writeCache(cacheKey, entity);

            // ---------- 3.7 投递 MQ 访问消息 ----------
            asyncReportAccess(shortCode, entity.getOriginalUrl(), request);

            log.info("回源 DB 命中 | shortCode={}", shortCode);
            return entity.getOriginalUrl();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("获取访问锁被中断 | shortCode={}", shortCode, e);
            throw new BizException(ResultCode.SYSTEM_ERROR);
        } finally {
            // 只释放当前线程持有的锁
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 拿锁失败时的兜底逻辑：短暂等待后重读缓存。
     *
     * <p>如果其他线程已经回填成功则命中；否则返回 429 让客户端稍后重试，
     * 而不是直接回源 DB（保护 DB 不被击穿）。</p>
     */
    private String readCacheAfterLockFail(String shortCode, String cacheKey, HttpServletRequest request) {
        try {
            // 等待 100ms 再读一次缓存，给持锁线程回填的时间
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        String cached = stringRedisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            if (RedisKeyConstant.CACHE_NULL_MARKER.equals(cached)) {
                throw new BizException(ResultCode.NOT_FOUND, "链接不存在");
            }
            if (RedisKeyConstant.CACHE_EXPIRED_MARKER.equals(cached)) {
                throw new BizException(ResultCode.URL_EXPIRED, "链接已失效");
            }
            asyncReportAccess(shortCode, cached, request);
            return cached;
        }

        // 依然为空：拒绝本次请求，避免并发打垮 DB
        log.warn("拿锁失败且缓存未回填，返回系统繁忙 | shortCode={}", shortCode);
        throw new BizException(ResultCode.LOCK_FAILED, "系统繁忙，请稍后重试");
    }

    // ==================== 辅助方法 ====================

    /**
     * 判断实体是否已过期。
     */
    private boolean isExpired(ShortLinkDO entity) {
        return entity.getExpireTime() != null
                && entity.getExpireTime().isBefore(LocalDateTime.now());
    }

    /**
     * 写入空值/过期标记缓存。
     *
     * <p>TTL 使用较短的 {@code null-ttl-seconds}（默认 60s）：
     * 保证数据恢复（如运营误操作删除后恢复）时能较快对外生效。</p>
     */
    private void writeMarker(String cacheKey, String marker) {
        try {
            stringRedisTemplate.opsForValue().set(
                    cacheKey, marker, nullCacheTtlSeconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            // 缓存写失败不影响错误响应
            log.error("写入标记缓存失败 | cacheKey={} | marker={}", cacheKey, marker, e);
        }
    }

    /**
     * 回填正常 URL 缓存。
     *
     * <p><b>TTL 计算：</b></p>
     * <ul>
     *   <li>永久有效链接：基础 TTL + [0, 300) 秒随机偏移（防雪崩）；</li>
     *   <li>剩余时间 &lt; 基础 TTL：以剩余时间为准（不叠加偏移，避免超过链接有效期）；</li>
     *   <li>剩余时间 &gt; 基础 TTL：基础 TTL + 随机偏移。</li>
     * </ul>
     */
    private void writeCache(String cacheKey, ShortLinkDO entity) {
        long finalTtl;
        if (entity.getExpireTime() == null) {
            finalTtl = cacheTtlSeconds + randomOffsetSeconds();
        } else {
            long remainSeconds = Duration.between(LocalDateTime.now(), entity.getExpireTime()).getSeconds();
            if (remainSeconds <= 0) {
                // 理论上不会走到这里（前面已判过期），防御性处理
                return;
            }
            finalTtl = Math.min(remainSeconds, cacheTtlSeconds + randomOffsetSeconds());
        }

        try {
            stringRedisTemplate.opsForValue().set(
                    cacheKey, entity.getOriginalUrl(), finalTtl, TimeUnit.SECONDS);
        } catch (Exception e) {
            // 缓存写失败不影响本次跳转
            log.error("回填短链缓存失败 | cacheKey={}", cacheKey, e);
        }
    }

    /** 生成 [0, 300) 秒的随机偏移 */
    private long randomOffsetSeconds() {
        return ThreadLocalRandom.current().nextLong(RedisKeyConstant.CACHE_TTL_RANDOM_BOUND_SECONDS);
    }

    /**
     * 组装并异步投递访问事件。
     *
     * <p>这里不抛异常，MQ 失败不影响跳转。</p>
     */
    private void asyncReportAccess(String shortCode, String originalUrl, HttpServletRequest request) {
        try {
            // 1. 写入待同步集合（供 StatisticsSyncTask 扫描）
            stringRedisTemplate.opsForSet().add(RedisKeyConstant.PENDING_STAT_CODES, shortCode);
            // 2. 投递 MQ
            ShortLinkAccessMessage message = ShortLinkAccessMessage.builder()
                    .shortCode(shortCode)
                    .originalUrl(originalUrl)
                    .clientIp(resolveClientIp(request))
                    .userAgent(truncate(request.getHeader("User-Agent"), 512))
                    .referer(truncate(request.getHeader("Referer"), 512))
                    .accessTime(System.currentTimeMillis())
                    .build();
            accessProducer.sendAccessAsync(message);
        } catch (Exception e) {
            // 组装消息本身也兜底，绝不影响跳转
            log.error("组装访问消息失败 | shortCode={}", shortCode, e);
        }
    }

    /** 从请求头解析真实客户端 IP */
    private String resolveClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (isBlankOrUnknown(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (isBlankOrUnknown(ip)) {
            ip = request.getRemoteAddr();
        }
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }

    private boolean isBlankOrUnknown(String s) {
        return s == null || s.isEmpty() || "unknown".equalsIgnoreCase(s);
    }

    /** 字符串截断 */
    private String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
