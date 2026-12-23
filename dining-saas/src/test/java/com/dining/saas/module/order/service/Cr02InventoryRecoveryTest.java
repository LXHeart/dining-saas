package com.dining.saas.module.order.service;
import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.mapper.SkuStockMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderSkuOccupation;
import com.dining.saas.module.order.mapper.*;
import org.junit.jupiter.api.*;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class Cr02InventoryRecoveryTest {
    final SkuStockMapper stock=mock(SkuStockMapper.class);
    final OrderSkuOccupationMapper occs=mock(OrderSkuOccupationMapper.class);
    final OrderMapper orders=mock(OrderMapper.class);
    final SkuStockOccupationService service=new SkuStockOccupationService(stock,occs,mock(IdGenerator.class),orders,java.time.Clock.systemUTC());
    OrderSkuOccupation row;
    @BeforeEach void setup(){
        row=new OrderSkuOccupation();row.setId(1L);row.setOrderId(2L);row.setSkuId(3L);row.setStockDate(LocalDate.of(2026,11,30));row.setQty(5);row.setRefundedQty(0);row.setReleaseTargetQty(0);
        when(occs.selectList(any())).thenReturn(List.of(row));when(occs.selectOne(any())).thenReturn(row);
        when(occs.setReleaseTarget(eq(1L),anyInt(),anyInt())).thenReturn(1);
        var order=new Order();order.setId(2L);order.setMerchantId(4L);when(orders.lockById(2L)).thenReturn(order);
        when(occs.setRestored(eq(1L),anyInt(),anyInt())).thenAnswer(i->{row.setRefundedQty(i.getArgument(2));return 1;});
    }
    @Test void cancellationAndRefundRecordTargetsWithoutInventoryDependency(){
        doThrow(new IllegalStateException("broken stock DB")).when(stock).restock(anyLong(),any(),anyInt());
        var result=service.releaseOnRefund(2L,3L,2);assertEquals(new SkuStockOccupationService.ReleaseResult(2,0,2),result);
        service.releaseOnCancel(2L);assertEquals(5,row.getReleaseTargetQty());assertEquals(0,row.getRefundedQty());
        service.releaseOnRefund(2L,3L,4);assertEquals(5,row.getReleaseTargetQty());verifyNoInteractions(stock);verify(occs,never()).deleteById(anyLong());
    }
    @Test void zeroAndSqlFailuresKeepOriginalDateAndActualForOneLaterRetry(){
        service.releaseOnCancel(2L);assertThrows(BizException.class,()->service.reconcileOccupation(2L));assertEquals(0,row.getRefundedQty());
        when(stock.restock(3L,row.getStockDate(),5)).thenThrow(new IllegalStateException("DB unavailable"));assertThrows(IllegalStateException.class,()->service.reconcileOccupation(2L));assertEquals(0,row.getRefundedQty());
        doReturn(1).when(stock).restock(3L,row.getStockDate(),5);assertEquals(new SkuStockOccupationService.ReleaseResult(5,5,0),service.reconcileOccupation(2L));service.reconcileOccupation(2L);
        verify(occs,times(1)).setRestored(1L,0,5);verify(stock,times(3)).restock(3L,LocalDate.of(2026,11,30),5);
    }
    @Test void targetFailureMustNotPretendMoneyCanFinish(){
        when(occs.setReleaseTarget(1L,0,5)).thenReturn(0);assertThrows(BizException.class,()->service.releaseOnCancel(2L));assertEquals(0,row.getReleaseTargetQty());verifyNoInteractions(stock);
    }
    @Test void actualFailureEscapesForTransactionRollbackAndEditRejectsOutstandingRelease(){
        row.setReleaseTargetQty(5);doReturn(1).when(stock).restock(3L,row.getStockDate(),5);doReturn(0).when(occs).setRestored(1L,0,5);
        assertThrows(BizException.class,()->service.reconcileOccupation(2L));assertThrows(BizException.class,()->service.replacePending(4L,2L,java.util.Map.of(3L,1)));assertEquals(0,row.getRefundedQty());
    }
}
