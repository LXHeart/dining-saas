package com.dining.saas.module.table.controller;

import com.dining.saas.common.Result;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 桌台（接口清单 T01–T06 + 契约新增 T14/T15 桌码物料）。
 *
 * <p>开台 / 并台 / 转台 / 清台是<b>资金链路的起点与终点</b>：
 * 开台建会话、并台挪钱、清台收口 —— 每一步的状态错了，结账口径就乱了。
 * 权限全部走 {@code table:operate}，唯桌码三例外：重置（T06）影响在用顾客，
 * 物料两端点（T14/T15，IF-SF-018）持续回显当前 qr_token 并产出可印刷码图 ——
 * 三者都归 {@code account:manage}（清单原标注 / api-contract 1.30.0）。
 */
@RestController
@RequestMapping("/admin/table")
@RequiredArgsConstructor
public class AdminTableController {

    private final TableService tableService;
    private final com.dining.saas.module.table.service.SessionPeopleService peopleService;
    private final com.dining.saas.module.table.service.TableQrMaterialService qrMaterial;

    @PutMapping("/session/{sessionNo}/people")
    @RequirePermission("table:operate")
    public Result<com.dining.saas.module.table.service.SessionPeopleService.View> people(@PathVariable String sessionNo,
            @RequestBody com.dining.saas.module.table.service.SessionPeopleService.Request req) {
        return Result.ok(peopleService.update(sessionNo,req,true));
    }

    /** T01：桌台列表（区域分组 + 状态）。qr_token 是机密，任何响应都不返回 */
    @GetMapping("/list")
    @RequirePermission("table:operate")
    public Result<TableService.ListView> list(@RequestParam(required = false) Long shopId) {
        return Result.ok(tableService.list(shopId));
    }

    /**
     * T02：开台（建 dining_session）。
     *
     * <p>幂等两态（digestFallback=false）：带 {@code Idempotency-Key} 走显式键幂等；
     * 无键直通业务——开台是有状态入口（清台后同参必须能再开），防重复由
     * {@code TableService#open} 的桌行 FOR UPDATE + occupy 条件更新承担（桌非空闲 → 3007）。
     */
    @PostMapping("/open")
    @RequirePermission("table:operate")
    @Idempotent(value = "table:open", digestFallback = false)
    public Result<TableService.OpenResult> open(@RequestBody TableService.OpenRequest req) {
        return Result.ok(tableService.open(req));
    }

    /** T03：并台（源会话 status=4 + merged_to 留痕，订单与金额归并目标） */
    @PostMapping("/merge")
    @RequirePermission("table:operate")
    public Result<TableService.MergeResult> merge(@RequestBody TableService.MergeRequest req) {
        return Result.ok(tableService.merge(req));
    }

    /** T04：转台（只改归属，不产生新订单） */
    @PostMapping("/transfer")
    @RequirePermission("table:operate")
    public Result<TableService.TransferResult> transfer(@RequestBody TableService.TransferRequest req) {
        return Result.ok(tableService.transfer(req));
    }

    /** T05：清台（置空闲；有未结消费拒绝） */
    @PostMapping("/close")
    @RequirePermission("table:operate")
    public Result<TableService.CloseResult> close(@RequestBody TableService.CloseRequest req) {
        return Result.ok(tableService.close(req));
    }

    /** T06：生成/重置桌码。旧码立即失效，操作写 admin_operation_log */
    @PostMapping("/{id}/qrcode")
    @RequirePermission("account:manage")
    public Result<TableService.QrResult> resetQr(@PathVariable Long id) {
        return Result.ok(tableService.resetQrCode(id));
    }

    /**
     * T14：单桌桌码物料（api-contract 1.30.0 IF-SF-018-A）。
     *
     * <p>GET 只读幂等：不挂 {@code @Idempotent}、不写 {@code admin_operation_log}；
     * 本端点不生成不轮换 token（轮换唯一入口是上面的 T06 重置），qrToken 为
     * account:manage 下的受控回显。校验序（桌台存在/范围 → 停用 → 3020 → scene
     * → 3018）见 {@code TableQrMaterialService#material}。
     */
    @GetMapping("/{id}/qrcode/material")
    @RequirePermission("account:manage")
    public Result<com.dining.saas.module.table.service.TableQrMaterialService.MaterialView> material(
            @PathVariable Long id) {
        return Result.ok(qrMaterial.material(id));
    }

    /**
     * T15：批量桌码打包（api-contract 1.30.0 IF-SF-018-B）。
     *
     * <p>成功 = HTTP 200 + {@code application/zip} 二进制（<b>不走 Result 信封</b>）；
     * 各类拒绝仍走 BizException → GlobalExceptionHandler → HTTP 200 + Result 信封，
     * 前端按 Content-Type（application/zip vs application/json）分支。
     */
    @GetMapping("/qrcode/batch")
    @RequirePermission("account:manage")
    public org.springframework.http.ResponseEntity<byte[]> qrcodeBatch(
            @RequestParam(required = false) String shopId,
            @RequestParam(required = false) String zones) {
        return qrMaterial.batch(shopId, zones);
    }
}
