package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 券实例（{@code coupon_instance}，接口清单 M32 / M33）。
 *
 * <p><b>刻意不继承 {@code BaseEntity}</b>：表里没有 {@code created_at} 列
 * （领取时间就是 {@code obtained_at}），继承会让 INSERT 带出不存在的列。
 * {@code id} / {@code merchantId} 仍由 {@code FillMetaObjectHandler} 按属性名自动填充。
 *
 * <p>状态机：{@code 0 未使用 → 1 已使用 / 2 已过期 / 3 已作废}，
 * 迁移只能单向：核销（0→1）、惰性过期（0→2）、退款收回（1→3）。
 */
@Data
@TableName("coupon_instance")
public class CouponInstance {

    @TableId(type = IdType.INPUT)
    @TableField(fill = FieldFill.INSERT)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private Long merchantId;

    private Long templateId;

    /** 券码（对外，(merchant_id, coupon_no) 唯一） */
    private String couponNo;

    private Long memberId;

    /** 0 未使用 1 已使用 2 已过期 3 已作废 */
    private Integer status;

    private LocalDateTime obtainedAt;

    /** 过期时间 —— 领取时按 valid_type 折算好的确定值，前端直接展示 */
    private LocalDateTime expireAt;

    private LocalDateTime usedAt;

    private String usedOrderNo;

    private LocalDateTime updatedAt;
}
