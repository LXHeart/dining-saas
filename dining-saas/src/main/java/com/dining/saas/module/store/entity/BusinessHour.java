package com.dining.saas.module.store.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 营业时间（{@code business_hour}）。
 *
 * <p>{@code closeTime < openTime} 表示<b>跨夜时段</b>（如 21:00–02:00），
 * 判断"现在是否营业"必须回退看前一天（见 {@code BusinessHourMatcher}）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("business_hour")
public class BusinessHour extends BaseEntity {

    private Long shopId;

    /** 1–7 周一至周日；8 工作日；9 周末 */
    private Integer dayType;

    /** HH:mm */
    private String openTime;

    /** HH:mm；跨夜时小于 openTime */
    private String closeTime;

    /** 1启用 0停用 */
    private Integer status;
}
