package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台角色。{@code is_super} 的角色不可删、不可降级（应用层硬保护）。 */
@Data
@TableName("platform_role")
public class PlatformRole {

    @TableId
    private Long id;
    private String roleCode;
    private String name;
    /** 1超级管理员 */
    private Integer isSuper;
    private String remark;
}
