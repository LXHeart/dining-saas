package com.dining.saas;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** The e-only owner must still verify the original platform operation and its audit. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true","dining.opening.writer-w2-enabled=false","dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW3PlatformIntegrityTest extends OpeningWriterW3PlatformCases {
    @org.junit.jupiter.api.Test void platformEntryInstanceCannotBeReplacedDuringMerchantLock(){
        shops();var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.contains("FROM merchant WHERE id=? FOR UPDATE")&&hit.compareAndSet(false,true)){
            var old=com.dining.saas.security.UserContext.get();var copy=new com.dining.saas.security.CurrentUser();
            copy.setUserId(old.getUserId());copy.setMerchantId(old.getMerchantId());copy.setTokenType(old.getTokenType());copy.setTokenVersion(old.getTokenVersion());copy.setSuperAdmin(old.isSuperAdmin());copy.setPermissions(old.getPermissions());
            com.dining.saas.security.UserContext.set(copy);
        }};
        var response=send("INIT");OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(2001,response.path("code").asInt(),response.toString());assertEquals(before,snapshot());ok(send("INIT"));
    }
    @org.junit.jupiter.api.Test void existingCustomRolesAndOtherShopAreaArePreserved(){
        shops();jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super,remark) VALUES(?,?,'manager','Custom manager',0,'Keep this')",M+70,M);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'Other custom area',9,0)",M+71,M,T);
        var roles=jdbc.queryForList("SELECT * FROM admin_role WHERE merchant_id=?",M);var areas=jdbc.queryForList("SELECT * FROM table_area WHERE merchant_id=?",M);
        ok(send("INIT"));assertEquals(roles,jdbc.queryForList("SELECT * FROM admin_role WHERE merchant_id=? AND role_code='manager'",M));assertEquals(areas,jdbc.queryForList("SELECT * FROM table_area WHERE merchant_id=?",M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role WHERE merchant_id=? AND role_code='cashier'",Integer.class,M));assertEquals(expected(true,false),sources(M));
    }
    @ParameterizedTest @CsvSource({"INIT,ROLE","INIT,LEVEL","INIT,AREA","INIT,AUDIT_DELETE","INIT,AUDIT_CONTENT","OPEN,AUDIT_DELETE","OPEN,AUDIT_CONTENT"})
    void incompleteBusinessOrAuditCannotCommitMenuOrResponse(String command,String fault){
        shops();prepare(command);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.toLowerCase().startsWith("insert into platform_operation_log")&&hit.compareAndSet(false,true))switch(fault){
            case "ROLE" -> jdbc.update("DELETE FROM admin_role WHERE merchant_id=? AND role_code='manager'",M);
            case "LEVEL" -> jdbc.update("UPDATE member_level_config SET discount_percent=1 WHERE merchant_id=?",M);
            case "AREA" -> jdbc.update("DELETE FROM table_area WHERE merchant_id=?",M);
            case "AUDIT_DELETE" -> jdbc.update("DELETE FROM platform_operation_log WHERE merchant_id=?",M);
            default -> jdbc.update("UPDATE platform_operation_log SET action='unexpected' WHERE merchant_id=?",M);
        }};
        var response=send(command);OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get(),"The real platform audit must have been inserted");
        assertAll(()->assertNotEquals(0,response.path("code").asInt(),response.toString()),()->assertEquals(before,snapshot()));
        ok(send(command));
    }
}
