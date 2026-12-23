package com.dining.saas.idempotent;

import java.lang.annotation.*;

/**
 * 幂等注解。
 *
 * <p>必须覆盖的场景：<b>支付回调、下单、充值、退款、发券、发积分、调账</b>。
 * 唯一索引 {@code uk_idempotent_key} 是最后一道防线 —— 应用层判重可能漏，数据库不会。
 *
 * <p>幂等键优先级：请求头 {@code Idempotency-Key} ＞ 业务前缀 + 参数摘要。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {

    /** 业务前缀，如 "pay:notify"、"stored:recharge" */
    String value();

    /** 缓存结果保留小时数 */
    int expireHours() default 24;

    /**
     * 高危接口（调储值等真金白银操作）置 true：必须显式携带
     * {@code Idempotency-Key} 请求头 —— 参数摘要兜底对高危调账不够：
     * 同会员同金额的两笔正当调整会被误判重复，而真正的重试又要求
     * 操作端每次生成新工单号。缺头直接 4xx 拒绝。
     */
    boolean requireKey() default false;

    /**
     * 无键请求是否回退为「业务前缀 + 参数摘要」幂等键（默认 true = 既有语义）。
     *
     * <p>组合语义（requireKey × digestFallback，无键请求的行为）：
     * <pre>
     *   requireKey=false, digestFallback=true （默认） → 参数摘要幂等：
     *       键 = 业务前缀 + sha256(参数)，同参视为同一次操作，回放首次结果（其余入口不变）；
     *   requireKey=true,  digestFallback=任意     → 1001 拒绝：
     *       高危入口必须显式携带 Idempotency-Key（stored:adjust / stored:refund / staff:order:settle）；
     *   requireKey=false, digestFallback=false    → 不做幂等，请求直通业务方法：
     *       防重复由业务自身的状态闸门承担（仅 table:open）。
     * </pre>
     *
     * <p><b>使用前提</b>：{@code digestFallback=false} 仅限<b>业务方法自带条件更新/行锁
     * 状态闸门的有状态入口</b>——无键重复提交会被业务状态明确拒绝而非回放旧结果
     * （如 table:open：桌行 {@code FOR UPDATE} + occupy 条件更新，桌非空闲 → 3007 且事务
     * 回滚会话不落库；清台后同参数可真实再次开台，不被 24h 参数摘要回放拦下）。
     * 业务方法没有这类闸门的入口不得设 false：无键重复提交将真的重复执行。
     * 携带 {@code Idempotency-Key} 的请求不受本属性影响——显式键幂等语义（同键同参回放、
     * 同键不同参 1000 拒绝）始终生效。
     */
    boolean digestFallback() default true;
}
