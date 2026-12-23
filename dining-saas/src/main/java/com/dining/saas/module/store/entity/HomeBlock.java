package com.dining.saas.module.store.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 首页区块（{@code home_block}，方案 9.5）—— <b>改推荐位不用发版</b>。
 *
 * <p>{@code startAt / endAt} 支持定时上下线（如午餐时段推商务套餐），
 * NULL 视为不限；C 端只下发当前时刻落在线内的区块。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("home_block")
public class HomeBlock extends BaseEntity {

    private Long shopId;

    /** 1 banner 2 套餐轮播 3 菜品推荐 4 领券 5 储值入口 */
    private Integer type;

    private String title;

    private Integer sort;

    /** 1启用 0停用 */
    private Integer status;

    /** 定时上线，NULL=不限 */
    private LocalDateTime startAt;

    /** 定时下线，NULL=不限 */
    private LocalDateTime endAt;

    /** 扩展配置原文（如 {"interval":5} 轮播间隔秒数），C 端原样透出 */
    private String configJson;
}
