package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 订单（{@code `order`} —— 表名是 MySQL 保留字，必须加反引号）。
 *
 * <p>金额拆成七段，是为了<b>组合支付退款能按比例分摊</b>。
 * 少记任何一段，退款时都算不对。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("`order`")
public class Order extends BaseEntity {

    private Long shopId;
    private Long sessionId;
    private Long tableId;
    /** NULL = 非会员买单 */
    private Long memberId;
    /** Immutable customer owner, separate from membership and staff attribution. */
    private Long customerId;
    /** IF016 creation-time calendar evidence; null on historical orders. */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy=com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER)
    private String tradingSnapshotJson;

    /** 对外唯一标识，禁止暴露自增主键 */
    private String orderNo;

    /** 0待支付 1已支付 2制作中 3已完成 4已取消 5退款中 6已退款 */
    private Integer status;

    private Long originAmount;
    private Long discountAmount;
    private Long pointAmount;
    private Long storedPrincipalAmount;
    private Long storedGiftAmount;
    private Long wxpayAmount;
    private Long cashAmount;
    /** = point + stored_principal + stored_gift + wxpay + cash */
    private Long payAmount;

    /** 本单占用的券号（下单核销、取消释放、全额退款收回的依据，R08） */
    private String couponNo;

    private String remark;
    private Long createdBy;

    private LocalDateTime paidAt;
    private LocalDateTime completedAt;

    /**
     * 权威支付截止（transient，不落库）：仅待支付单（status=0）有值，推导与超时取消任务
     * 同一份代码（{@code OrderService.payDeadlineOf} —— 有支付单取
     * {@code payment_order.expire_at}，否则 created_at+15min）。create 响应里
     * = 建单时刻+15min：该响应的 createdAt 由 DB 填充恒为 null，payDeadline
     * 是其中唯一的支付窗口事实（恢复确认页倒计时，D-FIX-03）。其他状态一律 null。
     */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private LocalDateTime payDeadline;
    /** Original point award rule and outcome, written atomically at payment. */
    private String rewardSnapshotJson;
}
