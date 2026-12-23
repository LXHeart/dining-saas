package com.dining.saas;

import com.dining.saas.module.stored.entity.*;
import com.dining.saas.module.stored.mapper.*;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.*;
import org.mockito.quality.Strictness;
import java.time.LocalDateTime;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class) @MockitoSettings(strictness=Strictness.LENIENT)
class FinanceStoredSegmentTest {
    @Mock StoredRefundOrderMapper refunds; @Mock StoredRefundSegmentMapper segments;
    @Mock StoredRechargeOrderMapper recharge; @Mock PaymentOrderMapper payments;
    @Mock StoredAccountMapper accounts; @Mock StoredFlowMapper flows;
    @InjectMocks StoredValueService service;
    StoredRefundOrder parent; StoredRefundSegment first, second;
    @BeforeEach void setup() {
        parent=new StoredRefundOrder();parent.setRefundNo("SR1");parent.setMerchantId(2L);parent.setMemberId(3L);
        parent.setStatus(0);parent.setRefundAmount(300L);parent.setCreatedAt(LocalDateTime.now());
        first=segment(1,100L);second=segment(2,200L);
        when(refunds.findByRefundNo("SR1")).thenReturn(parent);when(refunds.lockByRefundNo("SR1")).thenReturn(parent);
        when(segments.lockSegment("SR1",1)).thenReturn(first);when(segments.lockSegment("SR1",2)).thenReturn(second);
        when(segments.listByRefundNo("SR1")).thenReturn(List.of(first,second));
        for(var s:List.of(first,second)) {
            PaymentOrder p=new PaymentOrder();p.setPaymentNo("P"+s.getSeq());p.setOrderNo(s.getRechargeNo());
            p.setMerchantId(2L);p.setAmount(s.getAmount());p.setMchId("M");p.setWxTransactionId("T"+s.getSeq());
            when(payments.findByOrderNo(s.getRechargeNo())).thenReturn(p);
        }
        when(segments.recordObservation(anyString(),anyInt(),anyInt(),anyString(),anyString(),anyString(),any())).thenAnswer(i->{
            var s=i.<Integer>getArgument(1)==1?first:second;s.setStatus(i.getArgument(2));s.setChannelStatus(i.getArgument(3));s.setWxRefundId(i.getArgument(5));s.setChannelConfirmedAt(i.getArgument(6));s.setChannelResultJson(i.getArgument(4));return 1;});
        when(recharge.addRefunded(anyString(),anyLong())).thenReturn(1);when(accounts.refundBack(eq(2L),eq(3L),anyLong(),eq(0L))).thenReturn(1);
        when(refunds.complete(anyString(),anyString(),any())).thenAnswer(i->{parent.setStatus(1);parent.setRefundedAt(i.getArgument(2));return 1;});
        when(refunds.markFailedFromProcessing(anyString(),anyString())).thenAnswer(i->{parent.setStatus(2);return 1;});
    }
    StoredRefundSegment segment(int seq,long amount) {
        var s=new StoredRefundSegment();s.setRefundNo("SR1");s.setSeq(seq);s.setAmount(amount);s.setStatus(0);s.setRechargeNo("RE"+seq);return s;
    }
    RefundChannelResult observation(int seq,String state,RefundChannelResult.Source source) {
        long amount=seq==1?100:200;
        return new RefundChannelResult("SR1-"+seq,"WX"+seq,"P"+seq,"T"+seq,"M",amount,amount,"CNY",state,
                "SUCCESS".equals(state)?LocalDateTime.now():null,source);
    }
    @Test void acceptanceIsNotSegmentCompletion() {
        service.observeSegment("SR1",1,observation(1,"SUCCESS",RefundChannelResult.Source.APPLY));
        assertEquals(0,parent.getStatus());assertEquals(0,first.getStatus());
        verify(recharge,never()).addRefunded(anyString(),anyLong());
    }
    @Test void successSurvivesSiblingAbnormalThenClosed() {
        service.observeSegment("SR1",1,observation(1,"SUCCESS",RefundChannelResult.Source.QUERY));
        service.observeSegment("SR1",2,observation(2,"ABNORMAL",RefundChannelResult.Source.NOTIFY));
        assertEquals(0,parent.getStatus());verify(accounts,never()).refundBack(anyLong(),anyLong(),anyLong(),anyLong());
        service.observeSegment("SR1",2,observation(2,"CLOSED",RefundChannelResult.Source.NOTIFY));
        assertEquals(2,parent.getStatus());assertEquals(1,first.getStatus());assertEquals(2,second.getStatus());
        verify(recharge,times(1)).addRefunded("RE1",100L);verify(recharge,never()).rollbackRefunded(anyString(),anyLong());
        verify(accounts,times(1)).refundBack(2L,3L,200L,0L);
        service.observeSegment("SR1",2,observation(2,"CLOSED",RefundChannelResult.Source.NOTIFY));
        service.observeSegment("SR1",1,observation(1,"CLOSED",RefundChannelResult.Source.NOTIFY));
        assertEquals(1,first.getStatus());verify(accounts,times(1)).refundBack(anyLong(),anyLong(),anyLong(),anyLong());
    }
    @Test void allSegmentsMustSucceedBeforeParentCompletes() {
        service.observeSegment("SR1",1,observation(1,"SUCCESS",RefundChannelResult.Source.NOTIFY));
        assertEquals(0,parent.getStatus());
        service.observeSegment("SR1",2,observation(2,"SUCCESS",RefundChannelResult.Source.QUERY));
        assertEquals(1,parent.getStatus());verify(recharge).addRefunded("RE1",100L);verify(recharge).addRefunded("RE2",200L);
    }
    @Test void ledgerFailurePropagatesAndCannotAcknowledgeSuccess() {
        when(recharge.addRefunded("RE1",100L)).thenReturn(0);
        assertThrows(RuntimeException.class,()->service.observeSegment("SR1",1,observation(1,"SUCCESS",RefundChannelResult.Source.NOTIFY)));
        verify(refunds,never()).complete(anyString(),anyString(),any());
    }

    @Test void parentBusinessTimeIsLatestSegmentRegardlessOfObservationOrder() {
        var older=LocalDateTime.of(2026,11,28,23,59,30);var later=older.plusMinutes(2);
        var late=new RefundChannelResult("SR1-1","WX1","P1","T1","M",100L,100L,"CNY","SUCCESS",later,RefundChannelResult.Source.QUERY);
        var early=new RefundChannelResult("SR1-2","WX2","P2","T2","M",200L,200L,"CNY","SUCCESS",older,RefundChannelResult.Source.NOTIFY);
        service.observeSegment("SR1",1,late);assertNull(parent.getRefundedAt());
        service.observeSegment("SR1",2,early);
        assertEquals(later,first.getChannelConfirmedAt());assertEquals(older,second.getChannelConfirmedAt());
        assertEquals(later,parent.getRefundedAt());String evidence=first.getChannelResultJson();
        service.observeSegment("SR1",1,late);
        assertEquals(evidence,first.getChannelResultJson());assertEquals(later,parent.getRefundedAt());
        verify(recharge,times(1)).addRefunded("RE1",100L);
    }
}
