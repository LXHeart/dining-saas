package com.dining.saas.module.order.controller;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * C 端下单（接口清单 M14 预览 / M16 下单 / M18 取消 /
 * M17 加菜 / M19 详情 / M20 列表 / M22 支付轮询）。
 *
 * <p>走 {@code /mini/**}，JWT 必须是 {@code token_type=member}，
 * 由 {@code AuthInterceptor} 强制校验，商户账号打不进来。
 */
@RestController
@RequestMapping("/mini/order")
@RequiredArgsConstructor
public class MiniOrderController {

    private final OrderService orderService;
    private final com.dining.saas.module.pay.service.PaymentService paymentService;

    /**
     * 结算预览。<b>与下单共用同一份计算逻辑</b> ——
     * 分成两套实现的那一刻，就是"前端显示 ¥88、实际扣 ¥92"的那一刻。
     */
    @PostMapping("/preview")
    public Result<OrderService.PreviewResult> preview(@RequestBody OrderService.CreateRequest req) {
        return Result.ok(orderService.preview(bindMember(req), requestId()));
    }

    /**
     * 下单（R10 幂等）：网络重试 / 连点 / 页面恢复回放首单，同一购物车只产生一单。
     * 组合支付：先冻结储值 → 再发起微信支付 → 成功则正式扣减
     */
    @PostMapping("/create")
    @Idempotent("mini:order:create")
    public Result<Object> create(@RequestBody OrderService.CreateRequest req) {
        Object outcome = orderService.createMini(bindMember(req), requestId());
        if (outcome instanceof com.dining.saas.module.order.service.OrderQuoteProof.Rejected rejected) {
            Result<Object> result = Result.fail(3014, "报价已失效，请查看变化并重新确认");
            result.setData(rejected);
            return result;
        }
        return Result.ok(outcome);
    }

    private String requestId() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        return attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
                ? servlet.getRequest().getHeader("Idempotency-Key") : null;
    }

    /**
     * 拉起微信支付（M16 第 4 步）。
     *
     * <p>返回的字段可以直接喂给小程序的 {@code wx.requestPayment}。
     * 用<b>商户自己的商户号</b>收款，钱不经过平台。
     */
    @PostMapping("/{orderNo}/prepay")
    public Result<com.dining.saas.module.pay.service.PaymentService.PrepayResult> prepay(
            @PathVariable String orderNo) {
        return Result.ok(paymentService.prepay(orderNo));
    }

    /**
     * 会员取消（R01）：服务端回验订单归属，只有<b>自己的待支付单</b>能取消；
     * 已支付 / 已取消 / 他人订单一律拒绝，不能靠前端隐藏按钮。
     */
    @PostMapping("/{orderNo}/cancel")
    public Result<Void> cancel(@PathVariable String orderNo) {
        orderService.cancelByMember(orderNo, currentMemberId());
        return Result.ok(null);
    }

    /**
     * 加菜（接口清单 M17）：同 session 生成新订单、独立支付。
     *
     * <p>带 {@code @Idempotent}：同一 orderNo + 同一批菜重复提交
     * （网络重试 / 用户连点）返回首次结果，不会加出两份菜。
     */
    @PostMapping("/{orderNo}/add-dish")
    @Idempotent("mini:order:add-dish")
    public Result<OrderService.AddDishResult> addDish(@PathVariable String orderNo,
                                                      @RequestBody AddDishRequest req) {
        return Result.ok(orderService.addDish(orderNo, currentMemberId(), req.items()));
    }

    /** 订单详情（接口清单 M19）：主表 + 明细 + 优惠 + 支付渠道四段，只看得到自己的单 */
    @GetMapping("/{orderNo}")
    public Result<OrderService.OrderDetail> detail(@PathVariable String orderNo) {
        return Result.ok(orderService.detail(orderNo, currentMemberId()));
    }

    /**
     * 我的订单列表（接口清单 M20）：摘要不是详情，明细进详情页再拉。
     * 注意分页信封沿用 {@code PageResult.records}（与全后端一致），
     * 分册 03 写的 {@code list} 字段名差异见交付说明。
     */
    @GetMapping("/list")
    public Result<PageResult<OrderService.OrderSummary>> list(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(required = false) Integer status,
            @RequestParam(required = false) String statusGroup) {
        return Result.ok(orderService.myList(currentMemberId(), page, pageSize, status, statusGroup));
    }

    /** 支付结果轮询（接口清单 M22）：前端兜底，主路径是回调 + WS 推送 */
    @GetMapping("/{orderNo}/pay-status")
    public Result<OrderService.PayStatusResult> payStatus(@PathVariable String orderNo) {
        return Result.ok(orderService.payStatus(orderNo, currentMemberId()));
    }

    /** M17 请求体：对齐前端 mock 的 {@code { items }} 包装 */
    public record AddDishRequest(List<OrderService.Line> items) {
    }

    /**
     * 会员身份只从登录态取，<b>不接受前端传 memberId</b> ——
     * 否则谁都可以拿别人的会员资产买单。
     * 门店/桌台/会话一律由服务端按 sessionNo 解析（R15），
     * 请求里即使带了 shopId/tableId 也只作交叉校验，不作数据来源。
     */
    private OrderService.CreateRequest bindMember(OrderService.CreateRequest req) {
        CurrentUser cu = UserContext.get();
        if (cu == null || cu.getUserId() == null) {
            return req;
        }
        // 只覆盖 memberId，其余原样保留 —— 会员身份必须以 JWT 为准（不能信请求体），
        // 但会话定位方式（sessionNo 或显式三元组）是调用方的选择，不能在这里丢掉
        return new OrderService.CreateRequest(req.sessionNo(), req.shopId(), req.tableId(),
                req.sessionId(), UserContext.optionalMemberId(), req.items(), req.usePoint(), req.useStored(),
                req.couponNo(), req.remark(), req.quoteProof());
    }

    /** 查单 / 加菜的会员归属校验基准 —— 没有登录态就没有"C 端自己的单" */
    private Long currentMemberId() {
        CurrentUser cu = UserContext.get();
        if (cu == null || cu.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "未登录");
        }
        return UserContext.optionalMemberId();
    }

    /** 供前端构造请求时参考：明细行 */
    public record Line(Long dishId, Integer qty) {
    }

    public record DemoLines(List<Line> items) {
    }
}
