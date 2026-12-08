package org.example.shortlink.domai.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 创建短链接请求参数。
 */
@Data
public class ShortLinkCreateRequest implements Serializable {

    /** 原始长链接，必须以 http(s):// 开头 */
    @NotBlank(message = "原始链接不能为空")
    @Size(max = 2048, message = "原始链接长度不能超过 2048")
    @Pattern(regexp = "^https?://.+", message = "原始链接必须以 http:// 或 https:// 开头")
    private String originalUrl;

    /**
     * 过期时间，允许为 null 表示永久有效。
     * <p>{@code @Future} 对 null 值默认放行，符合「可选」语义。</p>
     */
    @Future(message = "过期时间必须晚于当前时间")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime expireTime;
}