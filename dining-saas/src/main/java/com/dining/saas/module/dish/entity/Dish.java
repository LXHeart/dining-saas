package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 菜品 / 套餐（{@code dish}）。用 {@code type} 区分，不拆两张表 ——
 * 套餐在很多场景下就是"一个菜品"（可被首页区块引用、可被下单）。
 *
 * <p>菜单是<b>门店级</b>的（价格与售罄按门店），会员池才是商户级。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dish")
public class Dish extends BaseEntity {

    private Long shopId;
    private Long categoryId;
    private String name;

    /** 1单品 2套餐 */
    private Integer type;

    private String description;
    private String imageUrl;

    /** 售价（分） */
    private Long price;

    /**
     * 会员价（分）。<b>套餐必须为空</b> —— 套餐已是特价，再打折就是双重让利。
     */
    private Long vipPrice;

    /** 划线原价（分） */
    private Long originPrice;

    private String unit;
    private Integer sort;

    /** 1上架 0下架 */
    private Integer status;

    /** 1售罄。每天高频操作，必须能一键切换并同步到 KDS 与 C 端置灰 */
    private Integer soldOut;

    private LocalDateTime soldOutAt;

    /** 月售，冗余字段，用于排序展示 */
    private Integer monthlySales;
}
