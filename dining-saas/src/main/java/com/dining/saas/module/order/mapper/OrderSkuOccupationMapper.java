package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.OrderSkuOccupation;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface OrderSkuOccupationMapper extends BaseMapper<OrderSkuOccupation> {
    @Update("UPDATE order_sku_occupation SET release_target_qty=#{target} WHERE id=#{id} AND release_target_qty=#{expected} AND #{target} BETWEEN 0 AND qty")
    int setReleaseTarget(@Param("id") Long id, @Param("expected") int expected, @Param("target") int target);

    @Update("UPDATE order_sku_occupation SET refunded_qty=#{actual} WHERE id=#{id} AND refunded_qty=#{expected} AND release_target_qty=#{actual} AND #{actual} BETWEEN 0 AND qty")
    int setRestored(@Param("id") Long id, @Param("expected") int expected, @Param("actual") int actual);

    @Select("SELECT MAX(order_id) FROM order_sku_occupation WHERE release_target_qty <> refunded_qty")
    Long pendingHighWater();

    @Select("SELECT DISTINCT order_id FROM order_sku_occupation WHERE release_target_qty <> refunded_qty AND order_id > #{afterId} AND order_id <= #{highWaterId} ORDER BY order_id LIMIT #{size}")
    List<Long> pendingOrderPage(@Param("afterId") long afterId, @Param("highWaterId") long highWaterId, @Param("size") int size);
}
