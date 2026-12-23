package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 菜品分类（{@code dish_category}） */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dish_category")
public class DishCategory extends BaseEntity {

    private Long shopId;
    private String name;
    private Integer sort;
    /** 1启用 0停用 */
    private Integer status;
}
