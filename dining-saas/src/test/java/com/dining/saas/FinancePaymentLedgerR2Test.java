package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.entitlement.service.EntitlementAdmission;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Author boundary regression: real short transactions and RSA signing, controlled mapper/gateway adapters. */
class FinancePaymentLedgerR2Test {
    final Map<Class<?>,Object> deps = new HashMap<>();
    final List<OrderPayment> ledger = new ArrayList<>();
    final AtomicReference<PaymentOrder> saved = new AtomicReference<>();
    PaymentService service;
    Order order;
    WxPayGateway gateway;
    PaymentOrderMapper payments;
    static String privateKey;

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) { return (T) deps.computeIfAbsent(type, x -> mock(x)); }
    @BeforeAll static void key() throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        privateKey = "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----";
    }
    @BeforeEach void setup() throws Exception {
        var ds = new JdbcDataSource(); ds.setURL("jdbc:h2:mem:paymentR2" + UUID.randomUUID() + ";MODE=MySQL");
        deps.put(TransactionTemplate.class,new TransactionTemplate(new DataSourceTransactionManager(ds)));
        deps.put(Clock.class,Clock.fixed(Instant.parse("2026-11-29T01:00:00Z"),ZoneId.of("Asia/Shanghai")));
        var constructor = PaymentService.class.getConstructors()[0];
        service = (PaymentService) constructor.newInstance(Arrays.stream(constructor.getParameterTypes()).map(this::dep).toArray());
        var user = new CurrentUser(); user.setUserId(3L); user.setMerchantId(2L); user.setTokenType(TokenType.MEMBER);
        UserContext.set(user); TenantContext.setTenantId(2L);
        var member = new Member(); member.setId(3L); member.setOpenid("payer");
        when(dep(MemberMapper.class).selectById(3L)).thenReturn(member);
        var permit = mock(EntitlementAdmission.Permit.class);
        when(dep(EntitlementAdmission.class).begin()).thenAnswer(i -> { assertRc(); return permit; });
        order = new Order(); order.setId(5L); order.setOrderNo("O-R2"); order.setMerchantId(2L); order.setMemberId(3L);
        order.setShopId(7L); order.setStatus(0); order.setOriginAmount(103L); order.setDiscountAmount(0L); order.setPayAmount(103L);
        order.setWxpayAmount(85L); order.setStoredPrincipalAmount(0L); order.setStoredGiftAmount(0L); order.setPointAmount(18L); order.setCashAmount(0L);
        when(dep(OrderMapper.class).lockByOrderNo("O-R2")).thenAnswer(i -> { assertRc(); return order; });
        when(dep(OrderMapper.class).selectOne(any())).thenReturn(order);
        ledger.add(channel(1,85)); ledger.add(channel(4,18));
        when(dep(OrderPaymentMapper.class).selectList(any())).thenAnswer(i -> { assertRc(); return List.copyOf(ledger); });
        payments = dep(PaymentOrderMapper.class);
        when(payments.findByOrderNo("O-R2")).thenAnswer(i -> saved.get());
        when(payments.lockByPaymentNo(any())).thenAnswer(i -> saved.get());
        when(payments.insert(any(PaymentOrder.class))).thenAnswer(i -> { saved.set(i.getArgument(0)); return 1; });
        when(dep(IdGenerator.class).nextId()).thenReturn(8L,9L,10L);
        var config = new MerchantPayConfig(); config.setAppid("app"); config.setMchId("merchant");
        config.setCertSerialNo("serial"); config.setPrivateKeyEnc(new byte[]{1}); config.setNotifyToken("test");
        when(dep(MerchantPayConfigService.class).requirePayable()).thenReturn(config);
        when(dep(MerchantPayConfigService.class).requirePayableForPreparation()).thenReturn(config);
        when(dep(SecretCipher.class).decryptToString(any())).thenReturn(privateKey);
        gateway = dep(WxPayGateway.class);
        when(gateway.jsapiPrepay(any(),any(),any(),any())).thenAnswer(i -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); return "r2-prepay"; });
    }
    static void assertRc() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
    }
    static OrderPayment channel(int type,long amount) { var row = new OrderPayment(); row.setPayChannel(type); row.setAmount(amount); return row; }
    @AfterEach void clear() { UserContext.clear(); TenantContext.clear(); }

    void corrupt(String variant) {
        switch (variant) {
            case "negativeRow" -> ledger.get(0).setAmount(-1L);
            case "invalidChannel" -> ledger.get(0).setPayChannel(6);
            case "nullChannel" -> ledger.get(0).setPayChannel(null);
            case "nullRowAmount" -> ledger.get(0).setAmount(null);
            case "missingTrack" -> ledger.remove(0);
            case "crossTrack" -> { ledger.get(0).setAmount(84L); ledger.get(1).setAmount(19L); }
            case "negativeSnapshot" -> { order.setStoredPrincipalAmount(-1L); order.setWxpayAmount(86L); ledger.get(0).setAmount(86L); }
            case "negativeDiscount" -> { order.setDiscountAmount(-1L); order.setOriginAmount(102L); }
            case "negativeOrigin" -> order.setOriginAmount(-1L);
            case "negativePayable" -> order.setPayAmount(-1L);
            case "overDiscount" -> { order.setDiscountAmount(104L); order.setPayAmount(-1L); }
            case "wrongTotal" -> order.setPayAmount(104L);
            case "overflow" -> { ledger.clear(); ledger.add(channel(1,Long.MAX_VALUE)); ledger.add(channel(4,1)); order.setWxpayAmount(Long.MAX_VALUE); order.setPointAmount(1L); order.setPayAmount(Long.MAX_VALUE); order.setOriginAmount(Long.MAX_VALUE); }
        }
    }

    @ParameterizedTest @ValueSource(strings={"negativeRow","invalidChannel","nullChannel","nullRowAmount","missingTrack","crossTrack","negativeSnapshot","negativeDiscount","negativeOrigin","negativePayable","overDiscount","wrongTotal","overflow"})
    void invalidOriginalLedgerCannotCreateIntentOrCallChannel(String variant) {
        corrupt(variant);
        var error = assertThrows(BizException.class, () -> service.prepay("O-R2"));
        assertEquals(3007,error.getCode()); assertTrue(error.getMessage().contains("待核对"));
        assertNull(saved.get()); verifyNoInteractions(gateway); verify(payments,never()).insert(any(PaymentOrder.class));
    }

    @Test void legal103AndZeroRowsPreservePointAmountAndOriginalIntent() {
        ledger.add(channel(2,0));
        var first = service.prepay("O-R2"); var again = service.prepay("O-R2");
        assertNotNull(first.paySign()); assertEquals(first.paymentNo(),again.paymentNo()); assertEquals(first.expireAt(),again.expireAt());
        assertEquals(85L,saved.get().getAmount()); assertEquals(18L,order.getPointAmount());
        verify(payments,times(1)).insert(any(PaymentOrder.class));
    }

    @ParameterizedTest @ValueSource(ints={2,3}) void legalPositiveStoredTrackDoesNotRequireAnotherBalanceTrack(int type) {
        order.setWxpayAmount(53L); order.setPointAmount(0L);
        if (type == 2) order.setStoredPrincipalAmount(50L); else order.setStoredGiftAmount(50L);
        ledger.clear(); ledger.add(channel(1,53)); ledger.add(channel(type,50));
        assertNotNull(service.prepay("O-R2").paySign()); assertEquals(53L,saved.get().getAmount());
        // Account balances are deliberately outside this invariant; real negative-balance preservation is separate SQL QA.
    }

    @Test void validDiscountMixedPaymentAndCashConfirmationRemainConserved() throws Exception {
        order.setOriginAmount(1000L); order.setDiscountAmount(100L); order.setPayAmount(900L);
        order.setWxpayAmount(500L); order.setStoredPrincipalAmount(300L); order.setPointAmount(100L);
        ledger.clear(); ledger.add(channel(1,500)); ledger.add(channel(2,300)); ledger.add(channel(4,100));
        assertNotNull(service.prepay("O-R2").paySign()); assertEquals(500L,saved.get().getAmount());
        // The same pure rule permits legitimate cash / zero-value confirmation without a mandatory external track.
        order.setWxpayAmount(0L); order.setCashAmount(500L); ledger.set(0,channel(5,500));
        assertDoesNotThrow(() -> OrderPaymentLedger.requireConserved(order,ledger));
        order.setOriginAmount(0L); order.setDiscountAmount(0L); order.setPayAmount(0L); order.setCashAmount(0L); order.setStoredPrincipalAmount(0L); order.setPointAmount(0L);
        assertDoesNotThrow(() -> OrderPaymentLedger.requireConserved(order,List.of()));
    }

    @Test void ledgerChangedDuringGatewayCannotExposeSignatureAndKeepsOriginalIntent() {
        when(gateway.jsapiPrepay(any(),any(),any(),any())).thenAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); ledger.get(0).setAmount(-1L); return "accepted";
        });
        assertEquals(3007,assertThrows(BizException.class,() -> service.prepay("O-R2")).getCode());
        assertNotNull(saved.get()); String original = saved.get().getPaymentNo(); LocalDateTime expiry = saved.get().getExpireAt();
        assertEquals(0,saved.get().getStatus());
        ledger.get(0).setAmount(85L); doReturn("recovered").when(gateway).jsapiPrepay(any(),any(),any(),any());
        var restored = service.prepay("O-R2"); assertEquals(original,restored.paymentNo()); assertEquals(expiry,restored.expireAt());
        verify(payments,times(1)).insert(any(PaymentOrder.class));
    }

    @Test void unknownChannelOutcomeRetriesSameNumberWithoutChangingAmountOrExpiry() {
        when(gateway.jsapiPrepay(any(),any(),any(),any())).thenThrow(new WxPayGateway.WxPayException("NETWORK_ERROR","unknown"));
        assertEquals(3009,assertThrows(BizException.class,() -> service.prepay("O-R2")).getCode());
        var original = saved.get();
        doReturn("recovered").when(gateway).jsapiPrepay(any(),any(),any(),any());
        var resumed = service.prepay("O-R2"); assertEquals(original.getPaymentNo(),resumed.paymentNo()); assertEquals(original.getExpireAt(),resumed.expireAt());
        assertEquals(85L,original.getAmount()); verify(payments,times(1)).insert(any(PaymentOrder.class));
    }

    @ParameterizedTest @ValueSource(strings={"negativeRow","negativeDiscount","crossTrack"})
    void directConfirmationRejectsSameCorruptionBeforeStoredAssetMutation(String variant) throws Exception {
        corrupt(variant);
        var constructor = OrderService.class.getConstructors()[0];
        var confirmation = (OrderService) constructor.newInstance(Arrays.stream(constructor.getParameterTypes()).map(this::dep).toArray());
        var transaction = (TransactionTemplate) deps.get(TransactionTemplate.class);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertEquals(3007,assertThrows(BizException.class,() -> transaction.execute(s -> { confirmation.confirmForSettle(order); return null; })).getCode());
        verifyNoInteractions(dep(StoredAccountMapper.class));
        verify(dep(OrderPaymentMapper.class),never()).updateById(any(OrderPayment.class));
    }
}
