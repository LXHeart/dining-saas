package com.dining.saas.module.member.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.member.entity.PointAccount;
import com.dining.saas.module.member.entity.PointFlow;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端积分（接口清单 M29–M31）。
 *
 * <p><b>会员 ID 只能从 JWT 取，不接受前端传参</b> ——
 * 传一个别人的 memberId 就能看到别人的资产，这是最典型的越权。
 */
@RestController
@RequestMapping("/mini/point")
@RequiredArgsConstructor
public class MiniPointController {

    private final PointService pointService;

    /** M29 积分账户 */
    @GetMapping("/account")
    public Result<PointAccount> account() {
        return Result.ok(pointService.account(currentMemberId()));
    }

    /** M30 积分流水 */
    @GetMapping("/flow")
    public Result<List<PointFlow>> flow(@RequestParam(defaultValue = "20") int limit) {
        return Result.ok(pointService.flow(currentMemberId(), limit));
    }

    /**
     * M31 积分规则说明。
     *
     * <p>合规要求：储值支付部分不计积分这件事必须明示给顾客，
     * 藏在规则文档里等于没说（方案 1.2）。
     */
    @GetMapping("/rule")
    public Result<PointRuleConfig> rule() {
        return Result.ok(pointService.rule());
    }

    private Long currentMemberId() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getUserId() == null) {
            throw new com.dining.saas.common.BizException(
                    com.dining.saas.common.ResultCode.UNAUTHORIZED, "未登录");
        }
        return UserContext.requireMemberId();
    }
}
