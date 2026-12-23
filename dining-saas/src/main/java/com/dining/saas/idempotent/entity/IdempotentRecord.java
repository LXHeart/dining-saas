package com.dining.saas.idempotent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 幂等记录。对应 DDL 的 {@code idempotent_record}。
 *
 * <p>平台级（跨商户）操作 merchantId 填 <b>0</b>，不允许 NULL ——
 * NULL 会让租户拦截器静默失效，是串号温床。
 */
@Data
@TableName("idempotent_record")
public class IdempotentRecord {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String idempotentKey;
    private Long merchantId;
    private String bizType;
    /** 首次执行结果，重复请求直接返回它 */
    private String resultJson;
    /** 主体+参数摘要哈希：同键不同参数拒绝回放（R06） */
    private String requestHash;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
