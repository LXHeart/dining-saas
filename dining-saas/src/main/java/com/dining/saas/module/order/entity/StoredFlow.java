package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 储值流水（{@code stored_flow}）。
 *
 * <p><b>日结对账铁律</b>：按 {@code (merchant_id, member_id, account_type)} 分组，
 * {@code SUM(amount)} 必须等于 {@code stored_account} 的对应余额。
 * 少记任何一条流水，对账就会凭空多出一块钱。
 *
 * <p>记流水的时机（这里是最容易搞错的地方）：
 * <pre>
 *   冻结   → 记一条 负流水（biz_type=4）  —— 余额在冻结那一刻就已经减少了
 *   正式扣 → 不记                          —— 只是销账，再记就重复扣一次
 *   解冻   → 记一条 正流水（biz_type=5）  —— 把上面那条冲掉
 * </pre>
 * 所以"消费"的会计表达是<b>冻结流水</b>，不是扣款流水。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_flow")
public class StoredFlow extends BaseEntity {

    private Long memberId;

    /** 业务单号（订单号 / 充值单号 / 退款单号） */
    private String bizNo;

    /** 1充值 2消费 3退款 4冻结 5解冻 6人工调整 7过期 */
    private Integer bizType;

    /** 1本金 2赠送金 */
    private Integer accountType;

    /** 变动（分，正负） */
    private Long amount;

    private Long beforeBalance;
    private Long afterBalance;

    /** 幂等键，唯一索引兜底 */
    private String idempotentKey;

    /** admin_user.id；自助操作为空 */
    private Long operatorId;

    private String remark;
}
