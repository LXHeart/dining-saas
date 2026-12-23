package com.dining.saas.common;

import lombok.Getter;

/**
 * 业务异常。所有 3xxx 的"业务拒绝"都抛它 —— msg 会直接展示给用户，必须写人话。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(String msg) {
        super(msg);
        this.code = ResultCode.BIZ_ERROR.getCode();
    }

    public BizException(ResultCode rc) {
        super(rc.getMsg());
        this.code = rc.getCode();
    }

    public BizException(ResultCode rc, String msg) {
        super(msg);
        this.code = rc.getCode();
    }

    public BizException(int code, String msg) {
        super(msg);
        this.code = code;
    }
}
