package com.dining.saas.security;

/**
 * 当前登录者上下文（ThreadLocal）。与 {@link com.dining.saas.tenant.TenantContext} 一起在请求结束时清理。
 */
public final class UserContext {

    private static final ThreadLocal<CurrentUser> USER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(CurrentUser user) {
        USER.set(user);
    }

    public static CurrentUser get() {
        return USER.get();
    }

    public static Long getUserId() {
        CurrentUser u = USER.get();
        return u == null ? null : u.getUserId();
    }

    public static Long optionalMemberId() {
        CurrentUser u = USER.get();
        if (u == null) throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.UNAUTHORIZED);
        if (u.getTokenType() == TokenType.MEMBER) return u.getUserId();
        if (u.getTokenType() == TokenType.CUSTOMER) return u.getMemberId();
        throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.FORBIDDEN);
    }

    public static Long requireMemberId() {
        Long id = optionalMemberId();
        if (id == null) throw new com.dining.saas.common.BizException(3016, "请主动验证手机号加入会员后使用会员服务");
        return id;
    }

    public static void clear() {
        USER.remove();
    }
}
