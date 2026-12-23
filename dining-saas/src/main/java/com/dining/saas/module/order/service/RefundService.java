package com.dining.saas.module.order.service;

import com.dining.saas.module.pay.service.PaymentRouting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.common.MoneyMath;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.dining.saas.module.table.entity.DiningSession;

/**
 * 退款（接口清单 T10）。
 *
 * <p><b>组合支付退款必须按 {@code order_payment} 的渠道占比分摊，不能整单退微信。</b>
 *
 * <p>R03/R04/R05/R13 修复后的硬约束：
 * <ol>
 *   <li><b>三段式受理（R04）</b>：事务 A（行锁 + 校验 + 预占退款单 status=0）→
 *       外部微信受理（稳定 refundNo）→ 事务 B（0→1 闸门 + 本地动账）。
 *       外部成功但事务 B 失败：单据留 0，退款回调（N02）或重试任务补完成；
 *       外部失败：单据置 2，不碰任何资产；</li>
 *   <li><b>并发保护（R03）</b>：订单行锁串行化校验；可退额度把「处理中(0)」计为
 *       已预占，渠道分摊上限同样计入预占，两笔并发退款不可能合计超退；</li>
 *   <li><b>行校验（R05）</b>：人工金额与按行退款互斥；行统一验证归属/正数量/
 *       归并/累计可退（含处理中预占），人工金额路径不触碰任何行状态；</li>
 *   <li><b>守恒（R13）</b>：行金额、积分、成长值全部按「累计份额 − 历史已退」计算，
 *       最后一笔自动补齐取整尾差；退款行快照落 {@code refund_order_item}，
 *       失败冲正按快照精确恢复。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundService {
    private final com.dining.saas.module.job.RefundRetryScan<RefundOrder> retryScan =
            new com.dining.saas.module.job.RefundRetryScan<>("ORDER", 50);

    /** 渠道：1微信 2储值本金 3储值赠送金 4积分 */
    private static final int CH_WXPAY = 1;
    private static final int CH_PRINCIPAL = 2;
    private static final int CH_GIFT = 3;
    private static final int CH_POINT = 4;
    private static final int CH_CASH = 5;

    private final OrderMapper orderMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final com.dining.saas.module.merchant.mapper.ShopMapper shopMapper;
    private final com.dining.saas.module.table.mapper.DiningTableMapper tableMapper;
    private final SessionOrderLock sessionOrders;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper kitchenItemMapper;
    private final com.dining.saas.module.kitchen.mapper.KitchenOrderMapper kitchenOrderMapper;
    private final com.dining.saas.module.account.mapper.AdminOperationLogMapper operationLogMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderPaymentMapper orderPaymentMapper;
    private final SkuStockOccupationService skuStockOccupation;
    private final RefundOrderMapper refundOrderMapper;
    private final RefundOrderItemMapper refundOrderItemMapper;
    private final com.dining.saas.module.table.mapper.DiningSessionMapper sessionMapper;
    private final StoredAccountMapper storedAccountMapper;
    private final StoredFlowMapper storedFlowMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MerchantPayConfigService payConfigService;
    private final com.dining.saas.module.member.service.PointService pointService;
    private final com.dining.saas.module.member.service.GrowthService growthService;
    private final com.dining.saas.module.member.mapper.PointFlowMapper pointFlowMapper;
    private final CouponService couponService;
    // KitchenService 依赖 RefundService（退菜联动），直接构造注入会成环 ——
    // 用 ObjectProvider 延迟解析，只在实际全额退款时取一次
    private final org.springframework.beans.factory.ObjectProvider<com.dining.saas.module.kitchen.service.KitchenService> kitchenServiceProvider;
    private final WxPayGateway wxPayGateway;
    private final com.dining.saas.module.pay.crypto.SecretCipher secretCipher;
    private final IdGenerator idGenerator;
    /** 编排方法跨多段事务，同类自调用不走代理 —— 阶段事务必须用编程式开启 */
    private final TransactionTemplate transactionTemplate;

    @org.springframework.beans.factory.annotation.Value("${dining.pay.public-base-url:}")
    private String publicBaseUrl;

    public record RefundLine(Long orderItemId, Integer qty) {
    }

    /**
     * @param refundAmount 人工指定金额（分）；与 items 互斥（R05）
     * @param items 按行退款；为空表示整单退（refundAmount 也为空时）
     */
    public record RefundRequest(String orderNo,
                                List<RefundLine> items,
                                String reason,
                                Long refundAmount, Boolean cashRefundConfirmed) {
        public RefundRequest(String orderNo, List<RefundLine> items, String reason, Long refundAmount) {
            this(orderNo, items, reason, refundAmount, false);
        }
    }

    public record RefundResult(String refundNo,
                               long refundAmount,
                               long wxpayAmount,
                               long storedPrincipalAmount,
                               long storedGiftAmount,
                               long pointAmount,
                               long pointEarnBack, long cashAmount, Integer status, String channelStatus,
                               LocalDateTime refundedAt, String pointRecoveryState, Long pointEarnDue) {
        public RefundResult(String refundNo, long refundAmount, long wxpayAmount,
                            long storedPrincipalAmount, long storedGiftAmount, long pointAmount,
                            long pointEarnBack, long cashAmount) {
            this(refundNo, refundAmount, wxpayAmount, storedPrincipalAmount, storedGiftAmount,
                    pointAmount, pointEarnBack, cashAmount, null, null, null, null, null);
        }
        public RefundResult(String refundNo, long refundAmount, long wxpayAmount,
                            long storedPrincipalAmount, long storedGiftAmount, long pointAmount,
                            long pointEarnBack) {
            this(refundNo, refundAmount, wxpayAmount, storedPrincipalAmount,
                    storedGiftAmount, pointAmount, pointEarnBack, 0);
        }


        /** 兼容旧调用面（不含积分回收数的展示位） */
        public RefundResult(String refundNo, long refundAmount, long wxpayAmount,
                            long storedPrincipalAmount, long storedGiftAmount, long pointAmount) {
            this(refundNo, refundAmount, wxpayAmount, storedPrincipalAmount,
                    storedGiftAmount, pointAmount, 0);
        }
    }

    /** 受理计划（阶段 1 的产物，事务 A 内定型） */
    private record RefundPlan(Order order, String refundNo, String paymentNo,
                              long refundTotal, long wx, long principal, long gift, long point, long cash,
                              List<RefundOrderItem> lineSnapshots) {
    }

    public record RefundPlanItem(Long orderItemId, Integer qty, long amount) {}

    public record RefundPlanView(String refundNo, String orderNo, Long tableId, int planVersion,
                                 String executionPhase, Integer status, long refundAmount,
                                 long wxpayAmount, long storedPrincipalAmount, long storedGiftAmount,
                                 long pointAmount, long cashAmount, List<RefundPlanItem> items,
                                 Long sourceKitchenItemId,
                                 @com.fasterxml.jackson.databind.annotation.JsonSerialize(contentUsing=com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
                                 List<Long> touchedItemIds,
                                 Long confirmedCashAmount, LocalDateTime confirmedAt,
                                 RefundResult result, String channelStatus, LocalDateTime refundedAt,
                                 String pointRecoveryState, Long pointEarnDue, Long pointEarnBack) {}

    /* ==================== 受理入口 ==================== */

    public RefundResult apply(RefundRequest req) {
        return apply(req, null);
    }

    /**
     * 受理退款（R03/R04/R05）。
     *
     * @param idemKey 请求幂等键（控制器从 Idempotency-Key 头透传）；
     *                refundNo 由 orderNo+idemKey 确定性派生，同键重试找回同一张退款单
     */
    public RefundResult apply(RefundRequest req, String idemKey) {
        if (req == null || req.orderNo() == null || req.orderNo().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：orderNo");
        }
        // R05：人工金额与按行退款互斥 —— 混用会出现「金额按人工、行标记按明细」的隐式全退
        if (req.refundAmount() != null && req.items() != null && !req.items().isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "人工退款金额与按行退款不能同时使用");
        }
        RefundPlan plan = refundTransaction().execute(tx -> prepareRefundTx(req, idemKey, false,
                "refund:apply", null, canonicalRequest(req, "refund:apply"), List.of(), scopes.requireWrite("order:refund")));
        if (plan.cash() > 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "现金退款必须先创建退款计划并确认交付");
        }

        return executeConfirmed(plan.refundNo());
    }

    public RefundPlanView preparePlan(RefundRequest req, String idemKey) {
        requireActor();
        validateRequest(req);
        RefundPlan plan = refundTransaction().execute(tx -> prepareRefundTx(req, idemKey, true,
                "refund:prepare", null, canonicalRequest(req, "refund:prepare"), List.of(), scopes.requireWrite("order:refund")));
        return getPlan(plan.refundNo());
    }

    /** Lookup the original K05 intent before resolving any changing remaining quantities. */
    public RefundPlanView prepareKitchenPlan(Long kitchenItemId, Integer qty, String reason, String idemKey) {
        requireActor();
        requireKey(idemKey);
        if (kitchenItemId == null || (qty != null && qty <= 0)) {
            throw new BizException(ResultCode.PARAM_ERROR, "厨房行或退款数量错误");
        }
        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("mode", "KITCHEN"); intent.put("kitchenItemId", kitchenItemId);
        intent.put("qty", qty); intent.put("reason", trimReason(reason));
        String canonical = json(intent);
        String no = refundTransaction().execute(tx -> {
            var scope = scopes.requireWrite("order:refund");
            RefundOrder bound = refundOrderMapper.findBinding(TenantContext.getTenantId(),
                    "kitchen:refund:prepare", sha256Hex(idemKey));
            if (bound != null) {
                verifyBinding(bound, canonical);
                Order order = orderMapper.lockByOrderNo(bound.getOrderNo());
                requireOrderScope(order, scope);
                assertSupportedRefund(order);
                return bound.getRefundNo();
            }
            var ki = kitchenItemMapper.selectById(kitchenItemId);
            if (ki == null) throw new BizException(ResultCode.FORBIDDEN, "厨房明细不存在或不可见");
            var ko = kitchenOrderMapper.selectById(ki.getKitchenOrderId());
            Order origin = ko == null ? null : orderMapper.selectById(ko.getOrderId());
            if (origin == null) throw new BizException(ResultCode.FORBIDDEN, "订单不存在或不可见");
            Order locked = orderMapper.lockByOrderNo(origin.getOrderNo());
            requireOrderScope(locked, scope);
            if (!Objects.equals(ko.getShopId(), locked.getShopId()))
                throw new BizException(ResultCode.FORBIDDEN, "厨房单归属不一致");
            bound = refundOrderMapper.findBinding(TenantContext.getTenantId(), "kitchen:refund:prepare", sha256Hex(idemKey));
            if (bound != null) { verifyBinding(bound, canonical); return bound.getRefundNo(); }
            ki = kitchenItemMapper.selectById(kitchenItemId);
            OrderItem priced = orderItemMapper.selectById(ki.getOrderItemId());
            if (priced == null || !Objects.equals(priced.getOrderId(), locked.getId())) {
                throw new BizException(ResultCode.FORBIDDEN, "厨房计价行归属不符");
            }
            int pending = 0;
            for (RefundOrderItem pendingLine : refundOrderItemMapper.pendingQtyOf(locked.getOrderNo())) {
                if (Objects.equals(pendingLine.getOrderItemId(), priced.getId())) {
                    pending += pendingLine.getQty() == null ? 0 : pendingLine.getQty();
                }
            }
            int perSetForPending = Integer.valueOf(1).equals(ki.getFromCombo())
                    ? ki.getQty() / Math.max(1, priced.getQty()) : 1;
            int remain = ki.getQty() - (ki.getRefundedQty() == null ? 0 : ki.getRefundedQty())
                    - pending * perSetForPending;
            int want = qty == null ? remain : qty;
            if (want <= 0 || want > remain) throw new BizException(ResultCode.REFUND_AMOUNT_INVALID, "退款数量超出可退数量");
            int perSet = Integer.valueOf(1).equals(ki.getFromCombo())
                    ? ki.getQty() / Math.max(1, priced.getQty()) : 1;
            if (perSet <= 0 || want % perSet != 0) throw new BizException(ResultCode.PARAM_ERROR, "套餐内菜品必须按整份退");
            List<Long> touched = kitchenItemMapper.byOrderItem(priced.getId()).stream()
                    .map(com.dining.saas.module.kitchen.entity.KitchenOrderItem::getId).sorted().toList();
            RefundRequest resolved = new RefundRequest(locked.getOrderNo(),
                    List.of(new RefundLine(priced.getId(), want / perSet)), trimReason(reason), null, false);
            return prepareRefundTx(resolved, idemKey, true, "kitchen:refund:prepare", kitchenItemId,
                    canonical, touched, scope).refundNo();
        });
        return getPlan(no);
    }

    public RefundPlanView startPlan(String refundNo, int version) {
        refundTransaction().execute(tx -> {
            RefundOrder ro = lockOwnedPlan(refundNo, version);
            if (nvl(ro.getCashAmount()) <= 0) throw new BizException(ResultCode.ORDER_STATUS_INVALID, "无现金计划无需交付");
            if ("HANDOVER_PENDING".equals(ro.getExecutionPhase())
                    || (("CONFIRMED".equals(ro.getExecutionPhase()) || "COMPLETED".equals(ro.getExecutionPhase()))
                    && ro.getStartedAt() != null)) return null;
            if (refundOrderMapper.startPlan(refundNo, version) != 1) throw phaseError();
            auditPlan(ro, "cash_refund_started", false);
            return null;
        });
        return getPlan(refundNo);
    }

    public RefundPlanView confirmPlan(String refundNo, int version, Long confirmedCashAmount,
                                      Boolean cashRefundConfirmed) {
        // This transaction commits the human confirmation independently of completion.
        refundTransaction().execute(tx -> {
            RefundOrder ro = lockOwnedPlan(refundNo, version);
            long cash = nvl(ro.getCashAmount());
            if (confirmedCashAmount == null || confirmedCashAmount != cash
                    || (cash > 0 ? !Boolean.TRUE.equals(cashRefundConfirmed)
                                 : !Boolean.FALSE.equals(cashRefundConfirmed))) {
                throw new BizException(ResultCode.PARAM_ERROR, "现金确认金额或确认状态与计划不符");
            }
            if ("CONFIRMED".equals(ro.getExecutionPhase()) || "COMPLETED".equals(ro.getExecutionPhase())) {
                if (!Objects.equals(ro.getConfirmedCashAmount(), confirmedCashAmount)) throw phaseError();
                return null;
            }
            if (refundOrderMapper.confirmPlan(refundNo, version, cash, UserContext.getUserId()) != 1) throw phaseError();
            auditPlan(ro, "cash_refund_confirmed", cash > 0);
            return null;
        });
        executeConfirmed(refundNo);
        return getPlan(refundNo);
    }

    public RefundPlanView cancelPlan(String refundNo, int version, boolean cashNotDeliveredConfirmed) {
        refundTransaction().execute(tx -> {
            RefundOrder ro = lockOwnedPlan(refundNo, version);
            if ("CANCELLED".equals(ro.getExecutionPhase())) {
                if (ro.getStartedAt() != null && !cashNotDeliveredConfirmed) throw phaseError();
                return null;
            }
            if ("HANDOVER_PENDING".equals(ro.getExecutionPhase()) && !cashNotDeliveredConfirmed) {
                throw new BizException(ResultCode.PARAM_ERROR, "请核对并确认现金尚未交付");
            }
            if (refundOrderMapper.cancelPlan(refundNo, version, cashNotDeliveredConfirmed) != 1) throw phaseError();
            auditPlan(ro, "refund_plan_cancelled", cashNotDeliveredConfirmed);
            return null;
        });
        return getPlan(refundNo);
    }

    public RefundPlanView getPlan(String refundNo) {
        RefundOrder ro = requirePlan(refundNo, requireReadScope());
        return planView(ro);
    }

    /** IF-OPT04: system obligations never acquire a staff owner. All authority is checked afresh. */
    public Map<String, Object> getSystemPlan(String refundNo) {
        var scope = requireSystemScope(false);
        RefundOrder ro = refundOrderMapper.findByRefundNo(refundNo);
        requireSystemCandidate(ro);
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, ro.getOrderNo()));
        requireSystemOrderScope(order, scope);
        boolean verified = systemLatePayment(ro, order);
        var view = new LinkedHashMap<String, Object>();
        view.put("refundNo", ro.getRefundNo()); view.put("orderNo", ro.getOrderNo());
        view.put("origin", verified ? "SYSTEM_LATE_PAYMENT" : "LEGACY_UNVERIFIED");
        view.put("originLabel", verified ? "迟到支付自动补偿" : "历史来源待核实");
        var actions = new ArrayList<Map<String, Object>>();
        actions.add(systemAction("GET", "GET", refundNo, "", null));
        var blocked = new ArrayList<String>();
        if (verified) {
            // This projection deliberately does not parse a possibly absent legacy request snapshot.
            view.put("tableId", order.getTableId() == null ? null : order.getTableId().toString());
            view.put("planVersion", ro.getPlanVersion()); view.put("executionPhase", ro.getExecutionPhase());
            view.put("status", ro.getStatus()); view.put("refundAmount", nvl(ro.getRefundAmount()));
            view.put("wxpayAmount", nvl(ro.getWxpayAmount())); view.put("storedPrincipalAmount", 0L);
            view.put("storedGiftAmount", 0L); view.put("pointAmount", 0L); view.put("cashAmount", 0L);
            view.put("items", List.of()); view.put("sourceKitchenItemId", null); view.put("touchedItemIds", List.of());
            view.put("confirmedCashAmount", null); view.put("confirmedAt", null);
            view.put("result", Integer.valueOf(1).equals(ro.getStatus()) ? resultOf(ro) : null);
            view.put("channelStatus", displayedChannel(ro)); view.put("refundedAt", ro.getRefundedAt());
            view.put("pointRecoveryState", ro.getPointRecoveryState()); view.put("pointEarnDue", ro.getPointEarnDue());
            view.put("pointEarnBack", ro.getPointEarnBack());
            actions.add(systemAction("REFRESH", "POST", refundNo, "/refresh", null));
            if (systemRecoverable(ro)) actions.add(systemAction("RECOVER", "POST", refundNo, "/recover", ro.getPlanVersion()));
            else blocked.add("原计划已完成、已终止或存在渠道冲突，不能恢复发送");
        } else blocked.add("原支付或系统来源证据不足，仅可诊断");
        view.put("allowedActions", actions); view.put("blockedReasons", blocked);
        return view;
    }

    private Map<String, Object> systemAction(String action, String method, String no, String suffix, Integer version) {
        var value = new LinkedHashMap<String, Object>(); value.put("action", action); value.put("method", method);
        value.put("path", "/admin/refund/system/" + no + suffix);
        if (version != null) value.put("planVersion", version);
        return value;
    }

    public Map<String, Object> refreshSystemPlan(String refundNo) {
        requireOutsideTransaction();
        refundTransaction().execute(tx -> { var ro = lockSystemPlan(refundNo, null, false); auditPlan(ro, "system_refund_refresh", false); return null; });
        reconcileExternal(refundNo, true, new SystemAccess(null));
        return getSystemPlan(refundNo);
    }

    public Map<String, Object> recoverSystemPlan(String refundNo, int version) {
        requireOutsideTransaction();
        refundTransaction().execute(tx -> { var ro = lockSystemPlan(refundNo, version, true); auditPlan(ro, "system_refund_recover", false); return null; });
        reconcileExternal(refundNo, false, new SystemAccess(version));
        return getSystemPlan(refundNo);
    }

    private void requireOutsideTransaction() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("System refund cannot inherit a transaction across the gateway");
    }

    private com.dining.saas.security.ShopScope requireSystemScope(boolean write) {
        var u = UserContext.get();
        if (u == null || u.getTokenType() != com.dining.saas.security.TokenType.ADMIN)
            throw new BizException(ResultCode.FORBIDDEN, "需要有当前退款权限的员工身份");
        var scope = write ? scopes.requireWrite("order:refund") : scopes.resolve(u);
        requireActor();
        return scope;
    }

    private void requireSystemCandidate(RefundOrder ro) {
        if (ro == null || !Objects.equals(ro.getMerchantId(), TenantContext.getTenantId())
                || ro.getActorId() != null || (!blank(ro.getActorType()) && !"SYSTEM".equals(ro.getActorType())))
            throw new BizException(ResultCode.FORBIDDEN, "系统退款计划不存在或不可见");
    }

    private void requireSystemOrderScope(Order order, com.dining.saas.security.ShopScope scope) {
        requireOrderScope(order, scope);
        var shop = shopMapper.selectById(order.getShopId());
        if (shop == null || !Objects.equals(shop.getMerchantId(), order.getMerchantId())) throw new BizException(ResultCode.FORBIDDEN);
        if (order.getSessionId() != null) {
            var session = sessionMapper.selectById(order.getSessionId());
            if (session == null || !Objects.equals(session.getShopId(), order.getShopId())
                    || !Objects.equals(session.getMerchantId(), order.getMerchantId())) throw new BizException(ResultCode.FORBIDDEN);
        }
    }

    private RefundOrder lockSystemPlan(String no, Integer version, boolean sending) {
        var scope = requireSystemScope(true);
        RefundOrder before = refundOrderMapper.findByRefundNo(no); requireSystemCandidate(before);
        Order order = sessionOrders.lock(before.getOrderNo()); requireSystemOrderScope(order, scope);
        RefundOrder ro = refundOrderMapper.lockByRefundNo(no); requireSystemCandidate(ro);
        if (!Objects.equals(ro.getOrderNo(), before.getOrderNo()) || !systemLatePayment(ro, order))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "系统退款来源证据不足，需核对");
        if (version != null && (version <= 0 || !Objects.equals(version, ro.getPlanVersion())))
            throw new BizException(ResultCode.PARAM_ERROR, "退款计划版本不匹配");
        if (sending && !systemRecoverable(ro)) throw phaseError();
        return ro;
    }

    private boolean systemRecoverable(RefundOrder ro) {
        return Integer.valueOf(0).equals(ro.getStatus()) && "CONFIRMED".equals(ro.getExecutionPhase())
                && ro.getPlanVersion() != null && ro.getPlanVersion() > 0
                && !"CLOSED".equals(ro.getChannelStatus())
                && (ro.getFailReason() == null || !ro.getFailReason().contains("CHANNEL_CONFLICT"));
    }

    private boolean systemLatePayment(RefundOrder ro, Order order) {
        return verifiedSystemLatePayment(ro, order, paymentOrderMapper.findByPaymentNo(ro.getPaymentNo()), objectMapper)
                && refundOrderItemMapper.listOf(ro.getMerchantId(), ro.getRefundNo()).isEmpty();
    }

    private void requireSendSource(RefundOrder ro, Order order) {
        if (ro == null || order == null) throw phaseError();
        // Ordinary plans keep their established preparation/observation ledger checks.
        if ("SYSTEM".equals(ro.getActorType()) || Integer.valueOf(4).equals(order.getStatus()))
            requireExecutionSource(ro, order);
    }

    private boolean requireExecutionSource(RefundOrder ro, Order order) {
        if (ro == null || order == null) throw phaseError();
        if (systemLatePayment(ro, order)) return true;
        if ("SYSTEM".equals(ro.getActorType()) || Integer.valueOf(4).equals(order.getStatus()))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "系统补偿来源证据不足，需核对");
        assertSupportedRefund(order);
        return false;
    }

    /** Shared strict source predicate used by runtime recovery and the exception evidence adapter. */
    public static boolean verifiedSystemLatePayment(RefundOrder r, Order o, PaymentOrder p,
                                                    com.fasterxml.jackson.databind.ObjectMapper json) {
        if (r == null || o == null || p == null || o.getMerchantId() == null || !Integer.valueOf(4).equals(o.getStatus())
                || !Objects.equals(r.getMerchantId(), o.getMerchantId()) || !Objects.equals(p.getMerchantId(), o.getMerchantId())
                || !Objects.equals(r.getOrderNo(), o.getOrderNo()) || !Objects.equals(p.getOrderNo(), o.getOrderNo())
                || blank(p.getPaymentNo()) || !Objects.equals(r.getPaymentNo(), p.getPaymentNo())
                || blank(p.getWxTransactionId()) || blank(p.getMchId()) || p.getAmount() == null || p.getAmount() <= 0
                || !Objects.equals(p.getAmount(), o.getWxpayAmount()) || !java.util.Set.of(1, 3, 4).contains(p.getStatus() == null ? -1 : p.getStatus())
                || !Objects.equals(r.getRefundAmount(), p.getAmount()) || !Objects.equals(r.getWxpayAmount(), p.getAmount())
                || nonzero(r.getCashAmount()) || nonzero(r.getStoredPrincipalAmount()) || nonzero(r.getStoredGiftAmount()) || nonzero(r.getPointAmount())
                || r.getActorId() != null || r.getOperatorId() != null || r.getConfirmedBy() != null || r.getConfirmedAt() != null
                || r.getStartedAt() != null || nonzero(r.getConfirmedCashAmount())
                || r.getSourceKitchenItemId() != null || !blank(r.getOperationNamespace()) || !blank(r.getIdempotencyKeyHash()) || !blank(r.getRequestHash())
                || !Objects.equals(r.getRefundNo(), "R" + sha256Hex(o.getMerchantId() + ":" + o.getOrderNo() + ":LATE:" + p.getPaymentNo()).substring(0, 20))) return false;
        if (blank(r.getActorType())) return blank(r.getRequestSnapshot());
        if (!"SYSTEM".equals(r.getActorType())) return false;
        try {
            var v = json.readTree(r.getRequestSnapshot());
            return v != null && v.isObject() && v.path("evidenceVersion").isIntegralNumber()
                    && v.path("evidenceVersion").asInt() == 1 && "LATE_PAYMENT".equals(v.path("source").asText())
                    && o.getMerchantId().toString().equals(v.path("merchantId").asText())
                    && o.getOrderNo().equals(v.path("orderNo").asText()) && p.getPaymentNo().equals(v.path("paymentNo").asText())
                    && p.getWxTransactionId().equals(v.path("transactionId").asText()) && p.getMchId().equals(v.path("mchId").asText())
                    && v.path("amount").isIntegralNumber() && v.path("amount").canConvertToLong()
                    && p.getAmount() == v.path("amount").asLong(-1);
        } catch (Exception invalid) { return false; }
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static boolean nonzero(Long value) { return value != null && value != 0; }
    private record SystemAccess(Integer version) {}

    private RefundPlanView planView(RefundOrder ro) {
        String refundNo = ro.getRefundNo();
        List<RefundPlanItem> items = refundOrderItemMapper.listOf(ro.getMerchantId(), refundNo).stream()
                .map(x -> new RefundPlanItem(x.getOrderItemId(), x.getQty(), nvl(x.getAmount()))).toList();
        RefundResult result = Integer.valueOf(1).equals(ro.getStatus()) ? resultOf(ro) : null;
        return new RefundPlanView(refundNo, ro.getOrderNo(), snapshotTableId(ro.getRequestSnapshot()),
                ro.getPlanVersion() == null ? 1 : ro.getPlanVersion(), ro.getExecutionPhase(), ro.getStatus(),
                nvl(ro.getRefundAmount()), nvl(ro.getWxpayAmount()), nvl(ro.getStoredPrincipalAmount()),
                nvl(ro.getStoredGiftAmount()), nvl(ro.getPointAmount()), nvl(ro.getCashAmount()), items,
                ro.getSourceKitchenItemId(), parseTouchedIds(ro.getRequestSnapshot()), ro.getConfirmedCashAmount(),
                ro.getConfirmedAt(), result, displayedChannel(ro), ro.getRefundedAt(),
                ro.getPointRecoveryState(), ro.getPointEarnDue(), ro.getPointEarnBack());
    }

    public com.dining.saas.common.PageResult<RefundPlanView> listPlans(String phase, long page, long pageSize) {
        var scope = requireReadScope();
        if (page < 1 || pageSize < 1 || pageSize > 100 || page > Long.MAX_VALUE / pageSize) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数错误");
        }
        if (phase != null && !phase.isBlank() && !List.of("PREPARED", "HANDOVER_PENDING", "CONFIRMED",
                "COMPLETED", "CANCELLED", "FAILED").contains(phase)) {
            throw new BizException(ResultCode.PARAM_ERROR, "退款阶段错误");
        }
        LambdaQueryWrapper<RefundOrder> q = new LambdaQueryWrapper<RefundOrder>()
                .eq(RefundOrder::getMerchantId, TenantContext.getTenantId())
                .eq(RefundOrder::getActorId, UserContext.getUserId()).eq(RefundOrder::getActorType, actorType())
                .in(RefundOrder::getExecutionPhase, phase == null || phase.isBlank()
                        ? List.of("PREPARED", "HANDOVER_PENDING", "CONFIRMED") : List.of(phase))
                .orderByAsc(RefundOrder::getCreatedAt).orderByAsc(RefundOrder::getId);
        // Parent order and shop are checked before COUNT and pagination, including ALL.
        String parent = "EXISTS (SELECT 1 FROM `order` scope_o JOIN shop scope_s ON scope_s.id=scope_o.shop_id "
                + "AND scope_s.merchant_id=scope_o.merchant_id WHERE scope_o.order_no=refund_order.order_no "
                + "AND scope_o.merchant_id=refund_order.merchant_id AND scope_o.merchant_id={0} "
                + "AND (scope_o.session_id IS NULL OR EXISTS (SELECT 1 FROM dining_session scope_ds "
                + "WHERE scope_ds.id=scope_o.session_id AND scope_ds.merchant_id=scope_o.merchant_id "
                + "AND scope_ds.shop_id=scope_o.shop_id))";
        List<Object> args = new ArrayList<>(); args.add(TenantContext.getTenantId());
        if (scope.mode() == com.dining.saas.security.ShopScope.Mode.NONE) parent += " AND 1=0";
        else if (scope.mode() == com.dining.saas.security.ShopScope.Mode.SET) {
            List<String> params = new ArrayList<>();
            for (Long shop : new java.util.TreeSet<>(scope.shopIds())) {
                params.add("{" + args.size() + "}"); args.add(shop);
            }
            parent += " AND scope_o.shop_id IN (" + String.join(",", params) + ")";
        }
        q.apply(parent + ")", args.toArray());
        var result = refundOrderMapper.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<RefundOrder>(page, pageSize), q);
        return com.dining.saas.common.PageResult.of(page, pageSize, result.getTotal(), result.getRecords().stream()
                .map(this::planView).toList());
    }

    private RefundOrder lockOwnedPlan(String refundNo, int version) {
        var scope = scopes.requireWrite("order:refund");
        RefundOrder before = requirePlan(refundNo, scope);
        requireOrderScope(orderMapper.lockByOrderNo(before.getOrderNo()), scope);
        RefundOrder ro = refundOrderMapper.lockByRefundNo(refundNo);
        requireOwner(ro);
        if (version <= 0 || !Objects.equals(ro.getPlanVersion(), version)) {
            throw new BizException(ResultCode.PARAM_ERROR, "退款计划版本不匹配");
        }
        return ro;
    }

    private RefundOrder requirePlan(String refundNo, com.dining.saas.security.ShopScope scope) {
        RefundOrder ro = refundOrderMapper.findByRefundNo(refundNo);
        requireOwner(ro);
        requireOrderScope(orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, ro.getOrderNo())), scope);
        return ro;
    }

    private com.dining.saas.security.ShopScope requireReadScope() {
        var scope = scopes.resolve(UserContext.get());
        requireActor();
        return scope;
    }

    private void requireOrderScope(Order order, com.dining.saas.security.ShopScope scope) {
        if (order == null || !Objects.equals(order.getMerchantId(), TenantContext.getTenantId())
                || shopMapper.selectById(order.getShopId()) == null)
            throw new BizException(ResultCode.FORBIDDEN, "订单不存在或不可见");
        scope.require(order.getShopId());
        if (order.getSessionId() != null) {
            DiningSession session = sessionMapper.selectById(order.getSessionId());
            if (session == null || !Objects.equals(session.getShopId(), order.getShopId()))
                throw new BizException(ResultCode.FORBIDDEN, "订单会话归属不一致");
        }
    }

    private void requireOwner(RefundOrder ro) {
        if (ro == null || !Objects.equals(ro.getMerchantId(), TenantContext.getTenantId())
                || !Objects.equals(ro.getActorId(), UserContext.getUserId())
                || !Objects.equals(ro.getActorType(), actorType())) {
            throw new BizException(ResultCode.FORBIDDEN, "退款计划不存在或不可见");
        }
    }

    private void verifyBinding(RefundOrder ro, String canonical) {
        requireOwner(ro);
        if (!Objects.equals(ro.getRequestHash(), sha256Hex(canonical))) {
            throw new BizException(ResultCode.PARAM_ERROR, "幂等键已绑定其他请求内容");
        }
    }

    private void requireActor() {
        var u = UserContext.get();
        if (u == null || u.getUserId() == null || u.getTokenType() == null
                || (u.getTokenType() != com.dining.saas.security.TokenType.ADMIN
                && u.getTokenType() != com.dining.saas.security.TokenType.ADMIN_IMPERSONATE)) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (!u.hasPermission("order:refund")) throw new BizException(ResultCode.FORBIDDEN);
    }

    private String actorType() {
        var u = UserContext.get();
        return u == null || u.getTokenType() == null ? "unknown" : u.getTokenType().name().toLowerCase(java.util.Locale.ROOT);
    }

    private void requireKey(String key) {
        if (key == null || key.isBlank()) throw new BizException(ResultCode.PARAM_MISSING, "缺少幂等键");
    }

    private void validateRequest(RefundRequest req) {
        if (req == null || req.orderNo() == null || req.orderNo().isBlank()) throw new BizException(ResultCode.PARAM_MISSING, "缺少orderNo");
        if (req.refundAmount() != null && req.items() != null && !req.items().isEmpty()) throw new BizException(ResultCode.PARAM_ERROR, "金额与明细不能混用");
        if (req.refundAmount() != null && req.refundAmount() <= 0) throw new BizException(ResultCode.PARAM_ERROR, "退款金额必须为正整数");
        var ids = new java.util.HashSet<Long>();
        if (req.items() != null) for (RefundLine x : req.items()) {
            if (x == null || x.orderItemId() == null || x.qty() == null || x.qty() <= 0 || !ids.add(x.orderItemId())) {
                throw new BizException(ResultCode.PARAM_ERROR, "退款行必须唯一且数量为正整数");
            }
        }
    }

    private String canonicalRequest(RefundRequest req, String namespace) {
        validateRequest(req);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("mode", req.refundAmount() != null ? "AMOUNT" : req.items() == null || req.items().isEmpty() ? "FULL" : "ITEMS");
        input.put("orderNo", req.orderNo());
        input.put("items", req.items() == null ? null : req.items().stream()
                .sorted(java.util.Comparator.comparing(RefundLine::orderItemId)).toList());
        input.put("refundAmount", req.refundAmount()); input.put("reason", trimReason(req.reason()));
        return json(input);
    }

    private String trimReason(String reason) { return reason == null ? "" : reason.trim(); }

    private String json(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception e) { throw new BizException(ResultCode.SYSTEM_ERROR, "退款快照无法保存"); }
    }

    private Long snapshotTableId(String snapshot) {
        try {
            var table=objectMapper.readTree(snapshot).path("tableId");
            return table.isNull() || table.isMissingNode() ? null : table.asLong();
        } catch (Exception e) { throw new BizException(ResultCode.SYSTEM_ERROR,"退款桌台快照不可读"); }
    }

    private List<Long> parseTouchedIds(String snapshot) {
        if (snapshot == null) return List.of();
        try {
            List<Long> out = new ArrayList<>();
            for (var id : objectMapper.readTree(snapshot).path("touchedItemIds")) out.add(id.asLong());
            return out;
        } catch (Exception e) { throw new BizException(ResultCode.SYSTEM_ERROR, "退款映射快照不可读"); }
    }

    private void auditPlan(RefundOrder ro, String action, boolean confirmed) {
        var audit = new com.dining.saas.module.account.entity.AdminOperationLog();
        audit.setId(idGenerator.nextId()); audit.setUserId(UserContext.getUserId());
        audit.setModule("refund"); audit.setAction(action); audit.setTargetType("refund_order"); audit.setTargetId(ro.getId());
        audit.setAfterJson(json(Map.of("refundNo", ro.getRefundNo(), "cashAmount", nvl(ro.getCashAmount()),
                "actorType", actorType(), "confirmed", confirmed)));
        if (operationLogMapper.insert(audit) != 1 && action.startsWith("system_refund_"))
            throw new BizException(ResultCode.BIZ_ERROR, "系统退款操作审计写入失败");
    }

    private BizException phaseError() { return new BizException(ResultCode.ORDER_STATUS_INVALID, "退款计划状态不允许该操作"); }

    private String displayedChannel(RefundOrder ro) {
        return nvl(ro.getWxpayAmount()) > 0 && Integer.valueOf(1).equals(ro.getStatus()) && ro.getChannelConfirmedAt() == null
                ? "LEGACY_UNVERIFIED" : ro.getChannelStatus();
    }

    private RefundResult resultOf(RefundOrder ro) {
        return new RefundResult(ro.getRefundNo(), nvl(ro.getRefundAmount()), nvl(ro.getWxpayAmount()),
                nvl(ro.getStoredPrincipalAmount()), nvl(ro.getStoredGiftAmount()), nvl(ro.getPointAmount()),
                nvl(ro.getPointEarnBack()), nvl(ro.getCashAmount()), ro.getStatus(), displayedChannel(ro),
                ro.getRefundedAt(), ro.getPointRecoveryState(), ro.getPointEarnDue());
    }

    private RefundResult executeConfirmed(String refundNo) {
        RefundOrder ro = refundOrderMapper.findByRefundNo(refundNo);
        if (Integer.valueOf(1).equals(ro.getStatus())) return resultOf(ro);
        if (!canExecute(ro)) throw phaseError();
        if (nvl(ro.getWxpayAmount()) == 0) return refundTransaction().execute(tx -> completeRefundTx(refundNo));
        reconcileExternal(refundNo, false);
        return resultOf(refundOrderMapper.findByRefundNo(refundNo));
    }

    /** Explicit staff refresh is query-only, with the same actor/tenant/shop binding as the plan. */
    public RefundPlanView refreshPlan(String refundNo) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Refund refresh cannot inherit a transaction across the gateway");
        RefundOrder ro = refundTransaction().execute(tx -> lockRefreshPlan(refundNo));
        if (nvl(ro.getWxpayAmount()) > 0 && (canExecute(ro) || Integer.valueOf(1).equals(ro.getStatus())
                || "FAILED".equals(ro.getExecutionPhase()))) reconcileExternal(refundNo, true);
        return getPlan(refundNo);
    }

    private RefundOrder lockRefreshPlan(String refundNo) {
        var scope = scopes.requireWrite("order:refund");
        RefundOrder before = requirePlan(refundNo, scope);
        // Match observation's session -> order -> refund lock order, after the live actor lock.
        requireOrderScope(sessionOrders.lock(before.getOrderNo()), scope);
        RefundOrder locked = refundOrderMapper.lockByRefundNo(refundNo);
        requireOwner(locked);
        if (!Objects.equals(before.getOrderNo(), locked.getOrderNo())) throw phaseError();
        return locked;
    }

    private void reconcileExternal(String refundNo, boolean queryOnly) {
        reconcileExternal(refundNo, queryOnly, null);
    }

    private void reconcileExternal(String refundNo, boolean queryOnly, SystemAccess system) {
        if (system != null) refundTransaction().execute(tx -> lockSystemPlan(refundNo, system.version(), !queryOnly));
        RefundOrder before = refundOrderMapper.findByRefundNo(refundNo);
        PaymentOrder po = paymentOrderMapper.findByPaymentNo(before.getPaymentNo());
        if (po == null || !Objects.equals(po.getMerchantId(), before.getMerchantId())
                || !Objects.equals(po.getOrderNo(), before.getOrderNo())) throw phaseError();
        MerchantPayConfig cfg = payConfigService.forOriginalPayment(po);
        if (!Objects.equals(cfg.getMchId(), po.getMchId())) throw new BizException(ResultCode.BIZ_ERROR, "原商户支付配置不匹配");
        boolean first = !queryOnly && refundTransaction().execute(tx -> {
            if (system != null) lockSystemPlan(refundNo, system.version(), true);
            Order order = sessionOrders.lock(before.getOrderNo());
            RefundOrder locked = refundOrderMapper.lockByRefundNo(refundNo);
            requireSendSource(locked, order);
            if (!Integer.valueOf(0).equals(locked.getStatus()) || !canExecute(locked)) return false;
            // Persist the send intent before network: an interrupted first call is thereafter queried by the same number.
            return refundOrderMapper.claimInitialSend(refundNo) == 1;
        });
        try {
            RefundChannelResult observation;
            if (first) observation = PaymentRouting.refund(wxPayGateway,cfg, decryptPrivateKey(cfg),
                    new WxPayGateway.RefundApply(po.getPaymentNo(), refundNo, "订单退款", refundNotifyUrl(cfg.getNotifyToken()),
                            po.getAmount(), nvl(before.getWxpayAmount()), po.getWxTransactionId()));
            else {
                try { observation = PaymentRouting.queryRefund(wxPayGateway,cfg, decryptPrivateKey(cfg), refundNo); }
                catch (WxPayGateway.WxPayException missing) {
                    if (queryOnly || !missing.confirmedNotFound(cfg.getMchId(), refundNo)
                            || !Integer.valueOf(0).equals(before.getStatus())) throw missing;
                    // A missing query is a new send decision; recheck revocation and the original obligation first.
                    refundTransaction().execute(tx -> {
                        if (system != null) lockSystemPlan(refundNo, system.version(), true);
                        Order order = sessionOrders.lock(before.getOrderNo());
                        RefundOrder current = refundOrderMapper.lockByRefundNo(refundNo);
                        requireSendSource(current, order);
                        if (!Integer.valueOf(0).equals(current.getStatus()) || !canExecute(current)) throw phaseError();
                        return null;
                    });
                    observation = PaymentRouting.refund(wxPayGateway,cfg, decryptPrivateKey(cfg),
                            new WxPayGateway.RefundApply(po.getPaymentNo(), refundNo, "订单退款", refundNotifyUrl(cfg.getNotifyToken()),
                                    po.getAmount(), nvl(before.getWxpayAmount()), po.getWxTransactionId()));
                }
            }
            RefundChannelResult finalObservation = observation;
            refundTransaction().execute(tx -> {
                if (system != null) lockSystemPlan(refundNo, system.version(), false);
                else if (queryOnly) lockRefreshPlan(refundNo);
                return observeChannelTx(refundNo, finalObservation);
            });
        } catch (WxPayGateway.WxPayException e) {
            // Even a later rejection cannot disprove an earlier timed-out send. Preserve occupation and original number.
            refundTransaction().execute(tx -> {
                if (system != null) lockSystemPlan(refundNo, system.version(), false);
                else if (queryOnly) lockRefreshPlan(refundNo);
                return refundOrderMapper.recordChannelProblem(refundNo, "退款待核对: " + e.getCode());
            });
            log.warn("refund observation unresolved: refundNo={}, code={}", refundNo, e.getCode());
        }
    }

    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public NotifyGateway.ProcessResult observeChannel(String refundNo, RefundChannelResult result) {
        return observeChannelTx(refundNo, result);
    }

    private NotifyGateway.ProcessResult observeChannelTx(String refundNo, RefundChannelResult result) {
        RefundOrder initial = refundOrderMapper.findByRefundNo(refundNo);
        if (initial == null) return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款单不存在: " + refundNo);
        Order order = sessionOrders.lock(initial.getOrderNo());
        RefundOrder ro = refundOrderMapper.lockByRefundNo(refundNo);
        PaymentOrder po = paymentOrderMapper.findByPaymentNo(ro.getPaymentNo());
        if (po == null || !Objects.equals(po.getMerchantId(), ro.getMerchantId())
                || !Objects.equals(po.getOrderNo(), ro.getOrderNo()) || nvl(ro.getCashAmount()) > 0)
            return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "原支付与退款不匹配");
        result.requireMatch(refundNo, po.getPaymentNo(), po.getWxTransactionId(), po.getMchId(), nvl(ro.getWxpayAmount()), nvl(po.getAmount()));
        if (ro.getWxRefundId() != null && !Objects.equals(ro.getWxRefundId(), result.refundId())) {
            refundOrderMapper.recordChannelProblem(refundNo, "CHANNEL_CONFLICT: refund_id changed");
            return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "原退款受理号不匹配");
        }
        if (Integer.valueOf(1).equals(ro.getStatus()) && result.source() == RefundChannelResult.Source.APPLY
                && systemLatePayment(ro, order)) {
            // A job/callback may finish the same obligation before its earlier apply response arrives.
            return new NotifyGateway.ProcessResult(NotifyGateway.P_DUP, null);
        }
        if (Integer.valueOf(1).equals(ro.getStatus()) || Integer.valueOf(2).equals(ro.getStatus())) {
            boolean same = Integer.valueOf(1).equals(ro.getStatus()) ? result.confirmedSuccess() : "CLOSED".equals(result.channelStatus());
            if (!same) refundOrderMapper.recordChannelProblem(refundNo, "CHANNEL_CONFLICT: " + result.source() + ":" + result.channelStatus());
            else if (Integer.valueOf(1).equals(ro.getStatus()) && ro.getChannelConfirmedAt() == null) {
                refundOrderMapper.recordHistoricalObservation(refundNo, json(result));
                // The user-approved waiver may annotate unprovable legacy receipts, never replay their flows.
                if (ro.getPointRecoveryState() == null && order.getRewardSnapshotJson() == null) {
                    Recovery legacy = rewardRecovery(order, ro);
                    if ("WAIVED_LEGACY".equals(legacy.state())) {
                        RefundOrder annotation = new RefundOrder(); annotation.setId(ro.getId());
                        annotation.setMerchantId(ro.getMerchantId()); annotation.setPointRecoveryState(legacy.state());
                        annotation.setPointRecoveryJson(legacy.evidence());
                        if (refundOrderMapper.updateById(annotation) != 1) throw new BizException(ResultCode.BIZ_ERROR, "历史退款豁免记录失败");
                    }
                }
            }
            // Historical success does not authorize replay of local assets; retain the old ledger for reconciliation.
            return new NotifyGateway.ProcessResult(same ? NotifyGateway.P_DUP : NotifyGateway.P_FAIL, same ? null : "退款终态冲突，保留原账待核对");
        }
        requireExecutionSource(ro, order);
        if (MoneyMath.add(nvl(ro.getWxpayAmount()), nvl(ro.getCashAmount()), nvl(ro.getStoredPrincipalAmount()),
                nvl(ro.getStoredGiftAmount()), nvl(ro.getPointAmount())) != nvl(ro.getRefundAmount()))
            throw new BizException(ResultCode.BIZ_ERROR, "退款计划金额不守恒，待核对");
        if (!canExecute(ro)) return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款计划尚未确认");
        String status = result.source() == RefundChannelResult.Source.APPLY ? "PROCESSING" : result.channelStatus();
        LocalDateTime observedAt = LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (refundOrderMapper.recordObservation(refundNo, status, result.evidenceJson(objectMapper, observedAt), result.refundId(),
                result.confirmedSuccess() ? result.successTime() : null) != 1)
            throw new BizException(ResultCode.BIZ_ERROR, "退款观察写入失败");
        if (result.confirmedSuccess()) completeRefundTx(refundNo);
        else if (result.source() != RefundChannelResult.Source.APPLY && "CLOSED".equals(status))
            refundOrderMapper.markFailedFromProcessing(refundNo, "渠道已关闭，本地资产未执行");
        return new NotifyGateway.ProcessResult(NotifyGateway.P_DONE, null);
    }

    private boolean canExecute(RefundOrder ro) {
        return ro != null && ("CONFIRMED".equals(ro.getExecutionPhase())
                || ("LEGACY".equals(ro.getExecutionPhase()) && nvl(ro.getCashAmount()) == 0 && nvl(ro.getWxpayAmount()) > 0));
    }

    /**
     * 阶段 1（事务 A）：行锁 → 校验 → 计算分摊 → 预占退款单（status=0）+ 行快照。
     *
     * <p>提交后额度即被预占（sumRefundedIncludingPending 计 0），并发第二笔
     * 退款在锁内看到的是含本笔的余额 —— 超退在入口就被拒绝。
     */
    private RefundPlan prepareRefundTx(RefundRequest req, String idemKey, boolean leavePrepared,
                                       String namespace, Long sourceKitchenItemId, String canonical, List<Long> touched,
                                       com.dining.saas.security.ShopScope scope) {
        requireActor();
        requireKey(idemKey);
        validateRequest(req);
        RefundOrder bound = refundOrderMapper.findBinding(TenantContext.getTenantId(), namespace, sha256Hex(idemKey));
        if (bound != null) {
            verifyBinding(bound, canonical);
            Order oldOrder = orderMapper.lockByOrderNo(bound.getOrderNo());
            requireOrderScope(oldOrder, scope);
            assertSupportedRefund(oldOrder);
            if (!leavePrepared && nvl(bound.getCashAmount()) > 0) throw phaseError();
            if (!leavePrepared && Integer.valueOf(2).equals(bound.getStatus())) throw phaseError();
            return new RefundPlan(oldOrder, bound.getRefundNo(), bound.getPaymentNo(), nvl(bound.getRefundAmount()),
                    nvl(bound.getWxpayAmount()), nvl(bound.getStoredPrincipalAmount()), nvl(bound.getStoredGiftAmount()),
                    nvl(bound.getPointAmount()), nvl(bound.getCashAmount()), List.of());
        }
        Order order = orderMapper.lockByOrderNo(req.orderNo());
        requireOrderScope(order, scope);
        // A matching request may have committed while this transaction waited for the order lock.
        bound = refundOrderMapper.findBinding(TenantContext.getTenantId(), namespace, sha256Hex(idemKey));
        if (bound != null) {
            verifyBinding(bound, canonical);
            if (!leavePrepared && (nvl(bound.getCashAmount()) > 0 || Integer.valueOf(2).equals(bound.getStatus()))) throw phaseError();
            return new RefundPlan(order, bound.getRefundNo(), bound.getPaymentNo(), nvl(bound.getRefundAmount()),
                    nvl(bound.getWxpayAmount()), nvl(bound.getStoredPrincipalAmount()), nvl(bound.getStoredGiftAmount()),
                    nvl(bound.getPointAmount()), nvl(bound.getCashAmount()), List.of());
        }
        if (refundOrderMapper.findByRefundNo(deriveRefundNo(order, idemKey)) != null) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "历史退款请求缺少可信绑定，请核对原记录");
        }
        assertSupportedRefund(order);
        String refundNo = "R" + sha256Hex(order.getMerchantId() + ":" + namespace + ":" + idemKey).substring(0, 24);
        if (order.getStatus() == null || order.getStatus() == 0 || order.getStatus() >= 4) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "该订单状态不允许退款");
        }

        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId()));

        long alreadyRefunded = refundOrderMapper.sumRefundedIncludingPending(req.orderNo());
        long refundable = nvl(order.getPayAmount()) - alreadyRefunded;
        if (refundable <= 0) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID, "该订单已全额退款");
        }

        // R05：行统一校验 + R13 累计金额；人工金额路径不碰行
        List<RefundOrderItem> snapshots = List.of();
        long refundTotal;
        if (req.refundAmount() != null) {
            refundTotal = req.refundAmount();
        } else {
            snapshots = calcAndValidateLines(order.getId(), req.items(), pays, order);
            if (req.items() == null || req.items().isEmpty()) {
                // 整单退 = 退掉订单剩余可退额：金额以订单级 refundable 为准
                // （整单尾差/不落行的优惠不在行上），行快照只负责把各行剩余份额记平。
                // 不能再取 payAmount —— 有过部分退款的单会被下面的上限检查直接拒掉
                refundTotal = refundable;
            } else {
                refundTotal = snapshots.stream().mapToLong(RefundOrderItem::getAmount).sum();
            }
        }
        if (refundTotal <= 0) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID, "退款金额必须大于 0");
        }
        if (refundTotal > refundable) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                    "退款金额超出可退范围，最多可退 " + refundable + " 分");
        }

        /* ---------- 分摊（R03：渠道上限计入处理中预占） ---------- */
        long[] split = allocate(order, req.orderNo(), pays, refundTotal);
        long wx = split[CH_WXPAY];
        long principal = split[CH_PRINCIPAL];
        long gift = split[CH_GIFT];
        long point = split[CH_POINT];
        long cash = split[CH_CASH];
        if (!leavePrepared) {
            if (cash > 0) throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "现金退款必须先创建退款计划并确认交付");
        }

        // 守恒校验：分摊结果必须恰好等于应退总额
        if (MoneyMath.add(wx, principal, gift, point, cash) != refundTotal) {
            throw new BizException(ResultCode.SYSTEM_ERROR,
                    "退款分摊不平，拒绝执行：应退=" + refundTotal
                            + " 分摊=" + MoneyMath.add(wx, principal, gift, point, cash));
        }

        String paymentNo = null;
        if (wx > 0) {
            PaymentOrder po = requireWechatEvidence(order);
            paymentNo = po.getPaymentNo();
        }

        /* ---------- 预占退款单（R04：先落库，再谈外部） ---------- */
        RefundOrder ro = new RefundOrder();
        ro.setId(idGenerator.nextId());
        ro.setMerchantId(order.getMerchantId());
        ro.setOrderNo(req.orderNo());
        ro.setRefundNo(refundNo);
        ro.setPaymentNo(paymentNo == null ? "" : paymentNo);
        ro.setRefundAmount(refundTotal);
        ro.setWxpayAmount(wx);
        ro.setCashAmount(cash);
        ro.setStoredPrincipalAmount(principal);
        ro.setStoredGiftAmount(gift);
        ro.setPointAmount(point);
        ro.setReason(trimReason(req.reason()));
        ro.setStatus(0);
        ro.setOperationNamespace(namespace);
        ro.setIdempotencyKeyHash(sha256Hex(idemKey == null ? canonicalRequest(req, namespace) : idemKey));
        ro.setActorType(actorType());
        ro.setActorId(UserContext.getUserId());
        Map<String, Object> snapshot = new LinkedHashMap<>();
        try { snapshot.put("intent", objectMapper.readTree(canonical)); }
        catch (Exception e) { throw new BizException(ResultCode.SYSTEM_ERROR,"退款意图快照不可读"); }
        snapshot.put("resolvedItems", snapshots.stream()
                .map(x -> new RefundPlanItem(x.getOrderItemId(), x.getQty(), nvl(x.getAmount()))).toList());
        if (sourceKitchenItemId == null) {
            touched = snapshots.stream().flatMap(x -> kitchenItemMapper.byOrderItem(x.getOrderItemId()).stream())
                    .map(com.dining.saas.module.kitchen.entity.KitchenOrderItem::getId).distinct().sorted().toList();
        }
        snapshot.put("touchedItemIds", touched); snapshot.put("tableId", order.getTableId());
        ro.setRequestSnapshot(json(snapshot));
        ro.setRequestHash(sha256Hex(canonical));
        ro.setPlanVersion(1);
        ro.setExecutionPhase(leavePrepared ? "PREPARED" : "CONFIRMED");
        if (!leavePrepared) {
            ro.setConfirmedCashAmount(0L); ro.setConfirmedBy(UserContext.getUserId()); ro.setConfirmedAt(LocalDateTime.now());
        }
        ro.setSourceKitchenItemId(sourceKitchenItemId);
        var cu = UserContext.get();
        ro.setOperatorId(cu == null ? null : cu.getUserId());
        refundOrderMapper.insert(ro);
        auditPlan(ro, "refund_plan_prepared", false);

        for (RefundOrderItem snap : snapshots) {
            RefundOrderItem row = new RefundOrderItem();
            row.setId(idGenerator.nextId());
            row.setMerchantId(order.getMerchantId());
            row.setRefundNo(refundNo);
            row.setOrderItemId(snap.getOrderItemId());
            row.setQty(snap.getQty());
            row.setAmount(snap.getAmount());
            refundOrderItemMapper.insert(row);
        }

        log.info("refund prepared: orderNo={}, refundNo={}, total={} (wx={}, p={}, g={}, point={}, cash={})",
                req.orderNo(), refundNo, refundTotal, wx, principal, gift, point, cash);
        return new RefundPlan(order, refundNo, paymentNo, refundTotal, wx, principal, gift, point, cash,
                snapshots);
    }

    /**
     * 阶段 3（事务 B）：0→1 完成闸门 + 本地动账。
     *
     * <p>三处共用：受理侧、退款回调（N02）、重试任务。闸门保证动账只发生一次；
     * 事务 B 内再取一次订单行锁，串行化同单的动账段，累计差额法才可靠。
     */
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public RefundResult completeRefund(String refundNo) {
        return completeRefundTx(refundNo);
    }

    private RefundResult completeRefundTx(String refundNo) {
        RefundOrder ro = refundOrderMapper.findByRefundNo(refundNo);
        if (ro == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单不存在：" + refundNo);
        }
        if (Integer.valueOf(2).equals(ro.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "退款单已失败：" + refundNo);
        }
        Order original = sessionOrders.lock(ro.getOrderNo());
        ro = refundOrderMapper.lockByRefundNo(refundNo);
        boolean systemLate = requireExecutionSource(ro, original);
        if (Integer.valueOf(1).equals(ro.getStatus())) return resultOf(ro);
        if (!Integer.valueOf(1).equals(ro.getStatus()) && !canExecute(ro)) throw phaseError();
        LocalDateTime localCompletedAt = LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        LocalDateTime businessAt = nvl(ro.getWxpayAmount()) > 0 ? ro.getChannelConfirmedAt()
                : nvl(ro.getCashAmount()) > 0 ? ro.getConfirmedAt() : localCompletedAt;
        if (businessAt == null) throw new BizException(ResultCode.BIZ_ERROR, "退款缺少可信业务完成时间");
        String localEvidence = nvl(ro.getWxpayAmount()) > 0 ? null : json(Map.of(
                "evidenceVersion", 2, "source", nvl(ro.getCashAmount()) > 0 ? "CASH_CONFIRMATION" : "LOCAL",
                "successTime", businessAt.toString(), "observedAt", localCompletedAt.toString(),
                "localCompletedAt", localCompletedAt.toString()));
        // 完成闸门要求可信 QUERY/NOTIFY SUCCESS；受理号本身不构成成功。
        if (refundOrderMapper.markSucceeded(refundNo, null, businessAt, localEvidence) == 0) {
            if (Integer.valueOf(1).equals(refundOrderMapper.findByRefundNo(refundNo).getStatus())) {
                // 已完成：幂等回放
                return resultOf(refundOrderMapper.findByRefundNo(refundNo));
            }
            throw new BizException(ResultCode.BIZ_ERROR,
                    "退款单尚未取得可信成功结果，暂不能入账：" + refundNo);
        }
        ro = refundOrderMapper.findByRefundNo(refundNo);

        // 动账段串行化（R13 累计差额的前提）
        Order order = orderMapper.lockByOrderNo(ro.getOrderNo());

        if (systemLate) {
            // Cancellation already released local assets. Only the original late WeChat receipt is compensated.
            if (!systemLatePayment(ro, order)) throw new BizException(ResultCode.ORDER_STATUS_INVALID, "系统补偿来源已变化");
            RefundOrder receipt = new RefundOrder(); receipt.setId(ro.getId()); receipt.setMerchantId(ro.getMerchantId());
            receipt.setPointBack(0L); receipt.setPointEarnBack(0L); receipt.setGrowthBack(0);
            receipt.setPointEarnDue(0L); receipt.setPointRecoveryState("NOT_REQUIRED");
            receipt.setPointRecoveryJson(json(Map.of("source", "LATE_PAYMENT", "localAssets", "CANCELLED_ORDER_UNCHANGED")));
            receipt.setCompletionResult(json(new RefundResult(refundNo, nvl(ro.getRefundAmount()), nvl(ro.getWxpayAmount()),
                    0, 0, 0, 0, 0, 1, ro.getChannelStatus(), ro.getRefundedAt(), "NOT_REQUIRED", 0L)));
            if (refundOrderMapper.updateById(receipt) != 1) throw new BizException(ResultCode.BIZ_ERROR, "系统补偿完成回执写入失败");
            return resultOf(refundOrderMapper.findByRefundNo(refundNo));
        }

        // R5：会话累计扣减（净额口径：¥36 退 ¥32 → 会话显示 ¥4）。
        // 仅未取消订单——取消单的金额在 OrderService.cancelInternal 已冲正，
        // 迟到支付的补偿退款（订单已取消）不再重复扣。幂等回放在上方闸门提前返回。
        if (order.getSessionId() != null && !Integer.valueOf(4).equals(order.getStatus())) {
            sessionMapper.addTotal(order.getSessionId(), -nvl(ro.getRefundAmount()));
        }

        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId()));

        /* ---------- 1. 储值：退回余额 + 记流水 ---------- */
        long principal = nvl(ro.getStoredPrincipalAmount());
        long gift = nvl(ro.getStoredGiftAmount());
        if (principal > 0 || gift > 0) {
            if (order.getMemberId() == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "非会员订单没有储值可退");
            }
            if (storedAccountMapper.refundBack(order.getMerchantId(), order.getMemberId(), principal, gift) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "退款储值账户写入失败");
            recordFlow(order.getMerchantId(), order.getMemberId(), refundNo, 3, 1,
                    principal, "退款退回", "REFUND:1:" + refundNo);
            if (gift > 0) {
                recordFlow(order.getMerchantId(), order.getMemberId(), refundNo, 3, 2,
                        gift, "退款退回", "REFUND:2:" + refundNo);
            }
        }

        /* ---------- 2. 行标记（R13：原子累加快照） ---------- */
        for (RefundOrderItem snap : refundOrderItemMapper.listOf(
                order.getMerchantId(), refundNo)) {
            if (orderItemMapper.addRefunded(snap.getOrderItemId(), snap.getQty(), snap.getAmount()) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "退款明细写入失败");
            // W-OBS-N2：订单侧退款（退款页/回调/重试）同样要划厨房菜，否则后厨
            // 屏幕还挂着已退的菜。KDS 退菜经 apply→本方法在同一事务内到达，
            // 划菜只此一处，refundItem 不得再写
            kitchenServiceProvider.getObject().markRefundedByPricedLine(
                    snap.getOrderItemId(), snap.getQty());
            // 与资金成功同事务登记原快照释放目标；库存实际回补由独立事务执行。
            OrderItem refundedItem = orderItemMapper.selectById(snap.getOrderItemId());
            if (refundedItem == null) throw new BizException(ResultCode.BIZ_ERROR, "退款原订单明细不存在，需核对");
            {
                skuStockOccupation.releaseOnRefund(order.getId(), refundedItem.getSkuId(),
                        snap.getQty() == null ? 0 : snap.getQty());
            }
        }

        /* ---------- 3. 渠道回写（R03：原子累加） ---------- */
        for (OrderPayment p : pays) {
            long back = switch (p.getPayChannel() == null ? 0 : p.getPayChannel()) {
                case CH_WXPAY -> nvl(ro.getWxpayAmount());
                case CH_PRINCIPAL -> nvl(ro.getStoredPrincipalAmount());
                case CH_GIFT -> nvl(ro.getStoredGiftAmount());
                case CH_POINT -> nvl(ro.getPointAmount());
                case CH_CASH -> nvl(ro.getCashAmount());
                default -> 0L;
            };
            if (back > 0) {
                if (orderPaymentMapper.addRefunded(p.getId(), back) != 1) {
                    throw new BizException(ResultCode.REFUND_AMOUNT_INVALID, "渠道退款超过实收金额，已停止本次动账");
                }
            }
        }

        /* ---------- 4. 积分回补（R13 累计差额法） ---------- */
        long pointAmount = nvl(ro.getPointAmount());
        long pointBack = 0;
        if (pointAmount > 0 && order.getMemberId() != null) {
            long used = Math.abs(pointFlowMapper.usedPointsOf(order.getOrderNo()));
            long totalPointPaid = pays.stream()
                    .filter(p -> Integer.valueOf(CH_POINT).equals(p.getPayChannel()))
                    .mapToLong(p -> nvl(p.getAmount()))
                    .sum();
            if (totalPointPaid > 0 && used > 0) {
                OrderPayment pointPay = pays.stream()
                        .filter(p -> Integer.valueOf(CH_POINT).equals(p.getPayChannel()))
                        .findFirst().orElse(null);
                // pays 是渠道回写前的快照，累计要算上本笔
                long cumPointAmt = (pointPay == null ? 0 : nvl(pointPay.getRefundedAmount()))
                        + pointAmount;
                long cumBack = MoneyMath.floorRatio(used, cumPointAmt, totalPointPaid);
                pointBack = Math.max(0, cumBack - refundOrderMapper.sumPointBack(order.getOrderNo()));
                if (pointBack > 0) {
                    pointService.refundToMember(order.getMemberId(), refundNo, pointBack);
                }
            }
        }

        /* Original reward evidence only. Due includes settled shortfall so later refunds never collect old debt. */
        Recovery recovery = rewardRecovery(order, ro);
        long pointEarnBack = recovery.due() == null || recovery.due() == 0 ? 0
                : pointService.clawbackForOrder(order.getMemberId(), order.getOrderNo(), refundNo, recovery.due());
        String recoveryState = recovery.state();
        if ("CALCULATED".equals(recoveryState)) recoveryState = pointEarnBack < recovery.due() ? "SHORTFALL" : "COMPLETED";

        /* ---------- 5. 成长值冲正（R13 累计差额法；与是否用过积分无关） ----------
         * 同样只按已完成退款推进（CR23-005） */
        int growthBack = 0;
        if (order.getMemberId() != null) {
            int earned = growthService.earnedOf(order.getOrderNo());
            if (earned > 0 && nvl(order.getPayAmount()) > 0) {
                long cumRefunded = refundOrderMapper.sumRefunded(order.getOrderNo());
                long cumGrowthBack = MoneyMath.floorRatio(earned, cumRefunded, nvl(order.getPayAmount()));
                growthBack = (int) Math.max(0,
                        cumGrowthBack - refundOrderMapper.sumGrowthBack(order.getOrderNo()));
                if (growthBack > 0) {
                    growthService.refundForOrder(order.getMemberId(), refundNo, growthBack);
                }
            }
        }

        // 实际回补/回收量落库（冲正与对账依据）
        RefundOrder up = new RefundOrder();
        up.setId(ro.getId());
        up.setMerchantId(ro.getMerchantId());
        up.setPointBack(pointBack);
        up.setPointEarnBack(pointEarnBack);
        up.setPointEarnDue(recovery.due());
        up.setPointRecoveryState(recoveryState);
        up.setPointRecoveryJson(recovery.evidence());
        up.setGrowthBack(growthBack);
        up.setCompletionResult(json(new RefundResult(refundNo, nvl(ro.getRefundAmount()), nvl(ro.getWxpayAmount()),
                nvl(ro.getStoredPrincipalAmount()), nvl(ro.getStoredGiftAmount()), nvl(ro.getPointAmount()),
                pointEarnBack, nvl(ro.getCashAmount()), 1, ro.getChannelStatus(), ro.getRefundedAt(), recoveryState, recovery.due())));
        if (refundOrderMapper.updateById(up) != 1) throw new BizException(ResultCode.BIZ_ERROR, "退款回执写入失败");

        /* ---------- 6. 全额退完 → 订单已退款 + 券收回（R08） ----------
         * 只按<b>已完成</b>退款判定（CR23-005）：预占合计用于并发防超退，
         * 但「业务退完了没有」必须看真金白银退出去的钱 —— 另一笔退款还挂着处理中
         * 就把订单置 6 / 作废券 / 取消厨房，等它失败时账面状态已经收不回来 */
        if (refundOrderMapper.sumRefunded(order.getOrderNo())
                >= nvl(order.getPayAmount())) {
            Order oUp = new Order();
            oUp.setId(order.getId());
            oUp.setMerchantId(order.getMerchantId());
            oUp.setStatus(6);
            orderMapper.updateById(oUp);
            couponService.voidForOrder(order.getCouponNo(), order.getOrderNo());
            // 全额退款等同整单作废：厨房单必须同步取消，否则后厨还在做一单
            // 钱已经全退回去的菜（与取消订单同一条铁律）
            kitchenServiceProvider.getObject().cancelByOrder(order.getId());
        }

        log.info("refund completed: orderNo={}, refundNo={}, total={}, pointBack={}, pointEarnBack={}, growthBack={}",
                order.getOrderNo(), refundNo, nvl(ro.getRefundAmount()), pointBack, pointEarnBack,
                growthBack);
        return resultOf(refundOrderMapper.findByRefundNo(refundNo));
    }

    /* ==================== 迟到支付补偿 / 卡壳重试（R02/R04） ==================== */

    /**
     * 已取消订单收到迟到支付：全额原路退回微信（R02 显式补偿，不静默吞钱）。
     * 只预占退款单（status=0），外部退款由 {@link #retryStuck} 任务执行 ——
     * 回调事务里绝不做外部调用。
     */
    @Transactional(rollbackFor = Exception.class)
    public String createLatePaymentRefund(Order order, PaymentOrder po) {
        if (order == null || po == null || blank(po.getPaymentNo()) || blank(po.getMchId()))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "迟到支付缺少可信原交易");
        Order locked = orderMapper.lockByOrderNo(order.getOrderNo());
        if (locked == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }
        if (!Integer.valueOf(4).equals(locked.getStatus())) throw phaseError();
        String refundNo = deriveRefundNo(locked, "LATE:" + po.getPaymentNo());
        RefundOrder existing = refundOrderMapper.findByRefundNo(refundNo);
        if (existing != null) {
            if (!systemLatePayment(existing, locked)) throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原系统补偿来源不匹配");
            return refundNo;
        }
        RefundOrder ro = new RefundOrder();
        ro.setId(idGenerator.nextId());
        ro.setMerchantId(locked.getMerchantId());
        ro.setOrderNo(locked.getOrderNo());
        ro.setRefundNo(refundNo);
        ro.setPaymentNo(po.getPaymentNo());
        if (nvl(po.getAmount()) <= 0 || !Objects.equals(po.getOrderNo(), locked.getOrderNo())
                || !Objects.equals(po.getMerchantId(), locked.getMerchantId())
                || po.getWxTransactionId() == null || po.getWxTransactionId().isBlank()) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"迟到支付缺少可信原交易");
        }
        ro.setRefundAmount(nvl(po.getAmount()));
        ro.setWxpayAmount(nvl(po.getAmount()));
        ro.setCashAmount(0L);
        ro.setStoredPrincipalAmount(0L);
        ro.setStoredGiftAmount(0L);
        ro.setPointAmount(0L);
        ro.setActorType("SYSTEM");
        ro.setActorId(null);
        ro.setRequestSnapshot(json(Map.of("evidenceVersion", 1, "source", "LATE_PAYMENT",
                "merchantId", locked.getMerchantId().toString(), "orderNo", locked.getOrderNo(),
                "paymentNo", po.getPaymentNo(), "transactionId", po.getWxTransactionId(),
                "mchId", po.getMchId(), "amount", po.getAmount())));
        if (!verifiedSystemLatePayment(ro, locked, po, objectMapper))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "迟到支付缺少可信原交易");
        ro.setReason("订单已取消，迟到支付自动退款");
        ro.setExecutionPhase("CONFIRMED");
        ro.setPlanVersion(1);
        ro.setStatus(0);
        if (refundOrderMapper.insert(ro) != 1) throw new BizException(ResultCode.BIZ_ERROR, "系统退款义务写入失败");
        log.warn("★ late payment refund created: orderNo={}, refundNo={}, amount={}",
                locked.getOrderNo(), refundNo, locked.getWxpayAmount());
        return refundNo;
    }

    /**
     * 卡壳退款补跑（R04）：status=0 超过 {@code before} 的单子。
     * 微信分段缺受理凭证 → 用同一 refundNo 重发外部受理；已有凭证 → 直接补完成。
     */
    public void retryStuck(LocalDateTime before) {
        retryScan.tick(TenantContext.getTenantId(), before, refundOrderMapper::stuckUpperId,
                p -> refundOrderMapper.findStuckPage(p.before(), p.afterId(), p.upperId()), RefundOrder::getId,
                ro -> { if (canExecute(ro)) executeConfirmed(ro.getRefundNo()); });
    }

    public void retainRetryTenants(java.util.Collection<Long> active) { retryScan.retainTenants(active); }

    private record Recovery(Long due, String state, String evidence) {}
    private Recovery rewardRecovery(Order order, RefundOrder current) {
        if (order.getMemberId() == null) return new Recovery(0L, "NOT_REQUIRED", null);
        var originalFlow = pointFlowMapper.findByIdempotentKey("POINT:EARN:" + order.getOrderNo());
        Long earned = originalFlow == null ? null : originalFlow.getAmount();
        long external = MoneyMath.add(refundOrderMapper.sumWxpayRefunded(order.getOrderNo()), refundOrderMapper.sumCashRefunded(order.getOrderNo()));
        long total = refundOrderMapper.sumRefunded(order.getOrderNo());
        boolean unknownPrior = refundOrderMapper.countUnknownRewardDue(order.getOrderNo(), current.getRefundNo()) > 0;
        long should;
        String source;
        if (order.getRewardSnapshotJson() != null) {
            try {
                var snapshot = com.dining.saas.module.member.service.OrderRewardSnapshot.read(order.getRewardSnapshotJson());
                if (snapshot.awardedPoints() > 0 && (earned == null || snapshot.awardedPoints() != earned
                        || !Objects.equals(snapshot.earnedFlowId(), originalFlow.getId()))) throw new IllegalArgumentException();
                if (snapshot.awardedPoints() == 0 && originalFlow != null && nvl(earned) != 0) throw new IllegalArgumentException();
                if (unknownPrior) return new Recovery(null, "PENDING_REVIEW", "{\"reason\":\"历史应收/短收缺失\"}");
                should = snapshot.cumulativeDue(external, total);
                source = snapshot.source();
            } catch (RuntimeException invalid) {
                return new Recovery(null, "PENDING_REVIEW", "{\"reason\":\"奖励快照或原流水损坏\"}");
            }
        } else if (earned != null && earned >= 0 && !unknownPrior
                && legacyEquivalentDue(order, earned, external, total) != null) {
            should = legacyEquivalentDue(order, earned, external, total);
            source = "LEGACY_EQUIVALENT";
        } else {
            Map<String,Object> evidence = new LinkedHashMap<>();
            evidence.put("decisionId", "D-AUDIT-LEGACY-REWARD-20261129-01");
            evidence.put("reason", "原赠积分规则或历史应收不可证明，按用户批准仅豁免无据回收");
            evidence.put("earnedFlowId", originalFlow == null ? null : originalFlow.getId()); evidence.put("awardedPoints", earned);
            return new Recovery(null, "WAIVED_LEGACY", json(evidence));
        }
        long due = Math.max(0, should - refundOrderMapper.sumPointEarnDue(order.getOrderNo()));
        return new Recovery(due, due == 0 ? "NOT_REQUIRED" : "CALCULATED", json(Map.of("source", source, "cumulativeDue", should)));
    }

    private Long legacyEquivalentDue(Order order, long earned, long external, long total) {
        long paidExternal = MoneyMath.add(nvl(order.getWxpayAmount()), nvl(order.getCashAmount()));
        long paidTotal = nvl(order.getPayAmount());
        if (paidExternal <= 0 || paidTotal <= 0) return null;
        long a = MoneyMath.floorRatio(earned, Math.min(external, paidExternal), paidExternal);
        long b = MoneyMath.floorRatio(earned, Math.min(total, paidTotal), paidTotal);
        return a == b ? a : null;
    }

    /* ==================== 行校验与金额（R05/R13） ==================== */

    /**
     * 按行计算并校验（R05/R13）：
     * <ol>
     *   <li>行必须属于本订单（再次复核，防止跨单 orderItemId）；</li>
     *   <li>qty 必须为正；同 orderItemId 归并；null = 该行剩余全退；</li>
     *   <li>累计可退 = qty − 已退 − 处理中预占；</li>
     *   <li>行金额 = 累计份额 ⌊payable×累计份数/总份数⌋ − 已退金额 —— 最后一笔补齐尾差。</li>
     * </ol>
     */
    private List<RefundOrderItem> calcAndValidateLines(Long orderId, List<RefundLine> lines,
                                                       List<OrderPayment> pays, Order order) {
        if (lines == null || lines.isEmpty()) {
            // 整单退 = 每行「剩余全退」，走与显式行相同的校验/累计口径：
            // 直接按整行全量做快照的话，部分退款过的行会重复记已退份额，
            // 完成回写时 refund_qty 还会越过本行份数上限
            List<RefundLine> all = new java.util.ArrayList<>();
            for (OrderItem it : orderItemMapper.selectList(
                    new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId))) {
                if (Integer.valueOf(2).equals(it.getStatus())
                        && it.getQty() != null && it.getRefundQty() != null
                        && it.getQty() <= it.getRefundQty()) {
                    continue;   // 已退完的行不再重复快照
                }
                all.add(new RefundLine(it.getId(), null));
            }
            lines = all;
        }

        // 归并同 orderItemId（R05：重复行不再隐式叠加）
        Map<Long, Integer> merged = new LinkedHashMap<>();
        for (RefundLine line : lines) {
            if (line == null || line.orderItemId() == null) {
                throw new BizException(ResultCode.PARAM_MISSING, "退菜行缺少 orderItemId");
            }
            Integer qty = line.qty();
            if (qty != null && qty <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "退菜数量必须大于 0");
            }
            merged.merge(line.orderItemId(), qty == null ? 0 : qty, Integer::sum);
        }

        // 处理中预占（R03/R05）：份数用于剩余校验，金额用于累计份额扣减
        Map<Long, Long> occupied = new LinkedHashMap<>();
        Map<Long, Long> pendingAmount = new LinkedHashMap<>();
        for (RefundOrderItem p : refundOrderItemMapper.pendingQtyOf(order.getOrderNo())) {
            occupied.merge(p.getOrderItemId(), (long) (p.getQty() == null ? 0 : p.getQty()),
                    Long::sum);
            pendingAmount.merge(p.getOrderItemId(), nvl(p.getAmount()), Long::sum);
        }

        List<RefundOrderItem> snaps = new java.util.ArrayList<>();
        for (Map.Entry<Long, Integer> e : merged.entrySet()) {
            OrderItem item = orderItemMapper.selectById(e.getKey());
            if (item == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "订单明细不存在");
            }
            if (!orderId.equals(item.getOrderId())) {
                // R05：退款 A 单时混入 B 单的行 —— 必须拒绝，不能拿来改别人的退菜数量
                throw new BizException(ResultCode.OVER_PERMISSION, "该明细不属于此订单");
            }
            int occupiedQty = occupied.getOrDefault(item.getId(), 0L).intValue()
                    + (item.getRefundQty() == null ? 0 : item.getRefundQty());
            int qty = e.getValue() == 0
                    ? Math.max(0, (item.getQty() == null ? 0 : item.getQty()) - occupiedQty)
                    : e.getValue();
            int remain = (item.getQty() == null ? 0 : item.getQty()) - occupiedQty;
            if (qty > remain) {
                throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                        "退款数量超出可退数量：" + item.getDishNameSnapshot());
            }
            // R13 累计份额：累计金额按「已退 + 预占 + 本次」的份数一次算准；
            // 扣减侧同样要并上预占金额 —— 只减已完成额会把处理中那笔的份额
            // 再记一遍到本笔快照里，行账本因此虚增
            long cumAmount = MoneyMath.floorRatio(nvl(item.getPayableAmount()), (long) occupiedQty + qty,
                    Math.max(1, item.getQty() == null ? 1 : item.getQty()));
            long thisAmount = cumAmount - nvl(item.getRefundedAmount())
                    - pendingAmount.getOrDefault(item.getId(), 0L);
            if (thisAmount < 0) {
                thisAmount = 0;
            }
            if (qty <= 0) {
                continue;   // 剩余全退但该行已无可退份额（整单退合成行/显式 null 行）
            }
            RefundOrderItem s = new RefundOrderItem();
            s.setOrderItemId(item.getId());
            s.setQty(qty);
            s.setAmount(thisAmount);
            snaps.add(s);
        }
        return snaps;
    }

    /* ==================== 按桌退款预览（R1-残2，只读） ==================== */

    /** 预览行：orderItemId 即点明细行 id（页面按桌跨单勾选，归属单由服务端解析） */
    public record TablePreviewLine(Long orderItemId, Integer qty) {
    }

    /** @param manualAmount 手写金额（分）；与 lines 的互斥口径同真实受理（R05） */
    public record TablePreviewRequest(Long tableId,
                                      List<TablePreviewLine> lines,
                                      Long manualAmount) {
    }

    /** 渠道分摊行：paid=该渠道实付合计（可退单），refund=本次分摊 */
    public record ChannelPreview(int channel, long paid, long refund) {
    }

    /** 跨单分组：每张可退单的本次退款额与上限（提交端按单逐张受理） */
    public record OrderPreview(String orderNo, long amount, long cap) {
    }

    public record TableLinePreview(String orderItemId, String orderNo, long amount) {
    }

    public record TablePreviewResult(long amount, long cap,
                                     List<ChannelPreview> channels,
                                     List<TableLinePreview> lines,
                                     List<OrderPreview> orders) {
    }

    /**
     * 按桌预览（只读，不动任何账）：按最近会话把勾选行归到各自的订单，
     * 金额（R13 累计口径）、可退上限、渠道分摊与真实受理完全同一套算法 ——
     * 页面「UI 不自己算钱」由它兜底。手写金额只做上限校验，
     * 分摊仅单可退单时给出（跨单手写无法映射到受理单，由提交端拒绝）。
     */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public TablePreviewResult previewTable(TablePreviewRequest req) {
        var scope = requireReadScope();
        if (req == null || req.tableId() == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：tableId");
        }
        if (req.manualAmount() != null && (req.manualAmount() <= 0
                || (req.lines() != null && !req.lines().isEmpty()))) {
            throw new BizException(ResultCode.PARAM_ERROR, "人工退款金额必须大于0，且不能同时选择明细");
        }

        var table = tableMapper.selectById(req.tableId());
        if (table == null || shopMapper.selectById(table.getShopId()) == null)
            throw new BizException(ResultCode.FORBIDDEN, "桌台不存在或不可见");
        scope.require(table.getShopId());
        DiningSession session = table.getSessionId() != null ? sessionMapper.selectById(table.getSessionId())
                : sessionMapper.selectOne(new LambdaQueryWrapper<DiningSession>()
                        .eq(DiningSession::getTableId, req.tableId()).eq(DiningSession::getShopId, table.getShopId())
                        .orderByDesc(DiningSession::getId).last("LIMIT 1"));
        if (session != null && (!Objects.equals(session.getTableId(), table.getId())
                || !Objects.equals(session.getShopId(), table.getShopId())))
            throw new BizException(ResultCode.FORBIDDEN, "桌台会话归属不一致");
        if (session == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该桌还没有开台记录");
        }

        // 可退单与受理闸门同口径：status ∈ {1,2,3}（待支付 0 / 已取消 4 / 退款中后 5、6 不可再退）
        List<Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getSessionId, session.getId())
                        .eq(Order::getShopId, table.getShopId())
                        .in(Order::getStatus, 1, 2, 3)
                        .orderByAsc(Order::getId));
        Map<Long, Order> ordersById = new LinkedHashMap<>();
        for (Order o : orders) {
            assertSupportedRefund(o);
            ordersById.put(o.getId(), o);
        }

        // 每单可退上限 = 实付 −（已退 + 处理中预占）；为 0 的单不进预览
        Map<String, Long> capByOrder = new LinkedHashMap<>();
        long cap = 0;
        for (Order o : orders) {
            long refundable = nvl(o.getPayAmount())
                    - refundOrderMapper.sumRefundedIncludingPending(o.getOrderNo());
            if (refundable > 0) {
                capByOrder.put(o.getOrderNo(), refundable);
                cap += refundable;
            }
        }
        if (capByOrder.isEmpty()) {
            return new TablePreviewResult(0, 0, List.of(), List.of(), List.of());
        }

        // 手写金额：只校验上限；单可退单时顺带给分摊（多单无法映射，提交端会拒绝）
        if (req.manualAmount() != null && req.manualAmount() > 0) {
            if (req.manualAmount() > cap) {
                throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                        "退款金额超出可退上限：" + req.manualAmount() + " > " + cap);
            }
            long[] split = capByOrder.size() == 1
                    ? allocate(singleOrder(orders, capByOrder), capByOrder.keySet().iterator().next(),
                            paysOf(singleOrder(orders, capByOrder)), req.manualAmount())
                    : new long[6];
            return new TablePreviewResult(req.manualAmount(), cap,
                    channelsOf(orders, capByOrder, split), List.of(),
                    capByOrder.entrySet().stream()
                            .map(e -> new OrderPreview(e.getKey(), 0, e.getValue())).toList());
        }

        // 勾选行按单归组；金额用与受理一致的 R13 累计口径（已退+预占+本次一次算准）
        Map<String, List<TableLinePreview>> byOrder = new LinkedHashMap<>();
        if (req.lines() != null && !req.lines().isEmpty()) {
            Map<Long, Long> occupiedByOrderNo = new LinkedHashMap<>();
            Map<Long, Long> pendingAmountByItem = new LinkedHashMap<>();
            for (Order o : orders) {
                for (RefundOrderItem p : refundOrderItemMapper.pendingQtyOf(o.getOrderNo())) {
                    occupiedByOrderNo.merge(p.getOrderItemId(),
                            (long) (p.getQty() == null ? 0 : p.getQty()), Long::sum);
                    pendingAmountByItem.merge(p.getOrderItemId(), nvl(p.getAmount()), Long::sum);
                }
            }
            Map<Long, Integer> merged = new LinkedHashMap<>();
            for (TablePreviewLine l : req.lines()) {
                if (l == null || l.orderItemId() == null) {
                    throw new BizException(ResultCode.PARAM_MISSING, "退菜行缺少 orderItemId");
                }
                if (l.qty() != null && l.qty() <= 0) {
                    throw new BizException(ResultCode.PARAM_ERROR, "退菜数量必须大于 0");
                }
                merged.merge(l.orderItemId(), l.qty() == null ? 0 : l.qty(), Math::addExact);
            }
            for (Map.Entry<Long, Integer> e : merged.entrySet()) {
                OrderItem item = orderItemMapper.selectById(e.getKey());
                if (item == null) {
                    throw new BizException(ResultCode.BIZ_ERROR, "订单明细不存在");
                }
                Order owner = ordersById.get(item.getOrderId());
                if (owner == null || !capByOrder.containsKey(owner.getOrderNo())) {
                    throw new BizException(ResultCode.BIZ_ERROR,
                            "该明细不属于此桌的可退订单：" + item.getDishNameSnapshot());
                }
                int occupied = occupiedByOrderNo.getOrDefault(item.getId(), 0L).intValue()
                        + (item.getRefundQty() == null ? 0 : item.getRefundQty());
                int total = item.getQty() == null ? 0 : item.getQty();
                int qty = e.getValue() == 0 ? Math.max(0, total - occupied) : e.getValue();
                if (qty > total - occupied) {
                    throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                            "退款数量超出可退数量：" + item.getDishNameSnapshot());
                }
                long cumAmount = MoneyMath.floorRatio(nvl(item.getPayableAmount()), (long) occupied + qty,
                        Math.max(1, total));
                long thisAmount = Math.max(0, cumAmount - nvl(item.getRefundedAmount())
                        - pendingAmountByItem.getOrDefault(item.getId(), 0L));
                byOrder.computeIfAbsent(owner.getOrderNo(), k -> new ArrayList<>())
                        .add(new TableLinePreview(String.valueOf(item.getId()),
                                owner.getOrderNo(), thisAmount));
            }
        }

        // 逐单分摊（allocate 与真实受理同一实现），汇总出渠道视图
        List<TableLinePreview> lineViews = new ArrayList<>();
        List<OrderPreview> orderViews = new ArrayList<>();
        long[] totalSplit = new long[6];
        long amount = 0;
        for (Map.Entry<String, List<TableLinePreview>> e : byOrder.entrySet()) {
            Order o = orderByNo(orders, e.getKey());
            long orderAmount = e.getValue().stream().mapToLong(TableLinePreview::amount).sum();
            if (orderAmount > capByOrder.get(e.getKey())) {
                throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                        "超出该单可退金额：" + e.getKey());
            }
            long[] split = allocate(o, e.getKey(), paysOf(o), orderAmount);
            for (int ch = 1; ch <= CH_CASH; ch++) {
                totalSplit[ch] += split[ch];
            }
            amount += orderAmount;
            lineViews.addAll(e.getValue());
            orderViews.add(new OrderPreview(e.getKey(), orderAmount, capByOrder.get(e.getKey())));
        }

        return new TablePreviewResult(amount, cap,
                channelsOf(orders, capByOrder, totalSplit), lineViews, orderViews);
    }

    private List<OrderPayment> paysOf(Order o) {
        return orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, o.getId()));
    }

    private Order orderByNo(List<Order> orders, String orderNo) {
        return orders.stream().filter(o -> orderNo.equals(o.getOrderNo()))
                .findFirst().orElseThrow();
    }

    private Order singleOrder(List<Order> orders, Map<String, Long> capByOrder) {
        return orderByNo(orders, capByOrder.keySet().iterator().next());
    }

    /** 渠道视图：实付取可退单的渠道合计（只列实付>0 的渠道），refund 为传入分摊 */
    private List<ChannelPreview> channelsOf(List<Order> orders, Map<String, Long> capByOrder,
                                            long[] split) {
        Map<Integer, Long> paid = new LinkedHashMap<>();
        for (Order o : orders) {
            if (!capByOrder.containsKey(o.getOrderNo())) {
                continue;
            }
            for (OrderPayment p : paysOf(o)) {
                if (p.getPayChannel() != null && nvl(p.getAmount()) > 0) {
                    paid.merge(p.getPayChannel(), nvl(p.getAmount()), Long::sum);
                }
            }
        }
        List<ChannelPreview> out = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : paid.entrySet()) {
            long refund = e.getKey() > 0 && e.getKey() < split.length ? split[e.getKey()] : 0;
            out.add(new ChannelPreview(e.getKey(), e.getValue(), refund));
        }
        return out;
    }

    /* ==================== 分摊 ==================== */

    /**
     * 按渠道占比分摊（R03：room 里扣除处理中预占，防止并发合计超渠道上限）。
     */
    private long[] allocate(Order order, String orderNo, List<OrderPayment> pays,
                            long refundTotal) {
        long payAmount = nvl(order.getPayAmount());
        long[] out = new long[6];
        if (payAmount <= 0) {
            return out;
        }
        long pendWx = refundOrderMapper.pendingWxpay(orderNo);
        long pendP = refundOrderMapper.pendingPrincipal(orderNo);
        long pendG = refundOrderMapper.pendingGift(orderNo);
        long pendPt = refundOrderMapper.pendingPoint(orderNo);
        long pendCash = refundOrderMapper.pendingCash(orderNo);

        for (OrderPayment p : pays) {
            if (p.getPayChannel() == null || p.getPayChannel() < CH_WXPAY || p.getPayChannel() > CH_CASH) {
                throw new BizException(ResultCode.ORDER_STATUS_INVALID, "支付明细存在未知渠道，请核对后退款");
            }
            long refundable = nvl(p.getAmount()) - nvl(p.getRefundedAmount())
                    - pendingOf(p.getPayChannel(), pendWx, pendP, pendG, pendPt, pendCash);
            if (refundable <= 0 || p.getPayChannel() == null) {
                continue;
            }
            long share = MoneyMath.floorRatio(refundTotal, nvl(p.getAmount()), payAmount);
            out[p.getPayChannel()] = Math.min(share, refundable);
        }

        long diff = refundTotal - MoneyMath.add(out[CH_WXPAY], out[CH_PRINCIPAL], out[CH_GIFT], out[CH_POINT], out[CH_CASH]);
        // 补尾差：优先微信（真金白银先对齐），再储值本金、赠送金、积分、现金
        for (int ch : new int[]{CH_WXPAY, CH_PRINCIPAL, CH_GIFT, CH_POINT, CH_CASH}) {
            if (diff <= 0) {
                break;
            }
            OrderPayment p = findByChannel(pays, ch);
            if (p == null) {
                continue;
            }
            long room = nvl(p.getAmount()) - nvl(p.getRefundedAmount())
                    - pendingOf(ch, pendWx, pendP, pendG, pendPt, pendCash) - out[ch];
            if (room <= 0) {
                continue;
            }
            long add = Math.min(diff, room);
            out[ch] += add;
            diff -= add;
        }
        return out;
    }

    private long pendingOf(Integer channel, long wx, long p, long g, long pt, long cash) {
        int c = channel == null ? 0 : channel;
        return switch (c) {
            case CH_WXPAY -> wx;
            case CH_PRINCIPAL -> p;
            case CH_GIFT -> g;
            case CH_POINT -> pt;
            case CH_CASH -> cash;
            default -> 0L;
        };
    }

    private TransactionTemplate refundTransaction() {
        TransactionTemplate tx = new TransactionTemplate(transactionTemplate.getTransactionManager());
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tx;
    }

    /** 异常现金+微信组合没有分段确认协议，所有自动入口均拒绝。 */
    public void assertSupportedRefund(Order order) {
        if (order == null) throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        long[] expected = {0, nvl(order.getWxpayAmount()), nvl(order.getStoredPrincipalAmount()),
                nvl(order.getStoredGiftAmount()), nvl(order.getPointAmount()), nvl(order.getCashAmount())};
        long[] actual = new long[6];
        boolean[] seen = new boolean[6];
        for (OrderPayment p : paysOf(order)) {
            int ch = p.getPayChannel() == null ? 0 : p.getPayChannel();
            if (ch < 1 || ch > 5 || seen[ch] || nvl(p.getAmount()) < 0 || nvl(p.getRefundedAmount()) < 0
                    || nvl(p.getRefundedAmount()) > nvl(p.getAmount()))
                throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原渠道账本异常，待核对");
            actual[ch] = nvl(p.getAmount()); seen[ch] = true;
        }
        if (!java.util.Arrays.equals(expected, actual) || MoneyMath.add(expected) != nvl(order.getPayAmount())
                || nvl(order.getOriginAmount()) < nvl(order.getDiscountAmount())
                || nvl(order.getDiscountAmount()) < 0
                || nvl(order.getPayAmount()) != nvl(order.getOriginAmount()) - nvl(order.getDiscountAmount()))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "原渠道金额不守恒，待核对");
        boolean cash = nvl(order.getCashAmount()) > 0;
        boolean wx = nvl(order.getWxpayAmount()) > 0;
        for (OrderPayment p : paysOf(order)) {
            if (p.getStatus() != null && p.getStatus() >= 1 && nvl(p.getAmount()) > 0) {
                cash |= Integer.valueOf(CH_CASH).equals(p.getPayChannel());
                wx |= Integer.valueOf(CH_WXPAY).equals(p.getPayChannel());
            }
        }
        if (cash && wx) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "该订单含现金与微信混合收款，请联系管理员核对后处理");
        }
    }

    private void requireCashConfirmation(long cash, Boolean confirmed) {
        if (cash > 0 && !Boolean.TRUE.equals(confirmed)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请确认已退现金后再提交");
        }
    }

    private PaymentOrder requireWechatEvidence(Order order) {
        PaymentOrder po = paymentOrderMapper.findByOrderNo(order.getOrderNo());
        if (po == null || po.getWxTransactionId() == null || po.getWxTransactionId().isBlank()
                || po.getStatus() == null || (po.getStatus() != 1 && po.getStatus() != 3 && po.getStatus() != 4)
                || nvl(po.getAmount()) != nvl(order.getWxpayAmount())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "缺少可信微信原交易凭据，请联系管理员核对后退款");
        }
        return po;
    }

    private void recordCashConfirmation(Order order, RefundOrder refund, Boolean confirmed) {
        if (nvl(refund.getCashAmount()) <= 0) return;
        var audit = new com.dining.saas.module.account.entity.AdminOperationLog();
        audit.setId(idGenerator.nextId());
        audit.setUserId(refund.getOperatorId());
        audit.setModule("refund");
        audit.setAction("cash_refund_confirmed");
        audit.setTargetType("refund_order");
        audit.setTargetId(refund.getId());
        audit.setAfterJson("{\"orderNo\":\"" + order.getOrderNo()
                + "\",\"refundNo\":\"" + refund.getRefundNo()
                + "\",\"cashAmount\":" + refund.getCashAmount()
                + ",\"cashRefundConfirmed\":" + Boolean.TRUE.equals(confirmed) + "}");
        operationLogMapper.insert(audit);
    }

    /* ==================== helpers ==================== */

    /**
     * 稳定退款单号（R04）：有幂等键时由 orderNo+key 确定性派生，
     * 网络重试/进程崩溃后重发都能找回同一张退款单；无键时退回雪花。
     */
    private String deriveRefundNo(Order order, String idemKey) {
        if (idemKey != null && !idemKey.isBlank()) {
            return "R" + sha256Hex(order.getMerchantId() + ":" + order.getOrderNo()
                    + ":" + idemKey).substring(0, 20);
        }
        return "R" + idGenerator.nextId();
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private void recordFlow(Long merchantId, Long memberId, String bizNo, int bizType,
                            int accountType, long amount, String remark, String idempotentKey) {
        if (amount == 0) {
            return;
        }
        StoredAccount acc = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, memberId));
        long after = accountType == 1
                ? (acc == null || acc.getBalance() == null ? 0 : acc.getBalance())
                : (acc == null || acc.getGiftBalance() == null ? 0 : acc.getGiftBalance());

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

    private String decryptPrivateKey(MerchantPayConfig cfg) {
        return secretCipher.decryptToString(cfg.getPrivateKeyEnc());
    }

    /**
     * 退款回调地址（N02）。与支付回调共用同一个 {@code notify_token}（路由时按路径区分）。
     */
    private String refundNotifyUrl(String token) {
        return (publicBaseUrl == null ? "" : publicBaseUrl) + "/pay/refund-notify/" + token;
    }

    private OrderPayment findByChannel(List<OrderPayment> pays, int channel) {
        return pays.stream().filter(p -> Integer.valueOf(channel).equals(p.getPayChannel()))
                .findFirst().orElse(null);
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
