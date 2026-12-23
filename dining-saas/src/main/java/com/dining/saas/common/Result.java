package com.dining.saas.common;

import lombok.Data;
import org.slf4j.MDC;

import java.io.Serializable;

/**
 * 统一响应体。
 *
 * <p>约定见接口清单 v4.0 第 0.2 节：
 * <pre>
 *   0    成功
 *   1xxx 参数错误
 *   2xxx 鉴权 / 权限不足
 *   3xxx 业务拒绝 —— msg 必须写给人看（"红烧肉已售罄" 而不是 "dish unavailable"）
 *   4xxx 限流 / 幂等重复
 *   5xxx 系统错误
 * </pre>
 */
@Data
public class Result<T> implements Serializable {

    private int code;
    private String msg;
    private T data;
    /** 全链路追踪 ID，排查问题全靠它 */
    private String traceId;
    private long ts;

    private Result() {
    }

    public static <T> Result<T> ok() {
        return ok(null);
    }

    public static <T> Result<T> ok(T data) {
        Result<T> r = new Result<>();
        r.setCode(ResultCode.SUCCESS.getCode());
        r.setMsg(ResultCode.SUCCESS.getMsg());
        r.setData(data);
        r.setTraceId(MDC.get("traceId"));
        r.setTs(System.currentTimeMillis());
        return r;
    }

    public static <T> Result<T> fail(ResultCode rc) {
        return fail(rc.getCode(), rc.getMsg());
    }

    public static <T> Result<T> fail(int code, String msg) {
        Result<T> r = new Result<>();
        r.setCode(code);
        r.setMsg(msg);
        r.setTraceId(MDC.get("traceId"));
        r.setTs(System.currentTimeMillis());
        return r;
    }

    public static <T> Result<T> fail(ResultCode rc, String msg) {
        return fail(rc.getCode(), msg);
    }

    public boolean isSuccess() {
        return this.code == ResultCode.SUCCESS.getCode();
    }
}
