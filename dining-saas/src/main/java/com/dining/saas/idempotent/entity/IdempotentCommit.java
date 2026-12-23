package com.dining.saas.idempotent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 幂等提交凭证（执行栅栏）。对应 DDL 的 {@code idempotent_commit}。
 *
 * <p>与 {@link IdempotentRecord}（占位 / 租约）分工（CR25-003）：
 * <ul>
 *   <li>占位在业务执行<b>之前</b>落库，业务失败或租约接管时会被删除；</li>
 *   <li>本凭证<b>与业务提交在同一事务内</b>落库：业务提交成功 ⇔ 凭证存在。
 *       占位的 {@code result_json} 丢失 / 被清空 / 租约过期，都不能让已提交的业务再执行一次 ——
 *       接管重执行前必须先核对本表；</li>
 *   <li>{@code uk_idempotent_key} 同时是执行栅栏：两个执行者都跑到提交点时，
 *       只有先写入凭证的那次提交生效，后者业务整体回滚并回放先到者的结果。</li>
 * </ul>
 *
 * <p>平台级（跨商户）操作 merchantId 填 <b>0</b>，不允许 NULL（同 {@link IdempotentRecord}）。
 */
@Data
@TableName("idempotent_commit")
public class IdempotentCommit {

    @TableId(type = IdType.INPUT)
    private Long id;

    private String idempotentKey;
    private Long merchantId;
    private String bizType;
    /** 已提交业务的首次结果：接管 / 栅栏命中时据此回放，永不重执行 */
    private String resultJson;
    /** 主体+参数摘要：占位已不在而凭证仍在时，同键不同参照样拒绝（R06 同款约束） */
    private String requestHash;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
