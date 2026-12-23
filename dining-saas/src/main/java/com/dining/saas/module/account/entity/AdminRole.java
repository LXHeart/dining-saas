package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 商户级角色（{@code admin_role}）。
 *
 * <p>权限模型必须是 <b>账号 → 角色 → 权限点</b>，不能账号直接挂权限：
 * 中间没有角色层，人一多就彻底失控（新人入职要勾 30 个框）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("admin_role")
public class AdminRole extends BaseEntity {

    /** 如 owner / manager / cashier / waiter / kitchen */
    private String roleCode;

    private String name;

    private Integer isSuper;

    private String remark;
}
