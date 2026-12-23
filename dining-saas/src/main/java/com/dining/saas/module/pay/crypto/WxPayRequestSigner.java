package com.dining.saas.module.pay.crypto;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * 微信支付 v3 请求签名（{@code Authorization} 头）。
 *
 * <p>待签串固定五行，每行结尾都有换行（<b>包括最后一行</b>）：
 * <pre>
 *   HTTP方法\nURL路径\n时间戳\n随机串\n请求体\n
 * </pre>
 * 少一个换行就是 401，这是对接时最常卡住的地方。
 *
 * <p>用的是<b>商户 API 证书的私钥</b>（不是平台证书）—— 与回调验签方向相反，别搞混：
 * <ul>
 *   <li>我们请求微信：用商户私钥<b>签名</b>；</li>
 *   <li>微信回调我们：用平台证书公钥<b>验签</b>。</li>
 * </ul>
 */
public final class WxPayRequestSigner {

    private static final String AUTH_PREFIX = "WECHATPAY2-SHA256-RSA2048 ";

    private WxPayRequestSigner() {
    }

    public static String authorization(String mchId, String serialNo, String privateKeyPem,
                                       String method, String urlPath, String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = randomNonce();
        String message = method + "\n" + urlPath + "\n" + timestamp + "\n" + nonce + "\n"
                + (body == null ? "" : body) + "\n";
        String signature = sign(loadPrivateKey(privateKeyPem), message);
        return AUTH_PREFIX
                + "mchid=\"" + mchId + "\","
                + "nonce_str=\"" + nonce + "\","
                + "signature=\"" + signature + "\","
                + "timestamp=\"" + timestamp + "\","
                + "serial_no=\"" + serialNo + "\"";
    }

    /**
     * 小程序调起支付的 {@code paySign}。
     *
     * <p>待签串是四行（<b>同样每行都带换行</b>）：
     * {@code appId\ntimeStamp\nnonceStr\npackage\n}，其中 package 是
     * {@code "prepay_id=xxx"} 整体。注意这里字段名是驼峰 {@code appId}（不是 {@code appid}），
     * 与下单报文里的 {@code appid} 不同 —— 写错就是"签名错误，请重试"。
     */
    public static String signPrepay(String appid, String timeStamp, String nonceStr,
                                    String prepayId, String privateKeyPem) {
        String message = appid + "\n" + timeStamp + "\n" + nonceStr + "\n"
                + "prepay_id=" + prepayId + "\n";
        return sign(loadPrivateKey(privateKeyPem), message);
    }

    public static String randomNonce() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static String sign(PrivateKey key, String message) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(key);
            sig.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception e) {
            throw new IllegalStateException("请求签名失败，请检查商户私钥: " + e.getMessage(), e);
        }
    }

    /** 解析 PKCS#8 私钥 PEM */
    public static PrivateKey loadPrivateKey(String pem) {
        try {
            String base64 = pem
                    .replaceAll("-----(BEGIN|END)[A-Z ]+-----", "")
                    .replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw new IllegalArgumentException("商户私钥 PEM 无法解析（需要 PKCS#8）: " + e.getMessage(), e);
        }
    }
}
