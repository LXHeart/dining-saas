package com.dining.saas.module.account.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 商户级操作日志（{@code admin_operation_log}）。
 *
 * <p><b>日志只增不改</b>，保留 180 天。
 * 自用阶段也建议做 —— 将来查"谁把价格从 180 改成了 18"全靠它。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("admin_operation_log")
public class AdminOperationLog extends BaseEntity {

    private Long userId;

    /**
     * 模块名（overview/dish/home/table/order/member/report/account）。
     * 字段名必须与 DDL 列名 {@code module} 一致 —— 之前叫 moduleName，
     * 驼峰映射会生成不存在的 {@code module_name} 列，INSERT 直接报错
     * （此前该方法无调用方，错误一直潜伏；A02 登出留痕第一个踩中）。
     * 与 {@code PlatformOperationLog#module} 的命名保持一致。
     */
    private String module;
    private String action;
    private String targetType;
    private Long targetId;
    /** 改前值快照 */
    private String beforeJson;
    /** 改后值快照 */
    private String afterJson;
    private String ip;
}
