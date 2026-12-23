package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 平台账号-角色。 */
@Data
@TableName("platform_user_role")
public class PlatformUserRole {

    @TableId
    private Long id;
    private Long userId;
    private Long roleId;
}
