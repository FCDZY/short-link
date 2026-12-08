package org.example.shortlink.common.exception;

import lombok.Getter;
import org.example.shortlink.common.result.ResultCode;

/**
 * 业务异常。由 {@link GlobalExceptionHandler} 统一捕获。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(ResultCode resultCode) {
        super(resultCode.getMessage());
        this.code = resultCode.getCode();
    }

    public BizException(ResultCode resultCode, String message) {
        super(message);
        this.code = resultCode.getCode();
    }

    public BizException(ResultCode resultCode, String message, Throwable cause) {
        super(message, cause);
        this.code = resultCode.getCode();
    }
}