package com.dining.saas.module.table.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户端 · 桌台与区域配置（接口清单 S05–S09，权限 {@code account:manage}）。
 *
 * <p>与 {@code AdminTableController}（T 组运营操作）分开：那是"用桌子"，
 * 这是"配桌子" —— 配置权限归 {@code account:manage}（店长级），
 * 开台并台归 {@code table:operate}（店员可用），两者受众不同。
 */
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class TableConfigController {

    private final TableConfigService configService;

    /** IF-BIZ-TABLE-CONFIG-01: configuration-only projection, without table-code credentials. */
    @GetMapping("/table/config/list")
    @RequirePermission("account:manage")
    public Result<List<TableConfigService.TableConfigView>> tables(@RequestParam Long shopId) {
        return Result.ok(configService.tables(shopId));
    }

    /** S05：区域列表 */
    @GetMapping("/table-area/list")
    @RequirePermission("account:manage")
    public Result<List<TableArea>> areas(@RequestParam Long shopId) {
        return Result.ok(configService.areas(shopId));
    }

    /** S06：新建区域（大厅 / 包间 / 二楼，只是展示分组） */
    @PostMapping("/table-area")
    @RequirePermission("account:manage")
    public Result<String> createArea(@RequestBody TableArea area) {
        return Result.ok(configService.createArea(area).toString());
    }

    /**
     * S07：新建桌台。qrToken 只在本响应出现一次（前端拿去生成桌码物料），
     * 之后任何查询都不再回显 —— 桌码是机密。
     */
    @PostMapping("/table")
    @RequirePermission("account:manage")
    public Result<TableConfigService.CreateTableResult> createTable(@RequestBody DiningTable table) {
        return Result.ok(configService.createTable(table));
    }

    /** S08：编辑桌台（桌号 / 座位数 / 区域；桌码重置走 T06） */
    @PutMapping("/table/{id}")
    @RequirePermission("account:manage")
    public Result<Void> updateTable(@PathVariable Long id, @RequestBody DiningTable table) {
        configService.updateTable(id, table);
        return Result.ok(null);
    }

    /** S09：删除桌台（有进行中的会话必须先结账清台） */
    @DeleteMapping("/table/{id}")
    @RequirePermission("account:manage")
    public Result<Void> deleteTable(@PathVariable Long id) {
        configService.deleteTable(id);
        return Result.ok(null);
    }
}
