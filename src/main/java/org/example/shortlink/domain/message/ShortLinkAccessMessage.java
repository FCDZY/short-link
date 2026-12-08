package org.example.shortlink.domain.message;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 短链接访问事件消息体。
 *
 * <p>由跳转接口异步投递，消费端用于：</p>
 * <ul>
 *   <li>访问量统计</li>
 *   <li>PV/UV 分析</li>
 *   <li>风控（恶意刷量检测）</li>
 * </ul>
 *
 * <p><b>注意</b>：本类不包含任何原始 URL 敏感信息以外的业务数据，
 * 需要在消费端可追溯时再按 shortCode 反查。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ShortLinkAccessMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 消息唯一ID（业务ID）。
     * <p>建议用 UUID 或雪花ID，在生产端生成后随消息发送。</p>
     */
    private String msgId;

    /** 短码 */
    private String shortCode;

    /** 原始链接（方便消费端直接使用，避免再查一次） */
    private String originalUrl;

    /** 客户端 IP */
    private String clientIp;

    /** User-Agent（截断到 512 字符，避免消息过大） */
    private String userAgent;

    /** Referer（截断到 512 字符） */
    private String referer;

    /** 访问时间戳（毫秒） */
    private Long accessTime;
}