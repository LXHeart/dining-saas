package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 积分流水（{@code point_flow}）。只增不改。
 *
 * <p>{@code amount} 是<b>积分数量</b>（不是分钱），正数=获得、负数=使用。
 * 与 {@code order_payment} 里渠道 4 的金额不是一回事 —— 那边存的是「抵了多少钱」，
 * 换算比例由 {@code point_rule_config.point_value} 决定（默认 1 积分 = 1 分钱）。
 * 两边混用会在调了 point_value 之后对不上账。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("point_flow")
public class PointFlow extends BaseEntity {

    private Long memberId;
    private String bizNo;

    /** 1消费获得 2抵现使用 3退款冲正 4人工调整 5过期 */
    private Integer bizType;

    /** 积分变动（正负） */
    private Long amount;

    private Long beforeBalance;
    private Long afterBalance;

    /** 本批积分过期时间（先进先出用） */
    private LocalDateTime expireAt;

    private String idempotentKey;
    private String remark;
    private Long operatorId;
}
