package com.dining.saas;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.stored.service.*;
import com.dining.saas.module.stored.entity.StoredRefundOrder;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import java.security.*;import java.time.*;import java.util.*;import java.util.concurrent.CopyOnWriteArrayList;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
import static com.dining.saas.AuditIntegrationDeltaSupport.*;
import static com.dining.saas.AuditIntegrationR2Support.*;
class AuditIntegrationScanDeltaTest {
 @Intercepts(@org.apache.ibatis.plugin.Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
 static class ScanObserver implements Interceptor {
  final List<Object> rows=new CopyOnWriteArrayList<>();
  public Object intercept(Invocation call)throws Throwable{
   var mapped=(MappedStatement)call.getArgs()[0];String name=mapped.getId();Object result=call.proceed();
   if(name.endsWith(".findStuckPage")||name.endsWith(".stuckUpperId")){
    var selected=new ArrayList<Object>();if(result instanceof List<?> list)for(Object row:list){if(row instanceof RefundOrder r)selected.add(Map.of("id",r.getId(),"tenant",r.getMerchantId(),"no",r.getRefundNo()));else if(row instanceof StoredRefundOrder r)selected.add(Map.of("id",r.getId(),"tenant",r.getMerchantId(),"no",r.getRefundNo()));else selected.add(row==null?"NULL":row);}
    rows.add(Map.of("mapper",name,"tenant",TenantContext.getTenantId(),"parameters",String.valueOf(call.getArgs()[1]),"selected",selected));
   }return result;
  }
 }
 static void other(long t)throws Exception{var j=fresh();assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,t));j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'delta-second-tenant',1)",t,"IQDS"+t);j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'delta-second','unused',1,1,'ALL')",t+7,t);j.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'delta-second',1,1)",t+1,t);FixtureEntitlements.active(j,t);FixtureShopOpening.opened(j,app.getBean(PlatformTransactionManager.class),t,t+1,t+8);FixtureShopCalendar.set(j,app.getBean(PlatformTransactionManager.class),t,t+1,FixtureShopCalendar.allDay());j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'SECOND',4,?,1)",t+2,t,t+1,"IQDST"+t);j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status) VALUES(?,?,?,?,?,1)",t+3,t,t+1,t+2,"IQDSS"+t);j.update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,'second-member',1)",t+5,t);j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",t+9,t,t+3,t+5);j.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,vip_price,status,sold_out) VALUES(?,?,?,'second-food',1,1000,1000,1,0)",t+4,t,t+1);j.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) SELECT ?,?,serial_no,cert_pem,effective_at,expire_at,status FROM wxpay_platform_cert WHERE id=?",t+10,t,T+10);j.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) SELECT ?,?,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,?,status FROM merchant_pay_config WHERE id=?",t+11,t,"IQDeltaOther"+t,T+11);ev("DELTA_SECOND_TENANT",Map.of("tenant",t));}
 static void context(long t,boolean staff){var u=new CurrentUser();u.setMerchantId(t);u.setUserId(t+(staff?7:5));u.setTokenType(staff?TokenType.ADMIN:TokenType.MEMBER);u.setSuperAdmin(staff);u.setTokenVersion(0);u.setPermissions(staff?Set.of("order:refund","account:manage","stored:refund","member:asset:view"):Set.of());UserContext.set(u);TenantContext.setTenantId(t);}
 static int state(String table,String no){return fresh().queryForObject("SELECT status FROM "+table+" WHERE refund_no=?",Integer.class,no);}
 @Test void actualFiftyAndHundredPagesCannotStarveTailAcrossKindsOrTenants()throws Exception{
  var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var gateway=server();var p=AuditIntegrationAccessTest.config(true);p.put("dining.pay.wxpay-host","http://127.0.0.1:"+gateway.getAddress().getPort());
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-delta-scan",p))).run()){
   app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();var j=fresh();var refunds=ctx.getBean(RefundService.class);var storedSvc=ctx.getBean(StoredValueService.class);var o=paid(10000);var orders=new ArrayList<String>();
   for(int n=0;n<51;n++){String no=pending(o.getOrderNo(),"DELTA-SCAN-ORDER-"+n).refundNo();orders.add(no);MODES.put(no,n==50?"SUCCESS":"SERVER_ERROR");}
   j.update("UPDATE stored_account SET balance=0,gift_balance=0 WHERE id=?",AC);recharge(10100,T+30);var storedNos=new ArrayList<String>();for(int n=0;n<101;n++){String no=stored(100,UUID.randomUUID().toString());storedNos.add(no);MODES.put(no+"-1",n==100?"SUCCESS":"SERVER_ERROR");}
   // The first attempt of each kind throws before network; remaining leading records get signed500.
   j.update("UPDATE refund_order SET payment_no='IQ-DELTA-EXPLICIT-MISSING' WHERE merchant_id=? AND refund_no=?",T,orders.get(0));j.update("UPDATE stored_refund_segment SET recharge_no='IQ-DELTA-EXPLICIT-MISSING' WHERE merchant_id=? AND refund_no=?",T,storedNos.get(0));
   long t2=T+60;other(t2);context(t2,false);var otherOrder=ctx.getBean(OrderService.class).create(new OrderService.CreateRequest(t2+1,t2+2,t2+3,t2+5,List.of(new OrderService.Line(t2+4,1)),0,false,null));var pay=ctx.getBean(PaymentService.class).prepay(otherOrder.getOrderNo());ctx.getBean(PayConfirmTxService.class).confirmPaidInTx(ctx.getBean(PaymentOrderMapper.class).findByOrderNo(otherOrder.getOrderNo()),"IQ-TX-"+pay.paymentNo());context(t2,true);String second=refunds.apply(new RefundService.RefundRequest(otherOrder.getOrderNo(),null,"second tenant",100L),"DELTA-SECOND").refundNo();MODES.put(second,"SUCCESS");
   LocalDateTime before=LocalDateTime.now().minusMinutes(2);j.update("UPDATE refund_order SET created_at=? WHERE merchant_id IN (?,?)",before.minusHours(1),T,t2);j.update("UPDATE stored_refund_order SET created_at=? WHERE merchant_id=?",before.minusHours(1),T);var orderFacts=j.queryForList("SELECT id,merchant_id,refund_no,status,created_at FROM refund_order WHERE merchant_id IN (?,?) ORDER BY merchant_id,id",T,t2);var storedFacts=j.queryForList("SELECT id,merchant_id,refund_no,status,created_at FROM stored_refund_order WHERE merchant_id=? ORDER BY id",T);ev("DELTA_SCAN_FROZEN_OWN_ROWS",Map.of("before",before.toString(),"orders",orderFacts,"stored",storedFacts));
   var observer=new ScanObserver();ctx.getBean(SqlSessionFactory.class).getConfiguration().addInterceptor(observer);int a=APPLY.get(),q=QUERY.get();context(T,true);refunds.retryStuck(before);assertEquals(q+49,QUERY.get());assertEquals(a,APPLY.get());assertEquals(0,state("refund_order",orders.get(50)));assertEquals(0,state("refund_order",second));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM stored_refund_order WHERE merchant_id=? AND status<>0",Integer.class,T));
   // Other tenant begins at its own cursor while primary is between its first and second page.
   context(t2,true);refunds.retryStuck(before);assertEquals(1,state("refund_order",second));assertEquals(0,state("refund_order",orders.get(50)));context(T,true);q=QUERY.get();storedSvc.retryStuckStored(before);assertEquals(q+99,QUERY.get());assertEquals(0,state("stored_refund_order",storedNos.get(100)));assertEquals(0,state("refund_order",orders.get(50)));
   q=QUERY.get();refunds.retryStuck(before.plusMinutes(1));assertEquals(q+1,QUERY.get());assertEquals(1,state("refund_order",orders.get(50)));assertEquals(50,j.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND status=0",Integer.class,T));assertEquals(100L,j.queryForObject("SELECT SUM(refunded_amount) FROM order_payment WHERE merchant_id=? AND order_id=?",Long.class,T,o.getId()));assertEquals(0,state("stored_refund_order",storedNos.get(100)));
   q=QUERY.get();storedSvc.retryStuckStored(before.plusMinutes(1));assertEquals(q+1,QUERY.get());assertEquals(1,state("stored_refund_order",storedNos.get(100)));assertEquals(100,j.queryForObject("SELECT COUNT(*) FROM stored_refund_order WHERE merchant_id=? AND status=0",Integer.class,T));assertEquals(100L,j.queryForObject("SELECT SUM(refunded_amount) FROM stored_recharge_order WHERE merchant_id=?",Long.class,T));assertEquals(a,APPLY.get());
   var pages=observer.rows.stream().filter(x->((Map<?,?>)x).get("mapper").toString().endsWith("findStuckPage")).map(x->(Map<?,?>)x).toList();assertEquals(List.of(50,1,100,1,1),pages.stream().map(x->((List<?>)x.get("selected")).size()).toList());for(var row:pages)for(Object raw:(List<?>)row.get("selected"))assertEquals(row.get("tenant"),((Map<?,?>)raw).get("tenant"));for(var row:pages)assertTrue(row.get("parameters").toString().contains("before="+before),row.toString());assertEquals(orders.get(50),((Map<?,?>)((List<?>)pages.get(3).get("selected")).get(0)).get("no"));assertEquals(storedNos.get(100),((Map<?,?>)((List<?>)pages.get(4).get("selected")).get(0)).get("no"));ev("DELTA_ACTUAL_MAPPER_SERVICE_SCANS",observer.rows);ev("DELTA_SCAN_TAIL_FINANCIAL_SQL",Map.of("primaryOrderTail",funds(orders.get(50),o.getOrderNo()),"storedTail",AuditIntegrationExtraFinanceTest.segmentState(storedNos.get(100)),"secondTenant",j.queryForList("SELECT refund_no,status,refunded_at FROM refund_order WHERE merchant_id=?",t2)));
   AuditIntegrationAccessTest.save("delta-scan-result",Map.of("result","PASS","tenant",T,"otherTenant",t2,"orderTail",orders.get(50),"storedTail",storedNos.get(100),"otherRefund",second,"selectedPageSizes",List.of(50,1,100,1,1),"checks",List.of("real51 order and101 stored plans including valid tails","actual mapper plugin service two finite ticks per kind","first row throws rest leading signed500 still reach tail next tick","other tenant starts independent cursor between primary pages","ORDER/STORED fixed before and upper retained across later timestamp","newSQL financial100 each tail exactly one","no job.run global enumeration or previous-owner object writes")));
  }finally{UserContext.clear();TenantContext.clear();gateway.stop(0);ev("DELTA_SCAN_STOP",Map.of("retained",true));}
 }
}
