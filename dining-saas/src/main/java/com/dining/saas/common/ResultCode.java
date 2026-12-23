package com.dining.saas.common;

import lombok.Getter;

/**
 * 响应码。分段见 {@link Result} 的类注释。
 */
@Getter
public enum ResultCode {

    SUCCESS(0, "ok"),

    /* ---------- 1xxx 参数 ---------- */
    PARAM_ERROR(1000, "参数错误"),
    PARAM_MISSING(1001, "缺少必填参数"),

    /* ---------- 2xxx 鉴权 ---------- */
    UNAUTHORIZED(2001, "未登录或登录已失效"),
    TOKEN_TYPE_MISMATCH(2002, "凭证类型与接口不匹配"),
    FORBIDDEN(2003, "没有该操作权限"),
    ACCOUNT_DISABLED(2004, "账号已被禁用"),

    /* ---------- 3xxx 业务 ---------- */
    BIZ_ERROR(3000, "业务处理失败"),
    TENANT_MISSING(3001, "租户上下文缺失，无法执行该操作"),
    DISH_SOLD_OUT(3002, "该菜品已售罄"),
    DISH_OFF_SHELF(3003, "该菜品已下架"),
    COUPON_UNAVAILABLE(3004, "优惠券不可用"),
    POINT_NOT_ENOUGH(3005, "积分不足"),
    STORED_NOT_ENOUGH(3006, "储值余额不足"),
    ORDER_STATUS_INVALID(3007, "订单状态不允许该操作"),
    REFUND_AMOUNT_INVALID(3008, "退款金额超出可退范围"),
    PAY_CONFIG_INVALID(3009, "支付配置不可用，请联系商户完成配置"),
    OVER_PERMISSION(3010, "不允许操作其他商户的数据"),

    /* 3011–3019 由各模块按 BizException(int, msg) 语义使用（如 3018 会员申请待确认）；
       桌码物料代生成（IF-SF-018）的授权探针码落 3020 —— msg 即授权引导文案，可直接展示 */
    MERCHANT_MINIAPP_NOT_AUTHORIZED(3020, "桌码物料由平台用商户已授权的小程序代生成，请先完成小程序授权"),

    /* ---------- 4xxx 限流 / 幂等 ---------- */
    TOO_MANY_REQUESTS(4001, "操作过于频繁，请稍后再试"),
    IDEMPOTENT_REPEAT(4002, "重复请求，已返回首次处理结果"),

    /* ---------- 5xxx 系统 ---------- */
    SYSTEM_ERROR(5000, "系统繁忙，请稍后重试"),
    DB_ERROR(5001, "数据操作失败");

    private final int code;
    private final String msg;

    ResultCode(int code, String msg) {
        this.code = code;
        this.msg = msg;
    }
}
