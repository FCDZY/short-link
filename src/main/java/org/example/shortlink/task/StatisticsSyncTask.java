package org.example.shortlink.task;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.domain.entity.ShortLinkStatisticsDO;
import org.example.shortlink.mapper.ShortLinkStatisticsMapper;
import org.example.shortlink.support.ScheduledTaskHelper;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 短链接 PV/UV 统计同步任务。
 *
 * <p><b>执行内容</b>：从 Redis 读取 PV 计数与 UV Bitmap 的基数，
 * 批量 UPSERT 到 MySQL 的 {@code t_short_link_statistics} 表。</p>
 *
 * <p><b>为什么用 UPSERT 而不是 INSERT</b>：</p>
 * <p>统计任务会周期性地运行（例如每分钟一次），每次从 Redis 拉的是<b>全量快照</b>。
 * 用 {@code ON DUPLICATE KEY UPDATE} 覆盖写，保证无论任务运行多少次，
 * DB 中的 pv/uv 值都等于 Redis 当前的累计值，天然幂等。</p>
 *
 * <p><b>如何知道要同步哪些短码</b>：</p>
 * <p>用 Redis Set 记录"有访问量的短码"。跳转接口在投递 MQ 之前，
 * 把短码 {@code SADD} 到这个 Set。定时任务扫描 Set 中的短码逐个同步。
 * 同步完成后根据当日已同步情况决定是否从 Set 移除。</p>
 *
 * <p><b>简化方案</b>：Set 不主动删除，只做清理。每天凌晨把前一天的
 * Set 重命名并归档，从新的一天开始新的 Set。这避免了判断"何时可以安全移除"的复杂性。</p>
 */
@Slf4j
@Component
public class StatisticsSyncTask {

    private static final String TASK_NAME = "StatisticsSyncTask";

    /** 单批同步的短码数量上限 */
    private static final int BATCH_SIZE = 500;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ShortLinkStatisticsMapper statisticsMapper;

    @Resource
    private ScheduledTaskHelper taskHelper;

    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern(RedisKeyConstant.DATE_PATTERN);

    /**
     * 每 5 分钟执行一次统计同步。
     *
     * <p>执行频率的权衡：</p>
     * <ul>
     *   <li>频率太高：DB 压力大，写入放大；</li>
     *   <li>频率太低：Redis 宕机时丢失的数据窗口大。</li>
     * </ul>
     * <p>5 分钟是常见的平衡点。</p>
     */
    @Scheduled(fixedDelay = 300_000L, initialDelay = 30_000L)
    public void syncStatistics() {
        // 幂等键精确到分钟：同一天同一分钟的重复触发只执行一次
        String taskKey = LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMddHHmm"));

        taskHelper.executeWithIdempotent(TASK_NAME, taskKey, 300L, () -> {
            String date = LocalDate.now().format(DATE_FMT);
            LocalDate statDate = LocalDate.now();

            // ---------- 1. 从 Redis Set 获取需要同步的短码 ----------
            Set<String> pendingCodes = stringRedisTemplate.opsForSet()
                    .members(RedisKeyConstant.PENDING_STAT_CODES);

            if (pendingCodes == null || pendingCodes.isEmpty()) {
                log.info("无待同步的统计数据");
                return;
            }

            log.info("开始同步统计数据 | date={} | pendingCount={}", date, pendingCodes.size());

            // ---------- 2. 逐个读取 PV/UV，构建待写入列表 ----------
            List<ShortLinkStatisticsDO> records = new ArrayList<>(BATCH_SIZE);
            int syncedCount = 0;

            for (String shortCode : pendingCodes) {
                // 2.1 读取 PV
                String pvKey = RedisKeyConstant.PV_PREFIX + shortCode + ":" + date;
                String pvStr = stringRedisTemplate.opsForValue().get(pvKey);
                long pv = pvStr == null ? 0L : Long.parseLong(pvStr);

                // 2.2 读取 UV（Bitmap 基数）
                String uvKey = RedisKeyConstant.UV_PREFIX + shortCode + ":" + date;
                long uv = countBits(uvKey);

                // 2.3 无数据的短码跳过（可能是 Set 中的历史残留）
                if (pv == 0 && uv == 0) {
                    continue;
                }

                ShortLinkStatisticsDO record = new ShortLinkStatisticsDO();
                record.setShortCode(shortCode);
                record.setStatDate(statDate);
                record.setPv(pv);
                record.setUv(uv);
                records.add(record);

                // 2.4 攒够一批就写入，避免单次事务过大
                if (records.size() >= BATCH_SIZE) {
                    statisticsMapper.batchUpsert(records);
                    syncedCount += records.size();
                    records.clear();
                }
            }

            // ---------- 3. 写入剩余记录 ----------
            if (!records.isEmpty()) {
                statisticsMapper.batchUpsert(records);
                syncedCount += records.size();
            }

            log.info("统计数据同步完成 | date={} | syncedCount={}", date, syncedCount);
        });
    }

    /**
     * 统计 Bitmap 中值为 1 的位数（即 UV）。
     *
     * <p>使用 {@code RedisCallback} 直接调用底层 {@code bitCount} 命令，
     * 因为 {@code StringRedisTemplate} 没有封装 BITCOUNT 的高级 API。</p>
     */
    private long countBits(String key) {
        Long count = stringRedisTemplate.execute(
                (RedisCallback<Long>) connection ->
                        connection.bitCount(key.getBytes(StandardCharsets.UTF_8))
        );
        return count == null ? 0L : count;
    }
}