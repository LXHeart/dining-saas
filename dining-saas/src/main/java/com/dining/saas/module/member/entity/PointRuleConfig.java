package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 积分规则（{@code point_rule_config}）。
 *
 * <p><b>{@code base_type = 1}（策略 A）：储值支付部分不计积分。</b>
 * 用了储值还按全额送积分，等于对同一笔钱让利两次 —— 储值卖出时已经送过赠送金了。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("point_rule_config")
public class PointRuleConfig extends BaseEntity {

    /** 1按实付现金部分（排除储值）2按订单实付总额 */
    private Integer baseType;

    /** 每 1 元得多少积分 */
    private Integer pointPerYuan;

    /** 积分抵现上限百分比（≤20） */
    private Integer maxDeductPercent;

    /** 1 积分抵多少分钱 */
    private Integer pointValue;

    private Integer status;
}
