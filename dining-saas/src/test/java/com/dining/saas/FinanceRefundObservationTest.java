package com.dining.saas;

import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.member.entity.PointFlow;
import com.dining.saas.module.member.mapper.PointFlowMapper;
import com.dining.saas.module.member.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.*;
import org.mockito.quality.Strictness;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Service behavior with mocked persistence. Does not claim engine transaction/locking proof. */
@ExtendWith(MockitoExtension.class) @MockitoSettings(strictness=Strictness.LENIENT)
class FinanceRefundObservationTest {
    @Mock RefundOrderMapper refunds; @Mock OrderMapper orders; @Mock SessionOrderLock locks;
    @Mock PaymentOrderMapper payments; @Mock OrderPaymentMapper channels;
    @Mock RefundOrderItemMapper items; @Mock PointFlowMapper pointFlows;
    @Mock PointService points; @Mock GrowthService growth;
    @Spy ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    @InjectMocks RefundService service;
    RefundOrder refund; Order order;
    @BeforeEach void setup() {
        refund=new RefundOrder();refund.setId(1L);refund.setMerchantId(2L);refund.setRefundNo("R1");
        refund.setOrderNo("O1");refund.setPaymentNo("P1");refund.setStatus(0);refund.setExecutionPhase("CONFIRMED");
        refund.setRefundAmount(100L);refund.setWxpayAmount(100L);refund.setCashAmount(0L);
        refund.setStoredPrincipalAmount(0L);refund.setStoredGiftAmount(0L);refund.setPointAmount(0L);
        order=new Order();order.setId(3L);order.setMerchantId(2L);order.setOrderNo("O1");order.setStatus(1);
        order.setOriginAmount(1000L);order.setDiscountAmount(0L);order.setPayAmount(1000L);order.setWxpayAmount(1000L);order.setCashAmount(0L);
        PaymentOrder payment=new PaymentOrder();payment.setPaymentNo("P1");payment.setOrderNo("O1");
        payment.setMerchantId(2L);payment.setMchId("M1");payment.setWxTransactionId("T1");payment.setAmount(1000L);
        when(refunds.findByRefundNo("R1")).thenReturn(refund);when(refunds.lockByRefundNo("R1")).thenReturn(refund);
        when(locks.lock("O1")).thenReturn(order);when(orders.lockByOrderNo("O1")).thenReturn(order);
        when(payments.findByPaymentNo("P1")).thenReturn(payment);
        OrderPayment channel=new OrderPayment();channel.setId(4L);channel.setPayChannel(1);channel.setStatus(1);channel.setAmount(1000L);channel.setRefundedAmount(0L);
        when(channels.selectList(any())).thenReturn(List.of(channel));when(items.listOf(2L,"R1")).thenReturn(List.of());
        when(channels.addRefunded(4L,100L)).thenReturn(1);
        when(refunds.sumRefunded("O1")).thenReturn(100L);when(refunds.sumWxpayRefunded("O1")).thenReturn(100L);
        when(refunds.recordObservation(anyString(),anyString(),anyString(),anyString(),any())).thenAnswer(i->{
            refund.setChannelStatus(i.getArgument(1));refund.setChannelResultJson(i.getArgument(2));
            refund.setWxRefundId(i.getArgument(3));refund.setChannelConfirmedAt(i.getArgument(4));return 1;});
        when(refunds.markSucceeded(eq("R1"),isNull(),any(),any())).thenAnswer(i->{
            if(refund.getStatus()!=0 || (refund.getWxpayAmount()>0 && (!"SUCCESS".equals(refund.getChannelStatus()) || refund.getChannelConfirmedAt()==null)))return 0;
            refund.setStatus(1);refund.setExecutionPhase("COMPLETED");refund.setRefundedAt(i.getArgument(2));
            if(i.getArgument(3)!=null)refund.setChannelResultJson(i.getArgument(3));return 1;});
        when(refunds.markFailedFromProcessing(eq("R1"),anyString())).thenAnswer(i->{refund.setStatus(2);refund.setExecutionPhase("FAILED");return 1;});
        when(refunds.updateById(any(RefundOrder.class))).thenAnswer(i->{RefundOrder u=i.getArgument(0);
            refund.setPointEarnDue(u.getPointEarnDue());refund.setPointEarnBack(u.getPointEarnBack());
            refund.setPointRecoveryState(u.getPointRecoveryState());refund.setPointRecoveryJson(u.getPointRecoveryJson());return 1;});
    }
    RefundChannelResult result(String state, RefundChannelResult.Source source) {
        return new RefundChannelResult("R1","WX1","P1","T1","M1",100L,1000L,"CNY",state,
                "SUCCESS".equals(state)?LocalDateTime.now():null,source);
    }
    @Test void applySuccessTextIsOnlyAcceptance() {
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.APPLY));
        assertEquals(0,refund.getStatus());assertEquals("PROCESSING",refund.getChannelStatus());
        verify(refunds,never()).markSucceeded(anyString(),any(),any(),any());verify(channels,never()).addRefunded(anyLong(),anyLong());
    }
    @Test void abnormalKeepsReservationAndClosedTerminatesOnlyPending() {
        service.observeChannel("R1",result("ABNORMAL",RefundChannelResult.Source.QUERY));
        assertEquals(0,refund.getStatus());assertEquals("ABNORMAL",refund.getChannelStatus());
        service.observeChannel("R1",result("CLOSED",RefundChannelResult.Source.QUERY));assertEquals(2,refund.getStatus());
        verify(channels,never()).addRefunded(anyLong(),anyLong());
    }
    @Test void successIsOnceAndLateClosedDoesNotReverseIt() {
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.NOTIFY));
        assertEquals(1,refund.getStatus());verify(channels,times(1)).addRefunded(4L,100L);
        assertEquals(NotifyGateway.P_FAIL,service.observeChannel("R1",result("CLOSED",RefundChannelResult.Source.NOTIFY)).processStatus());
        assertEquals(1,refund.getStatus());verify(refunds,never()).markFailedFromAccepted(anyString(),anyString());
    }
    @Test void closedThenSuccessIsConflict() {
        service.observeChannel("R1",result("CLOSED",RefundChannelResult.Source.QUERY));
        assertEquals(NotifyGateway.P_FAIL,service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.NOTIFY)).processStatus());
        assertEquals(2,refund.getStatus());verify(channels,never()).addRefunded(anyLong(),anyLong());
    }
    @Test void missingOrMismatchedAmountNeverBooks() {
        var bad=new RefundChannelResult("R1","WX1","P1","T1","M1",null,1000L,"CNY","SUCCESS",LocalDateTime.now(),RefundChannelResult.Source.NOTIFY);
        assertThrows(WxPayGateway.WxPayException.class,()->service.observeChannel("R1",bad));
        verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());
    }
    @Test void localBookingExceptionPropagatesToRetryingCallbackBoundary() {
        when(channels.addRefunded(4L,100L)).thenThrow(new IllegalStateException("forced ledger write failure"));
        assertThrows(IllegalStateException.class,()->service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.NOTIFY)));
    }
    private void earned(long originalPoints) {
        order.setMemberId(10L);PointFlow f=new PointFlow();f.setId(77L);f.setAmount(originalPoints);
        when(pointFlows.findByIdempotentKey("POINT:EARN:O1")).thenReturn(f);
    }
    @Test void rewardUsesOriginalSnapshotAndRecordsShortfallSeparately() {
        earned(100);order.setRewardSnapshotJson(new OrderRewardSnapshot(1,"ORIGINAL",9L,"hash",2,1000,1,100,100,77L,LocalDateTime.now()).toJson());
        when(points.clawbackForOrder(10L,"O1","R1",10L)).thenReturn(3L);
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        assertEquals(10,refund.getPointEarnDue());assertEquals(3,refund.getPointEarnBack());assertEquals("SHORTFALL",refund.getPointRecoveryState());
        verify(points,never()).earnBaseFor(anyLong(),anyLong());verify(points,never()).rule();
    }
    @Test void priorShortfallIsNotCollectedAgain() {
        earned(100);order.setRewardSnapshotJson(new OrderRewardSnapshot(1,"ORIGINAL",9L,"hash",2,1000,1,100,100,77L,LocalDateTime.now()).toJson());
        when(refunds.sumPointEarnDue("O1")).thenReturn(10L);when(refunds.sumRefunded("O1")).thenReturn(200L);
        when(points.clawbackForOrder(10L,"O1","R1",10L)).thenReturn(10L);
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        assertEquals(10,refund.getPointEarnDue());verify(points).clawbackForOrder(10L,"O1","R1",10L);
    }
    @Test void unprovableLegacyIsExplicitlyWaivedWithoutInventedZeroDue() {
        earned(100);order.setWxpayAmount(500L);order.setStoredPrincipalAmount(500L);
        OrderPayment wx=new OrderPayment();wx.setId(4L);wx.setPayChannel(1);wx.setStatus(1);wx.setAmount(500L);
        OrderPayment stored=new OrderPayment();stored.setId(5L);stored.setPayChannel(2);stored.setStatus(1);stored.setAmount(500L);
        when(channels.selectList(any())).thenReturn(List.of(wx,stored));
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        assertEquals(1,refund.getStatus());assertNull(refund.getPointEarnDue());assertEquals("WAIVED_LEGACY",refund.getPointRecoveryState());
        assertTrue(refund.getPointRecoveryJson().contains("D-AUDIT-LEGACY-REWARD-20261129-01"));
        verify(points,never()).clawbackForOrder(anyLong(),anyString(),anyString(),anyLong());
    }
    @Test void equivalentLegacyUsesProvenOriginalAward() {
        earned(100);when(points.clawbackForOrder(10L,"O1","R1",10L)).thenReturn(10L);
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        assertEquals(10,refund.getPointEarnDue());assertEquals("COMPLETED",refund.getPointRecoveryState());
        assertTrue(refund.getPointRecoveryJson().contains("LEGACY_EQUIVALENT"));
    }
    @Test void historicalSuccessIsAnnotatedButNeverReplaysAssets() {
        earned(100); order.setWxpayAmount(500L);
        refund.setStatus(1); refund.setExecutionPhase("COMPLETED");
        service.observeChannel("R1",result("SUCCESS",RefundChannelResult.Source.QUERY));
        verify(refunds).recordHistoricalObservation(eq("R1"),anyString());
        verify(refunds,never()).markSucceeded(anyString(),any(),any(),any());
        verify(channels,never()).addRefunded(anyLong(),anyLong());
        verify(points,never()).clawbackForOrder(anyLong(),anyString(),anyString(),anyLong());
        assertEquals("WAIVED_LEGACY",refund.getPointRecoveryState());assertNull(refund.getPointEarnDue());
    }

    @Test void lateObservationKeepsChannelBusinessDayAndFirstCompletionEvidence() throws Exception {
        var businessAt=LocalDateTime.of(2026,11,28,23,59,30);
        var observation=new RefundChannelResult("R1","WX1","P1","T1","M1",100L,1000L,"CNY","SUCCESS",businessAt,RefundChannelResult.Source.NOTIFY);
        service.observeChannel("R1",observation);
        assertEquals(businessAt,refund.getChannelConfirmedAt());assertEquals(businessAt,refund.getRefundedAt());
        String evidence=refund.getChannelResultJson();var parsed=json.readTree(evidence);
        assertEquals(2,parsed.path("evidenceVersion").intValue());
        assertEquals(businessAt,LocalDateTime.parse(parsed.path("successTime").textValue()));
        assertNotNull(LocalDateTime.parse(parsed.path("localCompletedAt").textValue()));
        service.observeChannel("R1",observation);service.observeChannel("R1",result("CLOSED",RefundChannelResult.Source.QUERY));
        assertEquals(evidence,refund.getChannelResultJson());assertEquals(businessAt,refund.getRefundedAt());
        verify(channels,times(1)).addRefunded(4L,100L);
    }

    @Test void successWithoutTimeCannotRecordOrBook() {
        var observation=new RefundChannelResult("R1","WX1","P1","T1","M1",100L,1000L,"CNY","SUCCESS",null,RefundChannelResult.Source.QUERY);
        assertThrows(WxPayGateway.WxPayException.class,()->service.observeChannel("R1",observation));
        verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());
        verify(refunds,never()).markSucceeded(any(),any(),any(),any());
    }

    @Test void cashUsesPersistedHandoverTimeAndMissingHandoverNeverFallsBack() throws Exception {
        order.setWxpayAmount(0L);order.setCashAmount(1000L);refund.setWxpayAmount(0L);refund.setCashAmount(100L);
        var cash=new OrderPayment();cash.setId(4L);cash.setPayChannel(5);cash.setStatus(1);cash.setAmount(1000L);
        when(channels.selectList(any())).thenReturn(List.of(cash));
        assertThrows(com.dining.saas.common.BizException.class,()->org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"completeRefundTx","R1"));
        verify(refunds,never()).markSucceeded(any(),any(),any(),any());
        var confirmed=LocalDateTime.of(2026,11,28,23,59,30);refund.setConfirmedAt(confirmed);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"completeRefundTx","R1");
        assertEquals(confirmed,refund.getRefundedAt());assertNull(refund.getChannelConfirmedAt());
        assertEquals("CASH_CONFIRMATION",json.readTree(refund.getChannelResultJson()).path("source").textValue());
    }
}
