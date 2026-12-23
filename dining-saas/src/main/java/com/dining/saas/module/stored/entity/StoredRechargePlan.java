package com.dining.saas.module.stored.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 储值充值档位（{@code stored_recharge_plan}）。
 *
 * <p><b>赠送金规则必须在充值页原样明示</b>（方案 1.2 底线③）——
 * 「充 300 送 50」这种格式条款藏起来会无效，所以 {@code giftAmount}
 * 原样返回给前端，前端不得自行改写或隐藏。
 *
 * <p>只支持档位充值，不支持任意金额充值：档位表是充值的唯一入口，
 * 金额由商户后台配置（P13 / P14）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("stored_recharge_plan")
public class StoredRechargePlan extends BaseEntity {

    /** 档位名称，商户配置的原样文案，如「充 300 送 50」 */
    private String name;

    /** 充值本金（分） */
    private Long rechargeAmount;

    /** 赠送金（分，不可退、不折现） */
    private Long giftAmount;

    /** 展示排序（升序） */
    private Integer sort;

    /** 1 启用 0 停用 */
    private Integer status;
}
