package com.dining.saas.module.store.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.store.entity.HomeBlock;
import com.dining.saas.module.store.service.AdminHomeBlockService;
import com.dining.saas.module.store.service.AdminHomeBlockService.ItemInput;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 商户端 · 首页区块配置（接口清单 H01–H07，权限 {@code home:config}）。
 *
 * <p>区块是运营位：改推荐位不发版、午餐时段定时上商务套餐（H02 定时上下线）、
 * 手机端没有拖拽条件时用 ↑↓ 按钮排序（H06）。
 */
@RestController
@RequestMapping("/admin/home")
@RequiredArgsConstructor
public class AdminHomeController {

    private final AdminHomeBlockService blockService;
    private final com.dining.saas.module.store.service.HomePublicationService publication;

    @GetMapping("/block/{id}/content")
    @RequirePermission("home:config")
    public Result<com.dining.saas.module.store.service.HomePublicationService.Content> content(@PathVariable Long id){return Result.ok(publication.content(id));}
    @PostMapping("/block/preview")
    @RequirePermission("home:config")
    public Result<com.dining.saas.module.store.service.HomePublicationService.Preview> preview(@RequestBody com.fasterxml.jackson.databind.JsonNode body){return Result.ok(publication.preview(com.dining.saas.module.store.dto.HomePublicationInput.parse(body,null,false)));}
    @PostMapping("/block/publish")
    @RequirePermission("home:config")
    public Result<Map<String,Object>> publish(@RequestBody com.fasterxml.jackson.databind.JsonNode body,@RequestHeader(value="Idempotency-Key",required=false) String key){return Result.ok(publication.publish(com.dining.saas.module.store.dto.HomePublicationInput.parse(body,key,true)));}
    @GetMapping("/requests/{requestId}")
    @RequirePermission("home:config")
    public Result<Map<String,Object>> request(@PathVariable String requestId){return Result.ok(publication.request(requestId));}

    /** H01：区块列表（含停用 / 未上线，标注此刻是否在线） */
    @GetMapping("/blocks")
    @RequirePermission("home:config")
    public Result<List<AdminHomeBlockService.BlockAdminVO>> blocks(@RequestParam(required=false) Long shopId) {
        return Result.ok(blockService.blocks(shopId));
    }

    /** H02：新建区块（含定时上下线 startAt/endAt，NULL=不限） */
    @PostMapping("/block")
    @RequirePermission("home:config")
    public Result<Long> create(@RequestBody HomeBlock block) {
        return Result.ok(blockService.create(block));
    }

    /** H03：编辑区块 */
    @PutMapping("/block/{id}")
    @RequirePermission("home:config")
    public Result<Void> update(@PathVariable Long id, @RequestBody HomeBlock block) {
        blockService.update(id, block);
        return Result.ok(null);
    }

    /** H04：删除区块（连同内容项） */
    @DeleteMapping("/block/{id}")
    @RequirePermission("home:config")
    public Result<Void> delete(@PathVariable Long id) {
        blockService.delete(id);
        return Result.ok(null);
    }

    /** H05：设置区块内容（全量提交：菜品 / 套餐 / 券模板的有序列表） */
    @PostMapping("/block/{id}/items")
    @RequirePermission("home:config")
    public Result<Void> setItems(@PathVariable Long id, @RequestBody List<ItemInput> items) {
        blockService.setItems(id, items);
        return Result.ok(null);
    }

    /** H06：排序（↑↓ —— 手机端拖拽的降级方案），返回排后的完整列表 */
    @PostMapping("/block/{id}/sort")
    @RequirePermission("home:config")
    public Result<List<AdminHomeBlockService.BlockAdminVO>> sort(@PathVariable Long id,
                                                                 @RequestBody Map<String, String> body) {
        return Result.ok(blockService.move(id, body.get("direction")));
    }

    /** H07：启停（停用后 C 端立即不可见） */
    @PostMapping("/block/{id}/status")
    @RequirePermission("home:config")
    public Result<Void> setStatus(@PathVariable Long id, @RequestBody Map<String, Integer> body) {
        blockService.setStatus(id, body.get("status"));
        return Result.ok(null);
    }
}
