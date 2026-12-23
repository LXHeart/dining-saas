package com.dining.saas;

import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Actual catalog commands on an owned tenant; SQL observation leaves production statements intact. */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3Test extends OpeningWriterW3Fixture {
    @ParameterizedTest @EnumSource(Command.class)
    void eachRealCommandAdvancesOnlyTheActualShopMenuOnce(Command command) {
        prepare(command);
        run(command);
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,OTHER));
    }

    @Test void sameValueAndReturningToOriginalValueAreNewCommands() {
        dishes.changePrice(DISH,100L,null);assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
        dishes.changePrice(DISH,200L,null);dishes.changePrice(DISH,100L,null);
        assertEquals(Map.of("SHOP:"+S+":MENU",3L),sources());
        assertEquals(100L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
    }

    @Test void enabledMenuEntryRejectsAnExternalTransactionBeforeCatalogWrites() {
        var before=snapshot();var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(status->{assertThrows(IllegalStateException.class,()->dishes.changePrice(DISH,200L,null));return null;});
        assertEquals(before,snapshot());
    }

    @ParameterizedTest @EnumSource(Command.class)
    void realSourceFailureRollsBackBusinessAndNewTransactionCanSucceed(Command command) {
        prepare(command);var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("AFTER_MENU_SOURCE_INSERT");};
        assertThrows(RuntimeException.class,()->run(command));OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"real source insert not reached");assertEquals(before,snapshot());
        run(command);assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
    }

    @Test void sourceLocksAreAfterAllBusinessAndAuthoritySql() {
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        dishes.changePrice(DISH,200L,null);OpeningWriterW1aTest.tracing=false;
        var sql=OpeningWriterW1aTest.SQL;int first=-1;
        for(int i=0;i<sql.size();i++)if(sql.get(i).contains("opening_source_revision")&&sql.get(i).contains(" FOR ")){first=i;break;}
        assertTrue(first>=0);for(String q:sql.subList(first,sql.size()))assertTrue(q.contains("opening_source_revision"),q);
    }

    @Test void stockConfigurationAndReadOperationsDoNotChangeMenuConfigurationSource() {
        stocks.setTotal(SKU,java.time.LocalDate.of(2026,11,9),10,null);
        dishes.categories(S);dishes.detail(DISH);combos.items(COMBO);assertTrue(sources().isEmpty());
    }

    @Test void repeatedTargetPreservesTimeAndKitchenClearRemovesIt() {
        dishes.setSoldOut(DISH,1);var first=jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DISH);assertNotNull(first);
        dishes.setSoldOut(DISH,1);assertEquals(first,jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DISH));
        kitchen.setSoldOut(DISH,false);assertNull(jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DISH));
        assertEquals(Map.of("SHOP:"+S+":MENU",3L),sources());
    }
}

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3LegacyTest extends OpeningWriterW3Fixture {
    @ParameterizedTest @EnumSource(Command.class)
    void disabledFlagPreservesEveryExistingCommandWithoutSourceSql(Command command) {
        prepare(command);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;run(command);OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(s->s.contains("opening_source_revision")));assertTrue(sources().isEmpty());
    }
    @Test void disabledFlagKeepsRequiredRcOuterCommitAndRollback() {
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(status->{dishes.changePrice(DISH,200L,null);return null;});assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
        var before=snapshot();tx.execute(status->{dishes.changePrice(DISH,300L,null);status.setRollbackOnly();return null;});assertEquals(before,snapshot());assertTrue(sources().isEmpty());
    }
}

abstract class OpeningWriterW3Fixture {
    static final long M=998493100,OTHER=M+1,A=M+2,S=M+10,T=M+11,F=M+12;
    static final long CATEGORY=M+20,EMPTY_CATEGORY=M+21,DISH=M+30,COMBO=M+31,SPEC=M+40,ITEM=M+50,SKU=M+60;
    enum Command {CATEGORY_CREATE,CATEGORY_UPDATE,CATEGORY_DELETE,DISH_CREATE,DISH_UPDATE,STATUS,SOLD_OUT,PRICE,
        SPEC_CREATE,SPEC_UPDATE,SPEC_DELETE,COMBO_CREATE,COMBO_UPDATE,COMBO_ADD,COMBO_UPSERT,COMBO_REMOVE,KITCHEN_SOLD_OUT,KITCHEN_AVAILABLE}
    @Autowired JdbcTemplate jdbc;
    @Autowired DishService dishes;
    @Autowired ComboService combos;
    @Autowired KitchenService kitchen;
    @Autowired SkuStockService stocks;
    @Autowired PlatformTransactionManager manager;
    @Autowired ObjectMapper json;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch syntheticLaunch;
    boolean owned;
    void freshLaunch(){closeLaunch();syntheticLaunch=com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(deploymentGate,jdbc);}
    void closeLaunch(){if(syntheticLaunch!=null){syntheticLaunch.close();syntheticLaunch=null;}}
    @BeforeEach void seedMenu() {
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.CLOCK_SEQUENCE=null;
        OpeningWriterW1aTest.tracing=false;OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.NOW.set(Instant.parse("2026-11-09T02:00:00Z").toEpochMilli());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id IN (?,?)",Integer.class,M,OTHER));
        freshLaunch();
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TEST_W3_MENU','W3 Menu',1),(?,'TEST_W3_OTHER','Other',1)",M,OTHER);owned=true;
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'W3 A',1,0),(?,?,'W3 B',1,0),(?,?,'W3 Foreign',1,0)",S,M,T,M,F,OTHER);
        FixtureActors.admin(jdbc,M,A);
        jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'Category'),(?,?,?,'Empty')",CATEGORY,M,S,EMPTY_CATEGORY,M,S);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price) VALUES(?,?,?,?,'Dish',1,100),(?,?,?,?,'Combo',2,300)",DISH,M,S,CATEGORY,COMBO,M,S,CATEGORY);
        jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value) VALUES(?,?,?,'Size','Small')",SPEC,M,DISH);
        jdbc.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,1)",ITEM,M,COMBO,DISH);
        jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature) VALUES(?,?,?,'')",SKU,M,DISH);
    }
    @AfterEach void clearMenu() {
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.CLOCK_SEQUENCE=null;OpeningWriterW1aTest.tracing=false;
        closeLaunch();UserContext.clear();TenantContext.clear();if(!owned)return;
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id IN (?,?)",M,OTHER);
        jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,OTHER);owned=false;
    }
    Dish input(){var d=new Dish();d.setShopId(S);d.setCategoryId(CATEGORY);d.setName("New dish");d.setPrice(250L);return d;}
    void prepare(Command op){if(op==Command.COMBO_ADD)jdbc.update("DELETE FROM combo_item WHERE id=?",ITEM);}
    void run(Command op) {
        switch(op) {
            case CATEGORY_CREATE -> {var c=new DishCategory();c.setShopId(S);c.setName("New category");assertNotNull(dishes.createCategory(c));}
            case CATEGORY_UPDATE -> {var c=new DishCategory();c.setName("Edited");dishes.updateCategory(CATEGORY,c);assertEquals("Edited",jdbc.queryForObject("SELECT name FROM dish_category WHERE id=?",String.class,CATEGORY));}
            case CATEGORY_DELETE -> {dishes.deleteCategory(EMPTY_CATEGORY);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dish_category WHERE id=?",Integer.class,EMPTY_CATEGORY));}
            case DISH_CREATE -> assertNotNull(dishes.create(input()));
            case DISH_UPDATE -> {var d=new Dish();d.setId(DISH);d.setName("Edited");dishes.update(d);assertEquals("Edited",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,DISH));}
            case STATUS -> {dishes.setStatus(DISH,0);assertEquals(0,jdbc.queryForObject("SELECT status FROM dish WHERE id=?",Integer.class,DISH));}
            case SOLD_OUT -> assertEquals(1,dishes.setSoldOut(DISH,1).soldOut());
            case PRICE -> {dishes.changePrice(DISH,500L,null);assertEquals(500L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));}
            case SPEC_CREATE -> {var s=new DishSpec();s.setDishId(DISH);s.setSpecGroup("Size");s.setSpecValue("Large");assertNotNull(dishes.addSpec(s));}
            case SPEC_UPDATE -> {var s=new DishSpec();s.setSpecValue("Medium");dishes.updateSpec(SPEC,s);assertEquals("Medium",jdbc.queryForObject("SELECT spec_value FROM dish_spec WHERE id=?",String.class,SPEC));}
            case SPEC_DELETE -> {dishes.deleteSpec(SPEC);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dish_spec WHERE id=?",Integer.class,SPEC));}
            case COMBO_CREATE -> assertNotNull(combos.create(input()));
            case COMBO_UPDATE -> {var d=new Dish();d.setName("Edited combo");combos.update(COMBO,d);assertEquals("Edited combo",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO));}
            case COMBO_ADD -> {var i=new ComboItem();i.setDishId(DISH);i.setQty(2);combos.addItem(COMBO,i);assertEquals(2,jdbc.queryForObject("SELECT qty FROM combo_item WHERE combo_id=? AND dish_id=?",Integer.class,COMBO,DISH));}
            case COMBO_UPSERT -> {var i=new ComboItem();i.setDishId(DISH);i.setQty(3);combos.addItem(COMBO,i);assertEquals(3,jdbc.queryForObject("SELECT qty FROM combo_item WHERE id=?",Integer.class,ITEM));}
            case COMBO_REMOVE -> {combos.removeItem(COMBO,ITEM);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE id=?",Integer.class,ITEM));}
            case KITCHEN_SOLD_OUT -> {kitchen.setSoldOut(DISH,true);assertEquals(1,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DISH));}
            case KITCHEN_AVAILABLE -> {kitchen.setSoldOut(DISH,false);assertEquals(0,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DISH));}
        }
    }
    Map<String,Long> sources(){var out=new TreeMap<String,Long>();jdbc.query("SELECT scope_type,scope_id,domain,revision FROM opening_source_revision WHERE merchant_id=?",(r,n)->{out.put(r.getString(1)+":"+r.getLong(2)+":"+r.getString(3),r.getLong(4));return 0;},M);return out;}
    Map<String,String> snapshot(){var out=new TreeMap<String,String>();for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN (?,?)",M,OTHER).stream().map(r->json.valueToTree(r).toString()).sorted().toList().toString());out.put("merchant",jdbc.queryForList("SELECT * FROM merchant WHERE id IN (?,?)",M,OTHER).toString());return out;}
}
