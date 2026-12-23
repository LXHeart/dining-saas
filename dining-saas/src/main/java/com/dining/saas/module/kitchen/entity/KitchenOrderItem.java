package com.dining.saas.module.kitchen.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 厨房单明细（{@code kitchen_order_item}）。
 *
 * <p><b>套餐在这里展开成子菜品，父行不进厨房</b> —— 厨师看到「双人套餐 ×1」没法干活，
 * 他要看到的是「烤鱼 ×1、宽粉 ×2」。
 *
 * <p><b>{@code orderItemId} 指向的是「计价行」而不是「厨房行」</b>，这一点很容易写错：
 * 套餐的子菜品行（{@code order_item.payable_amount = 0}）不承载金额，钱在套餐父行上。
 * 退菜要按计价行算钱、按厨房行划菜，所以这里必须有 {@code orderItemId} 指回父行。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("kitchen_order_item")
public class KitchenOrderItem extends BaseEntity {

    private Long kitchenOrderId;

    /** 关联的订单明细（<b>计价行</b>，退菜按它算钱） */
    private Long orderItemId;

    private Long dishId;
    private String dishName;
    private String specSnapshotJson;

    private Integer qty;

    /** 已退数量（划菜不计入这里，划菜是"已出品"） */
    private Integer refundedQty;

    /** 1 = 由套餐展开而来 */
    private Integer fromCombo;

    /** 0待制作 1制作中 2已出品 3已退菜 */
    private Integer status;

    private Integer sort;

    private LocalDateTime finishedAt;
}
