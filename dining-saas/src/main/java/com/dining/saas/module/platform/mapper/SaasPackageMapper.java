package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.SaasPackage;
import org.apache.ibatis.annotations.Mapper;

/** SaasPackage —— 系统级字典表（DDL 白名单），不参与租户隔离。 */
@Mapper
public interface SaasPackageMapper extends BaseMapper<SaasPackage> {
}
