package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 订单明细（{@code order_item}）。
 *
 * <p>套餐：<b>父行 is_combo=1，子行 parent_item_id 指向父行</b>。
 * 子菜品是展开给后厨用的，但计价以父行为准 —— 套餐有自己的价格，不按子菜品累加。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("order_item")
public class OrderItem extends BaseEntity {

    private Long orderId;
    /** 套餐父行；NULL = 普通行或父行本身 */
    private Long parentItemId;
    private Long dishId;
    private Long skuId;
    /** 1 = 套餐父行 */
    private Integer isCombo;

    /** 菜品名快照：改名不影响历史订单 */
    private String dishNameSnapshot;
    private String specSnapshotJson;

    private Long unitPrice;
    private Integer qty;
    private Long originAmount;
    private Long discountAmount;
    private Long payableAmount;

    private Integer refundQty;
    /** 已退金额（分）：累计份额法记账，最后一笔自动补齐尾差（R13） */
    private Long refundedAmount;
    /** 1有效 2已全部退款 */
    private Integer status;
    private Integer sort;
}
