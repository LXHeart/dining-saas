package com.dining.saas.module.mini.gateway;

/**
 * 微信小程序码网关：{@code POST /wxa/getwxacodeunlimit}（getUnlimited），
 * F-05 桌码物料代生成的出码通道（api-contract 1.30.0 IF-SF-018）。
 *
 * <p>抽成接口的理由与 {@link WxLoginGateway} 相同：
 * <ol>
 *   <li>第三方平台代开发下每个商户一套 appid，凭证必须显式传入，不能用官方 SDK 单例配置；</li>
 *   <li>出码链路必须能脱离真实网络被测试 —— 单桌/批量物料、部分失败不整批作废
 *       这些分支如果只能靠真调微信来测，那就永远不会被测。</li>
 * </ol>
 *
 * <p>两态开关 {@code dining.qrcode.gateway}：{@code stub}（缺省，matchIfMissing）/
 * {@code http}，独立于 {@code dining.mini.gateway}（per-capability 网关开关先例：
 * pay/mini 分离）。stub 只服务测试与本地环境，生产 profile 由 {@code ProdConfigGuard}
 * 强制必须配 http —— stub 物料是<b>可印刷的假码</b>，产品完整性风险高于登录 stub，
 * 不允许静默退到占位物料。实现选择见 {@code QrCodeGatewayConfig}。
 *
 * <p>凭据复用 {@link WxLoginGateway.AppCredential}（appid + appSecret AES-GCM 密文，
 * 明文不出网关）；access_token 内存缓存 + 提前过期 + 40001/42001 失效重取一次，
 * 与 {@code HttpWxLoginGateway} 同款先例。限频护栏（逐桌串行 + 同 (appid, scene, page)
 * 短 TTL 进程内缓存码图字节 + 单次 200 桌上限）在调用方与本网关内实现，不落库。
 */
public interface WxQrCodeGateway {

    /** 微信侧「生成配额/频次耗尽」错误码 —— 批量 manifest 归 WXACODE_RATE_LIMITED */
    String ERR_RATE_LIMITED = "45009";

    /**
     * 微信侧错误（如 45009 生成配额耗尽、41030 page 不存在、40097 参数非法）。
     * 调用方按 code 映射：单桌 → 3018 通道失败；批量 → manifest reason 短码
     * （45009 → WXACODE_RATE_LIMITED，其余 → WXACODE_ERROR）。
     *
     * <p>实现约定（AD-11 / security-02 固化）：异常文本<b>永不携带请求 URL</b>
     * （access_token/secret 走 URL query 是微信官方协议形态，进异常/日志即凭据
     * 落盘）；网关侧日志只允许 appid 与 scene 前 6 位。
     */
    class WxQrCodeException extends RuntimeException {
        private final String code;

        public WxQrCodeException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    /**
     * 生成不限制数量小程序码。
     *
     * @param app   商户小程序凭证（appid + appSecret 密文；密文解密只发生在真实网关内部）
     * @param scene 桌码（dining_table.qr_token，≤32 字符；本域传入 16 位随机串）
     * @param page  桌码入口页路径 —— 服务端配置解析，<b>不接受客户端指定</b>
     * @return 码图 PNG 字节（微信成功响应为二进制图片；errcode 非 0 时 JSON，此处已归一为异常）
     * @throws WxQrCodeException 微信侧错误 / 网络未知（stub 实现不抛此异常）
     */
    byte[] getUnlimited(WxLoginGateway.AppCredential app, String scene, String page);
}
