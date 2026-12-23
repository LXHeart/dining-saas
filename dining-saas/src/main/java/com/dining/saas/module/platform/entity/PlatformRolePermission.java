package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台角色-权限。 */
@Data
@TableName("platform_role_permission")
public class PlatformRolePermission {

    @TableId
    private Long id;
    private Long roleId;
    private Long permId;
}
