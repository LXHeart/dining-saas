package com.dining.saas.module.pay.service;
import com.dining.saas.common.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import java.util.Objects;

/** Preserve payment identity across configuration changes, retries, callbacks and refunds. */
public final class PaymentRouting {
    private PaymentRouting(){}
    public static void snapshot(PaymentOrder p,MerchantPayConfig c){
        p.setPaymentMode(c.partner()?"PARTNER":"DIRECT");p.setProviderRouteId(c.getProviderRouteId());p.setSpMchId(c.getSpMchId());
    }
    public static void requireMatch(PaymentOrder p,MerchantPayConfig c){
        boolean partner="PARTNER".equals(p.getPaymentMode());
        if(partner!=c.partner() || !Objects.equals(p.getMchId(),c.getMchId()) || !Objects.equals(p.getAppid(),c.getAppid())
            || partner && (!Objects.equals(p.getProviderRouteId(),c.getProviderRouteId()) || !Objects.equals(p.getSpMchId(),c.getSpMchId())))
            throw new BizException(ResultCode.PAY_CONFIG_INVALID,"原支付收款主体或渠道不匹配，请核对原单");
    }
    public static String prepay(WxPayGateway gateway,MerchantPayConfig c,String key,WxPayGateway.JsapiOrder order){
        return c.partner()?gateway.partnerPrepay(c,order):gateway.jsapiPrepay(c.getMchId(),c.getCertSerialNo(),key,order);
    }
    public static RefundChannelResult refund(WxPayGateway gateway,MerchantPayConfig c,String key,WxPayGateway.RefundApply apply){
        return c.partner()?gateway.partnerRefund(c,apply):gateway.refund(c.getMchId(),c.getCertSerialNo(),key,apply);
    }
    public static RefundChannelResult queryRefund(WxPayGateway gateway,MerchantPayConfig c,String key,String number){
        return c.partner()?gateway.partnerQueryRefund(c,number):gateway.queryRefund(c.getMchId(),c.getCertSerialNo(),key,number);
    }
}
