package com.dining.saas.module.marketing.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端优惠券（接口清单 M32 / M33）。
 *
 * <p><b>会员 ID 只能从 JWT 取，不接受前端传参</b> ——
 * 传一个别人的 memberId 就能替别人领券、看别人的券，是最典型的越权。
 */
@RestController
@RequestMapping("/mini/coupon")
@RequiredArgsConstructor
public class MiniCouponController {

    private final CouponService couponService;

    /** M32 我的券列表（status 筛选：0 未使用 1 已使用 2 已过期 3 已作废） */
    @GetMapping("/list")
    public Result<PageResult<CouponService.CouponView>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(couponService.myCoupons(currentMemberId(), status, page, pageSize));
    }

    /**
     * M33 领取优惠券（限领校验 + 幂等）。
     * <p>幂等键建议前端生成 UUID 放请求头 {@code Idempotency-Key}，失败重试复用同一个值。
     */
    @PostMapping("/receive/{templateId}")
    public Result<CouponService.ReceiveResult> receive(@PathVariable Long templateId) {
        return Result.ok(couponService.receive(currentMemberId(), templateId));
    }

    private Long currentMemberId() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "未登录");
        }
        return UserContext.requireMemberId();
    }
}
