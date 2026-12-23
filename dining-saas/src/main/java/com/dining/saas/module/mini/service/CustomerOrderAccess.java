package com.dining.saas.module.mini.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.security.*;

public final class CustomerOrderAccess {
    private CustomerOrderAccess() {}
    public static boolean owns(Order order, Long legacyMemberId) {
        CurrentUser u = UserContext.get();
        if (u != null && u.getTokenType() == TokenType.CUSTOMER) {
            return java.util.Objects.equals(order.getMerchantId(), u.getMerchantId())
                    && (u.getUserId().equals(order.getCustomerId())
                    || (order.getCustomerId() == null && order.getCreatedBy() == null
                        && u.getMemberId() != null && u.getMemberId().equals(order.getMemberId())));
        }
        return order.getCustomerId() == null && legacyMemberId != null && legacyMemberId.equals(order.getMemberId());
    }
    public static LambdaQueryWrapper<Order> restrict(LambdaQueryWrapper<Order> q, Long legacyMemberId) {
        CurrentUser u = UserContext.get();
        if (u != null && u.getTokenType() == TokenType.CUSTOMER) {
            q.and(w -> {
                w.eq(Order::getCustomerId, u.getUserId());
                if (u.getMemberId() != null) w.or(v -> v.isNull(Order::getCustomerId)
                        .isNull(Order::getCreatedBy).eq(Order::getMemberId, u.getMemberId()));
            });
        } else {
            if (legacyMemberId == null) throw new BizException(ResultCode.UNAUTHORIZED);
            q.isNull(Order::getCustomerId).eq(Order::getMemberId, legacyMemberId);
        }
        return q;
    }
}
