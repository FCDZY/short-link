package org.example.shortlink.support;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.UUID;

/**
 * 基于 Redis ZSet + Lua 的滑动窗口限流器。
 *
 * <p>算法说明：</p>
 * <ol>
 *   <li>以「限流 Key」为 ZSet Key，score 为请求时间戳，member 为请求唯一标识；</li>
 *   <li>每次请求先移除 score 在窗口之外的记录；</li>
 *   <li>统计 ZSet 内元素数量即为窗口内请求数；</li>
 *   <li>未超阈值则写入当前请求并返回 1，超阈值返回 0。</li>
 * </ol>
 *
 * <p>Lua 脚本在 Redis 单线程模型中执行，天然具备原子性，避免「查询 + 写入」的竞态。</p>
 *
 * <p>相比 Redisson 的 {@code RRateLimiter}（令牌桶），滑动窗口对边界请求的判定更精确。</p>
 */
@Slf4j
@Component
public class SlidingWindowRateLimiter {

    /**
     * 滑动窗口 Lua 脚本。
     *
     * <p>KEYS[1] = 限流 Key；<br>
     * ARGV[1] = 当前时间戳（ms）；<br>
     * ARGV[2] = 窗口大小（ms）；<br>
     * ARGV[3] = 限流阈值；<br>
     * ARGV[4] = 本次请求的唯一标识。</p>
     */
    private static final String LUA_SCRIPT = """
            local key    = KEYS[1]
            local now    = tonumber(ARGV[1])
            local window = tonumber(ARGV[2])
            local limit  = tonumber(ARGV[3])
            local member = ARGV[4]

            -- 1. 移除窗口外的历史请求
            redis.call('ZREMRANGEBYSCORE', key, 0, now - window)

            -- 2. 统计当前窗口内的请求数
            local count = redis.call('ZCARD', key)

            if count < limit then
                -- 3. 未超阈值，记录本次请求并刷新 Key 过期时间
                redis.call('ZADD', key, now, member)
                redis.call('PEXPIRE', key, window)
                return 1
            end
            return 0
            """;

    @Resource
    private RedissonClient redissonClient;

    /**
     * 尝试获取一次请求许可。
     *
     * @param key      限流 Key（建议按业务 + 客户端标识构建）
     * @param limit    窗口内允许的最大请求数
     * @param windowMs 窗口大小（毫秒）
     * @return true 表示放行，false 表示触发限流
     */
    public boolean tryAcquire(String key, int limit, long windowMs) {
        long now = System.currentTimeMillis();
        // member 需保证唯一，避免同一毫秒内多个请求被 ZSet 去重
        String member = now + "-" + UUID.randomUUID();

        // 使用 StringCodec 确保 Lua 参数以字符串形式传递，避免 JSON 序列化干扰
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        Long result = script.eval(
                RScript.Mode.READ_WRITE,
                LUA_SCRIPT,
                RScript.ReturnType.LONG,
                Collections.singletonList(key),
                String.valueOf(now),
                String.valueOf(windowMs),
                String.valueOf(limit),
                member
        );

        boolean allowed = result != null && result == 1L;
        if (!allowed) {
            log.warn("触发限流 | key={} | limit={} | windowMs={}", key, limit, windowMs);
        }
        return allowed;
    }
}