package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 商户级后台账号（{@code admin_user}）。
 *
 * <p>与 {@code platform_user} 是<b>两套表、两套登录入口、两套 JWT，互不通用</b>。
 * 平台账号属于平台方（管所有商户），本表账号属于某个具体的 merchant_id。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("admin_user")
public class AdminUser extends BaseEntity {

    /** 旧版本单门店字段；不再作为授权来源，NULL不代表全店。 */
    private Long shopId;
    private String scopeMode;
    private Long authorizationVersion;

    private String username;

    /** BCrypt 哈希，永不明文存储 */
    private String passwordHash;

    private String realName;

    /**
     * 1 = 商户级超级管理员（admin）。
     * 拥有<b>全部</b>权限点，且不可删除、不可禁用、不可降级 —— 应用层硬保护，防止把自己锁死在系统外。
     */
    private Integer isSuper;

    /** 1启用 0禁用 */
    private Integer status;

    /** 令牌版本：改密/停用/降权/退出时 +1，旧 JWT 立即失效（R12） */
    private Integer tokenVersion;

    private LocalDateTime lastLoginAt;
}
