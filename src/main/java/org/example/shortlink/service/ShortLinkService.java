package org.example.shortlink.service;

import org.example.shortlink.domai.dto.ShortLinkCreateRequest;
import org.example.shortlink.domai.dto.ShortLinkCreateResponse;

/**
 * 短链接业务接口。
 */
public interface ShortLinkService {

    /**
     * 创建短链接。
     *
     * @param request  请求参数
     * @param clientIp 客户端 IP，用于限流
     * @return 创建结果
     */
    ShortLinkCreateResponse create(ShortLinkCreateRequest request, String clientIp);
}