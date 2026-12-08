package org.example.shortlink.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.service.ShortLinkAccessService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 短链接跳转入口。
 *
 * <p>路径设计：{@code /s/{shortCode}} 而非 {@code /{shortCode}}，
 * 是为了与业务 API 前缀（如 {@code /short-link/**}）隔离，
 * 避免与后续可能新增的顶级路径冲突。</p>
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class RedirectController {

    private final ShortLinkAccessService shortLinkAccessService;

    /**
     * 短链接跳转。
     *
     * <p>路径中的 {@code shortCode} 用正则约束为 1~16 位的 Base62 字符，
     * 非法字符直接由 Spring 返回 404，不进业务逻辑。</p>
     *
     * <p><b>正常响应</b>：{@code 302 Found} + {@code Location} 头。<br>
     * <b>异常响应</b>：由 {@code GlobalExceptionHandler} 返回 JSON，HTTP 200，
     * 业务码区分（404/1004/1005）。如产品要求浏览器看到 HTML 错误页，
     * 可在 Service 抛异常处改为 302 跳转到前端错误页。</p>
     */
    @GetMapping("/s/{shortCode:[0-9a-zA-Z]{1,16}}")
    public ResponseEntity<Void> redirect(@PathVariable String shortCode,
                                         HttpServletRequest request) {
        // 1. 解析出原始 URL（内部包含布隆、缓存、DB、MQ 投递等全部逻辑）
        String originalUrl = shortLinkAccessService.access(shortCode, request);

        // 2. 302 跳转
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(originalUrl))
                .build();
    }
}