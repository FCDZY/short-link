package org.example.shortlink.domain.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@TableName("t_short_link")
public class ShortLinkDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 短码，Base62 编码后的雪花 ID */
    private String shortCode;

    /** 原始长链接 */
    private String originalUrl;

    /** 过期时间，null 表示永久有效 */
    private LocalDateTime expireTime;

    /** 状态：0-禁用，1-启用 */
    private Integer status;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 逻辑删除字段：0-未删除；删除时写入秒级时间戳（保证同短码可复用）。
     * <p>需与 application.yml 中 {@code mybatis-plus.global-config.db-config.logic-delete-value} 保持一致。</p>
     */
    @TableLogic(value = "0", delval = "UNIX_TIMESTAMP()")
    private Long deleted;
}