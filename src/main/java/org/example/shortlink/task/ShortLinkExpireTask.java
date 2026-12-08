package org.example.shortlink.task;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.mapper.ShortLinkMapper;
import org.example.shortlink.support.ScheduledTaskHelper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 短链接过期任务。
 *
 * <p><b>执行内容</b>：</p>
 * <ol>
 *   <li>扫描 MySQL，将 {@code expire_time < now AND status=1} 的记录标记为失效；</li>
 *   <li>批量清理这些短码的 Redis 缓存，避免缓存中仍有可用 URL；</li>
 * </ol>
 *
 * <p><b>幂等设计</b>：</p>
 * <ul>
 *   <li>SQL 的 WHERE 条件包含 {@code status=1}，已失效的不会被再次更新；</li>
 *   <li>外层用 {@code ScheduledTaskHelper} 以小时为粒度做幂等，
 *       防止多实例并发或重复执行。</li>
 * </ul>
 *
 * <p><b>执行频率</b>：每小时执行一次。用 {@code fixedDelay} 而非 {@code fixedRate}，
 * 保证上一次执行完成后才等待下一次，避免任务堆积。</p>
 */
@Slf4j
@Component
public class ShortLinkExpireTask {

    /** 任务名（用于幂等记录） */
    private static final String TASK_NAME = "ShortLinkExpireTask";

    /** 单批处理上限，避免单次更新过多行锁表 */
    private static final int BATCH_SIZE = 500;

    @Resource
    private ShortLinkMapper shortLinkMapper;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ScheduledTaskHelper taskHelper;

    /**
     * 每小时执行一次，标记过期短链并清理缓存。
     *
     * <p>用 {@code fixedDelay = 3600_000} 保证上一次完成后等待 1 小时再执行下一次。</p>
     */
    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 60_000L)
    public void markExpiredShortLinks() {
        // 幂等键：精确到小时，如 "2026100612"
        String taskKey = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMddHH"));

        taskHelper.executeWithIdempotent(TASK_NAME, taskKey, 600L, () -> {
            LocalDateTime now = LocalDateTime.now();
            int totalUpdated = 0;

            // 循环处理，直到一批更新的行数小于 BATCH_SIZE
            while (true) {
                int updated = shortLinkMapper.markExpired(now, BATCH_SIZE);
                totalUpdated += updated;
                log.info("标记过期短链 | 本批={} | 累计={}", updated, totalUpdated);

                if (updated < BATCH_SIZE) {
                    break;
                }
            }

            if (totalUpdated == 0) {
                log.info("本次无需标记的过期短链");
                return;
            }

            // ---------- 清理 Redis 缓存 ----------
            // 查询刚标记为失效的短码（可能包含历史遗留未清理的）
            List<String> expiredCodes = shortLinkMapper.selectExpiredShortCodes(now, BATCH_SIZE * 10);
            if (!expiredCodes.isEmpty()) {
                List<String> cacheKeys = expiredCodes.stream()
                        .map(code -> RedisKeyConstant.SHORT_LINK_MAP_PREFIX + code)
                        .toList();
                stringRedisTemplate.delete(cacheKeys);
                log.info("清理过期短链缓存 | count={}", cacheKeys.size());
            }

            log.info("过期短链任务完成 | 共标记={}", totalUpdated);
        });
    }
}