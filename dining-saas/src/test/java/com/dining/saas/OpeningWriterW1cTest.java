package com.dining.saas;

import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real five HTTP writers and whole synthetic tenant rollback, with existing operational tables. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1c-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
abstract class OpeningWriterW1cFixture {
    static final long M=998485100,A=M+1,S=M+2,T=M+3,D=M+10,AREA=M+20;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired JwtUtil jwt;@Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;@Autowired TableConfigService config;@Autowired TableService tables;
    @Autowired com.dining.saas.module.merchant.service.OpeningTableWriterTx writer;
    @Autowired com.dining.saas.module.merchant.service.OpeningSourceTx sources;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch tableLaunch;
    boolean installTableLaunch(){return true;}
    boolean owned;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_OPENING_W1C','W1c合成商户',1)",M);owned=true;
        FixtureActors.admin(jdbc,M,A);
        for(long shop:List.of(S,T))jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,0)",shop,M,"W1c店"+shop);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'大厅',0,1)",AREA,M,S);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'A01',4,'W1C-LOCAL-TOKEN',0)",D,M,S,AREA);
        UserContext.clear();TenantContext.clear();
        if(installTableLaunch())tableLaunch=writer.enabled()?com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(tableGate,jdbc):com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableGate,jdbc);
    }
    @AfterEach void cleanup(){
        if(tableLaunch!=null){tableLaunch.close();tableLaunch=null;}
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);owned=false;
    }
    JsonNode call(HttpMethod method,String path,Object body){var headers=new HttpHeaders();headers.setContentType(MediaType.APPLICATION_JSON);headers.setBearerAuth(jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0));return http.exchange(path,method,new HttpEntity<>(body,headers),JsonNode.class).getBody();}
    JsonNode send(String op){return switch(op){
        case "AREA"->call(HttpMethod.POST,"/admin/table-area",Map.of("shopId",S,"name","包间"));
        case "CREATE"->call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA,"tableNo","A02","seats",6));
        case "UPDATE"->call(HttpMethod.PUT,"/admin/table/"+D,Map.of("tableNo","A01","seats",4));
        case "DELETE"->call(HttpMethod.DELETE,"/admin/table/"+D,null);
        default->call(HttpMethod.POST,"/admin/table/"+D+"/qrcode",null);
    };}
    JsonNode ok(JsonNode value){assertNotNull(value);assertEquals(0,value.path("code").asInt(-1),value.toString());return value.path("data");}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id=?",M).toString());return out;}
    void source(long value){assertEquals(List.of(Map.of("scope_type","SHOP","scope_id",S,"domain","TABLE","revision",value)),jdbc.queryForList("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",M));}

    void prepareOpening(){FixtureEntitlements.active(jdbc,M);for(long shop:List.of(S,T))FixtureShopOpening.opened(jdbc,manager,M,shop,shop+50);UserContext.clear();TenantContext.clear();}
    com.fasterxml.jackson.databind.node.ObjectNode checkBody(long shop,String key){var view=ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening",null));return json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","桌台来源检查").put("expectedProfileVersion",view.path("profile").path("version").asText()).set("expectedSourceVersions",view.path("sourceVersions").deepCopy());}
    JsonNode item(JsonNode view,String code){for(var entry:view.path("items"))if(code.equals(entry.path("code").asText()))return entry;throw new AssertionError(code);}

}

/** Shared tracked contract; concrete suites opt into these cases explicitly. */
abstract class OpeningWriterW1cCases extends OpeningWriterW1cFixture {
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void eachRealWriterAdvancesOnlyItsShopAndHasNoBusinessSqlAfterSource(String op){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;ok(send(op));OpeningWriterW1aTest.tracing=false;source(1);
        var queries=OpeningWriterW1aTest.SQL;int start=-1;for(int i=0;i<queries.size();i++)if(queries.get(i).contains("opening_source_revision")&&queries.get(i).contains(" FOR ")){start=i;break;}assertTrue(start>=0);
        for(String q:queries.subList(start,queries.size()))assertTrue(q.contains("opening_source_revision"),q);
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"})
    void actualSourceFailureRollsBackEveryBusinessRowAndNewAttemptWorks(String op){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("W1C_AFTER_ACTUAL_SOURCE_INSERT");};
        assertNotEquals(0,send(op).path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send(op));source(1);
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","RESET"}) void sameValueAndFreshResetEachAdvance(String op){ok(send(op));source(1);ok(send(op));source(2);}
    @ParameterizedTest @ValueSource(longs={0,-1,Long.MAX_VALUE,Long.MAX_VALUE-1}) void corruptOrExhaustedSourceRejectsWithOriginalTableTokenPreserved(long version){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',?,NOW(3))",M,S,version);var before=snapshot();assertEquals(version==Long.MAX_VALUE-1?3014:3013,send("RESET").path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void actualCallerTransactionIsRejectedBeforeAnyTableMutation(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var outer=new TransactionTemplate(manager);outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);assertThrows(IllegalStateException.class,()->outer.execute(t->tables.resetQrCode(D)));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE","RESET"})
    void brokenOldAreaDoesNotBlockAnOtherwiseLegitimateRepairOrRemoval(String op){
        jdbc.update("UPDATE dining_table SET area_id=? WHERE id=?",M+999,D);
        JsonNode response=op.equals("UPDATE")?call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA)):send(op);
        ok(response);source(1);if(op.equals("UPDATE"))assertEquals(AREA,jdbc.queryForObject("SELECT area_id FROM dining_table WHERE id=?",Long.class,D));
    }
    @ParameterizedTest @ValueSource(strings={"advance","fence"})
    void callbackCannotAttachAnotherShopsUnapprovedSourcePlan(String mode){
        FixtureActors.admin(jdbc,M,A);jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+70,M,A,S);
        var before=snapshot();var input=new DiningTable();input.setSeats(4);
        assertThrows(RuntimeException.class,()->writer.update(D,input,ignored->{
            var plan=sources.plan(M);
            if(mode.equals("advance"))plan.advance(com.dining.saas.module.merchant.service.OpeningSourceTx.Key.shop(M,T,"TABLE"));
            else plan.fence(List.of(new com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion("SHOP",Long.toString(T),"TABLE",null,"INCOMPLETE")));
        }));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE"})
    void nullNestedInputCannotBeSwallowedBeforeTheOwnerGuard(String op){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        assertThrows(RuntimeException.class,()->writer.update(D,new DiningTable(),ignored->{
            try{switch(op){case "AREA"->writer.createArea(null,a->null);case "CREATE"->writer.createTable(null,t->null);default->writer.update(D,null,t->{});}}catch(RuntimeException expected){}
        }));assertEquals(before,snapshot());ok(send("UPDATE"));source(1);
    }
    @ParameterizedTest @ValueSource(strings={"delete","target","actor"})
    void actualResetAuditMustSurviveWithItsAuthorizedTargetAndActor(String corruption){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            switch(corruption){case "delete"->jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=?",M);case "target"->jdbc.update("UPDATE admin_operation_log SET target_id=? WHERE merchant_id=?",D+1,M);default->jdbc.update("UPDATE admin_operation_log SET user_id=? WHERE merchant_id=?",A+1,M);}
        }};assertNotEquals(0,send("RESET").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send("RESET"));source(1);
    }
    @Test void createdAreaResponseCannotReferToAnotherObject(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var input=new TableArea();input.setShopId(S);input.setName("包间");
        assertThrows(RuntimeException.class,()->writer.createArea(input,a->{jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,?,?,?)",a.getId(),M,a.getShopId(),a.getName(),a.getSort(),a.getStatus());return a.getId()+1;}));assertEquals(before,snapshot());
    }
    @Test void createdTableResponseCannotReturnAnUncommittedToken(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();var input=new DiningTable();input.setShopId(S);input.setTableNo("A02");
        assertThrows(RuntimeException.class,()->writer.createTable(input,t->{jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,?,?)",t.getId(),M,t.getShopId(),t.getTableNo(),t.getSeats(),t.getQrToken(),t.getStatus());return new TableConfigService.CreateTableResult(t.getId(),t.getTableNo(),"not-the-generated-token");}));assertEquals(before,snapshot());
    }
    /** D-FIX-04a 补充批（E2E-BUG-OPEN-03）：W1C lane 显式非正座位数与 legacy 同律 1001 拒绝——
     *  writer 预归一化已去掉 ≤0→4 分支（仅保留 null→4），lane 不再先于 createTableWork 校验把
     *  非正值抹掉；拒绝腿任何 DML 之前抛出，零写入；正向 CREATE 不回归。 */
    @Test void explicitNonPositiveSeatsRejectedInLaneWithoutAnyRow(){
        FixtureActors.admin(jdbc,M,A);var before=snapshot();
        var neg=call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA,"tableNo","NEG-SEATS","seats",-1));
        assertEquals(1001,neg.path("code").asInt(),neg.toString());
        var zero=call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA,"tableNo","ZERO-SEATS","seats",0));
        assertEquals(1001,zero.path("code").asInt(),zero.toString());
        assertEquals(before,snapshot(),"lane 显式非正整数建桌拒绝后零写入");
        ok(send("CREATE"));source(1);
    }
    @ParameterizedTest @ValueSource(strings={"NONE","OTHER","token","permission","disabled","PLATFORM","MEMBER","CUSTOMER","ADMIN_IMPERSONATE","tenant"})
    void directServiceCannotBypassCurrentIdentityActionAndShopScope(String mode){
        FixtureActors.admin(jdbc,M,A);
        switch(mode){
            case "NONE"->jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);
            case "OTHER"->{jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",A);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+70,M,A,T);}
            case "token"->jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);
            case "permission"->jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
            case "disabled"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",A);
            case "tenant"->TenantContext.setTenantId(M+999);
            default->UserContext.get().setTokenType(TokenType.valueOf(mode));
        }
        var before=snapshot();assertThrows(RuntimeException.class,()->tables.resetQrCode(D));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE","DELETE","RESET"})
    void oldAreaInAnotherShopCanBeRepairedRemovedOrReset(String op){
        jdbc.update("UPDATE table_area SET shop_id=? WHERE id=?",T,AREA);
        if(op.equals("UPDATE")){
            jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'正确区域',0,1)",AREA+1,M,S);
            ok(call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1)));assertEquals(AREA+1,jdbc.queryForObject("SELECT area_id FROM dining_table WHERE id=?",Long.class,D));
        }else ok(send(op));source(1);
    }
    @ParameterizedTest @ValueSource(strings={"CREATE","UPDATE"}) void newAreaMustBelongToTheTargetShop(String op){
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'其他店区域',0,1)",AREA+1,M,T);var before=snapshot();
        var result=op.equals("CREATE")?call(HttpMethod.POST,"/admin/table",Map.of("shopId",S,"areaId",AREA+1,"tableNo","A02")):call(HttpMethod.PUT,"/admin/table/"+D,Map.of("areaId",AREA+1));
        assertEquals(2003,result.path("code").asInt());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"target-status","target-session","other-seats","area","parent","permission","request-copy"})
    void unplannedConfigurationOrAuthorityDriftRollsBack(String mode){
        FixtureActors.admin(jdbc,M,A);jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);
        var before=snapshot();var input=new DiningTable();input.setSeats(5);
        assertThrows(RuntimeException.class,()->writer.update(D,input,copy->{
            jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);
            switch(mode){
                case "target-status"->jdbc.update("UPDATE dining_table SET status=1 WHERE id=?",D);
                case "target-session"->jdbc.update("UPDATE dining_table SET session_id=? WHERE id=?",M+100,D);
                case "other-seats"->jdbc.update("UPDATE dining_table SET seats=9 WHERE id=?",D+1);
                case "area"->jdbc.update("UPDATE table_area SET name='unplanned' WHERE id=?",AREA);
                case "parent"->jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+999,S);
                case "permission"->jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);
                default->{copy.setSeats(9);jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);}
            }
        }));assertEquals(before,snapshot());assertEquals(5,input.getSeats());ok(send("UPDATE"));source(1);
    }
    @Test void normalOccupancyOnAnotherTableDoesNotInvalidateAConfigurationWrite(){
        FixtureActors.admin(jdbc,M,A);jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);
        var input=new DiningTable();input.setSeats(5);writer.update(D,input,copy->{jdbc.update("UPDATE dining_table SET seats=? WHERE id=?",copy.getSeats(),D);jdbc.update("UPDATE dining_table SET status=2,session_id=? WHERE id=?",M+100,D+1);});
        source(1);assertEquals(5,jdbc.queryForObject("SELECT seats FROM dining_table WHERE id=?",Integer.class,D));assertEquals(2,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D+1));
    }
    @ParameterizedTest @ValueSource(strings={"tenant","identity","nested"}) void mutationAfterActualSourceWriteCannotCommit(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            try{switch(kind){case "tenant"->TenantContext.setTenantId(M+999);case "identity"->UserContext.clear();default->writer.reset(D,t->null);}}catch(RuntimeException ignored){}
        }};
        assertNotEquals(0,send("RESET").path("code").asInt());OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());ok(send("RESET"));source(1);
    }
    @ParameterizedTest @ValueSource(booleans={true,false}) void tableWriterAndOpeningCheckActuallyWaitInBothDirections(boolean writerFirst)throws Exception{
        prepareOpening();var body=checkBody(S,"w1c-race");var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith(writerFirst?"INSERT INTO admin_operation_log":"INSERT INTO shop_opening_check_run")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);try{
            Future<JsonNode> write,check;if(writerFirst){write=pool.submit(()->send("RESET"));assertTrue(held.await(5,TimeUnit.SECONDS));check=pool.submit(()->call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));}
            else{check=pool.submit(()->call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body));assertTrue(held.await(5,TimeUnit.SECONDS));write=pool.submit(()->send("RESET"));}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(write.isDone());assertFalse(check.isDone());release.countDown();ok(write.get(10,TimeUnit.SECONDS));var result=check.get(10,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;source(1);
            if(writerFirst)assertEquals(3014,result.path("code").asInt());else{var receipt=ok(result);var before=snapshot();assertEquals(receipt.path("result"),ok(call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",body)).path("result"));assertEquals(before,snapshot());}
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"}) void onlyTargetTableHistoryInvalidatesAndOriginalReceiptsRemainUnchanged(String operation){
        prepareOpening();var receipts=new HashMap<Long,JsonNode>();var oldViews=new HashMap<Long,JsonNode>();var requests=new HashMap<Long,JsonNode>();
        for(long shop:List.of(S,T)){var body=checkBody(shop,"w1c-history-"+shop);requests.put(shop,body);receipts.put(shop,ok(call(HttpMethod.POST,"/admin/shop/"+shop+"/opening/checks",body)));oldViews.put(shop,ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening",null)));}
        var historical=new TreeMap<String,String>();for(String table:List.of("shop_opening_profile","shop_opening_check_run","shop_opening_material","opening_request"))historical.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=? ORDER BY id",M).toString());
        ok(send(operation));source(1);
        for(long shop:List.of(S,T)){var view=ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening",null));for(String code:List.of("TABLE_CONFIG","SCAN_REAL")){var current=item(view,code);assertEquals(shop==S,current.path("invalidationReasons").toString().contains("SOURCE_CHANGED"));assertEquals(item(oldViews.get(shop),code).path("last"),current.path("last"));}
            var receipt=ok(call(HttpMethod.GET,"/admin/shop/"+shop+"/opening/requests/CHECK_RUN/w1c-history-"+shop,null)).path("receipt");assertEquals(receipts.get(shop).path("result"),receipt.path("result"));
            assertEquals(receipts.get(shop).path("result"),ok(call(HttpMethod.POST,"/admin/shop/"+shop+"/opening/checks",requests.get(shop))).path("result"));}
        for(var e:historical.entrySet())assertEquals(e.getValue(),jdbc.queryForList("SELECT * FROM "+e.getKey()+" WHERE merchant_id=? ORDER BY id",M).toString(),e.getKey());
        var stale=requests.get(S).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)stale).put("requestId","w1c-stale-new-key");assertEquals(3014,call(HttpMethod.POST,"/admin/shop/"+S+"/opening/checks",stale).path("code").asInt());
    }
    @ParameterizedTest @ValueSource(booleans={true,false}) void actualRevocationAndTableWriteSerializeInBothDirections(boolean writerFirst)throws Exception{
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var gate=new AtomicBoolean();var blocker=new AtomicLong();
        OpeningWriterW1aTest.afterSql=sql->{if(writerFirst&&sql.startsWith("INSERT INTO admin_operation_log")&&gate.compareAndSet(false,true)){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);Callable<Void> revoke=()->{new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",M);jdbc.update("UPDATE admin_user SET token_version=1 WHERE id=?",A);if(!writerFirst){blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();FixtureLockWait.release(release);}return null;});return null;};
        try{Future<JsonNode> write;Future<Void> revoked;if(writerFirst){write=pool.submit(()->send("RESET"));assertTrue(held.await(5,TimeUnit.SECONDS));revoked=pool.submit(revoke);}else{revoked=pool.submit(revoke);assertTrue(held.await(5,TimeUnit.SECONDS));write=pool.submit(()->send("RESET"));}
            FixtureLockWait.await(jdbc,"merchant",blocker.get());assertFalse(write.isDone());assertFalse(revoked.isDone());release.countDown();var result=write.get(10,TimeUnit.SECONDS);revoked.get(10,TimeUnit.SECONDS);OpeningWriterW1aTest.afterSql=null;assertEquals(writerFirst?0:2001,result.path("code").asInt());assertEquals(writerFirst?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,M));assertEquals(writerFirst?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @Test void anotherConnectionCanChangeNormalOccupancyWhileConfigurationIsHeld()throws Exception{
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'A02',4,'W1C-OTHER-TOKEN',0)",D+1,M,S);var held=new CountDownLatch(1);var release=new CountDownLatch(1);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){held.countDown();FixtureLockWait.release(release);}};
        var pool=Executors.newFixedThreadPool(2);try{var write=pool.submit(()->send("RESET"));assertTrue(held.await(5,TimeUnit.SECONDS));var occupy=pool.submit(()->jdbc.update("UPDATE dining_table SET status=2,session_id=? WHERE id=?",M+100,D+1));assertEquals(1,occupy.get(3,TimeUnit.SECONDS));assertFalse(write.isDone());release.countDown();ok(write.get(10,TimeUnit.SECONDS));OpeningWriterW1aTest.afterSql=null;source(1);assertEquals(2,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,D+1));}
        finally{release.countDown();OpeningWriterW1aTest.afterSql=null;pool.shutdown();assertTrue(pool.awaitTermination(15,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(ints={100,1000}) void measureFullShopProjectionWithoutTruncation(int count)throws Exception{
        var ids=new ArrayList<Long>();for(int i=0;i<count;i++)ids.add(M+10000+i);jdbc.batchUpdate("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,4,?,0)",ids,250,(ps,id)->{ps.setLong(1,id);ps.setLong(2,M);ps.setLong(3,S);ps.setLong(4,AREA);ps.setString(5,"CAP-"+id);ps.setString(6,"W1CCAP-"+id);});
        var initial=jdbc.queryForList("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table WHERE merchant_id=? AND id<>? ORDER BY id",M,D);long bytes=json.writeValueAsBytes(initial).length;var statements=new AtomicLong();OpeningWriterW1aTest.afterSql=q->statements.incrementAndGet();long start=System.nanoTime();ok(send("RESET"));long elapsed=System.nanoTime()-start;OpeningWriterW1aTest.afterSql=null;source(1);
        assertEquals(initial,jdbc.queryForList("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id FROM dining_table WHERE merchant_id=? AND id<>? ORDER BY id",M,D));
        System.out.println("W1C_CAPACITY "+json.writeValueAsString(Map.of("tables",count+1,"projectionBytes",bytes,"sqlStatements",statements.get(),"wallMs",elapsed/1_000_000.0,"boundary","local serial HTTP measurement; not production SLA")));
    }
    @Test void actualSourceLockTimeoutRollsBackResetAndFreshAttemptWorks()throws Exception{
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',1,NOW(3))",M,S);var before=snapshot();var held=new CountDownLatch(1);var release=new CountDownLatch(1);var blocker=new AtomicLong();var pool=Executors.newFixedThreadPool(2);
        try{var lock=pool.submit(()->new TransactionTemplate(manager).execute(tx->{jdbc.queryForList("SELECT revision FROM opening_source_revision WHERE merchant_id=? FOR UPDATE",M);blocker.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));held.countDown();try{assertTrue(release.await(20,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));long start=System.nanoTime();var write=pool.submit(()->send("RESET"));FixtureLockWait.await(jdbc,"opening_source_revision",blocker.get());var result=write.get(15,TimeUnit.SECONDS);long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);assertNotEquals(0,result.path("code").asInt());assertTrue(elapsed>=8000&&elapsed<15000,"bounded timeout "+elapsed);release.countDown();lock.get(5,TimeUnit.SECONDS);assertEquals(before,snapshot());ok(send("RESET"));source(2);System.out.println("W1C_TIMEOUT source-lock elapsedMs="+elapsed+", fullTenantRollback=true");}
        finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }
    @ParameterizedTest @ValueSource(strings={"A\\n","A\"01","A\t01"}) void resetAuditEncodesAllowedTableNumbersWithoutChangingTheirMeaning(String tableNo)throws Exception{
        ok(call(HttpMethod.PUT,"/admin/table/"+D,Map.of("tableNo",tableNo)));var result=ok(send("RESET"));assertEquals(tableNo,result.path("tableNo").asText());source(2);
        var audit=jdbc.queryForMap("SELECT before_json,after_json FROM admin_operation_log WHERE merchant_id=? AND action='qrcode_reset'",M);
        assertEquals(tableNo,json.readTree((String)audit.get("before_json")).path("tableNo").asText());assertEquals(tableNo,json.readTree((String)audit.get("after_json")).path("tableNo").asText());assertEquals("***",json.readTree((String)audit.get("after_json")).path("qrToken").asText());
    }
}

class OpeningWriterW1cTest extends OpeningWriterW1cCases {}
