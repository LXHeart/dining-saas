package com.dining.saas.module.merchant.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 门店。一个商户可有多家（受 multi_shop 开关与套餐门店数限制）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("shop")
public class Shop extends BaseEntity {

    private String name;
    /** 1直营 2加盟 */
    private Integer type;
    private String province;
    private String city;
    private String address;
    /** 1营业中 0打烊 */
    private Integer businessStatus;
    /** 1启用 0停用 */
    private Integer status;
}
