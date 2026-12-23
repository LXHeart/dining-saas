package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 储值账户（{@code stored_account}）。
 *
 * <p><b>储值是真金白银</b>：本金可退，赠送金不退。
 * 冻结之所以拆成本金/赠送金两份，是因为组合支付退款时要能分别退回。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_account")
public class StoredAccount extends BaseEntity {

    private Long memberId;

    /** 本金余额（分） */
    private Long balance;

    /** 赠送金余额（分） */
    private Long giftBalance;

    /** 冻结本金（分，组合支付进行中） */
    private Long frozenPrincipal;

    /** 冻结赠送金（分） */
    private Long frozenGift;

    private Long totalRecharge;

    /** 乐观锁 */
    private Integer version;

    /** 1正常 0冻结 */
    private Integer status;
}
