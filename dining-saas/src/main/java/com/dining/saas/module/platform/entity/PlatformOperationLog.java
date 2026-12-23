package com.dining.saas.module.platform.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台操作日志（{@code platform_operation_log}）。
 *
 * <p>注意 {@code merchant_id} 在这里的含义是<b>被操作的商户</b>，不是租户隔离字段 ——
 * 这张表不属于任何租户。
 *
 * <p><b>只增不改</b>，保留 180 天。
 * impersonate 出来的操作必须带 {@code impersonate = 1}，
 * 否则事后无从区分"这一笔是商户自己干的，还是平台替他干的"。
 */
@Data
@TableName("platform_operation_log")
public class PlatformOperationLog {

    @TableId
    private Long id;

    /** 操作人 platform_user.id */
    private Long userId;

    /** merchant/onboard/plan/bill */
    private String module;
    private String action;
    private String targetType;
    private Long targetId;

    /** 被操作的商户 */
    private Long merchantId;

    /** 1=以商户身份操作（高危） */
    private Integer impersonate;

    private String beforeJson;
    private String afterJson;
    private String ip;
    private String ua;

    private LocalDateTime createdAt;
}
