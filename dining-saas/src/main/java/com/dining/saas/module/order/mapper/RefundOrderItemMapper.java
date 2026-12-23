package com.dining.saas.module.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.order.entity.RefundOrderItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 退款行快照（R13：失败冲正按它精确恢复行数量/金额）。 */
@Mapper
public interface RefundOrderItemMapper extends BaseMapper<RefundOrderItem> {

    @Select("SELECT * FROM refund_order_item WHERE merchant_id = #{merchantId} "
            + "AND refund_no = #{refundNo}")
    List<RefundOrderItem> listOf(@Param("merchantId") Long merchantId,
                                 @Param("refundNo") String refundNo);

    /**
     * 各明细行「处理中」的份数（R03/R05）：
     * 校验本次退菜数量时必须把处理中单子的行快照算进来，否则并发两笔
     * 各退 2 份都能通过「剩余 3 份」的检查。
     *
     * <p>⚠ 只查 status=0：已完成的份数已在 order_item.refund_qty 里，
     * 这里再并上 status=1 的快照会把同一笔退款数两遍 ——
     * 「已退 2 份、共 3 份」会被算成占用 4 份，第三份永远退不掉。
     */
    @Select("""
            SELECT roi.order_item_id AS orderItemId, SUM(roi.qty) AS qty, SUM(roi.amount) AS amount
              FROM refund_order_item roi
              JOIN refund_order ro
                ON ro.merchant_id = roi.merchant_id AND ro.refund_no = roi.refund_no
             WHERE ro.order_no = #{orderNo} AND ro.status = 0
             GROUP BY roi.order_item_id
            """)
    List<RefundOrderItem> pendingQtyOf(@Param("orderNo") String orderNo);

    /**
     * 各明细行「已成功退款」的份数（CR25-004）：全额退款失败冲正复活厨房单时，
     * 划菜不能一刀清零 —— 其他已成功退款划掉的份数（真金白银已退给顾客）必须保留，
     * 复活后按本汇总重放。只查 status=1：处理中（0）的钱没退出去、失败（2）的已冲正。
     */
    @Select("""
            SELECT roi.order_item_id AS orderItemId, SUM(roi.qty) AS qty, SUM(roi.amount) AS amount
              FROM refund_order_item roi
              JOIN refund_order ro
                ON ro.merchant_id = roi.merchant_id AND ro.refund_no = roi.refund_no
             WHERE ro.order_no = #{orderNo} AND ro.status = 1
             GROUP BY roi.order_item_id
            """)
    List<RefundOrderItem> succeededQtyOf(@Param("orderNo") String orderNo);
}
