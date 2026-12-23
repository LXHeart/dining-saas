package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.OrderItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItem> {

    /**
     * 原子累加已退数量/金额（R13）：读-判-写在并发退款完成时会互相覆盖，
     * 数据库自增语义保证不丢更新；状态按剩余可退重算。
     */
    @Update("""
            UPDATE order_item
               SET status = IF(qty - refund_qty - #{qty} <= 0, 2, 1),
                   refund_qty = refund_qty + #{qty},
                   refunded_amount = refunded_amount + #{amount}
             WHERE id = #{id}
            """)
    int addRefunded(@Param("id") Long id, @Param("qty") int qty, @Param("amount") long amount);

    /**
     * 退款失败冲正：按退款行快照精确回退已退数量/金额（R13）。
     * 只允许减到 0，不出现负数；状态按剩余已退重算。
     */
    @Update("""
            UPDATE order_item
               SET status = IF(qty - GREATEST(refund_qty - #{qty}, 0) <= 0, 2, 1),
                   refund_qty = GREATEST(refund_qty - #{qty}, 0),
                   refunded_amount = GREATEST(refunded_amount - #{amount}, 0)
             WHERE id = #{id}
            """)
    int rollbackRefunded(@Param("id") Long id, @Param("qty") int qty,
                         @Param("amount") long amount);
}
