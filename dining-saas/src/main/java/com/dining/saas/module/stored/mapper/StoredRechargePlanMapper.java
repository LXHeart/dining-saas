package com.dining.saas.module.stored.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import org.apache.ibatis.annotations.Mapper;

/** 储值充值档位。租户条件由拦截器追加。 */
@Mapper
public interface StoredRechargePlanMapper extends BaseMapper<StoredRechargePlan> {
}
