package com.dining.saas.module.pay.service;

import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.mapper.MerchantPayConfigRequestMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** Trusted callbacks only: never uses an unactivated candidate, or employee authorization. */
@Service @RequiredArgsConstructor
public class PaymentCallbackCredentials {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private final SecretCipher cipher;
    private final MerchantPayConfigRequestMapper requests;
    public String decrypt(MerchantPayConfig cfg,String associatedData,String nonce,String ciphertext){
        if(!Objects.equals(cfg.getMerchantId(),TenantContext.getTenantId()) || !Integer.valueOf(1).equals(cfg.getStatus()))
            throw new IllegalStateException("支付配置不可用于回调");
        try{return decryptKey(cfg.getApiV3KeyEnc(),associatedData,nonce,ciphertext);}catch(RuntimeException ignored){}
        if(cfg.partner())throw new IllegalStateException("原服务商回调解密失败");
        for(var old:requests.historicalKeys(cfg.getMerchantId(),cfg.getId(),cfg.getMchId(),cfg.getAppid())){
            try{return decryptKey(old.getPreviousApiV3KeyEnc(),associatedData,nonce,ciphertext);}catch(RuntimeException ignored){}
        }
        throw new IllegalStateException("回调解密失败");
    }
    private String decryptKey(byte[] encrypted,String ad,String nonce,String ciphertext){
        return WxPayV3Crypto.decryptAesGcm(cipher.decryptToString(encrypted),ad,nonce,ciphertext);
    }
    public com.fasterxml.jackson.databind.JsonNode canonical(MerchantPayConfig cfg,com.fasterxml.jackson.databind.JsonNode plain,boolean payment){
        if(!cfg.partner())return plain;
        if(!cfg.getMchId().equals(plain.path("sub_mchid").asText())
            || !cfg.getSpMchId().equals(plain.path(payment?"sp_mchid":"mchid").asText())
            || payment && !cfg.getAppid().equals(plain.path("sp_appid").asText()))
            throw new IllegalStateException("服务商或特约商户身份不匹配");
        var normalized=((com.fasterxml.jackson.databind.node.ObjectNode)plain).deepCopy();normalized.put("mchid",cfg.getMchId());
        if(payment){normalized.put("appid",cfg.getAppid());var payer=normalized.path("payer");if(payer.isObject())((com.fasterxml.jackson.databind.node.ObjectNode)payer).put("openid",payer.path("sp_openid").asText());}
        return normalized;
    }
    public boolean validAt(WxpayPlatformCert cert,String timestamp){
        if(cert==null || cert.getEffectiveAt()==null || cert.getExpireAt()==null
                || !Objects.equals(cert.getMerchantId(),TenantContext.peekTenantId()) || !Integer.valueOf(1).equals(cert.getStatus()))return false;
        try {
            var signed=Instant.ofEpochSecond(Long.parseLong(timestamp)).atZone(ZONE).toLocalDateTime();
            return !signed.isBefore(cert.getEffectiveAt()) && signed.isBefore(cert.getExpireAt());
        }catch(RuntimeException invalid){return false;}
    }
}
