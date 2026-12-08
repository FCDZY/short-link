package org.example.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.example.shortlink.domain.entity.ShortLinkDO;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 短链接 Mapper。
 */
@Mapper
public interface ShortLinkMapper extends BaseMapper<ShortLinkDO> {

    /**
     * 批量标记过期短链为失效状态。
     *
     * <p>只处理 {@code status=1 AND expire_time < now AND expire_time IS NOT NULL} 的记录，
     * 已失效的不会再更新，保证幂等。</p>
     *
     * @param now 当前时间
     * @param limit 单批处理上限，避免长事务
     * @return 更新的行数
     */
    int markExpired(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 查询所有已失效但仍在 Redis 缓存中的短码（用于清理缓存）。
     *
     * @param now 当前时间
     * @param limit 单批上限
     */
    List<String> selectExpiredShortCodes(@Param("now") LocalDateTime now,
                                         @Param("limit") int limit);
}