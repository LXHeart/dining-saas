package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 券使用记录（{@code coupon_use_record}）。
 *
 * <p><b>只增不改</b>：这是券的对账凭据（券码 + 订单号 + 实际抵扣额），
 * 供"退款后不再满足门槛需收回券"场景重算（方案 5.3.5）。
 * 对应 Mapper 不提供 update。
 *
 * <p>同样不继承 {@code BaseEntity}：表里没有 {@code created_at} / {@code merchant_id}
 * 以外的公共列（使用时间就是 {@code used_at}）。
 */
@Data
@TableName("coupon_use_record")
public class CouponUseRecord {

    @TableId(type = IdType.INPUT)
    @TableField(fill = FieldFill.INSERT)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private Long merchantId;

    private String couponNo;

    private String orderNo;

    /** 实际抵扣（分） */
    private Long discountAmount;

    private LocalDateTime usedAt;
}
