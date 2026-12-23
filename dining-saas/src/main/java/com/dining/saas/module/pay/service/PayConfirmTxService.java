package com.dining.saas.module.pay.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.module.marketing.service.PaidCardService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 支付回调的原子确认（R02）。
 *
 * <p>修复前的问题：{@code markPaidByPaymentNo}（自动提交）与业务确认（独立事务）
 * 是两步 —— 中间进程一崩，支付单已置 1、业务没确认；微信重推时 markPaid 影响 0 行
 * 被判为重复提前返回，业务永远补不上。充值/购卡分支连轮询兜底都没有。
 *
 * <p>修复后的结构：<b>单事务内完成「支付单置 1 + 业务确认」</b>：
 * <ol>
 *   <li>markPaid 0→1 照旧做条件更新（幂等），但与业务确认同事务 ——
 *       业务抛异常整体回滚，支付单回到 0，微信下次重推就是天然的恢复机制；</li>
 *   <li>markPaid 影响 0 行（已付）时<b>仍然分发业务确认</b>：各业务自带幂等闸门
 *       （casMarkPaid / markCredited），重复分发安全 —— 这正是历史卡壳单的治愈路径；</li>
 *   <li>支付单已关闭(2)：店员结账撞在途支付，标记人工核账，不自动动作；</li>
 *   <li><b>迟到支付撞已取消订单</b>：不再静默忽略 —— 预占补偿退款单
 *       （{@code refund_order} status=0），由退款重试任务原路退回（回调事务内不做外部调用）。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayConfirmTxService {

    public enum Outcome { CONFIRMED, DUPLICATE, CLOSED_NEED_MANUAL, REFUND_LATE_PAYMENT }

    private final PaymentOrderMapper paymentOrderMapper;
    private final OrderMapper orderMapper;
    private final OrderService orderService;
    private final StoredValueService storedValueService;
    private final PaidCardService paidCardService;
    private final RefundService refundService;
    private final com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper notifyLogMapper;

    /**
     * 单事务确认：支付单置 1 + 按业务单号前缀分发确认（O 订单 / RC 充值 / PC 购卡）。
     *
     * @return 处理结果，供回调入口决定 fillResult 与 Ack
     */
    @Transactional(rollbackFor = Exception.class)
    public Outcome confirmPaidInTx(PaymentOrder po, String transactionId) {
        return confirmPaidInTx(po,transactionId,null);
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome confirmPaidInTx(PaymentOrder po, String transactionId, Long verifiedNotifyLogId) {
        String businessNo = po.getOrderNo();
        boolean isOrder = !businessNo.startsWith(StoredValueService.RECHARGE_NO_PREFIX)
                && !businessNo.startsWith(PaidCardService.ORDER_NO_PREFIX);
        // Use the same order -> payment lock order as prepay/settle/cancel.
        Order order = isOrder ? orderMapper.lockByOrderNo(businessNo) : null;
        if (isOrder && order == null) throw new BizOrderMissing(businessNo);
        PaymentOrder current = paymentOrderMapper.lockByPaymentNo(po.getPaymentNo());
        if (current == null) throw new BizOrderMissing(businessNo);
        if (Integer.valueOf(2).equals(current.getStatus())) {
            paymentOrderMapper.recordObservedPayment(po.getPaymentNo(), transactionId);
            return lateConflict(current,transactionId,verifiedNotifyLogId);
        }
        if (isOrder && !Integer.valueOf(0).equals(order.getStatus()) && !Integer.valueOf(4).equals(order.getStatus())
                && java.util.List.of(1,3,4).contains(current.getStatus())
                && transactionId.equals(current.getWxTransactionId()) && nvl(order.getCashAmount())==0
                && nvl(order.getWxpayAmount())==nvl(current.getAmount())) {
            return Outcome.DUPLICATE;
        }
        if (isOrder && !Integer.valueOf(4).equals(order.getStatus())
                && (nvl(order.getCashAmount()) > 0 || nvl(order.getWxpayAmount()) != nvl(current.getAmount())
                || (!Integer.valueOf(0).equals(order.getStatus()) && !Integer.valueOf(1).equals(current.getStatus())))) {
            paymentOrderMapper.markPaidByPaymentNo(po.getPaymentNo(), transactionId);
            paymentOrderMapper.recordObservedPayment(po.getPaymentNo(), transactionId);
            return lateConflict(current,transactionId,verifiedNotifyLogId);
        }
        if (current.getWxTransactionId()!=null && !current.getWxTransactionId().equals(transactionId)) {
            return lateConflict(current,transactionId,verifiedNotifyLogId);
        }
        int n = paymentOrderMapper.markPaidByPaymentNo(po.getPaymentNo(), transactionId);

        String bizNo = po.getOrderNo();
        if (bizNo.startsWith(StoredValueService.RECHARGE_NO_PREFIX)) {
            storedValueService.confirmRechargePaid(bizNo, transactionId);
        } else if (bizNo.startsWith(PaidCardService.ORDER_NO_PREFIX)) {
            paidCardService.confirmPaid(bizNo);
        } else {
            Outcome branch = confirmOrderPaid(bizNo, transactionId);
            if (branch != null) {
                return branch;
            }
        }
        return n > 0 ? Outcome.CONFIRMED : Outcome.DUPLICATE;
    }

    /**
     * 订单分支：待支付走正常销账；已取消走显式补偿（R02）。
     *
     * @return REFUND_LATE_PAYMENT（已取消的补偿分支）；null = 常规路径，由调用方按 markPaid 行数定夺
     */
    private Outcome confirmOrderPaid(String orderNo, String transactionId) {
        Order order = orderMapper.lockByOrderNo(orderNo);
        if (order == null) {
            throw new BizOrderMissing(orderNo);
        }
        if (Integer.valueOf(4).equals(order.getStatus())) {
            // 迟到支付：订单已取消（储值已解冻、积分已退），这笔微信收款必须退回去，
            // 不能静默吞掉 —— 预占补偿退款单，外部退款由重试任务执行
            log.error("★ late payment for CANCELED order: orderNo={}, tx={}, amount={}",
                    orderNo, transactionId, order.getWxpayAmount());
            PaymentOrder po = paymentOrderMapper.findByOrderNo(orderNo);
            if (po != null && nvl(po.getAmount()) > 0) {
                refundService.createLatePaymentRefund(order, po);
                return Outcome.REFUND_LATE_PAYMENT;
            }
            return Outcome.CONFIRMED;
        }
        orderService.confirmPaid(orderNo, transactionId);
        return null;
    }

    private Outcome lateConflict(PaymentOrder payment, String transactionId, Long logId) {
        if (logId != null && notifyLogMapper.markLatePaymentConflict(logId,payment.getMerchantId(),payment.getOrderNo(),
                payment.getPaymentNo(),transactionId,nvl(payment.getAmount())) != 1) {
            throw new IllegalStateException("可信支付异常记录无法持久保存");
        }
        return Outcome.CLOSED_NEED_MANUAL;
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }

    /** 订单缺失是数据一致性问题，抛出让事务回滚、微信重推 */
    static final class BizOrderMissing extends RuntimeException {
        BizOrderMissing(String orderNo) {
            super("订单不存在: " + orderNo);
        }
    }
}
