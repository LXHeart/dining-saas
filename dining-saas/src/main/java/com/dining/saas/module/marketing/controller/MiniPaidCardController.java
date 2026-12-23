package com.dining.saas.module.marketing.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.marketing.service.PaidCardService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * C 端付费会员卡（接口清单 M34–M36）。
 *
 * <p>会员 ID 只从 JWT 取。购卡（M35）是资金操作，请求头 {@code Idempotency-Key} 必传，
 * 失败重试复用同一个值 —— 同键重复请求返回同一订单与支付参数，不重复扣款。
 */
@RestController
@RequestMapping("/mini/paidcard")
@RequiredArgsConstructor
public class MiniPaidCardController {

    private final PaidCardService paidCardService;

    /** M34 付费卡产品列表（仅上架产品） */
    @GetMapping("/products")
    public Result<List<PaidCardService.ProductView>> products() {
        return Result.ok(paidCardService.products());
    }

    /** M35 购买付费卡 */
    @PostMapping("/buy")
    public Result<PaidCardService.BuyResult> buy(@RequestBody BuyRequest req) {
        // 必须先于 service 的 @Idempotent：历史成功缓存也不能重新发出购卡支付参数。
        paidCardService.requireSaleOpen();
        if (req == null || req.productId() == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数 productId");
        }
        return Result.ok(paidCardService.buy(currentMemberId(), req.productId()));
    }

    /** M36 我持有的付费卡（有效卡在前，按到期时间升序） */
    @GetMapping("/mine")
    public Result<List<PaidCardService.CardView>> mine() {
        return Result.ok(paidCardService.mine(currentMemberId()));
    }

    public record BuyRequest(Long productId) {
    }

    private Long currentMemberId() {
        CurrentUser u = UserContext.get();
        if (u == null || u.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "未登录");
        }
        return UserContext.requireMemberId();
    }
}
