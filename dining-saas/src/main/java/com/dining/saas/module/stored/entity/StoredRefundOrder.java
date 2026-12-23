package com.dining.saas.module.stored.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 储值余额退款单（{@code stored_refund_order}）。
 *
 * <p>这是全系统唯一「主动把钱付出去」的会员侧资金路径（区别于订单原路退款）：
 * 顾客把<b>储值本金余额</b>退回原充值支付渠道。三条铁律（方案 1.2 / 架构 4.5）：
 * <ol>
 *   <li><b>仅本金可退，赠送金不退、不折现</b> —— 退款金额只从 {@code balance} 出；</li>
 *   <li><b>原路退回</b>：按 FIFO 对应到历次充值单，对其微信支付单发部分退款，
 *       绝不引入转账类产品作为退款出口（资金池 / 二清红线）；</li>
 *   <li><b>渠道时限</b>：微信侧自充值支付成功起 1 年内可退，
 *       超期的部分降级为商户线下处理并留痕，不静默拒绝。</li>
 * </ol>
 *
 * <p>FIFO 拆段可能对多笔充值单各退一段，各段微信退款单号记在 {@code wxRefundIds}。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_refund_order")
public class StoredRefundOrder extends BaseEntity {

    /** 储值退款单号（对外） */
    private String refundNo;

    private Long memberId;

    /** 退款本金（分） */
    private Long refundAmount;

    /** 申请原因，供商户侧处理参考 */
    private String reason;

    /** 0 处理中 1 成功 2 失败 */
    private Integer status;

    /** 各充值单段退款的微信退款单号，分号分隔（与拆段顺序一致） */
    private String wxRefundIds;

    /** admin_user.id（商户端受理时记录，追责到人） */
    private Long operatorId;

    private String failReason;

    private LocalDateTime refundedAt;
}
