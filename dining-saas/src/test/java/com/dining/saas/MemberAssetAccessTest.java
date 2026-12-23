package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.module.member.service.*;
import com.dining.saas.module.stored.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(MemberAssetAccessTest.Instrumentation.class)
class MemberAssetAccessTest {
    static final long M=9996100,B=9996200,ROOT=9996101,STAFF=9996102,ROLE=9996103,MEMBER=9996110,EMPTY=9996111,BROKEN=9996112,FOREIGN=9996210;
    static final Set<String> ALL=Set.of("member:view","member:asset:view","stored:refund","audit:tenant:view","account:manage");
    static final AtomicInteger decrypts=new AtomicInteger(),gatewayCalls=new AtomicInteger();
    static final AtomicBoolean block=new AtomicBoolean(),fail=new AtomicBoolean(),nullAssets=new AtomicBoolean();
    static volatile CountDownLatch entered,release,beforeActor,continueActor;
    static final List<String> sqls=new CopyOnWriteArrayList<>();
    @Intercepts(@Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
    public static class SqlCapture implements Interceptor {
        public Object intercept(Invocation invocation)throws Throwable {
            var statement=(MappedStatement)invocation.getArgs()[0];
            if(statement.getId().contains("AdminMemberStatsMapper")||statement.getId().contains("AdminOperationLogMapper"))
                sqls.add(statement.getBoundSql(invocation.getArgs()[1]).getSql().toLowerCase(Locale.ROOT));
            if(statement.getId().contains("AdminUserMapper")&&statement.getBoundSql(invocation.getArgs()[1]).getSql().toUpperCase(Locale.ROOT).contains("FOR UPDATE")&&beforeActor!=null){
                var wait=continueActor;beforeActor.countDown();assertTrue(wait.await(10,TimeUnit.SECONDS));
            }
            return invocation.proceed();
        }
    }
    @TestConfiguration static class Instrumentation {
        @Bean SqlCapture capturedSql(){return new SqlCapture();}
        @Bean @Primary com.dining.saas.module.member.mapper.PointAccountMapper nullablePoints(@org.springframework.beans.factory.annotation.Qualifier("pointAccountMapper") com.dining.saas.module.member.mapper.PointAccountMapper original){
            return (com.dining.saas.module.member.mapper.PointAccountMapper)java.lang.reflect.Proxy.newProxyInstance(original.getClass().getClassLoader(),new Class[]{com.dining.saas.module.member.mapper.PointAccountMapper.class},(p,m,a)->{
                try{Object value=m.invoke(original,a);if(nullAssets.get()&&value instanceof com.dining.saas.module.member.entity.PointAccount row)row.setBalance(null);return value;}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
        @Bean @Primary com.dining.saas.module.member.mapper.AdminMemberStatsMapper nullableList(@org.springframework.beans.factory.annotation.Qualifier("adminMemberStatsMapper") com.dining.saas.module.member.mapper.AdminMemberStatsMapper original){
            return (com.dining.saas.module.member.mapper.AdminMemberStatsMapper)java.lang.reflect.Proxy.newProxyInstance(original.getClass().getClassLoader(),new Class[]{com.dining.saas.module.member.mapper.AdminMemberStatsMapper.class},(p,m,a)->{
                try{Object value=m.invoke(original,a);if(nullAssets.get()&&m.getName().equals("listMembers"))for(Object raw:(List<?>)value)((com.dining.saas.module.member.mapper.AdminMemberStatsMapper.MemberRow)raw).setGrowthTotal(null);return value;}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
        @Bean @Primary SecretCipher countedCipher(){return new SecretCipher("vhCl04PTdGaBwCcBbGTnWdT0tabWRaYrTXPBnk9QoHA="){
            @Override public String decryptToString(byte[] bytes){decrypts.incrementAndGet();return super.decryptToString(bytes);}
        };}
        @Bean @Primary WxPayGateway controlledRefundGateway(){return new StubWxPayGateway(){
            @Override public com.dining.saas.module.pay.gateway.RefundChannelResult refund(String mch,String serial,String pem,RefundApply req){
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());gatewayCalls.incrementAndGet();
                if(block.compareAndSet(true,false)){entered.countDown();try{assertTrue(release.await(15,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}}
                if(fail.getAndSet(false))throw new WxPayException("TIMEOUT","synthetic uncertainty");
                return super.refund(mch,serial,pem,req);
            }
        };}
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired javax.sql.DataSource datasource;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired SecretCipher cipher;
    @Autowired AdminMemberQueryService members;
    @Autowired AdminMemberAssetService assets;
    @Autowired PointService points;
    @Autowired GrowthService growth;
    @Autowired StoredAdjustService adjust;
    @Autowired StoredValueService stored;
    @BeforeEach void seed(){
        beforeActor=null;continueActor=null;clean();gatewayCalls.set(0);decrypts.set(0);sqls.clear();block.set(false);fail.set(false);nullAssets.set(false);
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'C2_ASSET','C2 asset',1),(?,'C2_FOREIGN','foreign',1)",M,B);
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'c2root','unused',1,1,'ALL'),(?,?,'c2staff','unused',0,1,'ALL')",ROOT,M,STAFF,M);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'c2role','C2 role')",ROLE,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",ROLE+1,M,STAFF,ROLE);
        grant(ALL);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,phone_enc,status) VALUES(?,?,'c2a','Alpha',?,1),(?,?,'c2b','Beta',NULL,1),(?,?,'c2c','Gamma',X'0102',1),(?,?,'c2x','Foreign',NULL,1)",MEMBER,M,cipher.encryptString("13800001234"),EMPTY,M,BROKEN,M,FOREIGN,B);
        jdbc.update("INSERT INTO point_account(id,merchant_id,member_id,balance,total_earn,total_used,status,version) VALUES(?,?,?,250,300,50,1,0)",M+30,M,MEMBER);
        jdbc.update("INSERT INTO member_growth(id,merchant_id,member_id,growth_value,growth_total,level,version) VALUES(?,?,?,120,120,2,0)",M+31,M,MEMBER);
        jdbc.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,frozen_principal,frozen_gift,total_recharge,status,version) VALUES(?,?,?,10000,500,200,20,10200,1,0)",M+32,M,MEMBER);
        jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,2,'Silver',100,100,100,1)",M+33,M);
        jdbc.update("INSERT INTO stored_recharge_order(id,merchant_id,recharge_no,member_id,plan_id,plan_name,recharge_amount,gift_amount,payment_no,status,paid_at) VALUES(?,?,'RC_C2',?,1,'synthetic',10200,500,'PAY_C2',1,NOW())",M+34,M,MEMBER);
        jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status) VALUES(?,?,'RC_C2','PAY_C2','1900096100','wxC2',10200,1)",M+35,M);
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status,version,active_version) VALUES(?,?,'wxC2','1900096100',?,?,'C2','c2-synthetic-notify',1,1,1)",M+36,M,cipher.encryptString("0123456789abcdef0123456789abcdef"),cipher.encryptString("synthetic-private-not-used-by-refund-stub"));
        jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip) VALUES(?,?,?,'member','adjust_stored','member',?,'{\"canary\":\"secret-before\"}','{\"canary\":\"secret-after\"}','private-ip'),(?,?,?,'RAW_MODULE_CANARY','RAW_ACTION_CANARY','RAW_TARGET_CANARY',?,NULL,NULL,NULL)",M+40,M,ROOT,MEMBER,M+41,M,ROOT,MEMBER);
        decrypts.set(0);sqls.clear();
    }
    @AfterEach void done(){if(release!=null)release.countDown();if(continueActor!=null)continueActor.countDown();beforeActor=null;block.set(false);clean();}
    void clean(){UserContext.clear();TenantContext.clear();for(String t:List.of("stored_refund_segment","stored_refund_order","stored_flow","stored_recharge_order","payment_order","merchant_pay_config_request","merchant_pay_config","member_level_config","point_flow","growth_flow","point_account","member_growth","stored_account","member","admin_operation_log","idempotent_record","idempotent_commit","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id IN (?,?)",M,B);jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,B);}
    void grant(Set<String> perms){jdbc.update("DELETE FROM admin_role_permission WHERE role_id=?",ROLE);int i=0;for(String p:perms)jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",M+100+i++,M,ROLE,p);}
    void mode(String mode){jdbc.update("UPDATE admin_user SET scope_mode=? WHERE id=?",mode,STAFF);}
    HttpHeaders headers(long who){var h=new HttpHeaders();h.setBearerAuth(jwt.generate(who,TokenType.ADMIN,M,who==ROOT,ALL,false,0,0));h.setContentType(MediaType.APPLICATION_JSON);return h;}
    JsonNode call(HttpHeaders h,HttpMethod method,String path,Object body){try{return json.readTree(http.exchange(path,method,new HttpEntity<>(body,h),String.class).getBody());}catch(Exception e){throw new IllegalStateException(e);}}
    JsonNode get(long who,String path){return call(headers(who),HttpMethod.GET,path,null);}
    JsonNode refund(long who,String key,long amount){var h=headers(who);h.set("Idempotency-Key",key);return call(h,HttpMethod.POST,"/admin/member/"+MEMBER+"/stored-refund",Map.of("refundAmount",amount,"reason","local test"));}
    void ok(JsonNode r){assertEquals(0,r.path("code").asInt(),r.toString());}
    void denied(JsonNode r){assertEquals(2003,r.path("code").asInt(),r.toString());}
    void actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(ALL);UserContext.set(u);}
    long n(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Long.class,M);}
    long balance(){return jdbc.queryForObject("SELECT balance FROM stored_account WHERE member_id=?",Long.class,MEMBER);}

    @Test void ordinaryAllSetAndNoneReceiveOnlyNecessaryProjectionAndSqlNeverJoinsAssets(){
        grant(Set.of("member:view"));
        for(String mode:List.of("ALL","SET","NONE")){
            mode(mode);sqls.clear();var r=get(STAFF,"/admin/member/list?pageSize=1");ok(r);assertEquals(3,r.at("/data/total").asInt());
            var row=r.at("/data/records/0");assertEquals("RESTRICTED",row.path("assetAccess").asText());
            for(String field:List.of("level","levelName","growthTotal","pointBalance","storedBalance","giftBalance"))assertTrue(row.path(field).isNull(),field+row);
            assertFalse(sqls.isEmpty());for(String sql:sqls)for(String table:List.of("point_account","stored_account","member_growth"))assertFalse(sql.contains(table),sql);
            assertEquals("RESTRICTED",row.at("/assetStates/point").asText());
        }
    }
    @Test void noAssetPermissionRejectsEverySensitiveFilterBeforeSqlOrDecrypt(){
        grant(Set.of("member:view"));
        for(String filter:List.of("level=2","pointMin=0","pointMax=250","storedMin=0","storedMax=5000","orderBy=pointBalance","orderBy=storedBalance")){
            sqls.clear();decrypts.set(0);denied(get(STAFF,"/admin/member/list?pageSize=1&"+filter));assertTrue(sqls.isEmpty());assertEquals(0,decrypts.get());
        }
        sqls.clear();denied(get(STAFF,"/admin/member/list?keyword=13800001234"));assertTrue(sqls.isEmpty());
    }
    @Test void phoneOnlyDecryptedWithinReturnedPageAndCorruptIsNotUnbound(){
        grant(Set.of("member:view"));var r=get(STAFF,"/admin/member/list?keyword=Alpha&pageSize=1");ok(r);assertEquals(1,decrypts.get());
        assertEquals("MASKED",r.at("/data/records/0/phoneState").asText());assertEquals("138****1234",r.at("/data/records/0/phoneMasked").asText());assertFalse(r.toString().contains("13800001234"));
        var bad=get(STAFF,"/admin/member/list?keyword=Gamma");ok(bad);assertEquals("UNAVAILABLE",bad.at("/data/records/0/phoneState").asText());
        var no=get(STAFF,"/admin/member/list?keyword=Beta");ok(no);assertEquals("UNBOUND",no.at("/data/records/0/phoneState").asText());
    }
    @Test void explicitAssetPermissionWorksInNoneAndCountsUseSameSensitiveFilter(){
        mode("NONE");var r=get(STAFF,"/admin/member/list?storedMin=9000&orderBy=storedBalance&pageSize=1");ok(r);assertEquals(1,r.at("/data/total").asInt());assertEquals(10000,r.at("/data/records/0/storedBalance").asInt());assertEquals("ALLOWED",r.at("/data/records/0/assetAccess").asText());
        grant(Set.of("member:asset:view"));ok(get(STAFF,"/admin/member/"+MEMBER+"/assets"));denied(get(STAFF,"/admin/member/list"));
    }
    @Test void assetsRequireIndependentActionAndRealTenantMemberWithoutCreatingAccounts(){
        grant(Set.of("member:view","stored:refund"));denied(get(STAFF,"/admin/member/"+MEMBER+"/assets"));grant(Set.of("member:asset:view"));
        for(long id:List.of(FOREIGN,123456789L))assertEquals(404,get(STAFF,"/admin/member/"+id+"/assets").path("code").asInt());
        long p=n("point_account"),g=n("member_growth"),s=n("stored_account");
        for(int i=0;i<2;i++){var empty=get(STAFF,"/admin/member/"+EMPTY+"/assets");ok(empty);assertEquals("ABSENT",empty.at("/data/assetStates/point").asText());assertTrue(empty.at("/data/level").isNull());assertEquals(0,empty.at("/data/point").asInt());}
        assertEquals(p,n("point_account"));assertEquals(g,n("member_growth"));assertEquals(s,n("stored_account"));
        var r=get(STAFF,"/admin/member/"+MEMBER+"/assets");ok(r);assertEquals(10000,r.at("/data/storedBalance").asInt());assertEquals(200,r.at("/data/frozenPrincipal").asInt());
    }
    @Test void legacyManualAndUnscopedFlowClosedEvenForSuperAndZeroDelta(){
        for(String suffix:List.of("adjust-point","adjust-growth","adjust-stored"))denied(call(headers(ROOT),HttpMethod.POST,"/admin/member/"+MEMBER+"/"+suffix,Map.of("delta",0,"amount",100,"accountType",1,"confirm",true,"approverId",STAFF)));
        denied(get(ROOT,"/admin/member/"+MEMBER+"/growth-flow"));actor(ROOT);
        assertEquals(2003,assertThrows(BizException.class,()->points.adjust(MEMBER,0,"zero")).getCode());assertEquals(2003,assertThrows(BizException.class,()->growth.adjust(MEMBER,10,"manual")).getCode());
        assertEquals(2003,assertThrows(BizException.class,()->adjust.adjust(MEMBER,new StoredAdjustService.AdjustRequest(1,100L,"reason",true,STAFF,null))).getCode());assertEquals(10000,balance());assertEquals(0,n("stored_flow"));
    }
    @Test void rawAuditNeverSelectedOrReturnedAndIndependentAllQualificationRequired(){
        grant(Set.of("account:manage"));denied(get(STAFF,"/admin/operation-log"));grant(Set.of("audit:tenant:view"));
        for(String mode:List.of("SET","NONE")){mode(mode);denied(get(STAFF,"/admin/operation-log"));}
        mode("ALL");sqls.clear();var r=get(STAFF,"/admin/operation-log");ok(r);assertEquals(2,r.at("/data/total").asInt());assertEquals("OTHER",r.at("/data/records/0/module").asText());
        for(String canary:List.of("secret-before","secret-after","private-ip","RAW_MODULE_CANARY","RAW_ACTION_CANARY","RAW_TARGET_CANARY","beforeJson","afterJson"))assertFalse(r.toString().contains(canary));
        assertFalse(sqls.isEmpty());for(String sql:sqls){assertFalse(sql.contains("before_json"));assertFalse(sql.contains("after_json"));assertFalse(sql.matches(".*[, ]ip[, ].*"));}
        sqls.clear();assertEquals(1000,get(STAFF,"/admin/operation-log?module=RAW_MODULE_CANARY").path("code").asInt());assertTrue(sqls.isEmpty());
    }
    @Test void storedRefundUsesBothActionsAllAndActorThenAccountLock(){
        for(Set<String> p:List.of(Set.of("stored:refund"),Set.of("member:asset:view"))){grant(p);denied(refund(STAFF,"deny",1000));}
        grant(ALL);mode("SET");denied(refund(STAFF,"deny",1000));mode("ALL");var r=refund(STAFF,"accepted",1000);ok(r);assertEquals("CHANNEL_ACCEPTED",r.at("/data/state").asText());assertEquals(9000,balance());assertEquals(1,gatewayCalls.get());
        var q=get(STAFF,"/admin/member/"+MEMBER+"/stored-refund/result?requestId=accepted");ok(q);assertEquals(r.at("/data/createdAt"),q.at("/data/createdAt"));assertEquals(1,gatewayCalls.get());
    }
    @Test void cachedRefundReadsCurrentStateAndRechecksRevocationWithoutNewMoneyMovement(){
        var r=refund(STAFF,"replay",1000);ok(r);String no=r.at("/data/refundNo").asText();
        jdbc.update("UPDATE stored_refund_order SET status=2,fail_reason='raw-provider-canary' WHERE refund_no=?",no);
        var replay=refund(STAFF,"replay",1000);ok(replay);assertEquals("FAILED",replay.at("/data/state").asText());assertFalse(replay.toString().contains("canary"));assertEquals(1,gatewayCalls.get());assertEquals(9000,balance());
        var changed=refund(STAFF,"replay",1100);assertEquals(1000,changed.path("code").asInt());assertTrue(changed.path("msg").asText().contains("保留原键"));assertFalse(changed.path("msg").asText().contains("更换幂等键"));grant(Set.of("stored:refund"));denied(refund(STAFF,"replay",1000));denied(get(STAFF,"/admin/member/"+MEMBER+"/stored-refund/result?requestId=replay"));
    }
    @Test void unknownQueryIsReadOnlyAndSystemRetryRemainsPossibleAfterStaffRevocation(){
        fail.set(true);var r=refund(STAFF,"unknown",1000);ok(r);assertEquals("PROCESSING",r.at("/data/state").asText());assertEquals(1,gatewayCalls.get());
        ok(get(STAFF,"/admin/member/"+MEMBER+"/stored-refund/result?requestId=unknown"));assertEquals(1,gatewayCalls.get());
        grant(Set.of("member:view"));TenantContext.setTenantId(M);UserContext.clear();stored.retryStuckStored(java.time.LocalDateTime.now().plusDays(1));assertEquals(2,gatewayCalls.get());assertEquals(9000,balance());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE merchant_id=?",Integer.class,M));
    }
    @Test void externalCallReleasesActorLockRevocationCommitsAndFinalResponseDenied()throws Exception {
        entered=new CountDownLatch(1);release=new CountDownLatch(1);block.set(true);var pool=Executors.newSingleThreadExecutor();
        try{var f=pool.submit(()->refund(STAFF,"revoke",1000));assertTrue(entered.await(10,TimeUnit.SECONDS));
            try(var c=datasource.getConnection()){c.setAutoCommit(false);try(var st=c.createStatement()){st.execute("SET innodb_lock_wait_timeout=2");st.executeUpdate("UPDATE admin_user SET status=0 WHERE id="+STAFF);}c.commit();}
            release.countDown();var response=f.get(10,TimeUnit.SECONDS);assertEquals(2001,response.path("code").asInt(),response.toString());
            assertEquals(9000,balance());assertEquals(1,jdbc.queryForObject("SELECT status FROM stored_refund_order WHERE merchant_id=?",Integer.class,M));
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void originalResultCannotCrossMemberOrTenantAndMissingNeverCallsGateway(){
        ok(refund(STAFF,"query",1000));int calls=gatewayCalls.get();
        assertEquals(404,get(STAFF,"/admin/member/"+EMPTY+"/stored-refund/result?requestId=query").path("code").asInt());
        assertEquals(404,get(STAFF,"/admin/member/"+FOREIGN+"/stored-refund/result?requestId=query").path("code").asInt());
        assertEquals(404,get(STAFF,"/admin/member/"+MEMBER+"/stored-refund/result?requestId=missing").path("code").asInt());assertEquals(calls,gatewayCalls.get());
    }
    @Test void presentAccountWithUnavailableFieldReturnsNullInsteadOfZeroOrServerError(){
        nullAssets.set(true);
        var result=get(STAFF,"/admin/member/"+MEMBER+"/assets");ok(result);
        assertTrue(result.at("/data/point").isNull());assertEquals("UNAVAILABLE",result.at("/data/assetStates/point").asText());
        var list=get(STAFF,"/admin/member/list?keyword=Alpha");ok(list);assertTrue(list.at("/data/records/0/growthTotal").isNull());assertEquals("UNAVAILABLE",list.at("/data/records/0/assetStates/growth").asText());
    }

    @Test void numericNicknameIsSearchableAndLongKeywordHasParameterError(){
        jdbc.update("UPDATE member SET nickname='12345' WHERE id=?",EMPTY);
        grant(Set.of("member:view"));var result=get(STAFF,"/admin/member/list?keyword=12345");ok(result);assertEquals(1,result.at("/data/total").asInt());
        assertEquals(1000,get(STAFF,"/admin/member/list?keyword="+"x".repeat(65)).path("code").asInt());
    }

    @Test void revokedBetweenInitialReadAndActorLockNeverPreparesMoney()throws Exception {
        beforeActor=new CountDownLatch(1);continueActor=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try(var connection=datasource.getConnection()){
            connection.setAutoCommit(false);try(var update=connection.prepareStatement("UPDATE admin_user SET status=0 WHERE id=?")){update.setLong(1,STAFF);update.executeUpdate();}
            var f=pool.submit(()->refund(STAFF,"before-lock",1000));assertTrue(beforeActor.await(10,TimeUnit.SECONDS));
            continueActor.countDown();assertThrows(TimeoutException.class,()->f.get(250,TimeUnit.MILLISECONDS),"request must wait on held actor row");connection.commit();
            assertEquals(2001,f.get(10,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(10000,balance());assertEquals(0,n("stored_refund_order"));assertEquals(0,n("stored_flow"));assertEquals(0,gatewayCalls.get());
        }finally{continueActor.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));beforeActor=null;}
    }
    @Test void legacyNullOperatorResumesOriginalPlanWithoutInventingAuthorOrDoubleDeducting(){
        fail.set(true);var initial=refund(STAFF,"legacy-null",1000);ok(initial);String no=initial.at("/data/refundNo").asText();
        jdbc.update("UPDATE stored_refund_order SET operator_id=NULL WHERE refund_no=?",no);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",M);jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id=?",M);
        assertEquals(1000,refund(STAFF,"legacy-null",1100).path("code").asInt());assertEquals(1,gatewayCalls.get());
        var resumed=refund(STAFF,"legacy-null",1000);ok(resumed);assertEquals("CHANNEL_ACCEPTED",resumed.at("/data/state").asText());
        assertEquals(no,resumed.at("/data/refundNo").asText());assertEquals(9000,balance());assertEquals(1,n("stored_refund_order"));assertEquals(1,n("stored_flow"));
        assertNull(jdbc.queryForObject("SELECT operator_id FROM stored_refund_order WHERE refund_no=?",Long.class,no));
        assertEquals(2,gatewayCalls.get());
    }
    @Test void knownOriginalOperatorCannotBeReplacedDuringPlanResume(){
        fail.set(true);ok(refund(STAFF,"known-actor",1000));
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id=?",M);jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id=?",M);
        assertEquals(1000,refund(ROOT,"known-actor",1000).path("code").asInt());assertEquals(1,gatewayCalls.get());assertEquals(9000,balance());
        assertEquals(STAFF,jdbc.queryForObject("SELECT operator_id FROM stored_refund_order WHERE merchant_id=?",Long.class,M));
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"commit","commit-only"})
    void historicalCommitReplayReturnsCurrentReceiptAndMismatchKeepsOriginalKey(String mode){
        var first=refund(STAFF,"commit-current",1000);ok(first);String key="stored:refund:"+M+":commit-current";
        jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,request_hash,result_json,expire_at) SELECT ?,idempotent_key,merchant_id,biz_type,request_hash,result_json,expire_at FROM idempotent_record WHERE idempotent_key=?",M+90,key);
        if(mode.equals("commit-only"))jdbc.update("DELETE FROM idempotent_record WHERE idempotent_key=?",key);
        else jdbc.update("UPDATE idempotent_record SET result_json=NULL WHERE idempotent_key=?",key);
        jdbc.update("UPDATE stored_refund_order SET status=2 WHERE merchant_id=?",M);
        var changed=refund(STAFF,"commit-current",1100);assertEquals(1000,changed.path("code").asInt());assertTrue(changed.path("msg").asText().contains("保留原键"));
        var replay=refund(STAFF,"commit-current",1000);ok(replay);assertEquals("FAILED",replay.at("/data/state").asText());assertEquals(1,gatewayCalls.get());assertEquals(9000,balance());
    }

}
