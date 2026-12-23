package com.dining.saas.module.pay.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/** Trusted payment facts only. Raw callback bodies and payment credentials never leave this service. */
@Service
@RequiredArgsConstructor
public class PaymentAnomalyService {
    private final OrderMapper orderMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final PaymentOrderMapper paymentOrderMapper;
    private final WxpayNotifyLogMapper logMapper;

    public record Anomaly(Long notifyLogId, String paymentNo, String transactionId, long amount,
                          String mchId, String exceptionCode, LocalDateTime receivedAt, Integer processStatus) {}
    public record Result(String orderNo, List<Anomaly> records) {}

    public Result list(String orderNo) {
        var user=com.dining.saas.security.UserContext.get();
        scopes.resolve(user);
        if(!user.hasPermission("order:settle") && !user.hasPermission("order:refund"))
            throw new BizException(ResultCode.FORBIDDEN,"没有支付诊断查看权限");
        Long tenant=TenantContext.getTenantId();
        Order order=orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId,tenant).eq(Order::getOrderNo,orderNo));
        if (order==null) throw new BizException(ResultCode.FORBIDDEN,"订单不存在或不可见");
        scopes.requested(order.getShopId());
        List<WxpayNotifyLog> logs=logMapper.selectList(new LambdaQueryWrapper<WxpayNotifyLog>()
                .eq(WxpayNotifyLog::getMerchantId,tenant).eq(WxpayNotifyLog::getBizOrderNo,orderNo)
                .eq(WxpayNotifyLog::getDecryptStatus,1).eq(WxpayNotifyLog::getProcessStatus,2)
                .isNotNull(WxpayNotifyLog::getExceptionCode).isNotNull(WxpayNotifyLog::getVerifiedAmount)
                .isNotNull(WxpayNotifyLog::getWxTransactionId)
                .orderByAsc(WxpayNotifyLog::getReceivedAt).orderByAsc(WxpayNotifyLog::getId));
        return new Result(orderNo,logs.stream().map(log->{
            var payment=paymentOrderMapper.findByPaymentNo(log.getPaymentNo());
            return new Anomaly(log.getId(),log.getPaymentNo(),log.getWxTransactionId(),log.getVerifiedAmount(),
                    payment==null?null:payment.getMchId(),log.getExceptionCode(),log.getReceivedAt(),log.getProcessStatus());
        }).toList());
    }
}
