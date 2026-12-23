package com.dining.saas;

import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.table.service.TableService;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** C3 differences through real HTTP and MySQL. Only external login/payment use local stubs. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="dining.pay.require-config-on-order=false")
class ShopLifecycleAftercareHttpTest {
    static final long M=998465100,OTHER=998465200;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired JwtUtil jwt;
    @Autowired SecretCipher cipher;
    @Autowired AdminPermissionService permissions;
    @Autowired PlatformTransactionManager manager;
    @Autowired TableService tables;
    @Autowired StaffOrderService staff;
    @Autowired KitchenService kitchen;
    final Set<Long> owned=new LinkedHashSet<>();
    @BeforeEach void setup(){
        for(long m:List.of(M,OTHER)){
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,m));
            jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,?,1)",m,"C3_AFTERCARE_"+m,"售后HTTP合成主体"+m);owned.add(m);
            FixtureEntitlements.active(jdbc,m);FixtureActors.admin(jdbc,m,m+1);shop(m,m+2,m+3,m+4);
            jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,?,1)",m+5,m,app(m),cipher.encryptString("local-fixture"));
        }
        shop(M,M+20,M+21,M+22);UserContext.clear();TenantContext.clear();
    }
    void shop(long m,long shop,long table,long dish){
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)",shop,m,"合法店"+shop);
        FixtureShopOpening.opened(jdbc,manager,m,shop,shop+60);
        FixtureShopCalendar.set(jdbc,manager,m,shop,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,?,?,0)",table,m,shop,"T"+table,"C3-QR-"+table);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'真实售后测试菜',1,100,1,0)",dish,m,shop);
    }
    @AfterEach void cleanup(){
        UserContext.clear();TenantContext.clear();
        for(long m:owned){
            for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
                jdbc.update("DELETE FROM `"+table+"` WHERE merchant_id=?",m);
            FixtureEntitlements.cleanup(jdbc,m);jdbc.update("DELETE FROM merchant WHERE id=?",m);
        }
    }
    String app(long m){return "wx-c3-aftercare-"+m;}
    String admin(long m,long actor,boolean root){return TenantContext.supplyWithTenant(m,()->jwt.generate(actor,TokenType.ADMIN,m,root,permissions.loadPermissionCodes(actor,m,root),false,0,jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,actor)));}
    JsonNode call(long m,String token,HttpMethod method,String path,Object body,String key){
        var h=new HttpHeaders();h.setContentType(MediaType.APPLICATION_JSON);h.set("X-AppId",app(m));
        if(token!=null)h.setBearerAuth(token);if(key!=null)h.set("Idempotency-Key",key);
        return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class).getBody();
    }
    JsonNode ok(JsonNode response){assertNotNull(response);assertEquals(0,response.path("code").asInt(-1),response.toString());return response.path("data");}
    String login(long m,String name){return ok(call(m,null,HttpMethod.POST,"/mini/auth/login",Map.of("code",name),null)).path("token").asText();}
    String create(long m,String token,long table,long dish){
        String session=ok(call(m,token,HttpMethod.POST,"/mini/table/bind",Map.of("qrToken","C3-QR-"+table),null)).path("sessionNo").asText();
        return ok(call(m,token,HttpMethod.POST,"/mini/order/create",Map.of("sessionNo",session,"items",List.of(Map.of("dishId",dish,"qty",1)),"usePoint",0,"useStored",false),UUID.randomUUID().toString())).path("orderNo").asText();
    }
    Map<String,Object> lifecycle(){var out=new LinkedHashMap<String,Object>();for(String table:List.of("shop","shop_opening_evidence","resource_request","merchant_entitlement_guard"))out.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE merchant_id=? ORDER BY "+(table.equals("merchant_entitlement_guard")?"merchant_id":"id"),M));return out;}
    Map<String,Object> finance(){var out=new LinkedHashMap<String,Object>();for(String table:List.of("order","order_item","order_payment","payment_order","refund_order","refund_order_item","dining_session","kitchen_order","kitchen_order_item","stored_flow","point_flow"))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id IN (?,?) ORDER BY id",M,OTHER));return out;}
    void historicalArchive(){
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);FixtureShopOpening.archive(jdbc,M,M+2,M+90);return null;});
        assertEquals("ARCHIVED",ok(call(M,admin(M,M+1,true),HttpMethod.GET,"/admin/shop/"+(M+2),null,null)).path("lifecycle").asText());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void archivedCustomerOriginalOrderIsReadableAndCancelableWithoutGrantingOtherOwners(boolean foreign){
        String owner=login(M,"owner"),other=login(M,"other"),foreignToken=login(OTHER,"foreign");
        String no=create(M,owner,M+3,M+4),otherNo=create(M,other,M+3,M+4),foreignNo=create(OTHER,foreignToken,OTHER+3,OTHER+4);
        assertEquals(otherNo,ok(call(M,other,HttpMethod.GET,"/mini/order/"+otherNo,null,null)).path("orderNo").asText());
        assertEquals(foreignNo,ok(call(OTHER,foreignToken,HttpMethod.GET,"/mini/order/"+foreignNo,null,null)).path("orderNo").asText());
        // Explicit historical fixture: an unpaid order cannot pass normal archive today.
        historicalArchive();var life=lifecycle();var before=finance();
        var list=ok(call(M,owner,HttpMethod.GET,"/mini/order/list",null,null));assertEquals(1,list.path("total").asInt());assertEquals(no,list.path("records").get(0).path("orderNo").asText());
        var detail=ok(call(M,owner,HttpMethod.GET,"/mini/order/"+no,null,null));assertEquals(no,detail.path("orderNo").asText());assertEquals(0,detail.path("status").asInt());assertEquals(100,detail.path("payAmount").asLong());
        assertEquals(0,ok(call(M,owner,HttpMethod.GET,"/mini/order/"+no+"/pay-status",null,null)).path("status").asInt());
        assertEquals(3011,call(M,owner,HttpMethod.POST,"/mini/order/"+no+"/prepay",Map.of(),"archived-prepay").path("code").asInt());
        long m=foreign?OTHER:M;String deniedToken=foreign?foreignToken:other;
        for(String suffix:List.of("","/pay-status")){
            var denied=call(m,deniedToken,HttpMethod.GET,"/mini/order/"+no+suffix,null,null);
            assertEquals(foreign?3000:3010,denied.path("code").asInt(),denied.toString());assertTrue(denied.path("data").isNull());
        }
        var denied=call(m,deniedToken,HttpMethod.POST,"/mini/order/"+no+"/cancel",Map.of(),"wrong-owner-cancel");assertEquals(foreign?3000:3010,denied.path("code").asInt());
        assertEquals(before,finance());assertEquals(life,lifecycle());
        ok(call(M,owner,HttpMethod.POST,"/mini/order/"+no+"/cancel",Map.of(),"original-cancel"));
        assertEquals(4,ok(call(M,owner,HttpMethod.GET,"/mini/order/"+no,null,null)).path("status").asInt());
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE order_no=?",Integer.class,otherNo));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE order_no=?",Integer.class,foreignNo));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id IN (?,?)",Integer.class,M,OTHER));
        assertEquals(life,lifecycle());
    }
    @ParameterizedTest @ValueSource(strings={"CLOSED","UNCONFIGURED"}) void realCustomerCalendarGatePreservesOriginalSnapshotAndOwnerIsolation(String state){
        String owner=login(M,"calendar-owner"),other=login(M,"calendar-other");
        String no=create(M,owner,M+3,M+4),otherNo=create(M,other,M+3,M+4);
        var snapshots=jdbc.queryForList("SELECT order_no,trading_snapshot_json FROM `order` WHERE merchant_id=? ORDER BY order_no",M);
        assertEquals(2,snapshots.size());for(var row:snapshots)assertNotNull(row.get("trading_snapshot_json"));
        if(state.equals("CLOSED"))FixtureShopCalendar.set(jdbc,manager,M,M+2,FixtureShopCalendar.closed());
        else {var tx=new TransactionTemplate(manager);tx.execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);jdbc.update("DELETE FROM shop_calendar_rule WHERE merchant_id=? AND shop_id=?",M,M+2);jdbc.update("DELETE FROM shop_calendar WHERE merchant_id=? AND shop_id=?",M,M+2);return null;});}
        var view=ok(call(M,owner,HttpMethod.GET,"/mini/shop/"+(M+2),null,null));assertEquals(state,view.path("scheduleState").asText());assertFalse(view.path("canAcceptNewOrder").asBoolean());
        String session=ok(call(M,owner,HttpMethod.POST,"/mini/table/bind",Map.of("qrToken","C3-QR-"+(M+3)),null)).path("sessionNo").asText();var before=finance();
        assertEquals(state.equals("CLOSED")?3011:3013,call(M,owner,HttpMethod.POST,"/mini/order/create",Map.of("sessionNo",session,"items",List.of(Map.of("dishId",M+4,"qty",1))),"closed-customer-create").path("code").asInt());
        assertEquals(state.equals("CLOSED")?3011:3013,call(M,owner,HttpMethod.POST,"/mini/order/"+no+"/prepay",Map.of(),"closed-customer-prepay").path("code").asInt());
        assertEquals(no,ok(call(M,owner,HttpMethod.GET,"/mini/order/"+no,null,null)).path("orderNo").asText());assertEquals(otherNo,ok(call(M,other,HttpMethod.GET,"/mini/order/"+otherNo,null,null)).path("orderNo").asText());
        assertEquals(3010,call(M,other,HttpMethod.GET,"/mini/order/"+no,null,null).path("code").asInt());assertEquals(before,finance());
        ok(call(M,owner,HttpMethod.POST,"/mini/order/"+no+"/cancel",Map.of(),"closed-customer-cancel"));
        assertEquals(snapshots,jdbc.queryForList("SELECT order_no,trading_snapshot_json FROM `order` WHERE merchant_id=? ORDER BY order_no",M));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE order_no=?",Integer.class,otherNo));
    }
    String cashSale(long m,long table,long dish){
        FixtureActors.admin(jdbc,m,m+1);String session=tables.open(new TableService.OpenRequest(table,1)).sessionNo();
        String no=staff.create(new StaffOrderService.CreateRequest(session,List.of(new StaffOrderService.StaffLine(dish,null,2)),"正常现金闭环")).orderNo();
        staff.settle(new StaffOrderService.SettleRequest(no,List.of(new StaffOrderService.SettlePayment(5,200L)),null));
        long ticket=jdbc.queryForObject("SELECT k.id FROM kitchen_order k JOIN `order` o ON o.id=k.order_id WHERE k.merchant_id=? AND o.order_no=?",Long.class,m,no);
        kitchen.accept(ticket);for(long item:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,ticket))kitchen.finishItem(item);
        kitchen.finishOrder(ticket);tables.close(new TableService.CloseRequest(table));UserContext.clear();TenantContext.clear();return no;
    }
    @Test void normalArchiveRetainsCashRefundOriginalPlanAndCurrentShopAuthorization(){
        String no=cashSale(M,M+3,M+4),otherNo=cashSale(M,M+21,M+22);
        String root=admin(M,M+1,true);
        assertTrue(ok(call(M,root,HttpMethod.GET,"/admin/shop/"+(M+2)+"/archive-preview",null,null)).path("canArchive").asBoolean());
        ok(call(M,root,HttpMethod.POST,"/admin/shop/"+(M+2)+"/archive",Map.of("contractVersion",2,"requestId","cash-normal-archive","expectedVersion","1","reason","真实现金完结归档"),null));
        var life=lifecycle();long actor=M+30;
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'c3_refund_scope','fixture',0,1,'SET')",actor,M);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",M+31,M,actor,M+2);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,'c3_refund_scope','cash refund')",M+32,M);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",M+33,M,actor,M+32);
        jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) SELECT ?,?,?,id FROM admin_permission WHERE perm_code='order:refund'",M+34,M,M+32);
        String token=admin(M,actor,false);var before=finance();
        var wrong=call(M,token,HttpMethod.POST,"/admin/refund/prepare",Map.of("orderNo",otherNo,"refundAmount",50,"reason","店外负控"),"wrong-shop");assertEquals(2003,wrong.path("code").asInt());assertEquals(before,finance());
        var plan=ok(call(M,token,HttpMethod.POST,"/admin/refund/prepare",Map.of("orderNo",no,"refundAmount",50,"reason","归档原单退款"),"original-cash-refund"));String refund=plan.path("refundNo").asText();assertEquals(50,plan.path("cashAmount").asLong());
        assertEquals(refund,ok(call(M,token,HttpMethod.GET,"/admin/refund/"+refund,null,null)).path("refundNo").asText());
        ok(call(M,token,HttpMethod.POST,"/admin/refund/"+refund+"/start",Map.of("planVersion",1),null));
        var confirm=Map.of("planVersion",1,"confirmedCashAmount",50,"cashRefundConfirmed",true);
        assertEquals("COMPLETED",ok(call(M,token,HttpMethod.POST,"/admin/refund/"+refund+"/confirm",confirm,null)).path("executionPhase").asText());
        var finished=finance();ok(call(M,token,HttpMethod.POST,"/admin/refund/"+refund+"/confirm",confirm,null));assertEquals(finished,finance());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(50,jdbc.queryForObject("SELECT refunded_amount FROM order_payment WHERE order_id=(SELECT id FROM `order` WHERE order_no=?) AND pay_channel=5",Long.class,no));
        assertEquals(150,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE id=(SELECT session_id FROM `order` WHERE order_no=?)",Long.class,no));
        assertEquals(0,jdbc.queryForObject("SELECT refunded_amount FROM order_payment WHERE order_id=(SELECT id FROM `order` WHERE order_no=?)",Long.class,otherNo));
        assertEquals(life,lifecycle());
    }
}
