package com.dining.saas.module.report.controller;

import com.dining.saas.common.Result;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.report.service.ShiftService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 交接班（接口清单 T12）。
 *
 * <p>资金盘点归收银权限（{@code order:refund}，清单照抄）。
 */
@RestController
@RequestMapping("/admin/shift")
@RequiredArgsConstructor
public class AdminShiftController {

    private final ShiftService shiftService;

    /** T12：旧交班写入关闭；幂等切面在读取历史成功结果前也拒绝 */
    @PostMapping("/handover")
    @RequirePermission("order:refund")
    @Idempotent("shift:handover")
    public Result<ShiftService.HandoverResult> handover(
            @RequestBody(required = false) ShiftService.HandoverRequest req) {
        return Result.ok(shiftService.handover(
                req == null ? new ShiftService.HandoverRequest(null, null) : req));
    }
}
