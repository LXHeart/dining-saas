package com.dining.saas.module.platform.wxcomponent.gateway;

import lombok.extern.slf4j.Slf4j;

/**
 * 测试用的假开放平台网关（{@code dining.wx.component-gateway=stub} 时启用）。
 *
 * <p>与 {@code StubWxPayGateway} 同一思路：验签/解密是本地算法，照常工作 ——
 * 「假签名必须被拒」这条安全底线在 stub 下同样要能测；
 * 只有出网换令牌这一步返回确定性假数据，测试不依赖真实网络。
 *
 * <p>约定的假数据：授权码以 {@code fail-} 开头时模拟交换失败（测错误分支）；
 * 否则 appid 固定为 {@code wx-stub-authorizer}、refresh_token 按 authCode 派生。
 */
@Slf4j
public class StubWxComponentGateway extends BaseWxComponentGateway {

    /** 测试里预先登记到 merchant_miniapp 的授权方小程序 appid */
    public static final String STUB_AUTHORIZER_APPID = "wx-stub-authorizer";

    public StubWxComponentGateway(String componentAppId, String token, String encodingAesKey) {
        super(componentAppId, token, encodingAesKey);
    }

    @Override
    public AuthToken exchangeAuthToken(String authCode) {
        if (authCode == null || authCode.isBlank()) {
            throw new IllegalStateException("授权码为空");
        }
        if (authCode.startsWith("fail-")) {
            throw new IllegalStateException("开放平台返回错误: invalid auth_code (stub)");
        }
        log.info("stub component gateway: exchange auth code {}", authCode);
        return new AuthToken(STUB_AUTHORIZER_APPID, "stub-refresh-token-" + authCode);
    }
}
