package com.dining.saas.module.platform.wxcomponent.gateway;

import com.dining.saas.module.platform.wxcomponent.crypto.WxComponentCrypto;

/**
 * 网关的本地算法公共部分：验签、解密、加密、{@code component_verify_ticket} 缓存。
 *
 * <p>验签/解密不依赖网络，stub 与 http 两个实现共用同一份逻辑 ——
 * 分叉只应出现在真正出网的地方（{@code exchangeAuthToken}），
 * 否则「stub 下验签通过、http 下验签失败」这种差异没法排查。
 */
public abstract class BaseWxComponentGateway implements WxComponentGateway {

    private final String componentAppId;
    private final String token;
    private final String encodingAesKey;

    /** 票据是平台级单例数据，最近一次推送即有效值 */
    private volatile String ticket;

    protected BaseWxComponentGateway(String componentAppId, String token, String encodingAesKey) {
        this.componentAppId = componentAppId;
        this.token = token;
        this.encodingAesKey = encodingAesKey;
    }

    @Override
    public boolean verifySignature(String signature, String timestamp, String nonce,
                                   String encrypt) {
        return WxComponentCrypto.verifySignature(token, signature, timestamp, nonce, encrypt);
    }

    @Override
    public String decryptMessage(String encrypt) {
        return WxComponentCrypto.decrypt(encodingAesKey, encrypt, componentAppId);
    }

    @Override
    public String encryptMessage(String plainXml) {
        return WxComponentCrypto.encrypt(encodingAesKey, plainXml, componentAppId);
    }

    @Override
    public void saveTicket(String ticket) {
        this.ticket = ticket;
    }

    @Override
    public String currentTicket() {
        return ticket;
    }

    protected String componentAppId() {
        return componentAppId;
    }
}
