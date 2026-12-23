package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.MemberGrowth;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 成长值账户。 */
@Mapper
public interface MemberGrowthMapper extends BaseMapper<MemberGrowth> {

    @Select("SELECT * FROM member_growth WHERE member_id = #{memberId}")
    MemberGrowth findByMember(@Param("memberId") Long memberId);

    /**
     * 加成长值（可为负，用于退款冲正）。
     *
     * <p>{@code growth_total} 一起加减：退款不冲正的话，
     * 下单再退款就能白嫖成长值刷等级。
     */
    @Update("""
            UPDATE member_growth
               SET growth_value = growth_value + #{growth},
                   growth_total = growth_total + #{growth},
                   level        = #{level},
                   version      = version + 1
             WHERE merchant_id = #{merchantId}
               AND member_id   = #{memberId}
            """)
    int addGrowth(@Param("merchantId") Long merchantId,
                  @Param("memberId") Long memberId,
                  @Param("growth") int growth,
                  @Param("level") int level);
}
