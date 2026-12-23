package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningCheckInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Faults run after real JDBC statements; assertions include committed database state. */
@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCheckOwnerTest extends OpeningWriterW3Fixture {
    @Autowired OpeningCheckService checks;
    @Autowired OpeningSourceTx source;
    /** CHECK/MATERIAL are gated entries: the single session carries them next to the MENU commands of the parent fixture. */
    OpeningCheckSyntheticLaunch checkLaunch;
    @BeforeEach void attachCheckDeployment(){closeLaunch();checkLaunch=OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,OpeningMenuSyntheticLaunch.ENTRY_SCOPE,OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @AfterEach void detachCheckDeployment(){if(checkLaunch!=null){checkLaunch.close();checkLaunch=null;}}
    OpeningCheckInput intent(String operation,String key){
        boolean check=operation.equals("CHECK_RUN");String code=check?null:"APP_SUBJECT";
        return new OpeningCheckInput(operation,key,"保存检查依据",check?0L:null,code,check?null:"TEST-COV01-B",null,
                source.read(M,S,check?OpeningCheckInput.ALL:OpeningCheckInput.domains(code),true));
    }
    void rejected(int code,Runnable action){
        var before=snapshot();Throwable error=null;try{action.run();}catch(Throwable e){error=e;}OpeningWriterW1aTest.afterSql=null;var actual=error;
        assertAll(()->{assertInstanceOf(BizException.class,actual);assertEquals(code,((BizException)actual).getCode());},()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void allBusinessWritesAndFreshReadsPrecedeFirstSourceLock(String operation){
        var input=intent(operation,"tail");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        checks.save(S,input);OpeningWriterW1aTest.tracing=false;boolean tail=false;
        for(String sql:OpeningWriterW1aTest.SQL){if(sql.contains("opening_source_revision")&&sql.contains("FOR "))tail=true;if(tail)assertTrue(sql.contains("opening_source_revision"),sql);}
        assertTrue(tail);
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,profile","CHECK_RUN,run","CHECK_RUN,request","CHECK_RUN,audit","CHECK_RUN,scope","CHECK_RUN,menu",
            "MATERIAL_ADD,profile","MATERIAL_ADD,material","MATERIAL_ADD,request","MATERIAL_ADD,audit","MATERIAL_ADD,scope"})
    void undeclaredDatabaseDeltaRollsBackResourceReceiptAndAudit(String operation,String kind){
        var input=intent(operation,"delta");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true)){
            switch(kind){
                case "profile"->jdbc.update("INSERT INTO shop_opening_profile(id,merchant_id,shop_id,version,updated_by,created_at,updated_at) VALUES(?,?,?,?,?,NOW(3),NOW(3))",M+90,M,T,1,A);
                case "run"->jdbc.update("UPDATE shop_opening_check_run SET result_hash=REPEAT('a',64) WHERE merchant_id=?",M);
                case "material"->jdbc.update("UPDATE shop_opening_material SET reference_text='changed' WHERE merchant_id=?",M);
                case "request"->jdbc.update("UPDATE opening_request SET resource_version=9 WHERE merchant_id=?",M);
                case "audit"->jdbc.update("UPDATE admin_operation_log SET before_json='{}',ip='127.0.0.7' WHERE merchant_id=?",M);
                case "scope"->jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+91,M,A,S);
                case "menu"->jdbc.update("UPDATE sku SET id=? WHERE id=?",M+92,SKU);
            }
        }};rejected(3013,()->checks.save(S,input));assertTrue(hit.get());
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,imp","CHECK_RUN,permissions","CHECK_RUN,scope","CHECK_RUN,appid","CHECK_RUN,member",
            "MATERIAL_ADD,imp","MATERIAL_ADD,permissions","MATERIAL_ADD,scope","MATERIAL_ADD,appid","MATERIAL_ADD,member"})
    void sourceTailCannotChangeCapturedIdentity(String operation,String kind){
        var input=intent(operation,"identity");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("opening_source_revision")&&sql.contains("FOR ")&&hit.compareAndSet(false,true)){
            var u=UserContext.get();switch(kind){case "imp"->u.setImpersonate(true);case "permissions"->u.setPermissions(Set.of("changed"));case "scope"->u.setShopScope(new ShopScope(ShopScope.Mode.NONE,Set.of(),999));case "appid"->u.setAppid("changed");case "member"->u.setMemberId(9L);}
        }};rejected(2001,()->checks.save(S,input));assertTrue(hit.get());
    }
    @ParameterizedTest @CsvSource({"CHECK_RUN,throws","CHECK_RUN,negative","CHECK_RUN,backward","MATERIAL_ADD,throws","MATERIAL_ADD,negative","MATERIAL_ADD,backward"})
    void clockFailureAfterSourceLockRollsBackTheWholeCommand(String operation,String kind){
        var input=intent(operation,"clock");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("opening_source_revision")&&sql.contains("FOR ")&&hit.compareAndSet(false,true)){
            switch(kind){case "throws"->OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("source clock failure");case "negative"->OpeningWriterW1aTest.NOW.set(-1);case "backward"->OpeningWriterW1aTest.NOW.decrementAndGet();}
        }};rejected(3013,()->checks.save(S,input));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"revision","time"})
    void sourceTailVerifiesActualMaterialWriteRatherThanPredictedResult(String kind){
        var input=intent("MATERIAL_ADD","source-write");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))
            jdbc.update("UPDATE opening_source_revision SET "+(kind.equals("revision")?"revision=2":"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)")+" WHERE merchant_id=? AND domain='MATERIAL'",M);};
        rejected(3013,()->checks.save(S,input));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void swallowedNestedWriterStillPreventsCommit(String operation){
        var input=intent(operation,"nested");var hit=new AtomicBoolean();var caught=new AtomicBoolean();var before=snapshot();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))try{dishes.changePrice(DISH,777L,null);}catch(IllegalStateException ex){caught.set(true);}};
        Throwable error=null;try{checks.save(S,input);}catch(Throwable ex){error=ex;}OpeningWriterW1aTest.afterSql=null;var actual=error;
        assertAll(()->assertNotNull(actual),()->assertTrue(hit.get()&&caught.get()),()->assertEquals(before,snapshot()));
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void oldSuccessfulKeyIsIndependentOfBrokenCurrentClock(String operation){
        var input=intent(operation,"old");var first=checks.save(S,input);var before=snapshot();
        OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("bad clock on replay");var replay=checks.save(S,input);
        assertTrue(replay.path("replayed").asBoolean());assertEquals(first.path("result"),replay.path("result"));assertEquals(before,snapshot());
    }
}
