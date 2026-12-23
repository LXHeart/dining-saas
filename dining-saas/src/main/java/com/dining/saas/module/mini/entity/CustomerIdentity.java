package com.dining.saas.module.mini.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** Trusted application-scoped customer. Membership is optional and never implied by login. */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("customer_identity")
public class CustomerIdentity extends BaseEntity {
    private String appid;
    private String openid;
    private String unionid;
    private Long memberId;
    private Integer status;
    private Integer tokenVersion;
    private String consentVersion;
    private java.time.LocalDateTime joinedAt;
}
