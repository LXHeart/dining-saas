package com.dining.saas.module.pay.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户支付配置（接口清单 PC01–PC04）。
 *
 * <p>走 {@code /admin/**}，需要 {@code pay:config}（DDL 里该权限点 {@code is_danger=1}）。
 *
 * <p><b>响应里绝不会出现任何密钥</b> —— VO 只有"是否已配置"两个布尔，
 * 商户号也只回显前 2 后 2。商户把配置页截图发到群里也不该泄露东西。
 */
@RestController
@RequestMapping("/admin/pay/config")
@RequiredArgsConstructor
public class AdminPayConfigController {

    private final MerchantPayConfigService configService;

    /** PC01 查看（脱敏） */
    @GetMapping
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> get() {
        return Result.ok(configService.getConfig());
    }

    /** PC02 保存。需要二次验证；保存后自动验证一次 */
    @PutMapping
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> save(
            @RequestBody MerchantPayConfigService.SaveRequest req) {
        return Result.ok(configService.saveConfig(req));
    }

    /** PC03 重新验证（商户在微信商户平台改完关联后可手动重试） */
    @PostMapping("/verify")
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> verify(@RequestBody MerchantPayConfigService.VerifyRequest req) {
        return Result.ok(configService.verify(req));
    }

    /** PC04 状态与证书到期告警 */
    @GetMapping("/status")
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> status() {
        return Result.ok(configService.getConfig());
    }

    @GetMapping("/requests/{requestId}")
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> request(@PathVariable String requestId,@RequestParam String operation) {
        return Result.ok(configService.getRequest(requestId,operation));
    }

    @PostMapping("/requests/{requestId}/resume")
    @RequirePermission("pay:config")
    public Result<MerchantPayConfigService.PayConfigVO> resume(@PathVariable String requestId,@RequestBody MerchantPayConfigService.ResumeRequest req) {
        return Result.ok(configService.resume(requestId,req));
    }
}
