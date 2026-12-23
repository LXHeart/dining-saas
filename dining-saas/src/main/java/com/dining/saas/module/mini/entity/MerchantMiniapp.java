package com.dining.saas.module.mini.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 商户小程序授权（{@code merchant_miniapp}）。
 *
 * <p>C 端登录前的租户唯一来源：{@code X-AppId → merchant_miniapp.appid → merchant_id}
 * （appid 有全局唯一索引 {@code uk_appid}）。
 *
 * <p>⚠️ 刻意<b>不映射 {@code refresh_token_enc}</b>（authorizer_refresh_token）：
 * 那是第三方平台代开发域的最敏感凭证，只给一次、丢了只能重新授权。
 * 本域只需要读授权状态与 appid，Mapper 里全部用显式列名查询，
 * 确保这列永远不会被 SELECT * 带进内存。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("merchant_miniapp")
public class MerchantMiniapp extends BaseEntity {

    private String appid;

    /**
     * 小程序 appSecret（AES-GCM 加密，VARBINARY(512)）。
     * 直连模式登录网关（code2Session / getPhoneNumber）用；
     * 第三方平台代开发模式走 component_access_token，可空。
     */
    private byte[] appSecretEnc;

    /** 0 未授权 1 已授权 2 授权失效 */
    private Integer authStatus;

    private LocalDateTime authedAt;

    /** 小程序模板 ID */
    private String templateId;

    /** 已部署的模板版本号 */
    private String deployedVersion;
}
