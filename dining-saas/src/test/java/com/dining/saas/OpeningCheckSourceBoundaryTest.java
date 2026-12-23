package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningCheckInput;
import com.dining.saas.module.merchant.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCheckSourceBoundaryTest extends OpeningWriterW3Fixture {
    @Autowired OpeningCheckService checks;
    @Autowired OpeningSourceTx source;
    /** CHECK/MATERIAL are gated entries: the single session carries them next to the MENU commands of the parent fixture. */
    OpeningCheckSyntheticLaunch checkLaunch;
    @BeforeEach void attachCheckDeployment(){closeLaunch();checkLaunch=OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,OpeningMenuSyntheticLaunch.ENTRY_SCOPE,OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @AfterEach void detachCheckDeployment(){if(checkLaunch!=null){checkLaunch.close();checkLaunch=null;}}
    OpeningCheckInput input(String operation){return new OpeningCheckInput(operation,"exact-tail","验证来源尾边界",operation.equals("CHECK_RUN")?0L:null,operation.equals("CHECK_RUN")?null:"APP_SUBJECT",operation.equals("CHECK_RUN")?null:"LOCAL-COV01",null,source.read(M,S,operation.equals("CHECK_RUN")?OpeningCheckInput.ALL:OpeningCheckInput.domains("APP_SUBJECT"),true));}
    void seed(String domain,long revision){jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,?,?,?)",M,S,domain,revision,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()));}
    void rejected(int expected,Runnable action){var before=snapshot();Throwable e=null;try{action.run();}catch(Throwable ex){e=ex;}OpeningWriterW1aTest.afterSql=null;var actual=e;assertAll(()->{assertInstanceOf(BizException.class,actual);assertEquals(expected,((BizException)actual).getCode());},()->assertEquals(before,snapshot()));}
    @ParameterizedTest @ValueSource(strings={"revision","time"})
    void existingMaterialSourceActualUpdateIsVerified(String field){
        seed("MATERIAL",4);var intent=input("MATERIAL_ADD");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE opening_source_revision SET revision=revision+1")&&hit.compareAndSet(false,true))jdbc.update("UPDATE opening_source_revision SET "+(field.equals("revision")?"revision=6":"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)")+" WHERE merchant_id=? AND domain='MATERIAL'",M);};
        rejected(3013,()->checks.save(S,intent));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"revision","time","missing","appeared"})
    void readOnlySourcePostStateIsCheckedAtTheExactTail(String field){
        if(!field.equals("appeared"))seed("CALENDAR",2);var intent=input("CHECK_RUN");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT revision,updated_at FROM opening_source_revision")&&sql.endsWith("FOR SHARE")&&hit.compareAndSet(false,true)){
            if(field.equals("appeared"))seed("CALENDAR",1);
            else if(field.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='CALENDAR'",M);
            else jdbc.update("UPDATE opening_source_revision SET "+(field.equals("revision")?"revision=3":"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)")+" WHERE merchant_id=? AND domain='CALENDAR'",M);
        }};
        rejected(field.equals("appeared")?3014:3013,()->checks.save(S,intent));assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"CHECK_RUN","MATERIAL_ADD"})
    void largestValidMaterialSourceCanOnlyBeFenced(String operation){
        seed("MATERIAL",Long.MAX_VALUE-1);var intent=input(operation);
        if(operation.equals("MATERIAL_ADD"))rejected(3014,()->checks.save(S,intent));
        else {var before=sources();assertFalse(checks.save(S,intent).path("replayed").asBoolean());assertEquals(before,sources());}
    }
    @Test void expiredRealTransactionBudgetRollsBackAndReleasesOwner(){
        var intent=input("MATERIAL_ADD");var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO admin_operation_log")&&hit.compareAndSet(false,true))try{Thread.sleep(10100);}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new RuntimeException(ex);}};
        Throwable e=null;try{checks.save(S,intent);}catch(Throwable ex){e=ex;}OpeningWriterW1aTest.afterSql=null;var actual=e;assertAll(()->assertNotNull(actual),()->assertTrue(hit.get()),()->assertEquals(before,snapshot()));assertFalse(checks.save(S,intent).path("replayed").asBoolean());
    }
}
