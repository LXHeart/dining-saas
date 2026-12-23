package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 菜品规格（{@code dish_spec}）：扁平化为「组 + 值 + 加价」，够用且好渲染 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dish_spec")
public class DishSpec extends BaseEntity {

    private Long dishId;

    /** 规格组，如：辣度 / 份量 / 加料 */
    private String specGroup;

    /** 规格值，如：微辣 / 大份 */
    private String specValue;

    /** 加价（分），可为 0 */
    private Long priceDelta;

    private Integer sort;
    private Integer status;
}
