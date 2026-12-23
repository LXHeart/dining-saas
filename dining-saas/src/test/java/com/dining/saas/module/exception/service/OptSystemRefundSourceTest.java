package com.dining.saas.module.exception.service;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Controlled JDBC adapter rows; exercises production evidence and action projection, not SQL execution. */
class OptSystemRefundSourceTest {
    Map<String,Object> refund,order,payment;String no;ObjectMapper json;JdbcTemplate db;ExceptionSourceService sources;ExceptionStore store;
    final List<String> queries=new ArrayList<>();final LocalDateTime at=LocalDateTime.of(2026,12,3,12,0);
    long localFlows;
    @BeforeEach void setup() throws Exception {
        json=new ObjectMapper().findAndRegisterModules();
        no="R"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("2:O-SRC:LATE:P-SRC".getBytes(StandardCharsets.UTF_8))).substring(0,20);
        order=new HashMap<>(Map.of("id",5L,"merchant_id",2L,"shop_id",7L,"order_no","O-SRC","status",4,"wxpay_amount",103L));
        payment=new HashMap<>(Map.of("merchant_id",2L,"payment_no","P-SRC","order_no","O-SRC","wx_transaction_id","T-SRC","mch_id","M-SRC","amount",103L,"status",1));
        refund=new HashMap<>();refund.putAll(Map.of("id",8L,"merchant_id",2L,"refund_no",no,"order_no","O-SRC","payment_no","P-SRC","status",1,"execution_phase","COMPLETED","plan_version",1,"refund_amount",103L,"wxpay_amount",103L));
        refund.putAll(Map.of("actor_type","SYSTEM","source_fact_version","v1","channel_status","SUCCESS","wx_refund_id","RF-SRC","channel_confirmed_at",at,"refunded_at",at,"point_recovery_state","NOT_REQUIRED","point_earn_due",0L,"point_earn_back",0L));
        refund.put("request_snapshot",json.writeValueAsString(Map.of("evidenceVersion",1,"source","LATE_PAYMENT","merchantId","2","orderNo","O-SRC","paymentNo","P-SRC","transactionId","T-SRC","mchId","M-SRC","amount",103L)));
        refund.put("channel_result_json",new RefundChannelResult(no,"RF-SRC","P-SRC","T-SRC","M-SRC",103L,103L,"CNY","SUCCESS",at,RefundChannelResult.Source.QUERY).evidenceJson(json,at.plusMinutes(1)));
        refund.put("point_recovery_json","{\"source\":\"LATE_PAYMENT\",\"localAssets\":\"CANCELLED_ORDER_UNCHANGED\"}");
        refund.put("completion_result",json.writeValueAsString(new RefundService.RefundResult(no,103L,103L,0,0,0,0,0,1,"SUCCESS",at,"NOT_REQUIRED",0L)));
        db=mock(JdbcTemplate.class,invocation->{String method=invocation.getMethod().getName();if(method.equals("queryForList")){String sql=invocation.getArgument(0);queries.add(sql);if(sql.contains("FROM refund_order"))return List.of(refund);if(sql.contains("FROM `order`"))return List.of(order);if(sql.contains("FROM payment_order"))return List.of(payment);if(sql.contains("FROM shop"))return List.of(Map.of("id",7L));if(sql.contains("FROM exception_case"))return List.of();throw new AssertionError("Unexpected row query: "+sql);}if(method.equals("queryForObject")){String sql=invocation.getArgument(0);queries.add(sql);if(sql.contains("SUM(refunded_amount)"))return 0L;if(sql.contains("SUM(wxpay_amount)"))return 103L;if(sql.contains("idempotent_key IN"))return localFlows;return 0L;}return RETURNS_DEFAULTS.answer(invocation);});
        store=new ExceptionStore(db,mock(IdGenerator.class),json,Clock.systemUTC(),mock(PlatformTransactionManager.class));sources=new ExceptionSourceService(store);
    }
    @AfterEach void clear(){UserContext.clear();}
    @Test void strictCancelledCompensationResolvesWithoutOrdinaryPaymentLedger(){var fact=sources.read(2L,"REFUND_PLAN",8L,false);assertEquals("SYSTEM_LATE_PAYMENT",fact.knownFacts().get("origin"));assertTrue(fact.resolved(),fact.unknownFacts().toString());assertFalse(queries.stream().anyMatch(s->s.contains("FROM order_payment")));assertTrue(queries.stream().anyMatch(s->s.contains("FROM point_flow")));}
    @Test void verifiedLegacyDoesNotRequireActorBackfill(){refund.remove("actor_type");refund.remove("request_snapshot");var fact=sources.read(2L,"REFUND_PLAN",8L,false);assertTrue(fact.resolved(),fact.unknownFacts().toString());assertNull(fact.originalActorType());}
    @ParameterizedTest @ValueSource(strings={"metadata","payment","order","amount","cash","humanIntent","fakeSystemOwner"}) void uncertainLegacyNeverResolvesOrShowsFinancialPlan(String variant){switch(variant){case "metadata"->refund.put("request_snapshot","{}");case "payment"->payment.put("merchant_id",9L);case "order"->order.put("status",1);case "amount"->payment.put("amount",999L);case "cash"->refund.put("cash_amount",1L);case "humanIntent"->refund.put("confirmed_by",3L);case "fakeSystemOwner"->refund.put("actor_id",3L);}var fact=sources.read(2L,"REFUND_PLAN",8L,false);assertEquals("LEGACY_UNVERIFIED",fact.knownFacts().get("origin"));assertFalse(fact.resolved());assertFalse(fact.knownFacts().containsKey("refundAmount"));assertTrue(fact.unknownFacts().contains("SYSTEM_SOURCE_UNVERIFIED"));}
    @ParameterizedTest @ValueSource(strings={"channel","time","receipt","recovery","flow"}) void systemCompletionStillRequiresTrustedReceiptAndNoDuplicateLocalEffects(String variant) throws Exception {switch(variant){case "channel"->refund.put("channel_result_json",refund.get("channel_result_json").toString().replace("RF-SRC","FORGED"));case "time"->refund.put("refunded_at",at.plusDays(1));case "receipt"->refund.put("completion_result",refund.get("completion_result").toString().replace("\"refundAmount\":103","\"refundAmount\":102"));case "recovery"->refund.put("point_recovery_json","{}");case "flow"->localFlows=1L;}var fact=sources.read(2L,"REFUND_PLAN",8L,false);assertFalse(fact.resolved(),variant);assertFalse(fact.unknownFacts().isEmpty());}
    @Test void ordinaryRefundStillRequiresOrdinaryLedger(){order.put("status",1);refund.put("actor_type","admin");refund.put("actor_id",3L);refund.put("request_snapshot","{}");var fact=sources.read(2L,"REFUND_PLAN",8L,false);assertEquals("STAFF",fact.knownFacts().get("origin"));assertFalse(fact.resolved());assertTrue(fact.unknownFacts().contains("CHANNEL_LEDGER_MISMATCH_1"));assertTrue(queries.stream().anyMatch(s->s.contains("FROM order_payment")));}
    @ParameterizedTest @ValueSource(strings={"refund","exceptionOnly","impersonate","ordinaryOtherOwner"}) void sourceOffersOnlyAuthorizedSystemAction(String variant){var current=new CurrentUser();current.setUserId(3L);current.setTokenType(variant.equals("impersonate")?TokenType.ADMIN_IMPERSONATE:TokenType.ADMIN);current.setPermissions(variant.equals("exceptionOnly")?Set.of("exception:handle"):Set.of("order:refund"));UserContext.set(current);if(variant.equals("ordinaryOtherOwner")){refund.put("actor_type","admin");refund.put("actor_id",99L);refund.put("request_snapshot","{}");}var access=mock(ExceptionAccess.class);when(access.sourceRead()).thenReturn(new ExceptionAccess.Actor("ADMIN",3L,2L,new ShopScope(ShopScope.Mode.ALL,Set.of(),0),null));var cases=new ExceptionCaseService(store,access,sources,mock(ExceptionNotificationService.class));var out=cases.source("REFUND_PLAN",8L);var actions=(List<?>)out.get("allowedActions");if(variant.equals("refund")){assertEquals(1,actions.size());var action=(Map<?,?>)actions.get(0);assertEquals("OPEN_SYSTEM_REFUND",action.get("action"));assertEquals("INLINE_SYSTEM_PLAN",action.get("presentation"));assertEquals("/admin/refund/system/"+no,action.get("path"));assertFalse(out.containsKey("originalPlan"));}else assertTrue(actions.isEmpty());}
}
