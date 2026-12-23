package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 商户权限点字典（{@code admin_permission}）。
 *
 * <p><b>系统级只读字典，不带 merchant_id</b>，全平台共享 ——
 * 它已登记在 {@code MybatisPlusConfig} 的租户忽略名单里。
 */
@Data
@TableName("admin_permission")
public class AdminPermission {

    @TableId(type = IdType.INPUT)
    private Long id;

    /** 如 dish:price:edit / order:refund */
    private String permCode;

    private String name;

    private String module;

    /**
     * 1 = 敏感权限（改价、退款、储值调整、账号管理）。
     * 这类权限要能<b>单独授予</b>，而不是跟着角色打包给出。
     */
    private Integer isDanger;

    private Integer sort;
}
