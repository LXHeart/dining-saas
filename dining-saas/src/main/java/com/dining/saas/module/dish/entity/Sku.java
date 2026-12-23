package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * SKU（{@code sku}）—— 菜品的可售最小单位。
 *
 * <p><b>无规格菜品也有且仅有一条 sku</b>（{@code spec_signature=''}），
 * 这样下单扣库存、日限量（{@code sku_stock}）都只有一条链路，不用按"有无规格"分叉。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sku")
public class Sku extends BaseEntity {

    private Long dishId;

    /** 规格组合指纹（规格值排序后拼接），无规格时为空串 */
    private String specSignature;

    /** 内部编码 / 条码 */
    private String skuCode;

    /** 相对 dish.price 的加价（分） */
    private Long priceDelta;

    /** 1启用 0停用 */
    private Integer status;
}
