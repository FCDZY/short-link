package org.example.shortlink.common.result;

import lombok.Getter;

/**
 * 统一返回码枚举。
 */
@Getter
public enum ResultCode {

    SUCCESS(200, "成功"),
    PARAM_ERROR(400, "参数错误"),
    UNAUTHORIZED(401, "未认证"),
    FORBIDDEN(403, "无权限"),
    NOT_FOUND(404, "资源不存在"),
    METHOD_NOT_ALLOWED(405, "请求方法不支持"),
    RATE_LIMIT(429, "请求过于频繁，请稍后再试"),
    SYSTEM_ERROR(500, "系统异常"),

    // ===== 业务错误码：1xxx =====
    CREATE_FAILED(1001, "创建短链接失败"),
    LOCK_FAILED(1002, "系统繁忙，请稍后重试"),
    SHORT_CODE_CONFLICT(1003, "短码冲突，请重试"),
    URL_EXPIRED(1004, "短链接已过期"),
    URL_DISABLED(1005, "短链接已被禁用"),
    SHORT_CODE_INVALID(1006, "短码格式非法");

    private final int code;
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }
}