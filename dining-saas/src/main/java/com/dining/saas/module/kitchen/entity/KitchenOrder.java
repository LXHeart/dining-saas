package com.dining.saas.module.kitchen.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 厨房单（{@code kitchen_order}）。
 *
 * <p><b>只在支付成功后推单。</b>未支付就推单，顾客跑单了后厨已经做上了 ——
 * 所以推单挂在 {@code confirmPaid} 之后，而不是 {@code create} 之后。
 *
 * <p>首版约定：<b>一张订单对应一张厨房单</b>（加菜走新订单）。
 * {@code uk_merchant_kitchen_no} 是唯一键，{@code order_id} 不是 ——
 * 将来要支持"追加推单"时也不用改表。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("kitchen_order")
public class KitchenOrder extends BaseEntity {

    private Long shopId;
    private Long orderId;

    /** 厨房单号（对外） */
    private String kitchenNo;

    private Long sessionId;
    private String tableNoSnapshot;

    /** 0待接单 1制作中 2已完成 3已取消 */
    private Integer status;

    /** 取消来源 0历史无标记 1退款自动 2人工（K09）——status=3 才有意义 */
    private Integer cancelSource;
    /** 人工取消原因 1重复推票 2测试联调单 3其他（cancel_source=2 时必填） */
    private Integer cancelReason;
    /** 人工取消备注（原因=3 时必填，≤200 字） */
    private String cancelRemark;
    /** 人工取消操作人 admin_user.id（退款自动撤票为 NULL） */
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
    private Long cancelledBy;
    private LocalDateTime cancelledAt;

    /** 0普通 1加急 */
    private Integer priority;

    private LocalDateTime acceptedAt;
    private LocalDateTime finishedAt;

    /** 用餐人数（查询时由 dining_session.people_count 回填给 KDS 卡片，非表字段） */
    @TableField(exist = false)
    private Integer pax;

    /** Paid order's preparation remark; query projection only, separate from cancellation reason. */
    @TableField(exist = false)
    private String customerRemark;
}
