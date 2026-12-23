package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.PointRuleConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 积分规则。 */
@Mapper
public interface PointRuleConfigMapper extends BaseMapper<PointRuleConfig> {

    @Select("""
            SELECT * FROM point_rule_config
             WHERE status = 1 ORDER BY id ASC LIMIT 1
            """)
    PointRuleConfig active(@Param("merchantId") Long merchantId);
}
