package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * 桌台会话（M12 扫码绑定 / M13 会话查询）。
 *
 * <p>桌台实体与 Mapper 统一取自 {@code module.table}（T01–T06 的域主），
 * 本服务只做 C 端扫码视角的开台与查询。
 *
 * <p><b>并发开台防护（本类核心）</b>：同桌两人同时扫空桌码，只允许开出一个会话。
 * 做法是入口就对桌台行 {@code SELECT ... FOR UPDATE} ——
 * 锁到事务结束，后到的事务会等先到的提交，醒来时桌台已是「用餐中」，
 * 顺理成章走复用分支（加菜 / 同桌多人扫码场景）。
 * 靠"先查再插"不加锁，是双开事故的直接配方。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TableSessionService {

    /** 已取消 / 已整单退款的订单不计入"已消费" */
    private static final int ORDER_CANCELED = 4;
    private static final int ORDER_REFUNDED = 6;

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.BASIC_ISO_DATE;

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final DiningTableMapper tableMapper;
    private final DiningSessionMapper sessionMapper;
    private final TableAreaMapper areaMapper;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.module.table.service.SessionAccessService sessionAccess;

    /* ==================== 请求 / 响应结构 ==================== */

    /** M12 请求体：二维码内容即 qrToken，对外不暴露桌台 id */
    public record BindRequest(String qrToken) {
    }

    public record BindVO(String sessionNo, String shopId, String tableNo, String areaName, int seats,
                         Integer peopleCount, long totalAmount, int status, long openedAt, boolean isNew, long peopleVersion,
                         Map<String,Object> peopleConstraints, String amountScope) {
    }

    public record SessionVO(String sessionNo, String shopId, String tableNo, Integer peopleCount, int status,
                            long totalAmount, long openedAt, Long closedAt, List<OrderVO> orders, long peopleVersion, String amountScope) {
    }

    public record OrderVO(String orderNo, int status, long payAmount, long createdAt,
                          List<OrderLineVO> items) {
    }

    /** 套餐父子行按 order_item 口径原样展开（与 KDS 一致） */
    public record OrderLineVO(String dishName, int qty, long unitPrice, long payableAmount) {
    }

    /* ==================== M12 扫码绑定桌台 ==================== */

    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public BindVO bind(String qrToken) {
        var permit=admission.begin();
        if (qrToken == null || qrToken.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "桌码无效，请重新扫码");
        }

        // 锁行读：并发扫码在同一行上排队，醒来看到的一定是提交后的最新状态。
        // uk_qr_token 全局唯一 + 租户条件 → 查不到就是「别家桌码或不存在」。
        DiningTable table = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getQrToken, qrToken)
                .last("FOR UPDATE"));
        if (table == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌码无效，请联系店员");
        }
        if (Integer.valueOf(3).equals(table.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该桌台已停用，请换桌或联系店员");
        }
        if (Integer.valueOf(2).equals(table.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该桌台正在清理中，请稍候");
        }

        // 用餐中 → 直接返回既有会话（同桌多人扫码 / 加菜回来）
        if (table.getSessionId() != null) {
            DiningSession exist = sessionMapper.selectById(table.getSessionId());
            if (exist != null && Integer.valueOf(1).equals(exist.getStatus())) {
                return toBindVO(exist, table, false);
            }
            // 桌台占用标记与会话状态脱节（结账未收口等）：走开台兜底，occupy 的条件会再拦一次
        }

        permit.require(table.getShopId(),"TABLE_OPEN");
        // 空闲 → 开台。occupy（status=0 才能占）做数据库级双开保险；
        // 会话号并发撞号时换号重试，uk_merchant_session_no 兜底唯一。
        for (int attempt = 1; attempt <= 3; attempt++) {
            DiningSession fresh = new DiningSession();
            fresh.setId(idGenerator.nextId());
            fresh.setMerchantId(TenantContext.getTenantId());
            fresh.setShopId(table.getShopId());
            fresh.setTableId(table.getId());
            fresh.setSessionNo(nextSessionNo(attempt));
            fresh.setStatus(1);
            fresh.setTotalAmount(0L);
            fresh.setOpenedAt(LocalDateTime.now());
            try {
                sessionMapper.insert(fresh);
            } catch (DuplicateKeyException e) {
                log.warn("session_no 撞号，换号重试（第 {} 次）：merchant={}", attempt, fresh.getMerchantId());
                continue;
            }

            int n = tableMapper.occupy(table.getId(), fresh.getId());
            if (n == 1) {
                log.info("session opened: no={}, tableNo={}, merchant={}",
                        fresh.getSessionNo(), table.getTableNo(), fresh.getMerchantId());
                return toBindVO(fresh, table, true);
            }

            // 入口已锁行，正常空闲桌台必然占得上。走到这里只剩脏状态
            // （status=1 但挂的会话不可复用 / session_id 脱节）—— 按不可用拒绝，不静默双开。
            // 抛异常回滚整个事务，刚插入的会话行一并撤销。
            log.error("occupy 未命中（桌台状态脏）：table={}, status={}, sessionId={}",
                    table.getId(), table.getStatus(), table.getSessionId());
            throw new BizException(ResultCode.BIZ_ERROR, "该桌台暂不可用，请重新扫码");
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, "开台繁忙，请重新扫码");
    }

    /* ==================== M13 当前开台会话 ==================== */

    public SessionVO session(String sessionNo) {
        DiningSession s = sessionMapper.selectOne(new LambdaQueryWrapper<DiningSession>()
                .eq(DiningSession::getSessionNo, sessionNo));
        if (s == null) {
            // uk_merchant_session_no 是商户内唯一，跨商户会话号被租户条件过滤 → 同样查不到
            throw new BizException(ResultCode.BIZ_ERROR, "未找到该桌台的用餐会话");
        }

        sessionAccess.requireBound(s.getId());
        DiningTable table = tableMapper.selectById(s.getTableId());
        List<Order> orders = orderMapper.selectList(com.dining.saas.module.mini.service.CustomerOrderAccess.restrict(new LambdaQueryWrapper<Order>(),
                        com.dining.saas.security.UserContext.optionalMemberId())
                .eq(Order::getSessionId, s.getId())
                .orderByAsc(Order::getCreatedAt)
                .orderByAsc(Order::getId));
        Map<Long, List<OrderItem>> itemsByOrder = loadItems(orders);

        return new SessionVO(s.getSessionNo(), String.valueOf(s.getShopId()),
                table == null ? null : table.getTableNo(),
                s.getPeopleCount(), nvl(s.getStatus()), consumedAmount(s, orders),
                epochMillis(s.getOpenedAt()), s.getClosedAt() == null ? null : epochMillis(s.getClosedAt()),
                orders.stream().map(o -> new OrderVO(o.getOrderNo(), nvl(o.getStatus()),
                        nvl(o.getPayAmount()), epochMillis(o.getCreatedAt()),
                        itemsByOrder.getOrDefault(o.getId(), List.of()).stream()
                                .map(i -> new OrderLineVO(i.getDishNameSnapshot(), nvl(i.getQty()),
                                        nvl(i.getUnitPrice()), nvl(i.getPayableAmount())))
                                .toList()))
                        .toList(), nvl(s.getPeopleVersion()), "SELF");
    }

    /* ==================== helpers ==================== */

    /**
     * 已消费口径：
     * <ul>
     *   <li><b>用餐中</b>：按订单实时汇总（含未支付，剔除已取消/已整单退款）——
     *       {@code dining_session.total_amount} 由结账流程收口，开台期间不能拿它当实时值；</li>
     *   <li>终态仍只汇总本人订单，绝不返回全桌定格总额。</li>
     * </ul>
     */
    private long consumedAmount(DiningSession s, List<Order> orders) {
        return orders.stream()
                .filter(o -> !Integer.valueOf(ORDER_CANCELED).equals(o.getStatus())
                        && !Integer.valueOf(ORDER_REFUNDED).equals(o.getStatus()))
                .mapToLong(o -> nvl(o.getPayAmount()))
                .sum();
    }

    private Map<Long, List<OrderItem>> loadItems(List<Order> orders) {
        if (orders.isEmpty()) {
            return Map.of();
        }
        List<Long> orderIds = orders.stream().map(Order::getId).toList();
        // groupingBy 保留 encounter order，行内已按 sort 升序
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, orderIds)
                        .orderByAsc(OrderItem::getSort))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
    }

    private BindVO toBindVO(DiningSession s, DiningTable t, boolean isNew) {
        sessionAccess.bind(s.getId());
        String areaName = null;
        if (t.getAreaId() != null) {
            TableArea area = areaMapper.selectById(t.getAreaId());
            areaName = area == null ? null : area.getName();
        }
        List<Order> ownOrders=orderMapper.selectList(com.dining.saas.module.mini.service.CustomerOrderAccess.restrict(
                new LambdaQueryWrapper<Order>(),com.dining.saas.security.UserContext.optionalMemberId()).eq(Order::getSessionId,s.getId()));
        return new BindVO(s.getSessionNo(), String.valueOf(s.getShopId()), t.getTableNo(), areaName,
                nvl(t.getSeats()), s.getPeopleCount(), consumedAmount(s,ownOrders),
                nvl(s.getStatus()), epochMillis(s.getOpenedAt()), isNew, nvl(s.getPeopleVersion()),
                Map.of("min",1,"max",99,"policy","DEMO_REVERSIBLE"),"SELF");
    }

    /**
     * 会话号：{@code S + yyyyMMdd + 日内序号}（如 S20261014001），商户内唯一。
     *
     * <p>首选序号 = 当日已有会话数 + 1（READ COMMITTED 下近似递增）；
     * 并发撞号（uk 冲突）后换<b>随机后缀</b>重试 —— 宁可号码难看点，不能开不了台。
     */
    private String nextSessionNo(int attempt) {
        String day = "S" + LocalDate.now().format(DAY_FMT);
        if (attempt == 1) {
            Long today = sessionMapper.selectCount(new LambdaQueryWrapper<DiningSession>()
                    .likeRight(DiningSession::getSessionNo, day));
            long seq = (today == null ? 0 : today) + 1;
            return day + String.format("%03d", seq);
        }
        return day + String.format("%03d", ThreadLocalRandom.current().nextInt(1000))
                + String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
    }

    private long epochMillis(LocalDateTime t) {
        return t.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
    }

    private int nvl(Integer v) {
        return v == null ? 0 : v;
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
