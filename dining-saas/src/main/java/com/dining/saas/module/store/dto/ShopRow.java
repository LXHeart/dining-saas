package com.dining.saas.module.store.dto;

import lombok.Data;

/**
 * 门店只读投影（M09 用）。
 *
 * <p>不复用商户模块的 {@code Shop} 实体，是因为 C 端要多带一列
 * {@code contact_phone_enc}（解密后展示），而那不是商户端管理的字段 ——
 * 各管各的投影，互不牵连。
 */
@Data
public class ShopRow {

    private Long id;
    private Long merchantId;
    private String name;
    /** 1直营 2加盟 */
    private Integer type;
    /** AES-GCM 密文（与商户支付密钥同一把主密钥），明文绝不下发 */
    private byte[] contactPhoneEnc;
    private String province;
    private String city;
    private String address;
    /** 1营业中 0打烊（人工开关） */
    private Integer businessStatus;
    /** 1启用 0停用 */
    private Integer status;
}
