package com.dining.saas.security;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.platform.entity.PlatformUser;
import com.dining.saas.module.platform.mapper.PlatformUserMapper;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 登录鉴权拦截器：解析 JWT → 校验 token_type → 校验账号实时状态与令牌版本（R12）→
 * 设置用户与租户上下文。
 *
 * <p><b>租户上下文只在这里设置</b>（以及 MQ / 定时任务的显式传递），
 * 业务代码永远不接受客户端传 merchant_id。
 *
 * <p><b>R12</b>：旧实现只验签名与 token_type，权限点取自 token 声明 ——
 * 停用账号 / 冻结会员 / 停服商户 / 改密降权后，已签发 JWT 在过期前仍能访问
 * 受保护接口。现在每个请求回查一次：
 * <ol>
 *   <li>账号存在且 status 正常（admin_user=1 / member=1 / platform_user=1）；</li>
 *   <li>token_version 与凭证声明一致（任何 bump 立即失效旧 token）；</li>
 *   <li>admin / member 凭证同时校验所属商户 status（商户停服立即生效）；
 *       待开通商户（status=2）的 admin 凭证只放行开通配置接口，其余 403
 *       —— 见 {@link OnboardingAccess}（CR25-002）。</li>
 * </ol>
 * 查询都是主键点查，成本可忽略；这个代价换「撤销即时生效」，值。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final ShopScopeResolver shopScopes;
    private final com.dining.saas.module.mini.mapper.CustomerIdentityMapper customerMapper;
    private final com.dining.saas.module.mini.service.CustomerIdentityService customerIdentityService;
    private final com.dining.saas.module.mini.service.MiniAppIdResolver miniAppIdResolver;
    private final AdminUserMapper adminUserMapper;
    private final MemberMapper memberMapper;
    private final PlatformUserMapper platformUserMapper;
    private final MerchantMapper merchantMapper;
    private final ObjectMapper objectMapper;

    /** 不需要登录的路径 */
    private static final List<String> WHITELIST = List.of(
            "/mini/auth/login",
            "/mini/auth/refresh",
            "/admin/login",
            "/platform/login",
            "/pay/",          // 回调靠微信验签，不走 JWT
            "/wx/",           // 第三方平台回调
            "/error"
    );

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI();

        if (isWhitelisted(path)) {
            return true;
        }

        String token = resolveToken(request);
        if (token == null) {
            writeJson(response, Result.fail(ResultCode.UNAUTHORIZED));
            return false;
        }

        CurrentUser user;
        try {
            Claims claims = jwtUtil.parse(token);
            user = jwtUtil.toCurrentUser(claims);
        } catch (JwtException | IllegalArgumentException e) {
            writeJson(response, Result.fail(ResultCode.UNAUTHORIZED));
            return false;
        }

        // ⚠️ 关键：校验凭证类型与接口前缀匹配
        TokenType expect = expectType(path);
        if (expect != null && !typeMatched(expect, user.getTokenType())) {
            log.warn("token type mismatch: path={}, expect={}, actual={}",
                    path, expect, user.getTokenType());
            writeJson(response, Result.fail(ResultCode.TOKEN_TYPE_MISMATCH));
            return false;
        }

        // 先绑定租户（回查的账号/商户表都是租户表），状态校验失败再清理
        UserContext.set(user);
        if (user.getMerchantId() != null) {
            TenantContext.setTenantId(user.getMerchantId());
        }
        try {
            verifyTokenState(user, path);
            if (user.getTokenType() == TokenType.CUSTOMER) {
                var app = miniAppIdResolver.requireAuthorizedByAppid(user.getAppid());
                if (!java.util.Objects.equals(app.getMerchantId(),user.getMerchantId())) throw new BizException(ResultCode.UNAUTHORIZED);
                String requestedApp = request.getHeader("X-AppId");
                if (requestedApp != null && !requestedApp.equals(user.getAppid()))
                    throw new BizException(ResultCode.FORBIDDEN,"小程序与顾客身份不一致");
            }
        } catch (BizException e) {
            log.warn("token state rejected: userId={}, type={}, path={}, msg={}",
                    user.getUserId(), user.getTokenType(), path, e.getMessage());
            UserContext.clear();
            TenantContext.clear();
            // 凭证有效但商户尚未开业、该接口还没开放 → 403；其余（凭证/账号/商户失效）→ 401
            int httpStatus = e.getCode() == ResultCode.FORBIDDEN.getCode()
                    ? HttpServletResponse.SC_FORBIDDEN
                    : HttpServletResponse.SC_UNAUTHORIZED;
            writeJson(response, httpStatus, Result.fail(
                    e.getCode(),
                    e.getMessage()));
            return false;
        }
        return true;
    }

    /** R12：账号实时状态 + 令牌版本 + 商户状态（CR25-002：待开通商户按路径受限放行） */
    private void verifyTokenState(CurrentUser user, String path) {
        switch (user.getTokenType()) {
            case CUSTOMER -> {
                var c=customerIdentityService.validate(customerMapper.selectById(user.getUserId()),user.getAppid(),user.getTokenVersion());
                user.setMemberId(c.getMemberId());
                checkMerchantAccess(user,path);
            }
            case MEMBER -> {
                Member m = memberMapper.selectById(user.getUserId());
                if (m == null || Integer.valueOf(0).equals(m.getStatus())) {
                    throw new BizException(ResultCode.UNAUTHORIZED, "账户已被冻结，请重新登录");
                }
                checkVersion(m.getTokenVersion(), user);
                checkMerchantAccess(user, path);
            }
            case ADMIN, ADMIN_IMPERSONATE -> {
                AdminUser a = adminUserMapper.selectById(user.getUserId());
                if (a == null || !Integer.valueOf(1).equals(a.getStatus())) {
                    throw new BizException(ResultCode.UNAUTHORIZED, "账号已停用，请重新登录");
                }
                checkVersion(a.getTokenVersion(), user);
                shopScopes.attach(user,a);
                ScopedAdminRoutes.requireCovered(user,path);
                checkMerchantAccess(user, path);
            }
            case PLATFORM -> {
                PlatformUser p = platformUserMapper.selectById(user.getUserId());
                if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                    throw new BizException(ResultCode.UNAUTHORIZED, "账号已停用，请重新登录");
                }
                checkVersion(p.getTokenVersion(), user);
            }
            default -> throw new BizException(ResultCode.UNAUTHORIZED);
        }
    }

    private void checkVersion(Integer currentVersion, CurrentUser user) {
        int cur = currentVersion == null ? 0 : currentVersion;
        if (user.getTokenVersion() != cur) {
            // 版本落后 = 已被停用/改密/降权/退出，旧凭证必须立即失效
            throw new BizException(ResultCode.UNAUTHORIZED, "凭证已失效，请重新登录");
        }
    }

    /**
     * 商户状态守卫。
     * <ul>
     *   <li>status=1/3：允许身份进入；新增业务按当前合同准入。</li>
     *   <li>status=2 待开通（CR25-002）：仅 admin 类凭证、仅 {@link OnboardingAccess#ALLOWED_PATHS}
     *       放行 —— 商户要能登进来完成支付配置，但未开业前其余接口 403；
     *       会员凭证不放行（没开业就没有顾客侧）；</li>
     *   <li>其余（0 安全停用 / null / 未知 / 商户不存在）：401。</li>
     * </ul>
     */
    private void checkMerchantAccess(CurrentUser user, String path) {
        Long merchantId = user.getMerchantId();
        if (merchantId == null) {
            return;
        }
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "商户已停服，请重新登录");
        }
        Integer status = m.getStatus();
        if (MerchantAccess.permitsOrdinaryIdentity(status)) {
            return;
        }
        boolean adminToken = user.getTokenType() == TokenType.ADMIN
                || user.getTokenType() == TokenType.ADMIN_IMPERSONATE;
        if (Integer.valueOf(2).equals(status) && adminToken) {
            if (OnboardingAccess.allows(path)) {
                return;
            }
            throw new BizException(ResultCode.FORBIDDEN,
                    "商户尚未开业，当前仅可完成开通配置（支付配置）");
        }
        throw new BizException(ResultCode.UNAUTHORIZED, "商户已停服，请重新登录");
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        // 线程池会复用线程，不清理就是串号
        UserContext.clear();
        TenantContext.clear();
    }

    private boolean isWhitelisted(String path) {
        return WHITELIST.stream().anyMatch(path::startsWith);
    }

    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        return null;
    }

    private TokenType expectType(String path) {
        if (path.startsWith("/mini/")) {
            return TokenType.MEMBER;
        }
        if (path.startsWith("/platform/")) {
            return TokenType.PLATFORM;
        }
        if (path.startsWith("/admin/")) {
            return TokenType.ADMIN;
        }
        return null;
    }

    /** impersonate 出来的凭证允许访问商户端接口，但它自带标记，操作日志要打来源 */
    private boolean typeMatched(TokenType expect, TokenType actual) {
        if (expect == actual) {
            return true;
        }
        return (expect == TokenType.MEMBER && actual == TokenType.CUSTOMER)
                || (expect == TokenType.ADMIN && actual == TokenType.ADMIN_IMPERSONATE);
    }

    private void writeJson(HttpServletResponse response, Result<?> result) {
        // 鉴权拒绝必须是 HTTP 401（不只 body code 2001）——
        // 网关 / 前端 fetch 按 HTTP 状态分流，200 + 2001 会被当成成功响应
        writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, result);
    }

    private void writeJson(HttpServletResponse response, int httpStatus, Result<?> result) {
        response.setStatus(httpStatus);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        try {
            response.getWriter().write(objectMapper.writeValueAsString(result));
        } catch (IOException e) {
            log.error("write json failed", e);
        }
    }
}
