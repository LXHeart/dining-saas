package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 平台权限点字典（系统级只读，不带 merchant_id）。
 *
 * <p>{@code is_danger = 1} 的权限（如 {@code merchant:impersonate}）
 * 必须<b>单独授权</b>且<b>强制留痕</b>，不能随角色一把梭给出去。
 */
@Data
@TableName("platform_permission")
public class PlatformPermission {

    @TableId
    private Long id;
    private String permCode;
    private String name;
    /** merchant/onboard/plan/bill/log */
    private String module;
    /** 1高危权限 */
    private Integer isDanger;
    private Integer sort;
}
