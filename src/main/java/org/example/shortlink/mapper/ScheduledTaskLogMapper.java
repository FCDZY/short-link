package org.example.shortlink.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.shortlink.domain.entity.ScheduledTaskLogDO;

/**
 * 定时任务执行记录 Mapper。
 */
@Mapper
public interface ScheduledTaskLogMapper extends BaseMapper<ScheduledTaskLogDO> {
}