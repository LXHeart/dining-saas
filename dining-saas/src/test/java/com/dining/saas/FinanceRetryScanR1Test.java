package com.dining.saas;

import com.dining.saas.module.job.*;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.stream.LongStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Fixed pass behavior, independent expected ID sequences. MySQL predicate/tenant interception remains QA scope. */
class FinanceRetryScanR1Test {
    final LocalDateTime firstBefore=LocalDateTime.of(2026,11,29,0,0);

    @ParameterizedTest @ValueSource(ints={50,100})
    void fullFirstPageCannotStarveTailAndNewRowsWaitForNextPass(int limit) {
        var scan=new RefundRetryScan<Long>("TEST",limit);
        var ids=new ArrayList<>(LongStream.rangeClosed(1,limit+1).boxed().toList());
        var attempts=new ArrayList<Long>();var bounds=new ArrayList<RefundRetryScan.Pass>();
        java.util.function.Function<RefundRetryScan.Pass,List<Long>> page=p->{bounds.add(p);return ids.stream()
                .filter(id->id>p.afterId()&&id<=p.upperId()).limit(limit).toList();};
        java.util.function.Consumer<Long> attempt=id->{attempts.add(id);if(id==1)throw new IllegalStateException("one failed call");};
        scan.tick(1L,firstBefore,b->ids.get(ids.size()-1),page,Long::longValue,attempt);
        assertEquals(limit,attempts.size());
        ids.add((long)limit+2);
        scan.tick(1L,firstBefore.plusHours(1),b->ids.get(ids.size()-1),page,Long::longValue,attempt);
        assertEquals(LongStream.rangeClosed(1,limit+1).boxed().toList(),attempts);
        assertEquals(firstBefore,bounds.get(1).before());assertEquals(limit+1,bounds.get(1).upperId());
        scan.tick(1L,firstBefore.plusHours(2),b->ids.get(ids.size()-1),page,Long::longValue,attempt);
        scan.tick(1L,firstBefore.plusHours(3),b->ids.get(ids.size()-1),page,Long::longValue,attempt);
        assertEquals(Long.valueOf(limit+2),attempts.get(attempts.size()-1));
        assertEquals(firstBefore.plusHours(2),bounds.get(2).before());assertEquals(0,bounds.get(2).afterId());
    }

    @Test void pageFailureRetainsCursorAndTypesTenantsRestartAreIndependent() {
        var order=new RefundRetryScan<Long>("ORDER",2);var stored=new RefundRetryScan<Long>("STORED",2);
        var calls=new ArrayList<String>();var fail=new AtomicBoolean();
        java.util.function.Function<RefundRetryScan.Pass,List<Long>> page=p->{
            calls.add(p.afterId()+":"+p.upperId()+":"+p.before());
            if(fail.getAndSet(false))throw new IllegalStateException("query failed");
            return LongStream.rangeClosed(p.afterId()+1,Math.min(p.afterId()+2,p.upperId())).boxed().toList();};
        order.tick(1L,firstBefore,b->5L,page,Long::longValue,id->{});
        fail.set(true);assertThrows(IllegalStateException.class,()->order.tick(1L,firstBefore.plusDays(1),b->99L,page,Long::longValue,id->{}));
        order.tick(1L,firstBefore.plusDays(2),b->99L,page,Long::longValue,id->{});
        assertEquals(calls.get(1),calls.get(2));assertTrue(calls.get(2).startsWith("2:5:"));
        order.tick(2L,firstBefore,b->3L,page,Long::longValue,id->{});assertTrue(calls.get(calls.size()-1).startsWith("0:3:"));
        stored.tick(1L,firstBefore,b->4L,page,Long::longValue,id->{});assertTrue(calls.get(calls.size()-1).startsWith("0:4:"));
        order.retainTenants(List.of(2L));order.tick(1L,firstBefore,b->6L,page,Long::longValue,id->{});assertTrue(calls.get(calls.size()-1).startsWith("0:6:"));
        var restarted=new RefundRetryScan<Long>("ORDER",2);restarted.tick(1L,firstBefore,b->7L,page,Long::longValue,id->{});assertTrue(calls.get(calls.size()-1).startsWith("0:7:"));
    }

    @Test void emptyTailEndsPassAndNextTickRevisitsLongPending() {
        var scan=new RefundRetryScan<Long>("ORDER",2);var upperCalls=new AtomicInteger();var seen=new ArrayList<Long>();
        java.util.function.Function<LocalDateTime,Long> upper=b->{upperCalls.incrementAndGet();return 5L;};
        java.util.function.Function<RefundRetryScan.Pass,List<Long>> page=p->p.afterId()==0?List.of(1L,2L):List.of();
        for(int i=0;i<3;i++)scan.tick(1L,firstBefore,upper,page,Long::longValue,seen::add);
        assertEquals(List.of(1L,2L,1L,2L),seen);assertEquals(2,upperCalls.get());
    }

    @Test void jobDoesNotReenterAndOrderQueryFailureDoesNotSkipStoredOrNextTenant() {
        var platform=mock(PlatformMerchantService.class);var order=mock(RefundService.class);var stored=mock(StoredValueService.class);
        when(platform.merchantIdsWithPendingSettlement()).thenReturn(List.of(1L,2L));
        var job=new RefundRetryJob(platform,order,stored);var tenants=new ArrayList<Long>();
        doAnswer(i->{job.run();throw new IllegalStateException("order page unavailable");}).when(order).retryStuck(any());
        doAnswer(i->{tenants.add(TenantContext.getTenantId());return null;}).when(stored).retryStuckStored(any());
        job.run();assertEquals(List.of(1L,2L),tenants);verify(platform,times(1)).merchantIdsWithPendingSettlement();
        job.run();assertEquals(List.of(1L,2L,1L,2L),tenants);
    }
}
