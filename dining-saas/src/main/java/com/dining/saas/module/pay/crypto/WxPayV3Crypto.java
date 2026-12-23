package com.dining.saas.module.pay.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Base64;

/**
 * 微信支付 v3 的加解密与验签 —— <b>纯 JDK 实现，不引官方 SDK</b>。
 *
 * <p>不引 SDK 是有意为之：路径 A 下每个商户一套密钥，
 * SDK 的单例配置模型（全局 {@code RSAPublicKey} / {@code APIv3Key}）正好是这里最不需要的东西，
 * 硬套上去反而要为每个商户建一套 Config，还得自己维护缓存，绕一圈又回来了。
 *
 * <p>两块内容：
 * <ul>
 *   <li>{@link #decryptAesGcm} —— 解密回调 {@code resource}（AES-256-GCM，密钥是 APIv3 密钥）；</li>
 *   <li>{@link #verifyRsa} —— 验签回调（RSA-SHA256，公钥来自平台证书）。</li>
 * </ul>
 */
public final class WxPayV3Crypto {

    private static final String AES_ALGORITHM = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final String AES = "AES";

    private WxPayV3Crypto() {
    }

    /**
     * 解密回调资源对象。
     *
     * @param apiV3Key      APIv3 密钥（32 字节 ASCII）
     * @param associatedData {@code resource.associated_data}
     * @param nonce         {@code resource.nonce}
     * @param ciphertext    {@code resource.ciphertext}（Base64）
     */
    public static String decryptAesGcm(String apiV3Key, String associatedData,
                                       String nonce, String ciphertext) {
        return new String(decryptAesGcmBytes(apiV3Key, associatedData, nonce, ciphertext),
                StandardCharsets.UTF_8);
    }

    /** 同上，返回字节。加密侧（测试/自测工具）也复用同一套参数 */
    public static byte[] decryptAesGcmBytes(String apiV3Key, String associatedData,
                                            String nonce, String ciphertext) {
        try {
            SecretKeySpec key = new SecretKeySpec(
                    apiV3Key.getBytes(StandardCharsets.UTF_8), AES);
            Cipher cipher = Cipher.getInstance(AES_ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(GCM_TAG_BITS, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            return cipher.doFinal(Base64.getDecoder().decode(ciphertext));
        } catch (Exception e) {
            throw new IllegalStateException("回调解密失败，请核对 APIv3 密钥: " + e.getMessage(), e);
        }
    }

    /** 加密（与解密对称，供测试和自测工具构造回调报文） */
    public static String encryptAesGcm(String apiV3Key, String associatedData,
                                       String nonce, String plaintext) {
        try {
            SecretKeySpec key = new SecretKeySpec(apiV3Key.getBytes(StandardCharsets.UTF_8), AES);
            Cipher cipher = Cipher.getInstance(AES_ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key,
                    new GCMParameterSpec(GCM_TAG_BITS, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(
                    cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("加密失败: " + e.getMessage(), e);
        }
    }

    /** 回调时间戳容差（秒）：微信官方建议拒收 ±5 分钟外的回调（重放纵深防御） */
    private static final long NOTIFY_TIMESTAMP_TOLERANCE_SECONDS = 300;

    /**
     * 验签。待签串固定是 {@code timestamp\nnonce\nbody\n} ——
     * 少一个换行就验不过，这是最常踩的坑。
     *
     * <p>除签名外还校验时间戳新鲜度：超出 ±300 秒按验签失败处理。
     * 只验签名不验时间，截获的合法报文可以被无限期重放。
     */
    public static boolean verifyRsa(PublicKey platformKey, String signatureB64,
                                    String timestamp, String nonce, String body) {
        if (platformKey == null || !timestampFresh(timestamp)) {
            return false;
        }
        try {
            String message = timestamp + "\n" + nonce + "\n" + body + "\n";
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(platformKey);
            sig.update(message.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(signatureB64));
        } catch (Exception e) {
            return false;
        }
    }

    /** 时间戳可解析且落在当前时间 ±300s 窗口内 */
    static boolean timestampFresh(String timestamp) {
        try {
            long ts = Long.parseLong(timestamp);
            return Math.abs(System.currentTimeMillis() / 1000 - ts)
                    <= NOTIFY_TIMESTAMP_TOLERANCE_SECONDS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 解析 PEM 文本里的公钥。两种都支持：
     * <ul>
     *   <li>平台证书 {@code -----BEGIN CERTIFICATE-----}（真实环境）；</li>
     *   <li>RSA 公钥 {@code -----BEGIN PUBLIC KEY-----}（便于测试与自建网关）。</li>
     * </ul>
     */
    public static PublicKey parsePem(String pem) {
        String base64 = pem
                .replaceAll("-----(BEGIN|END)[A-Z ]+-----", "")
                .replaceAll("\\s", "");
        try {
            X509Certificate cert = (X509Certificate)
                    java.security.cert.CertificateFactory.getInstance("X.509")
                            .generateCertificate(new java.io.ByteArrayInputStream(
                                    Base64.getDecoder().decode(base64)));
            return cert.getPublicKey();
        } catch (Exception ignored) {
            // 不是证书，按裸公钥再试一次
        }
        try {
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw new IllegalArgumentException("平台证书 PEM 无法解析: " + e.getMessage(), e);
        }
    }
}
