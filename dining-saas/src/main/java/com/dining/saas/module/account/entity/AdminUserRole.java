package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 账号-角色（{@code admin_user_role}） */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("admin_user_role")
public class AdminUserRole extends BaseEntity {

    private Long userId;
    private Long roleId;
}
