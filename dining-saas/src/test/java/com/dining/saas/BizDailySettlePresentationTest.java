package com.dining.saas;

import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.job.mapper.DailyCheckLogMapper;
import com.dining.saas.module.report.mapper.DailySettleMapper;
import com.dining.saas.module.report.mapper.ShiftMapper;
import com.dining.saas.module.report.service.DailySettleService;
import com.dining.saas.module.report.service.ReportAccess;
import com.dining.saas.security.ReportScope;
import com.dining.saas.security.ShopScope;
import com.dining.saas.security.TokenType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual reporting consumer, with mapper and resolved authorization boundaries replaced; not SQL/HTTP proof. */
class BizDailySettlePresentationTest {
    static final class Harness {
        final DailySettleMapper settlements = mock(DailySettleMapper.class);
        final DailyCheckLogMapper checks = mock(DailyCheckLogMapper.class);
        final ShiftMapper shifts = mock(ShiftMapper.class);
        final ReportAccess access = mock(ReportAccess.class);
        final DailySettleService service = new DailySettleService(settlements, access, checks, shifts);
        Harness(ShopScope.Mode mode) {
            var scope = new ReportScope(7L, new ShopScope(mode, Set.of(11L), 1), 9L, 1, TokenType.ADMIN);
            when(access.read(eq("report:view"), any())).thenReturn(scope);
            when(shifts.refundByChannel(any(), any(), isNull(), eq(scope)))
                    .thenReturn(new ShiftMapper.RefundChannelSum());
        }
        DailySettleService.ReportResult report() { return service.report("2026-12-04", null); }
    }

    private static DailyCheckLog check(Integer type, long expected, long actual) {
        DailyCheckLog log = new DailyCheckLog();
        log.setCheckType(type); log.setExpectedAmount(expected); log.setActualAmount(actual);
        log.setDiffAmount(actual - expected); log.setStatus(0);
        return log;
    }

    @Test void twoFailedNotificationsAreCountsAndNotExternalBillDifferences() {
        Harness h = new Harness(ShopScope.Mode.ALL);
        when(h.checks.selectList(any())).thenReturn(List.of(check(4, 0, 2)));
        var result = h.report();
        assertEquals("日结检查异常：微信支付通知失败 2 条", result.checkResult());
        assertFalse(result.checkResult().contains("账单"));
        assertFalse(result.checkResult().contains("分"));
        assertTrue(result.restrictedMetrics().isEmpty());
        verify(h.checks).selectList(any());
    }

    @Test void storedMoneyPointsAndFrozenAccountsKeepTheirOwnUnits() {
        Harness h = new Harness(ShopScope.Mode.ALL);
        when(h.checks.selectList(any())).thenReturn(List.of(check(1, 100, 98), check(2, 20, 25), check(3, 0, 4)));
        assertEquals("日结检查异常：储值总分差异 -2 分；日结检查异常：积分总分差异 5 积分；日结检查异常：冻结悬挂账户 4 个",
                h.report().checkResult());
    }

    @Test void unknownKindsNeverInventMoneyUnits() {
        Harness h = new Harness(ShopScope.Mode.ALL);
        when(h.checks.selectList(any())).thenReturn(List.of(check(null, 0, 2), check(99, 0, 3)));
        assertEquals("日结检查异常：未知类型，差异值 2（单位未定义）；日结检查异常：未知类型(99)，差异值 3（单位未定义）",
                h.report().checkResult());
    }

    @Test void restrictedShopAndNoShopScopeNeverReadTenantWideCheckLogs() {
        for (var mode : List.of(ShopScope.Mode.SET, ShopScope.Mode.NONE)) {
            Harness h = new Harness(mode);
            var result = h.report();
            assertEquals("OK", result.checkResult());
            assertEquals(List.of("TENANT_DAILY_CHECK"), result.restrictedMetrics());
            verifyNoInteractions(h.checks);
        }
    }

    @Test void healthyAllScopeStillReportsOk() {
        Harness h = new Harness(ShopScope.Mode.ALL);
        assertEquals("OK", h.report().checkResult());
        verify(h.checks).selectList(any());
    }
}
