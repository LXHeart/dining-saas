package com.dining.saas.module.pay.entity;
import com.baomidou.mybatisplus.annotation.*;
import com.dining.saas.common.BaseEntity;
import lombok.*;
import java.time.LocalDateTime;

@Getter @Setter
@TableName("merchant_pay_config_request")
public class MerchantPayConfigRequest extends BaseEntity {
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Long configId;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String channel;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Long actorId;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String operation;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String requestId;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Long expectedVersion;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Long targetVersion;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String payloadHash;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String candidateAppid;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String candidateMchId;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String candidateCertSerialNo;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private byte[] candidateApiV3KeyEnc;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private byte[] candidatePrivateKeyEnc;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String state;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String validationSource;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Integer attempt;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String ownerToken;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private LocalDateTime startedAt;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private LocalDateTime leaseUntil;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private LocalDateTime completedAt;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String reasonCode;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String reasonText;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String resultJson;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private Long previousActiveVersion;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String previousAppid;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String previousMchId;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private byte[] previousApiV3KeyEnc;
}
