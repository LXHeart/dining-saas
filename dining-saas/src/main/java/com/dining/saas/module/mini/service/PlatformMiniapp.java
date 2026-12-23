package com.dining.saas.module.mini.service;

import com.dining.saas.common.*;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.pay.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** One application owned by the platform. No tenant can supply or override its credentials. */
@Component
public class PlatformMiniapp {
    private final String appid;
    private final byte[] secret;
    public PlatformMiniapp(@Value("${dining.mini.platform-appid:}") String appid,
                           @Value("${dining.mini.platform-app-secret:}") String secret, SecretCipher cipher) {
        this.appid = appid == null ? "" : appid.trim();
        this.secret = secret == null || secret.isBlank() ? null : cipher.encryptString(secret);
    }
    public boolean ready() { return appid.matches("wx[0-9a-fA-F]{16}") && secret != null; }
    public MerchantMiniapp application(Long tenant) {
        if (!ready()) throw new BizException(3013, "平台小程序尚未配置完成，请联系平台");
        MerchantMiniapp app = new MerchantMiniapp();
        app.setAppid(appid); app.setAppSecretEnc(secret.clone()); app.setAuthStatus(1);
        app.setMerchantId(tenant);
        return app;
    }
    public MerchantMiniapp require(String requested, Long tenant) {
        if (requested == null || requested.isBlank()) throw new BizException(ResultCode.PARAM_MISSING, "缺少平台应用标识");
        MerchantMiniapp app = application(tenant);
        if (!appid.equals(requested)) throw new BizException(ResultCode.FORBIDDEN, "小程序应用不匹配，请重新扫码进入");
        return app;
    }
}
