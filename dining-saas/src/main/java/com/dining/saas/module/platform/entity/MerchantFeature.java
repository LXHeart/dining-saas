package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 租户功能开关（{@code merchant_feature}，PM08）。
 *
 * <p><b>按版本控制，不按版本编译两套代码</b> —— 售卖型 SaaS 的全部功能差异
 * 都落在这张表上：套餐字典（saas_package.features_json）给默认值，
 * 平台可按商户单独覆盖（超套餐开开关 = 定制授权，同样留痕）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("merchant_feature")
public class MerchantFeature extends BaseEntity {

    /** stored_card / paid_card / multi_shop / advanced_report ... */
    private String featureCode;

    /** 1开启 0关闭 */
    private Integer enabled;
}
