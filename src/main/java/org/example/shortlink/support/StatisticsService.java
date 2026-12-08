package org.example.shortlink.support;

import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.domain.message.ShortLinkAccessMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.TimeUnit;

/**
 * PV/UV访问统计服务（基于Redis）
 * PV：总访问次数，使用String+INCR自增，内存占用很小。
 * UV：独立访客数量，采用Bitmap位图实现，而不是Set集合。
 *
 * 选择Bitmap原因：
 * 单日UV100万场景下，Set存储IP字符串约20MB；Bitmap仅需2MB，内存节约90%。
 * SETBIT为O(1)操作，性能更稳定。
 *
 * Bitmap下标设计：
 * IPv4原生32位，直接使用会占用512MB内存过大。
 * 方案：IP哈希后对2^24取模，压缩到1677万位，固定占用约2MB。
 * 代价是极低概率IP哈希碰撞，UV统计允许少量误差。
 */


@Slf4j
@Component
public class StatisticsService {

    private final StringRedisTemplate stringRedisTemplate;

    /** 日期格式器，线程安全 */
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern(RedisKeyConstant.DATE_PATTERN);

    public StatisticsService(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /*
      统计一次访问：PV +1，UV 记录访客 IP。

      @param message 访问事件消息
     */
    public void recordAccess(ShortLinkAccessMessage message) {
        String date = resolveDate(message.getAccessTime());
        String shortCode = message.getShortCode();
        String clientIp = message.getClientIp();

        // ---------- PV 统计 ----------
        recordPv(shortCode, date);

        // ---------- UV 统计 ----------
        if (clientIp != null && !clientIp.isEmpty()) {
            recordUv(shortCode, date, clientIp);
            recordUvGlobal(date, clientIp);
        }
    }

    /**
     * PV 统计：对 key 执行 INCR。
     *
     * <p>首次 INCR 时 Key 从 0 → 1，同时给 Key 设置 TTL 避免永久堆积。
     * 但每次 INCR 都刷新 TTL 会有性能损耗，且会把 TTL 越推越远，
     * 所以只在<b>首次创建 Key</b> 时设置 TTL（用 INCR 返回值判断）。</p>
     */
    private void recordPv(String shortCode, String date) {
        String key = RedisKeyConstant.PV_PREFIX + shortCode + ":" + date;
        try {
            Long count = stringRedisTemplate.opsForValue().increment(key);
            // count == 1 说明是今天第一次访问，此时设置 TTL
            if (count != null && count == 1L) {
                stringRedisTemplate.expire(key, RedisKeyConstant.STATISTICS_TTL_SECONDS, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            // 统计失败不影响主流程；消费端会重试
            log.error("PV 统计失败 | shortCode={} | date={}", shortCode, date, e);
            throw e;  // 抛出异常让 RocketMQ 重试
        }
    }

    /**
     * UV 统计：对 Bitmap 执行 SETBIT。
     *
     * <p>位偏移 = IP 哈希 % 2^24，保证落在 [0, 2^24) 范围内。</p>
     *
     * <p><b>SETBIT 的返回值</b>：返回该位<b>修改前</b>的值。
     * 返回 0 表示该位置原本是 0（本次是首次访问），
     * 返回 1 表示该位置原本是 1（重复访客，UV 不变）。
     * 这个返回值可以用于精确统计新增 UV 数，但这里不涉及。</p>
     */
    private void recordUv(String shortCode, String date, String clientIp) {
        String key = RedisKeyConstant.UV_PREFIX + shortCode + ":" + date;
        long offset = ipToOffset(clientIp);
        try {
            stringRedisTemplate.opsForValue().setBit(key, offset, true);
            // 只在首次访问时设置 TTL，避免每次都调用 EXPIRE
            Long ttl = stringRedisTemplate.getExpire(key);
            if (ttl != null && ttl < 0) {
                stringRedisTemplate.expire(key, RedisKeyConstant.STATISTICS_TTL_SECONDS, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.error("UV 统计失败 | shortCode={} | date={} | ip={}", shortCode, date, clientIp, e);
            throw e;
        }
    }

    /**
     * 全局 UV 统计：所有短链合并到一个 Bitmap，用于统计日活用户数。
     */
    private void recordUvGlobal(String date, String clientIp) {
        String key = RedisKeyConstant.UV_GLOBAL_PREFIX + date;
        long offset = ipToOffset(clientIp);
        try {
            stringRedisTemplate.opsForValue().setBit(key, offset, true);
            Long ttl = stringRedisTemplate.getExpire(key);
            if (ttl != null && ttl < 0) {
                stringRedisTemplate.expire(key, RedisKeyConstant.STATISTICS_TTL_SECONDS, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.error("全局 UV 统计失败 | date={} | ip={}", date, clientIp, e);
            throw e;
        }
    }

    // ==================== 查询方法 ====================

    /**
     * 查询指定短链指定日期的 PV。
     */
    public long getPv(String shortCode, String date) {
        String key = RedisKeyConstant.PV_PREFIX + shortCode + ":" + date;
        String value = stringRedisTemplate.opsForValue().get(key);
        return value == null ? 0L : Long.parseLong(value);
    }

    /**
     * 查询指定短链指定日期的 UV。
     *
     * <p>用 {@code BITCOUNT} 统计 Bitmap 中值为 1 的位数。</p>
     */
    public long getUv(String shortCode, String date) {
        String key = RedisKeyConstant.UV_PREFIX + shortCode + ":" + date;
        Long count = stringRedisTemplate.execute(
                (org.springframework.data.redis.core.RedisCallback<Long>) connection ->
                        connection.bitCount(key.getBytes())
        );
        return count == null ? 0L : count;
    }

    // ==================== 辅助方法 ====================

    /**
     * 根据消息中的访问时间戳计算日期字符串。
     *
     * <p>用消息内的时间而不是消费时刻的 {@code now()}，
     * 避免消费延迟导致数据落到错误日期。例如 23:59:59 的访问，
     * 消费时已是次日 00:00:01，应按访问时刻归到前一天。</p>
     */
    private String resolveDate(Long accessTime) {
        if (accessTime == null) {
            return LocalDate.now().format(DATE_FMT);
        }
        return Instant.ofEpochMilli(accessTime)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .format(DATE_FMT);
    }

    /**
     * 将 IP 字符串映射到 Bitmap 位偏移。
     *
     * <p>算法：先计算 IP 字符串的 32 位哈希，再对 UV_BITMAP_SIZE 取模。</p>
     *
     * <p>使用 {@code hashCode()} 而不是将 IPv4 直接解析为整数，
     * 是为了兼容 IPv6 等任意格式的 IP 字符串。</p>
     */
    private long ipToOffset(String ip) {
        int hash = ip.hashCode();
        // 转为非负长整数后取模，避免负数偏移
        long nonNegative = hash & 0xFFFFFFFFL;
        return nonNegative % RedisKeyConstant.UV_BITMAP_SIZE;
    }
}
