package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 会员等级配置（{@code member_level_config}）。
 *
 * <p>{@code point_rate} 是积分倍率（100 = 1 倍、150 = 1.5 倍），
 * 高等级多送积分 —— 这是会员体系唯一的"越用越划算"抓手。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("member_level_config")
public class MemberLevelConfig extends BaseEntity {

    private Integer level;
    private String name;

    /** 升级所需累计成长值 */
    private Integer growthThreshold;

    /** 整单折扣：100 = 不打折，95 = 95 折；优先用菜品会员价 */
    private Integer discountPercent;

    /** 积分倍率：100 = 1 倍 */
    private Integer pointRate;

    private String iconUrl;
    private String description;
    private Integer status;
}
