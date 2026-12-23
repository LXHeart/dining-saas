package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** These probes mutate the real source only after the real first configuration DML. */
class OpeningCapturedResourceTest extends OpeningWriterW1aFixture {
    @ParameterizedTest @CsvSource({"CREATE,missing","CREATE,time","CREATE,revision","UPDATE,missing","UPDATE,time","UPDATE,revision","HOURS,missing","HOURS,time","HOURS,revision","ARCHIVE,missing","ARCHIVE,time","ARCHIVE,revision","RESTORE,missing","RESTORE,time","RESTORE,revision","CALENDAR,missing","CALENDAR,time","CALENDAR,revision"})
    void resourceCapturePrecedesActualFirstWrite(String operation,String mutation){
        prepare(operation);boolean service=operation.equals("CREATE")||operation.equals("ARCHIVE")||operation.equals("RESTORE");
        String domain=service?"SERVICE":operation.equals("UPDATE")?"SHOP":"CALENDAR";
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,?,?,?,4,?)",M,service?"TENANT":"SHOP",service?M:S,domain,FixtureEntitlements.date(NOW.get()-1000));
        var input=body(operation,"captured-resource");var before=snapshot();var hit=new AtomicBoolean();
        afterSql=sql->{String q=sql.toLowerCase(Locale.ROOT);boolean first=service?q.startsWith("update merchant_entitlement_guard "):operation.equals("CALENDAR")?q.startsWith("insert into shop_calendar("):q.startsWith("update shop ");
            if(first&&hit.compareAndSet(false,true)){
                if(mutation.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain=?",M,domain);
                else jdbc.update("UPDATE opening_source_revision SET "+(mutation.equals("time")?"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)":"revision=revision+1")+" WHERE merchant_id=? AND domain=?",M,domain);
            }};
        var response=send(operation,input);afterSql=null;
        assertAll(()->assertTrue(hit.get(),"fault must follow the actual first business write"),()->assertEquals(mutation.equals("revision")?3014:3013,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
    }
}

class OpeningCapturedStaffTest extends OpeningWriterW1bFixture {
    @ParameterizedTest @CsvSource({"UPDATE,missing","UPDATE,time","UPDATE,revision","DISABLE,time","DELETE,time","ROLES,time","SCOPE,time","ROLE_CREATE,time","ROLE_UPDATE,time","ROLE_DELETE,time","ROLE_PERMISSIONS,time"})
    void staffCapturePrecedesActualFirstWrite(String operation,String mutation){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'TENANT',?,'STAFF',4,?)",M,M,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()-1000));
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{String q=sql.toLowerCase(Locale.ROOT).replaceAll("\\s+"," ").trim();
            if(q.matches("(?:update|insert into|delete from) admin_(?:user|role)(?:[ _(`].*)?")&&hit.compareAndSet(false,true)){
                if(mutation.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='STAFF'",M);
                else jdbc.update("UPDATE opening_source_revision SET "+(mutation.equals("time")?"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)":"revision=revision+1")+" WHERE merchant_id=? AND domain='STAFF'",M);
            }};
        var response=send(operation,A);OpeningWriterW1aTest.afterSql=null;
        assertAll(()->assertTrue(hit.get(),"fault must follow actual staff DML"),()->assertEquals(mutation.equals("revision")?3014:3013,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
    }
}

class OpeningCapturedTableTest extends OpeningWriterW1cFixture {
    @ParameterizedTest @CsvSource({"AREA,time","CREATE,time","UPDATE,time","DELETE,time","RESET,time","RESET,missing","RESET,revision"})
    void tableCapturePrecedesActualFirstWrite(String operation,String mutation){
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',4,?)",M,S,FixtureEntitlements.date(OpeningWriterW1aTest.NOW.get()-1000));
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{String q=sql.toLowerCase(Locale.ROOT).replaceAll("\\s+"," ").trim();
            if(q.matches("(?:update|insert into|delete from) (?:table_area|dining_table)[ (`].*")&&hit.compareAndSet(false,true)){
                if(mutation.equals("missing"))jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id=? AND domain='TABLE'",M);
                else jdbc.update("UPDATE opening_source_revision SET "+(mutation.equals("time")?"updated_at=DATE_ADD(updated_at,INTERVAL 1 SECOND)":"revision=revision+1")+" WHERE merchant_id=? AND domain='TABLE'",M);
            }};
        var response=send(operation);OpeningWriterW1aTest.afterSql=null;
        assertAll(()->assertTrue(hit.get(),"fault must follow actual table DML"),()->assertEquals(mutation.equals("revision")?3014:3013,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
    }
}
