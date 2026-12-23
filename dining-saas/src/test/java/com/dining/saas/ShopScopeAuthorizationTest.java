package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.account.service.*;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

/** S3A authorization boundaries against real MySQL/HTTP; business-service wiring is a separate suite. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ShopScopeAuthorizationTest.LockGateConfig.class)
class ShopScopeAuthorizationTest {
    static volatile CountDownLatch beforePermission,continuePermission,roleAccounts,hoursDeleted,continueHours;
    @org.springframework.boot.test.context.TestConfiguration
    static class LockGateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        ShopScopeResolver gatedResolver(AdminUserMapper users,com.dining.saas.module.account.mapper.AdminUserShopMapper links,
                com.dining.saas.module.merchant.mapper.ShopMapper shops,AdminPermissionService perms){
            return new ShopScopeResolver(users,links,shops,perms){
                @Override public ShopScope attachLocked(CurrentUser u,com.dining.saas.module.account.entity.AdminUser a){
                    if(Thread.currentThread().getName().equals("scope-before-permissions") && beforePermission!=null){
                        beforePermission.countDown();await(continuePermission);
                    }
                    return super.attachLocked(u,a);
                }
            };
        }
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        AuthorizationMutationGuard gatedGuard(com.dining.saas.module.merchant.mapper.MerchantMapper merchants,AdminUserMapper users,ShopScopeResolver scopes,AdminPermissionService perms,org.springframework.jdbc.core.JdbcTemplate jdbc){
            return new AuthorizationMutationGuard(merchants,users,scopes,perms,jdbc){
                @Override public Map<Long,com.dining.saas.module.account.entity.AdminUser> lockAccounts(Collection<Long> targets){
                    if(Thread.currentThread().getName().equals("scope-role-editor") && roleAccounts!=null) roleAccounts.countDown();
                    return super.lockAccounts(targets);
                }
            };
        }
    }
    static void await(CountDownLatch latch){try{assertTrue(latch.await(5,TimeUnit.SECONDS));}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new RuntimeException(ex);}}
    static final long M=9966000,OTHER=9966001,A=9966011,B=9966012,FOREIGN=9966013;
    static final long ROOT=9966020,MANAGER=9966021,AUSER=9966022,BUSER=9966023,BOTH=9966024,NONE=9966025,HIGH=9966026,ALL=9966027;
    static final long ROLE=9966030,VIEW=9966031,REFUND=9966032;
    static final String PASSWORD="Scope-test-only-123";
    static final String HASH=new BCryptPasswordEncoder().encode(PASSWORD);
    static final long TA=9966041,TA2=9966042,TB=9966043,AA=9966051,AB=9966052;
    @Autowired com.dining.saas.module.merchant.service.ShopService shops;
    @Autowired com.dining.saas.module.table.service.TableService tables;
    @Autowired com.dining.saas.module.table.service.TableConfigService tableConfig;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableEntryGate;
    @Autowired com.dining.saas.module.table.service.SessionPeopleService people;
    @Autowired com.dining.saas.module.store.service.BusinessHourService hours;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.dining.saas.module.merchant.service.ShopResourceService resource;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired ShopScopeResolver scopes;
    @Autowired AdminShopScopeService scopeService;
    @Autowired AdminAccountService accounts;
    @Autowired AdminRoleService roles;
    @Autowired AdminAuthService auth;
    @Autowired AdminPermissionService permissions;
    @Autowired AdminUserMapper users;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager txManager;
    com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch staffLaunch;
    @BeforeEach void attachStaffPermit(org.junit.jupiter.api.TestInfo info){
        if(Set.of("scopesComeFromDatabaseAndEmptyNeverMeansAll",
                "newNullShopAndLegacyProfileNullCannotExpandScope",
                "grantChecksOldAndNewScopesAndForeignShop",
                "compareAndSwapAuditAndTokenRevocationAreAtomic",
                "cannotGiveUnheldActionPermissionsOrResetMorePowerfulCredentials",
                "sharedRoleCannotAffectAnOutOfScopeHolder",
                "unsupportedImpersonationAndDisabledMerchantFailClosed",
                "concurrentSameVersionOnlyOneCommits",
                "stalePreflightCannotAuthorizeAWriteAfterRevocation",
                "shortWriteLockSerializesBeforeScopeRevocation",
                "httpScopeMutationEnforcesPermissionAndReturnsCurrentScope",
                "statusThreeAuthorizationRechecksSafetyAndAuthorityAfterRealMerchantLockWait",
                "actualOpenWaitsForRevocationAndCannotCommitWithOldToken",
                "inheritedRepeatableReadTransactionIsRejectedBeforeAuthorizationWrites",
                "roleRevocationDoesNotLockBindingsBeforeWaitingForBusinessActor").contains(info.getTestMethod().orElseThrow().getName()))
            staffLaunch=com.dining.saas.module.merchant.service.OpeningStaffSyntheticLaunch.attach(tableEntryGate,jdbc);
    }
    @AfterEach void closeStaffPermit(){if(staffLaunch!=null){staffLaunch.close();staffLaunch=null;}}
    @BeforeEach void seed() {
        clear();
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'SCOPE_TEST','Scope test',1),(?,'SCOPE_OTHER','Other',1)",M,OTHER);
        jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,'A1'),(?,?,'A2'),(?,?,'B1')",A,M,B,M,FOREIGN,OTHER);
        FixtureEntitlements.active(jdbc,M);
        admin(ROOT,"root",true,"ALL");admin(MANAGER,"manager",false,"SET",A);admin(AUSER,"auser",false,"SET",A);
        admin(BUSER,"buser",false,"SET",B);admin(BOTH,"both",false,"SET",A,B);admin(NONE,"none",false,"NONE");
        admin(HIGH,"high",false,"SET",A);admin(ALL,"all",false,"ALL");
        role(ROLE,"manager",11,1);role(VIEW,"viewer",1);role(REFUND,"refund",6);
        for(long id:List.of(MANAGER,ALL)) bind(id,ROLE);
        for(long id:List.of(AUSER,BUSER,BOTH,NONE)) bind(id,VIEW);
        bind(HIGH,REFUND);actor(ROOT);
    }
    @AfterEach void cleanup() {if(continuePermission!=null)continuePermission.countDown();beforePermission=null;continuePermission=null;roleAccounts=null;if(continueHours!=null)continueHours.countDown();hoursDeleted=null;continueHours=null;clear();}
    void clear() {
        UserContext.clear();TenantContext.clear();
        for(String t:List.of("dining_session_people_request","dining_session_participant","dining_session","dining_table","table_area","business_hour","shop_calendar_request","shop_calendar_rule","shop_calendar","shop_opening_evidence","opening_source_revision","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","resource_request","shop"))
            jdbc.update("DELETE FROM "+t+" WHERE merchant_id IN (?,?)",M,OTHER);
        FixtureEntitlements.cleanup(jdbc,M);
        jdbc.update("DELETE FROM merchant WHERE id IN (?,?)",M,OTHER);
    }
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    void admin(long id,String name,boolean superAdmin,String mode,Long... ids){
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,?,?,1,?)",id,M,name,HASH,superAdmin?1:0,mode);
        for(long shop:ids)jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",key(),M,id,shop);
    }
    void role(long id,String name,long... perms){
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,?)",id,M,name,name);
        for(long p:perms)jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",key(),M,id,p);
    }
    void bind(long id,long role){jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",key(),M,id,role);}
    CurrentUser actor(long id){
        TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);
        u.setSuperAdmin(id==ROOT);u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));
        u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));UserContext.set(u);return u;
    }
    String token(long id){CurrentUser u=actor(id);return jwt.generate(id,TokenType.ADMIN,M,u.isSuperAdmin(),u.getPermissions(),false,0,u.getTokenVersion());}
    JsonNode call(String token,HttpMethod method,String path,Object body){
        HttpHeaders h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    AdminShopScopeService.Update update(String mode,Long version,Long... ids){return new AdminShopScopeService.Update(mode,List.of(ids),version,"test authorized change");}
    void denied(Runnable r){assertEquals(2003,assertThrows(BizException.class,r::run).getCode());}
    <T>T transaction(Supplier<T> action){TransactionTemplate tx=new TransactionTemplate(txManager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx.execute(s->action.get());}
    long count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Long.class,M);}
    @Test void scopesComeFromDatabaseAndEmptyNeverMeansAll(){
        actor(ROOT);assertEquals(ShopScope.Mode.ALL,scopes.resolve(UserContext.get()).mode());
        actor(MANAGER);assertEquals(Set.of(A),scopes.resolve(UserContext.get()).shopIds());denied(()->scopes.requested(B));denied(()->scopes.requested(FOREIGN));
        actor(NONE);assertEquals(ShopScope.Mode.NONE,scopes.resolve(UserContext.get()).mode());denied(()->scopes.requested(A));
        actor(ROOT);scopeService.update(AUSER,update("SET",0L),"test");actor(AUSER);assertEquals(ShopScope.Mode.NONE,scopes.resolve(UserContext.get()).mode());
    }
    @Test void newNullShopAndLegacyProfileNullCannotExpandScope(){
        actor(MANAGER);assertEquals(3013,assertThrows(BizException.class,()->accounts.create("new-none",PASSWORD,"New",null)).getCode());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user WHERE merchant_id=? AND username='new-none'",Integer.class,M));assertEquals(ShopScope.Mode.NONE,scopeService.get(NONE).mode());
        accounts.update(AUSER,"Changed",null,"test");assertEquals(Set.of(A),scopeService.get(AUSER).shopIds());
        assertThrows(BizException.class,()->accounts.update(AUSER,"Changed",B,"test"));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void grantChecksOldAndNewScopesAndForeignShop(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        actor(MANAGER);denied(()->scopeService.update(BOTH,update("SET",0L,A),"test"));
        denied(()->scopeService.update(AUSER,update("SET",0L,B),"test"));denied(()->scopeService.update(NONE,update("ALL",0L),"test"));
        denied(()->scopeService.update(NONE,update("SET",0L,FOREIGN),"test"));
        assertEquals(0,count("admin_operation_log"));assertEquals(0,jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,AUSER));
        assertEquals(Set.of(A),scopeService.update(NONE,update("SET",0L,A),"test").shopIds());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void compareAndSwapAuditAndTokenRevocationAreAtomic(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String old=token(AUSER);actor(ROOT);var result=scopeService.update(AUSER,update("SET",0L,A,B),"test");assertEquals(1,result.authorizationVersion());
        assertEquals(2001,call(old,HttpMethod.GET,"/admin/me",null).path("code").asInt());
        assertEquals(3014,assertThrows(BizException.class,()->scopeService.update(AUSER,update("NONE",0L),"test")).getCode());
        assertEquals(1,count("admin_operation_log"));assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_user_shop WHERE user_id=?",Long.class,AUSER));
        assertEquals(0,call(token(AUSER),HttpMethod.GET,"/admin/me",null).path("code").asInt());
    }
    @Test void listAndPageCountUseCompleteTargetScope(){
        actor(MANAGER);var result=accounts.list(1,1);assertEquals(4,result.getTotal()); // manager, A-user, NONE and high-permission A-user
        assertEquals(1,result.getRecords().size());var all=accounts.list(1,30);assertEquals(Set.of(MANAGER,AUSER,NONE,HIGH),new HashSet<>(all.getRecords().stream().map(AdminAccountService.AccountView::id).toList()));
        actor(NONE);assertEquals(1,accounts.list(1,20).getTotal());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void cannotGiveUnheldActionPermissionsOrResetMorePowerfulCredentials(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        actor(MANAGER);denied(()->accounts.assignRoles(AUSER,List.of(REFUND),"test"));
        denied(()->accounts.resetPassword(HIGH,"New-password-123","test"));
        actor(ALL);denied(()->accounts.resetPassword(ROOT,"New-password-123","test"));
        actor(ROOT);accounts.resetPassword(AUSER,"New-password-123","test");
        assertDoesNotThrow(()->auth.login("SCOPE_TEST","auser","New-password-123","test"));
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void sharedRoleCannotAffectAnOutOfScopeHolder(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        bind(BUSER,ROLE);actor(MANAGER);denied(()->roles.bindPermissions(ROLE,List.of(11L),"test"));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM admin_role_permission WHERE role_id=?",Long.class,ROLE));
        actor(ROOT);roles.bindPermissions(ROLE,List.of(11L),"test");
        for(long id:List.of(MANAGER,ALL,BUSER))assertEquals(1,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));
    }
    @Test void claimsDoNotCreateActionsAbsentFromLiveRoles(){
        CurrentUser u=actor(AUSER);u.setPermissions(Set.of("account:manage","overview:view"));scopes.resolve(u);
        assertFalse(u.hasPermission("account:manage"));assertTrue(u.hasPermission("overview:view"));
        denied(()->accounts.create("bad",PASSWORD,"Bad",null));
    }
    @Test void onboardingSuperKeepsOnlyAllowedClaims(){
        jdbc.update("UPDATE merchant SET status=2 WHERE id=?",M);
        var login=auth.login("SCOPE_TEST","root",PASSWORD,"test");assertFalse(login.user().isSuperAdmin());
        assertTrue(login.user().hasPermission("pay:config"));UserContext.set(login.user());scopes.resolve(login.user());
        assertTrue(login.user().hasPermission("pay:config"));assertFalse(login.user().hasPermission("order:refund"));
        JsonNode me=call(login.token(),HttpMethod.GET,"/admin/me",null);assertEquals(0,me.path("code").asInt(),me.toString());
        assertFalse(me.path("data").path("superAdmin").asBoolean());
    }
    @Test void unsupportedImpersonationAndDisabledMerchantFailClosed(){
        CurrentUser u=actor(ROOT);u.setTokenType(TokenType.ADMIN_IMPERSONATE);denied(()->scopes.resolve(u));
        actor(ROOT);jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
        assertEquals(2001,assertThrows(BizException.class,()->scopeService.update(AUSER,update("NONE",0L),"test")).getCode());
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void selfPasswordChangeAndLogoutRevokeAtomically(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String old=token(AUSER);auth.changePassword(AUSER,PASSWORD,"Changed-password-123");
        assertEquals(2001,call(old,HttpMethod.GET,"/admin/me",null).path("code").asInt());
        var login=auth.login("SCOPE_TEST","auser","Changed-password-123","test");UserContext.set(login.user());auth.logout("test");
        assertEquals(2001,call(login.token(),HttpMethod.GET,"/admin/me",null).path("code").asInt());
    }
    @Test void concurrentSameVersionOnlyOneCommits() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(String mode:List.of("NONE","ALL"))results.add(pool.submit(()->{actor(ROOT);try{start.await();scopeService.update(AUSER,update(mode,0L),"test");return 0;}catch(BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}}));
            start.countDown();List<Integer> codes=new ArrayList<>();for(var f:results)codes.add(f.get(8,TimeUnit.SECONDS));Collections.sort(codes);assertEquals(List.of(0,3014),codes);assertEquals(1,count("admin_operation_log"));
        }finally{pool.shutdownNow();}
    }
    @Test void stalePreflightCannotAuthorizeAWriteAfterRevocation(){
        CurrentUser stale=actor(MANAGER);scopes.resolve(stale);actor(ROOT);scopeService.update(MANAGER,update("NONE",0L),"test");UserContext.set(stale);
        assertEquals(2001,assertThrows(BizException.class,()->transaction(()->scopes.lockForWrite())).getCode());
    }
    @Test void shortWriteLockSerializesBeforeScopeRevocation() throws Exception {
        CountDownLatch locked=new CountDownLatch(1),finish=new CountDownLatch(1),revokeStarted=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            Future<?> write=pool.submit(()->{actor(MANAGER);try {transaction(()->{scopes.lockForWrite().require(A);locked.countDown();try{assertTrue(finish.await(5,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}jdbc.update("UPDATE admin_user SET real_name='scope-guard-write' WHERE id=?",MANAGER);return null;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(locked.await(5,TimeUnit.SECONDS));
            Future<?> revoke=pool.submit(()->{actor(ROOT);revokeStarted.countDown();try{scopeService.update(MANAGER,update("NONE",0L),"test");}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(revokeStarted.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->revoke.get(150,TimeUnit.MILLISECONDS));
            finish.countDown();write.get(5,TimeUnit.SECONDS);revoke.get(5,TimeUnit.SECONDS);
            assertEquals("scope-guard-write",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,MANAGER));actor(MANAGER);assertEquals(ShopScope.Mode.NONE,scopes.resolve(UserContext.get()).mode());
        }finally{finish.countDown();pool.shutdownNow();}
    }
    @ParameterizedTest @ValueSource(ints={1,3}) void httpScopeMutationEnforcesPermissionAndReturnsCurrentScope(int merchantStatus){
        jdbc.update("UPDATE merchant SET status=? WHERE id=?",merchantStatus,M);
        String deniedToken=token(AUSER);assertEquals(2003,call(deniedToken,HttpMethod.PUT,"/admin/account/"+AUSER+"/shop-scope",update("ALL",0L)).path("code").asInt());
        String permitted=token(MANAGER);var out=call(permitted,HttpMethod.PUT,"/admin/account/"+NONE+"/shop-scope",update("SET",0L,A));assertEquals(0,out.path("code").asInt(),out.toString());
        var me=call(token(NONE),HttpMethod.GET,"/admin/me",null);assertEquals("SET",me.path("data").path("shopScope").path("mode").asText());
    }
    @ParameterizedTest @ValueSource(strings={"merchant", "permission", "scope"})
    void statusThreeAuthorizationRechecksSafetyAndAuthorityAfterRealMerchantLockWait(String revoked) throws Exception {
        jdbc.update("UPDATE merchant SET status=3 WHERE id=?",M);
        CurrentUser stale=actor(MANAGER);scopes.resolve(stale);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        try {
            Future<?> revoke=pool.submit(()->transaction(()->{
                jdbc.queryForObject("SELECT id FROM merchant WHERE id=? FOR UPDATE",Long.class,M);
                if(revoked.equals("merchant"))jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);
                else if(revoked.equals("permission"))jdbc.update("DELETE FROM admin_role_permission WHERE role_id=? AND perm_id=11",ROLE);
                else jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",MANAGER);
                held.countDown();await(release);return null;
            }));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<Integer> write=pool.submit(()->{
                TenantContext.setTenantId(M);UserContext.set(stale);
                try {accounts.update(AUSER,"must-not-commit",null,"test");return 0;}
                catch(BizException ex){return ex.getCode();}
                finally{UserContext.clear();TenantContext.clear();}
            });
            boolean observed=false;long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            while(System.nanoTime()<until){
                if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='merchant'",Integer.class)>0){observed=true;break;}
                Thread.sleep(10);
            }
            assertTrue(observed,"must observe actual merchant X-lock wait");
            release.countDown();revoke.get(5,TimeUnit.SECONDS);
            assertEquals(revoked.equals("merchant")?2001:2003,write.get(5,TimeUnit.SECONDS));
            assertNotEquals("must-not-commit",jdbc.queryForObject("SELECT real_name FROM admin_user WHERE id=?",String.class,AUSER));
            assertEquals(0,count("admin_operation_log"));
        } finally {release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(8,TimeUnit.SECONDS));}
    }
    void tableSeed(){
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,5)",key(),M,ROLE);
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name) VALUES(?,?,?,'A area'),(?,?,?,'B area')",AA,M,A,AB,M,B);
        for(long id:List.of(TA,TA2,TB))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,qr_token,seats,status) VALUES(?,?,?,?,?,?,4,0)",id,M,id==TB?B:A,id==TB?AB:AA,"T"+id,"scope-qr-"+id);
        actor(MANAGER);
    }
    void salesReady(){for(long shop:List.of(A,B)){FixtureShopOpening.opened(jdbc,txManager,M,shop,shop+1000);FixtureShopCalendar.set(jdbc,txManager,M,shop,FixtureShopCalendar.allDay());}}
    @Test void shopAndTableListsAreSqlScopedIncludingOmittedShop(){
        tableSeed();assertEquals(1,shops.list(1,1).getTotal());assertEquals(A,shops.list(1,5).getRecords().get(0).getId());
        var list=tables.list(null);assertEquals(1,list.areas().size());assertEquals(2,list.areas().get(0).tables().size());
        denied(()->tables.list(B));denied(()->shops.detail(B));denied(()->hours.list(B));denied(()->tableConfig.areas(B));
        actor(NONE);assertEquals(0,shops.list(1,20).getTotal());assertTrue(tables.list(null).areas().isEmpty());
        actor(ALL);assertEquals(2,shops.list(1,20).getTotal());assertEquals(2,tables.list(null).areas().size());
    }
    @Test void tableWritesCheckRealObjectAndAreaParentBeforeMutation(){
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        tableSeed();
        denied(()->tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TB,2)));
        denied(()->tables.resetQrCode(TB));denied(()->tableConfig.deleteTable(TB));
        var input=new com.dining.saas.module.table.entity.DiningTable();input.setShopId(A);input.setAreaId(AB);input.setTableNo("fake-parent");
        denied(()->tableConfig.createTable(input));denied(()->tableConfig.updateTable(TA,input));
        assertEquals(3,count("dining_table"));assertEquals(0,count("dining_session"));assertEquals("scope-qr-"+TB,jdbc.queryForObject("SELECT qr_token FROM dining_table WHERE id=?",String.class,TB));
        var area=new com.dining.saas.module.table.entity.TableArea();area.setShopId(B);area.setName("forged");denied(()->tableConfig.createArea(area));assertEquals(2,count("table_area"));
        }
    }
    @Test void legitimateTableAndPeopleFlowUsesSameScope(){
        tableSeed();salesReady();var opened=tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TA,2));
        var result=people.update(opened.sessionNo(),new com.dining.saas.module.table.service.SessionPeopleService.Request(3,0L,"scope-people-1"),true);assertEquals(3,result.peopleCount());
        tables.transfer(new com.dining.saas.module.table.service.TableService.TransferRequest(opened.sessionNo(),TA2));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,TA));
        tables.close(new com.dining.saas.module.table.service.TableService.CloseRequest(TA2));assertEquals(0,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,TA2));
        assertEquals(1,count("dining_session_people_request"));
    }
    @Test void mergeAndTransferCheckAllShopsAtomically(){
        tableSeed();salesReady();actor(ROOT);var a=tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TA,2));var b=tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TB,2));
        actor(MANAGER);denied(()->tables.merge(new com.dining.saas.module.table.service.TableService.MergeRequest(a.sessionNo(),b.sessionNo())));
        denied(()->tables.transfer(new com.dining.saas.module.table.service.TableService.TransferRequest(a.sessionNo(),TB)));
        denied(()->people.update(b.sessionNo(),new com.dining.saas.module.table.service.SessionPeopleService.Request(4,0L,"b-denied"),true));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=? AND status=1",Long.class,M));assertEquals(0,count("dining_session_people_request"));
    }
    void editResource(long shop,String key,String version,String name){
        var n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",version).put("reason","scope test");n.putObject("patch").put("name",name);
        resource.update(shop,com.dining.saas.module.merchant.dto.ShopResourceInput.parse(n.toString(),"UPDATE",null));
    }
    void replaceResourceHours(long shop,String key,String version,int day){
        var n=json.createObjectNode().put("contractVersion",2).put("requestId",key).put("expectedVersion",version).put("reason","scope hours");n.putArray("hours").addObject().put("dayType",day).put("openTime","09:00").put("closeTime","20:00");
        resource.saveHours(shop,com.dining.saas.module.merchant.dto.ShopResourceInput.parse(n.toString(),"HOURS",null));
    }
    void waitForLock(String table,int count)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        do{int n=jdbc.queryForObject("SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?",Integer.class,table);if(n>=count)return;Thread.sleep(10);}while(System.nanoTime()<deadline);fail("No actual lock wait on "+table);
    }
    @Test void shopAndHoursWritesAreScopedAndDoNotInheritAllFromAction(){
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        tableSeed();editResource(A,"edit-a","0","updated A");assertEquals("updated A",shops.detail(A).getName());
        denied(()->editResource(B,"edit-b","0","forbidden"));assertEquals(3013,assertThrows(BizException.class,()->shops.create(new com.dining.saas.module.merchant.entity.Shop())).getCode());
        replaceResourceHours(A,"hours-a","1",1);assertEquals(1,hours.list(A).size());
        denied(()->replaceResourceHours(B,"hours-b","0",1));assertEquals(1,count("business_hour"));
        }
    }
    @Test void actualOpenWaitsForRevocationAndCannotCommitWithOldToken() throws Exception {
        tableSeed();salesReady();CurrentUser stale=actor(MANAGER);scopes.resolve(stale);
        CountDownLatch revoked=new CountDownLatch(1),release=new CountDownLatch(1),started=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Future<?> revoke=pool.submit(()->{actor(ROOT);try{transaction(()->{scopeService.update(MANAGER,update("NONE",0L),"test");revoked.countDown();try{assertTrue(release.await(5,TimeUnit.SECONDS));}catch(InterruptedException ex){throw new RuntimeException(ex);}return null;});}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(revoked.await(5,TimeUnit.SECONDS));
            Future<Integer> write=pool.submit(()->{TenantContext.setTenantId(M);UserContext.set(stale);started.countDown();try{tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TA,2));return 0;}catch(BizException ex){return ex.getCode();}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(started.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->write.get(150,TimeUnit.MILLISECONDS));release.countDown();revoke.get(5,TimeUnit.SECONDS);assertEquals(2001,write.get(5,TimeUnit.SECONDS));assertEquals(0,count("dining_session"));
        }finally{release.countDown();pool.shutdownNow();}
    }

    @Test void inconsistentTableSessionParentsCannotCloseAnotherShop(){
        tableSeed();salesReady();actor(ROOT);var a=tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TA,2));var b=tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TB,2));
        Long other=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=? AND session_no=?",Long.class,M,b.sessionNo());
        jdbc.update("UPDATE dining_table SET session_id=? WHERE id=?",other,TA);actor(MANAGER);
        denied(()->tables.close(new com.dining.saas.module.table.service.TableService.CloseRequest(TA)));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=? AND status=1",Long.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?",Integer.class,TA));assertEquals(other,jdbc.queryForObject("SELECT session_id FROM dining_table WHERE id=?",Long.class,TA));
        jdbc.update("UPDATE dining_table SET session_id=(SELECT id FROM dining_session WHERE merchant_id=? AND session_no=?),shop_id=? WHERE id=?",M,a.sessionNo(),B,TA);
        assertThrows(BizException.class,()->people.update(a.sessionNo(),new com.dining.saas.module.table.service.SessionPeopleService.Request(6,0L,"bad-parent"),true));assertEquals(0,count("dining_session_people_request"));
    }
    @Test void inheritedRepeatableReadTransactionIsRejectedBeforeAuthorizationWrites(){
        actor(ROOT);TransactionTemplate rr=new TransactionTemplate(txManager);rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(IllegalStateException.class,()->rr.execute(status->scopeService.update(AUSER,update("NONE",0L),"test")));
        assertEquals(0,count("admin_operation_log"));assertEquals("SET",jdbc.queryForObject("SELECT scope_mode FROM admin_user WHERE id=?",String.class,AUSER));
    }
    @Test void overlappingSetShopUpdatesSerializeAtGuardAndStaleVersionConflicts() throws Exception {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        tableSeed();bind(BOTH,ROLE);jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",key(),M,MANAGER,B);
        ExecutorService pool=Executors.newFixedThreadPool(3);CountDownLatch held=new CountDownLatch(1),go=new CountDownLatch(1);
        try{
            var holder=pool.submit(()->transaction(()->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();await(go);return null;}));assertTrue(held.await(5,TimeUnit.SECONDS));
            List<Future<Integer>> results=new ArrayList<>();
            for(long id:List.of(MANAGER,BOTH))results.add(pool.submit(()->{actor(id);try{editResource(A,"overlap-"+id,"0","Updated by "+id);return 0;}catch(BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}}));
            waitForLock("merchant_entitlement_guard",2);go.countDown();holder.get(5,TimeUnit.SECONDS);assertEquals(Set.of(0,3014),Set.of(results.get(0).get(5,TimeUnit.SECONDS),results.get(1).get(5,TimeUnit.SECONDS)));
            assertEquals(1,count("resource_request"));assertTrue(jdbc.queryForObject("SELECT name FROM shop WHERE id=?",String.class,A).startsWith("Updated by "));
        }finally{go.countDown();pool.shutdownNow();}
        }
    }
    @Test void roleRevocationDoesNotLockBindingsBeforeWaitingForBusinessActor() throws Exception {
        tableSeed();salesReady();beforePermission=new CountDownLatch(1);continuePermission=new CountDownLatch(1);roleAccounts=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Future<?> write=pool.submit(()->{Thread.currentThread().setName("scope-before-permissions");actor(MANAGER);try{tables.open(new com.dining.saas.module.table.service.TableService.OpenRequest(TA,2));}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(beforePermission.await(5,TimeUnit.SECONDS));
            Future<?> revoke=pool.submit(()->{Thread.currentThread().setName("scope-role-editor");actor(ROOT);try{roles.bindPermissions(ROLE,List.of(11L),"test");}finally{UserContext.clear();TenantContext.clear();}});
            waitForLock("merchant",1);continuePermission.countDown();write.get(8,TimeUnit.SECONDS);revoke.get(8,TimeUnit.SECONDS);
            assertEquals(1,count("dining_session"));actor(MANAGER);denied(()->tables.close(new com.dining.saas.module.table.service.TableService.CloseRequest(TA)));
        }finally{continuePermission.countDown();pool.shutdownNow();}
    }

    /* concurrentFullHoursReplacement: A1 test redesign per docs/development/saas-foundation/tasks/
     * gatedebt-concurrent-scoping-20261112.md (§2.1 form, §2.3 acceptance) under ruling
     * D-SAAS-DEV-GATEDEBT-A1-20261112 (T-GATEDEBT-A1-20261112). The pre-wiring form hung the first
     * production HOURS writer inside a caller-managed transaction (SUPPORTS joined it) to keep the
     * commit point under test control; after the Nov 10 writer wiring, creationBoundary
     * (OpeningWriterTx:74) rejects any caller-owned transaction unconditionally, so that shape is an
     * impossible production form and stays structurally red (falsified at runtime in
     * opening-cov02b-gatedebt-probe001, see resume-gatedebt-backend-20261112 §5). All four original
     * assertions are carried over without weakening: (1) exactly one winner (0) and one loser (3014)
     * serialized at merchant_entitlement_guard; (2) the winner's DELETE+INSERT leaves exactly one
     * business_hour row (full replacement never merges); (3) dayType equals the winner's payload value,
     * mapped from the winner's return code (no assertion freedom); (4) exactly one immutable
     * resource_request receipt. The concurrency window is now held by a fixture transaction (raw
     * FOR UPDATE on merchant_entitlement_guard, the same fixture shape as the sibling
     * overlappingSetShopUpdates... example) while both writers run the full production saveHours path
     * in their own writer transactions; the loser's 3014 is still produced by the production under-lock
     * version recheck (ShopResourceService.change precheck / conditional UPDATE). */
    @Test void concurrentFullHoursReplacementDoesNotMergeTwoEmptySetWrites() throws Exception {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        tableSeed();bind(AUSER,ROLE);CountDownLatch held=new CountDownLatch(1),go=new CountDownLatch(1);
        ExecutorService pool=Executors.newFixedThreadPool(3);
        try{
            var holder=pool.submit(()->transaction(()->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);held.countDown();await(go);return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            List<Future<Integer>> results=new ArrayList<>();
            results.add(pool.submit(()->{actor(MANAGER);try{replaceResourceHours(A,"first-hour","0",1);return 0;}catch(BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}}));
            results.add(pool.submit(()->{actor(AUSER);try{replaceResourceHours(A,"second-hour","0",2);return 0;}catch(BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}}));
            waitForLock("merchant_entitlement_guard",2);go.countDown();holder.get(5,TimeUnit.SECONDS);
            int r0=results.get(0).get(5,TimeUnit.SECONDS),r1=results.get(1).get(5,TimeUnit.SECONDS);
            assertEquals(Set.of(0,3014),Set.of(r0,r1));
            actor(MANAGER);assertEquals(1,hours.list(A).size());assertEquals(r0==0?1:2,hours.list(A).get(0).getDayType());assertEquals(1,count("resource_request"));
        }finally{go.countDown();pool.shutdownNow();}
        }
    }
    @Test void unconvertedRoutesRefuseLimitedAccountsWhileScopeOptionsRemainAvailable(){
        String limited=token(MANAGER);
        assertEquals(0,call(limited,HttpMethod.GET,"/admin/report/overview",null).path("code").asInt()); // report now has SQL scope support
        var options=call(limited,HttpMethod.GET,"/admin/shop/options",null);assertEquals(0,options.path("code").asInt());assertEquals(1,options.path("data").size());
        assertEquals(String.valueOf(A),options.path("data").get(0).path("id").asText());
        var none=call(token(NONE),HttpMethod.GET,"/admin/shop/options",null);assertEquals(0,none.path("data").size());
    }

}
