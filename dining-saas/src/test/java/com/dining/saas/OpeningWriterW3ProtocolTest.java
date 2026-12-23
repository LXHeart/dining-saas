package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true","dining.opening.writer-w1a-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3ProtocolTest extends OpeningWriterW3Fixture {
    @Autowired OpeningWriterTx resources;
    @Autowired OpeningOnboardingTx platform;
    @ParameterizedTest @ValueSource(strings={"SAME_FIELDS_NEW_INSTANCE","DIFFERENT_ACTOR","MUTATED_ACTOR"})
    void entryPrincipalCannotBeReplacedDuringMerchantLock(String kind){
        var original=UserContext.get();FixtureActors.admin(jdbc,M,A+1);var other=UserContext.get();UserContext.set(original);
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.contains("FROM merchant WHERE id=? FOR UPDATE")&&hit.compareAndSet(false,true)){
            if(kind.equals("MUTATED_ACTOR"))original.setUserId(A+1);
            else if(kind.equals("DIFFERENT_ACTOR"))UserContext.set(other);
            else{var same=new CurrentUser();same.setUserId(A);same.setMerchantId(M);same.setTokenType(TokenType.ADMIN);same.setSuperAdmin(true);same.setTokenVersion(0);UserContext.set(same);}
        }};
        try{assertEquals(2001,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());}
        finally{OpeningWriterW1aTest.afterSql=null;FixtureActors.admin(jdbc,M,A);}
        assertTrue(hit.get());assertEquals(before,snapshot());dishes.changePrice(DISH,200L,null);
    }
    @ParameterizedTest @ValueSource(strings={"CATEGORY","DISH","SPEC","COMBO_ITEM"})
    void callerMutationAfterEntryCannotRewritePrivateCommand(String kind){
        var c=new DishCategory();c.setShopId(S);c.setName("Original category");var d=input();var s=new DishSpec();s.setDishId(DISH);s.setSpecGroup("New");s.setSpecValue("Original");var i=new ComboItem();i.setDishId(DISH);i.setQty(2);var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=q->{if(q.contains("FROM merchant WHERE id=? FOR UPDATE")&&hit.compareAndSet(false,true)){c.setShopId(F);c.setName("mutated");d.setShopId(F);d.setName("mutated");s.setDishId(COMBO);s.setSpecValue("mutated");i.setDishId(COMBO);i.setQty(99);}};
        switch(kind){
            case "CATEGORY" -> {long id=dishes.createCategory(c);assertEquals("Original category",jdbc.queryForObject("SELECT name FROM dish_category WHERE id=?",String.class,id));}
            case "DISH" -> {long id=dishes.create(d);assertEquals("New dish",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,id));}
            case "SPEC" -> {long id=dishes.addSpec(s);assertEquals("Original",jdbc.queryForObject("SELECT spec_value FROM dish_spec WHERE id=?",String.class,id));}
            default -> {combos.addItem(COMBO,i);assertEquals(2,jdbc.queryForObject("SELECT qty FROM combo_item WHERE id=?",Integer.class,ITEM));}
        }
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(1L,sources().get("SHOP:"+S+":MENU"));
    }
    @ParameterizedTest @ValueSource(strings={"SKU","CATEGORY","SPEC","COMBO","AUTHORIZATION","PARENT"})
    void unregisteredChangesCannotPassTheFreshProjection(String kind){
        var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.toLowerCase().startsWith("update dish ")&&hit.compareAndSet(false,true))switch(kind){
            case "SKU" -> jdbc.update("UPDATE sku SET sku_code='unexpected' WHERE id=?",SKU);
            case "CATEGORY" -> jdbc.update("UPDATE dish_category SET name='unexpected' WHERE id=?",CATEGORY);
            case "SPEC" -> jdbc.update("UPDATE dish_spec SET status=0 WHERE id=?",SPEC);
            case "COMBO" -> jdbc.update("UPDATE combo_item SET qty=99 WHERE id=?",ITEM);
            case "AUTHORIZATION" -> jdbc.update("UPDATE admin_user SET authorization_version=authorization_version+1 WHERE id=?",A);
            default -> jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",OTHER,S);
        }};
        assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"INSTANCE","TENANT","TOKEN","PERMISSIONS"})
    void identityDriftAfterSourceCannotCommit(String kind){
        var before=snapshot();var original=UserContext.get();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))switch(kind){
            case "INSTANCE" -> UserContext.set(new CurrentUser());
            case "TENANT" -> TenantContext.setTenantId(OTHER);
            case "TOKEN" -> original.setTokenVersion(1);
            default -> original.setPermissions(java.util.Set.of());
        }};
        assertEquals(2001,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());OpeningWriterW1aTest.afterSql=null;FixtureActors.admin(jdbc,M,A);assertTrue(hit.get());assertEquals(before,snapshot());
    }
    @ParameterizedTest @ValueSource(strings={"NEGATIVE","MAX_PLUS_ONE","THROW"})
    void invalidFirstClockRejectsBeforeBusiness(String kind){
        var before=snapshot();long initial=OpeningWriterW1aTest.NOW.get();
        if(kind.equals("THROW"))OpeningWriterW1aTest.CLOCK_FAILURE=new IllegalStateException("FIRST_CLOCK");else OpeningWriterW1aTest.NOW.set(kind.equals("NEGATIVE")?-1:253402272000000L);
        assertEquals(3013,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());OpeningWriterW1aTest.CLOCK_FAILURE=null;OpeningWriterW1aTest.NOW.set(initial);assertEquals(before,snapshot());dishes.changePrice(DISH,200L,null);
    }
    @ParameterizedTest @ValueSource(longs={0,253402271999999L})
    void legalClockEndpointsCanCommit(long time){OpeningWriterW1aTest.NOW.set(time);dishes.changePrice(DISH,200L,null);assertEquals(1L,sources().get("SHOP:"+S+":MENU"));}
    @Test void realSourceUpdateFailureRestoresBusinessAndExistingRevision(){
        dishes.changePrice(DISH,200L,null);var before=snapshot();var hit=new AtomicBoolean();OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("UPDATE opening_source_revision")&&hit.compareAndSet(false,true))throw new IllegalStateException("AFTER_UPDATE");};
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,300L,null));OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());dishes.changePrice(DISH,300L,null);assertEquals(2L,sources().get("SHOP:"+S+":MENU"));
    }
    @ParameterizedTest @CsvSource({"MENU,3","MENU,4","RESOURCE,3","RESOURCE,4","PLATFORM,3","PLATFORM,4"})
    void suspendedOwnerRemainsPoisonedWhenNestedRejectionIsCaught(String target,int propagation){
        var before=snapshot();var hit=new AtomicBoolean();var rejection=new AtomicReference<RuntimeException>();
        OpeningWriterW1aTest.afterSql=q->{if(q.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true))W2OwnershipProbe.nested(manager,propagation,()->{
            switch(target){case "MENU" -> dishes.update(null);case "RESOURCE" -> com.dining.saas.module.merchant.service.OpeningCapturedTestBridge.resourceCommand(resources,()->null);default -> platform.status(M,OpeningServiceParticipant.Command.DISABLE,"local","local",()->{});}
        },rejection);};
        assertThrows(IllegalStateException.class,()->dishes.changePrice(DISH,200L,null));OpeningWriterW1aTest.afterSql=null;W2OwnershipProbe.rejected(hit,rejection);assertEquals(before,snapshot());dishes.changePrice(DISH,200L,null);
    }
}
