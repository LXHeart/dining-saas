package com.dining.saas.security;

/**
 * 凭证类型。
 *
 * <p>三套账号体系是三张表（member / admin_user / platform_user），共用一套签名密钥，
 * 所以<b>光验签名不够，必须验 token_type</b> ——
 * 否则平台账号拿着自己的 token 就能直接调商户后台接口。
 * 这是多账号体系里最容易被漏掉的一个越权口子。
 */
public enum TokenType {

    /** C 端会员（member 表） */
    MEMBER,

    /** Trusted customer; may have no membership or assets. */
    CUSTOMER,

    /** 商户级后台账号（admin_user 表） */
    ADMIN,

    /** 平台级账号（platform_user 表） */
    PLATFORM,

    /**
     * 平台 impersonate 出来的临时凭证。
     * 单独一个类型，才能和普通 admin 区分开、可审计、可单独设短有效期。
     */
    ADMIN_IMPERSONATE
}
