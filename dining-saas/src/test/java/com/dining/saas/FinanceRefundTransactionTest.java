package com.dining.saas;

import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual Spring transaction with H2-backed receipt/evidence writes. Mappers/locks are adapters, not MySQL proof. */
class FinanceRefundTransactionTest {
    @Test void failureRollsBackChannelEvidenceAndSuccessThenRetriesOnce() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:financeRefund;MODE=MySQL;DB_CLOSE_DELAY=-1");
        var jdbc=new JdbcTemplate(ds);jdbc.execute("CREATE TABLE refund_test(status INT, channel VARCHAR(30), evidence VARCHAR(4000))");
        jdbc.update("INSERT INTO refund_test VALUES(0,NULL,NULL)");
        Map<Class<?>,Object> dependencies=new HashMap<>();var constructor=RefundService.class.getConstructors()[0];
        Object[] args=Arrays.stream(constructor.getParameterTypes()).map(t->dependencies.computeIfAbsent(t,
                x->x==ObjectMapper.class?new ObjectMapper().findAndRegisterModules():mock(x))).toArray();
        var target=(RefundService)constructor.newInstance(args);
        var refunds=(RefundOrderMapper)dependencies.get(RefundOrderMapper.class);
        var orders=(OrderMapper)dependencies.get(OrderMapper.class);
        var locks=(SessionOrderLock)dependencies.get(SessionOrderLock.class);
        var channels=(OrderPaymentMapper)dependencies.get(OrderPaymentMapper.class);
        var payments=(PaymentOrderMapper)dependencies.get(PaymentOrderMapper.class);
        var items=(RefundOrderItemMapper)dependencies.get(RefundOrderItemMapper.class);
        Order order=new Order();order.setId(1L);order.setMerchantId(2L);order.setOrderNo("O");order.setStatus(1);
        order.setOriginAmount(1000L);order.setDiscountAmount(0L);order.setPayAmount(1000L);order.setWxpayAmount(1000L);
        when(locks.lock("O")).thenReturn(order);when(orders.lockByOrderNo("O")).thenReturn(order);
        java.util.function.Supplier<RefundOrder> read=()->jdbc.queryForObject("SELECT * FROM refund_test",(rs,row)->{
            var r=new RefundOrder();r.setId(4L);r.setMerchantId(2L);r.setOrderNo("O");r.setRefundNo("R");r.setPaymentNo("P");
            r.setStatus(rs.getInt("status"));r.setExecutionPhase(r.getStatus()==1?"COMPLETED":"CONFIRMED");r.setRefundAmount(100L);r.setWxpayAmount(100L);
            r.setChannelStatus(rs.getString("channel"));r.setChannelResultJson(rs.getString("evidence"));
            if("SUCCESS".equals(r.getChannelStatus()))r.setChannelConfirmedAt(LocalDateTime.now());return r;});
        when(refunds.findByRefundNo("R")).thenAnswer(i->read.get());when(refunds.lockByRefundNo("R")).thenAnswer(i->read.get());
        when(refunds.recordObservation(any(),any(),any(),any(),any())).thenAnswer(i->jdbc.update("UPDATE refund_test SET channel=?,evidence=?",new Object[]{i.getArgument(1),i.getArgument(2)}));
        when(refunds.markSucceeded(eq("R"),isNull(),any(),any())).thenAnswer(i->jdbc.update("UPDATE refund_test SET status=1 WHERE status=0 AND channel='SUCCESS'"));
        when(refunds.updateById(any(RefundOrder.class))).thenReturn(1);
        when(refunds.sumRefunded("O")).thenReturn(100L);when(items.listOf(2L,"R")).thenReturn(List.of());
        var payment=new PaymentOrder();payment.setMerchantId(2L);payment.setOrderNo("O");payment.setPaymentNo("P");payment.setWxTransactionId("T");payment.setMchId("M");payment.setAmount(1000L);
        when(payments.findByPaymentNo("P")).thenReturn(payment);
        var channel=new OrderPayment();channel.setId(5L);channel.setPayChannel(1);channel.setAmount(1000L);channel.setStatus(1);
        when(channels.selectList(any())).thenReturn(List.of(channel));
        when(channels.addRefunded(5L,100L)).thenThrow(new IllegalStateException("forced local write")).thenReturn(1);
        var proxy=new ProxyFactory(target);proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));
        RefundService service=(RefundService)proxy.getProxy();
        var result=new RefundChannelResult("R","RF","P","T","M",100L,1000L,"CNY","SUCCESS",LocalDateTime.now(),RefundChannelResult.Source.NOTIFY);
        assertThrows(IllegalStateException.class,()->service.observeChannel("R",result));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM refund_test",Integer.class));
        assertNull(jdbc.queryForObject("SELECT evidence FROM refund_test",String.class));
        service.observeChannel("R",result);service.observeChannel("R",result);
        assertEquals(1,jdbc.queryForObject("SELECT status FROM refund_test",Integer.class));
        assertNotNull(jdbc.queryForObject("SELECT evidence FROM refund_test",String.class));
        verify(channels,times(2)).addRefunded(5L,100L); // once rolled back, once committed, duplicate bypasses it
    }
    @Test void productionFreezeSqlAllowsUntouchedDebtAndRejectsFrozenAccount() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:financeFreeze;MODE=MySQL;DB_CLOSE_DELAY=-1");var jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE stored_account(merchant_id BIGINT,member_id BIGINT,balance BIGINT,gift_balance BIGINT,frozen_principal BIGINT,frozen_gift BIGINT,version INT,status INT)");
        jdbc.update("INSERT INTO stored_account VALUES(1,2,-100,500,0,0,0,1)");
        var method=StoredAccountMapper.class.getMethod("freeze",Long.class,Long.class,long.class,long.class);
        String sql=String.join(" ",method.getAnnotation(org.apache.ibatis.annotations.Update.class).value());
        sql=sql.replace("#{merchantId}","1").replace("#{memberId}","2").replace("#{principal}","0").replace("#{gift}","200");
        assertEquals(1,jdbc.update(sql));assertEquals(-100,jdbc.queryForObject("SELECT balance FROM stored_account",Long.class));
        assertEquals(300,jdbc.queryForObject("SELECT gift_balance FROM stored_account",Long.class));
        jdbc.update("UPDATE stored_account SET status=0");assertEquals(0,jdbc.update(sql));
    }
}
