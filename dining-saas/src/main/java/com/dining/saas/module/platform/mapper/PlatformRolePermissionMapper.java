package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.PlatformRolePermission;
import org.apache.ibatis.annotations.Mapper;

/** PlatformRolePermission —— 平台层表，不参与租户隔离。 */
@Mapper
public interface PlatformRolePermissionMapper extends BaseMapper<PlatformRolePermission> {
}
