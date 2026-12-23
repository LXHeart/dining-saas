package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class EntitlementLegacyCommercialTest {
    static final long M=998417800L,P=M+1,BILL=M+2,ROLE=M+3,PLAT=M+4;
    static final String CODE="LOCAL_B3_LEGACY",NAME="LOCAL_B3_DRAFT";
    @Autowired JdbcTemplate jdbc; @Autowired PlatformMerchantService merchants; @Autowired PlatformPlanService plans;
    @Autowired PlatformBillingService bills; @Autowired TestRestTemplate http; @Autowired JwtUtil jwt; @Autowired ObjectMapper json;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @BeforeEach void setup(){
        clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status,plan_code,expire_at) VALUES(?,'LOCAL_B3_M','B3 fixture',1,?,'2026-12-01 00:00:00')",M,CODE);
        jdbc.update("INSERT INTO saas_package(id,package_code,name,price_amount,period_month) VALUES(?,?,'Local legacy package',12345,12)",P,CODE);
        jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version) VALUES(?,0)",M);
        jdbc.update("INSERT INTO merchant_feature(id,merchant_id,feature_code,enabled) VALUES(?,?,'stored_card',0)",M+10,M);
        jdbc.update("INSERT INTO platform_user(id,username,password_hash,status) VALUES(?,'b3-platform','unused',1)",PLAT);
        jdbc.update("INSERT INTO platform_role(id,role_code,name,is_super) VALUES(?,'LOCAL_B3_ROLE','B3',1)",ROLE);
        jdbc.update("INSERT INTO platform_user_role(id,user_id,role_id) VALUES(?,?,?)",ROLE+10,PLAT,ROLE);
        CurrentUser user=new CurrentUser();user.setUserId(PLAT);user.setTokenType(TokenType.PLATFORM);user.setSuperAdmin(true);user.setTokenVersion(0);UserContext.set(user);
        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);
    }
    @AfterEach void clear(){
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        UserContext.clear();TenantContext.clear();
        List<Long> ids=new ArrayList<>(jdbc.queryForList("SELECT id FROM merchant WHERE name=?",Long.class,NAME));ids.add(M);
        for(long id:ids){for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",id);jdbc.update("DELETE FROM merchant WHERE id=?",id);}
        jdbc.update("DELETE FROM saas_package WHERE id=?",P);jdbc.update("DELETE FROM platform_operation_log WHERE user_id=?",PLAT);
        jdbc.update("DELETE FROM platform_user_role WHERE user_id=?",PLAT);jdbc.update("DELETE FROM platform_role WHERE id=?",ROLE);jdbc.update("DELETE FROM platform_user WHERE id=?",PLAT);
    }
    void denied(Runnable action){assertEquals(3013,assertThrows(BizException.class,action::run).getCode());}
    @Test void legacyCommercialServicesRefuseBeforeAnyWrite(){
        var merchant=jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M);var plan=jdbc.queryForMap("SELECT * FROM saas_package WHERE id=?",P);var features=jdbc.queryForList("SELECT * FROM merchant_feature WHERE merchant_id=?",M);
        assertAll(()->denied(()->merchants.changePlan(M,"pro",24,"local")),()->denied(()->plans.updateFeatures(M,List.of(new PlatformPlanService.FeatureItem("stored_card",true)),"local")),()->denied(()->plans.update(CODE,new PlatformPlanService.PackageUpdate("changed",999L,1,9,9,"{}",1),"local")));
        assertEquals(merchant,jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M));assertEquals(plan,jdbc.queryForMap("SELECT * FROM saas_package WHERE id=?",P));assertEquals(features,jdbc.queryForList("SELECT * FROM merchant_feature WHERE merchant_id=?",M));
    }
    @Test void oldMonthsOnboardCannotCreateMerchantOrGrant(){
        denied(()->merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,"B3","local","owner","Local-test-2026!",CODE,12),"local"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE name=?",Integer.class,NAME));
    }
    @Test void newDraftHttpCreatesOnlyTenantOwnerAndEmptyGuard(){
        var result=send("/platform/merchant/onboard",HttpMethod.POST,draft().toString(),headers());assertEquals(0,result.path("code").asInt(),result.toString());
        var data=result.path("data");long id=data.path("id").asLong();assertEquals(2,data.path("status").asInt());assertTrue(data.path("expireAt").isNull());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND is_super=1 AND scope_mode='ALL'",Integer.class,id));
        var guard=jdbc.queryForMap("SELECT version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",id);assertEquals(0L,((Number)guard.get("version")).longValue());assertNull(guard.get("current_subscription_id"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_subscription_revision WHERE merchant_id=?",Integer.class,id));
        merchants.enable(id,"local");assertNull(jdbc.queryForObject("SELECT expire_at FROM merchant WHERE id=?",java.sql.Timestamp.class,id));assertNull(jdbc.queryForMap("SELECT current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",id).get("current_subscription_id"));
    }
    com.fasterxml.jackson.databind.node.ObjectNode draft(){return json.createObjectNode().put("name",NAME).put("adminUsername","owner").put("adminPassword","Local-test-2026!").put("contractMode","DRAFT_ONLY");}
    @Test void draftRejectsEveryClientCommercialFieldIncludingExplicitNull(){
        for(String field:List.of("months","serviceStart","serviceEnd","expireAt","price","grant","grants","subscription","currentSubscriptionId")){
            var body=draft().putNull(field);var result=send("/platform/merchant/onboard",HttpMethod.POST,body.toString(),headers());assertEquals(3013,result.path("code").asInt(),field+result);
        }
        for(String mode:List.of("","ACTIVE","draft_only")){var result=send("/platform/merchant/onboard",HttpMethod.POST,draft().put("contractMode",mode).toString(),headers());assertEquals(3013,result.path("code").asInt());}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE name=?",Integer.class,NAME));
    }
    @Test void historicalCommercialHttpWritesAllReturnUnavailableAndKeepRows(){
        var snapshot=jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M);
        for(var entry:Map.of("/platform/merchant/"+M+"/plan","{\"packageCode\":\"pro\",\"months\":12}","/platform/merchant/"+M+"/features","{\"features\":[{\"featureCode\":\"stored_card\",\"enabled\":true}]}","/platform/plan/"+CODE,"{\"priceAmount\":1}","/platform/bill/generate","{\"month\":\"2031-04\"}").entrySet()){
            var method=entry.getKey().endsWith("/features")||entry.getKey().startsWith("/platform/plan/")?HttpMethod.PUT:HttpMethod.POST;
            assertEquals(3013,send(entry.getKey(),method,entry.getValue(),headers()).path("code").asInt(),entry.getKey());
        }
        assertEquals(snapshot,jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM platform_bill WHERE merchant_id=?",Integer.class,M));
    }
    @Test void successfulLegacyCacheAndCommitCannotReplayGeneratedBills() throws Exception {
        String key="platform:bill:generate:0:LOCAL-B3-CACHED";var h=headers();h.set("Idempotency-Key","LOCAL-B3-CACHED");h.set("X-Forwarded-For","127.0.0.1");
        String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(("u="+PLAT+";:2031-04:127.0.0.1").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        try {
            for(String table:List.of("idempotent_record","idempotent_commit")){
                jdbc.update("INSERT INTO "+table+"(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,?,0,'platform:bill:generate',?,?,NOW()+INTERVAL 1 DAY)",M+20,key,"{\"month\":\"2031-04\",\"created\":1,\"skipped\":0,\"failed\":0}",hash);
                var before=jdbc.queryForMap("SELECT * FROM "+table+" WHERE id=?",M+20);
                assertEquals(3013,send("/platform/bill/generate",HttpMethod.POST,"{\"month\":\"2031-04\"}",h).path("code").asInt());
                assertEquals(before,jdbc.queryForMap("SELECT * FROM "+table+" WHERE id=?",M+20));jdbc.update("DELETE FROM "+table+" WHERE id=?",M+20);
            }
        } finally {for(String table:List.of("idempotent_record","idempotent_commit"))jdbc.update("DELETE FROM "+table+" WHERE idempotent_key=?",key);}
        denied(()->bills.generate("2031-04","local"));
    }
    @Test void historicalMarkPaidAndQueriesDoNotCreateServicePeriod(){
        jdbc.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,package_code,amount,status) VALUES(?,'LOCAL_B3_BILL',?,'2031-04',?,12345,0)",BILL,M,CODE);
        var merchant=jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M);assertEquals(1,bills.list("2031-04",M,null,1,20).getRecords().size());
        bills.markPaid(BILL,"local synthetic historical receipt","local");assertEquals(12345L,jdbc.queryForObject("SELECT amount FROM platform_bill WHERE id=?",Long.class,BILL));assertEquals(1,jdbc.queryForObject("SELECT status FROM platform_bill WHERE id=?",Integer.class,BILL));
        assertEquals(merchant,jdbc.queryForMap("SELECT * FROM merchant WHERE id=?",M));assertNull(jdbc.queryForMap("SELECT current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",M).get("current_subscription_id"));
        assertEquals(1,plans.featuresOf(M).size());assertTrue(plans.list().stream().anyMatch(p->CODE.equals(p.getPackageCode())));
    }
    @Test void failedBootstrapAdminInsertRollsBackTenantAndGuard(){
        long guards=jdbc.queryForObject("SELECT COUNT(*) FROM merchant_entitlement_guard",Long.class);
        assertThrows(Exception.class,()->merchants.onboard(new PlatformMerchantService.OnboardRequest(NAME,"B3","local","x".repeat(300),"Local-test-2026!",null,null,"DRAFT_ONLY"),"local"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE name=?",Integer.class,NAME));assertEquals(guards,jdbc.queryForObject("SELECT COUNT(*) FROM merchant_entitlement_guard",Long.class));
    }
    HttpHeaders headers(){var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.setBearerAuth(jwt.generate(PLAT,TokenType.PLATFORM,null,true,Set.of("ALL"),false,0,0));return h;}
    JsonNode send(String path,HttpMethod method,String body,HttpHeaders h){try{return json.readTree(http.exchange(path,method,new HttpEntity<>(body,h),String.class).getBody());}catch(Exception e){throw new IllegalStateException(e);}}
}
