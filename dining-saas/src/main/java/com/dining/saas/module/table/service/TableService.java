package com.dining.saas.module.table.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 桌台（接口清单 T01–T06）。
 *
 * <p>状态机（{@code dining_table.status}）：
 * <pre>
 *   0空闲 --开台T02--> 1用餐中 --结完最后一单T09--> 2待清 --清台T05--> 0空闲
 *                          \--转台T04--> 旧桌0空闲、新桌1用餐中
 *                          \--并台T03--> 源桌0空闲（源会话 status=4 留痕）
 *   3停用：不参与任何流转
 * </pre>
 *
 * <p>并台<b>不物理删除源会话</b>（{@code merged_to} 留痕是清单 T03 的原文要求），
 * 转台只改归属不产生新订单 —— 两者的钱都跟着会话走。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TableService {

    /** 桌台：0空闲 1用餐中 2待清理 3停用 */
    private static final int T_FREE = 0;
    private static final int T_BUSY = 1;
    private static final int T_DISABLED = 3;

    /** 会话：1用餐中 4已并台（2已结账 3已取消 只判非 1） */
    private static final int S_DINING = 1;
    private static final int S_SETTLED = 2;

    private final com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    private final TableAreaMapper areaMapper;
    private final DiningTableMapper tableMapper;
    private final DiningSessionMapper sessionMapper;
    private final ShopMapper shopMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final OrderMapper orderMapper;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.module.merchant.service.OpeningTableWriterTx tableWriter;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    private final SecureRandom random = new SecureRandom();

    /** 桌码二维码内容前缀，拼 {@code dining.pay.public-base-url} */
    @Value("${dining.pay.public-base-url:}")
    private String publicBaseUrl;

    /* ==================== T01 桌台列表 ==================== */

    /** 区域（含其下桌台）。待清桌的 summary 带已结金额与 closedAt（「已结账 X 分钟」）；
     *  allPaid：用餐中会话是否已无待支付订单（R8——看板据此给全付桌台清台入口） */
    public record SessionSummary(String sessionNo, Integer peopleCount,
                                 long totalAmount, LocalDateTime openedAt,
                                 LocalDateTime closedAt, boolean allPaid, long peopleVersion) {
    }

    public record TableView(Long tableId, String tableNo, Integer seats, Integer status,
                            SessionSummary session) {
    }

    public record AreaView(Long areaId, String name, Integer sort, List<TableView> tables) {
    }

    public record ListView(List<AreaView> areas) {
    }

    /**
     * 桌台全景图。{@code qr_token} 是桌码机密，<b>永远不出现在任何响应里</b>。
     */
    public ListView list(Long shopId) {
        var scope=scopes.requested(shopId);
        List<TableArea> areas = areaMapper.selectList(
                scope.restrict(new LambdaQueryWrapper<TableArea>(),TableArea::getShopId)
                        .eq(TableArea::getStatus, 1)
                        .orderByAsc(TableArea::getSort));

        List<DiningTable> tables = tableMapper.selectList(
                scope.restrict(new LambdaQueryWrapper<DiningTable>(),DiningTable::getShopId)
                        .ne(DiningTable::getStatus, T_DISABLED)
                        .orderByAsc(DiningTable::getTableNo));

        // 占用中的桌批量取会话摘要，别在循环里逐张查
        Map<Long, DiningSession> sessions = new HashMap<>();
        for (DiningTable t : tables) {
            if (t.getSessionId() != null && !sessions.containsKey(t.getSessionId())) {
                DiningSession s = sessionMapper.selectById(t.getSessionId());
                if (s != null && java.util.Objects.equals(s.getShopId(),t.getShopId()) && scope.allows(s.getShopId())) {
                    sessions.put(t.getSessionId(), s);
                }
            }
        }

        // 用餐中会话批量查待支付单（R8）：全付的用餐桌在看板上给出「已付清/可清台」信号
        List<Long> diningIds = sessions.values().stream()
                .filter(s -> s.getStatus() == S_DINING)
                .map(DiningSession::getId)
                .toList();
        Set<Long> withPending = diningIds.isEmpty() ? Set.of()
                : orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .in(Order::getSessionId, diningIds)
                        .eq(Order::getStatus, 0))
                .stream().map(Order::getSessionId).collect(Collectors.toSet());

        Map<Long, List<TableView>> byArea = new HashMap<>();
        List<TableView> ungrouped = new ArrayList<>();
        for (DiningTable t : tables) {
            DiningSession s = t.getSessionId() == null ? null : sessions.get(t.getSessionId());
            // 会话摘要：用餐中（实时消费）或已结账（待清桌的「已结金额/结账时间」）。
            // 已并台(4)/其他终态不挂 —— 桌已被释放，摘要无处可归
            boolean attach = s != null
                    && (s.getStatus() == S_DINING || Integer.valueOf(S_SETTLED).equals(s.getStatus()));
            // 待支付单只可能挂在用餐中会话上；已终结会话恒为 allPaid
            boolean allPaid = attach && (s.getStatus() != S_DINING
                    || !withPending.contains(s.getId()));
            TableView view = new TableView(t.getId(), t.getTableNo(), t.getSeats(), t.getStatus(),
                    attach ? new SessionSummary(s.getSessionNo(), s.getPeopleCount(),
                            s.getTotalAmount() == null ? 0L : s.getTotalAmount(),
                            s.getOpenedAt(), s.getClosedAt(), allPaid, s.getPeopleVersion()==null?0:s.getPeopleVersion()) : null);
            if (t.getAreaId() == null) {
                ungrouped.add(view);            // 没挂区域的桌也要展示，不能悄悄消失
            } else {
                byArea.computeIfAbsent(t.getAreaId(), k -> new ArrayList<>()).add(view);
            }
        }

        List<AreaView> out = new ArrayList<>();
        for (TableArea a : areas) {
            out.add(new AreaView(a.getId(), a.getName(), a.getSort(),
                    byArea.getOrDefault(a.getId(), List.of())));
        }
        // 未配区域的桌归入「未分组」，放在最后 —— 宁可多一组，不可丢一张桌
        if (!ungrouped.isEmpty()) {
            out.sort(Comparator.comparing(AreaView::sort, Comparator.nullsLast(Comparator.naturalOrder())));
            out.add(new AreaView(null, "未分组", Integer.MAX_VALUE, ungrouped));
        }
        return new ListView(out);
    }

    /* ==================== T02 开台 ==================== */

    public record OpenRequest(Long tableId, Integer peopleCount) {
    }

    public record OpenResult(String sessionNo, String tableNo, LocalDateTime openedAt) {
    }

    /**
     * 开台：建 {@code dining_session}（用餐中）+ 桌台置占用。
     *
     * <p>开台不产生订单 —— 消费随下单累计到会话，结账（T09）时收口。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public OpenResult open(OpenRequest req) {
        var permit=admission.begin();
        var scope=scopes.requireWrite("table:operate");
        if(req==null || req.tableId()==null || req.peopleCount()==null || req.peopleCount()<1 || req.peopleCount()>99)
            throw new BizException(ResultCode.PARAM_ERROR,"开台人数须为1–99整数");
        DiningTable table = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>().eq(DiningTable::getId,req.tableId()).last("FOR UPDATE"));
        if (table == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }
        scope.require(table.getShopId());
        permit.require(table.getShopId(),"TABLE_OPEN");
        DiningSession session = new DiningSession();
        session.setId(idGenerator.nextId());
        session.setShopId(table.getShopId());
        session.setTableId(table.getId());
        session.setSessionNo(newSessionNo());
        session.setPeopleCount(req.peopleCount());
        session.setStatus(S_DINING);
        session.setTotalAmount(0L);
        session.setOpenedBy(UserContext.getUserId());
        session.setOpenedAt(LocalDateTime.now());
        sessionMapper.insert(session);

        // 条件占用：0 行 = 并发开台 / 桌被占 / 停用，整个事务回滚（会话不落库）
        if (tableMapper.occupy(table.getId(), session.getId()) == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "该桌台当前不是空闲状态，不能开台：" + table.getTableNo());
        }

        log.info("table opened: tableNo={}, sessionNo={}, operator={}",
                table.getTableNo(), session.getSessionNo(), UserContext.getUserId());
        return new OpenResult(session.getSessionNo(), table.getTableNo(), session.getOpenedAt());
    }

    /* ==================== T03 并台 ==================== */

    public record MergeRequest(String sourceSessionNo, String targetSessionNo) {
    }

    public record MergeResult(String sourceSessionNo, String targetSessionNo, long totalAmount) {
    }

    /**
     * 并台：源会话 → 目标会话。
     *
     * <p>四件事，同一事务：
     * <ol>
     *   <li>源会话的<b>全部订单</b>（含待支付）改挂目标会话 —— 钱跟着人走；</li>
     *   <li>目标 {@code total_amount} 累计源的累计消费（待支付单结账时再计入目标）；</li>
     *   <li>源会话置 {@code status=4已并台} + {@code merged_to=目标}（<b>留痕，不删除</b>）；</li>
     *   <li>源桌释放为空闲。</li>
     * </ol>
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public MergeResult merge(MergeRequest req) {
        var scope=scopes.requireWrite("table:operate");
        DiningSession sourceObserved = mustFindSession(req.sourceSessionNo());
        DiningSession targetObserved = mustFindSession(req.targetSessionNo());
        scope.require(sourceObserved.getShopId());scope.require(targetObserved.getShopId());
        Map<Long,DiningTable> lockedTables = lockTables(sourceObserved.getTableId(), targetObserved.getTableId());
        Map<Long,DiningSession> lockedSessions = new HashMap<>();
        java.util.stream.Stream.of(sourceObserved.getId(), targetObserved.getId()).distinct().sorted()
                .forEach(id -> lockedSessions.put(id, sessionMapper.lockById(id)));
        DiningSession source = lockedSessions.get(sourceObserved.getId());
        DiningSession target = lockedSessions.get(targetObserved.getId());
        requireActiveLink(source, lockedTables.get(sourceObserved.getTableId()));
        requireActiveLink(target, lockedTables.get(targetObserved.getTableId()));
        if (!source.getShopId().equals(target.getShopId()))
            throw new BizException(ResultCode.FORBIDDEN,"不可跨门店并台");

        if (source.getId().equals(target.getId())) {
            throw new BizException(ResultCode.BIZ_ERROR, "不能把会话并入自身");
        }
        if (source.getStatus() != S_DINING) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "仅「用餐中」的会话可以并台：" + source.getSessionNo());
        }
        if (target.getStatus() != S_DINING) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "并台目标必须是「用餐中」的会话：" + target.getSessionNo());
        }
        if (target.getMergedTo() != null) {
            // 防环形：A→B 之后 B 又被并走。正常流程 merged_to 只伴随 status=4 出现，
            // 这里是数据异常的兜底 —— 环一旦成，会话归属就再也理不清了
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "目标会话已被并入其他桌，不能作为并台目标：" + target.getSessionNo());
        }

        // 1) 订单改挂目标会话（含待支付 —— 结账时金额计入目标）
        orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .eq(Order::getSessionId, source.getId()))
                .forEach(o -> {
                    scope.require(o.getShopId());
                    if(!java.util.Objects.equals(o.getShopId(),source.getShopId())) throw new BizException(ResultCode.FORBIDDEN);
                    Order up = new Order();
                    up.setId(o.getId());
                    up.setMerchantId(o.getMerchantId());
                    up.setSessionId(target.getId());
                    orderMapper.updateById(up);
                });

        // 2) 目标累计消费 += 源累计消费（源里已结过账的部分；待支付部分结账时再加）
        DiningSession upTarget = new DiningSession();
        upTarget.setId(target.getId());
        upTarget.setMerchantId(target.getMerchantId());
        upTarget.setTotalAmount(nvl(target.getTotalAmount()) + nvl(source.getTotalAmount()));
        sessionMapper.updateById(upTarget);

        // 3) 源会话终态化 + merged_to 留痕（条件更新，0 行=并发已终态，拒绝）
        if (sessionMapper.markMerged(source.getId(), target.getId()) == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "仅「用餐中」的会话可以并台：" + source.getSessionNo());
        }

        // 4) 源桌释放
        tableMapper.releaseBySession(source.getTableId(), source.getId());

        log.info("session merged: {} -> {}, orders moved, totalAmount={}",
                source.getSessionNo(), target.getSessionNo(), upTarget.getTotalAmount());
        return new MergeResult(source.getSessionNo(), target.getSessionNo(), upTarget.getTotalAmount());
    }

    /* ==================== T04 转台 ==================== */

    public record TransferRequest(String sessionNo, Long targetTableId) {
    }

    public record TransferResult(String sessionNo, String fromTableNo, String toTableNo) {
    }

    /**
     * 转台：只改归属（{@code dining_session.table_id} + 桌占用对调），不产生新订单。
     *
     * <p>厨房单的桌号是快照，转台不回改 —— 后厨按原桌出餐，店员口头告知。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public TransferResult transfer(TransferRequest req) {
        var scope=scopes.requireWrite("table:operate");
        DiningSession observed = mustFindSession(req.sessionNo());
        scope.require(observed.getShopId());
        Map<Long,DiningTable> lockedTables = lockTables(observed.getTableId(), req.targetTableId());
        DiningSession session = sessionMapper.lockById(observed.getId());
        requireActiveLink(session, lockedTables.get(observed.getTableId()));
        if (session.getStatus() != S_DINING) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "仅「用餐中」的会话可以转台：" + session.getSessionNo());
        }

        DiningTable target = lockedTables.get(req.targetTableId());
        if (target == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "目标桌台不存在");
        }
        scope.require(target.getShopId());
        if (!target.getShopId().equals(session.getShopId()))
            throw new BizException(ResultCode.FORBIDDEN,"不可跨门店转台");
        if (target.getId().equals(session.getTableId())) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "会话就在该桌，无需转台：" + target.getTableNo());
        }

        // 先占新桌（条件更新），再放旧桌 —— 顺序反了会出现两张桌同时占用同一会话的窗口
        if (tableMapper.occupy(target.getId(), session.getId()) == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "目标桌台不是空闲状态，不能转入：" + target.getTableNo());
        }
        DiningTable old = tableMapper.selectById(session.getTableId());
        tableMapper.releaseBySession(session.getTableId(), session.getId());

        DiningSession up = new DiningSession();
        up.setId(session.getId());
        up.setMerchantId(session.getMerchantId());
        up.setTableId(target.getId());
        sessionMapper.updateById(up);

        log.info("session transferred: {} {} -> {}",
                session.getSessionNo(),
                old == null ? "?" : old.getTableNo(), target.getTableNo());
        return new TransferResult(session.getSessionNo(),
                old == null ? "" : old.getTableNo(), target.getTableNo());
    }

    private Map<Long,DiningTable> lockTables(Long... ids) {
        Map<Long,DiningTable> result=new HashMap<>();
        java.util.Arrays.stream(ids).filter(java.util.Objects::nonNull).distinct().sorted().forEach(id ->
                result.put(id,tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                        .eq(DiningTable::getId,id).last("FOR UPDATE"))));
        return result;
    }
    private void requireActiveLink(DiningSession session,DiningTable table) {
        if(session==null || table==null || !Integer.valueOf(S_DINING).equals(session.getStatus())
                || !java.util.Objects.equals(session.getShopId(),table.getShopId())
                || !java.util.Objects.equals(session.getTableId(),table.getId())
                || !java.util.Objects.equals(table.getSessionId(),session.getId()))
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,"用餐会话或桌台已变化，请刷新后重试");
    }

    /* ==================== T05 清台 ==================== */

    public record CloseRequest(Long tableId) {
    }

    public record CloseResult(Long tableId, Integer status) {
    }

    /**
     * 清台：置空闲。前置 —— 该桌没有「未结消费」的用餐会话。
     *
     * <p>R8：用餐中会话若仍有待支付订单，必须先走 T09 结账；若已全部支付
     * （顾客扫码自付场景），就地终结会话后放行 —— 否则该会话永停「用餐中」：
     * close 拒（本处）、settle 拒（订单已支付），该桌永久无法清台。
     *
     * <p>停用桌（status=3）拒绝：清台只服务「用餐中 → 空闲」的收口，
     * 无条件放行会把停用桌复活成空闲桌，翻台时被再次开台。
     */
    @Transactional(rollbackFor = Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public CloseResult close(CloseRequest req) {
        var scope=scopes.requireWrite("table:operate");
        DiningTable table = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>()
                .eq(DiningTable::getId, req.tableId()).last("FOR UPDATE"));
        if (table == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }
        scope.require(table.getShopId());
        if (Integer.valueOf(T_DISABLED).equals(table.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                    "停用桌台不能清台：" + table.getTableNo());
        }
        if (table.getSessionId() != null) {
            DiningSession s = sessionMapper.lockById(table.getSessionId());
            if(s==null || !java.util.Objects.equals(s.getTableId(),table.getId()) || !java.util.Objects.equals(s.getShopId(),table.getShopId()))
                throw new BizException(ResultCode.FORBIDDEN,"桌台与用餐会话不一致，请刷新后联系管理员核对");
            scope.require(s.getShopId());
            if (s != null && s.getStatus() == S_DINING) {
                if (hasPendingOrders(s.getId())) {
                    throw new BizException(ResultCode.ORDER_STATUS_INVALID,
                            "该桌台仍有未结账消费，请先结账再清台：" + table.getTableNo());
                }
                // 全付会话就地终结（返回 0 行=并发已终结，无害），随后照常释放桌台
                sessionMapper.closeIfDining(s.getId());
            }
        }
        if (table.getStatus() == T_FREE) {
            return new CloseResult(table.getId(), T_FREE);   // 重复清台无害
        }
        tableMapper.release(table.getId());
        log.info("table closed: tableNo={}, operator={}", table.getTableNo(), UserContext.getUserId());
        return new CloseResult(table.getId(), T_FREE);
    }

    /** 该会话下是否还有待支付订单（status=0；已取消 4 不算未结） */
    private boolean hasPendingOrders(Long sessionId) {
        return !orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getSessionId, sessionId).eq(Order::getStatus, 0)
                .last("LIMIT 1 FOR UPDATE")).isEmpty();
    }

    /* ==================== T06 生成/重置桌码 ==================== */

    public record QrResult(Long tableId, String tableNo, String qrToken, String qrUrl) {
    }

    /**
     * 重置桌码：旧码立即失效（C 端按 token 反查，查不到即拒绝）。
     *
     * <p>★ 高危操作（{@code account:manage}）：写 {@code admin_operation_log} 留痕。
     * 日志里<b>不落新 token 明文</b> —— 知道"谁何时重置了哪张桌"即可，
     * token 是机密，日志会跟着采集系统满天飞。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public QrResult resetQrCode(Long tableId) {return tableWriter.reset(tableId,token->resetQrCodeWork(tableId,token));}
    private QrResult resetQrCodeWork(Long tableId,String plannedToken) {
        var scope=scopes.requireWrite("account:manage");
        DiningTable table = tableMapper.selectOne(new LambdaQueryWrapper<DiningTable>().eq(DiningTable::getId,tableId).last("FOR UPDATE"));
        if (table == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "桌台不存在");
        }

        scope.require(table.getShopId());
        String token = plannedToken==null?newQrToken():plannedToken;

        // 只改 qr_token 一个字段：updateById 只带该字段的实体，避免全量更新丢字段
        DiningTable up = new DiningTable();
        up.setId(table.getId());
        up.setMerchantId(table.getMerchantId());
        up.setQrToken(token);
        tableWriter.beforeMutation(table.getShopId(),table.getId(),table.getAreaId(),null);
        tableMapper.updateById(up);

        AdminOperationLog opLog = new AdminOperationLog();
        Long plannedAuditId=tableWriter.resetAuditId();
        opLog.setId(plannedAuditId==null?idGenerator.nextId():plannedAuditId);
        opLog.setUserId(UserContext.getUserId());
        opLog.setModule("table");
        opLog.setAction("qrcode_reset");
        opLog.setTargetType("dining_table");
        opLog.setTargetId(table.getId());
        opLog.setBeforeJson(json.createObjectNode().put("tableNo", table.getTableNo()).toString());
        opLog.setAfterJson(json.createObjectNode().put("tableNo", table.getTableNo()).put("qrToken", "***").toString());
        operationLogMapper.insert(opLog);

        log.info("table qr token reset: tableNo={}, operator={}",
                table.getTableNo(), UserContext.getUserId());
        return new QrResult(table.getId(), table.getTableNo(), token, qrUrl(token));
    }

    /* ==================== helpers ==================== */

    private DiningSession mustFindSession(String sessionNo) {
        DiningSession s = sessionMapper.selectOne(
                new LambdaQueryWrapper<DiningSession>().eq(DiningSession::getSessionNo, sessionNo));
        if (s == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "会话不存在：" + sessionNo);
        }
        return s;
    }

    /** C 端扫码落地页：{publicBaseUrl}/t/{token} */
    private String qrUrl(String token) {
        return (publicBaseUrl == null ? "" : publicBaseUrl) + "/t/" + token;
    }

    /**
     * 新桌码：16 位随机小写字母数字。唯一键 {@code uk_qr_token} 兜底防撞 ——
     * 撞了（概率低到可以忽略）由数据库拒绝，这里不做重试循环。
     */
    private String newQrToken() {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }

    /** 会话号从雪花 id 派生：全局唯一不撞号（时间戳+随机有撞号与被猜测的风险） */
    private String newSessionNo() {
        return "S" + idGenerator.nextId();
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
