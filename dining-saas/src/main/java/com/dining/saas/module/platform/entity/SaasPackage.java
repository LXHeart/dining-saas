package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * SaaS 套餐字典（{@code saas_package}，PP01/PP02）。
 *
 * <p>系统级只读字典（DDL 白名单表，不参与租户隔离），种子数据见 DDL 13.1：
 * basic / pro / flagship 三档。价格是<b>年费（分）</b>，平台只做 B2B 服务费，
 * 不按交易抽佣 —— 路径 A 下钱直接进商户自己的商户号，平台碰资金就是二清。
 */
@Data
@TableName("saas_package")
public class SaasPackage {

    @TableId
    private Long id;

    /** basic / pro / flagship */
    private String packageCode;
    private String name;

    /** 年费（分） */
    private Long priceAmount;

    /** 计费周期（月），年费=12 */
    private Integer periodMonth;

    /** 最多门店数 */
    private Integer maxShop;

    /** 最多子账号数 */
    private Integer maxStaff;

    /** 默认开启的功能开关列表（JSON 数组，如 ["stored_card","paid_card"]） */
    private String featuresJson;

    private Integer sort;

    /** 1在售 0下架 */
    private Integer status;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
