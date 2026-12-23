package com.dining.saas.module.dish.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * SKU 日限量库存（{@code sku_stock}）。
 *
 * <p>全店估清用 {@code dish.sold_out}（K07 一键估清），
 * <b>精确限量</b>（小龙虾每天 50 份）用本表 —— 两层机制各管一头。
 *
 * <p>{@code version} 是乐观锁：改限量与下单扣减并发时，
 * 靠 {@code WHERE version = ?} 让后提交的一方失败重试，而不是把对方的改动盖掉。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("sku_stock")
public class SkuStock extends BaseEntity {

    private Long skuId;

    /** 库存归属日期 */
    private LocalDate stockDate;

    /** 当日总量 */
    private Integer totalQty;

    /** 已售 */
    private Integer soldQty;

    /** 乐观锁版本号 */
    private Integer version;
}
