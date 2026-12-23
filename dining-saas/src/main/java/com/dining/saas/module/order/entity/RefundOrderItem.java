package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 退款行快照（{@code refund_order_item}，R13）。
 *
 * <p>退款失败冲正的唯一依据：没有它，冲正只能整单盲回滚，
 * {@code order_item} 的已退数量/金额恢复不了，行状态从此对不上账。
 * 只增不改 —— 冲正按 {@code (merchant_id, refund_no)} 整批读取。
 */
@Data
@TableName("refund_order_item")
public class RefundOrderItem {

    @TableId(type = IdType.INPUT)
    @TableField(fill = FieldFill.INSERT)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private Long merchantId;

    private String refundNo;

    private Long orderItemId;

    /** 本笔退的份数 */
    private Integer qty;

    /** 本笔退的金额（分） */
    private Long amount;

    private LocalDateTime createdAt;
}
