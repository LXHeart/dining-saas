package com.dining.saas.module.order.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.MoneyMath;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderPayment;

import java.util.Arrays;
import java.util.List;

/** Validate the order's payment snapshot, never the member account's permitted debt balances. */
public final class OrderPaymentLedger {
    private OrderPaymentLedger() { }

    public static void requireConserved(Order order, List<OrderPayment> payments) {
        long[] expected = {0, amount(order.getWxpayAmount()), amount(order.getStoredPrincipalAmount()),
                amount(order.getStoredGiftAmount()), amount(order.getPointAmount()), amount(order.getCashAmount())};
        long[] actual = new long[6];
        for (OrderPayment payment : payments) {
            Integer channel = payment.getPayChannel();
            if (channel == null || channel < 1 || channel > 5 || payment.getAmount() == null
                    || payment.getAmount() < 0) throw invalid();
            actual[channel] = checkedSum(actual[channel], payment.getAmount());
        }
        long origin = amount(order.getOriginAmount()), discount = amount(order.getDiscountAmount());
        long payable = amount(order.getPayAmount());
        if (origin < 0 || discount < 0 || payable < 0 || discount > origin
                || !Arrays.equals(expected, actual) || checkedSum(expected) != payable
                || payable != origin - discount) throw invalid();
    }

    private static long amount(Long value) { return value == null ? 0 : value; }

    private static long checkedSum(long... values) {
        try { return MoneyMath.add(values); }
        catch (BizException invalidAmount) { throw invalid(); }
    }

    private static BizException invalid() {
        return new BizException(ResultCode.ORDER_STATUS_INVALID, "原支付渠道或金额不守恒，待核对");
    }
}
