package com.dining.saas.module.account.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.service.AdminOperationLogQueryService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户级操作日志查询（接口清单 R07）。
 *
 * <p>权限 {@code account:manage} —— 日志里能看到 before/after 与操作人，
 * 与账号管理同级敏感。查询「这个会员被谁动过」是它的头号场景。
 */
@RestController
@RequiredArgsConstructor
public class AdminOperationLogController {

    private final AdminOperationLogQueryService queryService;

    /** R07 操作日志查询 */
    @GetMapping("/admin/operation-log")
    @RequirePermission("audit:tenant:view")
    public Result<PageResult<AdminOperationLogQueryService.Metadata>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) Long targetId,
            @RequestParam(required = false) Long startTime,
            @RequestParam(required = false) Long endTime) {
        return Result.ok(queryService.query(module, userId, action, targetType, targetId,
                startTime, endTime, page, pageSize));
    }
}
