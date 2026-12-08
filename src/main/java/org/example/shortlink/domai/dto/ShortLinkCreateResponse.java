package org.example.shortlink.domai.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 创建短链接响应体。
 */
@Data
@Builder
public class ShortLinkCreateResponse implements Serializable {

    /** 短码 */
    private String shortCode;

    /** 完整短链接，形如 http://localhost:8080/aB3xK9 */
    private String shortUrl;

    /** 原始长链接 */
    private String originalUrl;

    /** 过期时间，null 表示永久 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime expireTime;
}