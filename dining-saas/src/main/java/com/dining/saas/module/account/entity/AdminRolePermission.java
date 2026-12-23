package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 角色-权限（{@code admin_role_permission}） */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("admin_role_permission")
public class AdminRolePermission extends BaseEntity {

    private Long roleId;
    private Long permId;
}
