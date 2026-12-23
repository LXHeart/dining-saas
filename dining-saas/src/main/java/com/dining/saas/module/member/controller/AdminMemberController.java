package com.dining.saas.module.member.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.member.entity.GrowthFlow;
import com.dining.saas.module.member.entity.MemberGrowth;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.entity.PointAccount;
import com.dining.saas.module.member.service.AdminMemberQueryService;
import com.dining.saas.module.member.service.GrowthService;
import com.dining.saas.module.member.service.MemberLevelConfigService;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.stored.service.StoredAdjustService;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.security.RequirePermission;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 商户端 · 会员资产（接口清单 MB01–MB08）。
 *
 * <p>★ 标的两类人工调整必须留操作人 —— {@code point_flow.operator_id} 与
 * {@code growth_flow.operator_id} 会在记流水时自动带上登录态，
 * 商户问"谁动了我的顾客积分"时要能查得出来。
 *
 * <p>MB05 人工调储值是<b>全系统风险最高的接口</b>：单独权限点
 * {@code stored:refund}（与 {@code member:view} 分离）+ 双人确认 +
 * 二次确认（confirm=true）+ before/after 双重留痕，见 {@link StoredAdjustService}。
 */
@RestController
@RequestMapping("/admin/member")
@RequiredArgsConstructor
public class AdminMemberController {

    private final com.dining.saas.module.member.service.AdminMemberAssetService assets;
    private final PointService pointService;
    private final GrowthService growthService;
    private final AdminMemberQueryService memberQueryService;
    private final MemberLevelConfigService levelConfigService;
    private final StoredAdjustService storedAdjustService;
    private final StoredValueService storedValueService;

    /** MB01 会员列表（等级 / 储值 / 积分筛选） */
    @GetMapping("/list")
    @RequirePermission("member:view")
    public Result<PageResult<AdminMemberQueryService.MemberListItem>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer level,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) Long pointMin,
            @RequestParam(required = false) Long pointMax,
            @RequestParam(required = false) Long storedMin,
            @RequestParam(required = false) Long storedMax,
            @RequestParam(required = false) String orderBy) {
        return Result.ok(memberQueryService.list(keyword, level, status,
                pointMin, pointMax, storedMin, storedMax, orderBy, page, pageSize));
    }

    /** MB02 会员资产概览 */
    @GetMapping("/{id}/assets")
    @RequirePermission("member:asset:view")
    public Result<Map<String, Object>> assets(@PathVariable Long id) {
        return Result.ok(assets.read(id));
    }

    /** MB03 人工调积分 ★ */
    @PostMapping("/{id}/adjust-point")
    @RequirePermission("member:view")
    public Result<Map<String, Object>> adjustPoint(@PathVariable Long id,
                                                   @RequestBody AdjustBody body) {
        throw com.dining.saas.security.MemberAssetAccess.manualClosed();
    }

    /** MB04 人工调成长值 ★ */
    @PostMapping("/{id}/adjust-growth")
    @RequirePermission("member:view")
    public Result<Map<String, Object>> adjustGrowth(@PathVariable Long id,
                                                    @RequestBody AdjustBody body) {
        throw com.dining.saas.security.MemberAssetAccess.manualClosed();
    }

    /**
     * MB05 人工调储值 ★★（全系统风险最高：改的是真金白银）。
     * 单独权限点 stored:refund；confirm=true + 复核人双人确认；
     * 幂等：请求头 Idempotency-Key。执行后当天必看 R05 对账结果。
     */
    @PostMapping("/{id}/adjust-stored")
    @RequirePermission("stored:refund")
    public Result<StoredAdjustService.AdjustResult> adjustStored(
            @PathVariable Long id,
            @RequestBody StoredAdjustService.AdjustRequest body) {
        throw com.dining.saas.security.MemberAssetAccess.manualClosed();
    }

    /**
     * MB09 储值余额退款受理（线下场景的商户端出口）：
     * C 端不再提供自助退款入口，会员申请由店员在商户后台受理。
     * 与 {@link StoredValueService#refundApply} 同一条资金纪律 ——
     * 仅本金、FIFO 拆段、1 年时限、拆段守恒；操作人落 {@code stored_refund_order.operator_id}。
     * 请求头 {@code Idempotency-Key} 必传（每次受理一个新键），并透传给服务层
     * 派生稳定退款单号 —— 受理后崩溃，同键重试续跑同一张单，不二次扣款。
     */
    @PostMapping("/{id}/stored-refund")
    @RequirePermission("stored:refund")
    public Result<StoredValueService.RefundResult> storedRefund(
            @PathVariable Long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @RequestBody StoredRefundRequest body) {
        if (body == null || body.refundAmount() == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少退款金额");
        }
        CurrentUser op = UserContext.get();
        return Result.ok(storedValueService.refundApply(id, body.refundAmount(), body.reason(),
                op == null ? null : op.getUserId(), idemKey));
    }

    @GetMapping("/{id}/stored-refund/result")
    @RequirePermission("stored:refund")
    public Result<Map<String,Object>> storedRefundResult(@PathVariable Long id, @RequestParam String requestId) {
        return Result.ok(storedValueService.refundResult(id,requestId));
    }

    public record StoredRefundRequest(Long refundAmount, String reason) {
    }

    /** MB06 等级配置 */
    @GetMapping("/level-config")
    @RequirePermission("member:view")
    public Result<List<MemberLevelConfig>> levels() {
        return Result.ok(growthService.levels());
    }

    /** MB07 保存等级配置（整表保存；权限与查看分离） */
    @PutMapping("/level-config")
    @RequirePermission("account:manage")
    public Result<MemberLevelConfigService.SaveResult> saveLevels(
            @RequestBody com.fasterxml.jackson.databind.JsonNode body) {
        return Result.ok(levelConfigService.save(com.dining.saas.module.member.dto.MemberLevelSaveInput.parse(body)));
    }

    /** MB08 成长值流水 */
    @GetMapping("/{id}/growth-flow")
    @RequirePermission("member:view")
    public Result<List<GrowthFlow>> growthFlow(@PathVariable Long id,
                                               @RequestParam(defaultValue = "20") int limit) {
        throw new BizException(ResultCode.FORBIDDEN,"FLOW_SCOPE_UNAVAILABLE：该流水缺少可验证的经营门店来源，暂不可查看");
    }

    public record AdjustBody(Long delta, String remark) {
    }
}
