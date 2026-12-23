package com.dining.saas.module.platform.wxcomponent.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 商户小程序授权的写路径（第三方平台代开发域专用）。
 *
 * <p>{@code module/mini} 下的 {@code MerchantMiniappMapper} 刻意不映射
 * {@code refresh_token_enc}（那是全库最敏感的凭证，只给一次、丢了只能重新授权），
 * 本域的写入走这里 —— {@code refresh_token_enc} 只在落库语句里出现，
 * 本域不提供任何把它读进内存的查询。
 *
 * <p>调用方（{@code WxComponentNotifyService}）必须处于 {@code @SkipTenant}：
 * 授权回调没有租户上下文，定位靠 {@code appid} 全局唯一索引（{@code uk_appid}）。
 */
@Mapper
public interface WxComponentAuthMapper {

    /**
     * 授权成功 / 重新授权：落 refresh_token（密文）、置已授权。
     * {@code authorizer_refresh_token} 只给一次 —— 每次都必须覆盖写入。
     */
    @Update("""
            UPDATE merchant_miniapp
               SET refresh_token_enc = #{refreshTokenEnc},
                   auth_status = 1, authed_at = NOW(3)
             WHERE appid = #{appid}
            """)
    int saveAuthToken(@Param("appid") String appid,
                      @Param("refreshTokenEnc") byte[] refreshTokenEnc);

    /** 商户解除授权：token 立即失效，只改状态不动密文（密文已无用，等覆盖或人工清理） */
    @Update("UPDATE merchant_miniapp SET auth_status = 2 WHERE appid = #{appid}")
    int markUnauthorized(@Param("appid") String appid);
}
