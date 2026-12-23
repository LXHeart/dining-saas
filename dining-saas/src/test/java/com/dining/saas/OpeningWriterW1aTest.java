package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP/SQL writer checks; JDBC observation executes the original statement before injecting faults. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
abstract class OpeningWriterW1aFixture {
    static final long M=998483100,A=M+1,S=M+2,T=M+3;
    static final AtomicLong NOW=new AtomicLong();
    static volatile Consumer<String> afterSql;
    static volatile RuntimeException CLOCK_FAILURE;
    static volatile java.util.function.LongSupplier CLOCK_SEQUENCE;
    static volatile boolean tracing;
    static final List<String> SQL=new CopyOnWriteArrayList<>();
    static final ThreadLocal<Boolean> IN_HOOK=ThreadLocal.withInitial(()->false);
    static Object invoke(Object target,Method method,Object[] args)throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}
    }
    static Statement statement(Statement target,String prepared) {
        Class<?> api=target instanceof CallableStatement?CallableStatement.class:target instanceof PreparedStatement?PreparedStatement.class:Statement.class;
        return (Statement)Proxy.newProxyInstance(api.getClassLoader(),new Class<?>[]{api},(p,m,args)->{
            boolean execution=m.getName().startsWith("execute");
            String sql=execution?(prepared!=null?prepared:args!=null&&args.length>0&&args[0] instanceof String?(String)args[0]:null):null;
            if(sql!=null&&tracing&&!IN_HOOK.get())SQL.add(sql);
            Object value=invoke(target,m,args);
            var hook=afterSql;
            if(sql!=null&&hook!=null&&!IN_HOOK.get())try{IN_HOOK.set(true);hook.accept(sql);}finally{IN_HOOK.set(false);}
            return value;
        });
    }
    static Connection connection(Connection target) {
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,args)->{
            Object value=invoke(target,m,args);
            return value instanceof Statement s?statement(s,args!=null&&args.length>0&&args[0] instanceof String?(String)args[0]:null):value;
        });
    }
    @TestConfiguration static class Observation {
        @Bean static BeanPostProcessor observedDataSource(){return new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){
                if(!(bean instanceof DataSource ds))return bean;
                return new DelegatingDataSource(ds){
                    @Override public Connection getConnection()throws SQLException{return connection(ds.getConnection());}
                    @Override public Connection getConnection(String u,String p)throws SQLException{return connection(ds.getConnection(u,p));}
                };
            }
        };}
        @Bean @Primary Clock writerClock(){return new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}public Instant instant(){if(CLOCK_FAILURE!=null)throw CLOCK_FAILURE;return Instant.ofEpochMilli(CLOCK_SEQUENCE==null?NOW.get():CLOCK_SEQUENCE.getAsLong());}};}
    }
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired ShopResourceService shops;@Autowired ShopCalendarService calendars;
    @Autowired OpeningWriterTx writer;
    @Autowired OpeningSourceTx sources;
    @Autowired OpeningCoverageEntryGate creationGate;
    OpeningCreationSyntheticLaunch creationLaunch;
    boolean useSyntheticCreationLaunch(){return true;}
    @Autowired com.dining.saas.module.entitlement.service.EntitlementAdmission admission;
    @Autowired com.dining.saas.module.entitlement.service.ResourceAdmission resources;
    boolean owned;
    @BeforeEach void setup()throws Exception {
        afterSql=null;CLOCK_FAILURE=null;CLOCK_SEQUENCE=null;tracing=false;SQL.clear();NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_OPENING_W1A','W1a写入合成验证',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);
        ObjectNode snapshot=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
        ((ObjectNode)snapshot.path("quotas").get(0)).put("mode","LIMITED").put("limit",10);
        var encoded=new EntitlementSnapshotCodec().encode(snapshot.toString());jdbc.update("UPDATE merchant_subscription_revision SET snapshot_json=?,snapshot_hash=? WHERE id=?",encoded.json(),encoded.hash(),M);
        for(long shop:List.of(S,T)){jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status,created_at,updated_at) VALUES(?,?,?,1,0,?,?)",shop,M,"W1a测试店"+shop,FixtureEntitlements.date(NOW.get()-86400000),FixtureEntitlements.date(NOW.get()-86400000));FixtureShopOpening.opened(jdbc,manager,M,shop,shop+50);}
        UserContext.clear();TenantContext.clear();
        if(useSyntheticCreationLaunch())creationLaunch=OpeningCreationSyntheticLaunch.attach(creationGate,jdbc);
    }
    @AfterEach void cleanup(){
        afterSql=null;CLOCK_FAILURE=null;CLOCK_SEQUENCE=null;tracing=false;UserContext.clear();TenantContext.clear();if(creationLaunch!=null){creationLaunch.close();creationLaunch=null;}if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);owned=false;
    }
    JsonNode call(HttpMethod method,String path,Object body){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    JsonNode ok(JsonNode r){assertNotNull(r);assertEquals(0,r.path("code").asInt(-1),r.toString());return r.path("data");}
    long version(){return jdbc.queryForObject("SELECT resource_version FROM shop WHERE id=?",Long.class,S);}
    ObjectNode body(String op,String key){
        if(op.equals("CALENDAR")){var n=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("expectedResourceVersion",Long.toString(version())).put("expectedCalendarVersion","0").put("reason","W1a日历验证");var c=n.putObject("calendar").put("zone","Asia/Shanghai");var w=c.putArray("weekly");for(int d=1;d<=7;d++)w.addObject().put("dayOfWeek",d).put("mode","ALL_DAY").putArray("slots");c.putArray("exceptions");return n;}
        var n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("reason","W1a资源验证");
        if(op.equals("CREATE")){n.put("name","W1a新店").put("type",1).put("contactPhone","13800000000").put("address","本地合成地址");n.putArray("businessHours").addObject().put("dayType",8).put("openTime","09:00").put("closeTime","18:00");}
        else {n.put("expectedVersion",Long.toString(version()));if(op.equals("UPDATE"))n.putObject("patch").put("name","W1a测试店"+S);if(op.equals("HOURS"))n.putArray("hours").addObject().put("dayType",8).put("openTime","09:00").put("closeTime","18:00");}
        return n;
    }
    JsonNode send(String op,Object body){return call(op.equals("CREATE")||op.equals("ARCHIVE")||op.equals("RESTORE")?HttpMethod.POST:HttpMethod.PUT,"/admin/shop"+(op.equals("CREATE")?"":"/"+S+switch(op){case "HOURS"->"/business-hour";case "ARCHIVE"->"/archive";case "RESTORE"->"/restore";case "CALENDAR"->"/calendar";default->"";}),body);}
    void prepare(String op){if(op.equals("RESTORE"))FixtureShopOpening.archive(jdbc,M,S,M+80,NOW.get()-3600000);}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return out;}
    Map<String,Long> revisions(long shop){var out=new TreeMap<String,Long>();jdbc.query("SELECT domain,revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=?",(r,n)->{out.put(r.getString(1),r.getLong(2));return 0;},M,shop);return out;}
    Set<String> domains(String op){return op.equals("CREATE")?Set.of("SHOP","CALENDAR"):Set.of("HOURS","CALENDAR").contains(op)?Set.of("CALENDAR"):Set.of("SHOP");}
    void awaitSourceWait()throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
        do{int count=jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='opening_source_revision'",Integer.class);
            if(count>0){System.out.println("W1a observed actual opening_source_revision lock wait");return;}Thread.sleep(10);
        }while(System.nanoTime()<deadline);fail("No actual source lock wait observed");
    }
    ObjectNode openingCheckBody(String key){
        var view=ok(call(HttpMethod.GET,"/admin/shop/"+S+"/opening",null));
        return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","来源竞争检查")
                .put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());
    }
    JsonNode shopSource(JsonNode vector){
        for(var v:vector)if(v.path("scopeType").asText().equals("SHOP")&&v.path("domain").asText().equals("SHOP"))return v.path("revision");
        throw new AssertionError("Missing SHOP source");
    }
}

/** Shared tracked contract; concrete suites opt into these cases explicitly. */
abstract class OpeningWriterW1aCases extends OpeningWriterW1aFixture {
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void realWriterAdvancesOnlyItsDomainsAndReplayNeverWrites(String op){
        prepare(op);var b=body(op,"writer");var receipt=ok(send(op,b));long shop=receipt.path("shopId").asLong();var expected=new TreeMap<String,Long>();domains(op).forEach(d->expected.put(d,1L));assertEquals(expected,revisions(shop));
        assertEquals(Set.of("CREATE","ARCHIVE","RESTORE").contains(op)?List.of(1L):List.of(),jdbc.query("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='TENANT' AND scope_id=? AND domain='SERVICE'",(r,n)->r.getLong(1),M,M));
        assertTrue(revisions(T).isEmpty());var before=snapshot();SQL.clear();tracing=true;assertTrue(ok(send(op,b)).path("replayed").asBoolean());tracing=false;
        assertTrue(SQL.stream().noneMatch(s->s.toLowerCase(Locale.ROOT).contains("opening_source_revision")),SQL.toString());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void sourceIsTheSqlTailAfterAllBusinessAndAuthorizationChecks(String op){
        prepare(op);var b=body(op,"tail");SQL.clear();tracing=true;ok(send(op,b));tracing=false;
        int first=-1;for(int i=0;i<SQL.size();i++)if(SQL.get(i).contains("opening_source_revision")&&SQL.get(i).contains(" FOR ")){first=i;break;}
        assertTrue(first>=0,"writer never reached source finalization");
        for(String sql:SQL.subList(first,SQL.size()))assertTrue(sql.contains("opening_source_revision"),"Business SQL after first source lock: "+sql);
        String lock=SQL.stream().filter(s->s.contains("FROM merchant WHERE id=?")&&s.contains("FOR UPDATE")).findFirst().orElseThrow();assertNotNull(lock);
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void actualSourceWriteFailureRollsBackEveryTenantTableAndSameKeyCanRetry(String op){
        prepare(op);var b=body(op,"rollback");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("AFTER_REAL_SOURCE_INSERT");};
        assertNotEquals(0,send(op,b).path("code").asInt());afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        assertFalse(ok(send(op,b)).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void enabledWriterRejectsCallerTransactionBeforeAnyBusinessSql(String op){
        prepare(op);var b=body(op,"outer");FixtureActors.admin(jdbc,M,A);var before=snapshot();var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        SQL.clear();tracing=true;
        assertThrows(IllegalStateException.class,()->t.execute(status->{if(op.equals("CALENDAR"))return calendars.save(S,ShopCalendarInput.parse(b.toString(),false,null));var input=ShopResourceInput.parse(b.toString(),op,null);return switch(op){case "CREATE"->shops.create(input);case "UPDATE"->shops.update(S,input);case "HOURS"->shops.saveHours(S,input);case "ARCHIVE"->shops.archive(S,input);default->shops.restore(S,input);};}));
        tracing=false;assertTrue(SQL.isEmpty(),SQL.toString());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void existingSourceUpdateFailureRollsBackAndNewIntentIncludingNoopAdvancesOnce(String op){
        prepare(op);for(String d:domains(op))jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,?,8,NOW(3))",M,S,d);
        var b=body(op,"existing");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("AFTER_REAL_SOURCE_UPDATE");};
        assertNotEquals(0,send(op,b).path("code").asInt());afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        ok(send(op,b));var expected=new TreeMap<String,Long>();domains(op).forEach(d->expected.put(d,9L));assertEquals(expected,revisions(S));
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","9223372036854775807","9223372036854775806"})
    void invalidOrExhaustedSourceRejectsWholeNewIntent(String value){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'SHOP',?,NOW(3))",M,S,Long.parseLong(value));
        var b=body("UPDATE","bad-source");var before=snapshot();assertEquals(value.equals("9223372036854775806")?3014:3013,send("UPDATE",b).path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE","HOURS","ARCHIVE","RESTORE","CALENDAR"})
    void identityChangeAfterRealSourceWriteIs2001AndRollsBackAllTables(String op){
        prepare(op);var b=body(op,"identity");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))TenantContext.clear();};
        assertEquals(2001,send(op,b).path("code").asInt());afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());assertFalse(ok(send(op,b)).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","RESTORE","ENABLE"})
    void serviceExpiryAfterSourceWriteStillRollsBackWithoutAnyTailBusinessQuery(String op){
        prepare(op);String actual=op.equals("ENABLE")?"UPDATE":op;var b=body(actual,"expiry");if(op.equals("ENABLE"))((ObjectNode)b.get("patch")).put("businessStatus",1);
        var before=snapshot();var hit=new AtomicBoolean();afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))NOW.set(FixtureEntitlements.END);};
        SQL.clear();tracing=true;assertEquals(3011,send(actual,b).path("code").asInt());tracing=false;afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        boolean tail=false;for(String sql:SQL){if(sql.contains("opening_source_revision")&&sql.contains(" FOR "))tail=true;if(tail)assertTrue(sql.contains("opening_source_revision"),sql);}
    }
    @ParameterizedTest @ValueSource(strings={"resource","guard","actor","calendar"})
    void postBusinessWriteTamperingIsCaughtBeforeSourceFinalization(String fault){
        String op=fault.equals("calendar")?"CALENDAR":"UPDATE";var b=body(op,"tamper");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            switch(fault){case "resource"->jdbc.update("UPDATE shop SET resource_version=99 WHERE id=?",S);case "guard"->jdbc.update("UPDATE merchant_entitlement_guard SET version=99 WHERE merchant_id=?",M);case "actor"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);default->jdbc.update("UPDATE shop_calendar_rule SET mode='BAD' WHERE merchant_id=? AND rule_key='1'",M);}
        }};
        SQL.clear();tracing=true;assertEquals(fault.equals("actor")?2001:3013,send(op,b).path("code").asInt());tracing=false;afterSql=null;assertTrue(hit.get());assertTrue(SQL.stream().noneMatch(s->s.contains("opening_source_revision")&&(s.contains(" FOR ")||!s.startsWith("SELECT "))),SQL.toString());assertEquals(before,snapshot());
    }
    @Test void calendarMaintenanceRemainsAllowedForExpiredArchivedShop(){
        FixtureShopOpening.archive(jdbc,M,S,M+80);jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
        var before=jdbc.queryForMap("SELECT archived_at,business_status,opened_at,opened_source,opened_reference FROM shop WHERE id=?",S);
        ok(send("CALENDAR",body("CALENDAR","maintenance")));assertEquals(Map.of("CALENDAR",1L),revisions(S));assertEquals(before,jdbc.queryForMap("SELECT archived_at,business_status,opened_at,opened_source,opened_reference FROM shop WHERE id=?",S));
    }
    @ParameterizedTest @ValueSource(strings={"late-require","late-key","late-source-plan","late-source-read"})
    void caughtPostSealProgrammingErrorStillAbortsWholeIntent(String fault){
        var b=body("UPDATE","sealed-misuse");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            assertThrows(IllegalStateException.class,()->{switch(fault){case "late-require"->admission.beginExclusive().require(null,"ORDER_CREATE");case "late-key"->writer.advance(M,S,"MATERIAL");case "late-source-plan"->sources.plan(M);default->sources.read(M,S,List.of("SHOP.SHOP"),true);}});
        }};
        assertNotEquals(0,send("UPDATE",b).path("code").asInt());afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());assertFalse(ok(send("UPDATE",b)).path("replayed").asBoolean());
    }
    @ParameterizedTest @ValueSource(strings={"ENABLE","RESTORE"})
    void realSourceLockWaitCrossingServiceEndRollsBackAtCommit(String op)throws Exception {
        prepare(op);jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'SHOP',3,NOW(3))",M,S);
        var b=body(op.equals("ENABLE")?"UPDATE":op,"wait-expiry");if(op.equals("ENABLE"))((ObjectNode)b.get("patch")).put("businessStatus",1);
        var before=snapshot();var pool=Executors.newFixedThreadPool(2);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        try{
            var blocker=pool.submit(()->{var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t.execute(status->{jdbc.queryForObject("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type='SHOP' AND scope_id=? AND domain='SHOP' FOR UPDATE",Long.class,M,S);held.countDown();try{assertTrue(release.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;});});
            assertTrue(held.await(5,TimeUnit.SECONDS));var response=pool.submit(()->send(op.equals("ENABLE")?"UPDATE":op,b));awaitSourceWait();NOW.set(FixtureEntitlements.END);release.countDown();blocker.get(5,TimeUnit.SECONDS);
            assertEquals(3011,response.get(5,TimeUnit.SECONDS).path("code").asInt());assertEquals(before,snapshot());
        }finally{release.countDown();pool.shutdownNow();}
    }
    /** Direct protocol checks for sealed requirements; these are not claims about an additional HTTP writer. */
    @ParameterizedTest @ValueSource(strings={"calendar-before","calendar-at","grant-before","grant-at","grace-before","grace-at"})
    void sealedRawFactsReevaluateApplicableCalendarFutureGrantAndDistinctGraceBoundary(String scenario)throws Exception {
        long boundary=NOW.get();NOW.set(boundary-1);boolean calendar=scenario.startsWith("calendar"),grant=scenario.startsWith("grant");
        if(calendar){jdbc.update("UPDATE shop SET business_status=1 WHERE id=?",S);FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.slots("09:00","10:00",0));}
        else if(grant)jdbc.update("INSERT INTO merchant_entitlement_grant(id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version,reason) VALUES(?,?,?,'GIFT','W1A-FUTURE','stored_card','TENANT','[]','{\"enabled\":false}',?,?,'ACTIVE',1,'protocol test')",M+90,M,M,FixtureEntitlements.date(boundary),FixtureEntitlements.date(FixtureEntitlements.END));
        else {
            ObjectNode raw=(ObjectNode)json.readTree(jdbc.queryForObject("SELECT snapshot_json FROM merchant_subscription_revision WHERE id=?",String.class,M));
            ((ObjectNode)raw.get("explicitWindow")).put("serviceEnd",boundary-1000).put("graceEnd",boundary);var encoded=new EntitlementSnapshotCodec().encode(raw.toString());
            jdbc.update("UPDATE merchant_subscription_revision SET service_end=?,grace_end=?,snapshot_json=?,snapshot_hash=? WHERE id=?",FixtureEntitlements.date(boundary-1000),FixtureEntitlements.date(boundary),encoded.json(),encoded.hash(),M);
        }
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))NOW.set(scenario.endsWith("-at")?boundary:boundary-1);};
        Runnable command=()->com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(writer,()->{var c=resources.begin(true);c.permit().require(calendar?S:null,grant?"STORED_RECHARGE":"ORDER_CREATE");com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resource(writer,M,S,"SHOP");resources.reserveShopCommand(c,S,2,1);jdbc.update("UPDATE shop SET name='sealed-protocol',resource_version=2 WHERE id=?",S);writer.advance(M,S,"SHOP");return null;});
        SQL.clear();tracing=true;
        if(scenario.endsWith("-at"))assertEquals(grant?3019:3011,assertThrows(BizException.class,command::run).getCode());else command.run();
        tracing=false;afterSql=null;assertTrue(hit.get());boolean tail=false;for(String sql:SQL){if(sql.contains("opening_source_revision")&&sql.contains(" FOR "))tail=true;if(tail)assertTrue(sql.contains("opening_source_revision"),sql);}
        if(scenario.endsWith("-at"))assertEquals(before,snapshot());else assertEquals(Map.of("SHOP",1L),revisions(S));
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void writerAndOpeningCheckSerializeInBothDirections(boolean writerFirst)throws Exception{
        var edit=body("UPDATE","writer-race");var check=openingCheckBody("check-race");
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        afterSql=sql->{
            String prefix=writerFirst?"INSERT INTO resource_request":"INSERT INTO shop_opening_check_run";
            if(sql.startsWith(prefix)&&gate.compareAndSet(false,true)){
                blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();
                try{assertTrue(release.await(8,TimeUnit.SECONDS),"release actual writer/check transaction");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
        };
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<JsonNode> writing,checking;
            if(writerFirst){writing=pool.submit(()->send("UPDATE",edit));assertTrue(held.await(5,TimeUnit.SECONDS));checking=pool.submit(()->call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",check));}
            else{checking=pool.submit(()->call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",check));assertTrue(held.await(5,TimeUnit.SECONDS));writing=pool.submit(()->send("UPDATE",edit));}
            boolean observed=false;long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(System.nanoTime()<until){
                if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads t ON t.THREAD_ID=l.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant' AND t.PROCESSLIST_ID=?",Integer.class,blocker.get())>0){observed=true;break;}
                Thread.sleep(10);
            }
            assertTrue(observed,"Actual writer/check merchant row lock wait");System.out.println("W1a/W0 actual merchant wait writerFirst="+writerFirst+", blocker="+blocker.get());
            release.countDown();ok(writing.get(10,TimeUnit.SECONDS));var checked=checking.get(10,TimeUnit.SECONDS);afterSql=null;
            assertEquals(Map.of("SHOP",1L),revisions(S));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
            if(writerFirst){
                assertEquals(3014,checked.path("code").asInt());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));
                assertEquals("NOT_FOUND",ok(call(HttpMethod.GET,"/admin/shop/"+S+"/opening/requests/CHECK_RUN/check-race",null)).path("state").asText());
                var retry=ok(call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",openingCheckBody("check-after-race")));assertEquals("1",shopSource(retry.path("result").path("sourceVersions")).asText());
            }else{
                var receipt=ok(checked);assertTrue(shopSource(receipt.path("result").path("sourceVersions")).isNull());
                assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=?",Integer.class,M));
                var live=ok(call(HttpMethod.GET,"/admin/shop/"+S+"/opening",null));assertEquals("1",shopSource(live.path("sourceVersions")).asText());
                var before=snapshot();assertEquals(receipt.path("result"),ok(call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",check)).path("result"));assertEquals(before,snapshot());
            }
        }finally{release.countDown();afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
}

class OpeningWriterW1aTest extends OpeningWriterW1aCases {}
