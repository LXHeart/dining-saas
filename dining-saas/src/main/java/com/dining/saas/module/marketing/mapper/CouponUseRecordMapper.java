package com.dining.saas.module.marketing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.marketing.entity.CouponUseRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 券使用记录。<b>只增不改</b>：对账凭据不允许事后修改，
 * 所以这里只有 insert（BaseMapper#insert）与查询，刻意不提供 update / delete。
 */
@Mapper
public interface CouponUseRecordMapper extends BaseMapper<CouponUseRecord> {

    @Select("SELECT * FROM coupon_use_record WHERE order_no = #{orderNo}")
    java.util.List<CouponUseRecord> findByOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM coupon_use_record WHERE coupon_no = #{couponNo}")
    java.util.List<CouponUseRecord> findByCouponNo(@Param("couponNo") String couponNo);
}
