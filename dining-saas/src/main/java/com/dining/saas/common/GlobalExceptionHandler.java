package com.dining.saas.common;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 全局异常处理。
 *
 * <p>原则：<b>3xxx 的 msg 直接展示给用户</b>，所以必须写人话；
 * 5xxx 只给笼统提示 + traceId，细节进日志，不暴露堆栈。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常：直接透传 msg。日志面单行化（AD-11 / security-02 兜底）——msg 可能
     * 回显用户输入（如「区域不存在：{name}」），入口校验（S06 区域名禁逗号/控制字符）
     * 之外再兜一道：CRLF 折行可伪造日志行，落日志前统一替换为空格；响应信封不变
     * （JSON 序列化会转义换行，无伪造面）。
     */
    @ExceptionHandler(BizException.class)
    public Result<?> handleBiz(BizException e) {
        log.warn("biz reject: code={}, msg={}", e.getCode(), singleLine(e.getMessage()));
        return Result.fail(e.getCode(), e.getMessage());
    }

    private static String singleLine(String msg) {
        return msg == null ? null : msg.replaceAll("\\r\\n|\\r|\\n", " ");
    }

    /** 参数校验（@Valid 表单绑定） */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<?> handleValid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + "：" + f.getDefaultMessage())
                .collect(Collectors.joining("；"));
        return Result.fail(ResultCode.PARAM_ERROR.getCode(), msg);
    }

    /** 参数校验（@Validated 单个参数） */
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<?> handleConstraint(ConstraintViolationException e) {
        String msg = e.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.joining("；"));
        return Result.fail(ResultCode.PARAM_ERROR, msg);
    }

    /**
     * 唯一键冲突。多租户下它通常意味着<b>幂等键撞了</b>或"同商户下重复数据"，
     * 不是系统错误，所以归到 4xxx 而不是 5xxx。
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public Result<?> handleDuplicateKey(DuplicateKeyException e) {
        log.warn("duplicate key: {}", e.getMessage());
        return Result.fail(ResultCode.IDEMPOTENT_REPEAT);
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public Result<?> handleUnreadable(org.springframework.http.converter.HttpMessageNotReadableException e) {
        return Result.fail(ResultCode.PARAM_ERROR,"输入格式不正确，请检查整数、必填项和请求内容");
    }

    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    public Result<?> handleQueryParameter(Exception e) {
        return Result.fail(ResultCode.PARAM_ERROR, "查询参数格式不正确或缺少必填项");
    }

    /** 兜底：绝不把堆栈抛给前端 */
    @ExceptionHandler(Exception.class)
    public Result<?> handleException(Exception e) {
        log.error("system error, traceId={}", org.slf4j.MDC.get("traceId"), e);
        return Result.fail(ResultCode.SYSTEM_ERROR);
    }
}
