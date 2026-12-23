package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.entity.Dish;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.entity.DishSpec;
import com.dining.saas.module.dish.entity.ComboItem;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch;
import com.dining.saas.module.merchant.service.OpeningProfileSyntheticLaunch;
import com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Author batch T-RESUME-MENU-20261111: 17 fixed entries, both writer modes, deployment gate and compatibility. */
@SpringBootTest(properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuTrackedEntryTest extends OpeningWriterW3Fixture {

    @ParameterizedTest @EnumSource(Command.class)
    void missingDeploymentRejectsEveryFixedEntryBeforeAnyWrite(Command command){
        closeLaunch();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->run(command));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML");
    }

    @ParameterizedTest @EnumSource(names={"PRICE","COMBO_CREATE","KITCHEN_SOLD_OUT"},mode=EnumSource.Mode.MATCH_ANY)
    void foreignScopeLaunchesDoNotAuthorizeMenuCommands(Command command){
        for(java.util.function.Supplier<AutoCloseable> wrong:java.util.List.<java.util.function.Supplier<AutoCloseable>>of(this::attachStaff,this::attachProfile,this::attachTable)){
            closeLaunch();AutoCloseable foreign=wrong.get();
            try{var before=snapshot();
                var failure=assertThrows(BizException.class,()->run(command));
                assertEquals(3013,failure.getCode(),failure.toString());assertEquals(before,snapshot());
            }finally{try{foreign.close();}catch(Exception ignored){}}
            freshLaunch();
        }
    }

    @ParameterizedTest @EnumSource(Command.class)
    void revokedWriteLeaseStopsEveryFixedEntry(Command command){
        syntheticLaunch.revokeWrite();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->run(command));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));
    }

    @ParameterizedTest @EnumSource(Command.class)
    void validPermitPersistsOnceAndAdvancesOnlyTheActualShopMenu(Command command){
        prepare(command);run(command);
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,OTHER));
    }

    @Test void currentAuthorizationDenialKeepsItsPrecedenceUnderTheDeploymentGate(){
        jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);var before=snapshot();syntheticLaunch.revokeWrite();
        assertEquals(2003,assertThrows(BizException.class,()->dishes.changePrice(DISH,200L,null)).getCode());
        assertEquals(before,snapshot());
    }

    @Test void restrictedClerkScopeGrantsOwnShopAndRejectsForeignShop(){
        var clerk=M+3;
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'fixture-password-not-used',0,1,'SET')",clerk,M,"clerk-"+clerk);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",clerk*10+1,M,clerk,S);
        var perm=jdbc.queryForObject("SELECT id FROM admin_permission WHERE perm_code='dish:price:edit'",Long.class);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,'Clerk',0)",clerk*10,M,"CLERK_MENU");
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",clerk*10+2,M,clerk,clerk*10);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",clerk*10+3,M,clerk*10,perm);
        var before=identity();
        try{
            UserContext.set(actor(clerk,M,false,Set.of("dish:price:edit"),new ShopScope(ShopScope.Mode.SET,Set.of(S),0)));
            dishes.changePrice(DISH,320L,null);assertEquals(320L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
            var spec=new DishSpec();spec.setDishId(DISH);spec.setSpecGroup("Size");spec.setSpecValue("Clerk");
            dishes.addSpec(spec);
            jdbc.update("UPDATE admin_user_shop SET shop_id=? WHERE id=?",T,clerk*10+1);
            UserContext.set(actor(clerk,M,false,Set.of("dish:price:edit"),new ShopScope(ShopScope.Mode.SET,Set.of(S),0)));
            assertEquals(2003,assertThrows(BizException.class,()->dishes.changePrice(DISH,330L,null)).getCode());
        }finally{UserContext.set(before);}
    }

    @Test void foreignTenantIdentityCannotReachLocalCatalogWrites(){
        var stranger=M+4;
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'fixture-password-not-used',1,1,'ALL')",stranger,OTHER,"stranger-"+stranger);
        var before=identity();var tenantBefore=TenantContext.getTenantId();
        try{
            TenantContext.setTenantId(OTHER);
            UserContext.set(actor(stranger,OTHER,true,Set.of(),new ShopScope(ShopScope.Mode.ALL,Set.of(),0)));
            assertThrows(BizException.class,()->dishes.changePrice(DISH,400L,null));
        }finally{TenantContext.setTenantId(tenantBefore);UserContext.set(before);}
    }

    @ParameterizedTest @ValueSource(strings={"tenant","identity","token","permissions"})
    void firstSqlIdentityMutationCannotBeRecapturedAsAuthorization(String mode){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))switch(mode){
            case "tenant"->TenantContext.setTenantId(M+900);case "identity"->UserContext.clear();case "token"->UserContext.get().setTokenVersion(1);
            case "permissions"->UserContext.get().setPermissions(Set.of("forged"));
        }};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,200L,null));
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);dishes.changePrice(DISH,200L,null);
        assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
    }

    @Test void inputMutationDuringSqlCannotReplaceTheFrozenCopy(){
        var c=new DishCategory();c.setShopId(S);c.setName("Frozen name");var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))c.setName("Mutated name");};
        long id=dishes.createCategory(c);OpeningWriterW1aTest.afterSql=null;
        assertTrue(hit.get());assertEquals("Frozen name",jdbc.queryForObject("SELECT name FROM dish_category WHERE id=?",String.class,id));
    }

    @Test void originalBusinessValidationsRemainUnderTheGate(){
        assertEquals(1000,assertThrows(BizException.class,()->dishes.changePrice(DISH,-5L,null)).getCode());
        assertEquals(3000,assertThrows(BizException.class,()->dishes.update(new Dish(){{setId(COMBO);setVipPrice(9L);}})).getCode());
        assertEquals(1000,assertThrows(BizException.class,()->dishes.update(new Dish(){{setId(DISH);setType(2);}})).getCode());
        var combo=new Dish();combo.setId(COMBO);combo.setName("Name kept");
        dishes.update(combo);assertEquals("Name kept",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO));
        assertEquals(300L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,COMBO));
    }

    @Test void sameValueAndDefaultSkuReuseStillAdvanceMenu(){
        jdbc.update("UPDATE dish_spec SET status=0 WHERE id=?",SPEC);jdbc.update("UPDATE sku SET status=1 WHERE id=?",SKU);
        dishes.changePrice(DISH,100L,null);assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
        var reuse=dishes.ensureDefaultSku(DISH);assertFalse(reuse.created());
        assertEquals(Map.of("SHOP:"+S+":MENU",2L),sources());
    }

    @Test void actualDmlThenLeaseRevocationRollsBackAndNextOwnerRecovers(){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE dish")&&hit.compareAndSet(false,true))syntheticLaunch.revokeWrite();};
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,200L,null));
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertEquals(before,snapshot());
        freshLaunch();dishes.changePrice(DISH,200L,null);assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
    }

    @Test void swallowedNestedCommandAfterSourceTailPoisonsRetainedOwner(){
        var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("INSERT INTO opening_source_revision")&&hit.compareAndSet(false,true)){
            try{dishes.setStatus(DISH,0);}catch(RuntimeException expected){caught.set(true);}}};
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,200L,null));
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(caught.get());assertEquals(before,snapshot());
    }

    static boolean dml(String sql){return sql.startsWith("INSERT ")||sql.startsWith("UPDATE ")||sql.startsWith("DELETE ");}
    AutoCloseable attachStaff(){return OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    AutoCloseable attachProfile(){return OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc);}
    AutoCloseable attachTable(){return OpeningCreationSyntheticLaunch.attachLegacy(deploymentGate,jdbc);}
    static CurrentUser identity(){return UserContext.get();}
    static CurrentUser actor(long id,long tenant,boolean superAdmin,Set<String> permissions,ShopScope scope){
        var u=new CurrentUser();u.setUserId(id);u.setMerchantId(tenant);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(superAdmin);
        u.setPermissions(permissions);u.setShopScope(scope);u.setTokenVersion(0);return u;
    }
}

@SpringBootTest(properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuLegacyEntryTest extends OpeningWriterW3Fixture {

    @ParameterizedTest @EnumSource(Command.class)
    void missingDeploymentRejectsEveryFixedEntryBeforeAnyWrite(Command command){
        closeLaunch();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->run(command));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML");
    }

    @ParameterizedTest @EnumSource(names={"PRICE","COMBO_CREATE","KITCHEN_SOLD_OUT"},mode=EnumSource.Mode.MATCH_ANY)
    void foreignScopeLaunchesDoNotAuthorizeMenuCommands(Command command){
        for(java.util.function.Supplier<AutoCloseable> wrong:java.util.List.<java.util.function.Supplier<AutoCloseable>>of(this::attachStaff,this::attachProfile,this::attachTable)){
            closeLaunch();AutoCloseable foreign=wrong.get();
            try{var before=snapshot();
                var failure=assertThrows(BizException.class,()->run(command));
                assertEquals(3013,failure.getCode(),failure.toString());assertEquals(before,snapshot());
            }finally{try{foreign.close();}catch(Exception ignored){}}
            freshLaunch();
        }
    }

    @ParameterizedTest @EnumSource(Command.class)
    void revokedWriteLeaseStopsEveryFixedEntry(Command command){
        syntheticLaunch.revokeWrite();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var failure=assertThrows(BizException.class,()->run(command));OpeningWriterW1aTest.tracing=false;
        assertEquals(3013,failure.getCode(),failure.toString());
        assertEquals(before,snapshot());
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));
    }

    @ParameterizedTest @EnumSource(Command.class)
    void validPermitPersistsWithRealRequiredSemanticsAndZeroControlSql(Command command){
        prepare(command);OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;run(command);OpeningWriterW1aTest.tracing=false;
        assertTrue(sources().isEmpty());
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
    }

    @Test void comboDelegationStaysUnderTheSingleComboOwner(){
        var combo=input();combo.setName("Legacy combo");
        long id=combos.create(combo);
        assertEquals(2,jdbc.queryForObject("SELECT type FROM dish WHERE merchant_id=? AND shop_id=? AND id=?",Integer.class,M,S,id));
        var rename=new Dish();rename.setName("Renamed combo");
        combos.update(COMBO,rename);assertEquals("Renamed combo",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO));
        assertTrue(sources().isEmpty());
    }

    @Test void singleArgumentAliasCannotSkipTheGate(){
        closeLaunch();var before=snapshot();
        assertEquals(3013,assertThrows(BizException.class,()->combos.removeItem(ITEM)).getCode());
        assertEquals(before,snapshot());
        freshLaunch();combos.removeItem(ITEM);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE id=?",Integer.class,ITEM));
    }

    @Test void kitchenFalseFirstUpdateStaysInsideTheCommandCallback(){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;kitchen.setSoldOut(DISH,true);OpeningWriterW1aTest.tracing=false;
        assertEquals(1,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DISH));
        assertTrue(OpeningWriterW1aTest.SQL.stream().anyMatch(q->q.startsWith("UPDATE dish")),"kitchen callback owns the first business update");
        assertTrue(sources().isEmpty());
        OpeningTableSqlAssertions.assertNoControlSql(OpeningWriterW1aTest.SQL);
    }

    @Test void outerRequiredTransactionCommitsAndRollsBackAsOne(){
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.executeWithoutResult(status->dishes.changePrice(DISH,210L,null));
        assertEquals(210L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
        var before=snapshot();
        tx.executeWithoutResult(status->{dishes.changePrice(DISH,220L,null);status.setRollbackOnly();});
        assertEquals(before,snapshot());assertTrue(sources().isEmpty());
    }

    @Test void swallowedOrSuspendedMisuseAfterDmlPoisonsRetainedOwner(){
        var before=snapshot();var hit=new AtomicBoolean();var caught=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE dish")&&hit.compareAndSet(false,true)){
            try{dishes.setStatus(DISH,0);}catch(RuntimeException expected){caught.set(true);}}};
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,205L,null));
        OpeningWriterW1aTest.afterSql=null;assertTrue(hit.get());assertTrue(caught.get());assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);freshLaunch();
        var suspended=new AtomicBoolean();var outer=snapshot();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("UPDATE dish")&&suspended.compareAndSet(false,true)){
            var inner=new TransactionTemplate(manager);inner.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            inner.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            inner.executeWithoutResult(status->{try{dishes.setStatus(DISH,0);}catch(RuntimeException expected){caught.set(true);}});}};
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,206L,null));
        OpeningWriterW1aTest.afterSql=null;assertTrue(suspended.get());assertEquals(outer,snapshot());
    }

    @ParameterizedTest @ValueSource(strings={"tenant","identity","token"})
    void firstSqlIdentityMutationCannotBeRecapturedInLegacyPath(String mode){
        var before=snapshot();var hit=new AtomicBoolean();
        OpeningWriterW1aTest.afterSql=sql->{if(sql.startsWith("SELECT @@server_uuid")&&hit.compareAndSet(false,true))switch(mode){
            case "tenant"->TenantContext.setTenantId(M+900);case "identity"->UserContext.clear();
            default->UserContext.get().setTokenVersion(1);
        }};
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertThrows(RuntimeException.class,()->dishes.changePrice(DISH,215L,null));
        OpeningWriterW1aTest.afterSql=null;OpeningWriterW1aTest.tracing=false;
        assertTrue(hit.get());assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));assertEquals(before,snapshot());
        FixtureActors.admin(jdbc,M,A);dishes.changePrice(DISH,215L,null);
        assertEquals(215L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
    }

    @Test void environmentGatePrecedesTheLegacyPermissionCheckWhenRevoked(){
        syntheticLaunch.revokeWrite();var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        assertEquals(3013,assertThrows(BizException.class,()->dishes.changePrice(DISH,230L,null)).getCode());
        OpeningWriterW1aTest.tracing=false;
        assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(OpeningMenuTrackedEntryTest::dml));assertEquals(before,snapshot());
    }

    @Test void currentPermissionDenialKeepsItsPrecedenceWithoutRevocation(){
        jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);var before=snapshot();
        assertEquals(2003,assertThrows(BizException.class,()->dishes.changePrice(DISH,231L,null)).getCode());
        assertEquals(before,snapshot());
    }

    AutoCloseable attachStaff(){return OpeningStaffSyntheticLaunch.attach(deploymentGate,jdbc);}
    AutoCloseable attachProfile(){return OpeningProfileSyntheticLaunch.attach(deploymentGate,jdbc);}
    AutoCloseable attachTable(){return OpeningCreationSyntheticLaunch.attachLegacy(deploymentGate,jdbc);}
}
