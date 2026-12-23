package com.dining.saas.module.pay.service;

import com.dining.saas.common.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.*;
import java.util.*;

/** Immutable credentials and beneficiary per activated route; old callbacks/refunds remain routable. */
@Service @RequiredArgsConstructor
public class PartnerPayRoutes {
    private final JdbcTemplate jdbc;
    private final ServiceProviderSettings settings;
    public MerchantPayConfig current(boolean lock){
        if(!settings.ready())throw unavailable();
        var rows=jdbc.query("SELECT r.* FROM partner_pay_route r JOIN merchant_pay_onboarding o ON o.merchant_id=r.merchant_id AND o.active_route_id=r.id WHERE r.merchant_id=? AND o.applyment_state='APPLYMENT_STATE_FINISHED' AND o.product_ready=1"+(lock?" FOR SHARE":""),this::map,TenantContext.getTenantId());
        if(rows.size()!=1)throw unavailable();var config=rows.get(0);if(!settings.authorized(config.getMchId())||!settings.getMchId().equals(config.getSpMchId())||!settings.getAppid().equals(config.getAppid()))throw unavailable();return config;
    }
    public MerchantPayConfig original(PaymentOrder payment){
        if(!Objects.equals(payment.getMerchantId(),TenantContext.getTenantId()))throw unavailable();
        var rows=jdbc.query("SELECT * FROM partner_pay_route WHERE merchant_id=? AND id=?",this::map,TenantContext.getTenantId(),payment.getProviderRouteId());
        if(rows.size()!=1)throw unavailable();var cfg=rows.get(0);PaymentRouting.requireMatch(payment,cfg);return cfg;
    }
    /** Exact unguessable callback token, before tenant exists; never lists credentials. */
    public MerchantPayConfig byNotifyToken(String token){
        if(token==null||!token.matches("sp_[0-9a-f]{48}"))return null;
        var rows=jdbc.query("SELECT * FROM partner_pay_route WHERE notify_token=?",this::map,token);return rows.size()==1?rows.get(0):null;
    }
    private MerchantPayConfig map(ResultSet rs,int n)throws SQLException{
        var c=new MerchantPayConfig();c.setId(rs.getLong("id"));c.setMerchantId(rs.getLong("merchant_id"));c.setProviderRouteId(rs.getLong("id"));
        c.setPaymentMode("PARTNER");c.setSpMchId(rs.getString("sp_mchid"));c.setMchId(rs.getString("sub_mchid"));c.setAppid(rs.getString("appid"));
        c.setApiV3KeyEnc(rs.getBytes("api_v3_key_enc"));c.setPrivateKeyEnc(rs.getBytes("private_key_enc"));c.setCertSerialNo(rs.getString("cert_serial"));
        c.setWechatPublicKey(rs.getString("wechat_public_key"));c.setWechatSerial(rs.getString("wechat_serial"));c.setNotifyToken(rs.getString("notify_token"));
        c.setStatus(1);c.setChannel("wechat");c.setVersion(1L);c.setActiveVersion(1L);c.setValidationSource("WECHAT_SERVICE_PROVIDER");return c;
    }
    private static BizException unavailable(){return new BizException(ResultCode.PAY_CONFIG_INVALID,"商户收款尚未完成开通或原交易通道不可用");}
}
