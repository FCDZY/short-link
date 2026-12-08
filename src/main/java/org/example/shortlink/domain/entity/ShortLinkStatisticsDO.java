package org.example.shortlink.domain.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 短链接访问统计实体。
 */
@Data
@TableName("t_short_link_statistics")
public class ShortLinkStatisticsDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String shortCode;

    /** 统计日期 */
    private LocalDate statDate;

    /** PV 总数 */
    private Long pv;

    /** UV 总数 */
    private Long uv;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}