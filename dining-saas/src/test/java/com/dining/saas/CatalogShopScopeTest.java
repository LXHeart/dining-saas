package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.store.entity.HomeBlock;
import com.dining.saas.module.store.mapper.HomeBlockItemMapper;
import com.dining.saas.module.store.service.AdminHomeBlockService;
import com.dining.saas.module.account.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL/HTTP catalog scope and full-replacement boundaries; fake IO is only a mapper latch. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(CatalogShopScopeTest.GateConfig.class)
abstract class CatalogShopScopeFixture {
    static final long M=9977000,OTHER=9977001,A=9977011,B=9977012,FOREIGN=9977013;
    static final long ROOT=9977020,STAFF=9977021,BOTH=9977022,NONE=9977023,VIEW=9977024;
    static final long CA=9977031,CB=9977032,CF=9977033,DA=9977041,DB=9977042,DF=9977043;
    static final long COMBOA=9977044,COMBOB=9977045,SA=9977051,SB=9977052,SKUA=9977061,SKUB=9977062;
    static final long HA=9977071,HB=9977072;
    static volatile CountDownLatch deleted,proceed;
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        HomeBlockItemMapper gatedItems(@org.springframework.beans.factory.annotation.Qualifier("homeBlockItemMapper") HomeBlockItemMapper actual) {
            return (HomeBlockItemMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),
                new Class<?>[]{HomeBlockItemMapper.class},(proxy,method,args)->{
                    Object result;try{result=method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                    if(method.getName().equals("delete") && Thread.currentThread().getName().equals("catalog-home-first") && deleted!=null) {
                        deleted.countDown();assertTrue(proceed.await(5,TimeUnit.SECONDS));
                    }
                    return result;
                });
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired DishService dishes;
    @Autowired ComboService combos;
    @Autowired SkuStockService stock;
    @Autowired AdminHomeBlockService home;
    @Autowired AdminPermissionService permissions;
    @Autowired AdminShopScopeService scopeService;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @BeforeEach void seed() {
        clear();
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'CAT_SCOPE','Catalog test',1),(?,'CAT_OTHER','Other test',1)",M,OTHER);
        jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,'A'),(?,?,'B'),(?,?,'Foreign')",A,M,B,M,FOREIGN,OTHER);
        account(ROOT,true,"ALL");account(STAFF,false,"SET",A);account(BOTH,false,"SET",A,B);account(NONE,false,"NONE");account(VIEW,false,"ALL");
        for(long id:List.of(STAFF,BOTH,NONE,VIEW)) {
            jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'catalog')",id+1000,M,"catalog_"+id);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",key(),M,id,id+1000);
            List<String> codes=id==VIEW?List.of("dish:view"):List.of("dish:view","dish:price:edit","home:config");
            for(String code:codes) jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",key(),M,id+1000,code);
        }
        for(long[] x:List.of(new long[]{CA,M,A},new long[]{CB,M,B},new long[]{CF,OTHER,FOREIGN}))
            jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'cat')",x[0],x[1],x[2]);
        dish(DA,M,A,CA,1,100);dish(DB,M,B,CB,1,300);dish(DF,OTHER,FOREIGN,CF,1,900);
        dish(COMBOA,M,A,CA,2,500);dish(COMBOB,M,B,CB,2,700);
        jdbc.update("INSERT INTO dish_spec(id,merchant_id,dish_id,spec_group,spec_value) VALUES(?,?,?,'size','A'),(?,?,?,'size','B')",SA,M,DA,SB,M,DB);
        jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature) VALUES(?,?,?,'a'),(?,?,?,'b')",SKUA,M,DA,SKUB,M,DB);
        jdbc.update("INSERT INTO home_block(id,merchant_id,shop_id,type,title,sort) VALUES(?,?,?,3,'A',1),(?,?,?,3,'B',1)",HA,M,A,HB,M,B);
        actor(STAFF);
    }
    @AfterEach void cleanup() {if(proceed!=null)proceed.countDown();deleted=null;proceed=null;clear();}
    void clear(){UserContext.clear();TenantContext.clear();for(String t:List.of("home_block_item","home_block","sku_stock","sku","dish_spec","combo_item","dish","dish_category","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop"))jdbc.update("DELETE FROM "+t+" WHERE merchant_id IN (?,?)",M,OTHER);jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,OTHER);}
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    void account(long id,boolean superUser,String mode,Long... shops) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'unused',?,1,?)",id,M,"cat_"+id,superUser?1:0,mode);
        for(long shop:shops)jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",key(),M,id,shop);
    }
    void dish(long id,long merchant,long shop,long category,int type,long price){jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,category_id,name,type,price) VALUES(?,?,?,?,'Dish',?,?)",id,merchant,shop,category,type,price);}
    CurrentUser actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);return u;}
    String token(long id){CurrentUser u=actor(id);return jwt.generate(id,TokenType.ADMIN,M,u.isSuperAdmin(),u.getPermissions(),false,0,u.getTokenVersion());}
    JsonNode call(String token,HttpMethod method,String path,Object body){HttpHeaders h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();}
    void denied(Runnable action){assertEquals(2003,assertThrows(BizException.class,action::run).getCode());}
    Dish input(Long shop,Long category){Dish d=new Dish();d.setShopId(shop);d.setCategoryId(category);d.setName("created");d.setType(1);d.setPrice(900L);return d;}
    AdminHomeBlockService.ItemInput ref(long id){return new AdminHomeBlockService.ItemInput(1,id,0);}
    long count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Long.class,M);}
}

/** Shared tracked contract; concrete suites opt into these cases explicitly. */
abstract class CatalogShopScopeCases extends CatalogShopScopeFixture {
    @Test void listsFilterBeforePaginationAndNoneDoesNotMeanAll(){
        var one=dishes.list(null,null,1,1);assertEquals(2,one.getTotal());assertEquals(1,one.getRecords().size());assertEquals(A,one.getRecords().get(0).getShopId());
        assertEquals(1,dishes.categories(null).size());assertEquals(1,home.blocks(null).size());
        denied(()->dishes.list(B,null,1,20));denied(()->dishes.list(null,CB,1,20));denied(()->home.blocks(B));
        actor(NONE);assertEquals(0,dishes.list(null,null,1,20).getTotal());assertTrue(dishes.categories(null).isEmpty());assertTrue(home.blocks(null).isEmpty());
        actor(ROOT);assertEquals(4,dishes.list(null,null,1,1).getTotal());assertEquals(2,home.blocks(null).size());denied(()->dishes.detail(DF));
    }
    @Test void invalidParentShopsAreExcludedBeforeAllScopeCountAndLists(){
        long foreignDish=9977090,orphanDish=9977091;
        dish(foreignDish,M,FOREIGN,CA,1,9900);dish(orphanDish,M,999999,CA,1,8800);
        jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(?,?,?,'bad foreign'),(?,?,999999,'orphan')",9977092,M,FOREIGN,9977093,M);
        jdbc.update("INSERT INTO home_block(id,merchant_id,shop_id,type,title) VALUES(?,?,?,3,'foreign'),(?,?,999999,3,'orphan')",9977094,M,FOREIGN,9977095,M);
        for(long id:List.of(ROOT,STAFF,NONE)) {
            actor(id);long expected=id==ROOT?4:id==STAFF?2:0;
            var page=dishes.list(null,null,1,1);assertEquals(expected,page.getTotal());
            assertEquals(expected/2,dishes.categories(null).size());assertEquals(expected/2,home.blocks(null).size());
            denied(()->dishes.detail(foreignDish));denied(()->dishes.detail(orphanDish));
            denied(()->dishes.changePrice(foreignDish,1L,null));denied(()->home.setStatus(9977095L,0));
        }
        assertEquals(9900,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,foreignDish));
    }
    @Test void everyDishMutationUsesActualParentShop(){
        denied(()->dishes.detail(DB));denied(()->dishes.specs(DB));
        DishCategory category=new DishCategory();category.setShopId(B);category.setName("bad");denied(()->dishes.createCategory(category));
        denied(()->dishes.updateCategory(CB,new DishCategory()));denied(()->dishes.deleteCategory(CB));
        denied(()->dishes.create(input(B,CB)));Dish d=input(A,CA);d.setId(DB);denied(()->dishes.update(d));
        denied(()->dishes.changePrice(DB,1L,null));denied(()->dishes.setStatus(DB,0));denied(()->dishes.setSoldOut(DB,1));
        assertEquals(300,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DB));assertEquals(1,jdbc.queryForObject("SELECT status FROM dish WHERE id=?",Integer.class,DB));
        assertEquals(4,count("dish"));assertEquals(2,count("dish_category"));
    }
    @Test void ownTargetCannotImportForeignCategoryOrMoveExistingDish(){
        denied(()->dishes.create(input(A,CB)));denied(()->dishes.create(input(A,CF)));
        Dish edit=input(A,CB);edit.setId(DA);denied(()->dishes.update(edit));
        actor(BOTH);edit.setShopId(B);edit.setCategoryId(CB);denied(()->dishes.update(edit));
        assertEquals(A,jdbc.queryForObject("SELECT shop_id FROM dish WHERE id=?",Long.class,DA));assertEquals(CA,jdbc.queryForObject("SELECT category_id FROM dish WHERE id=?",Long.class,DA));
    }
    @Test void clientTenantAndIdsCannotChangePersistedOwnership(){
        Dish d=input(A,CA);d.setId(DF);d.setMerchantId(OTHER);long id=dishes.create(d);assertNotEquals(DF,id);
        assertEquals(M,jdbc.queryForObject("SELECT merchant_id FROM dish WHERE id=?",Long.class,id));
        Dish edit=new Dish();edit.setId(id);edit.setMerchantId(OTHER);edit.setName("renamed");dishes.update(edit);
        assertEquals(M,jdbc.queryForObject("SELECT merchant_id FROM dish WHERE id=?",Long.class,id));assertEquals("renamed",dishes.detail(id).dish().getName());
    }
    @Test void specSkuAndOrphanIdsCannotBypassParentScope(){
        DishSpec spec=new DishSpec();spec.setDishId(DB);spec.setSpecGroup("new");spec.setSpecValue("bad");denied(()->dishes.addSpec(spec));
        denied(()->dishes.updateSpec(SB,new DishSpec()));denied(()->dishes.deleteSpec(SB));denied(()->stock.setTotal(SKUB,LocalDate.now(),5,null));denied(()->stock.view(SKUB,LocalDate.now()));
        DishSpec spoof=new DishSpec();spoof.setDishId(DB);denied(()->dishes.updateSpec(SA,spoof));
        jdbc.update("UPDATE sku SET dish_id=999999 WHERE id=?",SKUA);denied(()->stock.setTotal(SKUA,LocalDate.now(),5,null));
        assertEquals(0,count("sku_stock"));assertEquals(2,count("dish_spec"));
    }
    @Test void specHttpPathIsAuthoritativeAndLegitimateWritesWork(){
        String jwt=token(STAFF);
        JsonNode bad=call(jwt,HttpMethod.POST,"/admin/dish/"+DA+"/spec",Map.of("dishId",DB,"specGroup","size","specValue","wrong"));assertEquals(1000,bad.path("code").asInt());
        JsonNode ok=call(jwt,HttpMethod.POST,"/admin/dish/"+DA+"/spec",Map.of("specGroup","size","specValue","new"));assertEquals(0,ok.path("code").asInt());
        assertEquals(DA,jdbc.queryForObject("SELECT dish_id FROM dish_spec WHERE id=?",Long.class,ok.path("data").asLong()));
        dishes.changePrice(DA,200L,null);assertEquals(200,dishes.detail(DA).dish().getPrice());assertEquals(0,stock.setTotal(SKUA,LocalDate.now(),8,null).version());
    }
    @Test void comboRequiresAuthorizedParentAndSameShopChildren(){
        ComboItem bad=new ComboItem();bad.setDishId(DB);denied(()->combos.addItem(COMBOA,bad));
        actor(BOTH);denied(()->combos.addItem(COMBOA,bad));
        actor(STAFF);ComboItem good=new ComboItem();good.setDishId(DA);good.setQty(2);combos.addItem(COMBOA,good);assertEquals(1,combos.items(COMBOA).size());
        long itemId=combos.items(COMBOA).get(0).getId();denied(()->combos.removeItem(COMBOB,itemId));
        assertEquals(2003,call(token(STAFF),HttpMethod.DELETE,"/admin/combo/"+COMBOB+"/item/"+itemId,null).path("code").asInt());
        assertEquals(1,count("combo_item"));combos.removeItem(COMBOA,itemId);assertEquals(0,count("combo_item"));
        denied(()->combos.items(COMBOB));denied(()->combos.addItem(COMBOB,good));
    }
    @Test void malformedComboChildCannotExposeOtherShopOrOrphan(){
        jdbc.update("INSERT INTO combo_item(id,merchant_id,combo_id,dish_id,qty) VALUES(?,?,?,?,1)",9977081,M,COMBOA,DB);
        denied(()->combos.items(COMBOA));denied(()->combos.removeItem(9977081L));
        jdbc.update("UPDATE combo_item SET dish_id=999999 WHERE id=9977081");denied(()->combos.items(COMBOA));assertEquals(1,count("combo_item"));
    }
    @Test void homeMixedBatchRejectsBeforeReplacingExistingContent(){
        home.setItems(HA,List.of(ref(DA)));long initial=jdbc.queryForObject("SELECT id FROM home_block_item WHERE block_id=?",Long.class,HA);
        denied(()->home.setItems(HA,List.of(ref(DA),ref(DB))));
        actor(BOTH);denied(()->home.setItems(HA,List.of(ref(DA),ref(DB))));
        assertEquals(initial,jdbc.queryForObject("SELECT id FROM home_block_item WHERE block_id=?",Long.class,HA));
        assertThrows(BizException.class,()->home.setItems(HA,List.of(new AdminHomeBlockService.ItemInput(2,DA,0))));
        assertEquals(1,count("home_block_item"));home.setItems(HA,List.of());assertEquals(0,count("home_block_item"));
    }
    @Test void homeWritesUseActualBlockAndCannotMoveIt(){
        HomeBlock h=new HomeBlock();h.setShopId(B);h.setType(3);h.setTitle("bad");denied(()->home.create(h));
        denied(()->home.update(HB,h));denied(()->home.delete(HB));denied(()->home.setItems(HB,List.of(ref(DA))));denied(()->home.move(HB,"up"));denied(()->home.setStatus(HB,0));
        actor(BOTH);denied(()->home.update(HA,h));assertEquals(2,count("home_block"));
    }
    @Test void allScopeDoesNotGrantWriteActions(){
        actor(VIEW);assertEquals(4,dishes.list(null,null,1,20).getTotal());
        denied(()->dishes.changePrice(DA,1L,null));denied(()->home.setStatus(HA,0));denied(()->stock.setTotal(SKUA,LocalDate.now(),9,null));
    }
    @Test void preflightIdentityCannotWriteAfterRevocation(){
        CurrentUser stale=actor(STAFF);dishes.list(null,null,1,20);
        actor(ROOT);scopeService.update(STAFF,new AdminShopScopeService.Update("NONE",List.of(),0L,"catalog revoke test"),"test");
        UserContext.set(stale);assertEquals(2001,assertThrows(BizException.class,()->dishes.changePrice(DA,1L,null)).getCode());
        assertEquals(100,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DA));
    }
    @Test void partialHomeWindowUpdateChecksMergedPersistedState(){
        java.time.LocalDateTime start=java.time.LocalDateTime.of(2026,11,8,10,0),end=start.plusHours(10);
        HomeBlock initial=new HomeBlock();initial.setStartAt(start);initial.setEndAt(end);home.update(HA,initial);
        HomeBlock bad=new HomeBlock();bad.setStartAt(end.plusHours(1));
        assertEquals(1000,assertThrows(BizException.class,()->home.update(HA,bad)).getCode());
        assertEquals(start,jdbc.queryForObject("SELECT start_at FROM home_block WHERE id=?",java.time.LocalDateTime.class,HA));
        HomeBlock badEnd=new HomeBlock();badEnd.setEndAt(start.minusHours(1));
        assertEquals(1000,assertThrows(BizException.class,()->home.update(HA,badEnd)).getCode());
        HomeBlock good=new HomeBlock();good.setStartAt(start.plusHours(1));home.update(HA,good);
        assertEquals(start.plusHours(1),home.blocks(A).get(0).startAt());assertEquals(end,home.blocks(A).get(0).endAt());
    }
    @Test void equalSortMovesProduceObservableStableOrder(){
        HomeBlock second=new HomeBlock();second.setShopId(A);second.setType(3);second.setTitle("Second");long id=home.create(second);
        jdbc.update("UPDATE home_block SET sort=0 WHERE shop_id=?",A);
        assertEquals(List.of(HA,id),home.blocks(A).stream().map(AdminHomeBlockService.BlockAdminVO::id).toList());
        assertEquals(List.of(id,HA),home.move(id,"up").stream().map(AdminHomeBlockService.BlockAdminVO::id).toList());
        assertEquals(List.of(HA,id),home.move(id,"down").stream().map(AdminHomeBlockService.BlockAdminVO::id).toList());
        assertThrows(BizException.class,()->home.move(id,"down"));
    }
    @Test void emptyHomeReplacementIsSerializedAcrossDifferentActors() throws Exception {
        deleted=new CountDownLatch(1);proceed=new CountDownLatch(1);
        AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread first=new Thread(()->{try{actor(STAFF);home.setItems(HA,List.of(ref(DA)));}catch(Throwable e){failure.set(e);}finally{UserContext.clear();TenantContext.clear();}},"catalog-home-first");
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try {
            first.start();assertTrue(deleted.await(5,TimeUnit.SECONDS));
            CountDownLatch entered=new CountDownLatch(1);
            Future<?> second=pool.submit(()->{actor(BOTH);entered.countDown();try{home.setItems(HA,List.of(new AdminHomeBlockService.ItemInput(2,COMBOA,0)));}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->second.get(200,TimeUnit.MILLISECONDS));
            proceed.countDown();first.join(5000);second.get(5,TimeUnit.SECONDS);assertNull(failure.get());
            assertEquals(List.of(COMBOA),jdbc.queryForList("SELECT ref_id FROM home_block_item WHERE block_id=?",Long.class,HA));
        } finally {proceed.countDown();first.join(5000);pool.shutdownNow();}
    }
}

class CatalogShopScopeTest extends CatalogShopScopeCases {}
