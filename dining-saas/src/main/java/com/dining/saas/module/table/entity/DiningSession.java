package com.dining.saas.module.table.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 开台会话（{@code dining_session}）—— 一桌一次就餐的全生命周期。
 *
 * <p>并台<b>不物理删除源会话</b>：置 {@code status=4已并台} 并写 {@code merged_to}，
 * 这是后续对账与投诉追溯的依据（清单 T03）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dining_session")
public class DiningSession extends BaseEntity {

    private Long shopId;
    private Long tableId;

    /** 会话号（对外标识，禁止暴露自增/内部 id） */
    private String sessionNo;

    /** 就餐人数 */
    private Integer peopleCount;
    private Long peopleVersion;
    private String peopleUpdatedByType;
    private Long peopleUpdatedBy;
    private LocalDateTime peopleUpdatedAt;

    /** 1用餐中 2已结账 3已取消 4已并台 */
    private Integer status;

    /** 并台目标 session_id（仅 status=4 时有值） */
    private Long mergedTo;

    /** 累计消费（分）—— 结账（T09）时累计 */
    private Long totalAmount;

    /** 开台操作员 admin_user.id */
    private Long openedBy;
    private LocalDateTime openedAt;
    private LocalDateTime closedAt;
}
