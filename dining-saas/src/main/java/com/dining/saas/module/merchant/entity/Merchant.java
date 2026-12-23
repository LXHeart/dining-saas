package com.dining.saas.module.merchant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商户（租户根表）。
 *
 * <p>全系统<b>唯一</b>使用自增主键的表：只为满足"自家门店 = merchant_id = 1"这个约定。
 * 对外一律用 {@code merchantNo}，自增主键永不出接口（方案 9.1 第 4 条）。
 */
@Data
@TableName("merchant")
public class Merchant {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String merchantNo;
    private String name;
    private String shortName;
    private String contactName;
    private String province;
    private String city;
    private String address;
    private String planCode;
    private LocalDateTime expireAt;
    /** 1正常 0停用 2待开通 3欠费停用 */
    private Integer status;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
