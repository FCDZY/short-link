package org.example.shortlink.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 定时任务执行记录实体。
 */
@Data
@TableName("t_scheduled_task_log")
public class ScheduledTaskLogDO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 任务名称，如 "ShortLinkExpireTask" */
    private String taskName;

    /** 任务幂等键，如 "20261006" 或 "2026100612" */
    private String taskKey;

    /** 状态：0-执行中，1-成功，2-失败 */
    private Integer status;

    /** 失败原因 */
    private String errorMsg;

    /** 开始时间 */
    private LocalDateTime startTime;

    /** 结束时间 */
    private LocalDateTime endTime;
}