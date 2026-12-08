package org.example.shortlink.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.result.Result;
import org.example.shortlink.common.result.ResultCode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;

import java.util.stream.Collectors;

/**
 * 全局异常处理器。
 *
 * <p><b>设计原则</b>：</p>
 * <ol>
 *   <li><b>对外信息脱敏</b>：不把内部异常堆栈、SQL、类名返回给客户端；</li>
 *   <li><b>分类处理</b>：业务异常返回明确错误码，系统异常统一 500；</li>
 *   <li><b>完整日志</b>：系统异常打 ERROR 日志，业务异常打 WARN，便于排查；</li>
 *   <li><b>HTTP 状态码统一为 200</b>：错误信息由 body 中的 code 表达。
 *       若前端/网关期望 HTTP 状态码语义化，可让本类返回 {@code ResponseEntity}。</li>
 * </ol>
 *
 * <p><b>注意</b>：Spring Boot 3/4 使用 {@code jakarta.*} 包，
 * 不是 Spring Boot 2 的 {@code javax.*}。</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // ==================== 业务异常 ====================

    /**
     * 业务异常：最常见的可控异常，直接返回给客户端。
     */
    @ExceptionHandler(BizException.class)
    public Result<Void> handleBizException(BizException e, HttpServletRequest request) {
        log.warn("业务异常 | uri={} | method={} | code={} | msg={}",
                request.getRequestURI(), request.getMethod(), e.getCode(), e.getMessage());
        return new Result<>(e.getCode(), e.getMessage(), null, System.currentTimeMillis());
    }

    // ==================== 参数校验异常 ====================

    /**
     * {@code @RequestBody @Valid} 校验失败。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleMethodArgumentNotValid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .collect(Collectors.joining("; "));
        log.warn("参数校验失败 | {}", msg);
        return Result.fail(ResultCode.PARAM_ERROR, msg);
    }

    /**
     * 表单/查询参数绑定失败。
     */
    @ExceptionHandler(BindException.class)
    public Result<Void> handleBindException(BindException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        log.warn("参数绑定失败 | {}", msg);
        return Result.fail(ResultCode.PARAM_ERROR, msg);
    }

    /**
     * {@code @PathVariable}/{@code @RequestParam} 上的 {@code @Validated} 约束失败。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<Void> handleConstraintViolation(ConstraintViolationException e) {
        String msg = e.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.joining("; "));
        log.warn("参数约束校验失败 | {}", msg);
        return Result.fail(ResultCode.PARAM_ERROR, msg);
    }

    /**
     * 缺少必需的请求参数。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParam(MissingServletRequestParameterException e) {
        log.warn("缺少请求参数 | param={}", e.getParameterName());
        return Result.fail(ResultCode.PARAM_ERROR, "缺少参数：" + e.getParameterName());
    }

    /**
     * 参数类型不匹配（如把 "abc" 传给 Integer）。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        log.warn("参数类型不匹配 | name={} | value={}", e.getName(), e.getValue());
        return Result.fail(ResultCode.PARAM_ERROR, "参数格式错误：" + e.getName());
    }

    /**
     * 请求体 JSON 解析失败。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败 | {}", e.getMessage());
        return Result.fail(ResultCode.PARAM_ERROR, "请求体格式错误");
    }

    // ==================== HTTP 协议异常 ====================

    /**
     * 请求方法不支持（如 GET 接口用 POST 调用）。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        log.warn("请求方法不支持 | method={}", e.getMethod());
        return Result.fail(ResultCode.METHOD_NOT_ALLOWED,
                "不支持 " + e.getMethod() + " 方法");
    }

    /**
     * 404：仅在配置 {@code spring.mvc.throw-exception-if-no-handler-found=true}
     * 且 {@code spring.web.resources.add-mappings=false} 时生效。
     */
    @ExceptionHandler(NoHandlerFoundException.class)
    public Result<Void> handleNoHandlerFound(NoHandlerFoundException e) {
        log.warn("接口不存在 | uri={}", e.getRequestURL());
        return Result.fail(ResultCode.NOT_FOUND, "接口不存在");
    }

    // ==================== 数据库异常 ====================

    /**
     * 唯一键冲突。
     *
     * <p>短链接场景下最可能的来源是短码唯一索引冲突。
     * 短期解决方案：返回友好提示让客户端重试。长期方案是用更长的短码
     * 或重试机制避免碰撞。</p>
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public Result<Void> handleDuplicateKey(DuplicateKeyException e) {
        log.warn("唯一键冲突 | msg={}", e.getMessage());
        return Result.fail(ResultCode.SHORT_CODE_CONFLICT);
    }

    // ==================== 兜底异常 ====================

    /**
     * 兜底：捕获所有未被上面处理的异常。
     *
     * <p>返回通用错误信息，不暴露内部细节。同时打 ERROR 日志 + 堆栈，
     * 便于通过日志平台定位问题。</p>
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e, HttpServletRequest request) {
        log.error("系统异常 | uri={} | method={} | ex={}",
                request.getRequestURI(), request.getMethod(), e.getClass().getName(), e);
        return Result.fail(ResultCode.SYSTEM_ERROR);
    }
}