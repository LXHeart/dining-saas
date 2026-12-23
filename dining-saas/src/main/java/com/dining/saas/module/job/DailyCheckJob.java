package com.dining.saas.module.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.job.mapper.DailyCheckLogMapper;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.LocalDate;
import com.dining.saas.module.job.entity.DailyCheckNotifyCursor;
import com.dining.saas.module.job.mapper.DailyCheckNotifyCursorMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 定时任务二：日结对账。
 *
 * <p>三条恒等式，每天跑一次，任何一条不平都要告警到人：
 * <ol>
 *   <li><b>储值总分</b>：每个会员 {@code SUM(stored_flow) == balance}（本金与赠送金分开算）。
 *       这是全系统最容易对不平的一项 —— 冻结、解冻、退款三处只要有一处记错方向就完蛋；</li>
 *   <li><b>积分总分</b>：同理（{@code point_account} 接入后启用，先留占位）；</li>
 *   <li><b>冻结悬挂</b>：冻结额挂了很久没销账 —— 通常是支付超时没解冻，
 *       或者是支付成功了但回调没到。</li>
 * </ol>
 *
 * <p><b>必须逐商户跑</b>。全表跑出来的差异是"总共差 137 分"，没法人肉定位；
 * 逐商户跑出来的是"A 商户的会员 88231 差 1 分"，当天就能查清楚。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DailyCheckJob {

    /** 1储值总分 2积分总分 3冻结悬挂 4通知失败观察 */
    private static final int TYPE_STORED = 1;
    private static final int TYPE_FROZEN = 3;
    /** 微信收款对账：扫 wxpay_notify_log 里处理失败（P_FAIL）的报文 ——
     *  含「订单已被店员结账后顾客又付款」「金额不符」「支付单不存在」等，
     *  钱可能已进商户号但本地无账务记录，必须逐条人工/自动核销 */
    private static final int TYPE_WX_NOTIFY = 4;

    /** 冻结挂超过这个时长就是异常（正常支付窗口只有 15 分钟） */
    private static final int FROZEN_STUCK_MINUTES = 30;

    private final PlatformMerchantService platformMerchantService;
    private final StoredAccountMapper storedAccountMapper;
    private final StoredFlowMapper storedFlowMapper;
    private final DailyCheckLogMapper checkLogMapper;
    private final com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper wxNotifyLogMapper;
    private final IdGenerator idGenerator;
    private final DailyCheckNotifyCursorMapper cursorMapper;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Value("${dining.daily-check.max-days-per-tenant:31}")
    private int maxDaysPerTenant = 31;

    private LocalDateTime now() { return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai"))); }
    private TransactionTemplate transaction() {
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    /** 每天凌晨 3:10 */
    @Scheduled(cron = "0 10 3 * * ?", zone = "Asia/Shanghai")
    public void run() {
        LocalDate today = now().toLocalDate();
        for (Long merchantId : platformMerchantService.dailyCheckMerchantIds()) {
            try {
                TenantContext.runPerTenant(merchantId, () -> runTenant(today));
            } catch (Exception e) {
                log.error("★ daily check failed for merchantId={}", merchantId, e);
            }
        }
    }

    /** Explicit/manual legacy entry: calculations never mutate automatic coverage. */
    public List<DailyCheckLog> checkOne(LocalDate date) {
        return checkOne(date, List.of(TYPE_STORED, TYPE_FROZEN, TYPE_WX_NOTIFY));
    }

    /** Automated entry separates today's balance snapshots from completed notification days. */
    public void runTenant(LocalDate today) {
        Long merchantId = TenantContext.getTenantId();
        DailyCheckNotifyCursor existing = cursorMapper.find(merchantId);
        LocalDate first = existing == null ? firstDate(today) : existing.getFirstDate();
        DailyCheckNotifyCursor cursor = transaction().execute(status -> {
            cursorMapper.initialize(merchantId, first, now());
            DailyCheckNotifyCursor c = cursorMapper.lock(merchantId);
            c.setLastAttemptAt(now());
            saveCursor(c);
            return cursorMapper.find(merchantId);
        });
        try {
            checkOne(today, List.of(TYPE_STORED, TYPE_FROZEN));
        } catch (RuntimeException failure) {
            recordFailure(cursor, "ASSET_CHECK_FAILED");
            log.error("daily asset snapshot failed: merchantId={}", merchantId, failure);
        }
        int budget = Math.max(1, Math.min(31, maxDaysPerTenant));
        for (int i = 0; i < budget; i++) {
            cursor = cursorMapper.find(merchantId);
            if (!cursor.getNextDate().isBefore(today)) break;
            final DailyCheckNotifyCursor expected = cursor;
            final LocalDate day = expected.getNextDate();
            try {
                List<DailyCheckLog> drafts = calculate(day, List.of(TYPE_WX_NOTIFY));
                transaction().executeWithoutResult(status -> {
                    DailyCheckNotifyCursor current = cursorMapper.lock(merchantId);
                    if (!sameVersion(current, expected) || !day.equals(current.getNextDate())) return;
                    persist(drafts);
                    current.setNextDate(day.plusDays(1));
                    current.setLastAttemptAt(now()); current.setLastSuccessAt(now()); current.setLastError(null);
                    saveCursor(current);
                });
            } catch (RuntimeException failure) {
                recordFailure(expected, "NOTIFY_WINDOW_FAILED");
                log.error("daily notification coverage failed: merchantId={}, day={}",merchantId,day,failure);
                break; // Never jump over a failed window.
            }
        }
        try {
            scanUnresolved();
        } catch (RuntimeException failure) {
            log.error("daily unresolved notification scan failed: merchantId={}",merchantId,failure);
        }
    }

    private LocalDate firstDate(LocalDate today) {
        LocalDateTime first = wxNotifyLogMapper.firstReceivedAt(TenantContext.getTenantId());
        return first == null ? today.minusDays(1) : first.toLocalDate();
    }
    private boolean sameVersion(DailyCheckNotifyCursor current, DailyCheckNotifyCursor expected) {
        return current != null && java.util.Objects.equals(current.getVersion(), expected.getVersion());
    }
    private void saveCursor(DailyCheckNotifyCursor cursor) {
        if (cursorMapper.save(cursor) != 1) throw new IllegalStateException("Notification cursor changed");
    }
    private void recordFailure(DailyCheckNotifyCursor expected, String code) {
        if (expected == null) return;
        transaction().executeWithoutResult(status -> cursorMapper.recordFailure(expected.getMerchantId(),
                expected.getVersion(), now(), code));
    }

    /** Fair bounded rotation over source IDs; old days are refreshed without advancing coverage. */
    private void scanUnresolved() {
        Long merchantId = TenantContext.getTenantId();
        DailyCheckNotifyCursor expected = transaction().execute(status -> {
            DailyCheckNotifyCursor c = cursorMapper.lock(merchantId);
            if (c.getUnresolvedPassTo() == null) {
                c.setUnresolvedPassTo(now()); c.setUnresolvedAfterTime(null); c.setUnresolvedAfterId(null);
                saveCursor(c);
            }
            return cursorMapper.find(merchantId);
        });
        try {
            var sources = wxNotifyLogMapper.failedPage(merchantId, null, expected.getUnresolvedPassTo(),
                    expected.getUnresolvedAfterTime(), expected.getUnresolvedAfterId());
            List<DailyCheckLog> drafts = new ArrayList<>();
            // Replace each day's bounded sample; never append batches into an unbounded JSON array.
            sources.stream().map(source -> source.getReceivedAt().toLocalDate()).distinct().forEach(day -> {
                LocalDateTime from = day.atStartOfDay(), to = day.plusDays(1).atStartOfDay();
                long count = wxNotifyLogMapper.countFailedWindow(merchantId,from,to);
                List<Long> ids = sources.stream().filter(source -> source.getReceivedAt().toLocalDate().equals(day))
                        .map(source -> source.getId()).toList();
                DailyCheckLog result = draft(merchantId,day,TYPE_WX_NOTIFY,0,count,ids,count == 0);
                result.setWindowFrom(from); result.setWindowTo(to); drafts.add(result);
            });
            transaction().executeWithoutResult(status -> {
                DailyCheckNotifyCursor current = cursorMapper.lock(merchantId);
                if (!sameVersion(current, expected)) return;
                persist(drafts);
                if (sources.size() < 200) {
                    current.setUnresolvedPassTo(null); current.setUnresolvedAfterTime(null); current.setUnresolvedAfterId(null);
                } else {
                    var last = sources.get(sources.size() - 1);
                    current.setUnresolvedAfterTime(last.getReceivedAt()); current.setUnresolvedAfterId(last.getId());
                }
                saveCursor(current);
            });
        } catch (RuntimeException failure) {
            recordFailure(expected, "UNRESOLVED_SCAN_FAILED");
            throw failure;
        }
    }

    public record NotifyProgress(LocalDate coverageThrough, LocalDate nextDate, long pendingDays,
                                 LocalDateTime lastAttemptAt, LocalDateTime lastSuccessAt,
                                 String lastError, long unresolvedCount) { }

    /** Read-only: progress queries never initialize or advance an automatic cursor. */
    public NotifyProgress notifyProgress() {
        Long merchantId = TenantContext.getTenantId();
        LocalDate today = now().toLocalDate();
        DailyCheckNotifyCursor c = cursorMapper.find(merchantId);
        LocalDate next = c == null ? firstDate(today) : c.getNextDate();
        LocalDate through = c == null || !next.isAfter(c.getFirstDate()) ? null : next.minusDays(1);
        return new NotifyProgress(through, next, Math.max(0, ChronoUnit.DAYS.between(next,today)),
                c == null ? null : c.getLastAttemptAt(), c == null ? null : c.getLastSuccessAt(),
                c == null ? null : c.getLastError(), wxNotifyLogMapper.countUnresolved(merchantId));
    }

    /**
     * 可信系统入口。R06复用calculate/persist内核，并在最终写入短事务重新校验员工授权。
     *
     * <p>结果按 {@code uk_merchant_date_type} upsert 覆盖式写入 ——
     * 同一天重跑多次只保留最新一次结论，这是设计内行为。
     *
     * @param types 要跑的对账类型（1 储值总分 / 3 冻结悬挂 / 4 通知失败；2 为字典预留项）
     * @return 本次写入的各类型结果（含 upsert 后回读的最新行）
     */
    public List<DailyCheckLog> checkOne(LocalDate date, List<Integer> types) {
        return persist(calculate(date, types));
    }

    /** Read-only calculation. Manual callers must revalidate authorization before persisting. */
    public List<DailyCheckLog> calculate(LocalDate date, List<Integer> types) {
        Long merchantId = TenantContext.getTenantId();
        List<StoredAccount> accounts = types.contains(TYPE_STORED) || types.contains(TYPE_FROZEN)
                ? storedAccountMapper.selectList(new LambdaQueryWrapper<StoredAccount>()) : List.of();
        LocalDate snapshotDate = now().toLocalDate();

        List<DailyCheckLog> results = new ArrayList<>();

        if (types.contains(TYPE_STORED)) {
            long expected = 0;      // 账户余额合计（辅助信息）
            long actual = 0;        // 流水合计（辅助信息）
            List<Long> badMembers = new ArrayList<>();

            for (StoredAccount acc : accounts) {
                for (int type : new int[]{1, 2}) {
                    long balance = type == 1
                            ? nz(acc.getBalance())
                            : nz(acc.getGiftBalance());
                    long flow = storedFlowMapper.sumAmount(merchantId, acc.getMemberId(), type);
                    expected += balance;
                    actual += flow;
                    // 铁律按 (merchant_id, member_id, account_type) 分组相等：
                    // 组内不平即坏账，哪怕总量恰好抵消（金额相等方向相反的差异）
                    if (balance != flow && !badMembers.contains(acc.getMemberId())) {
                        badMembers.add(acc.getMemberId());
                    }
                }
            }

            results.add(draft(merchantId, snapshotDate, TYPE_STORED, expected, actual, badMembers, badMembers.isEmpty()));

            if (!badMembers.isEmpty()) {
                log.error("★ stored ledger mismatch: merchantId={}, date={}, members={}",
                        merchantId, date, badMembers);
            }
        }

        if (types.contains(TYPE_FROZEN)) {
            long frozenStuck = 0;
            LocalDateTime stuckBefore = now().minusMinutes(FROZEN_STUCK_MINUTES);

            for (StoredAccount acc : accounts) {
                if ((nz(acc.getFrozenPrincipal()) > 0 || nz(acc.getFrozenGift()) > 0)
                        && acc.getUpdatedAt() != null
                        && acc.getUpdatedAt().isBefore(stuckBefore)) {
                    frozenStuck++;
                }
            }

            results.add(draft(merchantId, snapshotDate, TYPE_FROZEN, 0, frozenStuck, List.of(), frozenStuck == 0));

            if (frozenStuck > 0) {
                log.error("★ frozen amount stuck: merchantId={}, count={}", merchantId, frozenStuck);
            }
        }

        if (types.contains(TYPE_WX_NOTIFY)) {
            LocalDateTime from = date.atStartOfDay(), to = date.plusDays(1).atStartOfDay();
            long count = wxNotifyLogMapper.countFailedWindow(merchantId, from, to);
            List<Long> sourceIds = count == 0 ? List.of() : wxNotifyLogMapper
                    .failedPage(merchantId,from,to,null,null).stream().map(source -> source.getId()).toList();
            DailyCheckLog result = draft(merchantId,date,TYPE_WX_NOTIFY,0,count,sourceIds,count == 0);
            result.setWindowFrom(from); result.setWindowTo(to);
            results.add(result);
            if (count > 0) log.error("wx notify unresolved: merchantId={}, date={}, count={}",merchantId,date,count);
        }

        return results;
    }

    /** Trusted internal write path; manual entry wraps this in its authorized short transaction. */
    public List<DailyCheckLog> persist(List<DailyCheckLog> drafts) {
        Long merchantId = TenantContext.getTenantId();
        List<DailyCheckLog> results = new ArrayList<>();
        for (DailyCheckLog draft : drafts) {
            if (!java.util.Objects.equals(merchantId, draft.getMerchantId())) {
                throw new IllegalArgumentException("Reconciliation tenant changed");
            }
            checkLogMapper.upsert(draft);
            results.add(reload(merchantId, draft.getCheckDate(), draft.getCheckType()));
        }
        return results;
    }

    /** upsert 后回读最新行（返回给 R06 的是库里真实状态，含 created_at） */
    private DailyCheckLog reload(Long merchantId, LocalDate date, int type) {
        return checkLogMapper.find(merchantId, date, type);
    }

    /**
     * @param balanced 本类型是否「平」。储值总分按 (member, account_type) 分组判定
     *                 （总量抵消的错账也必须报不平），expected/actual 汇总仅作辅助信息
     */
    private DailyCheckLog draft(Long merchantId, LocalDate date, int type,
                      long expected, long actual, List<Long> detail, boolean balanced) {
        DailyCheckLog log = new DailyCheckLog();
        log.setId(idGenerator.nextId());
        log.setMerchantId(merchantId);
        log.setCheckDate(date);
        log.setCheckType(type);
        log.setCheckedAt(now());
        log.setExpectedAmount(expected);
        log.setActualAmount(actual);
        log.setDiffAmount(actual - expected);
        log.setStatus(balanced ? 1 : 0);
        log.setDetailJson(detail.isEmpty() ? null : detail.toString());
        return log;
    }

    private long nz(Long v) {
        return v == null ? 0L : v;
    }
}
