package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 付费会员卡产品（{@code paid_card_product}，接口清单 P07–P09 / M34 / M35）。
 *
 * <p>产品必须全部由商户后台配置，不能写死（方案 5.1）。
 * {@code benefits_json} 形如
 * {@code {"discount_percent":95,"monthly_coupons":[{"template_id":1,"qty":4}]}}。
 *
 * <p><b>编辑只影响之后购买的卡</b>：会员手里的卡在购买时把权益快照进
 * {@code member_paid_card.benefits_remain_json}，改产品不会动已售出的卡。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("paid_card_product")
public class PaidCardProduct extends BaseEntity {

    /** 如：99 元月卡 */
    private String name;

    /** 售价（分） */
    private Long priceAmount;

    /** 购买后有效天数 */
    private Integer validDays;

    /** 权益 JSON：{discount_percent, monthly_coupons:[{template_id,qty}]} */
    private String benefitsJson;

    /** 1 上架 0 下架 */
    private Integer status;
}
