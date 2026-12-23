package com.dining.saas.module.kitchen.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.kitchen.entity.KitchenOrderItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 厨房单明细。 */
@Mapper
public interface KitchenOrderItemMapper extends BaseMapper<KitchenOrderItem> {

    /**
     * 同一"计价行"展开出来的所有厨房行。
     *
     * <p>退一份套餐时，它下面每一道子菜都要按比例划掉 ——
     * 只划掉被点的那一行，后厨屏幕上会残留同套餐的其他菜。
     */
    @Select("""
            SELECT * FROM kitchen_order_item
             WHERE order_item_id = #{orderItemId}
             ORDER BY sort ASC
            """)
    java.util.List<KitchenOrderItem> byOrderItem(@Param("orderItemId") Long orderItemId);

    /**
     * 退款失败冲正：按划菜时的同一折算回退已划份数（CR23-006）。
     * 回退后不再占满全份时，把「已退菜」恢复成「制作中」并清掉划退时间 ——
     * 原状态（待制作/制作中/已出品）没有历史可查，恢复到制作中是安全下界：
     * 真出完的菜后厨再划一次即可，漏做的菜不会被跳过。
     * 注意列序：status/finished_at 的判断必须基于更新前的 refunded_qty 与 status
     * （MySQL 单表 UPDATE 后面的赋值能看到前面已改的值），refunded_qty 放最后。
     */
    @Update("""
            UPDATE kitchen_order_item
               SET finished_at = IF(status = 3
                       AND GREATEST(refunded_qty - #{cut}, 0) < qty, NULL, finished_at),
                   status = IF(status = 3
                       AND GREATEST(refunded_qty - #{cut}, 0) < qty, 1, status),
                   refunded_qty = GREATEST(refunded_qty - #{cut}, 0)
             WHERE id = #{id} AND (refunded_qty > 0 OR status = 3)
            """)
    int restoreRefunded(@Param("id") Long id, @Param("cut") int cut);

    /**
     * 整单取消的对称恢复（退款全部回滚后复活厨房单）：划菜清零、退菜态复位。
     * 仅 {@code refunded_qty>0 或 status=3} 的行才动 —— 没被取消波及的行一个字段不碰。
     */
    @Update("""
            UPDATE kitchen_order_item
               SET finished_at = IF(status = 3, NULL, finished_at),
                   status = IF(status = 3, 1, status),
                   refunded_qty = 0
             WHERE kitchen_order_id = #{kitchenOrderId} AND (refunded_qty > 0 OR status = 3)
            """)
    int restoreCancelledItems(@Param("kitchenOrderId") Long kitchenOrderId);
}
