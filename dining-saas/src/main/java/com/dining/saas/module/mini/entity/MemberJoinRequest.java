package com.dining.saas.module.mini.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** Receipt contains only the phone-code digest and encrypted verified phone, never the raw code. */
@Data
@EqualsAndHashCode(callSuper=true)
@TableName("member_join_request")
public class MemberJoinRequest extends BaseEntity {
    private Long customerId;
    private String requestId;
    private String requestHash;
    private String consentVersion;
    private String consentTextHash;
    private String status;
    private String reason;
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy=com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private byte[] phoneEnc;
    private Long memberId;
    private java.time.LocalDateTime leaseUntil;
}
