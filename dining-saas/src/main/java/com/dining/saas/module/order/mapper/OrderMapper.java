package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 状态闸门（CAS）：{@code 0(待支付) → 1(已支付)}。
     *
     * <p>影响行数 0 = 状态已被并发请求翻转（另一个 settle / 回调先到）。
     * 动钱之前必须先过这道闸，否则「先 SELECT 判 status 再无条件 updateById」
     * 的读-判-写在并发下会双扣（对比 {@code PaymentOrderMapper.markPaidByPaymentNo}）。
     */
    @Update("UPDATE `order` SET status = 1, paid_at = NOW(3) WHERE id = #{id} AND status = 0")
    int casMarkPaid(@Param("id") Long id);

    /**
     * 待支付占位锁（CAS，不改业务字段）：T08 改单前的并发闸。
     *
     * <p>影响 0 行 = 订单已不是待支付（被并发结账/取消）。行锁持续到事务结束，
     * 与后续的明细重建构成原子窗口，交错提交的改单会被挡在这里。
     */
    @Update("UPDATE `order` SET updated_at = NOW(3) WHERE id = #{id} AND status = 0")
    int casTouchPending(@Param("id") Long id);

    /**
     * 状态闸门（CAS）：{@code 0(待支付) → 4(已取消)}，R01。
     *
     * <p>会员取消 / 超时取消都必须先过这道闸再释放资产：
     * 无条件 updateById 会把「已支付」单改成「已取消」，
     * 与并发的 {@link #casMarkPaid} 互斥后只剩一个合法终态。
     */
    @Update("UPDATE `order` SET status = 4 WHERE id = #{id} AND status = 0")
    int casMarkCancelled(@Param("id") Long id);

    /**
     * 行锁读（R03）：退款全流程在订单行上排队，串行化「查可退 → 预占额度」，
     * 否则两笔并发退款都能通过余额检查、双重退资产。
     * 锁只覆盖本地校验与动账段，不覆盖外部渠道调用。
     */
    @Select("SELECT * FROM `order` WHERE order_no = #{orderNo} FOR UPDATE")
    Order lockByOrderNo(@Param("orderNo") String orderNo);
    @Select("SELECT * FROM `order` WHERE id = #{id} FOR UPDATE")
    Order lockById(@Param("id") Long id);

    @Select("SELECT MAX(id) FROM `order` WHERE status=0")
    Long pendingHighWater();

    @Select("SELECT * FROM `order` WHERE status=0 AND id > #{afterId} AND id <= #{highWaterId} ORDER BY id LIMIT #{size}")
    java.util.List<Order> pendingPage(@Param("afterId") long afterId, @Param("highWaterId") long highWaterId, @Param("size") int size);
}
