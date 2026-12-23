package com.dining.saas.module.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.common.MoneyMath;
import com.dining.saas.common.BusinessDate;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.entity.Sku;
import com.dining.saas.module.dish.mapper.ComboItemMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.dish.mapper.DishSpecMapper;
import com.dining.saas.module.dish.mapper.SkuMapper;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.engine.DiscountAllocator;
import com.dining.saas.module.order.engine.SettlementEngine;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 下单服务（接口清单 M14 预览 / M15 算价 / M16 下单 /
 * M17 加菜 / M19 详情 / M20 列表 / M22 支付轮询）。
 *
 * <p><b>预览与下单共用 {@link SettlementEngine}</b> ——
 * 这是本类最重要的一条约束。分成两套计算的那一刻，
 * 就是"前端显示 ¥88、实际扣 ¥92"的那一刻。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final DishMapper dishMapper;
    private final SkuMapper skuMapper;
    private final SkuStockOccupationService skuStockOccupation;
    private final DishSpecMapper dishSpecMapper;
    private final ComboItemMapper comboItemMapper;
    private final ShopMapper shopMapper;
    private final DiningSessionMapper sessionMapper;
    private final DiningTableMapper tableMapper;
    private final MemberMapper memberMapper;
    private final com.dining.saas.module.table.service.SessionAccessService sessionAccess;
    private final StoredAccountMapper storedAccountMapper;
    private final StoredFlowMapper storedFlowMapper;
    private final OrderMapper orderMapper;
    private final SessionOrderLock sessionOrders;
    private final OrderItemMapper orderItemMapper;
    private final OrderDiscountMapper orderDiscountMapper;
    private final OrderPaymentMapper orderPaymentMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final com.dining.saas.module.pay.service.MerchantPayConfigService payConfigService;
    private final com.dining.saas.module.kitchen.service.KitchenService kitchenService;
    private final com.dining.saas.module.member.service.PointService pointService;
    private final com.dining.saas.module.member.service.GrowthService growthService;
    private final CouponService couponService;
    private final IdGenerator idGenerator;
    private final OrderQuoteProof quoteProof;
    private final java.time.Clock businessClock;
    private final com.dining.saas.module.dish.mapper.SkuStockMapper quoteStocks;

    /** R2 测试口子：false 时无支付配置也允许下单（默认 true，生产语义不变） */
    @org.springframework.beans.factory.annotation.Value("${dining.pay.require-config-on-order:true}")
    private boolean requireConfigOnOrder;

    /**
     * 待支付单的支付窗口（分钟）—— 三处同口径：{@code PaymentService.EXPIRE_MINUTES}
     * （首次拉起支付时冻结进 payment_order.expire_at）、{@code OrderTimeoutJob.TIMEOUT_MINUTES}
     * （超时任务对建单时间的廉价预过滤）、本类 create 响应的 payDeadline 起点。
     * 截止的权威推导唯一实现在 {@link #payDeadlineOf}。
     */
    public static final int PAY_DEADLINE_MINUTES = 15;

    /**
     * 下单请求。
     *
     * <p>C 端（M14/M16）只传 {@code sessionNo}：门店/桌台/会话一律由服务端从
     * 受信任会话解析（R15），客户端传入的 shopId/tableId/sessionId 若与会话不一致直接拒绝。
     * 店员代客下单（T07）走显式三元组 —— 上游已用行锁校验过会话。
     */
    public record CreateRequest(String sessionNo,
                                Long shopId,
                                Long tableId,
                                Long sessionId,
                                Long memberId,
                                List<Line> items,
                                long usePoint,
                                boolean useStored,
                                String couponNo,
                                String remark,
                                @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                String quoteProof) {

        /** Preserve the original canonical constructor and serialized null shape. */
        public CreateRequest(String sessionNo, Long shopId, Long tableId, Long sessionId, Long memberId,
                             List<Line> items, long usePoint, boolean useStored, String couponNo, String remark) {
            this(sessionNo, shopId, tableId, sessionId, memberId, items, usePoint, useStored, couponNo, remark, null);
        }

        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unknown order field: " + name);
        }

        /** 店员/内部路径：显式三元组（上游已锁定并校验会话） */
        public static CreateRequest forStaff(Long shopId, Long tableId, Long sessionId,
                                             Long memberId, List<Line> items,
                                             long usePoint, boolean useStored, String remark) {
            return new CreateRequest(null, shopId, tableId, sessionId, memberId, items,
                    usePoint, useStored, null, remark);
        }

        /** C 端路径：会话号 + 会员资产选项 */
        public static CreateRequest forMini(String sessionNo, Long memberId, List<Line> items,
                                            long usePoint, boolean useStored,
                                            String couponNo, String remark) {
            return new CreateRequest(sessionNo, null, null, null, memberId, items,
                    usePoint, useStored, couponNo, remark);
        }

        /** 显式三元组直建（店员/内部路径，等价 {@link #forStaff}） */
        public CreateRequest(Long shopId, Long tableId, Long sessionId, Long memberId,
                             List<Line> items, long usePoint, boolean useStored, String remark) {
            this(null, shopId, tableId, sessionId, memberId, items, usePoint, useStored, null, remark);
        }
    }

    /** 明细行：dishId + skuId + 规格组合唯一确定一行（同组合多行合并数量） */
    public record Line(Long dishId, Long skuId, List<Long> specIds, Integer qty) {

        /** 兼容入口：不带规格/SKU 的简写（测试与店员路径） */
        public Line(Long dishId, Integer qty) {
            this(dishId, null, null, qty);
        }
    }

    /**
     * 预览结果（与下单结果结构一致，前端可直接复用渲染）。
     *
     * <p>{@code pointAmount} 是积分抵现的<b>金额（分）</b>，{@code pointUsed} 是本次实际
     * 抵扣<b>使用的积分个数</b>（= pointAmount / point_value，与 {@link #create} 落
     * point_flow 的扣减数量同一换算）。两者在 point_value≠1 时不相等，前端展示
     * 「积分抵现（N 分）」必须读 pointUsed，不能把分币金额当积分数（BUG-c7-10）。
     */
    public record PreviewResult(long originAmount,
                                long discountAmount,
                                long pointAmount,
                                long pointUsed,
                                long storedPrincipalAmount,
                                long storedGiftAmount,
                                long wxpayAmount,
                                long payAmount,
                                long maxPointUsable,
                                List<String> notes,
                                List<SettlementEngine.DiscountLine> lines,
                                OrderQuoteProof.Quote quote) {
        public PreviewResult(long originAmount, long discountAmount, long pointAmount, long pointUsed,
                             long storedPrincipalAmount, long storedGiftAmount, long wxpayAmount, long payAmount,
                             long maxPointUsable, List<String> notes, List<SettlementEngine.DiscountLine> lines) {
            this(originAmount, discountAmount, pointAmount, pointUsed, storedPrincipalAmount, storedGiftAmount,
                    wxpayAmount, payAmount, maxPointUsable, notes, lines, null);
        }
    }

    /* ==================== 预览 ==================== */

    public PreviewResult preview(CreateRequest req) {
        return preview(req, null);
    }

    /** M14 is read-only; K binds its proof but creates no idempotency/asset record. */
    public PreviewResult preview(CreateRequest req, String requestId) {
        boolean signed = requestId != null && !requestId.isBlank();
        if (signed) OrderQuoteProof.requireKey(requestId);
        validateMemberIntent(req);
        List<Line> items = signed ? OrderQuoteProof.normalize(req.items()) : mergeAndValidateLines(req.items());
        SessionContext sc = resolveSession(req, true);
        PricedCart cart = resolvePrices(items, sc.shopId());
        QuoteSnapshot snapshot = calculateSnapshot(cart, req, false);
        OrderQuoteProof.Quote quote = null;
        if (signed) {
            var context = quoteProof.context(req, sc.sessionId(), sc.shopId(), sc.tableId());
            var quoteItems = quoteItems(cart, req.memberId() != null);
            quote = new OrderQuoteProof.Quote(1, requestId,
                    quoteProof.sign(context, requestId, OrderQuoteProof.selectionHash(req, items),
                            quoteHash(snapshot, quoteItems)), quoteItems);
        }
        return snapshot.preview(quote);
    }

    /** Only this mini entry requires the quotation. Existing staff/internal callers retain create(). */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Object createMini(CreateRequest req, String requestId) {
        // The controller is inside IdempotentAspect: existing receipts have already replayed.
        OrderQuoteProof.requireKey(requestId);
        var permit = admission.begin();
        validateMemberIntent(req); // Guest asset requests remain 3016, including changed membership.
        List<Line> items = OrderQuoteProof.normalize(req.items());
        SessionContext sc = resolveSession(req, false);
        permit.require(sc.shopId(), "ORDER_CREATE");
        var context = quoteProof.context(req, sc.sessionId(), sc.shopId(), sc.tableId());
        quoteProof.requireAvailable();
        if (req.quoteProof() == null) {
            return OrderQuoteProof.Rejected.of(requestId, null, "QUOTE_REQUIRED", List.of());
        }
        var verified = quoteProof.verify(req.quoteProof(), context, requestId,
                OrderQuoteProof.selectionHash(req, items));
        LocalDate stockDate = BusinessDate.today(businessClock);
        List<OrderQuoteProof.Affected> unavailable = new ArrayList<>();
        PricedCart cart = resolvePrices(items, sc.shopId(), unavailable);
        preflightStock(cart, unavailable, stockDate);
        // Complete coupon/asset authorization before emitting any terminal availability verdict.
        QuoteSnapshot snapshot = calculateSnapshot(cart, req, true);
        if (!unavailable.isEmpty())
            return OrderQuoteProof.Rejected.of(requestId, req.quoteProof(), "QUOTE_UNAVAILABLE", unavailable);
        if (snapshot.unavailableCoupon())
            return OrderQuoteProof.Rejected.of(requestId, req.quoteProof(), "QUOTE_UNAVAILABLE",
                    List.of(new OrderQuoteProof.Affected("COUPON", req.couponNo())));
        if (!java.util.Objects.equals(verified.memberId(), context.memberId()))
            return OrderQuoteProof.Rejected.of(requestId, req.quoteProof(), "QUOTE_CONTEXT_CHANGED", List.of());
        if (!verified.quoteHash().equals(quoteHash(snapshot, quoteItems(cart, req.memberId() != null))))
            return OrderQuoteProof.Rejected.of(requestId, req.quoteProof(), "QUOTE_CHANGED", List.of());
        return persistOrder(req, sc, cart, snapshot, permit, stockDate);
    }

    /* ==================== 下单 ==================== */

    /**
     * 下单。<b>组合支付的顺序绝对不能改</b>：
     * <pre>
     *   校验 → 冻结储值 → 建单 → 微信支付 → 成功则正式扣减 / 失败或超时则解冻
     * </pre>
     *
     * <p><b>禁止"先收款再扣储值"</b>。反了会出现：微信收了钱、储值没扣成 → 重复让利。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Order create(CreateRequest req) {
        var permit=admission.begin();
        // 入口统一校验 + 同组合合并（与店员代客下单同口径）：
        // qty 非正数直接拒绝；同 dishId+sku+规格 多行必须合并数量
        List<Line> items = mergeAndValidateLines(req.items());

        // R15：会话/门店/桌台从受信任来源解析，菜品校验门店归属
        SessionContext sc = resolveSession(req, false);
        permit.require(sc.shopId(),"ORDER_CREATE");

        LocalDate stockDate = BusinessDate.today(businessClock);
        PricedCart cart = resolvePrices(items, sc.shopId());
        QuoteSnapshot snapshot = calculateSnapshot(cart, req, false);
        return persistOrder(req, sc, cart, snapshot, permit, stockDate);
    }

    private Order persistOrder(CreateRequest req, SessionContext sc, PricedCart cart,
                               QuoteSnapshot snapshot,
                               com.dining.saas.module.entitlement.service.EntitlementAdmission.Permit permit,
                               LocalDate stockDate) {
        // This is the verified S': no price/rule calculation is allowed after this point.
        SettlementEngine.Result r = snapshot.result();
        Long merchantId = TenantContext.getTenantId();
        String orderNo = generateOrderNo();
        Long orderId = idGenerator.nextId();

        // Conditional stock/asset writes remain in the outer transaction; any failure rolls it back.
        occupySkuStock(orderId, cart, stockDate);

        // 需要微信收款的订单，支付配置必须已验证通过。
        // R2 测试口子：dining.pay.require-config-on-order=false 时放行下单（无支付配置的开发/
        // 测试环境跑通点餐流程用；支付确认仍需配置或 stub mock-notify）。默认 true = 文档 08 的
        // 「能下单但收不到款比不能下单糟得多」语义不变。
        if (r.wxpayAmount() > 0 && requireConfigOnOrder && !isStaffCaller()) {
            payConfigService.requirePayable();
        }

        // 券占用（0→1，R08）：必须在建单动作里完成，券被并发使用时这里 0 行直接拒绝，
        // 订单整体回滚 —— 不能等支付成功才核销，那中间窗口同一张券能被用两次
        long couponDiscount = r.lines().stream()
                .filter(l -> "优惠券".equals(l.source()))
                .mapToLong(SettlementEngine.DiscountLine::amount).sum();
        if (couponDiscount > 0 && req.couponNo() != null && !req.couponNo().isBlank()) {
            couponService.markUsed(req.couponNo(), orderNo, couponDiscount);
        }

        // 1) 冻结储值 —— 不是直接扣！正式扣减要等支付成功
        if (r.storedPrincipalAmount() > 0 || r.storedGiftAmount() > 0) {
            if (req.memberId() == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "非会员不能使用储值支付");
            }
            int n = storedAccountMapper.freeze(merchantId, req.memberId(),
                    r.storedPrincipalAmount(), r.storedGiftAmount());
            if (n == 0) {
                throw new BizException(ResultCode.STORED_NOT_ENOUGH);
            }
            // 余额在冻结那一刻就减少了，所以流水记在这里；confirmPaid 只是销账，不再记
            String bizNo = orderNo;
            recordFlow(merchantId, req.memberId(), bizNo, 4, 1,
                    -r.storedPrincipalAmount(), "下单冻结", "FREEZE:1:" + bizNo);
            if (r.storedGiftAmount() > 0) {
                recordFlow(merchantId, req.memberId(), bizNo, 4, 2,
                        -r.storedGiftAmount(), "下单冻结", "FREEZE:2:" + bizNo);
            }
        }

        // 1.5) 积分抵现：下单即扣。取消/超时/退款三条冲正路径必须全覆盖。
        //      扣的数量由引擎按 point_value 换算，point_flow 落的是真实数量（R09），
        //      之后改配置不影响本单的冲正。
        if (r.pointAmount() > 0) {
            pointService.useForOrder(req.memberId(), orderNo, snapshot.pointUsed());
        }

        // 2) 建单
        Order order = new Order();
        order.setId(orderId);
        order.setMerchantId(merchantId);
        order.setShopId(sc.shopId());
        order.setTradingSnapshotJson(permit.tradingSnapshot(sc.shopId()));
        order.setSessionId(sc.sessionId());
        order.setTableId(sc.tableId());
        order.setMemberId(req.memberId());
        var caller=com.dining.saas.security.UserContext.get();
        if (caller!=null && caller.getTokenType()==com.dining.saas.security.TokenType.CUSTOMER)
            order.setCustomerId(caller.getUserId());
        order.setOrderNo(orderNo);
        order.setStatus(r.wxpayAmount() > 0 ? 0 : 1);   // 需要微信支付 → 待支付
        // 恢复确认页倒计时（D-FIX-03）：待支付单在 create 响应里就要能起算支付窗口 ——
        // 本响应 createdAt 由 DB 填充、恒为 null（FillMetaObjectHandler 不填时间），
        // payDeadline 是其中唯一的窗口事实。口径 = 建单时刻+15min，与超时任务对
        // 无支付单的 created_at+15min 同钟域（now 与 DB 填充钟差秒级，前端容差吸收）；
        // 0 元单出生即已支付（status=1），窗口不存在，保持 null。
        if (r.wxpayAmount() > 0) {
            order.setPayDeadline(LocalDateTime.now().plusMinutes(PAY_DEADLINE_MINUTES));
        }
        order.setOriginAmount(r.originAmount());
        order.setDiscountAmount(r.discountAmount());
        order.setPointAmount(r.pointAmount());
        order.setStoredPrincipalAmount(r.storedPrincipalAmount());
        order.setStoredGiftAmount(r.storedGiftAmount());
        order.setWxpayAmount(r.wxpayAmount());
        order.setCashAmount(0L);
        order.setPayAmount(r.payAmount());
        order.setCouponNo(couponDiscount > 0 ? req.couponNo() : null);
        order.setRemark(req.remark());
        if (r.wxpayAmount() == 0) {
            order.setPaidAt(java.time.LocalDateTime.now());
        }
        if (MoneyMath.add(order.getPointAmount(), order.getStoredPrincipalAmount(),
                order.getStoredGiftAmount(), order.getWxpayAmount(), order.getCashAmount()) != order.getPayAmount()
                || order.getPayAmount() != order.getOriginAmount() - order.getDiscountAmount()
                || r.pointAmount() != MoneyMath.floorRatio(snapshot.pointUsed(), snapshot.pointValue(), 1)) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单渠道金额异常，待核对");
        }
        orderMapper.insert(order);

        // 3) 明细（套餐展开成子行，用于 KDS）
        List<OrderItem> parentItems = new ArrayList<>();
        /** 每行自己产生的会员价优惠 —— 套餐行与非会员价行为 0 */
        List<Long> memberDiscountPerItem = new ArrayList<>();
        int sort = 0;
        for (PricedLine pl : cart.lines()) {
            Dish dish = pl.dish();
            Integer qty = pl.line().qty();

            // 与结算引擎同一口径：套餐不享会员价，vip_price 高于原价时视为无效
            long md = 0;
            if (req.memberId() != null
                    && !Integer.valueOf(2).equals(dish.getType())
                    && pl.vipPrice() != null && pl.vipPrice() > 0
                    && pl.vipPrice() < pl.unitPrice()) {
                md = (pl.unitPrice() - pl.vipPrice()) * qty;
            }

            OrderItem item = new OrderItem();
            item.setId(idGenerator.nextId());
            item.setMerchantId(merchantId);
            item.setOrderId(order.getId());
            item.setDishId(dish.getId());
            item.setSkuId(pl.line().skuId());
            item.setIsCombo(Integer.valueOf(2).equals(dish.getType()) ? 1 : 0);
            item.setDishNameSnapshot(dish.getName());
            item.setSpecSnapshotJson(pl.specSnapshotJson());
            item.setUnitPrice(pl.unitPrice());
            item.setQty(qty);
            item.setOriginAmount(pl.unitPrice() * qty);
            item.setPayableAmount(pl.unitPrice() * qty);
            item.setRefundQty(0);
            item.setRefundedAmount(0L);
            item.setStatus(1);
            item.setSort(sort++);
            orderItemMapper.insert(item);
            parentItems.add(item);
            memberDiscountPerItem.add(md);

            // 套餐：展开子菜品，parent_item_id 指向父行
            if (Integer.valueOf(2).equals(dish.getType())) {
                List<ComboItem> subs = comboItemMapper.selectList(
                        new LambdaQueryWrapper<ComboItem>().eq(ComboItem::getComboId, dish.getId()));
                if (subs.isEmpty()) {
                    throw new BizException(ResultCode.BIZ_ERROR, "套餐未配置子菜品，不能售卖：" + dish.getName());
                }
                for (ComboItem sub : subs) {
                    Dish subDish = dishMapper.selectById(sub.getDishId());
                    OrderItem child = new OrderItem();
                    child.setId(idGenerator.nextId());
                    child.setMerchantId(merchantId);
                    child.setOrderId(order.getId());
                    child.setParentItemId(item.getId());
                    child.setDishId(sub.getDishId());
                    child.setIsCombo(0);
                    child.setDishNameSnapshot(subDish == null ? "" : subDish.getName());
                    child.setUnitPrice(0L);            // 子菜品不单独计价
                    child.setQty(sub.getQty() * qty);
                    child.setOriginAmount(0L);
                    child.setPayableAmount(0L);
                    child.setRefundQty(0);
                    child.setRefundedAmount(0L);
                    child.setStatus(1);
                    child.setSort(sort++);
                    orderItemMapper.insert(child);
                }
            }
        }

        // 3.5) 优惠分摊到行 —— 退款与对账都依赖它。
        allocateDiscountToItems(merchantId, parentItems, memberDiscountPerItem,
                snapshot.couponEligibleLines(), couponDiscount, r.discountAmount());

        // 4) 优惠明细（逐项记录来源，退款按比例分摊全靠它）
        for (SettlementEngine.DiscountLine line : r.lines()) {
            OrderDiscount d = new OrderDiscount();
            d.setId(idGenerator.nextId());
            d.setMerchantId(merchantId);
            d.setOrderId(order.getId());
            d.setSourceName(line.source());
            d.setDiscountAmount(line.amount());
            d.setSourceType(sourceTypeOf(line.source()));
            orderDiscountMapper.insert(d);
        }

        // 5) 支付明细（按渠道拆分，退款按比例分摊全靠它）
        //    CR25-006：建单时所有渠道行一律「待支付」—— 储值此刻只是冻结不是已付，积分虽已扣
        //    但随取消原样冲回；只有支付完成（confirmInternals）才把渠道置已付并写真实支付时间。
        //    日结/交接班按 status>=1 + paid_at 统计有效成交，待支付/取消单因此不再被计成收入。
        //    全额储值 / 0 元单紧接着在本事务内走 confirmInternals，渠道行照常落已付。
        savePayment(merchantId, order, 1, r.wxpayAmount());
        savePayment(merchantId, order, 2, r.storedPrincipalAmount());
        savePayment(merchantId, order, 3, r.storedGiftAmount());
        savePayment(merchantId, order, 4, r.pointAmount());

        // 6) 无需微信收款的支付组合（全额储值 / 全积分 / 0 元单）：建单即支付完成，
        //    但销账必须与微信回调（confirmPaid）、店员结账（confirmForSettle）走同一套
        //    支付完成业务体 confirmInternals：冻结转正式扣减 → 渠道置已付 → 推后厨 → 发积分/成长值。
        //    CR25-007：此前这里只做了"销冻结 + 推后厨"两步，奖励入账被绕过；之后的
        //    confirmPaid 又因订单已是已支付而幂等跳过 —— 全储值单永远拿不到
        //    baseType=2 配置承诺的消费奖励。奖励基数由 PointService.earnBaseFor 按配置裁决：
        //    策略 A（baseType=1）下微信金额为 0 仍是 0 积分，口径不变。
        if (r.wxpayAmount() == 0) {
            confirmInternals(order, null);
        }

        // R5：会话累计消费 = 下单即计入（含未支付单，M13 契约口径）——顾客端/看板
        // 在点单当下就能看到本桌累计。取消在 cancelInternal 冲正、改单按差额调整
        // （StaffOrderService）、退款完成在 RefundService 扣减，并台由 merge 整体随迁。
        if (sc.sessionId() != null) {
            sessionMapper.addTotal(sc.sessionId(), payOf(order));
        }

        log.info("order created: no={}, pay={} (wxpay={}, stored={}+{}, point={}, coupon={})",
                order.getOrderNo(), r.payAmount(), r.wxpayAmount(),
                r.storedPrincipalAmount(), r.storedGiftAmount(), r.pointAmount(),
                couponDiscount > 0 ? req.couponNo() : "-");
        return order;
    }

    /** 支付成功回调后：把冻结额正式扣掉 */
    @Transactional(rollbackFor = Exception.class)
    public void confirmPaid(String orderNo) {
        confirmPaid(orderNo, null);
    }

    /**
     * 支付成功回调后：把冻结额正式扣掉。
     *
     * @param wxTransactionId 微信支付订单号，回填到渠道明细用于退款溯源
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmPaid(String orderNo, String wxTransactionId) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        if (!Integer.valueOf(0).equals(order.getStatus())) {
            // 幂等：已支付 / 已取消的订单再收到回调，直接忽略 ——
            // 已取消的迟到支付由 PayConfirmTxService 走补偿退款（R02），不在这里处理
            log.warn("confirmPaid ignored, orderNo={}, status={}", orderNo, order.getStatus());
            return;
        }
        // 状态闸门（CAS 0→1）：并发第二个 confirmPaid / settle 在这里被挡下
        if (orderMapper.casMarkPaid(order.getId()) == 0) {
            log.warn("confirmPaid lost CAS race, orderNo={}, status={}",
                    orderNo, order.getStatus());
            return;
        }
        confirmInternals(order, wxTransactionId);
        // 会话累计不在这里做：R5 口径下单时已计入（OrderService.create），支付不再重复
    }

    /**
     * 店员结账（T09）专用销账：状态翻转由 settle 自己的 CAS 闸门完成，
     * 这里只做销账体（冻结转正式扣减 + 渠道置位 + KDS + 积分）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmForSettle(Order order) {
        confirmInternals(order, null);
    }

    /**
     * 支付完成销账体 —— <b>所有支付组合的唯一收口</b>（CR25-007）：
     * <ul>
     *   <li>C 端微信回调：{@link #confirmPaid(String, String)}（CAS 0→1 后进入）；</li>
     *   <li>店员结账：{@link #confirmForSettle(Order)}（settle 的 CAS 闸门后进入）；</li>
     *   <li>无需微信收款的下单（全额储值 / 全积分 / 0 元单）：{@link #create(CreateRequest)} 建单后当场进入。</li>
     * </ul>
     * 冻结转正式扣减 → 渠道明细置已付 → 推后厨 → 发积分/成长值。奖励由 PointService /
     * GrowthService 以订单号幂等，重复进入不会重复发；状态翻转（CAS）由各入口自己负责。
     */
    private void confirmInternals(Order order, String wxTransactionId) {
        String orderNo = order.getOrderNo();
        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId()));
        OrderPaymentLedger.requireConserved(order, pays);
        if (order.getStoredPrincipalAmount() > 0 || order.getStoredGiftAmount() > 0) {
            int n = storedAccountMapper.confirm(order.getMerchantId(), order.getMemberId(),
                    order.getStoredPrincipalAmount(), order.getStoredGiftAmount());
            if (n == 0) {
                // 冻结额对不上 = 有并发把同一笔冻结消费了两次，必须告警而不是静默
                log.error("stored confirm mismatch, orderNo={}, memberId={}, p={}, g={}",
                        orderNo, order.getMemberId(),
                        order.getStoredPrincipalAmount(), order.getStoredGiftAmount());
                throw new BizException(ResultCode.BIZ_ERROR, "储值冻结额与原订单不匹配，待核对");
            }
            // 不记流水：消费的会计表达就是冻结那条，这里再记会重复扣
        }

        // 渠道明细同步置为已支付
        LocalDateTime now = java.time.LocalDateTime.now();
        for (OrderPayment p : pays) {
            OrderPayment u = new OrderPayment();
            u.setId(p.getId());
            u.setStatus(1);
            u.setPaidAt(now);
            if (Integer.valueOf(1).equals(p.getPayChannel()) && wxTransactionId != null) {
                u.setTradeNo(wxTransactionId);
            }
            orderPaymentMapper.updateById(u);
        }

        // 推 KDS 必须在支付成功之后
        kitchenService.push(order.getId());

        // 发积分与成长值：同样在支付成功之后。幂等键是订单号，回调重推不会重复发。
        // 顺序不能反：先发积分（倍率按会员当前等级读取，BUG-c7-03）、再记成长值
        // （可能触发升级）—— 即「升级当单按旧等级倍率发放，新倍率从下一单生效」的产品口径。
        if (order.getMemberId() != null) {
            var reward = pointService.earnSnapshotForOrder(order);
            long base = reward.baseAmount();
            long points = reward.awardedPoints();
            if (order.getRewardSnapshotJson() == null) {
                Order rewardUpdate = new Order();
                rewardUpdate.setId(order.getId()); rewardUpdate.setMerchantId(order.getMerchantId());
                rewardUpdate.setRewardSnapshotJson(reward.toJson());
                if (orderMapper.updateById(rewardUpdate) != 1) throw new BizException(ResultCode.BIZ_ERROR, "奖励快照保存失败");
                order.setRewardSnapshotJson(reward.toJson());
            }
            growthService.earnForOrder(order.getMemberId(), order.getOrderNo(), Math.toIntExact(base / 100));
            if (points > 0) {
                log.info("points granted: orderNo={}, base={}, points={}",
                        order.getOrderNo(), base, points);
            }
        }
    }

    /**
     * 会话累计冲正（R5）：取消的订单把下单时计入的金额退回去。
     * 迟到支付的补偿退款不经过这里（订单已取消、金额已冲正），退款扣减只在
     * {@link RefundService} 的完成事务里对未取消订单做。
     */
    private void reverseSessionTotal(Order order) {
        if (order.getSessionId() != null) {
            sessionMapper.addTotal(order.getSessionId(), -payOf(order));
        }
    }

    private static long payOf(Order order) {
        return order.getPayAmount() == null ? 0L : order.getPayAmount();
    }

    /* ==================== 取消（R01） ==================== */

    /**
     * 会员取消：先回验归属，再走取消闸门。
     * 同商户他人订单、其他商户订单、已支付/已取消单一律拒绝。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void cancelByMember(String orderNo, Long memberId) {
        Order order = requireOwnedOrder(orderNo, memberId);
        cancelInternal(order, "member");
    }

    /**
     * 系统/超时取消：订单不存在或已离开待支付态时给出明确结果。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void cancel(String orderNo) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        cancelInternal(order, "system");
    }

    public enum ExpiryCancellation { CANCELLED, NOT_PENDING, NOT_EXPIRED }

    /** Each invocation has an independent transaction; deadline is read only after session/order locks. */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED,
            propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public ExpiryCancellation cancelIfExpired(String orderNo) {
        Order order = sessionOrders.lock(orderNo);
        if (!Integer.valueOf(0).equals(order.getStatus())) return ExpiryCancellation.NOT_PENDING;
        if (payDeadlineOf(order).isAfter(LocalDateTime.now(businessClock))) return ExpiryCancellation.NOT_EXPIRED;
        cancelLocked(order, "timeout");
        return ExpiryCancellation.CANCELLED;
    }

    /**
     * 取消体：只有待支付（status=0）订单可取消，CAS 0→4 抢占状态闸门后
     * 才释放资产（解冻储值、退积分、释放券、作废 KDS）。
     * 并发支付与取消由 casMarkPaid / casMarkCancelled 互斥，只有一个合法终态。
     */
    private void cancelInternal(Order order, String source) {
        cancelLocked(sessionOrders.lock(order.getOrderNo()), source);
    }

    private void cancelLocked(Order order, String source) {
        String orderNo = order.getOrderNo();
        if (orderMapper.casMarkCancelled(order.getId()) == 0) {
            // 没抢到闸门：已被并发支付/取消 —— 明确拒绝，绝不动资产
            int now = orderMapper.selectById(order.getId()).getStatus();
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    now >= 1 && now <= 3 ? "订单已支付，不能取消"
                            : "订单当前状态不能取消");
        }

        if (order.getStoredPrincipalAmount() > 0 || order.getStoredGiftAmount() > 0) {
            if (storedAccountMapper.unfreeze(order.getMerchantId(), order.getMemberId(),
                    order.getStoredPrincipalAmount(), order.getStoredGiftAmount()) != 1) {
                log.error("order cancellation unfreeze mismatch: merchantId={}, orderNo={}, source={}",
                        order.getMerchantId(), orderNo, source);
                throw new BizException(ResultCode.BIZ_ERROR, "订单冻结金额不一致，取消未生效，请核对");
            }
            // 解冻记正流水，把下单时的冻结流水冲掉
            recordFlow(order.getMerchantId(), order.getMemberId(), orderNo, 5, 1,
                    order.getStoredPrincipalAmount(), "取消订单解冻", "UNFREEZE:1:" + orderNo);
            if (order.getStoredGiftAmount() > 0) {
                recordFlow(order.getMerchantId(), order.getMemberId(), orderNo, 5, 2,
                        order.getStoredGiftAmount(), "取消订单解冻", "UNFREEZE:2:" + orderNo);
            }
        }

        // CR25-006：渠道行与资产同步撤销 —— 整单作废，所有渠道回到待支付、清掉支付时间，
        // 报表（status>=1 + paid_at）不再把它算成收入；同时修复历史上把冻结写成已付的行。
        orderPaymentMapper.resetToUnpaid(order.getId());

        // 取消事务只登记可靠释放目标；独立库存恢复事务由原分钟任务兜底。
        skuStockOccupation.releaseOnCancel(order.getId());

        // 已推给后厨的单子要同步作废
        kitchenService.cancelByOrder(order.getId());

        // 抵现的积分按下单时的真实扣减数量原样退回（R09：读流水，不按当前配置重算）
        long usedPoints = pointService.usedPointsOf(orderNo);
        if (order.getMemberId() != null && usedPoints > 0) {
            pointService.refundToMember(order.getMemberId(), "CANCEL:" + orderNo, usedPoints);
        }

        // R5：会话累计冲正（下单时计入过，取消退回）
        reverseSessionTotal(order);

        // 下单时占用的券释放回会员（R08）
        couponService.releaseForOrder(order.getCouponNo(), orderNo);

        log.info("order canceled: orderNo={}, source={}", orderNo, source);
    }

    /* ==================== M15 轻量算价 ==================== */

    /**
     * 购物车算价（接口清单 M15）—— M14 预览的轻量版。
     * 高频调用只算价格、不查会员资产表。会员价属价格口径的一部分，仍要计算。
     */
    public SummaryResult summary(List<Line> items) {
        return summary(items, com.dining.saas.security.UserContext.optionalMemberId());
    }

    public SummaryResult summary(List<Line> items, Long memberId) {
        // 售罄 / 下架校验与 M16 下单同一入口
        List<PricedLine> priced = resolvePrices(mergeAndValidateLines(items), null).lines();

        List<SettlementEngine.Item> engineItems = new ArrayList<>();
        for (PricedLine pl : priced) {
            engineItems.add(new SettlementEngine.Item(
                    pl.dish().getId(), pl.dish().getName(), pl.line().qty(),
                    pl.unitPrice(), pl.vipPrice(),
                    Integer.valueOf(2).equals(pl.dish().getType())));
        }

        // 会员资格来自入口的可信身份；CUSTOMER 游客不享会员价。
        SettlementEngine.Result r = SettlementEngine.settle(engineItems,
                new SettlementEngine.Options(memberId != null, 0, 0, 0, 0, 1, 20, 0, 0, false));

        return new SummaryResult(r.originAmount(), r.discountAmount(), r.payAmount());
    }

    /** M15 响应：三个金额，够购物车展示，别多给诱导前端绕过 M14 */
    public record SummaryResult(long originAmount, long discountAmount, long payableAmount) {
    }

    /* ==================== M17 加菜 ==================== */

    /**
     * 加菜（接口清单 M17）：同 session 生成新订单、独立支付。
     * 加菜部分不重享整单权益（不用积分、储值、券），会员价照常生效。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public AddDishResult addDish(String orderNo, Long memberId, List<Line> items) {
        var permit=admission.begin();
        Order src = requireOwnedOrder(orderNo, memberId);

        if (!Integer.valueOf(1).equals(src.getStatus())
                && !Integer.valueOf(2).equals(src.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, addDishDenyMsg(src.getStatus()));
        }

        // 会话从原单反查（内部受信路径：显式三元组）
        DiningSession session = src.getSessionId() == null ? null
                : sessionMapper.selectById(src.getSessionId());

        // 复用下单全链路（售罄校验 / 会员价 / 优惠分摊 / 渠道明细 / KDS 推送时机全都不另写一套）
        Order added = create(CreateRequest.forStaff(src.getShopId(), src.getTableId(),
                src.getSessionId(), memberId, items, 0L, false,
                "加菜（原单 " + orderNo + "）"));

        // 本次新增的顶层明细行（套餐子行是给 KDS 看的，不单独返回）
        List<OrderItem> parents = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, added.getId())
                        .isNull(OrderItem::getParentItemId)
                        .orderByAsc(OrderItem::getSort));

        List<AddedItem> addedItems = new ArrayList<>();
        for (OrderItem it : parents) {
            addedItems.add(new AddedItem(it.getDishId(), it.getDishNameSnapshot(),
                    it.getUnitPrice(), it.getQty(), it.getOriginAmount(), it.getPayableAmount()));
        }
        // session 为 null 只可能是历史数据缺会话 —— 上面 create 会重新校验，不会静默
        log.debug("addDish session resolved: orderNo={}, session={}",
                orderNo, session == null ? null : session.getSessionNo());

        return new AddDishResult(added.getOrderNo(), added.getStatus(),
                nvl(added.getOriginAmount()), nvl(added.getDiscountAmount()),
                nvl(added.getPointAmount()), nvl(added.getStoredPrincipalAmount()),
                nvl(added.getStoredGiftAmount()), nvl(added.getWxpayAmount()),
                nvl(added.getPayAmount()), added.getCreatedAt(), addedItems);
    }

    /** 3xxx 的 msg 写给人看：顾客要知道下一步该干什么，而不只是被拒绝 */
    private String addDishDenyMsg(Integer status) {
        int s = status == null ? -1 : status;
        return switch (s) {
            case 0 -> "订单还未支付，暂不能加菜，请先完成支付";
            case 3 -> "订单已完成，不能加菜，请重新下单";
            case 4 -> "订单已取消，不能加菜，请重新下单";
            case 5, 6 -> "订单在退款处理中，不能加菜";
            default -> "订单当前状态不能加菜";
        };
    }

    /** M17 响应里的本次新增行（行结构对齐 M19 items[]，去掉退款字段） */
    public record AddedItem(Long dishId, String dishName, Long unitPrice, Integer qty,
                            Long originAmount, Long payableAmount) {
    }

    /** M17 响应：新订单的同构对象（对齐 M16 响应字段）+ 本次新增行 */
    public record AddDishResult(String orderNo, Integer status,
                                long originAmount, long discountAmount,
                                long pointAmount, long storedPrincipalAmount,
                                long storedGiftAmount, long wxpayAmount, long payAmount,
                                LocalDateTime createdAt, List<AddedItem> addedItems) {
    }

    /* ==================== 支付截止（与超时任务同一推导，D-FIX-03） ==================== */

    /**
     * 这笔订单真正的支付截止时间（权威推导，唯一实现）。
     *
     * <p><b>顾客重新拉起过支付时，窗口要从那一刻重新算</b> —— 建单时间是 15 分钟前，
     * 但顾客 1 分钟前才点开收银台，这时候把单子取消掉就是误伤。
     * 所以有支付单时以 {@code payment_order.expire_at} 为准（首次拉起支付即冻结：
     * 首次 prepay+15 分钟，窗口内重拉沿用同一值不延期，过期支付意图拒绝重拉），
     * 没有支付单（下单后一次都没拉起支付）才退回用建单时间 + {@link #PAY_DEADLINE_MINUTES} 分钟。
     *
     * <p>调用方自行判断状态适用性：超时任务 {@code OrderTimeoutJob}（只扫 status=0）
     * 委托本方法取消过期单，行为由 {@code JobFlowTest} 既有用例锁定；M19 详情仅在
     * status=0 时返回该值，其余状态窗口已终结回 null。created_at 异常缺失时兜底
     * 返回 MAX（待核对，不自动取消）。
     */
    public LocalDateTime payDeadlineOf(Order o) {
        PaymentOrder po = paymentOrderMapper.findByOrderNo(o.getOrderNo());
        if (po != null && po.getExpireAt() != null) {
            return po.getExpireAt();
        }
        return o.getCreatedAt() == null
                ? LocalDateTime.MAX
                : o.getCreatedAt().plusMinutes(PAY_DEADLINE_MINUTES);
    }

    /* ==================== M19 订单详情 ==================== */

    /**
     * 订单详情（接口清单 M19）—— 主表 + 明细 + 优惠 + 支付渠道四段。
     */
    public OrderDetail detail(String orderNo, Long memberId) {
        Order order = requireOwnedOrder(orderNo, memberId);

        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())
                        .orderByAsc(OrderItem::getSort));

        List<OrderDiscount> discounts = orderDiscountMapper.selectList(
                new LambdaQueryWrapper<OrderDiscount>()
                        .eq(OrderDiscount::getOrderId, order.getId()));

        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>()
                        .eq(OrderPayment::getOrderId, order.getId()));

        List<OrderDetail.ItemLine> itemDtos = new ArrayList<>();
        for (OrderItem it : items) {
            itemDtos.add(new OrderDetail.ItemLine(it.getDishId(), it.getDishNameSnapshot(),
                    it.getParentItemId(), it.getIsCombo(), it.getUnitPrice(), it.getQty(),
                    nvl(it.getOriginAmount()), nvl(it.getDiscountAmount()),
                    nvl(it.getPayableAmount()), it.getRefundQty(), it.getStatus()));
        }
        List<OrderDetail.DiscountLine> discountDtos = new ArrayList<>();
        for (OrderDiscount d : discounts) {
            discountDtos.add(new OrderDetail.DiscountLine(d.getSourceType(), d.getSourceName(),
                    nvl(d.getDiscountAmount()), d.getOrderItemId()));
        }
        List<OrderDetail.PaymentLine> payDtos = new ArrayList<>();
        for (OrderPayment p : pays) {
            payDtos.add(new OrderDetail.PaymentLine(p.getPayChannel(),
                    channelName(p.getPayChannel()), nvl(p.getAmount()),
                    nvl(p.getRefundedAmount()), p.getStatus(), p.getTradeNo(), p.getPaidAt()));
        }

        // 桌号是订单事实属性，由响应承载（payok 页 F-03「桌号带人数」）；桌已删/tableId 空 → null。
        // peopleCount 取会话当前值（可改、并台后挂目标会话）；会话不存在 → null。
        String tableNo = null;
        if (order.getTableId() != null) {
            DiningTable table = tableMapper.selectById(order.getTableId());
            tableNo = table == null ? null : table.getTableNo();
        }
        Integer peopleCount = null;
        if (order.getSessionId() != null) {
            DiningSession session = sessionMapper.selectById(order.getSessionId());
            peopleCount = session == null ? null : session.getPeopleCount();
        }

        // 支付截止（恢复确认页倒计时，D-FIX-03）：仅待支付单给出权威截止（与超时取消任务
        // 同一推导、同一实现）；其余状态窗口已终结，回 null 不给可被误渲染的时间。
        LocalDateTime payDeadline = Integer.valueOf(0).equals(order.getStatus())
                ? payDeadlineOf(order) : null;

        return new OrderDetail(order.getOrderNo(), order.getStatus(), order.getShopId(),
                order.getTableId(), order.getSessionId(), order.getMemberId(),
                tableNo, peopleCount,
                nvl(order.getOriginAmount()), nvl(order.getDiscountAmount()),
                nvl(order.getPointAmount()), nvl(order.getStoredPrincipalAmount()),
                nvl(order.getStoredGiftAmount()), nvl(order.getWxpayAmount()),
                nvl(order.getPayAmount()), nvl(order.getCashAmount()), order.getRemark(),
                order.getCreatedAt(), order.getPaidAt(), order.getCompletedAt(),
                payDeadline,
                itemDtos, discountDtos, payDtos,
                /* C 端 payok 页展示「本单获得 X 积分」；按流水取实发值，不按金额反推 */
                pointService.earnedOf(order.getOrderNo()));
    }

    /**
     * M19 响应。不含任何表主键：对外只认 orderNo 维度的业务字段。
     *
     * <p>{@code payDeadline} 为权威支付截止（api-contract 1.29.0）：status=0 时非空
     * （{@code payment_order.expire_at ?? created_at+15min}，与超时取消任务同一推导，
     * 重拉支付不改变该值）；其他状态 null。前端只作倒计时锚点，状态判定以 status 为准。
     */
    public record OrderDetail(String orderNo, Integer status,
                               Long shopId, Long tableId, Long sessionId, Long memberId,
                               String tableNo, Integer peopleCount,
                               long originAmount, long discountAmount,
                               long pointAmount, long storedPrincipalAmount,
                               long storedGiftAmount, long wxpayAmount, long payAmount, long cashAmount,
                               String remark,
                               LocalDateTime createdAt, LocalDateTime paidAt,
                               LocalDateTime completedAt,
                               LocalDateTime payDeadline,
                               List<ItemLine> items, List<DiscountLine> discounts,
                               List<PaymentLine> payments, long earnedPoint) {

        /** 明细行（含套餐子行，按 sort 排序；parentItemId 分组渲染套餐） */
        public record ItemLine(Long dishId, String dishNameSnapshot, Long parentItemId,
                               Integer isCombo, Long unitPrice, Integer qty,
                               long originAmount, long discountAmount, long payableAmount,
                               Integer refundQty, Integer status) {
        }

        /** 优惠明细（orderItemId 为 NULL = 整单级优惠） */
        public record DiscountLine(Integer sourceType, String sourceName,
                                     long discountAmount, Long orderItemId) {
        }

        /** 支付明细（0 元渠道不落 order_payment，前端以实际返回为准） */
        public record PaymentLine(Integer payChannel, String channelName, long amount,
                                  long refundedAmount, Integer status, String tradeNo,
                                  LocalDateTime paidAt) {
        }
    }

    /* ==================== M20 我的订单列表 ==================== */

    public PageResult<OrderSummary> myList(Long memberId, long page, long pageSize,
                                           Integer status) {
        return myList(memberId, page, pageSize, status, null);
    }

    public PageResult<OrderSummary> myList(Long memberId, long page, long pageSize,
                                           Integer status, String statusGroup) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数不合法");
        }
        if (status != null && (status < 0 || status > 6 || statusGroup != null)) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单状态筛选不合法");
        }
        List<Integer> statuses = statusGroup == null ? List.of() : switch (statusGroup) {
            case "all" -> List.of();
            case "pending" -> List.of(0);
            case "ongoing" -> List.of(1, 2);
            case "completed" -> List.of(3);
            case "refund" -> List.of(5, 6);
            default -> throw new BizException(ResultCode.PARAM_ERROR, "订单状态组不合法");
        };
        Page<Order> p = orderMapper.selectPage(new Page<>(page, pageSize),
                com.dining.saas.module.mini.service.CustomerOrderAccess.restrict(new LambdaQueryWrapper<Order>(),memberId)
                        .eq(status != null, Order::getStatus, status)
                        .in(!statuses.isEmpty(), Order::getStatus, statuses)
                        .orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId));

        // 列表角标（行数 / 首菜名）：父行一次捞回来内存分组，不做 N 次 COUNT
        Map<Long, List<OrderItem>> parentsByOrder = new HashMap<>();
        if (!p.getRecords().isEmpty()) {
            List<Long> orderIds = p.getRecords().stream().map(Order::getId).toList();
            for (OrderItem it : orderItemMapper.selectList(
                    new LambdaQueryWrapper<OrderItem>()
                            .in(OrderItem::getOrderId, orderIds)
                            .isNull(OrderItem::getParentItemId)
                            .orderByAsc(OrderItem::getSort))) {
                parentsByOrder.computeIfAbsent(it.getOrderId(), k -> new ArrayList<>()).add(it);
            }
        }

        List<OrderSummary> list = new ArrayList<>();
        for (Order o : p.getRecords()) {
            List<OrderItem> parents = parentsByOrder.getOrDefault(o.getId(), List.of());
            list.add(new OrderSummary(o.getOrderNo(), o.getStatus(),
                    nvl(o.getOriginAmount()), nvl(o.getDiscountAmount()), nvl(o.getPayAmount()),
                    nvl(o.getPointAmount()), nvl(o.getStoredPrincipalAmount()),
                    nvl(o.getStoredGiftAmount()), nvl(o.getWxpayAmount()), nvl(o.getCashAmount()),
                    o.getCreatedAt(), o.getPaidAt(),
                    parents.size(),
                    parents.isEmpty() ? "" : parents.get(0).getDishNameSnapshot()));
        }
        return PageResult.of(p.getCurrent(), p.getSize(), p.getTotal(), list);
    }

    /** M20 列表行：订单摘要（首菜名给列表页展示，itemCount 给角标） */
    public record OrderSummary(String orderNo, Integer status,
                               long originAmount, long discountAmount, long payAmount,
                               long pointAmount, long storedPrincipalAmount,
                               long storedGiftAmount, long wxpayAmount, long cashAmount,
                               LocalDateTime createdAt, LocalDateTime paidAt,
                               int itemCount, String firstDishName) {
    }

    /* ==================== M22 支付结果轮询 ==================== */

    /**
     * 支付结果轮询（接口清单 M22）—— 前端<b>兜底</b>，主路径是 N01 回调 + WS 推送。
     *
     * <p>回调链路已在 PayConfirmTxService 单事务完成（R02），这里保留补偿：
     * 撞见「支付单已付、订单仍待支付」的窗口（历史数据 / 极端崩溃）就地补 confirmPaid。
     */
    @Transactional(rollbackFor = Exception.class)
    public PayStatusResult payStatus(String orderNo, Long memberId) {
        Order order = requireOwnedOrder(orderNo, memberId);

        if (Integer.valueOf(0).equals(order.getStatus())) {
            PaymentOrder po = paymentOrderMapper.findByOrderNo(orderNo);
            if (po != null && Integer.valueOf(1).equals(po.getStatus())) {
                confirmPaid(orderNo, po.getWxTransactionId());
                order = requireOwnedOrder(orderNo, memberId);
            }
        }

        int status = order.getStatus() == null ? 0 : order.getStatus();
        boolean paid = status >= 1 && status <= 3;
        return new PayStatusResult(orderNo, status, statusName(status), paid);
    }

    /** M22 响应：只回状态不回金额 —— 轮询高频，响应必须小 */
    public record PayStatusResult(String orderNo, int status, String statusName, boolean paid) {
    }

    /**
     * C 端查单统一入口：按订单号取单 + 回验会员归属。
     */
    private Order requireOwnedOrder(String orderNo, Long memberId) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        if (!com.dining.saas.module.mini.service.CustomerOrderAccess.owns(order,memberId)) {
            throw new BizException(ResultCode.OVER_PERMISSION, "不允许查看他人订单");
        }
        return order;
    }

    /* ==================== 会话解析（R15） ==================== */

    private record SessionContext(Long shopId, Long tableId, Long sessionId) {
    }

    /**
     * 受信任会话解析（R15）：shopId/tableId/sessionId 一律以 dining_session 为准。
     *
     * <p>C 端（sessionNo 路径）：会话必须存在且 status=1（用餐中）；
     * 客户端若传了三元组，必须与会话一致，不接受任意组合。
     * 显式三元组路径：会话存在且 status=1，且三元组互相吻合。
     *
     * <p>实际新增在解析可信会话后由事务准入统一校验门店来源和营业状态，提交前再次复验。
     * 只读计价预览保留基础营业检查，不获取写准入或创建新会话。
     */
    private SessionContext resolveSession(CreateRequest req, boolean preview) {
        if (req.sessionNo() != null && !req.sessionNo().isBlank()) {
            DiningSession session = sessionMapper.lockBySessionNo(req.sessionNo());
            if (session == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "会话不存在，请重新扫码");
            }
            if (session.getStatus() == null || session.getStatus() != 1) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "会话已结账或已并台，不能下单：" + req.sessionNo());
            }
            requireCustomerBinding(session.getId());
            if(preview) requireOpenShop(session.getShopId());
            if (req.shopId() != null && !req.shopId().equals(session.getShopId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "门店与会话不一致");
            }
            if (req.tableId() != null && !req.tableId().equals(session.getTableId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "桌台与会话不一致");
            }
            if (req.sessionId() != null && !req.sessionId().equals(session.getId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "会话信息不一致");
            }
            return new SessionContext(session.getShopId(), session.getTableId(), session.getId());
        }

        // 显式三元组：三者必须同时给出并相互吻合
        if (req.sessionId() == null || req.shopId() == null || req.tableId() == null) {
            throw new BizException(ResultCode.PARAM_MISSING,
                    "缺少必填参数：sessionNo（或 shopId+tableId+sessionId）");
        }
        DiningSession session = sessionMapper.lockById(req.sessionId());
        if (session == null || session.getStatus() == null || session.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "会话不存在或已终结，不能下单");
        }
        if (!req.shopId().equals(session.getShopId())
                || !req.tableId().equals(session.getTableId())) {
            throw new BizException(ResultCode.PARAM_ERROR, "门店/桌台与会话不一致");
        }
        // 与 sessionNo 分支同一口径：门店以会话归属为准（不信请求体），停用 / 打烊都不接单
        requireCustomerBinding(session.getId());
        if(preview) requireOpenShop(session.getShopId());
        return new SessionContext(req.shopId(), req.tableId(), req.sessionId());
    }

    private void requireCustomerBinding(Long sessionId) {
        var u=com.dining.saas.security.UserContext.get();
        if (u!=null && (u.getTokenType()==com.dining.saas.security.TokenType.CUSTOMER
                || u.getTokenType()==com.dining.saas.security.TokenType.MEMBER)) sessionAccess.requireBound(sessionId);
    }

    private boolean isStaffCaller() {
        var user = com.dining.saas.security.UserContext.get();
        return user != null && (user.getTokenType() == com.dining.saas.security.TokenType.ADMIN
                || user.getTokenType() == com.dining.saas.security.TokenType.ADMIN_IMPERSONATE);
    }

    /** 门店必须启用且营业中 —— 两种会话定位形态共用的唯一营业校验（CR25-009） */
    private void requireOpenShop(Long shopId) {
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null || !Integer.valueOf(1).equals(shop.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店已停用，不能下单");
        }
        if (!Integer.valueOf(1).equals(shop.getBusinessStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店打烊中，暂不接单");
        }
    }

    /* ==================== 计价（预览与下单共用） ==================== */

    /** 解析后的购物车：每行带菜品实体与最终单价（含 SKU/规格加价，R08） */
    private record PricedCart(List<PricedLine> lines) {
    }

    private record PricedLine(Line line, Dish dish, long unitPrice, Long vipPrice,
                              String specSnapshotJson) {
    }

    /**
     * 行计价（R08）：基础价 + SKU 加价 + 规格加价。
     * SKU/规格必须属于该菜品且启用；会员价同步加价（与 C 端 cart.js 同口径）。
     */
    private PricedCart resolvePrices(List<Line> items, Long shopId) {
        return resolvePrices(items, shopId, null);
    }

    /** Resolve authoritative identity before pricing, merging and taking stock. Raw items still bind selectionHash. */
    List<Line> normalizeSkus(List<Line> items) {
        List<Line> normalized = new ArrayList<>();
        for (Line line : items) {
            Long skuId = line.skuId();
            if (skuId == null) {
                List<Sku> skus = skuMapper.selectList(new LambdaQueryWrapper<Sku>()
                        .eq(Sku::getMerchantId, TenantContext.getTenantId())
                        .eq(Sku::getDishId, line.dishId()).orderByAsc(Sku::getId));
                if (skus.size() != 1) throw new BizException(ResultCode.PARAM_ERROR,
                        skus.isEmpty() ? "菜品规格配置不完整，请刷新菜单" : "请选择菜品规格");
                Sku sku = skus.get(0);
                if (!Integer.valueOf(1).equals(sku.getStatus()))
                    throw new BizException(ResultCode.PARAM_ERROR, "菜品规格已停用");
                skuId = sku.getId();
            }
            normalized.add(new Line(line.dishId(), skuId, line.specIds(), line.qty()));
        }
        return mergeAndValidateLines(normalized);
    }

    private PricedCart resolvePrices(List<Line> items, Long shopId, List<OrderQuoteProof.Affected> unavailable) {
        List<PricedLine> out = new ArrayList<>();
        for (Line line : normalizeSkus(items)) {
            Dish d = dishMapper.selectById(line.dishId());
            if (d == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "菜品不存在");
            }
            // Authorization precedes availability classification: cross-shop choices are never terminal.
            if (shopId != null && !shopId.equals(d.getShopId())) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        d.getName() + " 不属于本门店，不能下单");
            }
            if (!Integer.valueOf(1).equals(d.getStatus())) {
                if (unavailable == null) throw new BizException(ResultCode.DISH_OFF_SHELF, d.getName() + " 已下架");
                unavailable.add(new OrderQuoteProof.Affected("DISH", d.getId().toString()));
            } else if (Integer.valueOf(1).equals(d.getSoldOut())) {
                if (unavailable == null) throw new BizException(ResultCode.DISH_SOLD_OUT, d.getName() + " 已售罄");
                unavailable.add(new OrderQuoteProof.Affected("DISH", d.getId().toString()));
            }

            long delta = 0;
            StringBuilder specJson = new StringBuilder("[");
            if (line.skuId() != null) {
                Sku sku = skuMapper.selectById(line.skuId());
                if (sku == null || !d.getId().equals(sku.getDishId())
                        || !TenantContext.getTenantId().equals(sku.getMerchantId())) {
                    throw new BizException(ResultCode.PARAM_ERROR,
                            d.getName() + " 的规格选择无效，请重新选");
                }
                if (!Integer.valueOf(1).equals(sku.getStatus())) {
                    if (unavailable == null) throw new BizException(ResultCode.PARAM_ERROR,
                            d.getName() + " 该规格已停用");
                    unavailable.add(new OrderQuoteProof.Affected("SKU", sku.getId().toString()));
                }
                delta += sku.getPriceDelta() == null ? 0 : sku.getPriceDelta();
                specJson.append(skuSnapshotEntry(sku));
            }
            if (line.specIds() != null && !line.specIds().isEmpty()) {
                TreeSet<Long> seen = new TreeSet<>();
                for (Long specId : line.specIds()) {
                    if (specId == null || !seen.add(specId)) {
                        continue;   // 重复规格值忽略
                    }
                    DishSpec spec = dishSpecMapper.selectById(specId);
                    if (spec == null || !d.getId().equals(spec.getDishId())) {
                        throw new BizException(ResultCode.PARAM_ERROR,
                                d.getName() + " 的规格选择无效，请重新选");
                    }
                    if (!Integer.valueOf(1).equals(spec.getStatus())) {
                        if (unavailable == null) throw new BizException(ResultCode.PARAM_ERROR,
                                d.getName() + " 规格「" + spec.getSpecValue() + "」已停用");
                        unavailable.add(new OrderQuoteProof.Affected("SPEC", spec.getId().toString()));
                    }
                    delta += spec.getPriceDelta() == null ? 0 : spec.getPriceDelta();
                    if (specJson.length() > 1) {
                        specJson.append(',');
                    }
                    specJson.append("{\"id\":").append(OrderQuoteProof.json(spec.getId().toString()))
                            .append(",\"group\":").append(OrderQuoteProof.json(spec.getSpecGroup() == null ? "" : spec.getSpecGroup()))
                            .append(",\"value\":").append(OrderQuoteProof.json(spec.getSpecValue() == null ? "" : spec.getSpecValue()))
                            .append('}');
                }
            }
            specJson.append(']');
            long unitPrice = Math.max(0, nvl(d.getPrice()) + delta);
            Long vipPrice = null;
            if (!Integer.valueOf(2).equals(d.getType())
                    && d.getVipPrice() != null && d.getVipPrice() > 0) {
                vipPrice = d.getVipPrice() + delta;
            }
            out.add(new PricedLine(line, d, unitPrice, vipPrice,
                    specJson.toString()));
        }
        return new PricedCart(out);
    }

    /** Persist the same authorized SKU text used while pricing; never reconstruct historical choices later. */
    static String skuSnapshotEntry(Sku sku) {
        String value = sku.getSpecSignature() == null || sku.getSpecSignature().isBlank()
                ? "标准份" : sku.getSpecSignature();
        return "{\"kind\":\"SKU\",\"id\":" + OrderQuoteProof.json(sku.getId().toString())
                + ",\"group\":\"规格\",\"value\":" + OrderQuoteProof.json(value) + "}";
    }

    /** One rule read produces the complete quotation and the actual point debit. */
    private QuoteSnapshot calculateSnapshot(PricedCart cart, CreateRequest req, boolean terminalAllowed) {
        List<SettlementEngine.Item> items = new ArrayList<>();
        for (PricedLine pl : cart.lines()) {
            items.add(new SettlementEngine.Item(
                    pl.dish().getId(), pl.dish().getName(), pl.line().qty(),
                    pl.unitPrice(), pl.vipPrice(),
                    Integer.valueOf(2).equals(pl.dish().getType())));
        }

        // 会员资产
        long pointBalance = 0, principal = 0, gift = 0;
        boolean member = req.memberId() != null;
        if (!member && ((req.usePoint()>0) || Boolean.TRUE.equals(req.useStored())
                || (req.couponNo()!=null && !req.couponNo().isBlank())))
            throw new BizException(3016,"请先主动入会，游客可继续原价点餐");
        if (member) {
            Member m = memberMapper.selectById(req.memberId());
            if (m == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "会员不存在");
            }
            if (Integer.valueOf(0).equals(m.getStatus())) {
                throw new BizException(ResultCode.BIZ_ERROR, "会员已被冻结");
            }
            StoredAccount acc = storedAccountMapper.selectOne(
                    new LambdaQueryWrapper<StoredAccount>()
                            .eq(StoredAccount::getMemberId, req.memberId()));
            if (acc != null) {
                if (req.useStored() && !Integer.valueOf(1).equals(acc.getStatus()))
                    throw new BizException(ResultCode.FORBIDDEN, "储值账户已冻结，不能用于本次支付");
                principal = nvl(acc.getBalance());
                gift = nvl(acc.getGiftBalance());
            }
            pointBalance = pointService.balance(req.memberId());
        }

        // 券抵扣（R08）：服务端按模板规则裁决，前端选券只是意向
        long couponDiscount = 0;
        List<Boolean> couponEligibleLines = java.util.Collections.nCopies(cart.lines().size(), false);
        if (member && req.couponNo() != null && !req.couponNo().isBlank()) {
            List<CouponService.CouponLine> couponLines = new ArrayList<>();
            for (PricedLine pl : cart.lines()) {
                couponLines.add(new CouponService.CouponLine(
                        pl.dish().getId(), pl.dish().getCategoryId(),
                        pl.unitPrice(), pl.vipPrice(), pl.line().qty(),
                        Integer.valueOf(2).equals(pl.dish().getType())));
            }
            CouponService.CouponEval ce = couponService.evaluate(req.memberId(),
                    req.couponNo(), couponLines);
            if (!ce.usable()) {
                // evaluate() is a pure preflight. Ownership/missing-object failures are excluded;
                // arbitrary BizExceptions and the later markUsed() failure never become terminal.
                if (terminalAllowed && java.util.Set.of("券不可用：已使用/已过期/已作废", "券已过期",
                        "券模板已停用", "兑换券不参与下单抵扣", "套餐不可叠加优惠券",
                        "订单内没有该券适用的菜品", "未满使用门槛", "券抵扣金额为 0").contains(ce.reason()))
                    return new QuoteSnapshot(null, 0, 0, 0, 0, true, List.of());
                throw new BizException(ResultCode.COUPON_UNAVAILABLE,
                        "优惠券不可用：" + ce.reason());
            }
            couponDiscount = ce.discountAmount();
            couponEligibleLines = ce.eligibleLines();
        }

        // 积分规则（R09）：预览/下单/店员结账统一读 point_rule_config，不再写死 1/20
        var rule = pointService.rule();
        int pointValue = rule.getPointValue() == null || rule.getPointValue() <= 0
                ? 1 : rule.getPointValue();
        int maxDeductPercent = rule.getMaxDeductPercent() == null
                ? 20 : Math.min(rule.getMaxDeductPercent(), 20);

        SettlementEngine.Options opts = new SettlementEngine.Options(
                member,
                couponDiscount,
                0,      // 付费卡权益抵扣：本期明确未接入（R08 关闭入口），不接受任何来源
                pointBalance,
                req.usePoint(),
                pointValue,
                maxDeductPercent,
                principal,
                gift,
                req.useStored());

        SettlementEngine.Result r = SettlementEngine.settle(items, opts);
        return new QuoteSnapshot(r, r.pointUsed(),
                SettlementEngine.maxPointUsable(r.originAmount() - r.discountAmount(), maxDeductPercent, pointValue),
                pointValue, maxDeductPercent, false, couponEligibleLines);
    }

    private record QuoteSnapshot(SettlementEngine.Result result, long pointUsed, long maxPointUsable,
                                 int pointValue, int maxPercent, boolean unavailableCoupon,
                                 List<Boolean> couponEligibleLines) {
        PreviewResult preview(OrderQuoteProof.Quote quote) {
            var r = result;
            return new PreviewResult(r.originAmount(), r.discountAmount(), r.pointAmount(), pointUsed,
                    r.storedPrincipalAmount(), r.storedGiftAmount(), r.wxpayAmount(), r.payAmount(),
                    maxPointUsable, r.notes(), r.lines(), quote);
        }
    }

    private void validateMemberIntent(CreateRequest req) {
        if (req.usePoint() < 0) throw new BizException(ResultCode.PARAM_ERROR, "使用积分不能为负数");
        if (req.memberId() == null && (req.usePoint() > 0 || req.useStored() || OrderQuoteProof.coupon(req.couponNo()) != null))
            throw new BizException(3016, "请先主动入会，游客可继续原价点餐");
        if (req.memberId() != null) {
            Member m = memberMapper.selectById(req.memberId());
            if (m == null || Integer.valueOf(0).equals(m.getStatus()))
                throw new BizException(ResultCode.BIZ_ERROR, "会员不存在或已被冻结");
        }
    }

    private void preflightStock(PricedCart cart, List<OrderQuoteProof.Affected> unavailable, LocalDate stockDate) {
        Map<Long, Long> quantities = new LinkedHashMap<>();
        for (var pl : cart.lines()) if (pl.line().skuId() != null)
            quantities.merge(pl.line().skuId(), (long) pl.line().qty(), Math::addExact);
        for (var entry : quantities.entrySet()) {
            if (entry.getValue() > Integer.MAX_VALUE) throw new BizException(ResultCode.PARAM_ERROR, "规格数量超限");
            var stock = quoteStocks.selectOne(new LambdaQueryWrapper<com.dining.saas.module.dish.entity.SkuStock>()
                    .eq(com.dining.saas.module.dish.entity.SkuStock::getSkuId, entry.getKey())
                    .eq(com.dining.saas.module.dish.entity.SkuStock::getStockDate, stockDate));
            if (stock != null && stock.getTotalQty() != null && stock.getSoldQty() != null
                    && (long) stock.getTotalQty() - stock.getSoldQty() < entry.getValue())
                unavailable.add(new OrderQuoteProof.Affected("SKU", entry.getKey().toString()));
        }
    }

    private List<OrderQuoteProof.QuoteItem> quoteItems(PricedCart cart, boolean member) {
        return cart.lines().stream().map(pl -> {
            Long memberPrice = member && !Integer.valueOf(2).equals(pl.dish().getType())
                    && pl.vipPrice() != null && pl.vipPrice() > 0 && pl.vipPrice() < pl.unitPrice() ? pl.vipPrice() : null;
            String specText = null;
            if (pl.specSnapshotJson() != null) {
                try {
                    var values = new ArrayList<String>();
                    for (var node : new com.fasterxml.jackson.databind.ObjectMapper().readTree(pl.specSnapshotJson()))
                        values.add(node.path("value").asText());
                    specText = String.join(" / ", values);
                } catch (java.io.IOException e) { throw new IllegalStateException("Invalid specification snapshot", e); }
            }
            return new OrderQuoteProof.QuoteItem(pl.line().dishId().toString(),
                    OrderQuoteProof.nullableId(pl.line().skuId()), pl.line().specIds().stream().map(String::valueOf).toList(),
                    pl.line().qty(), pl.dish().getName(), specText, pl.unitPrice(), memberPrice);
        }).toList();
    }

    private String quoteHash(QuoteSnapshot s, List<OrderQuoteProof.QuoteItem> items) {
        var r = s.result();
        return OrderQuoteProof.hash(OrderQuoteProof.array(items.stream().map(OrderQuoteProof.QuoteItem::material).toList(),
                OrderQuoteProof.array(r.originAmount(), r.discountAmount(), r.pointAmount(), s.pointUsed(),
                        r.storedPrincipalAmount(), r.storedGiftAmount(), r.wxpayAmount(), r.payAmount(), s.maxPointUsable()),
                r.lines().stream().map(l -> OrderQuoteProof.array(l.source(), l.amount())).toList(), r.notes(),
                OrderQuoteProof.array(s.pointValue(), s.maxPercent()), s.couponEligibleLines()));
    }

    /**
     * 只在新建单时落行快照：会员价归原行，券沿本次评估资格分摊；退款不重算。
     */
    private void allocateDiscountToItems(Long merchantId, List<OrderItem> items,
                                         List<Long> memberDiscountPerItem, List<Boolean> couponEligibleLines,
                                         long couponDiscount, long totalDiscount) {
        if (totalDiscount <= 0 || items.isEmpty()) {
            return;
        }
        List<DiscountAllocator.Line> lines = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            long md = i < memberDiscountPerItem.size() ? memberDiscountPerItem.get(i) : 0L;
            boolean combo = Integer.valueOf(1).equals(items.get(i).getIsCombo());
            lines.add(new DiscountAllocator.Line(items.get(i).getOriginAmount(), md, combo));
        }

        long[] perLine = DiscountAllocator.allocateCoupon(lines, couponEligibleLines, couponDiscount);
        long allocated = 0;
        for (long amount : perLine) allocated = MoneyMath.add(allocated, amount);
        if (allocated != totalDiscount) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单行优惠金额异常，待核对");
        }
        for (int i = 0; i < items.size(); i++) {
            OrderItem it = items.get(i);
            long d = Math.min(perLine[i], it.getOriginAmount());   // 不能把行摊成负数
            OrderItem up = new OrderItem();
            up.setId(it.getId());
            up.setMerchantId(merchantId);
            up.setDiscountAmount(d);
            up.setPayableAmount(it.getOriginAmount() - d);
            orderItemMapper.updateById(up);
            it.setDiscountAmount(d);
            it.setPayableAmount(it.getOriginAmount() - d);
        }
    }

    /**
     * 记一条渠道支付明细（建单即「待支付」）。金额为 0 的渠道不记。
     *
     * <p>CR25-006：这里不再按渠道写已付 / paid_at —— 储值在建单时只是冻结，
     * 已付与真实支付时间由 {@link #confirmInternals} 在支付完成时统一回写。
     */
    private void savePayment(Long merchantId, Order order, int channel, long amount) {
        if (amount < 0) throw new BizException(ResultCode.BIZ_ERROR, "订单渠道金额异常，待核对");
        if (amount == 0) return;
        OrderPayment p = new OrderPayment();
        p.setId(idGenerator.nextId());
        p.setMerchantId(merchantId);
        p.setOrderId(order.getId());
        p.setPayChannel(channel);
        p.setAmount(amount);
        p.setRefundedAmount(0L);
        p.setStatus(0);
        orderPaymentMapper.insert(p);
    }

    /* ==================== SKU 每日限量（BUG-c7-04） ==================== */

    /**
     * 建单事务内原子占用当日限量（逐 <b>SKU</b> 委托 {@link SkuStockOccupationService#occupy}）：
     * 所有行已归一到真实 SKU；没有配置当日限量时由占用服务按无限量处理。
     *
     * <p>合并键是 dishId|skuId|specIds（{@link #mergeAndValidateLines}），同一 SKU 配不同
     * 规格修饰是<b>两条独立行</b>；占用快照 uk_merchant_order_sku(order_id, sku_id) 每单每
     * SKU 只容一行，所以必须先按 skuId 聚合各线数量再占用一次（复审驳回①：逐行落快照在
     * 该形态下撞唯一键，下单直接 DuplicateKeyException 整单失败）。聚合还有一层收益：
     * 两行分头不超、合计超限的形态由同一条 sell 判定，不依赖行的先后顺序。
     */
    private void occupySkuStock(Long orderId, PricedCart cart, LocalDate stockDate) {
        Map<Long, Integer> qtyBySku = new LinkedHashMap<>();
        Map<Long, String> dishBySku = new LinkedHashMap<>();
        for (PricedLine pl : cart.lines()) {
            Long skuId = pl.line().skuId();
            if (skuId == null) {
                continue;
            }
            qtyBySku.merge(skuId, pl.line().qty(), OrderService::addQuantity);
            dishBySku.putIfAbsent(skuId, pl.dish().getName());
        }
        for (Map.Entry<Long, Integer> e : qtyBySku.entrySet()) {
            skuStockOccupation.occupy(TenantContext.getTenantId(), orderId, e.getKey(), stockDate,
                    e.getValue(), dishBySku.get(e.getKey()));
        }
    }

    /**
     * 记一条储值流水。
     */
    private void recordFlow(Long merchantId, Long memberId, String bizNo,
                            int bizType, int accountType, long amount,
                            String remark, String idempotentKey) {
        if (amount == 0) {
            return;
        }
        StoredAccount acc = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, memberId));
        long after = accountType == 1 ? nvl(acc.getBalance()) : nvl(acc.getGiftBalance());

        StoredFlow f = new StoredFlow();
        f.setId(idGenerator.nextId());
        f.setMerchantId(merchantId);
        f.setMemberId(memberId);
        f.setBizNo(bizNo);
        f.setBizType(bizType);
        f.setAccountType(accountType);
        f.setAmount(amount);
        f.setAfterBalance(after);
        f.setBeforeBalance(after - amount);
        f.setIdempotentKey(idempotentKey);
        f.setRemark(remark);
        storedFlowMapper.insert(f);
    }

    /**
     * 明细行入口归一：qty 必须是正整数；同 dishId+sku+规格组合多行合并数量。
     */
    private List<Line> mergeAndValidateLines(List<Line> items) {
        if (items == null || items.isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：items");
        }
        Map<String, LineAcc> merged = new LinkedHashMap<>();
        for (Line l : items) {
            if (l.dishId() == null) {
                throw new BizException(ResultCode.PARAM_MISSING, "明细行缺少 dishId");
            }
            if (l.qty() == null || l.qty() <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "菜品数量必须大于 0：" + l.dishId());
            }
            String key = l.dishId() + "|" + (l.skuId() == null ? "-" : l.skuId())
                    + "|" + (l.specIds() == null ? "" : new TreeSet<>(l.specIds()).toString());
            LineAcc acc = merged.computeIfAbsent(key,
                    k -> new LineAcc(l.dishId(), l.skuId(),
                            l.specIds() == null ? List.of() : new ArrayList<>(l.specIds())));
            acc.qty = addQuantity(acc.qty, l.qty());
        }
        return merged.values().stream()
                .map(a -> new Line(a.dishId, a.skuId, a.specIds, a.qty))
                .collect(Collectors.toList());
    }

    private static int addQuantity(int left, int right) {
        try { return Math.addExact(left, right); }
        catch (ArithmeticException ex) { throw new BizException(ResultCode.PARAM_ERROR, "菜品数量超出范围"); }
    }

    private static final class LineAcc {
        final Long dishId;
        final Long skuId;
        final List<Long> specIds;
        int qty;

        LineAcc(Long dishId, Long skuId, List<Long> specIds) {
            this.dishId = dishId;
            this.skuId = skuId;
            this.specIds = specIds;
        }
    }

    /** 渠道展示名由接口下发，前端不拼 */
    private String channelName(Integer payChannel) {
        int c = payChannel == null ? 0 : payChannel;
        return switch (c) {
            case 1 -> "微信支付";
            case 2 -> "储值本金";
            case 3 -> "储值赠送金";
            case 4 -> "积分";
            case 5 -> "现金";
            default -> "未知渠道";
        };
    }

    /** 状态中文名由接口下发，前端不拼（枚举与 M19 的 0–6 一致） */
    private String statusName(int status) {
        return switch (status) {
            case 0 -> "待支付";
            case 1 -> "已支付";
            case 2 -> "制作中";
            case 3 -> "已完成";
            case 4 -> "已取消";
            case 5 -> "退款中";
            case 6 -> "已退款";
            default -> "未知状态";
        };
    }

    private int sourceTypeOf(String source) {
        return switch (source) {
            case "会员价" -> 1;
            case "优惠券" -> 2;
            case "付费卡权益" -> 3;
            default -> 4;
        };
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }

    /**
     * 订单号由雪花 ID 派生 —— 唯一性由 IdGenerator 保证。
     */
    private String generateOrderNo() {
        return "O" + idGenerator.nextId();
    }
}
