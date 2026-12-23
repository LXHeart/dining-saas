package com.dining.saas.module.mini.entity;
import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
@Data @EqualsAndHashCode(callSuper=true) @TableName("merchant_membership_policy")
public class MerchantMembershipPolicy extends BaseEntity {
    private String consentVersion;
    private String consentText;
    private Integer enabled;
}
