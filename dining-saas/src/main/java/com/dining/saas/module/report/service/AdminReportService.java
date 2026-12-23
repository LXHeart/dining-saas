package com.dining.saas.module.report.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.job.mapper.DailyCheckLogMapper;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 商户端报表与对账（接口清单 R01–R06）。
 *
 * <p>统一净营业额口径（CR23-007，与 T13 日结同式）：窗口内支付合计 − 窗口内成功退款
 * （退款按 {@code refunded_at} 发生日归属；建议前端标注「净营业额」）。
 * R01/R04 按支付时间、R02/R03 按下单时间，两套口径与日结对账可能有跨日差异 ——
 * 对账以 R05/R06 为准。
 *
 * <p>R06 手动重跑复用 {@link DailyCheckJob} 的同一套计算与 upsert 写入；
 * 重跑<b>只重算不修账</b>，且每次重跑必须写 {@code admin_operation_log} ——
 * 重跑会覆盖当日已有对账结论（uk_merchant_date_type upsert），覆盖前不留旧结果，
 * 谁在什么时候重跑过必须有迹可查。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminReportService {

    /** R02 导出：区间 ≤ 92 天、≤ 10 万行（超出拒绝，提示缩小范围） */
    private static final int MAX_EXPORT_DAYS = 92;
    private static final int MAX_EXPORT_ROWS = 100_000;

    /** R06 防刷：同一商户重跑每 10 分钟最多一次 */
    private static final long RERUN_INTERVAL_MS = 10 * 60 * 1000L;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AdminReportMapper reportMapper;
    private final ReportAccess access;
    private final MemberMapper memberMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final DailyCheckLogMapper checkLogMapper;
    private final SecretCipher secretCipher;
    private final DailyCheckJob dailyCheckJob;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    /** R06 防刷的商户级时间戳（进程内；多实例部署时应换成 Redis，自用阶段够用） */
    private record RerunReservation(long startedAt, java.util.UUID owner, boolean completed) {}
    private final ConcurrentHashMap<Long, RerunReservation> lastRerunAt = new ConcurrentHashMap<>();

    /* ==================== R01 经营概览 ==================== */

    public record OverviewCards(long payAmount, long orderCount, long avgOrderAmount,
                                Long newMemberCount) {
    }

    public record TrendPoint(String date, long payAmount, long orderCount) {
    }

    public record TopDish(String dishName, long qty, long payableAmount) {
    }

    public record OverviewResult(OverviewCards cards, List<TrendPoint> trend,
                                 List<TopDish> top5Dishes, List<String> restrictedMetrics) {
    }

    public OverviewResult overview(String date, Long shopId, Integer trendDays) {
        return overview(date, shopId, trendDays, 1);
    }

    public OverviewResult overview(String date, Long shopId, Integer trendDays, Integer rangeDays) {
        var scope = access.read("overview:view", shopId);
        // 契约（R01）：date 可选，缺省默认今天（与 T13 日结报表同款写法）
        LocalDate day = (date == null || date.isBlank()) ? LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")) : parseDate(date, null);
        int days = trendDays == null ? 7 : trendDays;
        if (days != 1 && days != 7 && days != 14 && days != 30) {
            throw new BizException(ResultCode.PARAM_ERROR, "趋势天数只支持 1 / 7 / 14 / 30");
        }

        int windowDays = rangeDays == null ? 1 : rangeDays;
        if (windowDays != 1 && windowDays != 7) {
            throw new BizException(ResultCode.PARAM_ERROR, "统计范围只支持 1 / 7 天");
        }
        LocalDate windowStart = day.minusDays(windowDays - 1L);

        /* 四卡（净口径，按选定日期窗） */
        AdminReportMapper.DayStat stat = reportMapper.dayOrderStat(
                windowStart.atStartOfDay(), day.plusDays(1).atStartOfDay(), scope);
        long orderCount = stat == null || stat.getOrderCount() == null ? 0 : stat.getOrderCount();
        long payAmount = stat == null || stat.getPayAmount() == null ? 0 : stat.getPayAmount();
        Long newMembers = scope.isAll() ? reportMapper.newMemberCount(
                windowStart.atStartOfDay(), day.plusDays(1).atStartOfDay()) : null;
        OverviewCards cards = new OverviewCards(payAmount, orderCount,
                orderCount > 0 ? payAmount / orderCount : 0, newMembers);

        /* 趋势：近 N 天（含当天）；无单的日期补 0，前端画的是连续曲线。
           净口径（CR23-007）：每天 gross（支付日）− 当日成功退款（refunded_at 发生日），
           与日结 netAmount 同式 */
        LocalDate trendFrom = day.minusDays(days - 1L);
        Map<String, AdminReportMapper.TrendRow> byDate = new HashMap<>();
        for (AdminReportMapper.TrendRow r : reportMapper.trendRows(
                trendFrom.atStartOfDay(), day.plusDays(1).atStartOfDay(), scope)) {
            byDate.put(r.getDate(), r);
        }
        Map<String, Long> refundByDate = new HashMap<>();
        for (AdminReportMapper.RefundTrendRow r : reportMapper.refundTrendRows(
                trendFrom.atStartOfDay(), day.plusDays(1).atStartOfDay(), scope)) {
            refundByDate.put(r.getDate(), r.getRefundAmount() == null ? 0L : r.getRefundAmount());
        }
        List<TrendPoint> trend = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = trendFrom.plusDays(i);
            AdminReportMapper.TrendRow r = byDate.get(d.toString());
            long gross = r == null || r.getPayAmount() == null ? 0 : r.getPayAmount();
            long refund = refundByDate.getOrDefault(d.toString(), 0L);
            trend.add(new TrendPoint(d.toString(), gross - refund,
                    r == null || r.getOrderCount() == null ? 0 : r.getOrderCount()));
        }

        /* TOP5：按下单时间落在统计范围、净销量口径 */
        List<TopDish> top5 = reportMapper.dishRank(
                        windowStart.atStartOfDay(), day.plusDays(1).atStartOfDay(), scope, true, 5)
                .stream()
                .map(r -> new TopDish(r.getDishName(),
                        r.getQty() == null ? 0 : r.getQty(),
                        r.getPayableAmount() == null ? 0 : r.getPayableAmount()))
                .toList();

        return new OverviewResult(cards, trend, top5, scope.isAll() ? List.of() : List.of("NEW_MEMBER_COUNT"));
    }

    /* ==================== R02 订单报表（分页 + CSV 导出） ==================== */

    /** 校验日期区间（两模式共用），返回 [from, to) 的下单时间窗 */
    private LocalDateTime[] orderWindow(String dateStart, String dateEnd) {
        if (dateStart == null || dateStart.isBlank() || dateEnd == null || dateEnd.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择统计日期区间");
        }
        LocalDate start = parseDate(dateStart, "dateStart");
        LocalDate end = parseDate(dateEnd, "dateEnd");
        if (end.isBefore(start)) {
            throw new BizException(ResultCode.PARAM_ERROR, "结束日期不能早于开始日期");
        }
        if (start.plusDays(MAX_EXPORT_DAYS).isBefore(end.plusDays(1))) {
            throw new BizException(ResultCode.PARAM_ERROR, "一次最多导出 " + MAX_EXPORT_DAYS + " 天的数据");
        }
        return new LocalDateTime[]{start.atStartOfDay(), end.plusDays(1).atStartOfDay()};
    }

    public PageResult<AdminReportMapper.OrderReportRow> orderReport(String dateStart, String dateEnd,
                                                                    Long shopId, Integer status,
                                                                    String orderNo,
                                                                    long page, long pageSize) {
        var scope = access.read("report:view", shopId);
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页条数不能超过 100");
        }
        LocalDateTime[] window = orderWindow(dateStart, dateEnd);
        long total = reportMapper.orderReportCount(window[0], window[1], scope, status, orderNo);
        List<AdminReportMapper.OrderReportRow> rows = total == 0 ? List.of()
                : reportMapper.orderReport(window[0], window[1], scope, status, orderNo,
                        (page - 1) * pageSize, (int) pageSize);
        return PageResult.of(page, pageSize, total, rows);
    }

    /**
     * 导出 CSV 文本（UTF-8 BOM 防 Excel 乱码）。
     * 实付五渠道列（积分 / 本金 / 赠送金 / 微信 / 现金）必须保留 ——
     * 五列之和 == payAmount 是退款按渠道分摊的审计基础，不得只导合计。
     */
    public record CsvExport(String content, com.dining.saas.security.ReportScope scope) {}

    public void verifyExport(CsvExport result) { access.verifyExport(result.scope()); }

    public CsvExport orderReportCsv(String dateStart, String dateEnd, Long shopId,
                                 Integer status, String orderNo) {
        var scope = access.export(shopId);
        LocalDateTime[] window = orderWindow(dateStart, dateEnd);
        List<AdminReportMapper.OrderReportRow> rows = reportMapper.orderReport(
                window[0], window[1], scope, status, orderNo, 0, MAX_EXPORT_ROWS + 1);
        if (rows.size() > MAX_EXPORT_ROWS) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "导出结果超过 " + MAX_EXPORT_ROWS + " 行，请缩小日期范围");
        }

        StringBuilder sb = new StringBuilder("\uFEFF");   // UTF-8 BOM
        sb.append("订单号,下单时间,门店ID,状态,原价合计(分),优惠合计(分),积分抵现(分),")
                .append("储值本金(分),储值赠送金(分),微信支付(分),现金实付(分),实付合计(分),会员ID,备注\r\n");
        for (AdminReportMapper.OrderReportRow r : rows) {
            sb.append(csv(r.getOrderNo())).append(',')
                    .append(r.getCreatedAt() == null ? "" : DATETIME.format(r.getCreatedAt())).append(',')
                    .append(r.getShopId() == null ? "" : r.getShopId()).append(',')
                    .append(orderStatusText(r.getStatus())).append(',')
                    .append(nvl(r.getOriginAmount())).append(',')
                    .append(nvl(r.getDiscountAmount())).append(',')
                    .append(nvl(r.getPointAmount())).append(',')
                    .append(nvl(r.getStoredPrincipalAmount())).append(',')
                    .append(nvl(r.getStoredGiftAmount())).append(',')
                    .append(nvl(r.getWxpayAmount())).append(',')
                    .append(nvl(r.getCashAmount())).append(',')
                    .append(nvl(r.getPayAmount())).append(',')
                    .append(r.getMemberId() == null ? "" : r.getMemberId()).append(',')
                    .append(csv(r.getRemark())).append("\r\n");
        }
        return new CsvExport(sb.toString(), scope);
    }

    /* ==================== R03 菜品销量排行 ==================== */

    public record DishRankItem(int rank, Long dishId, String dishName, long qty,
                               long payableAmount) {
    }

    public List<DishRankItem> dishRank(String dateStart, String dateEnd, Long shopId,
                                       Integer limit, Boolean net) {
        var scope = access.read("report:view", shopId);
        if (dateStart == null || dateStart.isBlank() || dateEnd == null || dateEnd.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择统计日期区间");
        }
        int size = limit == null ? 20 : limit;
        if (size < 1 || size > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "排行条数必须在 1–100 之间");
        }
        boolean netQty = !Boolean.FALSE.equals(net);   // 缺省净销量（qty − refund_qty）
        LocalDateTime from = parseDate(dateStart, "dateStart").atStartOfDay();
        LocalDateTime to = parseDate(dateEnd, "dateEnd").plusDays(1).atStartOfDay();

        List<DishRankItem> items = new ArrayList<>();
        int rank = 1;
        for (AdminReportMapper.DishRankRow r : reportMapper.dishRank(from, to, scope, netQty, size)) {
            items.add(new DishRankItem(rank++, r.getDishId(), r.getDishName(),
                    r.getQty() == null ? 0 : r.getQty(),
                    r.getPayableAmount() == null ? 0 : r.getPayableAmount()));
        }
        return items;
    }

    /* ==================== R04 会员消费报表 ==================== */

    public record MemberConsumeItem(Long memberId, String nickname, String phoneMasked,
                                    int level, String levelName, long orderCount,
                                    long totalPayAmount, long totalWxpayAmount, long totalCashAmount,
                                    LocalDateTime lastConsumedAt) {
    }

    public PageResult<MemberConsumeItem> memberReport(String dateStart, String dateEnd,
                                                      String orderBy,
                                                      long page, long pageSize) {
        return memberReport(dateStart, dateEnd, null, orderBy, page, pageSize);
    }
    public PageResult<MemberConsumeItem> memberReport(String dateStart, String dateEnd,
                                                      Long shopId, String orderBy,
                                                      long page, long pageSize) {
        var scope = access.read("report:view", shopId);
        if (dateStart == null || dateStart.isBlank() || dateEnd == null || dateEnd.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请选择统计日期区间");
        }
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页条数不能超过 100");
        }
        String order = switch (orderBy == null ? "" : orderBy) {
            case "totalPayAmount", "orderCount", "lastConsumedAt" -> orderBy;
            case "" -> "totalPayAmount";
            default -> throw new BizException(ResultCode.PARAM_ERROR,
                    "排序字段只支持 totalPayAmount / orderCount / lastConsumedAt");
        };
        LocalDateTime from = parseDate(dateStart, "dateStart").atStartOfDay();
        LocalDateTime to = parseDate(dateEnd, "dateEnd").plusDays(1).atStartOfDay();

        if (!from.isBefore(to)) throw new BizException(ResultCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        if (page - 1 > Long.MAX_VALUE / pageSize) throw new BizException(ResultCode.PARAM_ERROR, "分页范围过大");
        long total = reportMapper.memberConsumeCount(from, to, scope);
        List<MemberConsumeItem> items = List.of();
        if (total > 0) {
            List<AdminReportMapper.MemberConsumeRow> rows = reportMapper.memberConsume(
                    from, to, scope, order, (page - 1) * pageSize, (int) pageSize);

            // 展示档案（昵称 / 手机号掩码 / 等级）按页内 id 批量补齐
            Map<Long, Member> members = new HashMap<>();
            if (!rows.isEmpty()) {
                List<Long> ids = rows.stream().map(AdminReportMapper.MemberConsumeRow::getMemberId).toList();
                for (Member m : memberMapper.selectBatchIds(ids)) {
                    members.put(m.getId(), m);
                }
            }
            Map<Integer, String> levelNames = levelNames();

            items = rows.stream().map(r -> {
                Member m = members.get(r.getMemberId());
                int level = m == null || m.getLevel() == null ? 1 : m.getLevel();
                return new MemberConsumeItem(
                        r.getMemberId(),
                        m == null ? null : m.getNickname(),
                        m == null ? null : mask(decryptQuietly(m.getPhoneEnc())),
                        level, levelNames.get(level),
                        r.getOrderCount() == null ? 0 : r.getOrderCount(),
                        r.getTotalPayAmount() == null ? 0 : r.getTotalPayAmount(),
                        r.getTotalWxpayAmount() == null ? 0 : r.getTotalWxpayAmount(),
                        r.getTotalCashAmount() == null ? 0 : r.getTotalCashAmount(),
                        r.getLastConsumedAt());
            }).toList();
        }
        return PageResult.of(page, pageSize, total, items);
    }

    /* ==================== R05 日结对账结果 ==================== */

    public List<DailyCheckLog> checkLogs(String date, String dateStart, String dateEnd,
                                         Integer checkType, Integer status) {
        access.all("report:view");
        LambdaQueryWrapper<DailyCheckLog> w = new LambdaQueryWrapper<DailyCheckLog>()
                .eq(DailyCheckLog::getMerchantId, TenantContext.getTenantId());
        boolean hasDate = date != null && !date.isBlank();
        boolean hasRange = (dateStart != null && !dateStart.isBlank())
                || (dateEnd != null && !dateEnd.isBlank());
        if (hasDate && hasRange) {
            throw new BizException(ResultCode.PARAM_ERROR, "date 与日期区间只能二选一");
        }
        if (hasDate) {
            w.eq(DailyCheckLog::getCheckDate, parseDate(date, "date"));
        } else if (hasRange) {
            LocalDate start = parseDate(dateStart, "dateStart");
            LocalDate end = parseDate(dateEnd, "dateEnd");
            if (end.isBefore(start)) {
                throw new BizException(ResultCode.PARAM_ERROR, "结束日期不能早于开始日期");
            }
            w.ge(DailyCheckLog::getCheckDate, start).le(DailyCheckLog::getCheckDate, end);
        } else {
            w.ge(DailyCheckLog::getCheckDate, LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(6));   // 缺省最近 7 天
        }
        if (checkType != null) {
            if (checkType < 1 || checkType > 4) {
                throw new BizException(ResultCode.PARAM_ERROR, "对账类型筛选值非法");
            }
            w.eq(DailyCheckLog::getCheckType, checkType);
        }
        if (status != null) {
            if (status != 0 && status != 1) {
                throw new BizException(ResultCode.PARAM_ERROR, "对账状态筛选值非法");
            }
            w.eq(DailyCheckLog::getStatus, status);
        }
        return dailyCheckLogList(w);
    }

    private List<DailyCheckLog> dailyCheckLogList(LambdaQueryWrapper<DailyCheckLog> w) {
        return checkLogMapper.selectList(w.orderByDesc(DailyCheckLog::getCheckDate)
                .orderByAsc(DailyCheckLog::getCheckType));
    }

    public DailyCheckJob.NotifyProgress checkProgress() {
        access.all("report:view");
        return dailyCheckJob.notifyProgress();
    }

    /* ==================== R06 手动重跑对账 ★ ==================== */

    public record RerunRequest(String date, List<Integer> checkTypes, Boolean confirm) {
    }

    public record RerunResult(String date, List<DailyCheckLog> results, long costMs) {
    }

    /**
     * 手动重跑（★ 高危：二次确认 + 强制写操作日志）。
     * 复用 {@link DailyCheckJob#checkOne} 与定时任务同一套计算与 upsert 写入，
     * 结果覆盖当日已有结论。重跑只重算不修账：发现不平按 detailJson 定位差异，
     * 人工处理（如 MB05 冲正）后再次重跑验证 —— 绝不允许改余额迎合流水。
     */
    public RerunResult rerun(RerunRequest request) {
        access.all("report:view");
        if (request == null || !Boolean.TRUE.equals(request.confirm())) {
            throw new BizException(ResultCode.PARAM_MISSING, "请先确认再重跑对账");
        }
        LocalDate day = request.date() == null || request.date().isBlank()
                ? LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
                : parseDate(request.date(), "date");
        if (day.isAfter(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
            throw new BizException(ResultCode.PARAM_ERROR, "对账日期不能晚于今天");
        }
        List<Integer> types = request.checkTypes() == null || request.checkTypes().isEmpty()
                ? List.of(1, 3)
                : request.checkTypes();
        for (Integer t : types) {
            if (t == null || (t != 1 && t != 3 && t != 4)) {
                // 2 积分总分仍是字典预留项，计算未接入
                throw new BizException(ResultCode.PARAM_ERROR,
                        "对账类型暂只支持 1（储值总分）、3（冻结悬挂）与 4（微信收款对账）");
            }
        }

        Long merchantId = TenantContext.getTenantId();
        long begin = System.currentTimeMillis();
        RerunReservation reservation = new RerunReservation(begin, java.util.UUID.randomUUID(), false);
        lastRerunAt.compute(merchantId, (id, current) -> {
            if (current != null && (!current.completed() || begin - current.startedAt() < RERUN_INTERVAL_MS)) {
                throw new BizException(ResultCode.TOO_MANY_REQUESTS, "对账重跑每 10 分钟最多一次，请稍后再试");
            }
            return reservation;
        });

        boolean committed = false;
        try {
            // Potentially long scans hold no actor or business write locks.
            List<DailyCheckLog> drafts = dailyCheckJob.calculate(day, types);
            var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            RerunResult result = tx.execute(status -> {
                access.allWrite("report:view", null);
                List<DailyCheckLog> results = dailyCheckJob.persist(drafts);
                AdminOperationLog opLog = new AdminOperationLog();
                opLog.setId(idGenerator.nextId());
                opLog.setUserId(UserContext.getUserId());
                opLog.setIp(clientIp());
                opLog.setModule("report");
                opLog.setAction("rerun_daily_check");
                opLog.setTargetType("daily_check");
                opLog.setBeforeJson(null);
                opLog.setAfterJson("{\"date\":\"" + day + "\",\"checkTypes\":" + types + "}");
                operationLogMapper.insert(opLog);
                return new RerunResult(day.toString(), results, System.currentTimeMillis() - begin);
            });
            committed = true;
            lastRerunAt.replace(merchantId, reservation, new RerunReservation(begin, reservation.owner(), true));
            log.warn("★ daily check rerun: merchant={}, date={}, types={}, costMs={}, operator={}",
                    merchantId, day, types, result.costMs(), UserContext.getUserId());
            return result;
        } catch (RuntimeException | Error failure) {
            // A failed attempt cannot clear a later reservation for the same tenant.
            if (!committed) lastRerunAt.remove(merchantId, reservation);
            throw failure;
        }
    }

    /* ==================== helpers ==================== */

    /** 高危留痕的客户端 IP（R07 审计维度：谁在哪台机器动的账）。非 Web 线程（定时任务）返回 null */
    private String clientIp() {
        try {
            var attrs = (org.springframework.web.context.request.ServletRequestAttributes)
                    org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            return attrs == null ? null : attrs.getRequest().getRemoteAddr();
        } catch (Exception e) {
            return null;
        }
    }

    private LocalDate parseDate(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    (field == null ? "日期" : field) + "格式应为 yyyy-MM-dd");
        }
        try {
            return LocalDate.parse(raw.trim(), DATE);
        } catch (DateTimeParseException e) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    (field == null ? "日期" : field) + "格式应为 yyyy-MM-dd：" + raw);
        }
    }

    private Map<Integer, String> levelNames() {
        Map<Integer, String> names = new HashMap<>();
        for (MemberLevelConfig c : levelConfigMapper.activeList()) {
            if (c.getLevel() != null) {
                names.put(c.getLevel(), c.getName());
            }
        }
        return names;
    }

    private String decryptQuietly(byte[] packed) {
        if (packed == null || packed.length == 0) {
            return null;
        }
        try {
            return secretCipher.decryptToString(packed);
        } catch (Exception e) {
            log.warn("phone_enc decrypt failed, skip row: {}", e.getMessage());
            return null;
        }
    }

    /** 掩码：138****6299；非 11 位时保守全遮 */
    static String mask(String phone) {
        if (phone == null) {
            return null;
        }
        if (phone.length() == 11) {
            return phone.substring(0, 3) + "****" + phone.substring(7);
        }
        return "****";
    }

    private static String orderStatusText(Integer status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case 0 -> "待支付";
            case 1 -> "已支付";
            case 2 -> "制作中";
            case 3 -> "已完成";
            case 4 -> "已取消";
            case 5 -> "退款中";
            case 6 -> "已退款";
            default -> String.valueOf(status);
        };
    }

    /** CSV 字段转义：含逗号 / 引号 / 换行时整体加引号，引号翻倍。
     *  公式注入防护：以 = + - @ 开头的自由文本（remark / 单号）前置单引号，
     *  防止商户用 Excel 打开导出文件时执行外链公式（CSV injection）。 */
    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        String v = !value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0
                ? "'" + value : value;
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return '"' + v.replace("\"", "\"\"") + '"';
        }
        return v;
    }

    private static long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
