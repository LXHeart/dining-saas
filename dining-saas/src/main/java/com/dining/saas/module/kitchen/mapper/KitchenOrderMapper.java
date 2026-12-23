package com.dining.saas.module.kitchen.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.kitchen.entity.KitchenOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 厨房单。 */
@Mapper
public interface KitchenOrderMapper extends BaseMapper<KitchenOrder> {

    @Select("SELECT * FROM kitchen_order WHERE order_id = #{orderId}")
    KitchenOrder findByOrderId(@Param("orderId") Long orderId);

    @Select("SELECT * FROM kitchen_order WHERE kitchen_no = #{kitchenNo}")
    KitchenOrder findByKitchenNo(@Param("kitchenNo") String kitchenNo);

    /**
     * 接单（K02）：status 0→1 的 CAS —— 读到「待接单」之后票可能已被人工取消（K09）
     * 或退款撤票置 3（两者都走各自的 CAS），后到的接单在这里抢不到行、静默返回，
     * 不会把「明细全退、审计已记」的取消票覆盖回制作中。
     */
    @Update("""
            UPDATE kitchen_order
               SET status = 1,
                   accepted_at = #{at}
             WHERE id = #{id} AND status = 0
            """)
    int acceptFromPending(@Param("id") Long id, @Param("at") java.time.LocalDateTime at);

    /**
     * K09 人工取消：status 0→3 的 CAS —— 人工取消与退款撤票并发时后到者在这里
     * 抢不到行，天然互斥；返回 0 行由调用方按「终态语义」分流（幂等 / 拒绝）。
     */
    @Update("""
            UPDATE kitchen_order
               SET status = 3,
                   cancel_source = 2,
                   cancel_reason = #{reason},
                   cancel_remark = #{remark},
                   cancelled_by = #{cancelledBy},
                   cancelled_at = #{cancelledAt}
             WHERE id = #{id} AND status = 0
            """)
    int markManuallyCancelled(@Param("id") Long id, @Param("reason") Integer reason,
                              @Param("remark") String remark,
                              @Param("cancelledBy") Long cancelledBy,
                              @Param("cancelledAt") java.time.LocalDateTime cancelledAt);

    /**
     * 退款失败复活（CR23-006）：只复活「退款自动撤掉」的票（cancel_source=1）——
     * 人工取消（source=2）有负责人拍板，永不因退款回滚被复活。
     * 复活即清空取消痕迹，维持「status≠3 ⟹ 取消字段为空」的口径。
     */
    @Update("""
            UPDATE kitchen_order
               SET status = 1,
                   cancel_source = 0,
                   cancel_reason = NULL,
                   cancel_remark = NULL,
                   cancelled_by = NULL,
                   cancelled_at = NULL
             WHERE id = #{id} AND status = 3 AND cancel_source = 1
            """)
    int reviveFromRefundCancel(@Param("id") Long id);

    /**
     * 断线补偿（K06）：按更新时间拉增量。
     *
     * <p>用 {@code updated_at} 而不是 {@code created_at} —— 断线期间被划掉/取消的单子
     * 也要能被拉回来，否则后厨屏幕上会留着一堆已经做完的菜。
     */
    @Select("""
            SELECT * FROM kitchen_order
             WHERE updated_at >= #{since}
             ORDER BY created_at ASC
            """)
    java.util.List<KitchenOrder> since(@Param("since") java.time.LocalDateTime since);
}
