package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台层账号（{@code platform_user}）。
 *
 * <p><b>与商户账号是两套完全隔离的体系</b>（方案 9.10）：
 * 两套表、两套登录入口、两套 JWT、两套权限点。
 * 混用是这类系统最常见的越权 —— 平台账号能登录商户后台，
 * 就意味着一个人可以随便进任何一家店。
 *
 * <p>本实体<b>不继承 BaseEntity</b>：平台层表不带 merchant_id，
 * 继承了反而会让自动填充逻辑去猜租户。
 */
@Data
@TableName("platform_user")
public class PlatformUser {

    @TableId
    private Long id;

    private String username;
    private String passwordHash;
    private String realName;

    /** 1启用 0禁用 */
    private Integer status;

    /** 令牌版本：改密/停用/降权/退出时 +1，旧 JWT 立即失效（R12） */
    private Integer tokenVersion;

    private LocalDateTime lastLoginAt;
    private String lastLoginIp;
}
