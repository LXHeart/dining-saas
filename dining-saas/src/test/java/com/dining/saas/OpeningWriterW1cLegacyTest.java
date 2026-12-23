package com.dining.saas;

import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.service.*;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Default flag: five real service entries retain REQUIRED/RC without reading source tables. */
@SpringBootTest
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW1cLegacyTest {
    static final long M=998485300,A=M+1,S=M+2,D=M+10,AREA=M+20;
    @Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired PlatformTransactionManager manager;
    @Autowired TableConfigService config;@Autowired TableService tables;
    @Autowired com.dining.saas.module.merchant.service.OpeningTableWriterTx writer;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch tableLaunch;
    @BeforeEach void setup(){
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();
        assertFalse(writer.enabled());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'W1C_LEGACY','默认关闭兼容',1)",M);FixtureActors.admin(jdbc,M,A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'默认关闭店',1,0)",S,M);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'大厅',0,1)",AREA,M,S);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,'L01',4,'W1C-LEGACY-TOKEN',0)",D,M,S,AREA);
        jdbc.update("INSERT INTO opening_source_revision VALUES(?,'SHOP',?,'TABLE',7,NOW(3))",M,S);
        tableLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableGate,jdbc);
    }
    @AfterEach void cleanup(){
        if(tableLaunch!=null){tableLaunch.close();tableLaunch=null;}
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;UserContext.clear();TenantContext.clear();
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",M);
        jdbc.update("DELETE FROM merchant WHERE id=?",M);
    }
    Map<String,String> snapshot(){
        var out=new TreeMap<String,String>();
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=?",M).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());
        return out;
    }
    void mutate(String op){switch(op){
        case "AREA"->{var v=new TableArea();v.setShopId(S);v.setName("新增区域");assertNotNull(config.createArea(v));}
        case "CREATE"->{var v=new DiningTable();v.setShopId(S);v.setAreaId(AREA);v.setTableNo("L02");v.setSeats(6);assertNotNull(config.createTable(v).tableId());}
        case "UPDATE"->{var v=new DiningTable();v.setSeats(6);config.updateTable(D,v);}
        case "DELETE"->config.deleteTable(D);
        default->assertNotEquals("W1C-LEGACY-TOKEN",tables.resetQrCode(D).qrToken());
    }}
    void verify(boolean rollback,String op){
        var before=snapshot();var source=before.get("opening_source_revision");var connection=new AtomicLong();var hits=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO table_area")||sql.startsWith("INSERT INTO dining_table")||sql.startsWith("UPDATE dining_table")||sql.startsWith("DELETE FROM dining_table")){
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
            long actual=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);if(connection.get()==0)connection.set(actual);else assertEquals(connection.get(),actual);hits.incrementAndGet();
        }};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        if(rollback){var outer=new TransactionTemplate(manager);outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);outer.executeWithoutResult(tx->{connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));mutate(op);assertTrue(hits.get()>0);tx.setRollbackOnly();});}
        else mutate(op);
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hits.get()>0);OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
        var after=snapshot();assertEquals(source,after.get("opening_source_revision"));if(rollback)assertEquals(before,after);else assertNotEquals(before,after);
    }
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"}) void callerOwnsRollbackAndSameConnection(String op){verify(true,op);}
    @ParameterizedTest @ValueSource(strings={"AREA","CREATE","UPDATE","DELETE","RESET"}) void standaloneEntryCommitsInReadCommitted(String op){verify(false,op);}
}
