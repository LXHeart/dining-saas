package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.security.UserContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** R2 engineering adapters: real production loader/TLS/SQL; no local issuer or synthetic permit. */
final class OpeningR2ProductionSupport {
    static void tls(DynamicPropertyRegistry properties){
        properties.add("spring.datasource.url",OpeningProductionTestSupport::jdbcUrl);
        OpeningProductionTestSupport.tlsProperties().forEach((k,v)->properties.add(com.dining.saas.config.ProductionDatabaseTls.PREFIX+k,()->v));
    }
    static AnnotationConfigApplicationContext install(JdbcTemplate jdbc,OpeningCoverageEntryGate gate){
        var env=new org.springframework.mock.env.MockEnvironment();env.setActiveProfiles("prod");
        OpeningProductionTestSupport.springProperties().forEach((k,v)->env.setProperty(k,String.valueOf(v)));
        env.setProperty("dining.mini.gateway","http");env.setProperty("dining.pay.gateway","http");
        env.setProperty("dining.qrcode.gateway","http");env.setProperty("dining.qrcode.material-page","pages/table/index");
        env.setProperty("dining.jwt.secret",UUID.randomUUID()+"engineering-test-only");
        env.setProperty("dining.pay.master-key",Base64.getEncoder().encodeToString(new byte[32]));
        env.setProperty("dining.pay.public-base-url","http://127.0.0.1:19667");
        var context=new AnnotationConfigApplicationContext();context.setEnvironment(env);
        context.registerBean(JdbcTemplate.class,()->jdbc);context.registerBean(OpeningCoverageEntryGate.class,()->gate);
        context.register(com.dining.saas.config.ProdConfigGuard.class);
        var definition=new org.springframework.beans.factory.support.RootBeanDefinition();definition.setBeanClassName("com.dining.saas.module.merchant.service.OpeningProductionLoader");
        definition.setAutowireMode(org.springframework.beans.factory.support.AbstractBeanDefinition.AUTOWIRE_CONSTRUCTOR);
        context.registerBeanDefinition("engineeringRealProductionLoader",definition);context.refresh();return context;
    }
}

@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OpeningR2TrackedCreationImpactTest extends OpeningTrackedShopCreationEntryTest {
    AnnotationConfigApplicationContext production;
    @DynamicPropertySource static void tls(DynamicPropertyRegistry p){OpeningR2ProductionSupport.tls(p);}
    @BeforeEach @Override void attachLegacy(){production=OpeningR2ProductionSupport.install(jdbc,creationGate);}
    @AfterEach void closeProduction(){if(production!=null)production.close();}
}

@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OpeningR2TrackedMaintenanceImpactTest extends OpeningTrackedMaintenanceEntryTest {
    AnnotationConfigApplicationContext production;
    @DynamicPropertySource static void tls(DynamicPropertyRegistry p){OpeningR2ProductionSupport.tls(p);}
    @BeforeEach @Override void attachMaintenance(){production=OpeningR2ProductionSupport.install(jdbc,creationGate);}
    @AfterEach void closeProduction(){if(production!=null)production.close();}
}

@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
abstract class OpeningR2ResourceImpactCases extends OpeningWriterW1aFixture {
    AnnotationConfigApplicationContext production;
    @Override boolean useSyntheticCreationLaunch(){return false;}
    abstract boolean tracked();
    @DynamicPropertySource static void tls(DynamicPropertyRegistry p){OpeningR2ProductionSupport.tls(p);}
    @BeforeEach void installProduction(){production=OpeningR2ProductionSupport.install(jdbc,creationGate);assertEquals(tracked(),ReflectionTestUtils.getField(writer,"enabled"));}
    @AfterEach void closeProduction(){if(production!=null)production.close();}
    @ParameterizedTest @ValueSource(strings={"CREATE","CALENDAR"})
    void originalSuccessfulRequestRecoversPostAndGetWithoutNewWrites(String operation){
        var input=body(operation,"r2-recover");var first=ok(send(operation,input));
        jdbc.update("UPDATE shop SET resource_version=999 WHERE id=?",S);
        jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        var before=snapshot();SQL.clear();tracing=true;
        var repeated=ok(send(operation,input));
        var get=ok(call(HttpMethod.GET,operation.equals("CALENDAR")?"/admin/shop/"+S+"/calendar/requests/r2-recover":"/admin/shop/requests/CREATE/r2-recover",null));
        tracing=false;
        assertTrue(repeated.path("replayed").asBoolean());assertEquals(first.path("completedAt"),repeated.path("completedAt"));
        assertEquals("SUCCEEDED",get.path("state").asText());assertEquals(before,snapshot());
        assertTrue(SQL.stream().noneMatch(OpeningLegacyMaintenanceEntryCases::historyForbidden),SQL.toString());
    }
    @Test void expiredArchivedShopCalendarMaintenancePreservesLifecycle(){
        FixtureShopOpening.archive(jdbc,M,S,M+80);jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        var before=jdbc.queryForMap("SELECT archived_at,business_status,opened_at,opened_source,opened_reference FROM shop WHERE id=?",S);
        SQL.clear();tracing=true;ok(send("CALENDAR",body("CALENDAR","r2-maintenance")));tracing=false;
        assertEquals(tracked()?Map.of("CALENDAR",1L):Map.of(),revisions(S));
        assertEquals(before,jdbc.queryForMap("SELECT archived_at,business_status,opened_at,opened_source,opened_reference FROM shop WHERE id=?",S));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar_request WHERE merchant_id=?",Integer.class,M));
        if(!tracked())assertTrue(SQL.stream().noneMatch(q->q.contains("opening_source")||q.contains("opening_coverage")||q.contains("information_schema")),SQL.toString());
    }
}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningR2TrackedResourceImpactTest extends OpeningR2ResourceImpactCases {boolean tracked(){return true;}}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningR2LegacyResourceImpactTest extends OpeningR2ResourceImpactCases {boolean tracked(){return false;}}

/** Inherits the reviewed original boundary assertions; selectors choose only applicable methods. */
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
abstract class OpeningR2TableImpactCases extends OpeningLegacyTableEntryBoundaryTest {
    AnnotationConfigApplicationContext production;
    @Override boolean installTableLaunch(){return false;}
    abstract boolean tracked();
    @DynamicPropertySource static void tls(DynamicPropertyRegistry p){OpeningR2ProductionSupport.tls(p);}
    @BeforeEach void installProduction(){production=OpeningR2ProductionSupport.install(jdbc,tableGate);assertEquals(tracked(),writer.enabled());}
    @AfterEach void closeProduction(){if(production!=null)production.close();}
    void modeEffect(){if(tracked())source(1);else assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));}
    @ParameterizedTest @ValueSource(strings={"DELETE","RESET"})
    void remainingRealTableEntriesCommit(String operation){
        String token=jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D);
        var result=ok(send(operation));
        if(operation.equals("DELETE"))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE id=?",Integer.class,D));
        else {assertNotEquals(token,result.path("qrToken").asText());assertEquals(result.path("qrToken").asText(),jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));}
        modeEffect();
    }
    @ParameterizedTest @ValueSource(strings={"CROSS_UPDATE","CROSS_DELETE","CROSS_RESET","BROKEN_UPDATE","BROKEN_DELETE","BROKEN_RESET"})
    void oldAreaCanBeRepairedRemovedOrReset(String branch){
        boolean cross=branch.startsWith("CROSS");String operation=branch.substring(branch.indexOf('_')+1);
        if(cross)jdbc.update("UPDATE table_area SET shop_id=? WHERE id=?",T,AREA);
        else jdbc.update("UPDATE dining_table SET area_id=? WHERE id=?",M+999,D);
        String token=jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D);
        if(operation.equals("UPDATE")){
            jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'repair',0,1)",AREA+1,M,S);
            ok(call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1)));
            assertEquals(AREA+1,jdbc.queryForObject("SELECT area_id FROM dining_table WHERE id=?",Long.class,D));
        } else {ok(send(operation));if(operation.equals("DELETE"))assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE id=?",Integer.class,D));else assertNotEquals(token,jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));}
        modeEffect();
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE"})
    void newAreaAndInvalidSeatsRejectWithoutMutation(String operation){
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'other-shop',0,1)",AREA+1,M,T);
        var before=snapshot();var result=operation.equals("CREATE")?call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA+1,"tableNo","BAD-AREA","seats",6)):call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1));
        assertEquals(2003,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
        for(int seats:List.of(0,-1)){
            result=operation.equals("CREATE")?call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA,"tableNo","BAD-SEATS","seats",seats)):call(HttpMethod.PUT,"/admin/table/"+D,Map.of("seats",seats));
            assertEquals(1001,result.path("code").asInt(),result.toString());assertEquals(before,snapshot());
        }
    }
    @Test void resetAuditKeepsActorTargetEscapedTextAndNewToken()throws Exception{
        String number="A\\n\"\t01";jdbc.update("UPDATE dining_table SET table_no=? WHERE id=?",number,D);
        var result=ok(send("RESET"));assertEquals(number,result.path("tableNo").asText());
        var audit=jdbc.queryForMap("SELECT user_id,target_type,target_id,before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",M);
        assertEquals(A,((Number)audit.get("user_id")).longValue());assertEquals("dining_table",audit.get("target_type"));assertEquals(D,((Number)audit.get("target_id")).longValue());
        assertEquals(number,json.readTree((String)audit.get("before_json")).path("tableNo").asText());assertEquals(number,json.readTree((String)audit.get("after_json")).path("tableNo").asText());
        assertEquals("***",json.readTree((String)audit.get("after_json")).path("qrToken").asText());
        assertNotEquals("W1C-LOCAL-TOKEN",result.path("qrToken").asText());assertEquals(result.path("qrToken").asText(),jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));modeEffect();
    }
    @Test void resetLateAuditFailureRollsBackAndSameThreadRetries(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))throw new IllegalStateException("R2_TEST_AFTER_ACTUAL_AUDIT_SQL");};
        try{assertThrows(RuntimeException.class,()->tables.resetQrCode(D));}finally{OpeningWriterW1aTest.afterSql=null;}
        assertTrue(hit.get());assertEquals(before,snapshot());var result=tables.resetQrCode(D);
        assertEquals(result.qrToken(),jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,D));modeEffect();
    }
    @Test void swallowedNestedNullRemainsStickyAndOwnerRecovers(){swallowedInvalidEntryPoisonsOriginalOwner("nested");}
    @Test void initiallyMissingActualParentRejectsBeforeBusinessDml()throws Exception{
        FixtureActors.admin(jdbc,M,A);var positiveHit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(tableDml(q))positiveHit.set(true);};
        try{direct("UPDATE");}finally{OpeningWriterW1aTest.afterSql=null;}
        assertTrue(positiveHit.get(),"same entry must first execute actual business DML with valid production authority");
        assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE merchant_id=? AND id=?",Integer.class,M,D));modeEffect();
        assertEquals(1,jdbc.update("DELETE FROM shop WHERE merchant_id=? AND id=?",M,S),"remove only this fixture's actual parent before the observed call");
        assertEquals(S,jdbc.queryForObject("SELECT shop_id FROM dining_table WHERE merchant_id=? AND id=?",Long.class,M,D));
        var beforeConnection=new AtomicLong();var before=independentTenantState(beforeConnection);
        var parentHits=new AtomicInteger();var invocationConnection=new AtomicLong();var input=new DiningTable();input.setSeats(7);
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?")){
            parentHits.incrementAndGet();invocationConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
        }};
        BizException failure;
        try{failure=assertThrows(BizException.class,()->config.updateTable(D,input));}
        finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        var interval=List.copyOf(OpeningWriterW1aTest.SQL);var afterConnection=new AtomicLong();var after=independentTenantState(afterConnection);
        var proof=new LinkedHashMap<String,Object>();proof.put("mode",tracked()?"tracked":"legacy");proof.put("tenant",M);proof.put("table",D);proof.put("missingShop",S);
        proof.put("positiveBusinessDmlHit",positiveHit.get());proof.put("parentSelectHits",parentHits.get());proof.put("exceptionCode",failure.getCode());proof.put("exceptionMessage",failure.getMessage());
        proof.put("observedStatements",interval);proof.put("businessDmlCount",interval.stream().filter(OpeningTrackedTableEntryBoundaryCases::dml).count());
        proof.put("beforeIndependentConnection",beforeConnection.get());proof.put("invocationConnection",invocationConnection.get());proof.put("afterIndependentConnection",afterConnection.get());proof.put("wholeTenantUnchanged",before.equals(after));
        System.out.println("QA_PARENT_MISSING_REPRO "+json.writeValueAsString(proof));
        assertAll(()->assertTrue(parentHits.get()>0,"real parent SELECT must execute"),()->assertEquals(3000,failure.getCode()),()->assertEquals("门店不存在",failure.getMessage()),
                ()->assertTrue(interval.stream().noneMatch(OpeningTrackedTableEntryBoundaryCases::dml),interval.toString()),()->assertEquals(before,after),
                ()->assertNotEquals(invocationConnection.get(),beforeConnection.get()),()->assertNotEquals(invocationConnection.get(),afterConnection.get()),
                ()->assertNotEquals(beforeConnection.get(),afterConnection.get()));
    }
    private Map<String,String> independentTenantState(AtomicLong connectionId){
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        return new JdbcTemplate(OpeningProductionTestSupport.source()).execute((org.springframework.jdbc.core.ConnectionCallback<Map<String,String>>) connection->{
            var read=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            connectionId.set(read.queryForObject("SELECT CONNECTION_ID()",Long.class));var state=new TreeMap<String,String>();
            for(String table:read.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
                state.put(table,read.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(row->json.valueToTree(row).toString()).sorted().toList().toString());
            state.put("merchant",read.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return state;
        });
    }
    @Test void actualParentChangeRejectsBeforeBusinessDml(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table")&&hit.compareAndSet(false,true))jdbc.update("UPDATE dining_table SET shop_id=?,area_id=NULL WHERE id=?",T,D);};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{assertEquals(3013,assertThrows(BizException.class,()->direct("UPDATE")).getCode());}finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryCases::dml));assertEquals(before,snapshot());
        direct("UPDATE");assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
    }
    @Test @Override void identityChangeAtFirstPhysicalSqlCannotReachBusiness(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))UserContext.clear();};
        try{assertEquals(2001,assertThrows(BizException.class,()->direct("UPDATE")).getCode());}finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningTrackedTableEntryBoundaryCases::dml));assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);direct("UPDATE");assertEquals(6,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));
    }
    @Test void productionCloseAfterActualDmlRollsBackAndReleasesOwner()throws Exception{
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(tableDml(q)&&hit.compareAndSet(false,true))production.close();};
        try{var error=assertThrows(BizException.class,()->direct("UPDATE"));assertEquals(3013,error.getCode());}finally{OpeningWriterW1aTest.afterSql=null;}
        assertTrue(hit.get());assertEquals(before,snapshot());
        assertNull(((ThreadLocal<?>)ReflectionTestUtils.getField(writer,"owner")).get());
        assertFalse(TransactionSynchronizationManager.hasResource(ReflectionTestUtils.getField(writer,"key")));
        var owners=Class.forName("com.dining.saas.module.merchant.service.OpeningWriterOwners");
        assertNull(((ThreadLocal<?>)ReflectionTestUtils.getField(owners,"ACTIVE")).get());
        // Production authority cannot reinstall into the same gate. A later entry must reach closed capability,
        // not a leaked/nested owner, and no SQL/DML may occur after completion.
        var next=assertThrows(BizException.class,()->direct("UPDATE"));assertEquals(3013,next.getCode());assertEquals(before,snapshot());
    }
}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=true","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningR2TrackedTableImpactTest extends OpeningR2TableImpactCases {
    boolean tracked(){return true;}
    @ParameterizedTest @ValueSource(strings={"actor","target"})
    void trackedResetAuditTamperingRollsBackAndRetries(String corruption){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            if(corruption.equals("actor"))jdbc.update("UPDATE admin_operation_log SET user_id=? WHERE merchant_id=?",A+1,M);
            else jdbc.update("UPDATE admin_operation_log SET target_id=? WHERE merchant_id=?",D+1,M);
        }};
        try{assertEquals(3013,assertThrows(BizException.class,()->tables.resetQrCode(D)).getCode());}finally{OpeningWriterW1aTest.afterSql=null;}
        assertTrue(hit.get());assertEquals(before,snapshot());tables.resetQrCode(D);source(1);
    }
}
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false","dining.opening.check-material-enabled=false"})
class OpeningR2LegacyTableImpactTest extends OpeningR2TableImpactCases {
    boolean tracked(){return false;}
    @Test void legalOuterSameConnectionCommitAndWholeRollback(){
        legalOuterCommitUsesSameConnectionAndNoSource("UPDATE");var committed=snapshot();var hits=new AtomicInteger();var connection=new AtomicLong();
        OpeningWriterW1aTest.afterSql=q->{if(tableDml(q)){assertEquals(connection.get(),jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));hits.incrementAndGet();}};
        try{outer().executeWithoutResult(tx->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));var input=new DiningTable();input.setSeats(7);config.updateTable(D,input);assertEquals(7,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));tx.setRollbackOnly();});}finally{OpeningWriterW1aTest.afterSql=null;}
        assertTrue(hits.get()>0);assertEquals(committed,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"late","during-before-commit","remove","replace","second-writer"})
    void finalSynchronizationAdditionRemovalReplacementAndOwnerReject(String mode){outerCompletionRejectsLayoutOrOwnerChanges(mode);}
    @Test void corruptedSourceClosedCheckAndOtherOccupancyDoNotBlockTarget(){
        prepareOpening();var request=checkBody(S,"closed-check");var denied=call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",request);
        assertEquals(3013,denied.path("code").asInt());assertEquals("检查保存和材料记录暂未开放，请保留原申请",denied.path("msg").asText());
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',?,NOW(3)),(?,'SHOP',?,'MENU',0,NOW(3))",M,S,Long.MAX_VALUE-1,M,S);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'OTHER',4,'R2-OTHER',0)",D+1,M,S);
        var history=new TreeMap<String,Object>();for(String t:List.of("opening_source_revision","shop_opening_profile","shop_opening_check_run","shop_opening_material","opening_request"))history.put(t,jdbc.queryForList("SELECT * FROM "+t+" WHERE merchant_id=?",M));
        FixtureActors.admin(jdbc,M,A);var input=new DiningTable();input.setSeats(5);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{writer.update(D,input,copy->{jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);jdbc.update("UPDATE dining_table SET status=2,session_id=? WHERE id=?",M+100,D+1);});}finally{OpeningWriterW1aTest.tracing=false;}
        assertEquals(5,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));assertEquals(2,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D+1));
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")||q.contains("shop_opening_check_run")||q.contains("opening_request")),OpeningWriterW1aTest.SQL.toString());
        for(var e:history.entrySet())assertEquals(e.getValue(),jdbc.queryForList("SELECT * FROM "+e.getKey()+" WHERE merchant_id=?",M),e.getKey());
    }
}
