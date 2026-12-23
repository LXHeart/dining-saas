package com.dining.saas.security;

import lombok.Data;

import java.util.Collections;
import java.util.Set;

/**
 * 当前登录者。
 */
@Data
public class CurrentUser {

    private Long userId;
    /** App-bound customer claim; memberId is loaded from the database, never trusted from a token. */
    private String appid;
    /** Populated from current DB authorization, never accepted from request/JWT scope claims. */
    private ShopScope shopScope;
    private Long memberId;
    private TokenType tokenType;
    /** 所属商户；平台账号为 null */
    private Long merchantId;
    /** 商户级超级管理员（is_super）—— 直接短路放行，不查权限表 */
    private boolean superAdmin;
    private Set<String> permissions = Collections.emptySet();
    /** 是否 impersonate 而来（用于操作日志打来源标记） */
    private boolean impersonate;

    /** 令牌版本（R12）：与账号当前 token_version 不一致的凭证立即失效；-1=旧token无版本 */
    private int tokenVersion = -1;

    public boolean hasPermission(String code) {
        return superAdmin || permissions.contains(code);
    }
}
