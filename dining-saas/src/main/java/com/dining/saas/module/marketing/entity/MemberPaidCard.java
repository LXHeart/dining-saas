package com.dining.saas.module.marketing.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 会员持有的付费卡（{@code member_paid_card}，接口清单 M35 开卡 / M36）。
 *
 * <p>同一会员可重复购买，每张卡有效期独立计算（表上没有 member+product 唯一键）。
 *
 * <p>状态机：{@code 1 有效 → 0 已过期 / 2 已退款作废}；
 * 过期靠 {@code idx_end(end_at, status)} 扫描或查询时惰性判定。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("member_paid_card")
public class MemberPaidCard extends BaseEntity {

    private Long memberId;

    private Long productId;

    /** 卡号（对外，(merchant_id, card_no) 唯一） */
    private String cardNo;

    private LocalDateTime startAt;

    private LocalDateTime endAt;

    /** 1 有效 0 已过期 2 已退款作废 */
    private Integer status;

    /** 权益使用计数 */
    private Integer usedCount;

    /** 剩余权益快照 —— 购买时从产品 benefits_json 拷贝，每月发券/折扣使用后递减 */
    private String benefitsRemainJson;
}
