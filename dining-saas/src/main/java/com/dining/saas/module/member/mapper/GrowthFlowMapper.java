package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.GrowthFlow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 成长值流水。 */
@Mapper
public interface GrowthFlowMapper extends BaseMapper<GrowthFlow> {

    @Select("SELECT * FROM growth_flow WHERE idempotent_key = #{key}")
    GrowthFlow findByIdempotentKey(@Param("key") String key);
}
