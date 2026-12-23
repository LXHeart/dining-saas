package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 平台账单（{@code platform_bill}，PB01–PB03）。
 *
 * <p>路径 A 的计费是 <b>B2B 服务费</b>：钱不经过平台，账单只记「应收」，
 * 线下对公收款后由平台标记已收款。<b>本表不是资金流水</b> ——
 * 交易资金在商户自己的微信商户号里，平台侧无权也无从划拨。
 *
 * <p>{@code merchant_id} 是「被账单的商户」（操作对象），不是租户隔离字段，
 * 与 {@code platform_operation_log} 同语义。
 * 幂等：{@code uk_merchant_month} 保证同一商户同一账期只有一张账单。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("platform_bill")
public class PlatformBill extends BaseEntity {

    /** 对外标识，接口一律用它（不含商户自增 id，防枚举） */
    private String billNo;

    /** 被账单的商户 */
    private Long merchantId;

    /** 账期，格式 YYYY-MM */
    private String billMonth;

    /** 出账时商户所在套餐 */
    private String packageCode;

    /** 应收金额（分） */
    private Long amount;

    /** 0待收款 1已收款 2已取消 */
    private Integer status;

    private LocalDateTime paidAt;

    /** 收款操作人 platform_user.id */
    private Long paidBy;

    private String remark;
}
