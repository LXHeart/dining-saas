package com.dining.saas.module.store.dto;

import lombok.Data;

/**
 * 券模板只读投影（M08 领券区块快照用）。
 *
 * <p>只取渲染「领券」卡片所需的列，不建完整实体 ——
 * 券模板的增删改属于营销域，这里绝不越界。
 */
@Data
public class CouponRow {

    private Long id;
    private String name;
    /** 1折扣券 2代金券 3兑换券 */
    private Integer type;
    /** 面额（分）；折扣券时为折扣数如 85 */
    private Long faceValue;
    /** 使用门槛（分），0=无门槛 */
    private Long thresholdAmount;
    /** 折扣券封顶（分），可空 */
    private Long maxDiscount;
    /** 发放总量，0=不限 */
    private Long totalQuantity;
    private Long issuedQuantity;
}
