package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.entity.ComboItem;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** MENU-AD001 (T-RESUME-MENU-20261111/cr-round-1-fix-1): comboAddItem must hand the
 *  deployment-gate frozen copy to the disabled-path callback. A SQL-hook mutation of the
 *  caller-held ComboItem after the child-validation read must never reach the persisted
 *  combo_item row (no cross-shop / nested drift), in both writer modes. Author assertions
 *  for entry #15 only; the full false-freeze assertion matrix belongs to MENU-AD002 (QA). */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuTrackedComboFreezeTest extends OpeningWriterW3Fixture {

    @Test void mutationAfterChildValidationCannotReplaceTheFrozenCopy(){
        jdbc.update("DELETE FROM combo_item WHERE id=?",ITEM);
        var item=new ComboItem();item.setDishId(DISH);item.setQty(2);
        var childReads=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{var c=sql.toUpperCase(Locale.ROOT).replaceAll("\\s+","").replace(" ","");
            if(c.startsWith("SELECTID,SHOP_ID,TYPEFROMDISHWHEREMERCHANT_ID=?ANDID=?")&&childReads.getAndIncrement()==0)item.setDishId(COMBO);};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        combos.addItem(COMBO,item);
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(childReads.get()>=1,"writer child() validation must run, sql="+OpeningWriterW1aTest.SQL);
        assertEquals("["+DISH+"]",String.valueOf(jdbc.queryForList("SELECT dish_id FROM combo_item WHERE merchant_id=? AND combo_id=?",Long.class,M,COMBO)),"frozen child must be the persisted row");
        assertEquals(2,jdbc.queryForObject("SELECT qty FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=?",Integer.class,M,COMBO,DISH));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=?",Integer.class,M,COMBO,COMBO),"nested-combo drift must never be persisted");
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
    }
}

/** Disabled-path owner: the legacy callback must consume the gate-frozen copy (MENU-AD001). */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuLegacyComboFreezeTest extends OpeningWriterW3Fixture {

    @Test void mutationAfterChildValidationCannotReplaceTheFrozenCopy(){
        jdbc.update("DELETE FROM combo_item WHERE id=?",ITEM);
        var item=new ComboItem();item.setDishId(DISH);item.setQty(2);
        var dishReads=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{var c=sql.toUpperCase(Locale.ROOT).replaceAll("\\s+","");
            if(c.startsWith("SELECT")&&c.contains("FROMDISHWHERE")&&c.contains("MERCHANT_ID=")&&!c.contains("FORUPDATE")&&dishReads.incrementAndGet()==2)item.setDishId(COMBO);};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        combos.addItem(COMBO,item);
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertEquals(2,dishReads.get(),"writeDish + requireChild must be the only bare dish reads, sql="+OpeningWriterW1aTest.SQL);
        assertEquals("["+DISH+"]",String.valueOf(jdbc.queryForList("SELECT dish_id FROM combo_item WHERE merchant_id=? AND combo_id=?",Long.class,M,COMBO)),"frozen child must be the persisted row");
        assertEquals(2,jdbc.queryForObject("SELECT qty FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=?",Integer.class,M,COMBO,DISH));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=?",Integer.class,M,COMBO,COMBO),"nested-combo drift must never be persisted");
        assertTrue(sources().isEmpty());
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
    }

    @Test void crossTenantMutationAfterChildValidationCannotReplaceTheFrozenCopy(){
        jdbc.update("DELETE FROM combo_item WHERE id=?",ITEM);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price) VALUES(?,?,?,?,'Foreign dish',1,100)",M+90,OTHER,F,CATEGORY);
        var item=new ComboItem();item.setDishId(DISH);item.setQty(1);
        var dishReads=new AtomicInteger();
        OpeningWriterW1aTest.afterSql=sql->{var c=sql.toUpperCase(Locale.ROOT).replaceAll("\\s+","");
            if(c.startsWith("SELECT")&&c.contains("FROMDISHWHERE")&&c.contains("MERCHANT_ID=")&&!c.contains("FORUPDATE")&&dishReads.incrementAndGet()==2)item.setDishId(M+90);};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        combos.addItem(COMBO,item);
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertEquals(2,dishReads.get(),"writeDish + requireChild must be the only bare dish reads, sql="+OpeningWriterW1aTest.SQL);
        assertEquals("["+DISH+"]",String.valueOf(jdbc.queryForList("SELECT dish_id FROM combo_item WHERE merchant_id=? AND combo_id=?",Long.class,M,COMBO)),"frozen child must be the persisted row");
        assertEquals(1,jdbc.queryForObject("SELECT qty FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=?",Integer.class,M,COMBO,DISH));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE merchant_id=? AND dish_id=?",Integer.class,M,M+90),"cross-tenant drift must never be persisted");
        assertTrue(sources().isEmpty());
    }

    @Test void directNestedChildWithoutHookIsStillRejected(){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var item=new ComboItem();item.setDishId(COMBO);item.setQty(1);
        var failure=assertThrows(BizException.class,()->combos.addItem(COMBO,item));
        OpeningWriterW1aTest.tracing=false;
        assertEquals(3000,failure.getCode(),failure.toString());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));
        assertEquals(before,snapshot());
    }
}
