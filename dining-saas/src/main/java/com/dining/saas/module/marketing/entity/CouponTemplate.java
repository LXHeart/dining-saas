package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 优惠券模板（{@code coupon_template}，接口清单 P01–P04 / M33）。
 *
 * <p>模板是"合同条款"，实例是"合同副本"：面额、门槛、作用范围都在模板上，
 * 会员手里的券实例只在领取时折算一个<b>确定的</b> {@code expire_at}。
 * 因此已发放（{@code issued_quantity > 0}）的模板，资金性字段（面额/门槛/有效期）不允许再改 ——
 * 事后改面额等于单方面改已发出去的券。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("coupon_template")
public class CouponTemplate extends BaseEntity {

    private String name;

    /** 1 折扣券 2 代金券 3 兑换券 */
    private Integer type;

    /** 面额（分）；折扣券时存折扣百分比，如 85 = 85 折 */
    private Long faceValue;

    /** 使用门槛（分），0 = 无门槛 */
    private Long thresholdAmount;

    /** 折扣券封顶（分），仅 type=1 有意义 */
    private Long maxDiscount;

    /** 1 全部 2 指定菜品 3 指定分类 4 指定菜品除外 */
    private Integer scopeType;

    /** 作用范围 ID 列表（JSON 数组），scope_type=1 时为空 */
    private String scopeIdsJson;

    /** 1 套餐不可用券（默认；第 6 章互斥规则） */
    private Integer excludeCombo;

    /** 1 固定区间 2 领取后 N 天 */
    private Integer validType;

    /** valid_type=2 时的天数 */
    private Integer validDays;

    private LocalDateTime startAt;
    private LocalDateTime endAt;

    /** 每人限领 */
    private Integer receiveLimit;

    /** 发放总量，0 = 不限 */
    private Integer totalQuantity;

    /** 已发放（含 C 端领取与商户批量发放，防超发的计数器） */
    private Integer issuedQuantity;

    /** 1 可叠加（默认不可叠加，每单最多用 1 张） */
    private Integer stackable;

    /** 1 启用 0 停用 */
    private Integer status;
}
