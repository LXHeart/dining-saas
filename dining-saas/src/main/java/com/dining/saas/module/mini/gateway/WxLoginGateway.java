package com.dining.saas.module.mini.gateway;

/**
 * 微信登录网关：{@code wx.login} 的 code 换 openid（code2Session）与
 * 手机号快速验证 code 换手机号。
 *
 * <p>抽成接口的理由与 {@code WxPayGateway} 相同：
 * <ol>
 *   <li><b>第三方平台代开发下每个商户一套 appid</b>，调用必须显式带 appid，
 *       不能用官方 SDK 的单例配置；</li>
 *   <li><b>登录链路必须能脱离真实网络被测试</b> ——
 *       注册、冻结、刷新这些分支如果只能靠真调微信来测，那就永远不会被测。</li>
 * </ol>
 *
 * <p>真实实现是 {@link HttpWxLoginGateway}（直连模式，显式配
 * {@code dining.mini.gateway=http} 启用）；stub 只服务测试与本地环境，
 * 生产 profile 拒绝 stub（见 {@code ProdConfigGuard}，R11）。
 */
public interface WxLoginGateway {

    /** code2Session 结果。unionid 需绑定开放平台才有，通常为 null */
    record Session(String openid, String unionid) {
    }

    /**
     * 调用微信接口的凭证：appid + appSecret 密文（AES-GCM，
     * {@code merchant_miniapp.app_secret_enc} 原样带过来）。
     *
     * <p>传密文不传明文：解密只在真实网关（{@code HttpWxLoginGateway}）内部发生，
     * 明文不出网关；stub 实现只读 appid。第三方平台模式多一个
     * component_access_token 维度，届时扩展本 record，调用方签名不变。
     */
    record AppCredential(String appid, byte[] appSecretEnc) {

        public static AppCredential of(String appid, byte[] appSecretEnc) {
            return new AppCredential(appid, appSecretEnc);
        }
    }

    /** 微信返回的错误（如 40029 code 无效、40163 code 已被使用） */
    class WxLoginException extends RuntimeException {
        private final String code;

        public WxLoginException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    /**
     * {@code wx.login} 的 code 换 openid / unionid。
     *
     * <p>code 是一次性的，重复使用微信侧会报错 —— 幂等不在这里做，
     * 由会员唯一键 {@code (merchant_id, openid)} 兜底。
     */
    Session code2Session(AppCredential app, String code);

    /**
     * {@code <button open-type="getPhoneNumber">} 的 code 换明文手机号。
     *
     * <p>解密在微信侧完成，服务端拿到即密文入库（AES），<b>明文不落库、不回显</b>，
     * 展示一律掩码（清单 1.1 说明）。
     */
    String getPhoneNumber(AppCredential app, String code);
}
