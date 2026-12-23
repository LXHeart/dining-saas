package com.dining.saas.module.mini.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 商户小程序授权。
 *
 * <p>两个用法、两种租户姿态：
 * <ul>
 *   <li>{@link #findByAppid}：登录前（M01/M02）在 {@code @SkipTenant} 里按 appid 反查 ——
 *       appid 走全局唯一索引 {@code uk_appid}，只查这一行；登录后（M03–M06 的
 *       X-AppId 一致性校验）在租户上下文里调用同一条 SQL，拦截器自动追加
 *       {@code merchant_id = ?}，查出别商户的行即视为不一致；</li>
 *   <li>{@link #findAnyAuthorized}：登录后取「JWT 租户自己的 appid」（M05 换手机号的
 *       凭证一律取自 JWT 租户，架构 3.4）。</li>
 * </ul>
 *
 * <p>查询一律显式列名，<b>不 SELECT *</b>：{@code refresh_token_enc}（第三方平台
 * 域的凭证）不属于本域，不进内存。{@code app_secret_enc} 属于本域（登录网关凭证，
 * R11），随行返回，解密只发生在 HttpWxLoginGateway 内部。
 */
@Mapper
public interface MerchantMiniappMapper extends BaseMapper<MerchantMiniapp> {

    /** 显式列出安全列；refresh_token_enc 永不查询 */
    String SAFE_COLUMNS = "id, merchant_id, appid, app_secret_enc, auth_status, authed_at, "
            + "template_id, deployed_version, created_at, updated_at";

    /** 按 appid 定位（登录前配合 @SkipTenant；登录后配合租户拦截器） */
    @Select("SELECT " + SAFE_COLUMNS + " FROM merchant_miniapp WHERE appid = #{appid}")
    MerchantMiniapp findByAppid(@Param("appid") String appid);

    /** 当前租户下已授权的小程序（租户条件由拦截器注入；一商户正常只有一个小程序） */
    @Select("SELECT " + SAFE_COLUMNS + " FROM merchant_miniapp WHERE auth_status = 1 "
            + "ORDER BY id LIMIT 1")
    MerchantMiniapp findAnyAuthorized();

    /**
     * 当前租户<b>最新一条</b>已授权的小程序（租户条件由拦截器注入）。
     *
     * <p>桌码物料代生成（IF-SF-018）的凭证口径：与 {@code OpeningOnboardingTx#mini}
     * 的「ORDER BY id DESC LIMIT 1」同款 —— 授权记录有多条历史时取最新一条，
     * 旧记录（如换 appid 重授权后的残留）不参与出码。
     */
    @Select("SELECT " + SAFE_COLUMNS + " FROM merchant_miniapp WHERE auth_status = 1 "
            + "ORDER BY id DESC LIMIT 1")
    MerchantMiniapp findLatestAuthorized();
}
