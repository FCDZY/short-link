package org.example.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.example.shortlink.domain.entity.ShortLinkStatisticsDO;

import java.time.LocalDate;
import java.util.List;

/**
 * 短链接统计 Mapper。
 */
@Mapper
public interface ShortLinkStatisticsMapper extends BaseMapper<ShortLinkStatisticsDO> {

    /**
     * 批量 UPSERT 统计记录。
     *
     * <p>使用 MySQL 的 {@code INSERT ... ON DUPLICATE KEY UPDATE} 保证幂等：
     * 同一 (short_code, stat_date) 重复写入时覆盖 pv/uv 而不是新增记录。</p>
     *
     * <p>这里直接<b>覆盖</b>而非累加，因为定时任务是从 Redis 拉全量快照，
     * 每次都把当前全量值写入 DB。即使任务重跑也不会重复累加。</p>
     *
     * @param list 待写入的统计记录
     * @return 影响行数
     */
    int batchUpsert(@Param("list") List<ShortLinkStatisticsDO> list);

    /**
     * 统计指定日期之前的短链过期数量（用于日志展示）。
     */
    long countExpiredBefore(@Param("date") LocalDate date);
}

