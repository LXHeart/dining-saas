package com.dining.saas.module.pay.service;
import com.dining.saas.common.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Operator-owned configuration. Never bound from a merchant request or returned by an API. */
@Component @ConfigurationProperties(prefix="dining.pay.partner") @Getter @Setter
public class ServiceProviderSettings {
    private boolean enabled;
    private String mchId="", appid="", apiV3Key="", privateKey="", certificateSerial="";
    private String wechatPublicKey="", wechatSerial="", host="https://api.mch.weixin.qq.com";
    private String settlementId="", qualificationType="";
    /** Sub merchant -> operator evidence reference for verified JSAPI permission and this AppID binding. */
    private java.util.Map<String,String> productAuthorizations = new java.util.LinkedHashMap<>();
    /** Verified live, complete store scene evidence, keyed by current AppID:merchantId.
     * Without evidence the platform prepares screenshots, including for unpublished stores. */
    private java.util.Map<String,String> miniProgramLiveEvidence = new java.util.LinkedHashMap<>();
    public boolean requiresMiniProgramPics(long merchantId){
        String evidence=miniProgramLiveEvidence==null?null:miniProgramLiveEvidence.get(appid+":"+merchantId);
        return evidence==null||evidence.isBlank();
    }
    public boolean authorized(String sub){return sub!=null && productAuthorizations!=null && productAuthorizations.get(sub)!=null && !productAuthorizations.get(sub).isBlank();}
    public boolean ready(){return enabled && java.util.stream.Stream.of(mchId,appid,apiV3Key,privateKey,certificateSerial,wechatPublicKey,wechatSerial).allMatch(java.util.Objects::nonNull) && mchId.matches("[0-9]{5,32}") && appid.matches("wx[0-9a-fA-F]{16}")
        && apiV3Key.length()==32 && !privateKey.isBlank() && !certificateSerial.isBlank()
        && !wechatPublicKey.isBlank() && !wechatSerial.isBlank();}
    public MerchantPayConfig credentials(SecretCipher cipher){
        if(!ready())throw new BizException(3013,"平台服务商接入尚未配置完成，请联系平台");
        var c=new MerchantPayConfig();c.setPaymentMode("PARTNER");c.setSpMchId(mchId);c.setAppid(appid);
        c.setApiV3KeyEnc(cipher.encryptString(apiV3Key));c.setPrivateKeyEnc(cipher.encryptString(privateKey));c.setCertSerialNo(certificateSerial);
        c.setWechatPublicKey(wechatPublicKey);c.setWechatSerial(wechatSerial);return c;
    }
}
