package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import org.apache.ibatis.annotations.Mapper;

/** PlatformOperationLog —— 平台层表，不参与租户隔离。 */
@Mapper
public interface PlatformOperationLogMapper extends BaseMapper<PlatformOperationLog> {
}
