package com.dining.saas.module.pay.crypto;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 商户支付密钥的落库加解密（AES-256-GCM）。
 *
 * <p><b>为什么要这层</b>：{@code merchant_pay_config} 里存的是商户的 APIv3 密钥和
 * 证书私钥。明文落库意味着一次脱库 = N 个商户的资金通道全失守，
 * 这在路径 A 下是致命的 —— 平台替商户保管的正是他们最敏感的东西。
 *
 * <p>主密钥<b>不进数据库</b>，从环境变量 {@code DINING_MASTER_KEY} 读（Base64，32 字节）。
 * 生产应换成 KMS。主密钥没配就拒绝启动，不静默降级 ——
 * 静默降级的结局一定是"开发环境没配，结果生产也没配，但没人发现"。
 */
@Slf4j
@Component
public class SecretCipher {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;
    private static final int IV_BYTES = 12;

    /** 内置开发密钥，仅用于本地跑起来；生产必须用环境变量覆盖 */
    private static final String DEV_KEY = "vhCl04PTdGaBwCcBbGTnWdT0tabWRaYrTXPBnk9QoHA=";

    private final byte[] masterKey;

    public SecretCipher(@Value("${dining.pay.master-key:" + DEV_KEY + "}") String masterKeyBase64) {
        if (masterKeyBase64 == null || masterKeyBase64.isBlank()) {
            throw new IllegalStateException(
                    "未配置 dining.pay.master-key（环境变量 DINING_MASTER_KEY），"
                            + "商户支付密钥无法加密落库，拒绝启动");
        }
        byte[] key = Base64.getDecoder().decode(masterKeyBase64.trim());
        if (key.length != 32) {
            throw new IllegalStateException("dining.pay.master-key 必须是 32 字节（Base64 后 44 位），当前 " + key.length);
        }
        if (DEV_KEY.equals(masterKeyBase64.trim())) {
            log.error("★ 正在使用内置开发主密钥，商户支付密钥等同明文！"
                    + "上线前必须设环境变量 DINING_MASTER_KEY（openssl rand -base64 32）");
        }
        this.masterKey = key;
    }

    public byte[] encrypt(byte[] plain) {
        try {
            byte[] iv = new byte[IV_BYTES];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance(ALGORITHM);
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(masterKey, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = c.doFinal(plain);
            byte[] out = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(body, 0, out, iv.length, body.length);
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("密钥加密失败: " + e.getMessage(), e);
        }
    }

    public byte[] decrypt(byte[] packed) {
        try {
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(packed, 0, iv, 0, IV_BYTES);
            byte[] body = new byte[packed.length - IV_BYTES];
            System.arraycopy(packed, IV_BYTES, body, 0, body.length);
            Cipher c = Cipher.getInstance(ALGORITHM);
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(masterKey, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            return c.doFinal(body);
        } catch (Exception e) {
            throw new IllegalStateException("密钥解密失败（主密钥可能被更换过）: " + e.getMessage(), e);
        }
    }

    public String decryptToString(byte[] packed) {
        return new String(decrypt(packed), StandardCharsets.UTF_8);
    }

    public byte[] encryptString(String plain) {
        return encrypt(plain.getBytes(StandardCharsets.UTF_8));
    }
}
