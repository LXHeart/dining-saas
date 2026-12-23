package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.PointFlow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 积分流水。 */
@Mapper
public interface PointFlowMapper extends BaseMapper<PointFlow> {

    @Select("SELECT * FROM point_flow WHERE idempotent_key = #{key}")
    PointFlow findByIdempotentKey(@Param("key") String key);

    /**
     * 某笔订单抵现时实际扣掉的积分数量。
     *
     * <p>退款要按这个数量等比例退回 —— 不能用 {@code order_payment} 里渠道 4 的金额代替，
     * 那边存的是「抵了多少钱」，两者靠 {@code point_value} 换算，调过规则就对不上。
     */
    @Select("""
            SELECT IFNULL(SUM(amount), 0) FROM point_flow
             WHERE biz_no = #{bizNo} AND biz_type = 2
            """)
    long usedPointsOf(@Param("bizNo") String bizNo);
}
