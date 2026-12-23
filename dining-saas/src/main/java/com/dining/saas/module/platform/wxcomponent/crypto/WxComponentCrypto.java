package com.dining.saas.module.platform.wxcomponent.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 微信开放平台（第三方平台）消息加解密 —— <b>纯 JDK 实现，不引官方 SDK</b>。
 *
 * <p>与支付回调（{@code WxPayV3Crypto}，RSA + AES-GCM）是两套完全不同的体系：
 * 开放平台推送走的是老协议 ——
 * <b>SHA1 字典序验签 + AES-256-CBC 加密</b>，密钥是开放平台的
 * {@code EncodingAESKey}（43 位字符串，补 {@code =} 后 Base64 解出 32 字节）。
 *
 * <p>密文结构（解密后、去 PKCS7 补位前）：
 * <pre>
 *   random(16B) + msg_len(4B 网络字节序) + msg(明文，通常是 XML) + receiveid(appid)
 * </pre>
 * {@code receiveid} 必须校验 —— 推送给别人 appid 的消息混进来要能拦住。
 */
public final class WxComponentCrypto {

    private static final String AES = "AES";
    private static final String TRANSFORM = "AES/CBC/NoPadding";
    private static final int RECEIVE_ID_MAX = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WxComponentCrypto() {
    }

    /** 回调时间戳容差（秒）：与支付回调同一窗口，拒收 ±5 分钟外的推送（重放纵深防御） */
    private static final long NOTIFY_TIMESTAMP_TOLERANCE_SECONDS = 300;

    /**
     * 验签：对 {@code token / timestamp / nonce / encrypt} 四元字典序排序后拼接取 SHA1。
     * 微信放在 query 参数 {@code msg_signature} 里。
     *
     * <p>同时校验时间戳新鲜度（±300s）：只验签名不验时间，截获的合法报文可被无限期重放。
     */
    public static boolean verifySignature(String token, String signature,
                                          String timestamp, String nonce, String encrypt) {
        if (token == null || signature == null || timestamp == null || nonce == null
                || encrypt == null) {
            return false;
        }
        try {
            long ts = Long.parseLong(timestamp);
            if (Math.abs(System.currentTimeMillis() / 1000 - ts)
                    > NOTIFY_TIMESTAMP_TOLERANCE_SECONDS) {
                return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        return signature.equals(signature(token, timestamp, nonce, encrypt));
    }

    /** 同 {@link #verifySignature} 的签名计算，加密回复报文时也要用它 */
    public static String signature(String token, String timestamp, String nonce, String encrypt) {
        List<String> parts = new ArrayList<>(List.of(token, timestamp, nonce, encrypt));
        parts.sort(String::compareTo);
        return sha1(String.join("", parts));
    }

    /**
     * 解密开放平台推送密文。
     *
     * @param encodingAesKey 43 位 EncodingAESKey
     * @param encryptBody    密文（Base64）
     * @param expectedAppId  期望的 receiveid（授权事件里是授权方 appid，票据推送里是第三方平台 appid）
     * @return 明文（通常为 XML）
     */
    public static String decrypt(String encodingAesKey, String encryptBody, String expectedAppId) {
        try {
            byte[] key = decodeAesKey(encodingAesKey);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, AES),
                    new IvParameterSpec(Arrays.copyOfRange(key, 0, 16)));
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(encryptBody));

            // 去 PKCS7 补位（块大小 32）
            int pad = plain[plain.length - 1];
            if (pad < 1 || pad > 32) {
                throw new IllegalArgumentException("PKCS7 补位非法: " + pad);
            }
            byte[] noPad = Arrays.copyOfRange(plain, 0, plain.length - pad);

            // random(16) + msg_len(4) + msg + receiveid
            int msgLen = ((noPad[16] & 0xFF) << 24) | ((noPad[17] & 0xFF) << 16)
                    | ((noPad[18] & 0xFF) << 8) | (noPad[19] & 0xFF);
            if (msgLen < 0 || 20 + msgLen > noPad.length) {
                throw new IllegalArgumentException("密文长度结构非法");
            }
            String msg = new String(noPad, 20, msgLen, StandardCharsets.UTF_8);
            String receiveId = new String(noPad, 20 + msgLen,
                    Math.min(noPad.length - 20 - msgLen, RECEIVE_ID_MAX), StandardCharsets.UTF_8);
            if (expectedAppId != null && !expectedAppId.equals(receiveId)) {
                throw new IllegalArgumentException(
                        "receiveid 不匹配: 期望=" + expectedAppId + " 实际=" + receiveId);
            }
            return msg;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("开放平台消息解密失败，请核对 EncodingAESKey: "
                    + e.getMessage(), e);
        }
    }

    /**
     * 加密（与解密对称）。回调链路应答明文 {@code success} 即可，
     * 这个方向主要供测试构造推送报文、以及后续主动下发消息复用。
     */
    public static String encrypt(String encodingAesKey, String plainMsg, String receiveId) {
        try {
            byte[] key = decodeAesKey(encodingAesKey);
            byte[] msg = plainMsg.getBytes(StandardCharsets.UTF_8);
            byte[] rid = receiveId.getBytes(StandardCharsets.UTF_8);

            byte[] content = new byte[16 + 4 + msg.length + rid.length];
            byte[] rand = new byte[16];
            RANDOM.nextBytes(rand);
            System.arraycopy(rand, 0, content, 0, 16);
            content[16] = (byte) (msg.length >>> 24);
            content[17] = (byte) (msg.length >>> 16);
            content[18] = (byte) (msg.length >>> 8);
            content[19] = (byte) msg.length;
            System.arraycopy(msg, 0, content, 20, msg.length);
            System.arraycopy(rid, 0, content, 20 + msg.length, rid.length);

            // PKCS7 补位，块大小 32（与解密侧一致；内容恰为整块时要补一整块）
            int blockSize = 32;
            int pad = blockSize - content.length % blockSize;
            byte[] padded = Arrays.copyOf(content, content.length + pad);
            for (int i = content.length; i < padded.length; i++) {
                padded[i] = (byte) pad;
            }

            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, AES),
                    new IvParameterSpec(Arrays.copyOfRange(key, 0, 16)));
            return Base64.getEncoder().encodeToString(cipher.doFinal(padded));
        } catch (Exception e) {
            throw new IllegalStateException("开放平台消息加密失败: " + e.getMessage(), e);
        }
    }

    private static byte[] decodeAesKey(String encodingAesKey) {
        if (encodingAesKey == null || encodingAesKey.length() != 43) {
            throw new IllegalArgumentException("EncodingAESKey 必须是 43 位字符串");
        }
        return Base64.getDecoder().decode(encodingAesKey + "=");
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
