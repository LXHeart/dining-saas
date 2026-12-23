package com.dining.saas.security;

import java.util.List;
import java.util.Set;

/**
 * 待开通商户（{@code merchant.status=2}）的受限访问口径 —— <b>唯一定义处</b>（CR25-002）。
 *
 * <p>待开通商户可填写经营资料并查询微信服务商进件、验证和签约状态。平台持有统一应用与服务商凭据；
 * 签约和产品权限未核验前不能收款。两道闸一起收：
 * <ol>
 *   <li><b>权限集</b>：登录只签发 {@link #PERMISSIONS}，且不给 is_super 短路 ——
 *       前端菜单据此只渲染开通配置；</li>
 *   <li><b>HTTP 状态守卫</b>：{@link AuthInterceptor} 每请求回查商户状态，status=2 的
 *       admin 凭证只放行 {@link #ALLOWED_PATHS}，其余一律 403（不是 401 —— 凭证是有效的，
 *       只是商户还没开业）。</li>
 * </ol>
 * 开业（advance 第 6 步 / 平台 enable）时 bump 该商户全部 admin 的 token_version，
 * 受限凭证即时失效，重新登录后拿到完整权限集 —— 不存在"开业后还拿着受限 token"的中间态。
 *
 * <p>统一应用的配置及已发布版本来自平台运行配置，不要求商户授权独立应用。
 */
public final class OnboardingAccess {

    /**
     * 待开通商户可访问的接口。匹配规则是「整段相等或以 {@code 前缀 + /} 开头」，
     * 而不是裸 startsWith —— 否则 {@code /admin/me} 会把 {@code /admin/member/**} 一起放进来。
     */
    public static final List<String> ALLOWED_PATHS = List.of(
            "/admin/login",
            "/admin/logout",
            "/admin/me",
            "/admin/password/change",
            "/admin/pay/config",
            "/admin/pay/onboarding"
    );

    /** 待开通商户登录签发的权限点：支付配置接口（PC01–PC04）要求 pay:config */
    public static final Set<String> PERMISSIONS = Set.of("pay:config");

    private OnboardingAccess() {
    }

    public static boolean allows(String path) {
        if (path == null) {
            return false;
        }
        for (String p : ALLOWED_PATHS) {
            if (path.equals(p) || path.startsWith(p + "/")) {
                return true;
            }
        }
        return false;
    }
}
