package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.entity.AdminUserShop;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Spring RC transactions and production scope resolver; mapper/channel adapters are controlled.
 * Does not replace the independent production JWT/HTTP/MySQL race regression. */
class FinanceRefreshR2Test {
    final Map<Class<?>,Object> deps = new HashMap<>();
    RefundService service;
    TransactionTemplate tx;
    RefundOrder refund;
    Order order;
    AdminUser account;
    Shop shop;
    WxPayGateway gateway;
    RefundOrderMapper refunds;
    AdminPermissionService permissions;

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) { return (T) deps.computeIfAbsent(type, x -> mock(x)); }

    @BeforeEach void setup() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:refreshR2" + UUID.randomUUID() + ";MODE=MySQL");
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        deps.put(TransactionTemplate.class, tx);
        deps.put(ObjectMapper.class, new ObjectMapper().findAndRegisterModules());
        var orders = dep(OrderMapper.class);
        deps.put(SessionOrderLock.class, new SessionOrderLock(orders, dep(DiningSessionMapper.class)));
        permissions = dep(AdminPermissionService.class);
        deps.put(ShopScopeResolver.class, new ShopScopeResolver(dep(AdminUserMapper.class), dep(AdminUserShopMapper.class), dep(ShopMapper.class), permissions));
        var constructor = RefundService.class.getConstructors()[0];
        service = (RefundService) constructor.newInstance(Arrays.stream(constructor.getParameterTypes()).map(this::dep).toArray());
        var actor = new CurrentUser(); actor.setUserId(3L); actor.setMerchantId(2L);
        actor.setTokenType(TokenType.ADMIN); actor.setTokenVersion(0); actor.setPermissions(Set.of("order:refund"));
        UserContext.set(actor); TenantContext.setTenantId(2L);
        account = new AdminUser(); account.setId(3L); account.setMerchantId(2L); account.setStatus(1);
        account.setIsSuper(0); account.setTokenVersion(0); account.setScopeMode("ALL");
        when(dep(AdminUserMapper.class).selectOne(any())).thenReturn(account);
        when(permissions.loadPermissionCodes(eq(3L), eq(2L), eq(false), anyBoolean())).thenReturn(Set.of("order:refund"));
        shop = new Shop(); shop.setId(7L); shop.setMerchantId(2L);
        when(dep(ShopMapper.class).selectById(7L)).thenReturn(shop);
        when(dep(ShopMapper.class).selectList(any())).thenReturn(List.of(shop));
        var link = new AdminUserShop(); link.setShopId(7L);
        when(dep(AdminUserShopMapper.class).selectList(any())).thenReturn(List.of(link));
        order = new Order(); order.setId(5L); order.setMerchantId(2L); order.setOrderNo("O-R2"); order.setShopId(7L);
        order.setOriginAmount(103L); order.setDiscountAmount(0L); order.setPayAmount(103L); order.setWxpayAmount(103L);
        when(orders.selectOne(any())).thenReturn(order);
        when(orders.lockByOrderNo("O-R2")).thenAnswer(i -> { assertRc(); return order; });
        refund = new RefundOrder(); refund.setId(8L); refund.setMerchantId(2L); refund.setActorId(3L); refund.setActorType("admin");
        refund.setOrderNo("O-R2"); refund.setPaymentNo("P-R2"); refund.setRefundNo("R-R2"); refund.setStatus(0);
        refund.setExecutionPhase("CONFIRMED"); refund.setWxpayAmount(34L); refund.setRefundAmount(34L); refund.setRequestSnapshot("{}");
        refunds = dep(RefundOrderMapper.class);
        when(refunds.findByRefundNo("R-R2")).thenReturn(refund);
        when(refunds.lockByRefundNo("R-R2")).thenAnswer(i -> { assertRc(); return refund; });
        when(dep(RefundOrderItemMapper.class).listOf(2L,"R-R2")).thenReturn(List.of());
        when(refunds.recordObservation(any(),any(),any(),any(),any())).thenAnswer(i -> { assertRc(); return 1; });
        when(refunds.recordChannelProblem(any(),any())).thenAnswer(i -> { assertRc(); return 1; });
        var ledger = new OrderPayment(); ledger.setPayChannel(1); ledger.setAmount(103L);
        when(dep(OrderPaymentMapper.class).selectList(any())).thenReturn(List.of(ledger));
        var payment = new PaymentOrder(); payment.setMerchantId(2L); payment.setOrderNo("O-R2"); payment.setPaymentNo("P-R2");
        payment.setMchId("M-R2"); payment.setWxTransactionId("T-R2"); payment.setAmount(103L);
        when(dep(PaymentOrderMapper.class).findByPaymentNo("P-R2")).thenReturn(payment);
        var config = new MerchantPayConfig(); config.setMchId("M-R2"); config.setCertSerialNo("serial"); config.setPrivateKeyEnc(new byte[]{1});
        when(dep(MerchantPayConfigService.class).forOriginalPayment(any(PaymentOrder.class))).thenReturn(config);
        when(dep(SecretCipher.class).decryptToString(any())).thenReturn("key");
        gateway = dep(WxPayGateway.class);
        when(gateway.queryRefund(any(),any(),any(),eq("R-R2"))).thenAnswer(i -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return observation(); });
    }

    static void assertRc() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
    }
    RefundChannelResult observation() { return new RefundChannelResult("R-R2","RF-R2","P-R2","T-R2","M-R2",34L,103L,"CNY","PROCESSING",null,RefundChannelResult.Source.QUERY); }
    @AfterEach void clear() { UserContext.clear(); TenantContext.clear(); }

    @ParameterizedTest @ValueSource(strings={"ALL","SET"}) void ownAuthorizedPlanQueriesOutsideTransactionAndReturnsOriginal(String mode) {
        account.setScopeMode(mode);
        assertEquals("R-R2", service.refreshPlan("R-R2").refundNo());
        verify(gateway).queryRefund(any(),any(),any(),eq("R-R2"));
        verify(gateway,never()).refund(any(),any(),any(),any());
        verify(refunds).recordObservation(eq("R-R2"),eq("PROCESSING"),any(),eq("RF-R2"),isNull());
    }

    @ParameterizedTest @ValueSource(strings={"actor","shop","tenant","permission","revoked"}) void invalidBindingIsRejectedBeforeQuery(String variant) {
        switch (variant) {
            case "actor" -> refund.setActorId(99L);
            case "shop" -> { account.setScopeMode("SET"); order.setShopId(9L); }
            case "tenant" -> refund.setMerchantId(99L);
            case "permission" -> when(permissions.loadPermissionCodes(eq(3L),eq(2L),eq(false),anyBoolean())).thenReturn(Set.of());
            case "revoked" -> account.setTokenVersion(1);
        }
        assertThrows(BizException.class, () -> service.refreshPlan("R-R2"));
        verifyNoInteractions(gateway);
        verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());
    }

    @ParameterizedTest @ValueSource(strings={"RESOURCE_NOT_EXISTS","NETWORK_ERROR"}) void queryOnlyNeverAppliesEvenWhenOriginalQueryConfirmsMissing(String code) throws Exception {
        var constructor = WxPayGateway.WxPayException.class.getDeclaredConstructor(String.class,String.class,Integer.class,boolean.class,RefundChannelResult.Source.class,String.class,String.class);
        constructor.setAccessible(true);
        var failure = constructor.newInstance(code,"controlled",404,true,RefundChannelResult.Source.QUERY,"M-R2","R-R2");
        when(gateway.queryRefund(any(),any(),any(),any())).thenAnswer(i -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); throw failure; });
        assertEquals("R-R2",service.refreshPlan("R-R2").refundNo());
        verify(gateway,never()).refund(any(),any(),any(),any());
        verify(refunds).recordChannelProblem(eq("R-R2"),contains(code));
    }

    @ParameterizedTest @ValueSource(strings={"success","failure","owner"}) void changesDuringQueryCannotWriteObservationOrProblem(String variant) {
        when(gateway.queryRefund(any(),any(),any(),any())).thenAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            if ("owner".equals(variant)) refund.setActorId(99L); else account.setTokenVersion(1);
            if ("failure".equals(variant)) throw new WxPayGateway.WxPayException("NETWORK_ERROR","unknown");
            return observation();
        });
        assertThrows(BizException.class, () -> service.refreshPlan("R-R2"));
        verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());
        verify(refunds,never()).recordChannelProblem(any(),any());
        verify(gateway,never()).refund(any(),any(),any(),any());
    }

    @Test void outerTransactionCannotKeepLocksAcrossQuery() {
        assertThrows(IllegalStateException.class, () -> tx.execute(s -> service.refreshPlan("R-R2")));
        verifyNoInteractions(gateway);
    }
}
