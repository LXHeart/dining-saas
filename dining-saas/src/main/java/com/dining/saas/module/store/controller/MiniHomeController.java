package com.dining.saas.module.store.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.store.service.HomeBlockService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端首页区块（接口清单 M07–M08）。
 *
 * <p>走 {@code /mini/**}，JWT 必须是 {@code token_type=member}，
 * 由 {@code AuthInterceptor} 强制校验；无权限点（登录即可）。
 */
@RestController
@RequestMapping("/mini/home")
@RequiredArgsConstructor
public class MiniHomeController {

    private final HomeBlockService homeBlockService;

    /** M07 首页区块列表（服务端已按 start_at/end_at 定时上下线过滤） */
    @GetMapping("/blocks")
    public Result<List<HomeBlockService.BlockVO>> blocks(
            @RequestParam(required = false) Long shopId) {
        return Result.ok(homeBlockService.blocks(shopId));
    }

    /** M08 区块内容项（菜品/套餐快照 + 券模板快照） */
    @GetMapping("/block/{blockId}/items")
    public Result<List<HomeBlockService.ItemVO>> blockItems(@PathVariable Long blockId) {
        return Result.ok(homeBlockService.items(blockId));
    }
}
