package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.dining.saas.module.merchant.service.OpeningProfileService;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** COV01-A uses actual JDBC writes and commits; hooks only inject a fault after a real statement. */
@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProfileOwnerTest extends OpeningWriterW3Fixture {
    static final long OWNER=M+80;
    @Autowired OpeningProfileService profiles;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch syntheticLaunch;
    /** The parent fixture already installed its MENU session; replace it by one session carrying MENU and PROFILE save. */
    @BeforeEach void attachSyntheticDeployment(){closeLaunch();syntheticLaunch=com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,java.util.List.of("OpeningProfileService.save"));}
    @AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}
    @BeforeEach void owner(){
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'cov01-owner','unused',0,1,'ALL')",OWNER,M);
    }
    OpeningProfileInput intent(String key,long version){
        var body=json.createObjectNode().put("contractVersion",1).put("requestId",key).put("reason","维护开业资料")
                .put("expectedProfileVersion",Long.toString(version)).put("openingOwnerId",Long.toString(OWNER)).put("fulfillmentMode","KDS");
        return OpeningProfileInput.parse(body.toString(),null);
    }
    JsonNode save(){return profiles.save(S,intent("owner-test",0));}
    void rejectedWithoutWrites(int expectedCode,Runnable command){
        var before=snapshot();Throwable error=null;
        try{command.run();}catch(Throwable ex){error=ex;}
        OpeningWriterW1aTest.afterSql=null;
        var actual=error;
        assertAll(()->{assertInstanceOf(BizException.class,actual);assertEquals(expectedCode,((BizException)actual).getCode());},
                ()->assertEquals(before,snapshot(),"all owned tenant tables must roll back"));
    }
    @Test void sourceTailFollowsProfileReceiptAuditAndAllFreshReads(){
        OpeningWriterW1aTest.tracing=true;save();OpeningWriterW1aTest.tracing=false;
        var sql=OpeningWriterW1aTest.SQL;boolean tail=false;int sourceCount=0;
        for(String line:sql){if(line.contains("opening_source_revision")&&line.contains(" FOR ")){tail=true;sourceCount++;}if(tail)assertTrue(line.contains("opening_source_revision"),line);}
        assertTrue(sourceCount>0);assertEquals(Map.of("SHOP:"+S+":FULFILLMENT",1L,"SHOP:"+S+":OWNER",1L),sources());
    }
    @ParameterizedTest @ValueSource(strings={"profile","receipt","audit","audit-null","extra-profile","extra-request","extra-audit","owner","merchant","shop","raw-scope"})
    void freshProjectionRejectsAnUndeclaredDatabaseDelta(String kind){
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            switch(kind){
                case "profile"->jdbc.update("UPDATE shop_opening_profile SET fulfillment_mode='PRINT' WHERE merchant_id=?",M);
                case "receipt"->jdbc.update("UPDATE opening_request SET resource_version=9 WHERE merchant_id=?",M);
                case "audit"->jdbc.update("UPDATE admin_operation_log SET target_id=? WHERE merchant_id=?",T,M);
                case "audit-null"->jdbc.update("UPDATE admin_operation_log SET before_json='{}',ip='127.0.0.7' WHERE merchant_id=?",M);
                case "extra-profile"->jdbc.update("INSERT INTO shop_opening_profile(id,merchant_id,shop_id,version,updated_by,created_at,updated_at) VALUES(?,?,?,?,?,NOW(3),NOW(3))",M+90,M,T,1,A);
                case "extra-request"->jdbc.update("INSERT INTO opening_request SELECT id+100,merchant_id,actor_type,actor_id,shop_id,operation,'extra-owner-request',payload_hash,contract_version,input_json,resource_id,resource_version,result_json,result_hash,completed_at FROM opening_request WHERE merchant_id=?",M);
                case "extra-audit"->jdbc.update("INSERT INTO admin_operation_log SELECT id+100,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip,created_at,updated_at FROM admin_operation_log WHERE merchant_id=?",M);
                case "owner"->jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",OWNER);
                case "merchant"->jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
                case "shop"->jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",OTHER,S);
                case "raw-scope"->jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+91,M,A,S);
            }
        }};
        rejectedWithoutWrites(3013,this::save);assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"imp","permissions","super","scope"})
    void sourceTailCannotChangeAnyCapturedIdentityClaim(String kind){
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            var u=UserContext.get();switch(kind){case "imp"->u.setImpersonate(true);case "permissions"->u.setPermissions(Set.of("unexpected:permission"));case "super"->u.setSuperAdmin(false);case "scope"->u.setShopScope(new ShopScope(ShopScope.Mode.NONE,Set.of(),999));}
        }};
        rejectedWithoutWrites(2001,this::save);assertTrue(hit.get());
    }
    @Test void impersonatedAdminAtEntryCannotSave(){UserContext.get().setImpersonate(true);rejectedWithoutWrites(2001,this::save);}
    @Test void principalMutationAfterMerchantLockCannotBeNormalizedAway(){
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("FROM merchant")&&sql.contains("FOR UPDATE")&&hit.compareAndSet(false,true))UserContext.get().setImpersonate(true);};
        rejectedWithoutWrites(2001,this::save);assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"backward","throws","negative","year10000"})
    void invalidClockAfterRealSourceWriteRollsBackAllBusinessRows(String kind){
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            switch(kind){case "backward"->OpeningWriterW1aTest.NOW.decrementAndGet();case "throws"->OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("injected clock failure");case "negative"->OpeningWriterW1aTest.NOW.set(-1);case "year10000"->OpeningWriterW1aTest.NOW.set(253402300800000L);}
        }};
        rejectedWithoutWrites(3013,this::save);assertTrue(hit.get());
    }
    @Test void swallowedNestedWriterStillPoisonsTheOriginalProfileOwner(){
        var hit=new AtomicBoolean();var caught=new AtomicBoolean();var before=snapshot();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            try{dishes.changePrice(DISH,777L,null);}catch(IllegalStateException ex){caught.set(true);}
        }};
        Throwable error=null;try{save();}catch(Throwable ex){error=ex;}OpeningWriterW1aTest.afterSql=null;
        var result=error;assertAll(()->assertNotNull(result),()->assertTrue(hit.get()&&caught.get()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"throws","negative","backward"})
    void oldSuccessfulKeyDoesNotDependOnCurrentClockOrOwnerEligibility(String kind){
        var first=save();jdbc.update("DELETE FROM admin_user WHERE id=?",OWNER);var before=snapshot();
        switch(kind){case "throws"->OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("bad clock on replay");case "negative"->OpeningWriterW1aTest.NOW.set(-1);case "backward"->{var n=new java.util.concurrent.atomic.AtomicLong(100);OpeningWriterW1aTest.CLOCK_SEQUENCE=n::getAndDecrement;}}
        var replay=save();assertTrue(replay.path("replayed").asBoolean());assertEquals(first.path("result"),replay.path("result"));assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"throws","negative","year10000"})
    void aNewIntentRejectsAnInvalidEntryClockWithoutWriting(String kind){
        switch(kind){case "throws"->OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("bad entry clock");case "negative"->OpeningWriterW1aTest.NOW.set(-1);case "year10000"->OpeningWriterW1aTest.NOW.set(253402300800000L);}
        rejectedWithoutWrites(3013,this::save);
    }
    @Test void anObservedClockFailureStaysRejectedAfterClockRecovers(){
        var hit=new AtomicBoolean();var recovered=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{
            if(sql.contains("FROM merchant")&&sql.contains("FOR UPDATE")&&hit.compareAndSet(false,true))OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("temporary lock-wait clock failure");
            else if(hit.get()&&sql.contains("FROM admin_user")&&sql.contains("FOR UPDATE")){OpeningWriterW1aTest.CLOCK_FAILURE=null;recovered.set(true);}
        };
        rejectedWithoutWrites(3013,this::save);assertTrue(hit.get()&&recovered.get());
    }
    @Test void replacingRawAuthorizationLinkIdsCannotHideBehindTheSamePermissionSet(){
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'COV01_ROLE','Profile test')",M+92,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+93,M,A,M+92);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='account:manage'",M+94,M,M+92);
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))jdbc.update("UPDATE admin_user_role SET id=? WHERE id=?",M+95,M+93);};
        rejectedWithoutWrites(3013,this::save);assertTrue(hit.get());
    }
    @Test void exactSameValueNewIntentAndClearIntentBothAdvanceOnlyTwoSources(){
        save();assertFalse(profiles.save(S,intent("second",1)).path("replayed").asBoolean());
        var clear=new OpeningProfileInput("clear","清空资料",2,null,null);profiles.save(S,clear);
        assertEquals(Map.of("SHOP:"+S+":FULFILLMENT",3L,"SHOP:"+S+":OWNER",3L),sources());
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE merchant_id=?",Integer.class,M));
    }
    @Test void ownerScopeCapturedForEligibilityCannotBeReplacedBeforeRawSnapshot(){
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",OWNER);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+96,M,OWNER,S);
        var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=sql->{if(sql.toLowerCase().contains("from admin_user_shop")&&sql.contains("FOR SHARE")&&hit.compareAndSet(false,true))
            jdbc.update("UPDATE admin_user_shop SET shop_id=? WHERE id=?",T,M+96);};
        rejectedWithoutWrites(3013,this::save);assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"snapshot:mode","snapshot:owner","snapshot:updater","snapshot:time",
            "locked:mode","locked:owner","locked:updater","locked:time",
            "audit:mode","audit:owner","audit:updater","audit:time"})
    void capturedProfileCannotBeSilentlyOverwrittenAfterAnObservedChange(String scenario){
        save();var hit=new AtomicBoolean();String[] parts=scenario.split(":");
        OpeningWriterW1aTest.afterSql=sql->{
            boolean point=switch(parts[0]){
                case "snapshot"->sql.startsWith("SELECT ")&&sql.contains("FROM shop_opening_profile")&&sql.contains("ORDER BY id");
                case "locked"->sql.startsWith("SELECT ")&&sql.contains("FROM shop_opening_profile")&&sql.contains("FOR UPDATE");
                default->sql.startsWith("SELECT ")&&sql.contains("FROM admin_operation_log")&&sql.contains("ORDER BY id");
            };
            if(point&&hit.compareAndSet(false,true)){
                String change=switch(parts[1]){case "mode"->"fulfillment_mode='PRINT'";case "owner"->"opening_owner_id=NULL";case "updater"->"updated_by="+OWNER;default->"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)";};
                jdbc.update("UPDATE shop_opening_profile SET "+change+" WHERE merchant_id=? AND shop_id=?",M,S);
            }
        };
        rejectedWithoutWrites(3013,()->profiles.save(S,intent("after-observed-change",1)));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"actor-null","actor-zero","tenant-null","tenant-zero","tenant-context"})
    void invalidAdminCoreIdentityAtEntryIsUnauthorized(String kind){
        var u=UserContext.get();switch(kind){case "actor-null"->u.setUserId(null);case "actor-zero"->u.setUserId(0L);case "tenant-null"->u.setMerchantId(null);case "tenant-zero"->u.setMerchantId(0L);case "tenant-context"->com.dining.saas.tenant.TenantContext.clear();}
        rejectedWithoutWrites(2001,this::save);
    }
}
