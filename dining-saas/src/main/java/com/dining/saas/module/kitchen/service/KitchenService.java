package com.dining.saas.module.kitchen.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.message.LocalMessage;
import com.dining.saas.message.LocalMessageService;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.kitchen.entity.KitchenOrder;
import com.dining.saas.module.kitchen.entity.KitchenOrderItem;
import com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper;
import com.dining.saas.module.kitchen.mapper.KitchenOrderMapper;
import com.dining.saas.module.kitchen.ws.KitchenWsRegistry;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 后厨 KDS（接口清单 K01–K09）。
 *
 * <p>三条最容易做错、也最贵的：
 * <ol>
 *   <li><b>套餐必须展开成子菜品</b>：只把「双人套餐 ×1」推给后厨，厨师没法干活；</li>
 *   <li><b>退菜按「计价行」算钱、按「厨房行」划菜</b>：套餐子菜品在
 *       {@code order_item} 里金额是 0，钱在父行上，搞反了就会退错钱；</li>
 *   <li><b>整单完成前必须所有行都已出品或已退</b>：否则就是漏做，顾客等不到的那道菜
 *       要等到他来问才发现。</li>
 * </ol>
 *
 * <p>推单时机：<b>支付成功后</b>（{@code confirmPaid} 里调用）。
 * 未支付就推单，顾客跑单了后厨已经做上了。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KitchenService {

    /** 厨房单：0待接单 1制作中 2已完成 3已取消 */
    private static final int KO_PENDING = 0;
    private static final int KO_COOKING = 1;
    private static final int KO_DONE = 2;
    private static final int KO_CANCELLED = 3;

    /** 取消来源：0历史无标记 1退款自动 2人工（K09） */
    static final int CANCEL_SOURCE_HISTORY = 0;
    static final int CANCEL_SOURCE_REFUND = 1;
    static final int CANCEL_SOURCE_MANUAL = 2;

    /** 人工取消原因：1重复推票 2测试·联调单 3其他（备注必填） */
    private static final int REASON_DUPLICATE = 1;
    private static final int REASON_TEST = 2;
    private static final int REASON_OTHER = 3;

    /** 厨房明细：0待制作 1制作中 2已出品 3已退菜 */
    private static final int KI_TODO = 0;
    private static final int KI_COOKING = 1;
    private static final int KI_DONE = 2;
    private static final int KI_REFUNDED = 3;

    private final KitchenOrderMapper kitchenOrderMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final KitchenAccess access;
    private final com.dining.saas.module.dish.service.CatalogAccess catalog;
    private final KitchenOrderItemMapper kitchenOrderItemMapper;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final DishMapper dishMapper;
    private final com.dining.saas.module.merchant.service.OpeningMenuWriterTx menuWriter;
    private final DiningTableMapper diningTableMapper;
    private final DiningSessionMapper diningSessionMapper;
    private final RefundService refundService;
    private final LocalMessageService messageService;
    private final IdGenerator idGenerator;
    private final AdminOperationLogMapper operationLogMapper;
    private final KitchenWsRegistry wsRegistry;
    private final ObjectMapper objectMapper;

    /* ==================== 推单 ==================== */

    /**
     * 支付成功后推单。
     *
     * <p>幂等：同一订单已有厨房单就直接返回。回调重推、人工补推都会走到这里，
     * 不幂等就会出两张一模一样的单子。
     *
     * @return 厨房单（已存在时返回旧的）
     */
    @Transactional(rollbackFor = Exception.class)
    public KitchenOrder push(Long orderId) {
        KitchenOrder exist = kitchenOrderMapper.findByOrderId(orderId);
        if (exist != null) {
            log.info("kitchen order already pushed: orderId={}, kitchenNo={}",
                    orderId, exist.getKitchenNo());
            return exist;
        }

        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "订单不存在");
        }

        Long merchantId = order.getMerchantId();
        KitchenOrder ko = new KitchenOrder();
        ko.setId(idGenerator.nextId());
        ko.setMerchantId(merchantId);
        ko.setShopId(order.getShopId());
        ko.setOrderId(orderId);
        ko.setKitchenNo(newKitchenNo());
        ko.setSessionId(order.getSessionId());
        // 桌号快照（W-OBS-N1）：后厨认桌靠它 —— 桌台模块已接入，order.tableId 直接取
        if (order.getTableId() != null) {
            DiningTable t = diningTableMapper.selectById(order.getTableId());
            if (t != null) {
                ko.setTableNoSnapshot(t.getTableNo());
            }
        }
        ko.setStatus(KO_PENDING);
        ko.setPriority(0);
        kitchenOrderMapper.insert(ko);

        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .orderByAsc(OrderItem::getSort));

        int sort = 0;
        for (OrderItem it : items) {
            if (it.getParentItemId() != null) {
                continue;                       // 子行不单独推，它属于父行那一组
            }
            if (Integer.valueOf(1).equals(it.getIsCombo())) {
                List<OrderItem> children = items.stream()
                        .filter(c -> it.getId().equals(c.getParentItemId()))
                        .toList();
                if (children.isEmpty()) {
                    // 建单时已经校验过，这里属于数据异常：宁可报错也不要推出一张空单
                    throw new BizException(ResultCode.BIZ_ERROR,
                            "套餐缺少子菜品，无法推单：" + it.getDishNameSnapshot());
                }
                for (OrderItem c : children) {
                    insertItem(merchantId, ko.getId(), it.getId(), c, 1, sort++);
                }
            } else {
                insertItem(merchantId, ko.getId(), it.getId(), it, 0, sort++);
            }
        }

        // 走本地消息而不是直接 WS 推送：进程崩了消息还在，重启能补推
        messageService.publish(LocalMessage.TOPIC_KDS_PUSH, ko.getKitchenNo(),
                "{\"kitchenNo\":\"" + ko.getKitchenNo() + "\",\"orderId\":" + orderId + "}");

        log.info("kitchen pushed: orderId={}, kitchenNo={}, items={}", orderId, ko.getKitchenNo(), sort);
        return ko;
    }

    /**
     * @param pricedItemId 计价行（套餐子菜填父行）—— 退菜靠它算钱
     * @param source       取菜名与数量的来源行
     * @param fromCombo    1 = 由套餐展开
     */
    private void insertItem(Long merchantId, Long kitchenOrderId, Long pricedItemId,
                            OrderItem source, int fromCombo, int sort) {
        KitchenOrderItem ki = new KitchenOrderItem();
        ki.setId(idGenerator.nextId());
        ki.setMerchantId(merchantId);
        ki.setKitchenOrderId(kitchenOrderId);
        ki.setOrderItemId(pricedItemId);
        ki.setDishId(source.getDishId());
        ki.setDishName(source.getDishNameSnapshot());
        ki.setSpecSnapshotJson(source.getSpecSnapshotJson());
        ki.setQty(source.getQty());
        ki.setRefundedQty(0);
        ki.setFromCombo(fromCombo);
        ki.setStatus(KI_TODO);
        ki.setSort(sort);
        kitchenOrderItemMapper.insert(ki);
    }

    /* ==================== 接单 / 划菜 / 完成 ==================== */

    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void accept(Long kitchenOrderId) {
        KitchenOrder ko = access.lock(kitchenOrderId,scopes.requireWrite("kitchen:view"));
        for(KitchenOrderItem row:rawItems(ko.getId())) access.item(row,ko);
        if (ko.getStatus() != KO_PENDING) {
            // 已接单的重复点击直接忽略，不能把"制作中"倒退回"待接单"
            return;
        }
        // CAS 0→1（CR24-005）：读到 0 之后票可能已被人工取消/退款撤票置 3（两者都带
        // 各自的 CAS），盲写会把已取消的票覆盖回制作中，出现「全部明细已退的制作中票」；
        // 抢不到行 = 状态已被别人改走，按「重复点击忽略」的幂等语义静默返回
        int taken = kitchenOrderMapper.acceptFromPending(ko.getId(), LocalDateTime.now());
        if (taken == 0) {
            return;
        }

        for (KitchenOrderItem ki : rawItems(kitchenOrderId)) {
            if (ki.getStatus() != KI_TODO) {
                continue;
            }
            KitchenOrderItem u = new KitchenOrderItem();
            u.setId(ki.getId());
            u.setStatus(KI_COOKING);
            kitchenOrderItemMapper.updateById(u);
        }
    }

    /** 划菜：单品出品 */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void finishItem(Long kitchenItemId) {
        var scope=scopes.requireWrite("kitchen:view");
        KitchenOrderItem before = kitchenOrderItemMapper.selectById(kitchenItemId);
        if(before==null) throw KitchenAccess.denied();
        KitchenOrder ko=access.lock(before.getKitchenOrderId(),scope);
        KitchenOrderItem ki=kitchenOrderItemMapper.selectOne(new LambdaQueryWrapper<KitchenOrderItem>().eq(KitchenOrderItem::getId,kitchenItemId).last("FOR UPDATE"));
        access.item(ki,ko);
        if(ko.getStatus()==KO_CANCELLED) throw new BizException(ResultCode.ORDER_STATUS_INVALID,"已取消的厨房单不能出品");
        if(ki.getStatus()==KI_DONE) return;
        if (ki.getStatus() == KI_REFUNDED) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "该菜品已退菜，不能再出品");
        }
        KitchenOrderItem up = new KitchenOrderItem();
        up.setId(ki.getId());
        up.setStatus(KI_DONE);
        up.setFinishedAt(LocalDateTime.now());
        kitchenOrderItemMapper.updateById(up);
    }

    /**
     * 整单完成。
     *
     * <p><b>还有菜没出品就拒绝</b> —— 这条校验就是防漏单的最后一道闸。
     * 允许"有菜没做就整单完成"，等于把漏做这件事合法化。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void finishOrder(Long kitchenOrderId) {
        KitchenOrder ko = access.lock(kitchenOrderId,scopes.requireWrite("kitchen:view"));
        for(KitchenOrderItem row:rawItems(ko.getId())) access.item(row,ko);
        if (ko.getStatus() == KO_DONE) {
            return;
        }
        if (ko.getStatus() == KO_CANCELLED) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID, "已取消的厨房单不能完成");
        }
        List<KitchenOrderItem> pending = rawItems(kitchenOrderId).stream()
                .filter(i -> i.getStatus() != KI_DONE && i.getStatus() != KI_REFUNDED)
                .toList();
        if (!pending.isEmpty()) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "还有 " + pending.stream().map(KitchenOrderItem::getDishName)
                            .distinct().reduce((a, b) -> a + "、" + b).orElse("")
                            + " 未出品，不能整单完成");
        }
        KitchenOrder up = new KitchenOrder();
        up.setId(ko.getId());
        up.setStatus(KO_DONE);
        up.setFinishedAt(LocalDateTime.now());
        kitchenOrderMapper.updateById(up);
    }

    /**
     * 取消订单时同步作废厨房单（全额退款钩子，cancel_source=1退款自动）。
     *
     * <p>置 3 带 {@code status != 3} 条件（与人工取消的 CAS 互斥）：并发时后到者
     * 抢不到行直接返回，不会把人工取消的 source=2 改写成退款来源。
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancelByOrder(Long orderId) {
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(orderId);
        if (ko == null || ko.getStatus() == KO_CANCELLED) {
            return;
        }
        int taken = kitchenOrderMapper.update(null, new LambdaUpdateWrapper<KitchenOrder>()
                .eq(KitchenOrder::getId, ko.getId())
                .ne(KitchenOrder::getStatus, KO_CANCELLED)
                .set(KitchenOrder::getStatus, KO_CANCELLED)
                .set(KitchenOrder::getCancelSource, CANCEL_SOURCE_REFUND)
                .set(KitchenOrder::getCancelledAt, LocalDateTime.now()));
        if (taken == 0) {
            return;
        }
        for (KitchenOrderItem ki : rawItems(ko.getId())) {
            KitchenOrderItem u = new KitchenOrderItem();
            u.setId(ki.getId());
            u.setStatus(KI_REFUNDED);
            // 整单作废 = 全部份数划掉，refunded_qty 与 status 口径对齐
            u.setRefundedQty(ki.getQty());
            kitchenOrderItemMapper.updateById(u);
        }
    }

    /* ==================== 人工取消（K09） ==================== */

    /**
     * 人工取消厨房票（K09，看板卫生工具）：仅「待接单(0)」可取消，整票置 3、
     * 全部明细划退，<b>不触发任何退款、不改任何对账口径</b>。
     *
     * <p>与退款撤票（{@link #cancelByOrder}）的区别全靠 {@code cancel_source}：
     * 人工取消 source=2 且必落原因/操作人/时间；退款失败复活（CR23-006）只作用于
     * source=1 的票，人工取消的票永不因退款回滚被复活 —— 「已付必做」不变量被打破时
     * 必须能追到为此负责的人。
     *
     * <p>幂等：对已人工取消（source=2）的票重复调用，直接按终态语义返回，
     * 不报错、不重复记日志、不重复广播；被退款撤掉的票（source=1/0）按前置条件拒绝。
     *
     * @param reason 取消原因 1重复推票 2测试·联调单 3其他（备注必填）
     * @param remark 备注（≤200 字；原因=3 时必填，1/2 可空）
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void cancelManually(Long kitchenOrderId, Integer reason, String remark) {
        var scope=scopes.requireWrite("kitchen:cancel");
        Long operator = UserContext.getUserId();
        if (operator == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "取消厨房票必须登录");
        }
        String remarkNorm = validateCancelInput(reason, remark);

        KitchenOrder ko = access.lock(kitchenOrderId,scope);
        for(KitchenOrderItem row:rawItems(ko.getId())) access.item(row,ko);
        int taken = kitchenOrderMapper.markManuallyCancelled(
                ko.getId(), reason, remarkNorm, operator, LocalDateTime.now());
        if (taken == 0) {
            KitchenOrder latest = kitchenOrderMapper.selectById(ko.getId());
            if (latest.getStatus() == KO_CANCELLED
                    && Integer.valueOf(CANCEL_SOURCE_MANUAL).equals(latest.getCancelSource())) {
                log.info("kitchen cancel idempotent: kitchenNo={}, operator={}",
                        ko.getKitchenNo(), operator);
                return;
            }
            throw cancelRejected(latest.getStatus());
        }

        // 明细处理与 cancelByOrder 同构：待接单票的行必为 0待制作，全部划退统一卫生口径
        for (KitchenOrderItem ki : rawItems(ko.getId())) {
            KitchenOrderItem u = new KitchenOrderItem();
            u.setId(ki.getId());
            u.setStatus(KI_REFUNDED);
            u.setRefundedQty(ki.getQty());
            kitchenOrderItemMapper.updateById(u);
        }

        // 审计（PRD §3.5）：R07 操作日志可追溯「谁在什么时候为什么取消了这张票」
        AdminOperationLog opLog = new AdminOperationLog();
        opLog.setId(idGenerator.nextId());
        opLog.setMerchantId(ko.getMerchantId());
        opLog.setUserId(operator);
        opLog.setModule("kitchen");
        opLog.setAction("cancel");
        opLog.setTargetType("kitchen_order");
        opLog.setTargetId(ko.getId());
        opLog.setBeforeJson(cancelAuditJson(KO_PENDING, CANCEL_SOURCE_HISTORY, null, null, null));
        opLog.setAfterJson(cancelAuditJson(KO_CANCELLED, CANCEL_SOURCE_MANUAL,
                reason, remarkNorm, operator));
        operationLogMapper.insert(opLog);

        // WS 广播 kds.status（best-effort）：漏推由 K06 断线补偿按 updated_at 兜底
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("kitchenNo", ko.getKitchenNo());
        payload.put("orderId", ko.getOrderId());
        payload.put("status", KO_CANCELLED);
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() {
                        try { wsRegistry.deliver(ko.getMerchantId(),ko.getShopId(),KitchenWsRegistry.TYPE_KDS_STATUS,payload); }
                        catch(Exception e) {log.warn("kds.status broadcast failed (K06 兜底): kitchenNo={}, err={}",ko.getKitchenNo(),e.getMessage());}
                    }
                });

        log.info("kitchen order manually cancelled: kitchenNo={}, orderId={}, reason={}, operator={}",
                ko.getKitchenNo(), ko.getOrderId(), reason, operator);
    }

    /** K09 入参校验：原因必选且在枚举内；原因=3 时备注必填（≤200 字），1/2 备注可空 */
    private String validateCancelInput(Integer reason, String remark) {
        if (reason == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "取消原因必选");
        }
        if (reason != REASON_DUPLICATE && reason != REASON_TEST && reason != REASON_OTHER) {
            throw new BizException(ResultCode.PARAM_ERROR, "取消原因必须是 1重复推票 / 2测试·联调单 / 3其他");
        }
        String norm = remark == null ? "" : remark.trim();
        if (reason == REASON_OTHER && norm.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "原因选「其他」时必须填写备注");
        }
        if (norm.length() > 200) {
            throw new BizException(ResultCode.PARAM_ERROR, "备注不能超过 200 字");
        }
        return norm.isEmpty() ? null : norm;
    }

    private BizException cancelRejected(int status) {
        String what = switch (status) {
            case KO_COOKING -> "制作中的厨房单不能取消（制作中请走退菜或与前台确认退款）";
            case KO_DONE -> "已完成的厨房单不能取消";
            default -> "该厨房单已取消，不能重复取消（退款撤票的票同样不可再人工取消）";
        };
        return new BizException(ResultCode.ORDER_STATUS_INVALID, what);
    }

    /** K09 审计快照（PRD §3.5 字段集），走 Jackson 保证 remark 里的引号/换行被正确转义 */
    private String cancelAuditJson(Integer status, Integer source, Integer reason,
                                   String remark, Long by) {
        ObjectNode n = objectMapper.createObjectNode();
        n.put("status", status);
        n.put("cancelSource", source);
        if (reason == null) {
            n.putNull("cancelReason");
        } else {
            n.put("cancelReason", reason);
        }
        if (remark == null) {
            n.putNull("cancelRemark");
        } else {
            n.put("cancelRemark", remark);
        }
        if (by == null) {
            n.putNull("cancelledBy");
        } else {
            n.put("cancelledBy", by);
        }
        return n.toString();
    }

    /* ==================== 退菜（K05） ==================== */

    public record RefundItemResult(String refundNo, long refundAmount, List<Long> touchedItemIds) {
    }

    /**
     * 退菜。
     *
     * <p><b>钱按计价行算，菜按厨房行划。</b>套餐的子菜品在 {@code order_item} 里金额是 0，
     * 所以退「套餐里的宽粉」时，要顺着 {@code orderItemId} 找到套餐父行，
     * 按套餐的单份应付价退钱，同时把这一组里<b>每一道</b>子菜都按比例划掉 ——
     * 只划被点的那一行，后厨屏幕上会残留同套餐的其他菜。
     *
     * @param qty 退的份数（按厨房行的份数计）
     */
    public RefundService.RefundPlanView refundItem(Long kitchenItemId, Integer qty, String reason, String idemKey) {
        return refundService.prepareKitchenPlan(kitchenItemId, qty, reason, idemKey);
    }

    /** Legacy in-process callers must supply a stable operation key before preparing money movement. */
    public RefundItemResult refundItem(Long kitchenItemId, Integer qty, String reason) {
        throw new BizException(ResultCode.PARAM_MISSING, "厨房退菜需要幂等键并通过统一退款计划确认");
    }

    /**
     * 按计价行划厨房菜 —— 退款完成事务（RefundService.completeRefundTx §2）的
     * 唯一落库点：同一计价行下的所有厨房行按比例划掉，套餐子菜按
     * 「每份含量 × 退的套餐份数」折算，只划被点的那行会残留同组其他菜。
     *
     * <p>KDS 退菜（{@link #refundItem}）与订单侧退款（退款页/回调/重试）共用本方法；
     * 前者经 apply→completeRefundTx 在同一事务内到达，不自行调用。
     *
     * @param setQty 退掉的计价行份数（套餐行 = 套餐份数）
     * @return 本次落库的厨房行 id
     */
    public List<Long> markRefundedByPricedLine(Long orderItemId, int setQty) {
        OrderItem priced = orderItemMapper.selectById(orderItemId);
        List<Long> touched = new ArrayList<>();
        for (KitchenOrderItem row : kitchenOrderItemMapper.byOrderItem(orderItemId)) {
            int rowPerSet = Integer.valueOf(1).equals(row.getFromCombo())
                    ? row.getQty() / Math.max(priced.getQty(), 1)
                    : 1;
            int cut = Integer.valueOf(1).equals(row.getFromCombo()) ? setQty * rowPerSet : setQty;

            KitchenOrderItem up = new KitchenOrderItem();
            up.setId(row.getId());
            up.setRefundedQty(row.getRefundedQty() + cut);
            up.setStatus((row.getRefundedQty() + cut) >= row.getQty() ? KI_REFUNDED : row.getStatus());
            if (up.getStatus() == KI_REFUNDED) {
                up.setFinishedAt(LocalDateTime.now());
            }
            kitchenOrderItemMapper.updateById(up);
            touched.add(row.getId());
        }
        return touched;
    }

    /**
     * {@link #markRefundedByPricedLine} 的对称冲正（退款失败回滚划菜，CR23-006）：
     * 同一折算把各厨房行的已划份数减回去；减完后不再占满全份的行脱离「已退菜」。
     * 只在退款失败冲正链路调用，正常退菜绝不触碰。
     */
    public void restoreRefundedByPricedLine(Long orderItemId, int setQty) {
        OrderItem priced = orderItemMapper.selectById(orderItemId);
        if (priced == null) {
            return;
        }
        for (KitchenOrderItem row : kitchenOrderItemMapper.byOrderItem(orderItemId)) {
            int rowPerSet = Integer.valueOf(1).equals(row.getFromCombo())
                    ? row.getQty() / Math.max(priced.getQty(), 1)
                    : 1;
            int cut = Integer.valueOf(1).equals(row.getFromCombo()) ? setQty * rowPerSet : setQty;
            if (cut <= 0) {
                continue;
            }
            kitchenOrderItemMapper.restoreRefunded(row.getId(), cut);
        }
    }

    /**
     * {@link #cancelByOrder} 的对称冲正（全额退款失败后复活厨房单，CR23-006）。
     * 等价于 {@code reviveCancelledByOrder(orderId, Map.of())}：该订单已无任何成功退款，
     * 划菜全部来自被回滚的退款，复活后全部清零。
     */
    public void reviveCancelledByOrder(Long orderId) {
        reviveCancelledByOrder(orderId, Map.of());
    }

    /**
     * {@link #cancelByOrder} 的对称冲正（全额退款失败后复活厨房单，CR23-006 / CR25-004）。
     * <b>只复活 cancel_source=1（退款自动撤掉）的票</b> —— 人工取消（source=2）有
     * 负责人拍板，永不因退款回滚被复活；历史无标记（source=0）同样不复活（无法证明
     * 它是被退款撤掉的，宁可后厨重推也不静默吞票）。
     * 原状态没有历史可查：厨房单恢复到「制作中」（未接单的单会被一并视为已接单，
     * 已整单完成的单需后厨重新确认出品）—— 宁可后厨多点一次，不能菜被静默吞掉。
     *
     * <p><b>部分退款下的划菜规则（CR25-004）</b>：{@code cancelByOrder} 把所有行的
     * {@code refunded_qty} 覆写成整份，抹掉了此前成功退款留下的划菜份数；
     * 复活时若仍有成功退款（分次退款末笔失败、乱序失败回调），不能把划菜一刀清零 ——
     * 那些份数对应的钱已真退给顾客，后厨不该再做。做法是先清零，再按
     * {@code survivingMarks} 用与完成侧同一套折算（{@link #markRefundedByPricedLine}）
     * 重放，得到「恰等于全部成功退款快照」的划菜状态。
     *
     * @param survivingMarks 仍然成功的退款在各计价行上的累计份数（orderItemId → qty），
     *                       即 {@code refund_order_item} 中 status=1 退款单的快照汇总；
     *                       无成功退款时传空 map
     */
    public void reviveCancelledByOrder(Long orderId, Map<Long, Integer> survivingMarks) {
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(orderId);
        if (ko == null || ko.getStatus() != KO_CANCELLED) {
            return;
        }
        if (kitchenOrderMapper.reviveFromRefundCancel(ko.getId()) == 0) {
            log.warn("kitchen order revive skipped: not refund-cancelled, orderId={}, "
                    + "kitchenNo={}, cancelSource={}", orderId, ko.getKitchenNo(), ko.getCancelSource());
            return;
        }
        kitchenOrderItemMapper.restoreCancelledItems(ko.getId());
        int replayed = 0;
        if (survivingMarks != null) {
            for (Map.Entry<Long, Integer> e : survivingMarks.entrySet()) {
                int qty = e.getValue() == null ? 0 : e.getValue();
                if (e.getKey() == null || qty <= 0) {
                    continue;
                }
                markRefundedByPricedLine(e.getKey(), qty);
                replayed += qty;
            }
        }
        log.warn("kitchen order revived after refund rollback: orderId={}, kitchenNo={},"
                        + " survivingRefundedQty={}", orderId, ko.getKitchenNo(), replayed);
    }

    /* ==================== 查询 ==================== */

    /** K01：待制作 / 制作中 */
    public List<KitchenOrder> pendingList() {
        return pendingList(null);
    }
    public List<KitchenOrder> pendingList(Long shopId) {
        List<KitchenOrder> list = kitchenOrderMapper.selectList(
                access.query(access.readScope(shopId))
                        .in(KitchenOrder::getStatus, List.of(KO_PENDING, KO_COOKING))
                        .orderByAsc(KitchenOrder::getCreatedAt));
        fillOrderContext(list);
        return list;
    }

    public record TicketSnapshot(KitchenOrder ticket, List<KitchenOrderItem> items) {}

    /** Safe terminal-state read used to resolve original offline commands. */
    public TicketSnapshot snapshot(Long kitchenOrderId) {
        return snapshot(kitchenOrderId, null);
    }
    public TicketSnapshot snapshot(Long kitchenOrderId, Long shopId) {
        KitchenOrder ticket = access.read(kitchenOrderId, access.readScope(shopId));
        List<KitchenOrderItem> rows = rawItems(kitchenOrderId);
        for (KitchenOrderItem row : rows) access.item(row, ticket);
        fillItemSpecs(ticket, rows);
        fillOrderContext(List.of(ticket));
        return new TicketSnapshot(ticket, rows);
    }

    public List<KitchenOrderItem> items(Long kitchenOrderId) {
        KitchenOrder ticket=access.read(kitchenOrderId,access.readScope());
        List<KitchenOrderItem> rows=rawItems(kitchenOrderId);
        for(KitchenOrderItem row:rows) access.item(row,ticket);
        fillItemSpecs(ticket,rows);
        return rows;
    }
    private List<KitchenOrderItem> rawItems(Long kitchenOrderId) {
        return kitchenOrderItemMapper.selectList(
                new LambdaQueryWrapper<KitchenOrderItem>()
                        .eq(KitchenOrderItem::getKitchenOrderId, kitchenOrderId)
                        .orderByAsc(KitchenOrderItem::getSort));
    }

    /**
     * K06 断线补偿：按更新时间拉增量。
     *
     * <p>WebSocket 断线期间的单子靠它补拉，前端重连后必须无条件调一次 ——
     * 这是防丢单的最后一道防线。
     */
    public List<KitchenOrder> compensate(LocalDateTime since) {
        return compensate(since, null);
    }
    public List<KitchenOrder> compensate(LocalDateTime since, Long shopId) {
        LocalDateTime from = since == null ? LocalDateTime.now().minusHours(2) : since;
        List<KitchenOrder> list = kitchenOrderMapper.selectList(access.query(access.readScope(shopId))
                .ge(KitchenOrder::getUpdatedAt,from).orderByAsc(KitchenOrder::getCreatedAt).orderByAsc(KitchenOrder::getId));
        fillOrderContext(list);
        return list;
    }

    /* ==================== 估清（K07） ==================== */

    /** 一键估清：同步 C 端置灰 */
    public void setSoldOut(Long dishId, boolean soldOut) {
        menuWriter.kitchenSoldOut(dishId, soldOut, () -> setSoldOutLegacy(dishId, soldOut));
    }
    private void setSoldOutLegacy(Long dishId, boolean soldOut) {
        var dish=catalog.writeDish(scopes.requireWrite("dish:price:edit"),dishId);
        int target=soldOut?1:0;
        boolean changed=!Integer.valueOf(target).equals(dish.getSoldOut());
        LocalDateTime at=!soldOut?null:changed?LocalDateTime.now():dish.getSoldOutAt();
        if(changed||(!soldOut&&dish.getSoldOutAt()!=null)){
            int rows=dishMapper.update(null,new LambdaUpdateWrapper<com.dining.saas.module.dish.entity.Dish>()
                    .eq(com.dining.saas.module.dish.entity.Dish::getId,dishId)
                    .eq(com.dining.saas.module.dish.entity.Dish::getMerchantId,com.dining.saas.tenant.TenantContext.getTenantId())
                    .set(com.dining.saas.module.dish.entity.Dish::getSoldOut,target)
                    .set(com.dining.saas.module.dish.entity.Dish::getSoldOutAt,at));
            if(rows!=1)throw new BizException(ResultCode.BIZ_ERROR,"菜品状态写入失败，请重新查询");
        }
        log.info("dish sold-out set: dishId={}, soldOut={}, operator={}",
                dishId, soldOut, UserContext.getUserId());
    }

    /* ==================== helpers ==================== */

    /** Query-only legacy recovery from the original order; priced parents never stand in for combo preparation children. */
    private void fillItemSpecs(KitchenOrder ticket, List<KitchenOrderItem> rows) {
        if (rows.stream().noneMatch(row -> row.getSpecSnapshotJson() == null || row.getSpecSnapshotJson().isBlank())) return;
        List<OrderItem> originals = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getMerchantId, ticket.getMerchantId()).eq(OrderItem::getOrderId, ticket.getOrderId()));
        List<OrderItem> trusted = originals.stream().filter(item -> Objects.equals(item.getMerchantId(), ticket.getMerchantId())
                && Objects.equals(item.getOrderId(), ticket.getOrderId())).toList();
        for (KitchenOrderItem row : rows) {
            if (row.getSpecSnapshotJson() != null && !row.getSpecSnapshotJson().isBlank()) continue;
            if (!Objects.equals(row.getMerchantId(), ticket.getMerchantId())) throw KitchenAccess.denied();
            List<OrderItem> parents = trusted.stream().filter(item -> Objects.equals(item.getId(), row.getOrderItemId())
                    && item.getParentItemId() == null).toList();
            if (parents.size() != 1) continue;
            OrderItem priced = parents.get(0);
            if (Integer.valueOf(0).equals(row.getFromCombo()) && !Integer.valueOf(1).equals(priced.getIsCombo())
                    && Objects.equals(row.getDishId(), priced.getDishId())) {
                row.setSpecSnapshotJson(priced.getSpecSnapshotJson());
            } else if (Integer.valueOf(1).equals(row.getFromCombo()) && Integer.valueOf(1).equals(priced.getIsCombo())) {
                List<OrderItem> children = trusted.stream().filter(item -> Objects.equals(item.getParentItemId(), priced.getId())
                        && Objects.equals(item.getDishId(), row.getDishId())).toList();
                if (children.size() == 1) row.setSpecSnapshotJson(children.get(0).getSpecSnapshotJson());
            }
        }
    }

    /** Batch the original order's preparation context; never expose the complete order to KDS. */
    private void fillOrderContext(List<KitchenOrder> list) {
        if(list.isEmpty()) return;
        Long merchantId = com.dining.saas.tenant.TenantContext.getTenantId();
        Map<Long,Order> currentOrders=new java.util.HashMap<>();
        for(Order order:orderMapper.selectList(new LambdaQueryWrapper<Order>().eq(Order::getMerchantId, merchantId)
                .in(Order::getId,list.stream().map(KitchenOrder::getOrderId).toList()))) {
            if (Objects.equals(merchantId, order.getMerchantId())) currentOrders.put(order.getId(),order);
        }
        for (KitchenOrder ticket : list) {
            Order order = currentOrders.get(ticket.getOrderId());
            if (order == null || !Objects.equals(ticket.getMerchantId(), merchantId)
                    || !Objects.equals(ticket.getShopId(), order.getShopId())) throw KitchenAccess.denied();
            ticket.setSessionId(order.getSessionId());
            ticket.setCustomerRemark(order.getRemark());
        }
        Set<Long> sessionIds = list.stream()
                .map(KitchenOrder::getSessionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (sessionIds.isEmpty()) {
            return;
        }
        Map<Long, Integer> pax = diningSessionMapper.selectList(
                        new LambdaQueryWrapper<DiningSession>().in(DiningSession::getId, sessionIds))
                .stream()
                .collect(Collectors.toMap(DiningSession::getId,
                        s -> s.getPeopleCount() == null ? 0 : s.getPeopleCount()));
        list.forEach(ko -> ko.setPax(pax.getOrDefault(ko.getSessionId(), 0)));
    }

    private String newKitchenNo() {
        return "K" + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }
}
