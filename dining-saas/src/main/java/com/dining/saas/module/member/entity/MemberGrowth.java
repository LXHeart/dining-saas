package com.dining.saas.module.member.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 成长值账户（{@code member_growth}）—— 权威来源，带乐观锁。
 *
 * <p><b>成长值只用来判等级，永不消费、永不兑换。</b>
 * 这是它与积分最本质的区别：积分是负债，成长值只是一个计量。
 * 一旦允许花成长值，"累计成长值"就不再是累计值，等级会来回跳。
 *
 * <p>{@code growth_total} 只增不减（退款冲正只影响当期 {@code growth_value} 的判断口径见
 * {@link GrowthFlow} 的注释）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("member_growth")
public class MemberGrowth extends BaseEntity {

    private Long memberId;

    /** 当前等级内成长值 */
    private Integer growthValue;

    /** 累计成长值（判等级用，只增不减） */
    private Integer growthTotal;

    private Integer level;
    private Integer version;
}
