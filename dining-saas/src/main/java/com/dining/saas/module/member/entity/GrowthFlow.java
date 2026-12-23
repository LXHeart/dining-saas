package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 成长值流水（{@code growth_flow}）。
 *
 * <p>退款冲正记<b>负数</b>，同时回扣 {@code growth_total} ——
 * 否则顾客下单再退款就能白嫖成长值刷等级。
 * 「只增不减」指的是没有流水之外的直接改写，不是说退款不冲正。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("growth_flow")
public class GrowthFlow extends BaseEntity {

    private Long memberId;
    private String bizNo;

    /** 1消费 2退款冲正 3人工调整 4升级清零 */
    private Integer bizType;

    /** 增减值（正 / 负） */
    private Integer growth;

    private Integer beforeValue;
    private Integer afterValue;

    private String idempotentKey;
    private String remark;
    private Long operatorId;
}
