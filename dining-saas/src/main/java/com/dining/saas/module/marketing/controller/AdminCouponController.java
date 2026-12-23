package com.dining.saas.module.marketing.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.marketing.entity.CouponPackage;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.dto.CouponTemplateWriteRequest;
import com.dining.saas.module.marketing.dto.CouponPackageWriteRequest;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商户端 · 券模板与券包（接口清单 P01–P06）。
 *
 * <p>权限划分沿用清单：<b>查看</b>用 {@code report:view}，<b>改动与发放</b>用 {@code account:manage}。
 * 发放（P04）是真金白银的营销支出，走幂等注解防重复群发。
 */
@RestController
@RequestMapping("/admin/coupon")
@RequiredArgsConstructor
public class AdminCouponController {

    private final CouponService couponService;

    /* ---------------- 券模板 ---------------- */

    /** P01 券模板列表（name 模糊 + type / status 筛选） */
    @GetMapping("/template/list")
    @RequirePermission("report:view")
    public Result<PageResult<CouponTemplate>> templateList(
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) Integer type,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(couponService.templates(status, name, type, page, pageSize));
    }

    /** P02 建券模板 */
    @PostMapping("/template")
    @RequirePermission("account:manage")
    public Result<Long> createTemplate(@RequestBody CouponTemplateWriteRequest template) {
        return Result.ok(couponService.createTemplate(template.toEntity()));
    }

    /** P03 编辑券模板（已发放的模板，面额 / 门槛 / 有效期不可改） */
    @PutMapping("/template/{id}")
    @RequirePermission("account:manage")
    public Result<Void> updateTemplate(@PathVariable Long id, @RequestBody CouponTemplateWriteRequest template) {
        couponService.updateTemplate(id, template.toEntity());
        return Result.ok(null);
    }

    /**
     * P04 批量发券（幂等；同一批名单重试不会重复发放）。
     * <p>逐会员独立判定：失败的进 failures 明细，成功部分不回滚。
     */
    @PostMapping("/template/{id}/issue")
    @RequirePermission("account:manage")
    public Result<CouponService.IssueResult> issue(@PathVariable Long id,
                                                   @RequestBody IssueRequest req) {
        if (req == null || req.memberIds() == null || req.memberIds().isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "发放名单不能为空");
        }
        return Result.ok(couponService.issueToMembers(id, req.memberIds()));
    }

    public record IssueRequest(List<Long> memberIds) {
    }

    /* ---------------- 券包 ---------------- */

    /** P05 券包列表（status 筛选） */
    @GetMapping("/package/list")
    @RequirePermission("report:view")
    public Result<PageResult<CouponPackage>> packageList(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(couponService.packages(status, page, pageSize));
    }

    /** P06 建券包 */
    @PostMapping("/package")
    @RequirePermission("account:manage")
    public Result<Long> createPackage(@RequestBody CouponPackageWriteRequest pkg) {
        return Result.ok(couponService.createPackage(pkg.toEntity()));
    }

    /* ---------------- 核销 ---------------- */

    /**
     * T11：扫码核销券（兑换券场景）。
     * <p>核销是资金相关操作：{@code @Idempotent} 保证网络重试返回首次结果
     * 而不是二次扣券；状态机（已使用/过期/作废 → 3004）保证同一张券不会被核两次。
     */
    @PostMapping("/verify")
    @RequirePermission("table:operate")
    public Result<CouponService.VerifyResult> verify(@RequestBody CouponService.VerifyRequest req) {
        return Result.ok(couponService.verify(req));
    }
}
