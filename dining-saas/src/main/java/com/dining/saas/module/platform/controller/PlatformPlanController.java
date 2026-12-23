package com.dining.saas.module.platform.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.platform.entity.SaasPackage;
import com.dining.saas.module.platform.service.PlatformPlanService;
import com.dining.saas.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 平台运营后台 · 套餐（接口清单 PP01 / PP02）。
 *
 * <p>套餐是系统字典（DDL 13.1 种子 basic/pro/flagship），
 * 改价/改功能影响下一张账单与新签商户，已出的账不回溯。
 */
@RestController
@RequestMapping("/platform/plan")
@RequiredArgsConstructor
public class PlatformPlanController {

    private final PlatformPlanService planService;

    /** PP01：套餐列表（含下架的，运营要能看到全部档位） */
    @GetMapping("/list")
    @RequirePermission("plan:edit")
    public Result<List<SaasPackage>> list() {
        return Result.ok(planService.list());
    }

    /** PP02：编辑套餐（只改传入字段；金额单位分） */
    @PutMapping("/{code}")
    @RequirePermission("plan:edit")
    public Result<SaasPackage> update(@PathVariable String code,
                                      @RequestBody PlatformPlanService.PackageUpdate req,
                                      HttpServletRequest http) {
        return Result.ok(planService.update(code, req, ip(http)));
    }

    private String ip(HttpServletRequest http) {
        String x = http.getHeader("X-Forwarded-For");
        if (x != null && !x.isBlank()) {
            return x.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }
}
