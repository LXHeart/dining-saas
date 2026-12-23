package com.dining.saas.module.platform.wxcomponent.gateway;

/**
 * 微信开放平台（第三方平台）网关。
 *
 * <p>与 {@code WxPayGateway} 一样的考虑：外部依赖必须能脱离真实网络被测试，
 * {@code dining.wx.component-gateway=stub} 时用假网关（参考 {@code dining.pay.gateway=stub}）。
 *
 * <p>两类能力：
 * <ul>
 *   <li><b>消息验签/解密</b>（N03/N05 推送进来）—— 纯本地算法，
 *       stub 与 http 实现完全一致（见 {@code BaseWxComponentGateway}）；</li>
 *   <li><b>换授权令牌</b>（N04/N05 authorized 事件）—— 真实环境要拿
 *       {@code component_verify_ticket} 先换 {@code component_access_token}
 *       再调 {@code api_query_auth}，这是外部调用，两边实现分叉。</li>
 * </ul>
 */
public interface WxComponentGateway {

    /** 用开放平台 token 验签（SHA1 字典序，见 {@code WxComponentCrypto}） */
    boolean verifySignature(String signature, String timestamp, String nonce, String encrypt);

    /** 解密推送密文（receiveid 校验本平台 appid） */
    String decryptMessage(String encrypt);

    /** 加密下行消息（当前链路应答明文 success，此方法供测试与后续主动下发） */
    String encryptMessage(String plainXml);

    /**
     * 保存 / 读取 {@code component_verify_ticket}。
     *
     * <p>微信每 10 分钟推一次（N03），它是换 {@code component_access_token} 的原料。
     * DDL 没有为它建表（本系统主线是路径 A 直连，第三方平台是配套），
     * 实现按内存保存：进程重启后等下一次推送（≤10 分钟）自愈，不阻塞回调应答。
     */
    void saveTicket(String ticket);
    String currentTicket();

    /** 授权令牌交换结果（N04/N05 authorized 事件） */
    record AuthToken(String appid, String authorizerRefreshToken) {
    }

    /**
     * 用授权码换授权方令牌。{@code authorizer_refresh_token} 只给一次 ——
     * 换到后必须立刻加密落库（{@code merchant_miniapp.refresh_token_enc}），
     * 丢了只能让商户重新授权。
     */
    AuthToken exchangeAuthToken(String authCode);
}
