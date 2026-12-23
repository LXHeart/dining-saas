package com.dining.saas.module.job.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/**
 * 日结对账日志（{@code daily_check_log}）。
 *
 * <p><b>对不平必须告警到人，不能只写一条日志了事。</b>
 * 储值对账差 1 分钱，第一天没人管，第三十天就是一笔说不清的糊涂账。
 *
 * <p>{@code uk_merchant_date_type} 保证同一天同一类型只留一条 ——
 * 定时任务一天可能被手动触发好几次，重复插会撞唯一键。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("daily_check_log")
public class DailyCheckLog extends BaseEntity {

    private LocalDate checkDate;
    private java.time.LocalDateTime checkedAt;
    private java.time.LocalDateTime windowFrom;
    private java.time.LocalDateTime windowTo;

    /** 1储值总分 2积分总分 3冻结悬挂 4通知失败观察 */
    private Integer checkType;

    private Long expectedAmount;
    private Long actualAmount;
    private Long diffAmount;

    /** 1平 0不平 */
    private Integer status;

    /** 差异明细（如对不上的 member_id 列表） */
    private String detailJson;
}
