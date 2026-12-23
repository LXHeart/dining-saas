package com.dining.saas.module.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.common.MoneyMath;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.Sku;
import com.dining.saas.module.dish.mapper.ComboItemMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.dish.mapper.SkuMapper;
import com.dining.saas.module.kitchen.entity.KitchenOrderItem;
import com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 店员代客操作（接口清单 T07 代客下单 / T08 改单 / T09 结账）。
 *
 * <p>与 C 端（{@link OrderService}）的关系：<b>计价、冻结、销账全部复用既有路径，
 * 这里只做"店员视角"的编排</b> —— 代客下单落 {@code created_by} 留痕，
 * 结账是"收银员当面确认收款"的销账入口。
 *
 * <p>T09 结账的组合支付顺序（不许绕过，方案 5.3.3）：
 * <pre>
 *   守恒校验 → 冻结储值 → 改写订单渠道拆分 → 收银确认（confirmPaid：销账冻结 + 置已支付
 *   + 推后厨 + 发积分/成长值）
 * </pre>
 * 储值永远是"先冻结、后销账"：结账锁定额度，收银确认后由
 * {@link OrderService#confirmPaid} 统一销账 —— 与 C 端微信回调走的是同一个方法。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StaffOrderService {

    /** 渠道：1微信支付 2储值本金 3储值赠送金 4积分（对齐 order_payment.pay_channel） */
    private static final int CH_WXPAY = 1;
    private static final int CH_PRINCIPAL = 2;
    private static final int CH_GIFT = 3;
    private static final int CH_POINT = 4;
    private static final int CH_CASH = 5;

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final OrderService orderService;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderDiscountMapper orderDiscountMapper;
    private final OrderPaymentMapper orderPaymentMapper;
    private final StoredAccountMapper storedAccountMapper;
    private final StoredFlowMapper storedFlowMapper;
    private final MemberMapper memberMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final PointService pointService;
    private final com.dining.saas.module.member.mapper.PointAccountMapper pointAccountMapper;
    private final DiningSessionMapper sessionMapper;
    private final DiningTableMapper tableMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final KitchenOrderItemMapper kitchenOrderItemMapper;
    private final ComboItemMapper comboItemMapper;
    private final DishMapper dishMapper;
    private final SkuMapper skuMapper;
    private final SkuStockOccupationService skuStockOccupation;
    private final com.dining.saas.module.merchant.mapper.ShopMapper shopMapper;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final SessionOrderLock sessionOrders;

    /* ==================== T07 代客下单 ==================== */

    public record StaffLine(Long dishId, Long skuId, Integer qty) {
    }

    public record CreateRequest(String sessionNo, List<StaffLine> items, String remark) {
    }

    public record CreateResult(String orderNo, long payAmount, Integer status) {
    }

    /**
     * 代客下单：挂在开台会话上，先落单（待支付），钱在 T09 结账时收。
     *
     * <p>复用 {@link OrderService#create} —— 售罄/下架校验、套餐展开、
     * 优惠分摊、金额守恒与 C 端完全同一套代码；差异只有两处：
     * 会员身份为空（代客场景，会员价/储值不在此步）与 {@code created_by} 留痕。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CreateResult create(CreateRequest req) {
        var permit=admission.begin();
        var scope=scopes.requireWrite("table:operate");
        if (req.sessionNo() == null || req.sessionNo().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：sessionNo");
        }
        if (req.items() == null || req.items().isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：items");
        }

        // 行锁读会话：把「校验 status=1 → 插单」变成原子窗口，
        // 否则与结账终结会话的竞态会让新单挂到已终结的会话上（日切归属扯皮）
        DiningSession session = sessionMapper.lockBySessionNo(req.sessionNo());
        if (session == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "会话不存在：" + req.sessionNo());
        }
        scope.require(session.getShopId());
        if (session.getStatus() == null || session.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "会话已结账或已并台，不能下单：" + req.sessionNo());
        }

        requireSessionLink(session,true);
        permit.require(session.getShopId(),"ORDER_CREATE");
        OrderService.CreateRequest delegate = OrderService.CreateRequest.forStaff(
                session.getShopId(), session.getTableId(), session.getId(), null,
                toOrderLines(req.items()), 0L, false, req.remark());
        Order order = orderService.create(delegate);

        // created_by 是店员域语义：C 端共用路径不认识它，这里补一笔（只更新该字段）
        Long operator = UserContext.getUserId();
        if (operator != null) {
            Order up = new Order();
            up.setId(order.getId());
            up.setMerchantId(order.getMerchantId());
            up.setCreatedBy(operator);
            orderMapper.updateById(up);
        }

        log.info("staff order created: orderNo={}, sessionNo={}, pay={}, operator={}",
                order.getOrderNo(), req.sessionNo(), order.getPayAmount(), operator);
        return new CreateResult(order.getOrderNo(), order.getPayAmount(), order.getStatus());
    }

    /* ==================== T08 改单 ==================== */

    public record UpdateItemsRequest(List<StaffLine> items, String remark) {
    }

    public record ItemView(Long orderItemId, String dishName, Integer qty, long payableAmount) {
    }

    public record UpdateItemsResult(String orderNo, List<ItemView> items, long payAmount) {
    }

    /**
     * 改单：<b>仅未支付订单</b>（清单 T08 加粗规则）—— 已进入支付/制作流程的只能走退。
     *
     * <p>实现口径（两道防御，越界就明确拒绝而不是硬算）：
     * <ul>
     *   <li>已锁定储值/积分的订单（顾客扫码下的组合支付单）拒绝 ——
     *       冲正冻结再重新锁定可以做，但风险大于收益，引导"取消重下"更稳；</li>
     *   <li>会员订单拒绝 —— 会员价重算会影响已分摊的优惠，改单只服务代客单（无会员、无优惠）。</li>
     * </ul>
     * 全量替换明细 + 重新计价，改前改后写 {@code admin_operation_log} 留痕。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public UpdateItemsResult updateItems(Long orderId, UpdateItemsRequest req) {
        var permit=admission.begin();
        var scope=scopes.requireWrite("table:operate");
        if (req == null || req.items() == null || req.items().isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：items");
        }
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        scope.require(order.getShopId());
        order=sessionOrders.lock(order.getOrderNo());
        scope.require(order.getShopId());
        requireOrderSession(order,true);
        permit.require(order.getShopId(),"ORDER_MODIFY_NEW");
        if (!Integer.valueOf(0).equals(order.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "仅未支付订单可以改单，已支付订单请走退款");
        }
        if (nvl(order.getStoredPrincipalAmount()) > 0 || nvl(order.getStoredGiftAmount()) > 0
                || nvl(order.getPointAmount()) > 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "该订单已锁定储值/积分，不能直接改单，请取消后重新下单");
        }
        if (order.getMemberId() != null) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "会员订单改单暂不支持，请取消后重新下单");
        }
        // 并发闸（条件 UPDATE 占位锁，行锁持续到事务结束）：
        // 0 行 = 订单已被并发结账/取消 —— 挡在删明细/改金额之前，
        // 否则与 settle 交错时可删掉已支付 order_payment 重插未支付行、改大 payAmount
        if (orderMapper.casTouchPending(orderId) == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "仅未支付订单可以改单，订单状态已变化，请刷新后重试");
        }
        // 使用锁定后的当前值，避免两个并发改单拿旧金额冲正会话累计。
        order = orderMapper.lockByOrderNo(order.getOrderNo());
        var shop = shopMapper.selectById(order.getShopId());
        if (shop == null || !Integer.valueOf(1).equals(shop.getStatus())
                || !Integer.valueOf(1).equals(shop.getBusinessStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "门店暂不接单，不能改单");
        }
        PaymentOrder pendingPayment = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        if (pendingPayment != null && Integer.valueOf(0).equals(pendingPayment.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "顾客已拉起微信支付，请先取消订单再重新下单");
        }

        // 改前快照（留痕用）
        List<OrderItem> oldItems = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .isNull(OrderItem::getParentItemId)
                        .orderByAsc(OrderItem::getSort).last("FOR UPDATE"));

        /* ---------- 重建明细（代客单：无会员价，无券，payable = origin） ----------
         行键 = dishId+skuId（同菜不同规格是不同的行，不合并）；
         单价 = 基础价 + SKU 加价，与 OrderService.resolvePrices 同口径（CR25-008：
         改单同样不能静默丢弃规格，否则加价漏收、规格混行） */
        List<OrderService.Line> lines = orderService.normalizeSkus(toOrderLines(req.items()));

        orderItemMapper.delete(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        orderDiscountMapper.delete(new LambdaQueryWrapper<OrderDiscount>()
                .eq(OrderDiscount::getOrderId, orderId));
        orderPaymentMapper.delete(new LambdaQueryWrapper<OrderPayment>()
                .eq(OrderPayment::getOrderId, orderId));

        long origin = 0;
        List<ItemView> views = new ArrayList<>();
        int sort = 0;
        for (OrderService.Line line : lines) {
            Dish dish = requireDish(line.dishId());
            requireOrderShop(dish, order.getShopId());
            SkuPrice skuPrice = priceOf(dish, line.skuId());
            long unitPrice = skuPrice.unitPrice();
            int qty = line.qty();
            long lineAmount = MoneyMath.floorRatio(unitPrice, qty, 1);
            origin = MoneyMath.add(origin, lineAmount);

            OrderItem item = new OrderItem();
            item.setId(idGenerator.nextId());
            item.setMerchantId(order.getMerchantId());
            item.setOrderId(orderId);
            item.setDishId(dish.getId());
            item.setSkuId(line.skuId());
            item.setIsCombo(Integer.valueOf(2).equals(dish.getType()) ? 1 : 0);
            item.setDishNameSnapshot(dish.getName());
            item.setSpecSnapshotJson(skuPrice.specSnapshotJson());
            item.setUnitPrice(unitPrice);
            item.setQty(qty);
            item.setOriginAmount(lineAmount);
            item.setDiscountAmount(0L);
            item.setPayableAmount(lineAmount);
            item.setRefundQty(0);
            item.setStatus(1);
            item.setSort(sort++);
            orderItemMapper.insert(item);
            views.add(new ItemView(item.getId(), dish.getName(), qty, lineAmount));

            if (Integer.valueOf(2).equals(dish.getType())) {
                List<ComboItem> subs = comboItemMapper.selectList(
                        new LambdaQueryWrapper<ComboItem>().eq(ComboItem::getComboId, dish.getId()));
                if (subs.isEmpty()) {
                    throw new BizException(ResultCode.BIZ_ERROR,
                            "套餐未配置子菜品，不能售卖：" + dish.getName());
                }
                for (ComboItem sub : subs) {
                    Dish subDish = requireDish(sub.getDishId());
                    requireOrderShop(subDish, order.getShopId());
                    if (sub.getQty() == null || sub.getQty() <= 0
                            || (long) sub.getQty() * qty > Integer.MAX_VALUE) {
                        throw new BizException(ResultCode.PARAM_ERROR, "套餐子菜品数量无效");
                    }
                    OrderItem child = new OrderItem();
                    child.setId(idGenerator.nextId());
                    child.setMerchantId(order.getMerchantId());
                    child.setOrderId(orderId);
                    child.setParentItemId(item.getId());
                    child.setDishId(sub.getDishId());
                    child.setIsCombo(0);
                    child.setDishNameSnapshot(subDish == null ? "" : subDish.getName());
                    child.setUnitPrice(0L);              // 子菜品不单独计价
                    child.setQty(sub.getQty() * qty);
                    child.setOriginAmount(0L);
                    child.setDiscountAmount(0L);
                    child.setPayableAmount(0L);
                    child.setRefundQty(0);
                    child.setStatus(1);
                    child.setSort(sort++);
                    orderItemMapper.insert(child);
                }
            }
        }

        // 按完整展开明细聚合；当前 combo_item 没有 SKU 字段，子行沿用既有 null SKU 口径。
        Map<Long, Integer> quantities = new java.util.TreeMap<>();
        for (OrderItem item : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId).isNotNull(OrderItem::getSkuId))) {
            quantities.merge(item.getSkuId(), item.getQty(), this::addQuantity);
        }
        skuStockOccupation.replacePending(order.getMerchantId(), orderId, quantities);

        /* ---------- 订单金额与支付明细重写（代客单仍全额微信待结） ---------- */
        Order up = new Order();
        up.setId(order.getId());
        up.setMerchantId(order.getMerchantId());
        up.setOriginAmount(origin);
        up.setDiscountAmount(0L);
        up.setWxpayAmount(origin);
        up.setPayAmount(origin);
        if (req.remark() != null) {
            up.setRemark(req.remark());
        }
        orderMapper.updateById(up);

        // R5：改单金额变了，会话累计按差额调整（下单时已计入旧金额）
        if (order.getSessionId() != null) {
            sessionMapper.addTotal(order.getSessionId(), origin - nvl(order.getPayAmount()));
        }

        OrderPayment pay = new OrderPayment();
        pay.setId(idGenerator.nextId());
        pay.setMerchantId(order.getMerchantId());
        pay.setOrderId(orderId);
        pay.setPayChannel(CH_WXPAY);
        pay.setAmount(origin);
        pay.setRefundedAmount(0L);
        pay.setStatus(0);
        orderPaymentMapper.insert(pay);

        /* ---------- 留痕：改前/改后明细 ---------- */
        AdminOperationLog opLog = new AdminOperationLog();
        opLog.setId(idGenerator.nextId());
        opLog.setUserId(UserContext.getUserId());
        opLog.setModule("order");
        opLog.setAction("staff_update_items");
        opLog.setTargetType("order");
        opLog.setTargetId(orderId);
        opLog.setBeforeJson(snapshot(oldItems) + ",\"payAmount\":" + nvl(order.getPayAmount()) + "}");
        opLog.setAfterJson(snapshotViews(views) + ",\"payAmount\":" + origin + "}");
        operationLogMapper.insert(opLog);

        log.info("staff order items replaced: orderNo={}, pay {} -> {}, operator={}",
                order.getOrderNo(), order.getPayAmount(), origin, UserContext.getUserId());
        return new UpdateItemsResult(order.getOrderNo(), views, origin);
    }

    /* ==================== T09 结账 ==================== */

    public record SettlePayment(Integer channel, Long amount) {
    }

    public record SettleRequest(String orderNo, List<SettlePayment> payments, Long memberId) {
    }

    public record SettleResult(String orderNo, long payAmount,
                               List<SettlePayment> payments, LocalDateTime paidAt) {
    }

    /**
     * 结账：店员当面确认收款的销账入口（清单 T09）。
     *
     * <p>渠道合计必须<b>分毫不差</b>等于应付 —— 差 1 分都拒绝，这是结账守恒的第一道闸。
     * 储值渠道走既有「冻结 → confirmPaid 销账」路径；现金由操作员确认已收。
     * 微信只能走可信支付链，店员入口拒绝手工确认微信到账。
     *
     * <p>顾客自己扫码下单的组合支付单（已冻结储值/已扣积分）在这里被拒绝 ——
     * 那条链路的销账归微信回调，两条销账路径对同一笔冻结并发执行必出双扣。
     *
     * <p>结算后会话继续用餐，允许加菜；显式清台（T05）校验无待付订单后终结。
     */
    public record SettlePlanRequest(Long tableId, List<String> orderNos, Long memberId,
                                    List<SettlePayment> assetPayments) {}
    public record SettlePlanOrder(String orderNo, long payAmount, Long memberId, long pointCapAmount,
                                  List<SettlePayment> payments, long cashAmount) {}
    public record SettlePlanResult(Long tableId, long totalAmount, long totalCashAmount, Long memberId,
                                   int pointValue, int maxDeductPercent, List<SettlePlanOrder> orders) {}

    @Transactional(readOnly = true, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public SettlePlanResult settlePlan(SettlePlanRequest req) {
        var scope=scopes.resolve(UserContext.get());
        if(!UserContext.get().hasPermission("order:settle")) throw new BizException(ResultCode.FORBIDDEN);
        if (req == null || req.tableId() == null || req.orderNos() == null || req.orderNos().isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少桌台或订单");
        }
        var seen = new HashSet<String>();
        for (String no : req.orderNos()) {
            if (no == null || no.isBlank() || !seen.add(no)) throw new BizException(ResultCode.PARAM_ERROR, "订单号必须非空且唯一");
        }
        var table=tableMapper.selectById(req.tableId());
        if(table==null) throw new BizException(ResultCode.FORBIDDEN);
        scopes.requested(table.getShopId());
        DiningSession session=table.getSessionId()==null?null:sessionMapper.selectById(table.getSessionId());
        if(session!=null) {
            if(!java.util.Objects.equals(session.getTableId(),table.getId())
                    || !java.util.Objects.equals(session.getShopId(),table.getShopId()))
                throw new BizException(ResultCode.FORBIDDEN,"桌台会话归属不一致");
            requireSessionLink(session,true);
        }
        if (session == null || !Integer.valueOf(1).equals(session.getStatus())) throw new BizException(ResultCode.ORDER_STATUS_INVALID, "桌台没有当前用餐会话");
        List<Order> orders = orderMapper.selectList(scope.restrict(new LambdaQueryWrapper<Order>(),Order::getShopId).in(Order::getOrderNo, req.orderNos()).orderByAsc(Order::getId));
        if (orders.size() != req.orderNos().size()) throw new BizException(ResultCode.PARAM_ERROR, "部分订单不存在或不可见");
        long total = 0;
        for (Order order : orders) {
            if (!java.util.Objects.equals(order.getShopId(), table.getShopId()) || !java.util.Objects.equals(order.getSessionId(), session.getId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "订单不属于该桌当前会话");
            }
            assertStaffSettleable(order, req.memberId());
            total = MoneyMath.add(total, nvl(order.getPayAmount()));
        }
        long principal = 0, gift = 0, point = 0;
        Set<Integer> channels = new HashSet<>();
        for (SettlePayment payment : req.assetPayments() == null ? List.<SettlePayment>of() : req.assetPayments()) {
            if (payment == null || payment.channel() == null || payment.channel() < 2 || payment.channel() > 4
                    || payment.amount() == null || payment.amount() <= 0 || !channels.add(payment.channel())) {
                throw new BizException(ResultCode.PARAM_ERROR, "资产支付渠道必须唯一且金额为正整数");
            }
            switch (payment.channel()) {
                case 2 -> principal = payment.amount(); case 3 -> gift = payment.amount(); case 4 -> point = payment.amount();
            }
        }
        if (MoneyMath.add(principal, gift, point) > total) throw new BizException(ResultCode.PARAM_ERROR, "资产支付超过应付总额");
        if ((principal > 0 || gift > 0 || point > 0) && req.memberId() == null) throw new BizException(ResultCode.PARAM_ERROR, "使用资产必须指定会员");
        if (req.memberId() != null) validateSettleMember(req.memberId());
        var rule = pointService.rule(); int value = pointValue(rule), percent = maxDeductPercent(rule);
        long capSum = 0;
        for (Order order : orders) capSum = MoneyMath.add(capSum, pointCap(nvl(order.getPayAmount()), value, percent));
        if (point % value != 0 || point > capSum) throw new BizException(ResultCode.PARAM_ERROR, "积分金额超出逐单上限或不是有效积分单位");
        if (principal > 0 || gift > 0) {
            StoredAccount account = storedAccountMapper.selectOne(new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, req.memberId()));
            if (account == null || Integer.valueOf(0).equals(account.getStatus()) || nvl(account.getBalance()) < principal || nvl(account.getGiftBalance()) < gift) {
                throw new BizException(ResultCode.PARAM_ERROR, "储值余额不足或账户不可用");
            }
        }
        if (point > 0) {
            var account = pointAccountMapper.findByMember(req.memberId());
            if (account == null || Integer.valueOf(0).equals(account.getStatus()) || nvl(account.getBalance()) < point / value) {
                throw new BizException(ResultCode.PARAM_ERROR, "积分余额不足或账户不可用");
            }
        }
        // Reserve each order's legal point space first, then place principal/gift in the remaining space.
        long remainingPoint = point; long[] points = new long[orders.size()];
        for (int i=0; i<orders.size(); i++) {
            long cap = pointCap(nvl(orders.get(i).getPayAmount()), value, percent);
            points[i] = Math.min(cap, remainingPoint); remainingPoint -= points[i];
        }
        long cashTotal = 0; List<SettlePlanOrder> planned = new ArrayList<>();
        for (int i=0; i<orders.size(); i++) {
            Order order=orders.get(i); long pay=nvl(order.getPayAmount()); long left=pay-points[i];
            long p=Math.min(left, principal); principal-=p; left-=p;
            long g=Math.min(left, gift); gift-=g; left-=g;
            List<SettlePayment> payments=new ArrayList<>();
            if (p>0) payments.add(new SettlePayment(2,p)); if (g>0) payments.add(new SettlePayment(3,g));
            if (points[i]>0) payments.add(new SettlePayment(4,points[i])); if (left>0) payments.add(new SettlePayment(5,left));
            cashTotal=MoneyMath.add(cashTotal,left);
            planned.add(new SettlePlanOrder(order.getOrderNo(),pay,req.memberId()==null?order.getMemberId():req.memberId(),
                    pointCap(pay,value,percent),payments,left));
        }
        if (principal!=0 || gift!=0 || remainingPoint!=0) throw new BizException(ResultCode.SYSTEM_ERROR, "结算规划未守恒");
        return new SettlePlanResult(req.tableId(),total,cashTotal,req.memberId(),value,percent,planned);
    }

    private int pointValue(PointRuleConfig rule) { return rule.getPointValue()==null || rule.getPointValue()<=0 ? 1 : rule.getPointValue(); }
    private int maxDeductPercent(PointRuleConfig rule) { return rule.getMaxDeductPercent()==null || rule.getMaxDeductPercent()<0 ? 20 : Math.min(rule.getMaxDeductPercent(), 20); }
    private long pointCap(long pay, int value, int percent) {
        return Math.min(pay, MoneyMath.floorRatio(pay, percent, 100)) / value * value;
    }
    private void validateSettleMember(Long memberId) {
        Member member=memberMapper.selectById(memberId);
        if (member==null || Integer.valueOf(0).equals(member.getStatus())) throw new BizException(ResultCode.PARAM_ERROR,"会员不存在或不可用");
    }
    private void assertStaffSettleable(Order order, Long selectedMember) {
        if (!Integer.valueOf(0).equals(order.getStatus()) || order.getCreatedBy()==null) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"仅待支付代客单允许店员收款");
        }
        if (selectedMember!=null && order.getMemberId()!=null && !selectedMember.equals(order.getMemberId())) {
            throw new BizException(ResultCode.PARAM_ERROR,"订单已归属其他会员，请按归属分别结算");
        }
        if (nvl(order.getStoredPrincipalAmount())>0 || nvl(order.getStoredGiftAmount())>0 || nvl(order.getPointAmount())>0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"订单已锁定会员资产");
        }
        PaymentOrder intent=paymentOrderMapper.findByOrderNo(order.getOrderNo());
        if (intent!=null && !Integer.valueOf(2).equals(intent.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"订单存在在途或已支付微信意图，请先核对");
        }
        if (selectedMember!=null) validateSettleMember(selectedMember);
        else if (order.getMemberId()!=null) validateSettleMember(order.getMemberId());
    }

    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public SettleResult settle(SettleRequest req) {
        var permit=admission.begin();
        var scope=scopes.requireWrite("order:settle");
        if (req == null || req.orderNo() == null || req.orderNo().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：orderNo");
        }
        Order order = orderMapper.lockByOrderNo(req.orderNo());
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        scope.require(order.getShopId());
        scopes.requested(order.getShopId());
        requireOrderSession(order,false);
        permit.require(order.getShopId(),"ORDER_SETTLE");
        assertStaffSettleable(order, req.memberId());
        if (nvl(order.getStoredPrincipalAmount()) > 0 || nvl(order.getStoredGiftAmount()) > 0
                || nvl(order.getPointAmount()) > 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "该订单已锁定储值/积分（顾客扫码下单），请等待顾客支付或取消订单");
        }
        // C 端已拉起微信支付（回调在途）的订单不能店员结账：
        // 结账会改写 payment_order 金额，顾客随后真实付款的回调会对不上账 —— 钱进商户号却无账务记录
        PaymentOrder inFlight = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        if (inFlight != null && Integer.valueOf(0).equals(inFlight.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "顾客已拉起微信支付，请等待支付回调或先取消订单再结账");
        }
        // 状态闸门（CAS 0→1）：并发两次 settle（不同支付组合 → 幂等键不同）只有一次能过，
        // 过不了的在动钱（冻结/积分）之前就被拒 —— 否则一单收一次、储值冻两次
        if (orderMapper.casMarkPaid(order.getId()) == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "该订单不是待支付状态，不能结账");
        }
        if (req.payments() == null || req.payments().isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：payments");
        }

        long cash = 0, principal = 0, gift = 0, point = 0;
        Set<Integer> channels = new HashSet<>();
        for (SettlePayment p : req.payments()) {
            if (p == null || p.channel() == null || p.channel() < CH_WXPAY || p.channel() > CH_CASH) {
                throw new BizException(ResultCode.PARAM_ERROR, "未知支付渠道");
            }
            if (p.amount() == null || p.amount() <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "渠道金额必须大于 0：" + p.channel());
            }
            if (!channels.add(p.channel())) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "支付渠道重复传入：" + p.channel() + "，请合并同渠道金额");
            }
            switch (p.channel()) {
                case CH_WXPAY -> throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                        "微信收款请由顾客在小程序完成，当前不支持手工确认微信到账");
                case CH_CASH -> cash = p.amount();
                case CH_PRINCIPAL -> principal += p.amount();
                case CH_GIFT -> gift += p.amount();
                case CH_POINT -> point += p.amount();
                default -> throw new BizException(ResultCode.PARAM_ERROR,
                        "未知支付渠道：" + p.channel());
            }
        }

        // 守恒校验：渠道合计 == 应付，差 1 分都拒绝（宁可重录也不能记一笔对不上的账）
        long sum = MoneyMath.add(cash, principal, gift, point);
        if (sum != nvl(order.getPayAmount())) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "支付渠道金额合计与应付不一致：合计 " + sum + " 分，应付 "
                            + nvl(order.getPayAmount()) + " 分");
        }

        // 关联会员：储值/积分渠道必须有会员（资产要落到人头上）
        Long memberId = order.getMemberId() != null ? order.getMemberId() : req.memberId();
        if ((principal > 0 || gift > 0 || point > 0) && memberId == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "使用储值/积分结账必须指定会员");
        }
        if (memberId != null) {
            Member member = memberMapper.selectById(memberId);
            if (member == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "会员不存在");
            }
            if (Integer.valueOf(0).equals(member.getStatus())) {
                throw new BizException(ResultCode.BIZ_ERROR, "会员已被冻结");
            }
        }

        if (principal > 0 || gift > 0) {
            StoredAccount account = storedAccountMapper.lockByMember(order.getMerchantId(), memberId);
            if (account == null || Integer.valueOf(0).equals(account.getStatus())
                    || nvl(account.getBalance()) < principal || nvl(account.getGiftBalance()) < gift) {
                throw new BizException(ResultCode.STORED_NOT_ENOUGH);
            }
        }
        if (point > 0) {
            var account = pointAccountMapper.findByMember(memberId);
            if (account == null || Integer.valueOf(0).equals(account.getStatus())) {
                throw new BizException(ResultCode.POINT_NOT_ENOUGH);
            }
        }

        permit.recheck();
        /* ---------- 1) 冻结储值（既有路径，不许绕过） ---------- */
        Long merchantId = TenantContext.getTenantId();
        if (principal > 0 || gift > 0) {
            if (storedAccountMapper.freeze(merchantId, memberId, principal, gift) == 0) {
                throw new BizException(ResultCode.STORED_NOT_ENOUGH);
            }
            // 余额在冻结那一刻就减少了，所以流水记在这里；confirmPaid 只是销账，不再记
            String bizNo = order.getOrderNo();
            recordFlow(merchantId, memberId, bizNo, 4, 1, -principal,
                    "结账冻结（代客结账）", "SETTLE:1:" + bizNo);
            if (gift > 0) {
                recordFlow(merchantId, memberId, bizNo, 4, 2, -gift,
                        "结账冻结（代客结账）", "SETTLE:2:" + bizNo);
            }
        }

        /* ---------- 2) 积分抵现：下单即扣口径（与 OrderService.create 相同） ---------- */
        if (point > 0) {
            // 渠道金额是"分"，账户扣的是"积分数"——靠 point_value 换算，
            // 直接把金额当积分用，商户把 point_value 调成 2 之后就会对不上账
            PointRuleConfig rule = pointService.rule();
            Integer pointValue = rule.getPointValue();
            int v = pointValue(rule);
            if (point % v != 0) {
                // 零头白送（每笔最多亏 v-1 分）且 point<v 时扣 0 积分仍记账 —— 记账与扣减口径必须一致
                throw new BizException(ResultCode.PARAM_ERROR,
                        "积分抵扣金额必须是 " + v + " 分的整数倍，请调整积分与其他渠道的组合");
            }
            // 店员结账同样受商户积分规则约束（C 端 20% 抵扣上限），不能绕过
            Integer maxPct = rule.getMaxDeductPercent();
            int cap = maxDeductPercent(rule);
            if (point > pointCap(sum, v, cap)) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "积分抵扣超出上限（最多抵应付的 " + cap + "%）");
            }
            pointService.useForOrder(memberId, order.getOrderNo(), point / v);
        }

        /* ---------- 3) 改写订单渠道拆分（退款按比例分摊全靠它） ---------- */
        Order up = new Order();
        up.setId(order.getId());
        up.setMerchantId(order.getMerchantId());
        up.setMemberId(memberId);            // 会员回填：发积分/成长值要有对象
        up.setPointAmount(point);
        up.setStoredPrincipalAmount(principal);
        up.setStoredGiftAmount(gift);
        up.setWxpayAmount(0L);
        up.setCashAmount(cash);
        orderMapper.updateById(up);
        // 内存对象同步回填：第 6 步的 confirmForSettle 用它销账（冻结转扣的金额
        // 就是这里的渠道拆分）—— 传旧值会跳过销账，冻结悬死在账上
        order.setMemberId(memberId);
        order.setPointAmount(point);
        order.setStoredPrincipalAmount(principal);
        order.setStoredGiftAmount(gift);
        order.setWxpayAmount(0L);
        order.setCashAmount(cash);

        /* ---------- 4) 支付明细重写为结账组合 ---------- */
        orderPaymentMapper.delete(new LambdaQueryWrapper<OrderPayment>()
                .eq(OrderPayment::getOrderId, order.getId()));
        savePayment(merchantId, order.getId(), CH_CASH, cash, 0);
        savePayment(merchantId, order.getId(), CH_PRINCIPAL, principal, 0);
        savePayment(merchantId, order.getId(), CH_GIFT, gift, 0);
        savePayment(merchantId, order.getId(), CH_POINT, point, 0);

        /* ---------- 6) 收银确认：销账 + 置已支付 + 推后厨 + 发积分 ---------- */
        // 状态已由 settle 开头的 CAS 闸门置 1，这里走专用销账体（含冻结转扣、KDS、积分）——
        // 与 C 端微信回调同一套销账逻辑，两条收款路径最终在一处收口
        orderService.confirmForSettle(order);

        // 支付只推进履约，继续用餐；显式清台与新下单共用会话锁。
        AdminOperationLog audit = new AdminOperationLog();
        audit.setId(idGenerator.nextId());
        audit.setUserId(UserContext.getUserId());
        audit.setModule("order");
        audit.setAction("staff_settle");
        audit.setTargetType("order");
        audit.setTargetId(order.getId());
        audit.setAfterJson("{\"orderNo\":\"" + order.getOrderNo() + "\",\"cash\":" + cash
                + ",\"storedPrincipal\":" + principal + ",\"storedGift\":" + gift
                + ",\"point\":" + point + ",\"wxpay\":0}");
        operationLogMapper.insert(audit);
        log.info("order settled by staff: orderNo={}, pay={}, cash={}, p={}, g={}, point={}, operator={}",
                order.getOrderNo(), sum, cash, principal, gift, point, UserContext.getUserId());
        return new SettleResult(order.getOrderNo(), sum,
                req.payments(), LocalDateTime.now());
    }

    /* ==================== 会话账单 / 已点明细（结账页与退款页数据源） ==================== */

    public record SessionOrderView(String orderNo, Integer status, long originAmount,
                                   long discountAmount, long payAmount, long refundedAmount, long cashAmount) {
    }

    public record SessionLineView(Long itemId, Long orderId, String orderNo, Integer orderStatus,
                                  String dishName, long unitPrice, int qty, int refundQty,
                                  long payableAmount, long refundedAmount, boolean cooking) {
    }

    public record SessionBillView(String sessionNo, Integer sessionStatus,
                                  List<SessionOrderView> orders, List<SessionLineView> lines,
                                  long originAmount, long discountAmount, long refundAmount,
                                  long memberDeductAmount, long paidAmount, long payableAmount) {
    }

    /**
     * 按桌取「最近一次开台会话」的账单与已点明细。
     *
     * <p>口径（结账页只展示、收银以 T09 settle 为准，这里不含任何资金操作）：
     * <ul>
     *   <li>已取消订单（status=4）不进账单 —— 没收过钱也不欠展示；</li>
     *   <li>payableAmount = 待支付订单应付合计（待收）；其余状态（已支付/制作中/已完成/
     *       退款中/已退款）都收过钱，计入 paidAmount；</li>
     *   <li>refundAmount 含处理中退款预占（与 T10 同口径：宁可少显示，不可超退）；</li>
     *   <li>cooking = 厨房行仍在待制作/制作中 —— 退款页据此挡住「正在做的菜」；
     *       未支付订单不推厨房单，恒为 false。</li>
     * </ul>
     */
    public SessionBillView sessionBill(Long tableId) {
        var table=tableMapper.selectById(tableId);
        if(table==null) throw new BizException(ResultCode.FORBIDDEN);
        var scope=scopes.requested(table.getShopId());
        DiningSession session = table.getSessionId() != null ? sessionMapper.selectById(table.getSessionId())
                : sessionMapper.selectOne(new LambdaQueryWrapper<DiningSession>()
                        .eq(DiningSession::getTableId, tableId).eq(DiningSession::getShopId,table.getShopId())
                        .orderByDesc(DiningSession::getId).last("LIMIT 1"));
        if (session == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该桌还没有开台记录");
        }

        if(!java.util.Objects.equals(table.getShopId(),session.getShopId())
                || !java.util.Objects.equals(table.getId(),session.getTableId()))
            throw new BizException(ResultCode.FORBIDDEN,"桌台会话归属不一致");
        List<Order> orders = orderMapper.selectList(
                scope.restrict(new LambdaQueryWrapper<Order>(),Order::getShopId)
                        .eq(Order::getShopId,session.getShopId())
                        .eq(Order::getSessionId, session.getId())
                        .ne(Order::getStatus, 4)
                        .orderByAsc(Order::getId));

        long origin = 0, discount = 0, refund = 0, memberDeduct = 0, paid = 0, payable = 0;
        List<SessionOrderView> orderViews = new ArrayList<>();
        for (Order o : orders) {
            long refunded = nvl(refundOrderMapper.sumRefundedIncludingPending(o.getOrderNo()));
            origin += nvl(o.getOriginAmount());
            discount += nvl(o.getDiscountAmount());
            refund += refunded;
            memberDeduct += nvl(o.getStoredPrincipalAmount()) + nvl(o.getStoredGiftAmount())
                    + nvl(o.getPointAmount());
            if (Integer.valueOf(0).equals(o.getStatus())) {
                payable += nvl(o.getPayAmount());
            } else {
                paid += nvl(o.getPayAmount());
            }
            orderViews.add(new SessionOrderView(o.getOrderNo(), o.getStatus(),
                    nvl(o.getOriginAmount()), nvl(o.getDiscountAmount()),
                    nvl(o.getPayAmount()), refunded, nvl(o.getCashAmount())));
        }

        List<SessionLineView> lineViews = new ArrayList<>();
        if (!orders.isEmpty()) {
            List<OrderItem> items = orderItemMapper.selectList(
                    new LambdaQueryWrapper<OrderItem>()
                            .in(OrderItem::getOrderId, orders.stream()
                                    .map(Order::getId).collect(Collectors.toList()))
                            .isNull(OrderItem::getParentItemId)
                            .orderByAsc(OrderItem::getSort));
            Set<Long> cookingIds = Collections.emptySet();
            if (!items.isEmpty()) {
                cookingIds = kitchenOrderItemMapper.selectList(
                                new LambdaQueryWrapper<KitchenOrderItem>()
                                        .in(KitchenOrderItem::getOrderItemId, items.stream()
                                                .map(OrderItem::getId).collect(Collectors.toList()))
                                        .in(KitchenOrderItem::getStatus, 0, 1))
                        .stream().map(KitchenOrderItem::getOrderItemId)
                        .collect(Collectors.toSet());
            }
            Map<Long, Order> byId = orders.stream()
                    .collect(Collectors.toMap(Order::getId, o -> o));
            for (OrderItem it : items) {
                Order o = byId.get(it.getOrderId());
                lineViews.add(new SessionLineView(it.getId(), o.getId(), o.getOrderNo(),
                        o.getStatus(), it.getDishNameSnapshot(), nvl(it.getUnitPrice()),
                        it.getQty() == null ? 0 : it.getQty(),
                        it.getRefundQty() == null ? 0 : it.getRefundQty(),
                        nvl(it.getPayableAmount()), nvl(it.getRefundedAmount()),
                        cookingIds.contains(it.getId())));
            }
        }

        return new SessionBillView(session.getSessionNo(), session.getStatus(),
                orderViews, lineViews, origin, discount, refund, memberDeduct, paid, payable);
    }

    private void requireOrderSession(Order order, boolean active) {
        if(order.getSessionId()==null) throw new BizException(ResultCode.FORBIDDEN,"订单缺少用餐会话");
        DiningSession session=sessionMapper.selectById(order.getSessionId());
        if(session==null || !java.util.Objects.equals(order.getShopId(),session.getShopId()))
            throw new BizException(ResultCode.FORBIDDEN,"订单会话归属不一致");
        requireSessionLink(session,active);
    }
    private void requireSessionLink(DiningSession session, boolean active) {
        var table=tableMapper.selectById(session.getTableId());
        if(table==null || !java.util.Objects.equals(table.getShopId(),session.getShopId()))
            throw new BizException(ResultCode.FORBIDDEN,"桌台会话归属不一致");
        if(active && (!Integer.valueOf(1).equals(session.getStatus()) || !java.util.Objects.equals(table.getSessionId(),session.getId())))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"会话已变更，请重新加载");
    }

    /* ==================== helpers ==================== */

    /** 该会话下是否还有待支付订单（status=0；已取消 4 不算未结） */
    private boolean noPendingOrders(Long sessionId) {
        Long pending = orderMapper.selectCount(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getSessionId, sessionId)
                        .eq(Order::getStatus, 0));
        return pending == 0;
    }

    /** 代客明细行 → 下单行。skuId 原样透传：计价（基础价 + SKU 加价）与规格合法性校验
     *  全部由 {@link OrderService#create} 的统一链路完成（与顾客下单同一套，R08），
     *  这里绝不按 dishId 静默降级 —— 那会漏收规格加价、把不同规格合并成一行。
     *  qty 非正数拒绝；同 dishId+skuId 合并数量（资金语义：[(A,2),(A,3)] 必须=5 份）；
     *  同菜不同规格是不同的行，不合并。 */
    private List<OrderService.Line> toOrderLines(List<StaffLine> items) {
        record Acc(Long dishId, Long skuId) {
        }
        Map<Acc, Integer> merged = new LinkedHashMap<>();
        for (StaffLine l : items) {
            if (l == null) {
                throw new BizException(ResultCode.PARAM_ERROR, "菜品明细不能为空");
            }
            if (l.dishId() == null) {
                throw new BizException(ResultCode.PARAM_MISSING,
                        l.skuId() == null ? "明细行缺少 dishId" : "规格行必须同时传 dishId 与 skuId");
            }
            if (l.qty() == null || l.qty() <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "菜品数量必须大于 0：" + l.dishId());
            }
            merged.merge(new Acc(l.dishId(), l.skuId()), l.qty(), this::addQuantity);
        }
        return merged.entrySet().stream()
                .map(e -> new OrderService.Line(e.getKey().dishId(), e.getKey().skuId(),
                        null, e.getValue()))
                .collect(Collectors.toList());
    }

    /** 与 OrderService.resolvePrices 同一套菜品校验（照抄，保持两条链路口径一致） */
    private Dish requireDish(Long dishId) {
        Dish d = dishMapper.selectById(dishId);
        if (d == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "菜品不存在");
        }
        if (!Integer.valueOf(1).equals(d.getStatus())) {
            throw new BizException(ResultCode.DISH_OFF_SHELF, d.getName() + " 已下架");
        }
        if (Integer.valueOf(1).equals(d.getSoldOut())) {
            throw new BizException(ResultCode.DISH_SOLD_OUT, d.getName() + " 已售罄");
        }
        return d;
    }

    private int addQuantity(int first, int second) {
        if ((long) first + second > Integer.MAX_VALUE) {
            throw new BizException(ResultCode.PARAM_ERROR, "菜品数量超出范围");
        }
        return first + second;
    }

    private void requireOrderShop(Dish dish, Long shopId) {
        if (!java.util.Objects.equals(dish.getShopId(), shopId)) {
            throw new BizException(ResultCode.PARAM_ERROR, "菜品不属于该订单门店");
        }
    }

    /**
     * 行单价：基础价 + SKU 加价（与 {@link OrderService} 的 resolvePrices 同口径照抄）：
     * SKU 必须存在、归属本菜品且启用；下限 0 防负加价把单价穿底。
     */
    private record SkuPrice(long unitPrice, String specSnapshotJson) {}

    private SkuPrice priceOf(Dish dish, Long skuId) {
        if (skuId == null) {
            return new SkuPrice(Math.max(0, nvl(dish.getPrice())), null);
        }
        Sku sku = skuMapper.selectById(skuId);
        if (sku == null || !dish.getId().equals(sku.getDishId())
                || !TenantContext.getTenantId().equals(sku.getMerchantId())) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    dish.getName() + " 的规格选择无效，请重新选");
        }
        if (!Integer.valueOf(1).equals(sku.getStatus())) {
            throw new BizException(ResultCode.PARAM_ERROR, dish.getName() + " 该规格已停用");
        }
        long delta = sku.getPriceDelta() == null ? 0 : sku.getPriceDelta();
        return new SkuPrice(Math.max(0, nvl(dish.getPrice()) + delta),
                "[" + OrderService.skuSnapshotEntry(sku) + "]");
    }

    private void savePayment(Long merchantId, Long orderId, int channel, long amount, int status) {
        if (amount <= 0) {
            return;          // 0 元渠道不落行，免得弄脏退款分摊的分母
        }
        OrderPayment p = new OrderPayment();
        p.setId(idGenerator.nextId());
        p.setMerchantId(merchantId);
        p.setOrderId(orderId);
        p.setPayChannel(channel);
        p.setAmount(amount);
        p.setRefundedAmount(0L);
        p.setStatus(status);
        orderPaymentMapper.insert(p);
    }

    /**
     * 记一条储值流水。before_balance 由「更新后余额 − 本次变动」反推 ——
     * 先 SELECT 再 UPDATE 拿到的 before 在并发下是脏值（与 OrderService 同一口径）。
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

    private String snapshot(List<OrderItem> items) {
        StringBuilder sb = new StringBuilder("{\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            OrderItem it = items.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"dish\":\"").append(it.getDishNameSnapshot())
                    .append("\",\"qty\":").append(it.getQty())
                    .append(",\"payable\":").append(nvl(it.getPayableAmount())).append('}');
        }
        return sb.append(']').toString();
    }

    private String snapshotViews(List<ItemView> items) {
        StringBuilder sb = new StringBuilder("{\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            ItemView it = items.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"dish\":\"").append(it.dishName())
                    .append("\",\"qty\":").append(it.qty())
                    .append(",\"payable\":").append(it.payableAmount()).append('}');
        }
        return sb.append(']').toString();
    }

    /** 支付单号由雪花 ID 派生：唯一性由 IdGenerator 保证，不赌「时间戳+随机」撞唯一键 */
    private String newPaymentNo() {
        return "P" + idGenerator.nextId();
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
