package com.dining.saas;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.job.DailyCheckJob;
import com.dining.saas.module.job.entity.*;
import com.dining.saas.module.job.mapper.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.springframework.beans.BeanUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Algorithm/dispatch checks with detached in-memory mapper values; NOT evidence for SQL locking/rollback. */
class AuditDecemberDailyCheckLogicTest {
    static final LocalDate TODAY=LocalDate.of(2026,12,1);
    static final LocalDateTime NOW=TODAY.atTime(3,10);
    static final Clock CLOCK=Clock.fixed(NOW.atZone(ZoneId.of("Asia/Shanghai")).toInstant(),ZoneId.of("UTC"));
    static class Harness {
        final PlatformMerchantService merchants=mock(PlatformMerchantService.class);
        final StoredAccountMapper accounts=mock(StoredAccountMapper.class);
        final StoredFlowMapper flows=mock(StoredFlowMapper.class);
        final DailyCheckLogMapper logs=mock(DailyCheckLogMapper.class);
        final WxpayNotifyLogMapper notify=mock(WxpayNotifyLogMapper.class);
        final DailyCheckNotifyCursorMapper cursors=mock(DailyCheckNotifyCursorMapper.class);
        final PlatformTransactionManager tx=mock(PlatformTransactionManager.class);
        final Map<Long,DailyCheckNotifyCursor> cursorRows=new HashMap<>();
        final Map<String,DailyCheckLog> results=new LinkedHashMap<>();
        final List<WxpayNotifyLog> sources=new ArrayList<>();
        LocalDate failDay;
        Harness(LocalDate first) {
            when(tx.getTransaction(any())).thenAnswer(x->new SimpleTransactionStatus());
            when(accounts.selectList(any())).thenReturn(List.of());
            when(notify.firstReceivedAt(anyLong())).thenReturn(first==null?null:first.atStartOfDay());
            when(cursors.initialize(anyLong(),any(),any())).thenAnswer(x->{
                Long id=x.getArgument(0); if(!cursorRows.containsKey(id)) {
                    DailyCheckNotifyCursor c=new DailyCheckNotifyCursor();c.setMerchantId(id);c.setFirstDate(x.getArgument(1));
                    c.setNextDate(c.getFirstDate());c.setVersion(0L);cursorRows.put(id,c);
                }return 1;
            });
            when(cursors.find(anyLong())).thenAnswer(x->copy(cursorRows.get(x.getArgument(0))));
            when(cursors.lock(anyLong())).thenAnswer(x->copy(cursorRows.get(x.getArgument(0))));
            when(cursors.save(any())).thenAnswer(x->{
                DailyCheckNotifyCursor c=x.getArgument(0),old=cursorRows.get(c.getMerchantId());
                if(!old.getVersion().equals(c.getVersion()))return 0;
                DailyCheckNotifyCursor saved=copy(c);saved.setVersion(c.getVersion()+1);cursorRows.put(c.getMerchantId(),saved);return 1;
            });
            when(cursors.recordFailure(anyLong(),anyLong(),any(),anyString())).thenAnswer(x->{
                DailyCheckNotifyCursor c=cursorRows.get(x.getArgument(0));
                if(c==null||!c.getVersion().equals(x.<Long>getArgument(1)))return 0;
                c.setLastAttemptAt(x.getArgument(2));c.setLastError(x.getArgument(3));c.setVersion(c.getVersion()+1);return 1;
            });
            when(logs.upsert(any())).thenAnswer(x->{
                DailyCheckLog c=x.getArgument(0);
                if(c.getCheckType()==4&&c.getCheckDate().equals(failDay))throw new IllegalStateException("injected second window failure");
                results.put(key(c.getMerchantId(),c.getCheckDate(),c.getCheckType()),c);return 1;
            });
            when(logs.find(anyLong(),any(),anyInt())).thenAnswer(x->results.get(key(x.getArgument(0),x.getArgument(1),x.getArgument(2))));
            when(notify.countFailedWindow(anyLong(),any(),any())).thenAnswer(x->sources.stream().filter(n->n.getMerchantId().equals(x.getArgument(0)) && !n.getReceivedAt().isBefore(x.getArgument(1)) && n.getReceivedAt().isBefore(x.getArgument(2))).count());
            when(notify.countUnresolved(anyLong())).thenAnswer(x->sources.stream().filter(n->n.getMerchantId().equals(x.getArgument(0))).count());
            when(notify.failedPage(anyLong(),any(),any(),any(),any())).thenAnswer(x->{
                Long tenant=x.getArgument(0),afterId=x.getArgument(4);LocalDateTime from=x.getArgument(1),to=x.getArgument(2),after=x.getArgument(3);
                return sources.stream().filter(n->n.getMerchantId().equals(tenant)&&n.getReceivedAt().isBefore(to)
                    &&(from==null||!n.getReceivedAt().isBefore(from))
                    &&(after==null||n.getReceivedAt().isAfter(after)||(n.getReceivedAt().equals(after)&&n.getId()>afterId)))
                    .sorted(Comparator.comparing(WxpayNotifyLog::getReceivedAt).thenComparing(WxpayNotifyLog::getId)).limit(200).toList();
            });
        }
        static DailyCheckNotifyCursor copy(DailyCheckNotifyCursor c){if(c==null)return null;var out=new DailyCheckNotifyCursor();BeanUtils.copyProperties(c,out);return out;}
        static String key(Long m,LocalDate d,int t){return m+":"+d+":"+t;}
        DailyCheckJob job(){return new DailyCheckJob(merchants,accounts,flows,logs,notify,mock(IdGenerator.class),cursors,tx,CLOCK);}
        DailyCheckLog result(LocalDate d,int type){return results.get(key(7L,d,type));}
        void source(long id,LocalDateTime received){var n=new WxpayNotifyLog();n.setId(id);n.setMerchantId(7L);n.setReceivedAt(received);sources.add(n);}
    }
    @BeforeEach void tenant(){TenantContext.setTenantId(7L);}
    @AfterEach void clear(){TenantContext.clear();}
    @Test void fiftyDayHistoryResumesAcrossJobInstancesAs31Plus19() {
        Harness h=new Harness(TODAY.minusDays(50));
        h.job().runTenant(TODAY);
        assertEquals(TODAY.minusDays(19),h.cursorRows.get(7L).getNextDate());
        assertEquals(19,h.job().notifyProgress().pendingDays());
        assertEquals(31,h.results.values().stream().filter(x->x.getCheckType()==4).count());
        assertEquals(TODAY,h.result(TODAY,1).getCheckDate());assertEquals(NOW,h.result(TODAY,1).getCheckedAt());assertNull(h.result(TODAY,1).getWindowFrom());
        h.job().runTenant(TODAY);
        assertEquals(TODAY,h.cursorRows.get(7L).getNextDate());assertEquals(0,h.job().notifyProgress().pendingDays());
        assertEquals(TODAY.minusDays(1),h.job().notifyProgress().coverageThrough());
        assertEquals(50,h.results.values().stream().filter(x->x.getCheckType()==4).count());
        h.job().runTenant(TODAY);assertEquals(50,h.results.values().stream().filter(x->x.getCheckType()==4).count());
    }
    @Test void secondWindowFailureRetainsNextDateThenResumes() {
        Harness h=new Harness(TODAY.minusDays(3));h.failDay=TODAY.minusDays(2);
        h.job().runTenant(TODAY);
        assertEquals(TODAY.minusDays(2),h.cursorRows.get(7L).getNextDate());
        assertEquals("NOTIFY_WINDOW_FAILED",h.job().notifyProgress().lastError());
        assertNull(h.result(TODAY.minusDays(1),4));
        h.failDay=null;h.job().runTenant(TODAY);assertEquals(TODAY,h.cursorRows.get(7L).getNextDate());
        assertNull(h.job().notifyProgress().lastError());
    }
    @Test void previousAfternoonAndBoundaryWindowsCountWithoutLoadingAllRows() {
        Harness h=new Harness(TODAY.minusDays(1));
        h.source(1,TODAY.minusDays(1).atTime(3,9));h.source(2,TODAY.minusDays(1).atTime(3,11));h.source(3,TODAY.minusDays(1).atTime(12,0));h.source(4,TODAY.atStartOfDay());
        var yesterday=h.job().calculate(TODAY.minusDays(1),List.of(4)).get(0);
        assertEquals(3,yesterday.getActualAmount());assertEquals(TODAY.minusDays(1).atStartOfDay(),yesterday.getWindowFrom());assertEquals(TODAY.atStartOfDay(),yesterday.getWindowTo());
        verifyNoInteractions(h.accounts);verify(h.notify,never()).selectList(any());
        h.job().runTenant(TODAY);assertEquals(TODAY,h.cursorRows.get(7L).getNextDate());
        assertEquals(4,h.job().notifyProgress().unresolvedCount());
    }
    @Test void manualHistoricRerunPreservesAutomaticCursorAndCurrentAssetDate() {
        Harness h=new Harness(TODAY.minusDays(50));h.job().runTenant(TODAY);
        var before=Harness.copy(h.cursorRows.get(7L));
        h.job().checkOne(TODAY.minusDays(40),List.of(1,3,4));
        assertEquals(before,h.cursorRows.get(7L));assertNotNull(h.result(TODAY,1));assertNull(h.result(TODAY.minusDays(40),1));
        assertEquals(TODAY.minusDays(40),h.result(TODAY.minusDays(40),4).getCheckDate());
    }
    @Test void unresolvedScanReachesTailAndRestartsUsingDurablePairAndBound() {
        Harness h=new Harness(TODAY.minusDays(1));
        for(int i=1;i<=401;i++)h.source(i,TODAY.minusDays(1).atTime(12,0));
        h.job().runTenant(TODAY);
        assertEquals(200L,h.cursorRows.get(7L).getUnresolvedAfterId());assertEquals(NOW,h.cursorRows.get(7L).getUnresolvedPassTo());
        h.job().runTenant(TODAY);assertEquals(400L,h.cursorRows.get(7L).getUnresolvedAfterId());
        h.job().runTenant(TODAY);assertNull(h.cursorRows.get(7L).getUnresolvedPassTo());assertTrue(h.result(TODAY.minusDays(1),4).getDetailJson().contains("401"));
        assertEquals(401L,h.result(TODAY.minusDays(1),4).getActualAmount());
        h.job().runTenant(TODAY);assertEquals(200L,h.cursorRows.get(7L).getUnresolvedAfterId());
        assertTrue(h.result(TODAY.minusDays(1),4).getDetailJson().length()<4400);
    }
    @Test void emptyHistoryGetsOneEmptyWindowAndProgressReadDoesNotWrite() {
        Harness h=new Harness(null);var p=h.job().notifyProgress();
        assertNull(p.coverageThrough());assertEquals(TODAY.minusDays(1),p.nextDate());assertEquals(1,p.pendingDays());
        verify(h.cursors,never()).initialize(anyLong(),any(),any());
        h.job().runTenant(TODAY);assertEquals(TODAY,h.cursorRows.get(7L).getNextDate());assertEquals(0,h.result(TODAY.minusDays(1),4).getActualAmount());
    }
    @Test void scheduledEntryConsumesAftercareEnumerationAndRestoresTenant() {
        Harness h=new Harness(null);when(h.merchants.dailyCheckMerchantIds()).thenReturn(List.of(7L,8L));
        h.job().run();assertTrue(h.cursorRows.containsKey(8L));assertEquals(7L,TenantContext.getTenantId());
        verify(h.merchants,never()).activeMerchantIds();
    }
    @Test void staleCalculationDoesNotOverwriteAdvancedCursor() {
        Harness h=new Harness(TODAY.minusDays(1));
        when(h.notify.countFailedWindow(anyLong(),any(),any())).thenAnswer(x->{
            var row=h.cursorRows.get(7L);row.setNextDate(TODAY);row.setVersion(row.getVersion()+1);return 0L;
        });
        h.job().runTenant(TODAY);assertEquals(TODAY,h.cursorRows.get(7L).getNextDate());assertNull(h.result(TODAY.minusDays(1),4));
    }
}
