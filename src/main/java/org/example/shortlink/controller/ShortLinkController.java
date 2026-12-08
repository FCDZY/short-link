package org.example.shortlink.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.example.shortlink.common.result.Result;
import org.example.shortlink.domai.dto.ShortLinkCreateRequest;
import org.example.shortlink.domai.dto.ShortLinkCreateResponse;
import org.example.shortlink.service.ShortLinkService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 短链接对外接口。
 */
@RestController
@RequestMapping("/short-link")
@RequiredArgsConstructor
public class ShortLinkController {

    private final ShortLinkService shortLinkService;

    /**
     * 创建短链接。
     *
     * <p>请求示例：</p>
     * <pre>
     * POST /short-link/create
     * Content-Type: application/json
     *
     * {
     *   "originalUrl": "https://www.example.com/very/long/path?query=1",
     *   "expireTime": "2026-12-31 23:59:59"
     * }
     * </pre>
     */
    @PostMapping("/create")
    public Result<ShortLinkCreateResponse> create(@RequestBody @Valid ShortLinkCreateRequest request,
                                                  HttpServletRequest httpRequest) {
        String clientIp = resolveClientIp(httpRequest);
        ShortLinkCreateResponse response = shortLinkService.create(request, clientIp);
        return Result.success(response);
    }

    /**
     * 解析客户端真实 IP。
     *
     * <p>经过 Nginx 等反向代理时，{@code getRemoteAddr()} 拿到的是代理 IP，
     * 需要优先从 X-Forwarded-For / X-Real-IP 中获取。</p>
     */
    private String resolveClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (isInvalidIp(ip)) {
            ip = request.getHeader("X-Real-IP");
        }
        if (isInvalidIp(ip)) {
            ip = request.getRemoteAddr();
        }
        // X-Forwarded-For 可能是 "client, proxy1, proxy2"，取第一个
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }

    private boolean isInvalidIp(String ip) {
        return ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip);
    }
}