package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 订单 SKU 日限量占用快照（{@code order_sku_occupation}，BUG-c7-04 / v4.0.8）。
 *
 * <p>建单占用 {@code sku_stock} 时同步落行 —— <b>取消 / 退款的回补依据是这张快照，
 * 不是 {@code order_item} 现值</b>：T08 改单在订单锁内按数量差额同步库存和本快照，
 * 保留既有 SKU 的 stock_date；取消与退款始终使用本快照确定归属日和上限。
 *
 * <p>取消/退款登记 release_target_qty；独立恢复事务实际回补后才推进 refunded_qty。
 * 完成行保留，差额是重启恢复依据。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("order_sku_occupation")
public class OrderSkuOccupation extends BaseEntity {

    private Long orderId;

    private Long skuId;

    /** 占用发生的库存归属日（下单日） */
    private LocalDate stockDate;

    /** 建单占用的份数 */
    private Integer qty;

    /** 实际已回补累计量（含取消），只有库存更新成功才推进 */
    private Integer refundedQty;

    /** 业务已要求释放的累计量，0..qty；与 actual 的差额为待同步量 */
    private Integer releaseTargetQty;
}
