package com.dining.saas.module.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Objects;

/** For transactions that change session totals: session before order, matching
 * table merge/close. Never acquire another parent after discovering a moved order. */
@Component @RequiredArgsConstructor
public class SessionOrderLock {
    private final OrderMapper orders;
    private final DiningSessionMapper sessions;
    public Order lock(String orderNo) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Session/order locking requires an active transaction");
        Order before=orders.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo,orderNo));
        if(before==null) throw new BizException(ResultCode.FORBIDDEN,"订单不存在或不可见");
        if(before.getSessionId()!=null) {
            var session=sessions.lockById(before.getSessionId());
            if(session==null || !Objects.equals(session.getMerchantId(),before.getMerchantId())
                    || !Objects.equals(session.getShopId(),before.getShopId()))
                throw new BizException(ResultCode.FORBIDDEN,"订单会话归属不一致，请核对");
        }
        Order current=orders.lockByOrderNo(orderNo);
        if(current==null || !Objects.equals(before.getSessionId(),current.getSessionId())
                || !Objects.equals(before.getShopId(),current.getShopId()))
            throw new BizException(3014,"订单会话已变更，请按原业务号重新加载");
        return current;
    }
}
