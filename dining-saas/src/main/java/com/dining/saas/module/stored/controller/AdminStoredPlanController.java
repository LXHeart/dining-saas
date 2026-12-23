package com.dining.saas.module.stored.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.module.stored.dto.StoredRechargePlanWriteRequest;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 商户端储值档位管理（接口清单 P12–P14）。
 *
 * <p>档位是商户调得最多的资金配置之一：查看走 {@code member:view}，
 * 增改走 {@code account:manage}（DDL 字典 {@code is_danger=1} 的高危权限点）。
 * 改价只影响之后的新充值单 —— 已创建的充值单持有金额快照，入账不受影响。
 */
@RestController
@RequestMapping("/admin/stored/plan")
@RequiredArgsConstructor
public class AdminStoredPlanController {

    private final StoredValueService storedValueService;

    /** P12 档位列表 */
    @GetMapping("/list")
    @RequirePermission("member:view")
    public Result<PageResult<StoredRechargePlan>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(storedValueService.listPlans(page, pageSize));
    }

    /** P13 新建档位 */
    @PostMapping
    @RequirePermission("account:manage")
    public Result<Long> create(@RequestBody StoredRechargePlanWriteRequest plan) {
        return Result.ok(storedValueService.createPlan(plan.toEntity()));
    }

    /** P14 编辑档位 */
    @PutMapping("/{id}")
    @RequirePermission("account:manage")
    public Result<Void> update(@PathVariable Long id, @RequestBody StoredRechargePlanWriteRequest plan) {
        storedValueService.updatePlan(id, plan.toEntity());
        return Result.ok(null);
    }
}
