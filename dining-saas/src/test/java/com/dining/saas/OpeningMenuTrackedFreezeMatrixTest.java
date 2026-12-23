package com.dining.saas;

import com.dining.saas.module.dish.entity.Dish;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** MENU-AD002 suggested true-path extension (R-MENU-TEST-007): entry #15 true-mode freeze
 *  is covered by OpeningMenuTrackedComboFreezeTest (author batch); this class adds one
 *  Dish-service entry (update) in tracked mode so the true path is asserted beyond the
 *  historical single createCategory example. Same injection model: mutate the caller-held
 *  input on the first SQL after the gate freeze; the persisted row and the single MENU
 *  source increment must reflect the frozen copy only. */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuTrackedFreezeMatrixTest extends OpeningWriterW3Fixture {

    @Test void dishUpdateTrackedPathPersistsTheFrozenCopyAndAdvancesMenuOnce(){
        var dish=new Dish();dish.setId(DISH);dish.setName("Frozen tracked update");dish.setPrice(260L);
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){dish.setName("Mutated");dish.setPrice(999L);dish.setShopId(T);}};
        dishes.update(dish);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("Frozen tracked update",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,DISH),"mutated name must not be persisted");
        assertEquals(260L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH),"mutated price must not be persisted");
        assertEquals(S,jdbc.queryForObject("SELECT shop_id FROM dish WHERE id=?",Long.class,DISH),"mutated shop must not be persisted");
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
    }
}
