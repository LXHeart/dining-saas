package com.dining.saas.module.mini.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.member.entity.GrowthFlow;
import com.dining.saas.module.member.service.GrowthService;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.module.mini.service.MiniMemberService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端会员档案（接口清单 M03–M06）。JWT（token_type=member）由拦截器保证，
 * 无权限点（C 端没有权限点体系）。
 *
 * <p><b>会员 ID 只能从 JWT 取，不接受前端传参</b>；
 * X-AppId 上送时必须与 JWT 租户一致（不一致 2003，推导见分册 02）。
 */
@RestController
@RequestMapping("/mini/member")
@RequiredArgsConstructor
public class MiniMemberController {
    private final com.dining.saas.module.mini.service.CustomerIdentityService customerIdentityService;

    @PostMapping("/join")
    public Result<com.dining.saas.module.mini.service.CustomerIdentityService.JoinResult> join(
            @RequestBody com.dining.saas.module.mini.service.CustomerIdentityService.JoinRequest req,
            @RequestHeader(value="Idempotency-Key",required=false) String key) {
        if(req==null || key==null || !key.equals(req.requestId()))
            throw new BizException(ResultCode.PARAM_ERROR,"Idempotency-Key必须与申请号一致");
        return Result.ok(customerIdentityService.join(req));
    }

    @GetMapping("/join-requests/{requestId}")
    public Result<com.dining.saas.module.mini.service.CustomerIdentityService.JoinReceipt> joinReceipt(
            @org.springframework.web.bind.annotation.PathVariable String requestId) {
        return Result.ok(customerIdentityService.joinReceipt(requestId));
    }
    @PostMapping("/join-requests/{requestId}/resume")
    public Result<com.dining.saas.module.mini.service.CustomerIdentityService.JoinResult> resumeJoin(
            @org.springframework.web.bind.annotation.PathVariable String requestId) {
        return Result.ok(customerIdentityService.resumeJoin(requestId));
    }


    private final MiniMemberService miniMemberService;
    private final MiniAppIdResolver miniAppIdResolver;
    private final GrowthService growthService;

    public record UpdateProfileRequest(String nickname, String birthday) {
    }

    public record BindPhoneRequest(String channel, String phoneCode) {
    }

    /** M03 会员概览（等级、储值、积分、券数、付费卡） */
    @GetMapping("/profile")
    public Result<MiniMemberService.ProfileView> profile(
            @RequestHeader(value = "X-AppId", required = false) String appId) {
        miniAppIdResolver.assertMatch(appId);
        return Result.ok(miniMemberService.profile(currentMemberId()));
    }

    /** M04 修改昵称 / 生日 */
    @PutMapping("/profile")
    public Result<MiniMemberService.ProfileUpdateView> updateProfile(
            @RequestHeader(value = "X-AppId", required = false) String appId,
            @RequestBody UpdateProfileRequest req) {
        miniAppIdResolver.assertMatch(appId);
        return Result.ok(miniMemberService.updateProfile(
                currentMemberId(), req.nickname(), req.birthday()));
    }

    /** M05 绑定手机号（微信手机号快速验证，AES 入库，掩码回显） */
    @PostMapping("/bind-phone")
    public Result<MiniMemberService.BindPhoneView> bindPhone(
            @RequestHeader(value = "X-AppId", required = false) String appId,
            @RequestBody BindPhoneRequest req) {
        miniAppIdResolver.assertMatch(appId);
        return Result.ok(miniMemberService.bindPhone(
                currentMemberId(), req.channel(), req.phoneCode()));
    }

    /** M06 等级规则与权益说明 */
    @GetMapping("/levels")
    public Result<MiniMemberService.LevelsView> levels(
            @RequestHeader(value = "X-AppId", required = false) String appId) {
        miniAppIdResolver.assertMatch(appId);
        return Result.ok(miniMemberService.levels(currentMemberId()));
    }

    /**
     * 成长值明细（C 端视角，与 MB08 /admin/member/{id}/growth-flow 同一查询，
     * 仅会员 ID 来源不同：这里只认 JWT，不接受传参）。
     */
    @GetMapping("/growth-flow")
    public Result<List<GrowthFlow>> growthFlow(
            @RequestHeader(value = "X-AppId", required = false) String appId,
            @RequestParam(defaultValue = "20") int limit) {
        miniAppIdResolver.assertMatch(appId);
        return Result.ok(growthService.flow(currentMemberId(), limit));
    }

    private Long currentMemberId() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "请先登录");
        }
        return UserContext.requireMemberId();
    }
}
