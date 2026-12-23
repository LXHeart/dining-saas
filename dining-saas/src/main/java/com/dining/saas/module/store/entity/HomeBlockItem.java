package com.dining.saas.module.store.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 首页区块内容项（{@code home_block_item}）。
 *
 * <p>{@code merchantId} 是<b>冗余字段</b>，专供租户拦截器统一注入 ——
 * 按 {@code blockId} 查询时才不会漏租户条件（DDL 注释）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("home_block_item")
public class HomeBlockItem extends BaseEntity {

    private Long blockId;

    /** 1菜品 2套餐 3券模板 */
    private Integer refType;

    /** dish.id 或 coupon_template.id */
    private Long refId;

    private Integer sort;

    /** 1启用 0停用 */
    private Integer status;
}
