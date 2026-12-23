package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 券包（{@code coupon_package}，接口清单 P05 / P06）。
 *
 * <p>{@code items_json} 为 {@code [{template_id, qty}]}，
 * {@code price_amount=0} 表示免费领取包。券包的领取 / 售卖流程不在本批接口内，
 * 这里先落配置（建包 / 列表），后续接入发放时直接读这张表。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("coupon_package")
public class CouponPackage extends BaseEntity {

    private String name;

    /** [{template_id, qty}] */
    private String itemsJson;

    /** 券包售价（分）；0 = 免费领取包 */
    private Long priceAmount;

    /** 1 启用 0 停用 */
    private Integer status;
}
