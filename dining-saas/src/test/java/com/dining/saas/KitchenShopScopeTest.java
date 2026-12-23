package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.pay.service.PaymentAnomalyService;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="dining.pay.require-config-on-order=false")
@org.springframework.context.annotation.Import({KitchenShopScopeTest.GateConfig.class,KitchenShopScopeTest.RaceConfig.class})
class KitchenShopScopeTest {
    static final long M=9980000,A=9980011,B=9980012,ROOT=9980020,STAFF=9980021,VIEW=9980022;
    static final long TA=9980031,TB=9980032,TARGET=9980033,EMPTY=9980034,DA=9980041,DB=9980042;
    static volatile CountDownLatch beforeActor,continueActor,atRefundItem,continueRefundItem,atKitchenOrder;
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.account.mapper.AdminUserMapper gatedActor(@org.springframework.beans.factory.annotation.Qualifier("adminUserMapper") com.dining.saas.module.account.mapper.AdminUserMapper actual){
            return (com.dining.saas.module.account.mapper.AdminUserMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.account.mapper.AdminUserMapper.class},(proxy,method,args)->{
                if(method.getName().equals("selectOne") && Thread.currentThread().getName().equals("kitchen-before-actor")
                        && args!=null && args[0] instanceof com.baomidou.mybatisplus.core.conditions.Wrapper<?> w
                        && w.getSqlSegment().contains("FOR UPDATE") && beforeActor!=null){
                    assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                    assertEquals(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED,org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                    beforeActor.countDown();assertTrue(continueActor.await(5,TimeUnit.SECONDS));
                }
                try{return method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class RaceConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper gatedKitchenItems(@org.springframework.beans.factory.annotation.Qualifier("kitchenOrderItemMapper") com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper actual){
            return (com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper.class},(proxy,method,args)->{
                if(method.getName().equals("updateById") && Thread.currentThread().getName().equals("scope-refund-write") && atRefundItem!=null){atRefundItem.countDown();assertTrue(continueRefundItem.await(5,TimeUnit.SECONDS));}
                try{return method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.order.mapper.OrderMapper gatedOrders(@org.springframework.beans.factory.annotation.Qualifier("orderMapper") com.dining.saas.module.order.mapper.OrderMapper actual){
            return (com.dining.saas.module.order.mapper.OrderMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.order.mapper.OrderMapper.class},(proxy,method,args)->{
                if(method.getName().equals("lockByOrderNo") && Thread.currentThread().getName().equals("scope-kitchen-write") && atKitchenOrder!=null)atKitchenOrder.countDown();
                try{return method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired com.dining.saas.module.kitchen.service.KitchenService kitchen;
    @Autowired StaffOrderService staff;
    @Autowired OrderService orders;
    @Autowired RefundService refunds;
    @Autowired com.dining.saas.module.pay.service.RefundNotifyTxService refundNotify;
    @Autowired TableService tables;
    @Autowired PaymentAnomalyService anomalies;
    @Autowired AdminPermissionService permissions;
    @Autowired com.dining.saas.module.account.service.AdminShopScopeService scopeChanges;
    @Autowired com.dining.saas.module.account.service.AdminRoleService roleChanges;
    @Autowired com.dining.saas.module.pay.crypto.SecretCipher cipher;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired com.dining.saas.module.kitchen.ws.KitchenWsRegistry sockets;
    @Autowired com.dining.saas.module.kitchen.ws.KdsPushDispatcher dispatcher;
    @Autowired com.dining.saas.module.platform.service.PlatformMerchantService platformMerchants;
    @Autowired com.dining.saas.module.entitlement.service.EntitlementReader entitlements;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch menuLaunch;
    @org.junit.jupiter.api.BeforeEach void attachMenuLaunch(){menuLaunch=com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attachWithExtraScope(deploymentGate,jdbc,List.of("AdminShopScopeService.update"));}
    @org.junit.jupiter.api.AfterEach void detachMenuLaunch(){if(menuLaunch!=null){menuLaunch.close();menuLaunch=null;}}
    String sa,sb,targetSession,oa,ob;long orderA,orderB,ka,kb,ia,ib;
    @BeforeEach void seed(){
        clear();jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'KITCHEN_SCOPE','Kitchen scope',1)",M);
        FixtureEntitlements.active(jdbc,M);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'A',1,1),(?,?,'B',1,1)",A,M,B,M);
        for(long id:List.of(TA,TB,TARGET,EMPTY))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,4,?,0)",id,M,id==TB?B:A,"T"+id,"kitchen_scope_"+id);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'A dish',1,100,1,0),(?,?,?,'B dish',1,300,1,0)",DA,M,A,DB,M,B);
        FixtureShopOpening.opened(jdbc,manager,M,A,M+80);FixtureShopOpening.opened(jdbc,manager,M,B,M+81);
        FixtureShopCalendar.set(jdbc,manager,M,A,FixtureShopCalendar.allDay());FixtureShopCalendar.set(jdbc,manager,M,B,FixtureShopCalendar.allDay());
        FixtureActors.admin(jdbc,M,ROOT);
        for(long id:List.of(STAFF,VIEW)){
            jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'unused',0,1,?)",id,M,"staff_"+id,id==VIEW?"ALL":"SET");
            if(id==STAFF)jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",id+100,M,id,A);
            jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'staff')",id+1000,M,"staff_"+id);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id+2000,M,id,id+1000);
            for(String code:id==VIEW?List.of("table:operate"):List.of("table:operate","order:settle","order:refund","kitchen:view","kitchen:cancel","dish:price:edit"))jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?",key(),M,id+1000,code);
        }
        sa=tables.open(new TableService.OpenRequest(TA,2)).sessionNo();sb=tables.open(new TableService.OpenRequest(TB,2)).sessionNo();targetSession=tables.open(new TableService.OpenRequest(TARGET,2)).sessionNo();
        oa=staff.create(new StaffOrderService.CreateRequest(sa,lines(DA),"test")).orderNo();ob=staff.create(new StaffOrderService.CreateRequest(sb,lines(DB),"test")).orderNo();
        orderA=jdbc.queryForObject("SELECT id FROM `order` WHERE order_no=?",Long.class,oa);orderB=jdbc.queryForObject("SELECT id FROM `order` WHERE order_no=?",Long.class,ob);
        actor(ROOT);staff.settle(cash(oa,100));staff.settle(cash(ob,300));
        ka=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,orderA);kb=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE order_id=?",Long.class,orderB);
        ia=jdbc.queryForObject("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,ka);ib=jdbc.queryForObject("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,kb);actor(STAFF);
    }
    @AfterEach void cleanup(){if(continueActor!=null)continueActor.countDown();beforeActor=null;continueActor=null;if(continueRefundItem!=null)continueRefundItem.countDown();atRefundItem=null;continueRefundItem=null;atKitchenOrder=null;clear();}
    void clear(){FixtureShopCalendar.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,M);UserContext.clear();TenantContext.clear();for(String t:List.of("idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_payment","order_discount","order_item","refund_order_item","refund_order","payment_order","merchant_pay_config","order","dining_session","dining_table","dish","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop_opening_evidence","shop"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    long key(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
    List<StaffOrderService.StaffLine> lines(long dish){return List.of(new StaffOrderService.StaffLine(dish,null,1));}
    CurrentUser actor(long id){TenantContext.setTenantId(M);CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(id==ROOT);u.setPermissions(permissions.loadPermissionCodes(id,M,id==ROOT));u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));UserContext.set(u);return u;}
    void denied(Runnable action){assertEquals(2003,assertThrows(BizException.class,action::run).getCode());}
    StaffOrderService.SettleRequest cash(String no,long amount){return new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,amount)),null);}

    void setScope(String mode,List<Long> ids){
        actor(ROOT);long version=jdbc.queryForObject("SELECT authorization_version FROM admin_user WHERE id=?",Long.class,STAFF);
        scopeChanges.update(STAFF,new com.dining.saas.module.account.service.AdminShopScopeService.Update(mode,ids,version,"test scope"),"127.0.0.1");actor(STAFF);
    }
    RefundService.RefundRequest request(String no){return new RefundService.RefundRequest(no,null,"scope test",50L);}
    void payBoth(){actor(ROOT);staff.settle(cash(oa,100));staff.settle(cash(ob,300));actor(STAFF);}

    @Test void allListsAndChildWritesUseActualOrderShop(){
        assertEquals(List.of(ka),kitchen.pendingList().stream().map(x->x.getId()).toList());assertEquals(List.of(ka),kitchen.compensate(java.time.LocalDateTime.now().minusHours(1)).stream().map(x->x.getId()).toList());
        denied(()->kitchen.items(kb));denied(()->kitchen.accept(kb));denied(()->kitchen.finishOrder(kb));denied(()->kitchen.finishItem(ib));denied(()->kitchen.cancelManually(kb,1,null));denied(()->kitchen.setSoldOut(DB,true));
        denied(()->kitchen.refundItem(ib,1,"wrong shop","foreign-kds-refund"));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,kb));assertEquals(0,jdbc.queryForObject("SELECT status FROM kitchen_order_item WHERE id=?",Integer.class,ib));
        assertEquals(0,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DB));
        kitchen.accept(ka);kitchen.finishItem(ia);kitchen.finishOrder(ka);assertEquals(2,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ka));
        kitchen.setSoldOut(DA,true);kitchen.setSoldOut(DA,false);assertNull(jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DA));
    }
    @Test void explicitShopFiltersBothKitchenReadsAndRejectsForeignOrMissingShops(){
        actor(ROOT);
        assertEquals(List.of(ka),kitchen.pendingList(A).stream().map(x->x.getId()).toList());
        assertEquals(List.of(kb),kitchen.pendingList(B).stream().map(x->x.getId()).toList());
        assertEquals(List.of(ka),kitchen.compensate(null,A).stream().map(x->x.getId()).toList());
        assertEquals(List.of(kb),kitchen.compensate(null,B).stream().map(x->x.getId()).toList());
        assertEquals(2,kitchen.pendingList(null).size());
        denied(()->kitchen.pendingList(999999999L));denied(()->kitchen.compensate(null,999999999L));
        jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+1000,B);
        try{denied(()->kitchen.pendingList(B));denied(()->kitchen.compensate(null,B));}
        finally{jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M,B);}
        actor(STAFF);denied(()->kitchen.pendingList(B));denied(()->kitchen.compensate(null,B));
        setScope("NONE",List.of());assertTrue(kitchen.pendingList(null).isEmpty());denied(()->kitchen.pendingList(A));denied(()->kitchen.compensate(null,A));
    }
    @Test void explicitShopHttpParametersReachBothServices(){
        for(long user:List.of(ROOT,STAFF)){
            CurrentUser u=actor(user);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(user,TokenType.ADMIN,M,user==ROOT,u.getPermissions(),false,0,u.getTokenVersion()));
            for(String route:List.of("orders","compensate")){
                JsonNode a=http.exchange("/admin/kitchen/"+route+"?shopId="+A,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();
                assertEquals(0,a.path("code").asInt());assertEquals(1,a.path("data").size());assertEquals(Long.toString(ka),a.path("data").get(0).path("id").asText());
                JsonNode b=http.exchange("/admin/kitchen/"+route+"?shopId="+B,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();
                assertEquals(user==ROOT?0:2003,b.path("code").asInt());
                if(user==ROOT){assertEquals(1,b.path("data").size());assertEquals(Long.toString(kb),b.path("data").get(0).path("id").asText());}
            }
        }
    }
    @Test void recoverySnapshotReadsTerminalTicketAndValidatesEveryParentOverHttp(){
        kitchen.accept(ka);kitchen.finishItem(ia);kitchen.finishOrder(ka);
        var current=kitchen.snapshot(ka);assertEquals(2,current.ticket().getStatus());assertEquals(2,current.items().get(0).getStatus());assertEquals(A,current.ticket().getShopId());assertEquals(2,current.ticket().getPax());
        CurrentUser u=actor(STAFF);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion()));
        JsonNode own=http.exchange("/admin/kitchen/order/"+ka,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();
        assertEquals(0,own.path("code").asInt());assertEquals(2,own.path("data").path("ticket").path("status").asInt());assertEquals(Long.toString(ia),own.path("data").path("items").get(0).path("id").asText());
        assertFalse(own.toString().contains("payAmount"));assertFalse(own.toString().contains("unitPrice"));
        JsonNode other=http.exchange("/admin/kitchen/order/"+kb,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(2003,other.path("code").asInt());
        denied(()->kitchen.snapshot(999999999L));
        long foreignItem=jdbc.queryForObject("SELECT order_item_id FROM kitchen_order_item WHERE id=?",Long.class,ib);
        jdbc.update("UPDATE kitchen_order_item SET order_item_id=? WHERE id=?",foreignItem,ia);denied(()->kitchen.snapshot(ka));
    }
    @Test void malformedShopHttpAndExplicitSnapshotScopeAreDistinct(){
        CurrentUser u=actor(STAFF);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion()));
        org.junit.jupiter.api.function.Executable[] checks=java.util.stream.Stream.of("/admin/kitchen/orders","/admin/kitchen/compensate","/admin/kitchen/order/"+ka)
            .map(path -> (org.junit.jupiter.api.function.Executable)()->{
                assertEquals(1000,http.exchange(path+"?shopId=abc",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt(),path);
            }).toArray(org.junit.jupiter.api.function.Executable[]::new);
        assertAll(checks);
        assertEquals(0,http.exchange("/admin/kitchen/order/"+ka+"?shopId="+A,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt());
        assertEquals(2003,http.exchange("/admin/kitchen/order/"+ka+"?shopId="+B,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt());
        assertEquals(2003,http.exchange("/admin/kitchen/order/"+ka+"?shopId=999999999",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt());
        setScope("NONE",List.of());u=actor(STAFF);h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion()));
        assertEquals(2003,http.exchange("/admin/kitchen/order/"+ka+"?shopId="+A,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().path("code").asInt());
    }
    @Test void terminalSnapshotAndCompensationPreserveLargeCancellationActorIds(){
        long largeActor=90071992547409931L;
        kitchen.cancelManually(ka,1,null);jdbc.update("UPDATE kitchen_order SET cancelled_by=? WHERE id=?",largeActor,ka);
        CurrentUser u=actor(STAFF);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion()));
        JsonNode detail=http.exchange("/admin/kitchen/order/"+ka+"?shopId="+A,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();
        JsonNode compensation=http.exchange("/admin/kitchen/compensate?shopId="+A,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();
        assertAll(()->assertEquals(Long.toString(largeActor),detail.path("data").path("ticket").path("cancelledBy").textValue()),
            ()->assertEquals(Long.toString(largeActor),compensation.path("data").get(0).path("cancelledBy").textValue()));
    }

    static class WireListener implements java.net.http.WebSocket.Listener {
        final BlockingQueue<String> messages=new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed=new CompletableFuture<>();
        final StringBuilder text=new StringBuilder();
        public void onOpen(java.net.http.WebSocket ws){ws.request(1);}
        public CompletionStage<?> onText(java.net.http.WebSocket ws,CharSequence data,boolean last){text.append(data);if(last){messages.add(text.toString());text.setLength(0);}ws.request(1);return null;}
        public CompletionStage<?> onClose(java.net.http.WebSocket ws,int status,String reason){closed.complete(status);return null;}
        public void onError(java.net.http.WebSocket ws,Throwable failure){closed.completeExceptionally(failure);}
    }
    String wireToken(long id){CurrentUser u=actor(id);return jwt.generate(id,TokenType.ADMIN,M,id==ROOT,u.getPermissions(),false,0,u.getTokenVersion());}
    java.net.http.WebSocket connect(java.net.http.HttpClient client,String token,long shop,WireListener listener) throws Exception {
        return client.newWebSocketBuilder().header("Authorization","Bearer "+token).buildAsync(java.net.URI.create("ws://127.0.0.1:"+port+"/ws/kitchen?shopId="+shop+"&traceId=adm002-wire"),listener).get(5,TimeUnit.SECONDS);
    }
    @Test void realNetworkSocketsFilterShopHeartbeatRevokeAndReconnect() throws Exception {
        var client=java.net.http.HttpClient.newHttpClient();WireListener a=new WireListener(),b=new WireListener();
        java.net.http.WebSocket wa=null,wb=null,wnew=null;
        String oldToken=wireToken(STAFF);
        try{
            wa=connect(client,oldToken,A,a);wb=connect(client,wireToken(ROOT),B,b);
            wa.sendText("{\"type\":\"ping\"}",true).get(5,TimeUnit.SECONDS);
            var json=new com.fasterxml.jackson.databind.ObjectMapper();String pong=a.messages.poll(5,TimeUnit.SECONDS);assertNotNull(pong);assertEquals("pong",json.readTree(pong).path("type").asText());
            // Execute the actual tenant dispatcher against paid seed orders, without
            // scanning or mutating messages owned by unrelated local fixtures.
            TenantContext.runWithTenant(M,()->org.springframework.test.util.ReflectionTestUtils.invokeMethod(dispatcher,"dispatchOneMerchant",M));
            String pushA=a.messages.poll(5,TimeUnit.SECONDS),pushB=b.messages.poll(5,TimeUnit.SECONDS);assertNotNull(pushA);assertNotNull(pushB);
            assertEquals("kds.push",json.readTree(pushA).path("type").asText());assertEquals(Long.toString(A),json.readTree(pushA).path("shopId").textValue());assertEquals(Long.toString(orderA),json.readTree(pushA).path("orderId").textValue());
            assertEquals("kds.push",json.readTree(pushB).path("type").asText());assertEquals(Long.toString(B),json.readTree(pushB).path("shopId").textValue());assertEquals(Long.toString(orderB),json.readTree(pushB).path("orderId").textValue());
            actor(ROOT);kitchen.cancelManually(ka,1,null);
            String event=a.messages.poll(5,TimeUnit.SECONDS);assertNotNull(event);var msg=json.readTree(event);
            assertEquals("kds.status",msg.path("type").asText());assertEquals(Long.toString(A),msg.path("shopId").textValue());assertEquals(Long.toString(M),msg.path("merchantId").textValue());assertEquals(Long.toString(orderA),msg.path("orderId").textValue());assertEquals(3,msg.path("status").asInt());
            wb.sendText("{\"type\":\"ping\"}",true).get(5,TimeUnit.SECONDS);String bonly=b.messages.poll(5,TimeUnit.SECONDS);assertNotNull(bonly);assertEquals("pong",json.readTree(bonly).path("type").asText());assertNull(b.messages.poll(200,TimeUnit.MILLISECONDS));
            setScope("NONE",List.of());sockets.deliver(M,A,"kds.push",json.createObjectNode().put("orderId",Long.toString(orderA)));
            assertEquals(1008,a.closed.get(5,TimeUnit.SECONDS));assertTrue(a.messages.isEmpty());
            assertThrows(ExecutionException.class,()->connect(client,oldToken,A,new WireListener()));
            assertThrows(ExecutionException.class,()->connect(client,wireToken(STAFF),A,new WireListener()));
            setScope("SET",List.of(A));WireListener restored=new WireListener();wnew=connect(client,wireToken(STAFF),A,restored);
            wnew.sendText("{\"type\":\"ping\"}",true).get(5,TimeUnit.SECONDS);assertNotNull(restored.messages.poll(5,TimeUnit.SECONDS));
            actor(STAFF);assertEquals(3,kitchen.snapshot(ka).ticket().getStatus());assertTrue(kitchen.pendingList(A).isEmpty());assertEquals(List.of(ka),kitchen.compensate(null,A).stream().map(x->x.getId()).toList());
            HttpHeaders restoredHeaders=new HttpHeaders();restoredHeaders.setBearerAuth(wireToken(STAFF));
            JsonNode latest=http.exchange("/admin/kitchen/order/"+ka+"?shopId="+A,HttpMethod.GET,new HttpEntity<>(restoredHeaders),JsonNode.class).getBody();assertEquals(0,latest.path("code").asInt());assertEquals(3,latest.path("data").path("ticket").path("status").asInt());
            JsonNode missed=http.exchange("/admin/kitchen/compensate?shopId="+A,HttpMethod.GET,new HttpEntity<>(restoredHeaders),JsonNode.class).getBody();assertEquals(0,missed.path("code").asInt());assertEquals(Long.toString(ka),missed.path("data").get(0).path("id").asText());
            jdbc.update("UPDATE admin_user SET status=0 WHERE id=?",STAFF);sockets.evictRevokedSessions();assertEquals(1008,restored.closed.get(5,TimeUnit.SECONDS));
        }finally{if(wa!=null)wa.abort();if(wb!=null)wb.abort();if(wnew!=null)wnew.abort();}
    }
    @Test void statusThreeRealDispatcherKeepsPaidAftercareAndRejectsUnsafeConnections() throws Exception {
        // dispatchOnce intentionally scans tenants; opt in only with an isolated test database.
        Assumptions.assumeTrue(Boolean.getBoolean("dining.test.isolated-database"), "requires isolated test database");
        final long other=998419500L,otherShop=other+1,otherTable=other+2,otherDish=other+3,otherActor=other+4;
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,other));
        var client=java.net.http.HttpClient.newHttpClient();
        var a=new WireListener();var b=new WireListener();var c=new WireListener();
        java.net.http.WebSocket wa=null,wb=null,wc=null;
        try {
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'B3S_WIRE_OTHER','other tenant',1)",other);
            FixtureEntitlements.active(jdbc,other);FixtureActors.admin(jdbc,other,otherActor);
            jdbc.update("INSERT INTO shop(id,merchant_id,name,business_status,status) VALUES(?,?,'other shop',1,1)",otherShop,other);
            FixtureShopOpening.opened(jdbc, manager, other, otherShop, other + 80);
            FixtureShopCalendar.set(jdbc, manager, other, otherShop, FixtureShopCalendar.allDay());
            jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'OTHER',4,'b3s-other-table',0)",otherTable,other,otherShop);
            jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'other dish',1,100,1,0)",otherDish,other,otherShop);
            String otherSession=tables.open(new TableService.OpenRequest(otherTable,2)).sessionNo();
            String otherOrder=staff.create(new StaffOrderService.CreateRequest(otherSession,lines(otherDish),"isolated wire fixture")).orderNo();
            staff.settle(cash(otherOrder,100));
            String otherToken=jwt.generate(otherActor,TokenType.ADMIN,other,true,Set.of("kitchen:view"),false,0,0);

            actor(ROOT);String pending=staff.create(new StaffOrderService.CreateRequest(sa,lines(DA),"pending aftercare fixture")).orderNo();
            assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE order_no=?",Integer.class,pending));
            String token=wireToken(STAFF);
            for(int state:new int[]{0,2,4}){
                jdbc.update("UPDATE merchant SET status=? WHERE id=?",state,M);
                assertFalse(platformMerchants.kdsMerchantIds().contains(M));
                assertTrue(platformMerchants.merchantIdsWithPendingSettlement().contains(M));
                assertThrows(ExecutionException.class,()->connect(client,token,A,new WireListener()));
            }
            jdbc.update("UPDATE merchant SET status=3 WHERE id=?",M);
            jdbc.update("UPDATE merchant_subscription_revision SET status='ENDED' WHERE merchant_id=?",M);
            assertFalse(entitlements.read(M).mini().canCreateOrder());
            assertFalse(platformMerchants.activeMerchantIds().contains(M));
            assertTrue(platformMerchants.kdsMerchantIds().containsAll(List.of(M,other)));
            assertTrue(platformMerchants.merchantIdsWithPendingSettlement().contains(M));
            assertThrows(ExecutionException.class,()->connect(client,token,B,new WireListener()));
            assertThrows(ExecutionException.class,()->connect(client,wireToken(VIEW),A,new WireListener()));
            wa=connect(client,token,A,a);wb=connect(client,wireToken(ROOT),B,b);wc=connect(client,otherToken,otherShop,c);
            dispatcher.dispatchOnce();
            var json=new com.fasterxml.jackson.databind.ObjectMapper();
            for(var pair:List.of(Map.entry(a,A),Map.entry(b,B),Map.entry(c,otherShop))){
                String frame=pair.getKey().messages.poll(5,TimeUnit.SECONDS);assertNotNull(frame);
                var body=json.readTree(frame);assertEquals("kds.push",body.path("type").asText());
                assertEquals(Long.toString(pair.getValue()),body.path("shopId").asText());
                assertEquals(Long.toString(pair.getValue()==otherShop?other:M),body.path("merchantId").asText());
                assertNull(pair.getKey().messages.poll(150,TimeUnit.MILLISECONDS));
            }
            assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM local_message WHERE merchant_id=? AND topic='kds.push' AND status=1",Integer.class,M));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM local_message WHERE merchant_id=? AND topic='kds.push' AND status=1",Integer.class,other));
            // A commercial restriction leaves paid fulfilment open; safety revocation does not.
            setScope("NONE",List.of());sockets.deliver(M,A,"kds.push",json.createObjectNode().put("orderId",Long.toString(orderA)));
            assertEquals(1008,a.closed.get(5,TimeUnit.SECONDS));assertTrue(a.messages.isEmpty());
            jdbc.update("UPDATE merchant SET status=0 WHERE id=?",M);sockets.evictRevokedSessions();
            assertEquals(1008,b.closed.get(5,TimeUnit.SECONDS));assertTrue(b.messages.isEmpty());
            wc.sendText("{\"type\":\"ping\"}",true).get(5,TimeUnit.SECONDS);
            assertEquals("pong",json.readTree(c.messages.poll(5,TimeUnit.SECONDS)).path("type").asText());
        } finally {
            if(wa!=null)wa.abort();if(wb!=null)wb.abort();if(wc!=null)wc.abort();
            FixtureShopCalendar.cleanup(jdbc, other);
            jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=? AND shop_id=?", other, otherShop);
            FixtureEntitlements.cleanup(jdbc,other);UserContext.clear();TenantContext.clear();
            for(String table:List.of("idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_payment","order_discount","order_item","refund_order_item","refund_order","payment_order","order","dining_session","dining_table","dish","admin_operation_log","admin_user_shop","admin_user_role","admin_role_permission","admin_role","admin_user","shop"))
                jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",other);
            jdbc.update("DELETE FROM merchant WHERE id=?",other);
        }
    }
    @Test void noneReturnsEmptyAndAllRequiresIndependentActions(){
        setScope("NONE",List.of());assertTrue(kitchen.pendingList().isEmpty());assertTrue(kitchen.compensate(null).isEmpty());denied(()->kitchen.items(ka));denied(()->kitchen.accept(ka));
        setScope("ALL",List.of());assertEquals(2,kitchen.pendingList().size());actor(VIEW);denied(()->kitchen.pendingList());denied(()->kitchen.accept(ka));denied(()->kitchen.setSoldOut(DA,true));
    }
    @Test void forgedTicketAndPricedItemParentsNeverAuthorizeEvenAll(){
        setScope("ALL",List.of());jdbc.update("UPDATE kitchen_order SET shop_id=? WHERE id=?",A,kb);
        assertEquals(List.of(ka),kitchen.pendingList().stream().map(x->x.getId()).toList());denied(()->kitchen.items(kb));denied(()->kitchen.accept(kb));
        jdbc.update("UPDATE kitchen_order SET shop_id=? WHERE id=?",B,kb);
        long pricedB=jdbc.queryForObject("SELECT order_item_id FROM kitchen_order_item WHERE id=?",Long.class,ib);
        jdbc.update("UPDATE kitchen_order_item SET order_item_id=? WHERE id=?",pricedB,ia);
        denied(()->kitchen.items(ka));denied(()->kitchen.finishItem(ia));denied(()->kitchen.accept(ka));denied(()->kitchen.cancelManually(ka,1,null));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ka));assertEquals(0,jdbc.queryForObject("SELECT status FROM kitchen_order_item WHERE id=?",Integer.class,ia));
    }
    @Test void orphanOrdersAndShopsAreExcludedBeforeAllLists(){
        setScope("ALL",List.of());jdbc.update("UPDATE kitchen_order SET order_id=999999999 WHERE id=?",kb);
        assertEquals(1,kitchen.pendingList().size());assertEquals(1,kitchen.compensate(null).size());denied(()->kitchen.items(kb));
        jdbc.update("UPDATE kitchen_order SET order_id=? WHERE id=?",orderB,kb);jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M+1000,B);
        try{assertEquals(1,kitchen.pendingList().size());denied(()->kitchen.items(kb));}finally{jdbc.update("UPDATE shop SET merchant_id=? WHERE id=?",M,B);}
    }
    @Test void mergedOrdersUseCurrentSessionPaxForReadPresentation(){
        actor(ROOT);jdbc.update("UPDATE dining_session SET people_count=7 WHERE session_no=?",targetSession);tables.merge(new TableService.MergeRequest(sa,targetSession));actor(STAFF);
        var ticket=kitchen.pendingList().get(0);assertEquals(ka,ticket.getId());assertEquals(7,ticket.getPax(),"F-SAAS-07: merge keeps manually confirmed target people; never auto-sum");
        long newSession=jdbc.queryForObject("SELECT id FROM dining_session WHERE session_no=?",Long.class,targetSession);assertEquals(newSession,ticket.getSessionId());
        assertNotEquals(newSession,jdbc.queryForObject("SELECT session_id FROM kitchen_order WHERE id=?",Long.class,ka),"Stored kitchen session is historical; authorization follows actual order");
    }
    @Test void manualCancellationAuditDoesNotChangeMoney(){
        kitchen.cancelManually(ka,1,null);kitchen.cancelManually(ka,1,null);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND module='kitchen' AND action='cancel'",Long.class,M));
        assertEquals(100,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment WHERE order_id=?",Long.class,orderA));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Long.class,M));
        assertEquals(3,kitchen.compensate(null).get(0).getStatus());
    }
    @Test void trustedPaidRepushWorksWithoutEmployeeWhileFakeHttpSystemHeaderFails(){
        jdbc.update("DELETE FROM kitchen_order_item WHERE kitchen_order_id=?",ka);jdbc.update("DELETE FROM kitchen_order WHERE id=?",ka);UserContext.clear();TenantContext.setTenantId(M);
        var pushed=kitchen.push(orderA);assertEquals(orderA,pushed.getOrderId());assertEquals(pushed.getId(),kitchen.push(orderA).getId());
        HttpHeaders h=new HttpHeaders();h.set("X-System","true");JsonNode result=http.exchange("/admin/kitchen/orders",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(2001,result.path("code").asInt());
    }
    @Test void scopedKitchenHttpReadAndWritesReachGuardedServices(){
        CurrentUser u=actor(STAFF);HttpHeaders h=new HttpHeaders();h.setBearerAuth(jwt.generate(STAFF,TokenType.ADMIN,M,false,u.getPermissions(),false,0,u.getTokenVersion()));
        JsonNode list=http.exchange("/admin/kitchen/orders",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(0,list.path("code").asInt());assertEquals(1,list.path("data").size());
        JsonNode own=http.exchange("/admin/kitchen/order/"+ka+"/accept",HttpMethod.POST,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(0,own.path("code").asInt());
        JsonNode other=http.exchange("/admin/kitchen/item/"+ib+"/finish",HttpMethod.POST,new HttpEntity<>(h),JsonNode.class).getBody();assertEquals(2003,other.path("code").asInt());
    }
    @Test void revokedScopeBeforeActorLockCannotAcceptKitchenTicket() throws Exception {
        beforeActor=new CountDownLatch(1);continueActor=new CountDownLatch(1);AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread employee=new Thread(()->{try{actor(STAFF);kitchen.accept(ka);}catch(Throwable e){failure.set(e);}finally{UserContext.clear();TenantContext.clear();}},"kitchen-before-actor");
        try{employee.start();assertTrue(beforeActor.await(5,TimeUnit.SECONDS));setScope("NONE",List.of());continueActor.countDown();employee.join(5000);assertFalse(employee.isAlive());assertInstanceOf(BizException.class,failure.get());assertEquals(2001,((BizException)failure.get()).getCode());
            assertEquals(0,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ka));
        }finally{continueActor.countDown();employee.join(5000);}
    }
    @Test void completedRefundCannotBeOverwrittenByConcurrentFinishItem() throws Exception {
        var plan=refunds.preparePlan(new RefundService.RefundRequest(oa,null,"whole refund",null),"kds-race");refunds.startPlan(plan.refundNo(),1);
        atRefundItem=new CountDownLatch(1);continueRefundItem=new CountDownLatch(1);atKitchenOrder=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{Future<?> refund=pool.submit(()->{Thread.currentThread().setName("scope-refund-write");actor(STAFF);try{return refunds.confirmPlan(plan.refundNo(),1,100L,true);}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(atRefundItem.await(5,TimeUnit.SECONDS));
            Future<?> finish=pool.submit(()->{Thread.currentThread().setName("scope-kitchen-write");actor(ROOT);try{kitchen.finishItem(ia);}finally{UserContext.clear();TenantContext.clear();}});
            assertTrue(atKitchenOrder.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->finish.get(200,TimeUnit.MILLISECONDS));
            continueRefundItem.countDown();refund.get(5,TimeUnit.SECONDS);var denied=assertThrows(ExecutionException.class,()->finish.get(5,TimeUnit.SECONDS));assertInstanceOf(BizException.class,denied.getCause());assertEquals(3007,((BizException)denied.getCause()).getCode());
            assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order_item WHERE id=?",Integer.class,ia));assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ka));
            assertEquals(100,jdbc.queryForObject("SELECT refunded_amount FROM order_payment WHERE order_id=?",Long.class,orderA));
        }finally{continueRefundItem.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
}
