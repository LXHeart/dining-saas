package com.dining.saas.module.marketing.controller;

import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.module.marketing.entity.PaidCardProduct;
import com.dining.saas.module.marketing.dto.PaidCardProductWriteRequest;
import com.dining.saas.module.marketing.service.PaidCardService;
import com.dining.saas.security.RequirePermission;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户端 · 付费卡产品（接口清单 P07–P09）。
 *
 * <p>产品必须全部由商户后台配置（方案 5.1）；编辑只影响之后购买的卡 ——
 * 已售卡的权益是购买时的快照。
 */
@RestController
@RequestMapping("/admin/paidcard")
@RequiredArgsConstructor
public class AdminPaidCardController {

    private final PaidCardService paidCardService;

    /** P07 付费卡产品列表 */
    @GetMapping("/product/list")
    @RequirePermission("report:view")
    public Result<PageResult<PaidCardProduct>> list(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(paidCardService.productList(status, page, pageSize));
    }

    /** P08 建付费卡产品 */
    @PostMapping("/product")
    @RequirePermission("account:manage")
    public Result<Long> create(@RequestBody PaidCardProductWriteRequest product) {
        return Result.ok(paidCardService.createProduct(product.toEntity()));
    }

    /** P09 编辑付费卡产品 */
    @PutMapping("/product/{id}")
    @RequirePermission("account:manage")
    public Result<Void> update(@PathVariable Long id, @RequestBody PaidCardProductWriteRequest product) {
        paidCardService.updateProduct(id, product.toEntity());
        return Result.ok(null);
    }
}
