package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 套餐构成（{@code combo_item}）。
 *
 * <p><b>下单后必须按本表展开成子菜品推 KDS</b> ——
 * 只显示"双人套餐 x1"，厨师没法干活。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("combo_item")
public class ComboItem extends BaseEntity {

    /** 指向 dish.id（type=2 的套餐） */
    private Long comboId;

    /** 子菜品 dish.id */
    private Long dishId;

    private Integer qty;

    /** 1可换同类 */
    private Integer replaceable;

    private Integer sort;
}
