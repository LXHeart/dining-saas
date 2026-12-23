package com.dining.saas.module.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.store.dto.CouponRow;
import com.dining.saas.module.store.entity.HomeBlockItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface HomeBlockItemMapper extends BaseMapper<HomeBlockItem> {

    /**
     * 券模板快照（M08 领券区块）。只出启用中且未过期的模板 ——
     * 停用/过期的券不占 C 端版位。租户条件由拦截器注入。
     */
    @Select("""
            <script>
            SELECT id, name, type, face_value AS faceValue,
                   threshold_amount AS thresholdAmount, max_discount AS maxDiscount,
                   total_quantity AS totalQuantity, issued_quantity AS issuedQuantity
              FROM coupon_template
             WHERE status = 1
               AND (end_at IS NULL OR end_at &gt;= NOW(3))
               AND id IN
               <foreach collection="ids" item="i" open="(" separator="," close=")">#{i}</foreach>
            </script>
            """)
    List<CouponRow> findCouponRows(@Param("ids") Collection<Long> ids);
}
