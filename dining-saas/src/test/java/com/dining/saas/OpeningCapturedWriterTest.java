package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.merchant.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Real writer transactions: an injected delta follows the first actual business DML. */
@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCapturedWriterTest extends OpeningWriterW3Fixture {
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch syntheticLaunch;
    @org.junit.jupiter.api.BeforeEach void attachSyntheticDeployment(){
        closeLaunch();
        var extra=new java.util.ArrayList<>(com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.ENTRY_SCOPE);extra.add("OpeningProfileService.save");
        syntheticLaunch=com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,extra,com.dining.saas.module.merchant.service.OpeningCheckSyntheticLaunch.PROFILE_HISTORY);}
    @org.junit.jupiter.api.AfterEach void detachSyntheticDeployment(){if(syntheticLaunch!=null)syntheticLaunch.close();}

    @Autowired OpeningProfileService profiles;
    @Autowired OpeningCheckService checks;
    @Autowired OpeningSourceTx source;

    void seedSource(String domain){jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,'SHOP',?,?,4,?)",M,S,domain,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()-1000));}
    String domain(String operation){return switch(operation){case "PROFILE"->"FULFILLMENT";case "MENU"->"MENU";case "CHECK"->"CALENDAR";default->"MATERIAL";};}
    boolean firstDml(String operation,String sql){String q=sql.toLowerCase(Locale.ROOT);return switch(operation){case "PROFILE"->q.startsWith("insert into shop_opening_profile");case "MENU"->q.startsWith("update dish ");case "CHECK"->q.startsWith("insert into shop_opening_check_run");default->q.startsWith("insert into shop_opening_material");};}
    Runnable command(String operation){
        return switch(operation){
            case "PROFILE"->()->profiles.save(S,new OpeningProfileInput("capture-profile","来源捕获验证",0,null,"KDS"));
            case "MENU"->()->dishes.changePrice(DISH,250L,null);
            default->{boolean check=operation.equals("CHECK");var input=new OpeningCheckInput(check?"CHECK_RUN":"MATERIAL_ADD","capture-check","来源捕获验证",check?0L:null,check?null:"APP_SUBJECT",check?null:"LOCAL-COV02B",null,source.read(M,S,check?OpeningCheckInput.ALL:OpeningCheckInput.domains("APP_SUBJECT"),true));yield ()->checks.save(S,input);}
        };
    }
    void rejectsWithoutWrites(int code,Runnable action){
        var before=snapshot();Throwable failure=null;
        try{action.run();}catch(Throwable e){failure=e;}finally{OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;}
        var observed=failure;assertAll(()->{assertInstanceOf(BizException.class,observed);assertEquals(code,((BizException)observed).getCode());},()->assertEquals(before,snapshot(),"complete owned tenant rows must roll back"));
    }
    @ParameterizedTest @CsvSource({"PROFILE,missing","PROFILE,time","PROFILE,revision","MENU,missing","MENU,time","MENU,revision","CHECK,missing","CHECK,time","CHECK,revision","MATERIAL,missing","MATERIAL,time","MATERIAL,revision"})
    void firstBusinessWriteCannotEraseTheCapturedSourceBoundary(String operation,String mutation){
        String domain=domain(operation);seedSource(domain);Runnable action=command(operation);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(firstDml(operation,sql)&&hit.compareAndSet(false,true)){
            if(mutation.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain=?",M,domain);
            else jdbc.update("UPDATE opening_source_revision SET "+(mutation.equals("time")?"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)":"revision=revision+1")+" WHERE merchant_id=? AND domain=?",M,domain);
        }};
        rejectsWithoutWrites(mutation.equals("revision")?3014:3013,action);assertTrue(hit.get(),"fault must follow actual business DML");
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE","MENU"})
    void sourceTailMustReadBackTheActualFullAfterImage(String operation){
        String domain=domain(operation);seedSource(domain);Runnable action=command(operation);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE opening_source_revision SET revision=revision+1")&&hit.compareAndSet(false,true))jdbc.update("UPDATE opening_source_revision SET updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND) WHERE merchant_id=? AND domain=?",M,domain);};
        rejectsWithoutWrites(3013,action);assertTrue(hit.get());
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE","MENU","CHECK","MATERIAL"})
    void sourceCapturePrecedesTheFirstBusinessDml(String operation){
        seedSource(domain(operation));Runnable action=command(operation);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{action.run();}finally{OpeningWriterW1aTest.tracing=false;}
        List<String> sql=OpeningWriterW1aTest.SQL;int capture=-1,business=-1;
        for(int n=0;n<sql.size();n++){String q=sql.get(n);if(capture<0&&q.startsWith("SELECT revision,updated_at FROM opening_source_revision")&&!q.contains("FOR UPDATE")&&!q.contains("FOR SHARE"))capture=n;if(business<0&&firstDml(operation,q))business=n;}
        assertTrue(capture>=0&&capture<business,"a full unlocked source row must be captured before business DML: "+sql);
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE","MENU","CHECK","MATERIAL"})
    void originallyAbsentSourceAppearingDuringBusinessIsAConflict(String operation){
        Runnable action=command(operation);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(firstDml(operation,sql)&&hit.compareAndSet(false,true))seedSource(domain(operation));};
        rejectsWithoutWrites(3014,action);assertTrue(hit.get());
    }
    @ParameterizedTest @CsvSource({"PROFILE,2,2","MENU,1,1","MATERIAL,2,1","CHECK,11,0"})
    void everyCapturedKeyIsLockedBeforeAnySourceWrite(String operation,int keyCount,int writeCount){
        Runnable action=command(operation);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{action.run();}finally{OpeningWriterW1aTest.tracing=false;}
        int locks=0,writes=0;boolean tail=false;
        for(String sql:OpeningWriterW1aTest.SQL){
            boolean sourceSql=sql.contains("opening_source_revision");
            if(sourceSql&&sql.contains(" FOR ")){tail=true;locks++;}
            if(sourceSql&&(sql.startsWith("INSERT ")||sql.startsWith("UPDATE "))){assertEquals(keyCount,locks,"all keys must be locked before the first write");writes++;}
            if(tail)assertTrue(sourceSql,sql);
            assertFalse(sql.contains("opening_source_coverage")||sql.contains("opening_coverage_change")||sql.contains("opening_coverage_environment"),sql);
        }
        assertEquals(keyCount,locks);assertEquals(writeCount,writes);
    }
    @Test void invalidLaterLockedRowIsRejectedAfterAllLocksWithoutWritingAnySource(){
        seedSource("TABLE");Runnable action=command("CHECK");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        OpeningWriterW1aTest.afterSql=sql->{if(sql.contains("opening_source_revision")&&sql.endsWith("FOR SHARE")&&hit.compareAndSet(false,true))jdbc.update("UPDATE opening_source_revision SET revision=0 WHERE merchant_id=? AND domain='TABLE'",M);};
        rejectsWithoutWrites(3013,action);assertTrue(hit.get());
        assertEquals(11,OpeningWriterW1aTest.SQL.stream().filter(q->q.contains("opening_source_revision")&&q.contains(" FOR ")).count());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.contains("opening_source_revision")&&(q.startsWith("INSERT ")||q.startsWith("UPDATE "))));
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE","MENU","MATERIAL"})
    void largestLegalRevisionCannotBeAdvanced(String operation){
        seedSource(domain(operation));jdbc.update("UPDATE opening_source_revision SET revision=? WHERE merchant_id=?",Long.MAX_VALUE-1,M);
        rejectsWithoutWrites(3014,command(operation));
    }
    @ParameterizedTest @ValueSource(strings={"PROFILE","CHECK","MATERIAL"})
    void originalKeyReplayDoesNotCaptureOrTouchSourceOrCoverage(String operation){
        Runnable action=command(operation);action.run();var before=snapshot();
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{action.run();}finally{OpeningWriterW1aTest.tracing=false;}
        for(String q:OpeningWriterW1aTest.SQL)assertFalse(q.contains("opening_source_revision")||q.contains("opening_source_coverage")||q.contains("opening_coverage_change")||q.contains("opening_coverage_environment")||q.startsWith("INSERT ")||q.startsWith("UPDATE "),q);
        assertEquals(before,snapshot());
    }
}
