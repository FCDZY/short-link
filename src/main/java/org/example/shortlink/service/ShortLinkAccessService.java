package org.example.shortlink.service;


import jakarta.servlet.http.HttpServletRequest;

/**
 * 短链接访问跳转业务接口。
 */
public interface ShortLinkAccessService {

    /**
     * 解析短码并返回原始链接。
     *
     * <p>调用方拿到返回的 originalUrl 后应执行 302 跳转。</p>
     *
     * @param shortCode 短码
     * @param request   HTTP 请求（用于提取 IP / UA / Referer 投递 MQ）
     * @return 原始长链接
     */
    String access(String shortCode, HttpServletRequest request);
}