package com.dining.saas.module.pay.service;

import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.Objects;

/** Trusted dining notices serialize with original-order aftercare and shop archive.
 * Signature/decryption precede this service. No tenant admission or external IO here. */
@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,timeout=10,rollbackFor=Exception.class)
public class DiningPaymentNoticeTx {
    private final OrderMapper orders;
    private final PaymentOrderMapper payments;
    private final WxpayNotifyLogMapper logs;
    private final PayConfirmTxService confirmation;

    /** Persist the trusted pending fact before business confirmation, so failure remains discoverable. */
    public void bind(PaymentOrder verified,String transaction,long amount,long logId){
        PaymentOrder current=lockParents(verified);
        if(transaction==null||transaction.isBlank()||amount<=0||!Objects.equals(current.getAmount(),amount))throw invalid();
        WxpayNotifyLog log=logs.lockById(logId);
        if(log==null||!Objects.equals(log.getMerchantId(),current.getMerchantId())||!Integer.valueOf(1).equals(log.getNotifyType())
                ||!Integer.valueOf(1).equals(log.getDecryptStatus()))throw invalid();
        if(log.getBizOrderNo()!=null&&!bound(log,current,transaction,amount))throw invalid();
        if(logs.fillTrustedPayment(logId,current.getMerchantId(),current.getOrderNo(),current.getPaymentNo(),transaction,amount,null)!=1)throw invalid();
    }

    public PayConfirmTxService.Outcome confirm(PaymentOrder verified,String transaction,long logId,String event,String resource){
        PaymentOrder current=lockParents(verified);
        requireBound(logId,current,transaction);
        var outcome=confirmation.confirmPaidInTx(current,transaction,logId);
        int status=switch(outcome){case CLOSED_NEED_MANUAL->2;case DUPLICATE->3;default->1;};
        String message=switch(outcome){case CLOSED_NEED_MANUAL->"真实付款与订单收款状态冲突，请按原支付单人工核账";case REFUND_LATE_PAYMENT->"迟到支付已生成原路退款申请";case DUPLICATE->"重复通知，已忽略（支付已确认）";default->null;};
        if(logs.fillResult(logId,current.getMerchantId(),event,resource,1,status,message)!=1)throw invalid();
        return outcome;
    }

    /** Called after confirmation rolled back; original trusted binding is retained. */
    public void failed(PaymentOrder verified,String transaction,long logId,String event,String resource,String error){
        PaymentOrder current=lockParents(verified);requireBound(logId,current,transaction);
        if(logs.fillResult(logId,current.getMerchantId(),event,resource,1,2,error)!=1)throw invalid();
    }

    private PaymentOrder lockParents(PaymentOrder verified){
        if(verified==null||!Objects.equals(TenantContext.peekTenantId(),verified.getMerchantId())||verified.getOrderNo()==null)throw invalid();
        var order=orders.lockByOrderNo(verified.getOrderNo());
        if(order==null||!Objects.equals(order.getMerchantId(),verified.getMerchantId()))throw invalid();
        var current=payments.lockByPaymentNo(verified.getPaymentNo());
        if(current==null||!Objects.equals(current.getMerchantId(),verified.getMerchantId())||!Objects.equals(current.getId(),verified.getId())
                ||!Objects.equals(current.getOrderNo(),verified.getOrderNo())||!Objects.equals(current.getMchId(),verified.getMchId())
                ||!Objects.equals(current.getAppid(),verified.getAppid())||!Objects.equals(current.getAmount(),verified.getAmount()))throw invalid();
        return current;
    }
    private void requireBound(long logId,PaymentOrder payment,String transaction){
        var log=logs.lockById(logId);
        if(log==null||!Integer.valueOf(1).equals(log.getNotifyType())||!Integer.valueOf(1).equals(log.getDecryptStatus())
                ||payment.getAmount()==null||!bound(log,payment,transaction,payment.getAmount()))throw invalid();
    }
    private boolean bound(WxpayNotifyLog log,PaymentOrder payment,String transaction,long amount){return Objects.equals(log.getMerchantId(),payment.getMerchantId())
            &&Objects.equals(log.getBizOrderNo(),payment.getOrderNo())&&Objects.equals(log.getPaymentNo(),payment.getPaymentNo())
            &&Objects.equals(log.getWxTransactionId(),transaction)&&Objects.equals(log.getVerifiedAmount(),amount);}
    private IllegalStateException invalid(){return new IllegalStateException("原订单与可信支付通知绑定无法核验");}
}
