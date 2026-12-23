package com.dining.saas;

import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishSpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** MENU-AD002 (T-RESUME-MENU-20261111/cr-round-1-fix-1): false-path input-freeze matrix
 *  over the mutable-input writer entries, both callback shapes. A SQL-hook mutation of
 *  the caller-held input after the deployment-gate freeze must never reach the persisted
 *  row. Covered here: DishService create (Function) / update (Consumer) / addSpec
 *  (Function) and ComboService create (Function) / update (Consumer). Entry #15
 *  comboAddItem (Consumer, MENU-AD001) is asserted by OpeningMenuComboFreezeTest in the
 *  same batch. The hook fires on the first SQL of the call, which is necessarily after
 *  the writer freeze: entry() and gate.requireDeployment() run no SQL. The legacy callback
 *  must therefore consume the gate-frozen copy — any mutation flowing into validation or
 *  DML fails these assertions. */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuFalseFreezeMatrixTest extends OpeningWriterW3Fixture {

    @Test void dishCreateFalsePathPersistsTheFrozenCopy(){
        var dish=input();
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){dish.setName("Mutated");dish.setPrice(1L);dish.setType(2);dish.setCategoryId(EMPTY_CATEGORY);}};
        long id=dishes.create(dish);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("New dish",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,id),"mutated name must not be persisted");
        assertEquals(250L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,id),"mutated price must not be persisted");
        assertEquals(1,jdbc.queryForObject("SELECT type FROM dish WHERE id=?",Integer.class,id),"mutated type must not be persisted");
        assertEquals(CATEGORY,jdbc.queryForObject("SELECT category_id FROM dish WHERE id=?",Long.class,id),"mutated category must not be persisted");
        assertTrue(sources().isEmpty());
    }

    @Test void dishUpdateFalsePathPersistsTheFrozenCopy(){
        var dish=new Dish();dish.setId(DISH);dish.setName("Frozen update");dish.setPrice(260L);
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){dish.setName("Mutated");dish.setPrice(999L);dish.setShopId(T);}};
        dishes.update(dish);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("Frozen update",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,DISH),"mutated name must not be persisted");
        assertEquals(260L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH),"mutated price must not be persisted");
        assertEquals(S,jdbc.queryForObject("SELECT shop_id FROM dish WHERE id=?",Long.class,DISH),"mutated shop must not be persisted");
        assertTrue(sources().isEmpty());
    }

    @Test void dishAddSpecFalsePathPersistsTheFrozenCopy(){
        var spec=new DishSpec();spec.setDishId(DISH);spec.setSpecGroup("Size");spec.setSpecValue("Large");spec.setPriceDelta(50L);
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){spec.setSpecValue("Mutated");spec.setPriceDelta(-5L);}};
        long id=dishes.addSpec(spec);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("Large",jdbc.queryForObject("SELECT spec_value FROM dish_spec WHERE id=?",String.class,id),"mutated spec value must not be persisted");
        assertEquals(50L,jdbc.queryForObject("SELECT price_delta FROM dish_spec WHERE id=?",Long.class,id),"mutated price delta must not be persisted");
        assertTrue(sources().isEmpty());
    }

    @Test void comboCreateFalsePathPersistsTheFrozenCopy(){
        var combo=input();combo.setName("Frozen combo");combo.setPrice(300L);
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){combo.setName("Mutated");combo.setType(1);combo.setVipPrice(9L);}};
        long id=combos.create(combo);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("Frozen combo",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,id),"mutated name must not be persisted");
        assertEquals(2,jdbc.queryForObject("SELECT type FROM dish WHERE id=?",Integer.class,id),"combo must stay type=2 via the frozen copy");
        assertNull(jdbc.queryForObject("SELECT vip_price FROM dish WHERE id=?",Long.class,id),"mutated vip price must not be persisted");
        assertTrue(sources().isEmpty());
    }

    @Test void comboUpdateFalsePathPersistsTheFrozenCopy(){
        var combo=new Dish();combo.setName("Frozen combo update");
        var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(hit.compareAndSet(false,true)){combo.setName("Mutated");combo.setVipPrice(9L);}};
        combos.update(COMBO,combo);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get(),"injection must fire on the first SQL after the freeze");
        assertEquals("Frozen combo update",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO),"mutated name must not be persisted");
        assertTrue(sources().isEmpty());
    }
}
