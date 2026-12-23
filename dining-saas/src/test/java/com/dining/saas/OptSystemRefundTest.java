package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.entity.*;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.order.controller.AdminRefundController;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.member.mapper.PointFlowMapper;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.module.table.entity.DiningSession;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Author checks: production service/scope/transaction boundaries, controlled mapper/channel adapters.
 * The private H2 connection coordinates transactions only; no business SQL, JWT server or real channel. */
class OptSystemRefundTest {
    final Map<Class<?>,Object> deps=new HashMap<>();
    RefundService service; TransactionTemplate tx; RefundOrder refund; Order order; PaymentOrder payment;
    AdminUser account; Shop shop; DiningSession session; WxPayGateway gateway; RefundOrderMapper refunds;
    AdminPermissionService permissions; ObjectMapper json; String no;
    final LocalDateTime successTime=LocalDateTime.of(2026,12,3,12,0);
    @SuppressWarnings("unchecked") <T>T dep(Class<T> t){return (T)deps.computeIfAbsent(t,k->mock(k));}
    @BeforeEach void setup() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:optSystem"+UUID.randomUUID());
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        deps.put(TransactionTemplate.class,tx);json=new ObjectMapper().findAndRegisterModules();deps.put(ObjectMapper.class,json);
        deps.put(SessionOrderLock.class,new SessionOrderLock(dep(OrderMapper.class),dep(DiningSessionMapper.class)));
        permissions=dep(AdminPermissionService.class);
        deps.put(ShopScopeResolver.class,new ShopScopeResolver(dep(AdminUserMapper.class),dep(AdminUserShopMapper.class),dep(ShopMapper.class),permissions));
        var ctor=RefundService.class.getConstructors()[0];service=(RefundService)ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray());
        var actor=new CurrentUser();actor.setUserId(3L);actor.setMerchantId(2L);actor.setTokenType(TokenType.ADMIN);actor.setTokenVersion(0);actor.setPermissions(Set.of("order:refund"));UserContext.set(actor);TenantContext.setTenantId(2L);
        account=new AdminUser();account.setId(3L);account.setMerchantId(2L);account.setStatus(1);account.setIsSuper(0);account.setTokenVersion(0);account.setScopeMode("ALL");
        when(dep(AdminUserMapper.class).selectOne(any())).thenReturn(account);
        when(permissions.loadPermissionCodes(eq(3L),eq(2L),eq(false),anyBoolean())).thenReturn(Set.of("order:refund"));
        shop=new Shop();shop.setId(7L);shop.setMerchantId(2L);when(dep(ShopMapper.class).selectById(7L)).thenReturn(shop);when(dep(ShopMapper.class).selectList(any())).thenReturn(List.of(shop));
        var link=new AdminUserShop();link.setShopId(7L);when(dep(AdminUserShopMapper.class).selectList(any())).thenReturn(List.of(link));
        order=new Order();order.setId(5L);order.setMerchantId(2L);order.setOrderNo("O-SYS");order.setShopId(7L);order.setSessionId(9L);order.setStatus(4);order.setWxpayAmount(103L);order.setPayAmount(103L);order.setOriginAmount(103L);order.setDiscountAmount(0L);
        session=new DiningSession();session.setId(9L);session.setMerchantId(2L);session.setShopId(7L);
        when(dep(DiningSessionMapper.class).selectById(9L)).thenReturn(session);when(dep(DiningSessionMapper.class).lockById(9L)).thenAnswer(i->{assertRc();return session;});
        when(dep(OrderMapper.class).selectOne(any())).thenReturn(order);when(dep(OrderMapper.class).lockByOrderNo("O-SYS")).thenAnswer(i->{assertRc();return order;});
        payment=new PaymentOrder();payment.setMerchantId(2L);payment.setOrderNo("O-SYS");payment.setPaymentNo("P-SYS");payment.setWxTransactionId("T-SYS");payment.setMchId("M-SYS");payment.setAmount(103L);payment.setStatus(1);
        when(dep(PaymentOrderMapper.class).findByPaymentNo("P-SYS")).thenReturn(payment);
        no="R"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("2:O-SYS:LATE:P-SYS".getBytes(StandardCharsets.UTF_8))).substring(0,20);
        refund=new RefundOrder();refund.setId(8L);refund.setMerchantId(2L);refund.setOrderNo("O-SYS");refund.setPaymentNo("P-SYS");refund.setRefundNo(no);refund.setStatus(0);refund.setExecutionPhase("CONFIRMED");refund.setPlanVersion(1);refund.setRefundAmount(103L);refund.setWxpayAmount(103L);refund.setActorType("SYSTEM");
        refund.setRequestSnapshot(json.writeValueAsString(Map.of("evidenceVersion",1,"source","LATE_PAYMENT","merchantId","2","orderNo","O-SYS","paymentNo","P-SYS","transactionId","T-SYS","mchId","M-SYS","amount",103)));
        refunds=dep(RefundOrderMapper.class);when(refunds.findByRefundNo(no)).thenAnswer(i->refund);when(refunds.lockByRefundNo(no)).thenAnswer(i->{assertRc();return refund;});
        when(dep(RefundOrderItemMapper.class).listOf(2L,no)).thenReturn(List.of());
        when(refunds.claimInitialSend(no)).thenAnswer(i->{assertRc();if(refund.getChannelStatus()!=null)return 0;refund.setChannelStatus("SEND_UNKNOWN");return 1;});
        when(refunds.recordObservation(any(),any(),any(),any(),any())).thenAnswer(i->{assertRc();refund.setChannelStatus(i.getArgument(1));refund.setChannelResultJson(i.getArgument(2));refund.setWxRefundId(i.getArgument(3));refund.setChannelConfirmedAt(i.getArgument(4));return 1;});
        when(refunds.markSucceeded(eq(no),isNull(),any(),any())).thenAnswer(i->{assertRc();if(refund.getStatus()!=0)return 0;refund.setStatus(1);refund.setExecutionPhase("COMPLETED");refund.setRefundedAt(i.getArgument(2));return 1;});
        when(refunds.updateById(any(RefundOrder.class))).thenAnswer(i->{assertRc();RefundOrder r=i.getArgument(0);refund.setPointBack(r.getPointBack());refund.setPointEarnBack(r.getPointEarnBack());refund.setGrowthBack(r.getGrowthBack());refund.setPointEarnDue(r.getPointEarnDue());refund.setPointRecoveryState(r.getPointRecoveryState());refund.setPointRecoveryJson(r.getPointRecoveryJson());refund.setCompletionResult(r.getCompletionResult());return 1;});
        when(refunds.recordChannelProblem(any(),any())).thenAnswer(i->{assertRc();refund.setFailReason(i.getArgument(1));return 1;});
        var config=new MerchantPayConfig();config.setMchId("M-SYS");config.setCertSerialNo("serial");config.setPrivateKeyEnc(new byte[]{1});when(dep(MerchantPayConfigService.class).forOriginalPayment(any(PaymentOrder.class))).thenReturn(config);when(dep(SecretCipher.class).decryptToString(any())).thenReturn("key");
        when(dep(AdminOperationLogMapper.class).insert(any(AdminOperationLog.class))).thenReturn(1);
        gateway=dep(WxPayGateway.class);when(gateway.queryRefund(any(),any(),any(),eq(no))).thenAnswer(i->{assertOutside();return observation("PROCESSING",RefundChannelResult.Source.QUERY);});
        when(gateway.refund(any(),any(),any(),any())).thenAnswer(i->{assertOutside();assertEquals("SEND_UNKNOWN",refund.getChannelStatus());WxPayGateway.RefundApply request=i.getArgument(3);assertEquals(no,request.outRefundNo());return observation("SUCCESS",RefundChannelResult.Source.APPLY);});
    }
    static void assertRc(){assertTrue(TransactionSynchronizationManager.isActualTransactionActive());assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());}
    static void assertOutside(){assertFalse(TransactionSynchronizationManager.isActualTransactionActive());}
    RefundChannelResult observation(String status,RefundChannelResult.Source source){return new RefundChannelResult(no,"RF-SYS","P-SYS","T-SYS","M-SYS",103L,103L,"CNY",status,"SUCCESS".equals(status)?successTime:null,source);}
    WxPayGateway.WxPayException missing() throws Exception {var c=WxPayGateway.WxPayException.class.getDeclaredConstructor(String.class,String.class,Integer.class,boolean.class,RefundChannelResult.Source.class,String.class,String.class);c.setAccessible(true);return c.newInstance("RESOURCE_NOT_EXISTS","missing",404,true,RefundChannelResult.Source.QUERY,"M-SYS",no);}
    @AfterEach void clear(){UserContext.clear();TenantContext.clear();}
    @ParameterizedTest @ValueSource(strings={"ALL","SET"}) void currentStaffCanReadWithoutBecomingOwner(String mode){account.setScopeMode(mode);var view=service.getSystemPlan(no);assertEquals("SYSTEM_LATE_PAYMENT",view.get("origin"));assertEquals(103L,view.get("refundAmount"));assertNull(refund.getActorId());assertEquals("SYSTEM",refund.getActorType());assertEquals(3,((List<?>)view.get("allowedActions")).size());}
    @Test void strictLegacySourceAcceptedWithoutBackfill(){refund.setActorType(null);refund.setRequestSnapshot(null);assertEquals("SYSTEM_LATE_PAYMENT",service.getSystemPlan(no).get("origin"));assertNull(refund.getActorType());verify(refunds,never()).updateById(any(RefundOrder.class));}
    @ParameterizedTest @ValueSource(strings={"metadata","paymentAmount","transaction","paymentTenant","paymentOrder","orderStatus","refundNo","cash","intent","line"}) void incompleteProofIsDiagnosticOnly(String variant){switch(variant){case "metadata"->refund.setRequestSnapshot("{}");case "paymentAmount"->payment.setAmount(102L);case "transaction"->payment.setWxTransactionId(null);case "paymentTenant"->payment.setMerchantId(8L);case "paymentOrder"->payment.setOrderNo("OTHER");case "orderStatus"->order.setStatus(1);case "refundNo"->refund.setRefundNo("R-FORGED");case "cash"->refund.setCashAmount(1L);case "intent"->refund.setConfirmedBy(3L);case "line"->when(dep(RefundOrderItemMapper.class).listOf(2L,no)).thenReturn(List.of(new RefundOrderItem()));}var view=service.getSystemPlan(no);assertEquals("LEGACY_UNVERIFIED",view.get("origin"));assertFalse(view.containsKey("refundAmount"));assertEquals(1,((List<?>)view.get("allowedActions")).size());assertThrows(BizException.class,()->service.refreshSystemPlan(no));assertThrows(BizException.class,()->service.recoverSystemPlan(no,1));verifyNoInteractions(gateway);}
    @ParameterizedTest @ValueSource(strings={"tenant","orderTenant","shopTenant","sessionTenant","sessionShop","scope","permission","version","impersonate","platform","humanOwner"}) void invalidAuthorityOrActualBindingRejectsBeforeChannel(String variant){switch(variant){case "tenant"->refund.setMerchantId(8L);case "orderTenant"->order.setMerchantId(8L);case "shopTenant"->shop.setMerchantId(8L);case "sessionTenant"->session.setMerchantId(8L);case "sessionShop"->session.setShopId(8L);case "scope"->account.setScopeMode("NONE");case "permission"->when(permissions.loadPermissionCodes(anyLong(),anyLong(),anyBoolean(),anyBoolean())).thenReturn(Set.of("exception:handle"));case "version"->account.setTokenVersion(1);case "impersonate"->UserContext.get().setTokenType(TokenType.ADMIN_IMPERSONATE);case "platform"->UserContext.get().setTokenType(TokenType.PLATFORM);case "humanOwner"->refund.setActorId(3L);}assertThrows(BizException.class,()->service.getSystemPlan(no));assertThrows(BizException.class,()->service.recoverSystemPlan(no,1));verifyNoInteractions(gateway);}
    @Test void ordinaryOwnerIsolationStillApplies(){assertThrows(BizException.class,()->service.getPlan(no));refund.setActorType("admin");refund.setActorId(99L);assertThrows(BizException.class,()->service.getPlan(no));refund.setActorId(3L);refund.setRequestSnapshot("{}");assertEquals(no,service.getPlan(no).refundNo());assertThrows(BizException.class,()->service.getSystemPlan(no));}
    @Test void creationHasSystemEvidenceAndIsIdempotent() throws Exception {when(refunds.findByRefundNo(no)).thenReturn(null);when(refunds.insert(any(RefundOrder.class))).thenAnswer(i->{refund=i.getArgument(0);when(refunds.findByRefundNo(no)).thenAnswer(j->refund);return 1;});assertEquals(no,tx.execute(s->service.createLatePaymentRefund(order,payment)));assertEquals(no,tx.execute(s->service.createLatePaymentRefund(order,payment)));assertNull(refund.getActorId());assertEquals("SYSTEM",refund.getActorType());assertEquals("LATE_PAYMENT",json.readTree(refund.getRequestSnapshot()).path("source").asText());verify(refunds,times(1)).insert(any(RefundOrder.class));verifyNoInteractions(gateway,dep(OrderPaymentMapper.class));}
    @Test void refreshNeverSendsEvenAfterConfirmedMissing() throws Exception {when(gateway.queryRefund(any(),any(),any(),any())).thenThrow(missing());assertEquals(no,service.refreshSystemPlan(no).get("refundNo"));verify(gateway,never()).refund(any(),any(),any(),any());verify(refunds).recordChannelProblem(eq(no),contains("RESOURCE_NOT_EXISTS"));}
    @Test void recoverClaimsBeforeFirstSendAndApplySuccessIsStillPending(){var view=service.recoverSystemPlan(no,1);assertEquals(0,view.get("status"));assertEquals("PROCESSING",view.get("channelStatus"));verify(refunds).claimInitialSend(no);verify(gateway,never()).queryRefund(any(),any(),any(),any());verify(refunds,never()).markSucceeded(any(),any(),any(),any());}
    @Test void unknownQueriesFirstAndOnlyConfirmedMissingResendsSameNumber() throws Exception {refund.setChannelStatus("SEND_UNKNOWN");when(gateway.queryRefund(any(),any(),any(),any())).thenThrow(missing());service.recoverSystemPlan(no,1);var sequence=inOrder(gateway);sequence.verify(gateway).queryRefund(any(),any(),any(),eq(no));sequence.verify(gateway).refund(any(),any(),any(),argThat(r->no.equals(r.outRefundNo())&&r.refund()==103L));}
    @Test void processingQueryDoesNotResend(){refund.setChannelStatus("SEND_UNKNOWN");service.recoverSystemPlan(no,1);verify(gateway).queryRefund(any(),any(),any(),eq(no));verify(gateway,never()).refund(any(),any(),any(),any());}
    @ParameterizedTest @ValueSource(strings={"version","failed","closed","prepared","conflict"}) void recoveryCannotReopenOrReplacePlan(String variant){int version=1;switch(variant){case "version"->version=2;case "failed"->{refund.setStatus(2);refund.setExecutionPhase("FAILED");}case "closed"->refund.setChannelStatus("CLOSED");case "prepared"->refund.setExecutionPhase("PREPARED");case "conflict"->refund.setFailReason("CHANNEL_CONFLICT: changed");}int requested=version;assertThrows(BizException.class,()->service.recoverSystemPlan(no,requested));verifyNoInteractions(gateway);verify(refunds,never()).insert(any(RefundOrder.class));}
    @ParameterizedTest @ValueSource(strings={"processing","missing","error"}) void revocationDuringQueryPreventsResendAndManualPersistence(String variant) throws Exception {refund.setChannelStatus("SEND_UNKNOWN");var missing=missing();when(gateway.queryRefund(any(),any(),any(),any())).thenAnswer(i->{account.setTokenVersion(1);if(variant.equals("missing"))throw missing;if(variant.equals("error"))throw new WxPayGateway.WxPayException("NETWORK_ERROR","unknown");return observation("PROCESSING",RefundChannelResult.Source.QUERY);});assertThrows(BizException.class,()->service.recoverSystemPlan(no,1));verify(gateway,never()).refund(any(),any(),any(),any());verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());verify(refunds,never()).recordChannelProblem(any(),any());}
    @Test void revocationAfterSendDoesNotLoseSystemCallbackCompletion(){doAnswer(i->{assertOutside();account.setTokenVersion(1);return observation("PROCESSING",RefundChannelResult.Source.APPLY);}).when(gateway).refund(any(),any(),any(),any());assertThrows(BizException.class,()->service.recoverSystemPlan(no,1));verify(refunds,never()).recordObservation(any(),any(),any(),any(),any());UserContext.clear();assertEquals(NotifyGateway.P_DONE,tx.execute(s->service.observeChannel(no,observation("SUCCESS",RefundChannelResult.Source.NOTIFY))).processStatus());assertEquals(1,refund.getStatus());}
    @Test void jobResumesOriginalObligationAfterManualRevocation(){refund.setChannelStatus("SEND_UNKNOWN");UserContext.clear();when(gateway.queryRefund(any(),any(),any(),any())).thenReturn(observation("SUCCESS",RefundChannelResult.Source.QUERY));when(refunds.stuckUpperId(any())).thenReturn(8L);when(refunds.findStuckPage(any(),anyLong(),anyLong())).thenReturn(List.of(refund));service.retryStuck(successTime);assertEquals(1,refund.getStatus());verify(gateway,never()).refund(any(),any(),any(),any());}
    @Test void confirmedSuccessOnlyCompletesReceiptOnceWithoutReversingCancelledAssets(){when(gateway.queryRefund(any(),any(),any(),any())).thenReturn(observation("SUCCESS",RefundChannelResult.Source.QUERY));service.refreshSystemPlan(no);tx.execute(s->service.observeChannel(no,observation("SUCCESS",RefundChannelResult.Source.NOTIFY)));assertEquals(4,order.getStatus());assertEquals("COMPLETED",refund.getExecutionPhase());assertEquals(successTime,refund.getRefundedAt());assertEquals("NOT_REQUIRED",refund.getPointRecoveryState());assertEquals(0L,refund.getPointEarnDue());verify(refunds,times(1)).markSucceeded(eq(no),isNull(),eq(successTime),isNull());verifyNoInteractions(dep(OrderPaymentMapper.class),dep(StoredAccountMapper.class),dep(PointFlowMapper.class));verify(dep(DiningSessionMapper.class),never()).addTotal(anyLong(),anyLong());verify(dep(OrderMapper.class),never()).updateById(any(Order.class));}
    @Test void noOuterTransactionMayCrossGateway(){assertThrows(IllegalStateException.class,()->tx.execute(s->service.recoverSystemPlan(no,1)));assertThrows(IllegalStateException.class,()->tx.execute(s->service.refreshSystemPlan(no)));verifyNoInteractions(gateway);}
    @ParameterizedTest @ValueSource(strings={"{}","{\"planVersion\":0}","{\"planVersion\":1.0}","{\"planVersion\":\"1\"}","{\"planVersion\":2147483648}","{\"planVersion\":1,\"amount\":103}","{\"planVersion\":1,\"actorType\":\"SYSTEM\"}","[]"}) void recoverRejectsOverrideAndInvalidVersionBodies(String body) throws Exception {var controller=new AdminRefundController(service);assertThrows(BizException.class,()->controller.systemRecover(no,json.readTree(body),Map.of()));verifyNoInteractions(gateway);}
    @Test void controllerQueryAndRefreshBodyCannotOverrideOriginal() throws Exception {var controller=new AdminRefundController(service);assertThrows(BizException.class,()->controller.systemRefresh(no,json.readTree("{\"amount\":1}"),Map.of()));assertThrows(BizException.class,()->controller.systemGet(no,Map.of("tenant","2")));assertThrows(BizException.class,()->controller.systemRecover(no,json.readTree("{\"planVersion\":1}"),Map.of("shopId","7")));controller.systemRefresh(no,json.readTree("{}"),Map.of());verify(gateway,times(1)).queryRefund(any(),any(),any(),eq(no));}
    @Test void jobCompletesDuringManualSendWithoutSecondCompletionOrStaleApplyConflict(){
        when(gateway.queryRefund(any(),any(),any(),any())).thenReturn(observation("SUCCESS",RefundChannelResult.Source.QUERY));
        when(refunds.stuckUpperId(any())).thenReturn(8L);when(refunds.findStuckPage(any(),anyLong(),anyLong())).thenReturn(List.of(refund));
        doAnswer(i->{assertOutside();var user=UserContext.get();UserContext.clear();try{service.retryStuck(successTime);}finally{UserContext.set(user);}return observation("PROCESSING",RefundChannelResult.Source.APPLY);}).when(gateway).refund(any(),any(),any(),any());
        assertEquals(1,service.recoverSystemPlan(no,1).get("status"));
        verify(gateway,times(1)).refund(any(),any(),any(),argThat(r->no.equals(r.outRefundNo())));
        verify(refunds,times(1)).markSucceeded(eq(no),isNull(),any(),isNull());
        verify(refunds,never()).recordChannelProblem(any(),any());assertNull(refund.getActorId());
    }
    @Test void auditFailureStopsBeforeClaimAndGateway(){when(dep(AdminOperationLogMapper.class).insert(any(AdminOperationLog.class))).thenReturn(0);assertThrows(BizException.class,()->service.recoverSystemPlan(no,1));verify(refunds,never()).claimInitialSend(any());verifyNoInteractions(gateway);}
    @Test void httpDispatchPreservesOriginalRouteAndStrictBody() throws Exception {
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new AdminRefundController(service))
                .setControllerAdvice(new com.dining.saas.common.GlobalExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/admin/refund/system/"+no))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.origin").value("SYSTEM_LATE_PAYMENT"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/refund/system/"+no+"/recover")
                .contentType("application/json").content("{\"planVersion\":1,\"amount\":1}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(com.dining.saas.common.ResultCode.PARAM_ERROR.getCode()));
        verifyNoInteractions(gateway);
    }

    private org.springframework.test.web.servlet.MockMvc authenticatedMvc(int merchantStatus) throws Exception {
        var jwt=new JwtUtil();org.springframework.test.util.ReflectionTestUtils.setField(jwt,"secret","opt04-private-test-signing-material-at-least-32-bytes");jwt.init();deps.put(JwtUtil.class,jwt);
        when(dep(AdminUserMapper.class).selectById(3L)).thenReturn(account);
        var merchant=new com.dining.saas.module.merchant.entity.Merchant();merchant.setId(2L);merchant.setStatus(merchantStatus);
        when(dep(com.dining.saas.module.merchant.mapper.MerchantMapper.class).selectById(2L)).thenReturn(merchant);
        var ctor=AuthInterceptor.class.getConstructors()[0];var auth=(AuthInterceptor)ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray());
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new AdminRefundController(service))
                .addInterceptors(auth).setControllerAdvice(new com.dining.saas.common.GlobalExceptionHandler()).build();
    }
    private String accessToken(TokenType type){return "Bearer "+dep(JwtUtil.class).generate(3L,type,2L,false,Set.of("order:refund"),false,10,0);}
    @ParameterizedTest @ValueSource(ints={1,3}) void realJwtInterceptorLetsSetStaffReachOnlyMappedMethods(int merchantStatus) throws Exception {
        account.setScopeMode("SET");var mvc=authenticatedMvc(merchantStatus);String token=accessToken(TokenType.ADMIN);
        for(String suffix:List.of("","/refresh","/recover")){
            var request=suffix.isEmpty()?org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/admin/refund/system/"+no)
                    :org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/refund/system/"+no+suffix).contentType("application/json").content(suffix.equals("/recover")?"{\"planVersion\":1}":"{}");
            mvc.perform(request.header("Authorization",token)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(0))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.origin").value("SYSTEM_LATE_PAYMENT"));
        }
        clearInvocations(gateway);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/refund/system/"+no).header("Authorization",token))
                .andExpect(result->assertInstanceOf(org.springframework.web.HttpRequestMethodNotSupportedException.class,result.getResolvedException()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/admin/refund/system/"+no+"/recover").header("Authorization",token))
                .andExpect(result->assertInstanceOf(org.springframework.web.HttpRequestMethodNotSupportedException.class,result.getResolvedException()));
        verifyNoInteractions(gateway);
        var actor=new CurrentUser();actor.setTokenType(TokenType.ADMIN);actor.setShopScope(new ShopScope(ShopScope.Mode.SET,Set.of(7L),0));
        for(String suffix:List.of("/confirm","/start","/cancel","/recover/all","/force-success"))
            assertThrows(BizException.class,()->ScopedAdminRoutes.requireCovered(actor,"/admin/refund/system/"+no+suffix));
    }
    @ParameterizedTest @ValueSource(strings={"crossShop","permission","revoked","impersonate","platform","onboarding","disabled"}) void realInterceptorAndServiceRejectInvalidSystemCall(String variant) throws Exception {
        account.setScopeMode("SET");int merchantStatus=variant.equals("onboarding")?2:variant.equals("disabled")?0:1;var mvc=authenticatedMvc(merchantStatus);
        TokenType type=variant.equals("impersonate")?TokenType.ADMIN_IMPERSONATE:variant.equals("platform")?TokenType.PLATFORM:TokenType.ADMIN;
        String token=accessToken(type);if(variant.equals("revoked"))account.setTokenVersion(1);
        if(variant.equals("crossShop"))order.setShopId(99L);
        if(variant.equals("permission"))when(permissions.loadPermissionCodes(anyLong(),anyLong(),anyBoolean(),anyBoolean())).thenReturn(Set.of("exception:handle"));
        var result=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/refund/system/"+no+"/recover")
                .header("Authorization",token).contentType("application/json").content("{\"planVersion\":1}")).andReturn();
        assertNotEquals(0,json.readTree(result.getResponse().getContentAsString()).path("code").asInt());verifyNoInteractions(gateway);
    }

    @Test void cancelledMixedAssetOrderCompensatesOnlyLateWechatAndLeavesReleasedAssetsUntouched(){
        order.setStoredPrincipalAmount(200L);order.setStoredGiftAmount(11L);order.setPointAmount(100L);order.setOriginAmount(414L);order.setPayAmount(414L);order.setMemberId(12L);order.setCouponNo("COUPON-ALREADY-RELEASED");
        assertEquals(no,tx.execute(s->service.createLatePaymentRefund(order,payment)));
        when(gateway.queryRefund(any(),any(),any(),any())).thenReturn(observation("SUCCESS",RefundChannelResult.Source.QUERY));
        var result=service.refreshSystemPlan(no);assertEquals(103L,result.get("refundAmount"));assertEquals(103L,result.get("wxpayAmount"));assertEquals(4,order.getStatus());
        assertEquals(200L,order.getStoredPrincipalAmount());assertEquals(100L,order.getPointAmount());assertEquals("COUPON-ALREADY-RELEASED",order.getCouponNo());
        verifyNoInteractions(dep(OrderPaymentMapper.class),dep(StoredAccountMapper.class),dep(StoredFlowMapper.class),dep(PointFlowMapper.class),
                dep(com.dining.saas.module.member.service.PointService.class),dep(com.dining.saas.module.member.service.GrowthService.class),
                dep(com.dining.saas.module.marketing.service.CouponService.class),dep(SkuStockOccupationService.class));
        verify(dep(DiningSessionMapper.class),never()).addTotal(anyLong(),anyLong());verify(dep(OrderMapper.class),never()).updateById(any(Order.class));
    }

}
