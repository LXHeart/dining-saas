package com.dining.saas.module.order.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.*;
import com.dining.saas.idempotent.entity.*;
import com.dining.saas.idempotent.mapper.*;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Actual production controller/service/Aspect + JDBC transaction/unique fence in isolated H2.
 * Mapper adapters below expose only receipt and business-effect rows, not the production MySQL schema.
 */
class OrderQuoteAtomicTest {
    OrderQuoteDirectedTest f;
    JdbcTemplate jdbc;
    IdempotentAspect aspect;
    ObjectMapper mapper;
    MiniOrderController controller;
    OrderService.CreateRequest request;
    Idempotent idem;
    AtomicLong ids;
    boolean failCommitInsert;
    @BeforeEach void setup() throws Exception {
        f=new OrderQuoteDirectedTest();f.setup();f.member();
        request=f.signed(f.req(40,false,null,null));
        OrderQuoteCompatibilityTest.CONTEXT.run(c->mapper=c.getBean(ObjectMapper.class));
        JdbcDataSource ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:quote_"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
        jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE receipt_placeholder (id BIGINT PRIMARY KEY, k VARCHAR(300) UNIQUE, tenant BIGINT, hash VARCHAR(64), result CLOB, created TIMESTAMP)");
        jdbc.execute("CREATE TABLE receipt_commit (id BIGINT PRIMARY KEY, k VARCHAR(300) UNIQUE, tenant BIGINT, hash VARCHAR(64), result CLOB, biz VARCHAR(80))");
        jdbc.execute("CREATE TABLE business_effect (kind VARCHAR(20), amount BIGINT)");
        var records=mock(IdempotentRecordMapper.class);var commits=mock(IdempotentCommitMapper.class);
        when(records.insert(any(IdempotentRecord.class))).thenAnswer(a->{IdempotentRecord r=a.getArgument(0);
            return jdbc.update("INSERT INTO receipt_placeholder VALUES(?,?,?,?,?,?)",r.getId(),r.getIdempotentKey(),r.getMerchantId(),r.getRequestHash(),r.getResultJson(),LocalDateTime.now().minusSeconds(120));});
        when(records.selectByKeyRaw(anyString())).thenAnswer(a->jdbc.query("SELECT * FROM receipt_placeholder WHERE k=?",(rs,n)->{
            var r=new IdempotentRecord();r.setId(rs.getLong("id"));r.setMerchantId(rs.getLong("tenant"));r.setIdempotentKey(rs.getString("k"));r.setRequestHash(rs.getString("hash"));r.setResultJson(rs.getString("result"));r.setCreatedAt(rs.getTimestamp("created").toLocalDateTime());return r;
        },a.<String>getArgument(0)).stream().findFirst().orElse(null));
        when(records.deleteById(any(java.io.Serializable.class))).thenAnswer(a->jdbc.update("DELETE FROM receipt_placeholder WHERE id=?",a.<Long>getArgument(0)));
        when(records.updateById(any(IdempotentRecord.class))).thenAnswer(a->{IdempotentRecord r=a.getArgument(0);return jdbc.update("UPDATE receipt_placeholder SET result=? WHERE id=?",r.getResultJson(),r.getId());});
        when(commits.insert(any(IdempotentCommit.class))).thenAnswer(a->{
            if(failCommitInsert)throw new IllegalStateException("injected persistence failure");
            IdempotentCommit c=a.getArgument(0);return jdbc.update("INSERT INTO receipt_commit VALUES(?,?,?,?,?,?)",c.getId(),c.getIdempotentKey(),c.getMerchantId(),c.getRequestHash(),c.getResultJson(),c.getBizType());});
        when(commits.selectByKeyRaw(anyString())).thenAnswer(a->jdbc.query("SELECT * FROM receipt_commit WHERE k=?",(rs,n)->{
            var c=new IdempotentCommit();c.setId(rs.getLong("id"));c.setMerchantId(rs.getLong("tenant"));c.setIdempotentKey(rs.getString("k"));c.setRequestHash(rs.getString("hash"));c.setResultJson(rs.getString("result"));c.setBizType(rs.getString("biz"));return c;
        },a.<String>getArgument(0)).stream().findFirst().orElse(null));
        IdGenerator generator=mock(IdGenerator.class);ids=new AtomicLong(5000);when(generator.nextId()).thenAnswer(a->ids.incrementAndGet());
        var replay=mock(AdminReplayAuthorization.class);when(replay.authorizedResult(anyString(),anyString())).thenAnswer(a->a.getArgument(1));
        aspect=new IdempotentAspect(records,commits,generator,mapper,new DataSourceTransactionManager(ds),replay);
        controller=new MiniOrderController(f.service,null);
        idem=MiniOrderController.class.getMethod("create",OrderService.CreateRequest.class).getAnnotation(Idempotent.class);
        when(f.dep(OrderMapper.class).insert(any(Order.class))).thenAnswer(a->{Order o=a.getArgument(0);return jdbc.update("INSERT INTO business_effect VALUES('ORDER',?)",o.getPayAmount());});
        doAnswer(a->{jdbc.update("INSERT INTO business_effect VALUES('POINT',?)",a.<Long>getArgument(2));return null;})
                .when(f.dep(PointService.class)).useForOrder(anyLong(),anyString(),anyLong());
    }
    @AfterEach void clear(){jdbc.execute("DROP ALL OBJECTS");f.clear();RequestContextHolder.resetRequestAttributes();}
    void bind(String header) {
        UserContext.set(f.actor);TenantContext.setTenantId(1L);var http=new MockHttpServletRequest();
        if(header!=null)http.addHeader("Idempotency-Key",header);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
    }
    Object call(OrderService.CreateRequest req,String header) throws Throwable {
        return call(req,header,null,null);
    }
    Object call(OrderService.CreateRequest req,String header,CountDownLatch afterProceed,CountDownLatch resume) throws Throwable {
        bind(header);var p=OrderQuoteCompatibilityTest.point(req);
        when(p.proceed()).thenAnswer(a->{Object result=controller.create(req);
            if(afterProceed!=null){afterProceed.countDown();assertTrue(resume.await(5,TimeUnit.SECONDS));}return result;});
        try{return aspect.around(p,idem);}finally{UserContext.clear();TenantContext.clear();RequestContextHolder.resetRequestAttributes();}
    }
    int count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class);}
    void assertRejected(Object value){Result<?> r=assertInstanceOf(Result.class,value);assertEquals(3014,r.getCode());assertEquals("ORDER_QUOTE_REJECTED",mapper.valueToTree(r.getData()).path("kind").asText());}
    void assertAccepted(Object value){assertEquals(0,assertInstanceOf(Result.class,value).getCode());}
    @Test void rejectionCommitsBeforeReturnReplaysAfterPriceRestoredAndServiceUnavailable() throws Throwable {
        f.dish.setVipPrice(900L);Object original=call(request,f.key);assertRejected(original);assertEquals(1,count("receipt_commit"));assertEquals(0,count("business_effect"));
        f.dish.setVipPrice(800L);
        ReflectionTestUtils.setField(f.service,"quoteProof",new OrderQuoteProof("",f.dep(com.dining.saas.module.order.mapper.MemberMapper.class),f.dep(com.dining.saas.module.mini.service.MiniAppIdResolver.class)));
        var replay=call(request,f.key);assertEquals(mapper.valueToTree(original),mapper.valueToTree(replay));
        assertEquals(1,count("receipt_commit"));assertEquals(0,count("business_effect"));
    }
    @Test void realAcceptedServiceReceiptReplaysDespiteChangedPriceMemberAndMissingKeyConfig() throws Throwable {
        Object first=call(request,f.key);assertAccepted(first);assertEquals(2,count("business_effect"));
        f.dish.setVipPrice(999L);f.actor.setMemberId(null);
        ReflectionTestUtils.setField(f.service,"quoteProof",new OrderQuoteProof("",f.dep(com.dining.saas.module.order.mapper.MemberMapper.class),f.dep(com.dining.saas.module.mini.service.MiniAppIdResolver.class)));
        assertEquals(mapper.writeValueAsString(first),mapper.writeValueAsString(call(request,f.key)));assertEquals(1,count("receipt_commit"));assertEquals(2,count("business_effect"));
    }
    @Test void oldSuccessWithNoProofOrHeaderReplaysUsingOriginalDtoDigest() throws Throwable {
        var legacy=f.req(0,false,null,null);bind(null);
        var p=OrderQuoteCompatibilityTest.point(legacy);
        String k=ReflectionTestUtils.invokeMethod(aspect,"buildKey",p,idem,1L);
        var old=new OrderQuoteCompatibilityTest.LegacyRequest(legacy.sessionNo(),legacy.shopId(),legacy.tableId(),legacy.sessionId(),legacy.memberId(),legacy.items(),legacy.usePoint(),legacy.useStored(),legacy.couponNo(),legacy.remark());
        String hash=OrderQuoteCompatibilityTest.hash(mapper,old);
        Order order=new Order();order.setOrderNo("LEGACY-ORDER");order.setPayAmount(777L);var response=Result.ok(order);
        jdbc.update("INSERT INTO receipt_commit VALUES(?,?,?,?,?,?)",1L,k,1L,hash,mapper.writeValueAsString(response),"mini:order:create");
        ReflectionTestUtils.setField(f.service,"quoteProof",new OrderQuoteProof("",null,null));
        assertEquals(mapper.writeValueAsString(response),mapper.writeValueAsString(call(legacy,null)));assertEquals(0,count("business_effect"));
    }
    @Test void oldUncommittedDtoGetsRequiredReceiptAndCannotBeAmendedUnderSameKey() throws Throwable {
        var old=f.req(0,false,null,null);assertRejected(call(old,f.key));assertEquals(1,count("receipt_commit"));
        assertThrows(BizException.class,()->call(request,f.key));assertEquals(0,count("business_effect"));
        assertRejected(call(old,f.key));
    }
    @Test void ordinaryErrorsAndCommitPersistenceFailureNeverReturnTerminalOrKeepAssets() throws Throwable {
        var bad=new OrderService.CreateRequest(request.sessionNo(),null,null,null,201L,request.items(),40,false,null,"少辣","bad");
        assertThrows(BizException.class,()->call(bad,"bad-key"));assertEquals(0,count("receipt_commit"));assertEquals(0,count("business_effect"));
        failCommitInsert=true;assertThrows(IllegalStateException.class,()->call(request,f.key));
        assertEquals(0,count("receipt_commit"));assertEquals(0,count("business_effect"));
        f.dish.setVipPrice(900L);assertThrows(IllegalStateException.class,()->call(request,f.key));assertEquals(0,count("receipt_commit"));
    }
    @Test void serializationFailureRollsBackAcceptedWritesAndDoesNotReturnRejectedEnvelope() throws Exception {
        ObjectMapper failing=spy(mapper);
        doThrow(new com.fasterxml.jackson.core.JsonProcessingException("injected serialization failure") {})
                .when(failing).writeValueAsString(any(Result.class));
        ReflectionTestUtils.setField(aspect,"objectMapper",failing);
        assertEquals(ResultCode.SYSTEM_ERROR.getCode(),assertThrows(BizException.class,()->call(request,f.key)).getCode());
        assertEquals(0,count("receipt_commit"));assertEquals(0,count("business_effect"));
        f.dish.setVipPrice(900L);
        assertEquals(ResultCode.SYSTEM_ERROR.getCode(),assertThrows(BizException.class,()->call(request,f.key)).getCode());
        assertEquals(0,count("receipt_commit"));assertEquals(0,count("business_effect"));
    }
    @Test void beforeCommitFailureAndBrokenReplayStayUnknown() throws Throwable {
        bind(f.key);var p=OrderQuoteCompatibilityTest.point(request);
        when(p.proceed()).thenAnswer(a->{var result=controller.create(request);
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void beforeCommit(boolean readOnly){throw new IllegalStateException("injected beforeCommit failure");}
                });return result;});
        assertThrows(IllegalStateException.class,()->aspect.around(p,idem));
        assertEquals(0,count("receipt_commit"));assertEquals(0,count("business_effect"));
        call(request,f.key);int effects=count("business_effect");
        jdbc.update("UPDATE receipt_commit SET result='not-json'");
        assertEquals(ResultCode.SYSTEM_ERROR.getCode(),assertThrows(BizException.class,()->call(request,f.key)).getCode());
        assertEquals(effects,count("business_effect"));assertEquals(1,count("receipt_commit"));
    }

    @Test void rejectionWinsLeaseRaceAndLateAcceptedOrderAndPointWritesRollback() throws Exception {
        CountDownLatch acceptedWriting=new CountDownLatch(1),resume=new CountDownLatch(1);
        when(f.dep(OrderMapper.class).insert(any(Order.class))).thenAnswer(a->{Order o=a.getArgument(0);
            int n=jdbc.update("INSERT INTO business_effect VALUES('ORDER',?)",o.getPayAmount());acceptedWriting.countDown();assertTrue(resume.await(5,TimeUnit.SECONDS));return n;});
        ExecutorService executor=Executors.newSingleThreadExecutor();
        try{
            Future<Object> first=executor.submit(()->uncheckedCall(request,f.key,null,null));assertTrue(acceptedWriting.await(5,TimeUnit.SECONDS));
            f.dish.setVipPrice(900L);Object second=uncheckedCall(request,f.key,null,null);assertRejected(second);
            resume.countDown();assertRejected(first.get(5,TimeUnit.SECONDS));assertEquals(1,count("receipt_commit"));assertEquals(0,count("business_effect"));
        }finally{resume.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void successWinsLeaseRaceAndLateRejectionReplaysOriginalOrder() throws Exception {
        CountDownLatch rejected=new CountDownLatch(1),resume=new CountDownLatch(1);f.dish.setVipPrice(900L);
        ExecutorService executor=Executors.newSingleThreadExecutor();
        try{
            Future<Object> first=executor.submit(()->uncheckedCall(request,f.key,rejected,resume));assertTrue(rejected.await(5,TimeUnit.SECONDS));
            f.dish.setVipPrice(800L);Object second=uncheckedCall(request,f.key,null,null);assertAccepted(second);
            resume.countDown();assertAccepted(first.get(5,TimeUnit.SECONDS));assertEquals(1,count("receipt_commit"));assertEquals(2,count("business_effect"));
        }finally{resume.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS));}
    }
    Object uncheckedCall(OrderService.CreateRequest req,String key,CountDownLatch after,CountDownLatch resume) {
        try{return call(req,key,after,resume);}catch(Throwable e){throw new RuntimeException(e);}
    }
}
