package com.dining.saas.module.stored.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.entity.StoredFlow;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * C 端储值（接口清单 M23–M28）。
 *
 * <p><b>会员 ID 只能从 JWT 取，不接受前端传参</b> ——
 * 传一个别人的 memberId 就能退别人的钱，这是资金域最典型的越权。
 *
 * <p>合规三条（方案 1.2，多商家阶段发卡主体是商户）：
 * ① 平台绝不碰储值资金，钱直接进商户商户号；
 * ② 退款入口由产品内置且不能藏——M27 下线后即商户端退款入口（店长后台），
 *    C 端明示规则（M28）但不可自助发起；
 * ③ 赠送金规则必须在充值页明示（M23 原样返回 / M28 统一下发文案）。
 */
@RestController
@RequestMapping("/mini/stored")
@RequiredArgsConstructor
public class MiniStoredController {

    private final StoredValueService storedValueService;
    private final com.dining.saas.module.stored.service.RechargePreparationService preparation;

    /** M23 充值档位。赠送金规则原样返回，前端不得改写或隐藏 */
    @GetMapping("/plans")
    public Result<List<StoredRechargePlan>> plans() {
        return Result.ok(storedValueService.plans());
    }

    /** M24 储值账户：本金 / 赠送金 / 冻结分开返回 */
    @GetMapping("/account")
    public Result<StoredAccount> account() {
        return Result.ok(storedValueService.account(currentMemberId()));
    }

    /**
     * M25 发起充值。资金操作：请求头 {@code Idempotency-Key} 必传，
     * 同键重复请求返回同一张充值单，不会重复扣款。
     */
    @PostMapping("/recharge")
    public Result<com.dining.saas.module.stored.service.RechargePreparationService.View> recharge(
            @RequestBody com.dining.saas.module.stored.service.RechargePreparationService.Request req,
            @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return Result.ok(preparation.submit(req,key));
    }

    @GetMapping("/recharge/requests/{requestId}")
    public Result<com.dining.saas.module.stored.service.RechargePreparationService.View> request(@PathVariable String requestId){
        return Result.ok(preparation.byRequest(requestId));
    }
    @GetMapping("/recharge/orders/{rechargeNo}")
    public Result<com.dining.saas.module.stored.service.RechargePreparationService.View> order(@PathVariable String rechargeNo){
        return Result.ok(preparation.byOrder(rechargeNo));
    }

    /** M26 储值流水（分页） */
    @GetMapping("/flow")
    public Result<PageResult<StoredFlow>> flow(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(required = false) Integer bizType,
            @RequestParam(required = false) Integer accountType) {
        return Result.ok(storedValueService.flow(currentMemberId(), page, pageSize,
                bizType, accountType));
    }

    /**
     * M27 储值退款申请 —— <b>已下线（2026-10-23 产品决议）</b>：
     * 储值退款统一由商户端受理（{@code /admin/member/{id}/stored-refund}，
     * 见 AdminMemberController，operator_id 落库追责到人）。C 端无自助退款入口，
     * 保留本注释占位接口号，避免 M23–M28 编号断档引起文档误读。
     */

    /** M28 退款规则明示（合规要求，文案由后端统一下发） */
    @GetMapping("/refund-rule")
    public Result<StoredValueService.RefundRuleVO> refundRule() {
        return Result.ok(storedValueService.refundRule());
    }

    private Long currentMemberId() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "未登录");
        }
        return UserContext.requireMemberId();
    }
}
