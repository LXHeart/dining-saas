package com.dining.saas.module.member.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 积分规则（接口清单 P10 / P11）。
 *
 * <p>权限划分：查看用 {@code member:view}，保存用 {@code account:manage}。
 * 未配置时查询返回默认值（baseType=1 / pointPerYuan=1 / maxDeductPercent=20 / pointValue=1），
 * 保证商户没做任何配置也能正常下单。
 */
@RestController
@RequestMapping("/admin/point/rule")
@RequiredArgsConstructor
public class AdminPointRuleController {

    private final PointService pointService;

    /** P10 积分规则查询 */
    @GetMapping
    @RequirePermission("member:view")
    public Result<PointRuleConfig> rule() {
        return Result.ok(pointService.rule());
    }

    /** P11 保存积分规则（幂等：Idempotency-Key） */
    @PutMapping
    @RequirePermission("account:manage")
    public Result<Map<String, Boolean>> save(@RequestBody PointRuleConfig rule) {
        pointService.saveRule(rule);
        return Result.ok(Map.of("updated", true));
    }
}
