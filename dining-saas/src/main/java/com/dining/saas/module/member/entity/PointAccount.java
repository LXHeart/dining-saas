package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 积分账户（{@code point_account}）。
 *
 * <p><b>积分是商户负债</b>：可抵现（≤20%），但不可换储值、不可换成长值 ——
 * 四类资产（储值本金 / 赠送金 / 积分 / 成长值）永不交叉兑换。
 *
 * <p>与储值不同，这张表<b>没有冻结字段</b>，所以积分抵现是「下单即扣、取消或退款即冲正」。
 * 少了 frozen 就不能做「先冻结后销账」，那么**冲正链路必须万无一失**：
 * 取消订单、支付超时、退款三条路都要退，漏一条就是吞顾客积分。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("point_account")
public class PointAccount extends BaseEntity {

    private Long memberId;

    /** 可用积分 */
    private Long balance;

    private Long totalEarn;
    private Long totalUsed;

    private Integer version;
    private Integer status;
}
