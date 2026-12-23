package com.dining.saas;

import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Local synthetic payment intent, actual RSA/AES verification, actual business transactions and DB waits. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(DiningPaymentNoticeTest.GateConfig.class)
class DiningPaymentNoticeTest {
    static final long M=998462100,A=M+1,S=M+2,T=M+3,D=M+4,P=M+5,N=M+6;
    static final String TOKEN="archiveNoticeSynthetic",KEY="0123456789abcdef0123456789abcdef",SERIAL="ARCHIVE-NOTICE-SERIAL",TX="synthetic-archive-transaction";
    @Autowired JdbcTemplate jdbc;@Autowired PlatformTransactionManager manager;@Autowired StaffOrderService staff;
    @Autowired TableService tables;@Autowired OrderService orders;@Autowired DiningPaymentNoticeTx notices;
    @Autowired WxpayNotifyService callbacks;@Autowired PaymentOrderMapper payments;@Autowired NotifyGateway gateway;
    @Autowired SecretCipher cipher;@Autowired ObjectMapper json;
    @Autowired com.dining.saas.module.merchant.service.ShopArchiveInspector inspector;
    @Autowired com.dining.saas.module.kitchen.service.KitchenService kitchen;
    @Autowired com.dining.saas.module.merchant.service.ShopResourceService resources;
    @Autowired RefundService refunds;@Autowired RefundNotifyService refundCallbacks;
    @Autowired RefundNotifyTxService refundTerminal;
    @Autowired com.dining.saas.security.JwtUtil jwt;
    @Autowired org.springframework.boot.test.web.client.TestRestTemplate http;
    @Autowired com.dining.saas.module.kitchen.ws.KdsPushDispatcher dispatcher;
    @Autowired com.dining.saas.module.kitchen.ws.KitchenWsRegistry wsRegistry;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    String orderNo;long orderId;PaymentOrder payment;KeyPair pair;boolean owned;
    static volatile String holdMethod;static volatile CountDownLatch logWritten,releaseLog;
    static final java.util.concurrent.atomic.AtomicBoolean failAfterResult=new java.util.concurrent.atomic.AtomicBoolean();
    static volatile boolean financeRace,archiveFirst;
    static volatile Long archiveConnection,financeConnection;
    static volatile CountDownLatch financeHeld,financeRelease;
    static final java.util.concurrent.atomic.AtomicBoolean financeGated=new java.util.concurrent.atomic.AtomicBoolean();
    static void pauseFinance(){financeHeld.countDown();try{assertTrue(financeRelease.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    static <T> T financeMapper(Class<T> type,T actual,JdbcTemplate jdbc,boolean order){
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            boolean target=financeRace&&Thread.currentThread().getName().equals("c3-finance")&&(method.getName().equals("lockByOrderNo")||method.getName().equals("lockById"));
            if(target)financeConnection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
            Object result;try{result=method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            if(target&&order&&!archiveFirst&&financeGated.compareAndSet(false,true))pauseFinance();return result;
        }));
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.merchant.service.ShopArchiveParents financeParents(JdbcTemplate jdbc){return new com.dining.saas.module.merchant.service.ShopArchiveParents(jdbc){
            @Override public Locked lock(long tenant,long shop){
                if(financeRace&&tenant==M)archiveConnection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
                var result=super.lock(tenant,shop);
                if(financeRace&&tenant==M&&archiveFirst&&financeGated.compareAndSet(false,true))pauseFinance();return result;
            }
        };}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.order.mapper.OrderMapper financeOrders(@org.springframework.beans.factory.annotation.Qualifier("orderMapper") com.dining.saas.module.order.mapper.OrderMapper actual,JdbcTemplate jdbc){return financeMapper(com.dining.saas.module.order.mapper.OrderMapper.class,actual,jdbc,true);}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.table.mapper.DiningSessionMapper financeSessions(@org.springframework.beans.factory.annotation.Qualifier("diningSessionMapper") com.dining.saas.module.table.mapper.DiningSessionMapper actual,JdbcTemplate jdbc){return financeMapper(com.dining.saas.module.table.mapper.DiningSessionMapper.class,actual,jdbc,false);}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper gatedLog(@org.springframework.beans.factory.annotation.Qualifier("wxpayNotifyLogMapper") com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper actual){
            return (com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper)java.lang.reflect.Proxy.newProxyInstance(actual.getClass().getClassLoader(),new Class<?>[]{com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper.class},(proxy,method,args)->{
                Object value;try{value=method.invoke(actual,args);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                if(args!=null&&args.length>1&&Objects.equals(args[1],M)){
                    if(method.getName().equals("fillResult")&&Objects.equals(args[5],1)&&failAfterResult.compareAndSet(true,false))throw new IllegalStateException("TEST_AFTER_NOTICE_RESULT");
                    if(method.getName().equals(holdMethod)&&logWritten!=null){assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());logWritten.countDown();assertTrue(releaseLog.await(8,TimeUnit.SECONDS));}
                }return value;
            });
        }
    }
    @BeforeEach void setup()throws Exception{
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='ARCHIVE_NOTICE_TEST'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'ARCHIVE_NOTICE_TEST','归档回调合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'回调店',1,1)",S,M);
        FixtureShopOpening.opened(jdbc,manager,M,S,M+80);
        FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,'N1','archive-notice',0)",T,M,S);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'合成菜',1,100,1,0)",D,M,S);
        String session=tables.open(new TableService.OpenRequest(T,1)).sessionNo();
        orderNo=staff.create(new StaffOrderService.CreateRequest(session,List.of(new StaffOrderService.StaffLine(D,null,1)),"合成回调")).orderNo();
        orderId=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,orderNo);
        jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,expire_at) VALUES(?,?,?,'P-ARCHIVE-NOTICE','local-mch','local-app',100,0,1,NOW()+INTERVAL 10 MINUTE)",P,M,orderNo);
        payment=payments.findByPaymentNo("P-ARCHIVE-NOTICE");
        jdbc.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_token,notify_type,raw_body,decrypt_status,process_status) VALUES(?,?,?,1,'{}',1,0)",N,M,TOKEN);
        var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();
        String publicPem="-----BEGIN PUBLIC KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(pair.getPublic().getEncoded())+"\n-----END PUBLIC KEY-----";
        String privatePem="-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(pair.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        jdbc.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) VALUES(?,?,?,?,NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 1 DAY,1)",M+10,M,SERIAL,publicPem);
        jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat','local-app','local-mch',?,?,'ARCHIVE-NOTICE-SERIAL',?,1)",M+11,M,cipher.encryptString(KEY),cipher.encryptString(privatePem),TOKEN);
    }
    @AfterEach void cleanup(){financeRace=false;if(financeRelease!=null)financeRelease.countDown();if(releaseLog!=null)releaseLog.countDown();holdMethod=null;logWritten=null;releaseLog=null;failAfterResult.set(false);UserContext.clear();TenantContext.clear();if(!owned)return;
        jdbc.update("DELETE FROM wxpay_notify_log WHERE notify_token=?",TOKEN);
        for(String t:List.of("shop_calendar_request","shop_calendar_rule","shop_calendar","refund_order_item","refund_order","idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_discount","order_payment","order_item","payment_order","order","merchant_pay_config","wxpay_platform_cert","dining_session","dining_table","dish","admin_operation_log","resource_request","shop_opening_evidence","shop","admin_user_role","admin_user_shop","admin_user"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);
        FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);}
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);t.setTimeout(10);return t;}
    WxpayNotifyService.Ack push(String fault)throws Exception{
        var plain=json.createObjectNode().put("mchid",fault.equals("merchant")?"wrong":"local-mch").put("appid",fault.equals("app")?"wrong":"local-app").put("out_trade_no",payment.getPaymentNo()).put("transaction_id",TX).put("trade_state","SUCCESS");
        plain.putObject("amount").put("total",fault.equals("amount")?101:100);
        var root=json.createObjectNode().put("id","EVENT-ARCHIVE-NOTICE").put("event_type","TRANSACTION.SUCCESS");
        root.putObject("resource").put("associated_data","transaction").put("nonce","abcdefghijkl").put("ciphertext",WxPayV3Crypto.encryptAesGcm(KEY,"transaction","abcdefghijkl",plain.toString()));
        String body=root.toString(),time=Long.toString(System.currentTimeMillis()/1000),nonce="archive-notice";
        var signature=Signature.getInstance("SHA256withRSA");signature.initSign(pair.getPrivate());signature.update((time+"\n"+nonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));
        return callbacks.handle(TOKEN,new WxpayNotifyService.NotifyHeaders(SERIAL,fault.equals("signature")?"invalid":Base64.getEncoder().encodeToString(signature.sign()),time,nonce),body);
    }
    // Explicit historical archived fixture: financial in-flight parents cannot pass normal archive today.
    Map<String,Object> historicalArchive(){
        FixtureActors.admin(jdbc,M,A);tx().execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,M);FixtureShopOpening.archive(jdbc,M,S,M+90);return null;});
        assertEquals("ARCHIVED",resources.detail(S).lifecycle());
        return lifecycleSnapshot();
    }
    Map<String,Object> lifecycleSnapshot(){return Map.of("shop",jdbc.queryForMap("SELECT * FROM shop WHERE id=?",S),"guard",jdbc.queryForMap("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",M),"source",jdbc.queryForList("SELECT * FROM shop_opening_evidence WHERE merchant_id=? ORDER BY id",M),"receipt",jdbc.queryForList("SELECT * FROM resource_request WHERE merchant_id=? ORDER BY id",M));}
    Map<String,Object> financeSnapshot(){var out=new LinkedHashMap<String,Object>();for(String table:List.of("order","order_item","order_payment","payment_order","refund_order","refund_order_item","kitchen_order","kitchen_order_item","dining_session","dining_table","order_sku_occupation","stored_account","stored_flow","point_account","point_flow","coupon_instance"))out.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE merchant_id=? ORDER BY id",M));return out;}
    int normalArchiveDuringFinance(){Thread.currentThread().setName("c3-archive");FixtureActors.admin(jdbc,M,A);try{resources.archive(S,com.dining.saas.module.merchant.dto.ShopResourceInput.parse("{\"contractVersion\":2,\"requestId\":\"finance-race\",\"expectedVersion\":\"1\",\"reason\":\"真实资金父锁竞争\"}","ARCHIVE",null));return 0;}catch(com.dining.saas.common.BizException e){return e.getCode();}finally{UserContext.clear();TenantContext.clear();}}
    void observedFinanceWait(String table,boolean archiveWaits)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<until){Long waiter=archiveWaits?archiveConnection:financeConnection,holder=archiveWaits?financeConnection:archiveConnection;
            if(waiter!=null&&holder!=null){var waits=jdbc.queryForList("SELECT rt.PROCESSLIST_ID waiter,bt.PROCESSLIST_ID holder,r.OBJECT_NAME,r.LOCK_DATA FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID JOIN performance_schema.threads rt ON rt.THREAD_ID=r.THREAD_ID JOIN performance_schema.threads bt ON bt.THREAD_ID=b.THREAD_ID WHERE r.OBJECT_SCHEMA=DATABASE() AND r.OBJECT_NAME=? AND rt.PROCESSLIST_ID=? AND bt.PROCESSLIST_ID=?",table,waiter,holder);if(!waits.isEmpty()){System.out.println("C3 financial mutation/normal archive wait "+waits);return;}}
            Thread.sleep(10);
        }fail("No exact financial parent wait: "+table+" archiveWaits="+archiveWaits);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"first,true","first,false","cancelled,true","cancelled,false","refund-failed,true","refund-failed,false"})
    void normalArchiveSerializesWithActualFinancialMutationBothDirections(String branch,boolean first)throws Exception{
        String refundNo=null;
        if(branch.equals("refund-failed")){
            assertEquals(200,push("").httpStatus());FixtureActors.admin(jdbc,M,A);
            refundNo=FixtureActors.apply(jdbc,refunds,new RefundService.RefundRequest(orderNo,null,"并发全额退款",100L)).refundNo();
            assertEquals(6,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
            assertEquals(100,jdbc.queryForObject("SELECT SUM(refunded_amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));
            assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        }else{
            if(branch.equals("cancelled"))orders.cancel(orderNo);
            // Binding precedes the race, so this gate proves the financial confirm branch, not bind alone.
            notices.bind(payment,TX,100,N);
            assertEquals(0,jdbc.queryForObject("SELECT status FROM payment_order WHERE id=?",Integer.class,P));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        }
        FixtureActors.admin(jdbc,M,A);var lifecycle=lifecycleSnapshot();var financialBefore=financeSnapshot();
        var auditBefore=jdbc.queryForList("SELECT * FROM admin_operation_log WHERE merchant_id=? ORDER BY id",M);
        final String originalRefund=refundNo;
        Callable<Integer> mutate=()->{Thread.currentThread().setName("c3-finance");return TenantContext.supplyWithTenant(M,()->{
            if(branch.equals("refund-failed")){var plain=json.createObjectNode().put("refund_status","ABNORMAL");plain.putObject("amount").put("refund",100);return refundTerminal.driveTerminalState(originalRefund,plain,"REFUND.ABNORMAL").processStatus();}
            var outcome=notices.confirm(payment,TX,N,"TRANSACTION.SUCCESS","FINANCIAL-RACE");assertEquals(branch.equals("cancelled")?PayConfirmTxService.Outcome.REFUND_LATE_PAYMENT:PayConfirmTxService.Outcome.CONFIRMED,outcome);return 1;
        });};
        archiveFirst=first;financeGated.set(false);archiveConnection=null;financeConnection=null;financeHeld=new CountDownLatch(1);financeRelease=new CountDownLatch(1);financeRace=true;
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<Integer> archive,mutation;
            if(first){archive=pool.submit(this::normalArchiveDuringFinance);assertTrue(financeHeld.await(5,TimeUnit.SECONDS));mutation=pool.submit(mutate);}
            else{mutation=pool.submit(mutate);assertTrue(financeHeld.await(5,TimeUnit.SECONDS));archive=pool.submit(this::normalArchiveDuringFinance);}
            observedFinanceWait(branch.equals("refund-failed")?"dining_session":"order",!first);
            assertEquals(financialBefore,financeSnapshot(),"no financial effects visible while first holder is gated");
            financeRelease.countDown();assertEquals(1,mutation.get(5,TimeUnit.SECONDS));assertEquals(3013,archive.get(5,TimeUnit.SECONDS));financeRace=false;
            FixtureActors.admin(jdbc,M,A);assertEquals(lifecycle,lifecycleSnapshot());assertEquals(auditBefore,jdbc.queryForList("SELECT * FROM admin_operation_log WHERE merchant_id=? ORDER BY id",M));
            assertEquals(1,jdbc.queryForObject("SELECT status FROM payment_order WHERE id=?",Integer.class,P));
            assertEquals(branch.equals("cancelled")?4:1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
            assertEquals(branch.equals("cancelled")?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
            assertEquals(branch.equals("cancelled")?0:100,jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE merchant_id=?",Long.class,M));
            assertEquals(0,jdbc.queryForObject("SELECT SUM(refund_qty) FROM order_item WHERE merchant_id=?",Integer.class,M));
            assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_amount) FROM order_item WHERE merchant_id=?",Long.class,M));
            if(branch.equals("cancelled")){
                assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=0 AND refund_amount=100 AND wxpay_amount=100",Integer.class,M,orderNo));
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM order_payment WHERE merchant_id=? AND status<>0",Integer.class,M));
            }else{
                assertEquals(100,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));
                assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));
                assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_qty) FROM kitchen_order_item WHERE merchant_id=?",Integer.class,M));
                assertEquals(branch.equals("refund-failed")?1:0,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
                assertNotNull(jdbc.queryForObject("SELECT paid_at FROM `order` WHERE id=?",java.sql.Timestamp.class,orderId));
                if(branch.equals("refund-failed"))assertEquals(2,jdbc.queryForObject("SELECT status FROM refund_order WHERE merchant_id=?",Integer.class,M));
                else assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,M));
            }
            var after=financeSnapshot();
            if(branch.equals("refund-failed"))assertEquals(200,pushRefundFailure(originalRefund).httpStatus());else assertEquals(200,push("").httpStatus());
            assertEquals(after,financeSnapshot(),"signed replay cannot repeat financial mutation");FixtureActors.admin(jdbc,M,A);assertEquals(lifecycle,lifecycleSnapshot());
        }finally{financeRelease.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));financeRace=false;}
    }
    org.springframework.http.HttpHeaders auth(long actor){var h=new org.springframework.http.HttpHeaders();h.setBearerAuth(jwt.generate(actor,com.dining.saas.security.TokenType.ADMIN,M,true,Set.of(),false,0,0));return h;}
    com.fasterxml.jackson.databind.JsonNode get(String path){return http.exchange(path,org.springframework.http.HttpMethod.GET,new org.springframework.http.HttpEntity<>(auth(A)),com.fasterxml.jackson.databind.JsonNode.class).getBody();}
    @ParameterizedTest @ValueSource(booleans={false,true}) void archivedHistoryAcceptsLatePaymentOrOriginalCancellationCompensationExactlyOnce(boolean cancelled)throws Exception{
        if(cancelled)orders.cancel(orderNo);var lifecycle=historicalArchive();
        assertEquals(200,push("").httpStatus());assertEquals(200,push("").httpStatus());
        assertEquals(cancelled?4:1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        assertEquals(cancelled?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(cancelled?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        if(!cancelled)assertEquals(100,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));
        assertEquals(lifecycle,lifecycleSnapshot());
    }
    @ParameterizedTest @ValueSource(booleans={false,true}) void calendarCloseKeepsLatePaymentAndCancellationCompensationExactlyOnce(boolean cancelled)throws Exception{
        var snapshot=jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE id=?",String.class,orderId);assertNotNull(snapshot);
        if(cancelled)orders.cancel(orderNo);
        FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.closed());
        var view=get("/admin/shop/"+S+"/trading-state").path("data");assertEquals("SHOP_CALENDAR_CLOSED",view.path("statusReason").asText());assertFalse(view.path("canAcceptNewOrder").asBoolean());
        assertEquals(200,push("").httpStatus());var once=financeSnapshot();assertEquals(200,push("").httpStatus());assertEquals(once,financeSnapshot());
        assertEquals(cancelled?4:1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        assertEquals(cancelled?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(cancelled?0:1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(snapshot,jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE id=?",String.class,orderId));
        if(!cancelled){FixtureActors.admin(jdbc,M,A);long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);kitchen.accept(ticket);for(long item:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE kitchen_order_id=?",Long.class,ticket))kitchen.finishItem(item);kitchen.finishOrder(ticket);assertEquals(snapshot,jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE id=?",String.class,orderId));}
    }
    @Test void closedCalendarKeepsOriginalRefundAndFailureRestoration()throws Exception{
        assertEquals(200,push("").httpStatus());FixtureActors.admin(jdbc,M,A);
        var snapshot=jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE id=?",String.class,orderId);assertNotNull(snapshot);
        FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.closed());
        var result=FixtureActors.apply(jdbc,refunds,new RefundService.RefundRequest(orderNo,null,"停业后原单售后",100L));
        assertEquals(6,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(200,pushRefundFailure(result.refundNo()).httpStatus());var once=financeSnapshot();assertEquals(200,pushRefundFailure(result.refundNo()).httpStatus());assertEquals(once,financeSnapshot());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));assertEquals(1,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(snapshot,jdbc.queryForObject("SELECT trading_snapshot_json FROM `order` WHERE id=?",String.class,orderId));
    }
    RefundNotifyService.Ack pushRefundFailure(String refundNo)throws Exception{
        var plain=json.createObjectNode().put("mchid","local-mch").put("out_trade_no",payment.getPaymentNo()).put("transaction_id",TX).put("out_refund_no",refundNo).put("refund_id","synthetic-refund-id").put("refund_status","ABNORMAL");
        plain.putObject("amount").put("total",100).put("refund",100).put("currency","CNY");
        var root=json.createObjectNode().put("id","C3-REFUND-FAILURE").put("event_type","REFUND.ABNORMAL");
        root.putObject("resource").put("associated_data","refund").put("nonce","abcdefghijkl").put("ciphertext",WxPayV3Crypto.encryptAesGcm(KEY,"refund","abcdefghijkl",plain.toString()));
        String body=root.toString(),time=Long.toString(System.currentTimeMillis()/1000),nonce="c3-refund";
        var signature=Signature.getInstance("SHA256withRSA");signature.initSign(pair.getPrivate());signature.update((time+"\n"+nonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));
        return refundCallbacks.handle(TOKEN,new RefundNotifyService.NotifyHeaders(SERIAL,Base64.getEncoder().encodeToString(signature.sign()),time,nonce),body);
    }
    @Test void archivedHistoryRefundFailureRestoresOriginalKitchenAndChannelsOnce()throws Exception{
        assertEquals(200,push("").httpStatus());FixtureActors.admin(jdbc,M,A);
        var result=FixtureActors.apply(jdbc,refunds,new RefundService.RefundRequest(orderNo,null,"全额合成售后",100L));
        assertEquals(6,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        var lifecycle=historicalArchive();assertEquals(200,pushRefundFailure(result.refundNo()).httpStatus());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));assertEquals(2,jdbc.queryForObject("SELECT status FROM refund_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_amount) FROM order_payment WHERE merchant_id=?",Integer.class,M));
        assertEquals(1,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(0,jdbc.queryForObject("SELECT SUM(refunded_qty) FROM kitchen_order_item WHERE merchant_id=?",Integer.class,M));
        var ticket=jdbc.queryForMap("SELECT * FROM kitchen_order WHERE merchant_id=?",M);var channels=jdbc.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",M);
        assertEquals(200,pushRefundFailure(result.refundNo()).httpStatus());assertEquals(ticket,jdbc.queryForMap("SELECT * FROM kitchen_order WHERE merchant_id=?",M));assertEquals(channels,jdbc.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",M));assertEquals(lifecycle,lifecycleSnapshot());
        FixtureActors.admin(jdbc,M,A);long id=((Number)ticket.get("id")).longValue();assertEquals(1,kitchen.snapshot(id,S).ticket().getStatus());
    }
    static class Wire implements java.net.http.WebSocket.Listener{
        final BlockingQueue<String> messages=new LinkedBlockingQueue<>();final StringBuilder text=new StringBuilder();
        final CompletableFuture<Integer> closed=new CompletableFuture<>();
        public void onOpen(java.net.http.WebSocket ws){ws.request(1);}
        public CompletionStage<?> onText(java.net.http.WebSocket ws,CharSequence chunk,boolean last){text.append(chunk);if(last){messages.add(text.toString());text.setLength(0);}ws.request(1);return null;}
        public CompletionStage<?> onClose(java.net.http.WebSocket ws,int code,String reason){closed.complete(code);return null;}
        public void onError(java.net.http.WebSocket ws,Throwable error){closed.completeExceptionally(error);}
    }
    @Test void archivedHistoryRealSocketReconnectRecoversMissedTicketAndRevocationClosesDelivery()throws Exception{
        var lifecycle=historicalArchive();Wire before=new Wire(),after=new Wire();var client=java.net.http.HttpClient.newHttpClient();java.net.http.WebSocket first=null,second=null;
        var uri=java.net.URI.create("ws://127.0.0.1:"+port+"/ws/kitchen?shopId="+S);
        try{
            first=client.newWebSocketBuilder().header("Authorization",auth(A).getFirst("Authorization")).buildAsync(uri,before).get(5,TimeUnit.SECONDS);
            first.sendClose(1000,"local reconnect check").get(5,TimeUnit.SECONDS);assertEquals(1000,before.closed.get(5,TimeUnit.SECONDS));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(wsRegistry.onlineCount(M)!=0&&System.nanoTime()<until)Thread.sleep(10);assertEquals(0,wsRegistry.onlineCount(M));
            assertEquals(200,push("").httpStatus());TenantContext.runWithTenant(M,()->org.springframework.test.util.ReflectionTestUtils.invokeMethod(dispatcher,"dispatchOneMerchant",M));
            assertEquals(1,jdbc.queryForObject("SELECT status FROM local_message WHERE merchant_id=? AND topic='kds.push'",Integer.class,M));
            assertTrue(before.messages.isEmpty());
            long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);
            second=client.newWebSocketBuilder().header("Authorization",auth(A).getFirst("Authorization")).buildAsync(uri,after).get(5,TimeUnit.SECONDS);
            for(String path:List.of("/admin/kitchen/orders?shopId="+S,"/admin/kitchen/compensate?shopId="+S,"/admin/kitchen/order/"+ticket+"?shopId="+S)){
                var result=get(path);assertEquals(0,result.path("code").asInt(),result.toString());assertTrue(result.path("data").toString().contains(Long.toString(ticket)),result.toString());
            }
            var money=jdbc.queryForMap("SELECT status,pay_amount,paid_at FROM `order` WHERE id=?",orderId);var channels=jdbc.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",M);
            jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='NONE' WHERE id=?",A);
            assertEquals(2003,get("/admin/kitchen/compensate?shopId="+S).path("code").asInt());
            assertThrows(ExecutionException.class,()->client.newWebSocketBuilder().header("Authorization",auth(A).getFirst("Authorization")).buildAsync(uri,new Wire()).get(5,TimeUnit.SECONDS));
            FixtureActors.admin(jdbc,M,M+200);kitchen.cancelManually(ticket,2,"本地历史票据撤权验证");
            assertEquals(1008,after.closed.get(5,TimeUnit.SECONDS));assertTrue(after.messages.isEmpty(),"revoked socket must not receive subsequent business payload");assertEquals(0,wsRegistry.onlineCount(M));
            assertEquals(3,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ticket));
            assertEquals(money,jdbc.queryForMap("SELECT status,pay_amount,paid_at FROM `order` WHERE id=?",orderId));assertEquals(channels,jdbc.queryForList("SELECT * FROM order_payment WHERE merchant_id=?",M));
            assertEquals(lifecycle,lifecycleSnapshot());
        }finally{if(first!=null)first.abort();if(second!=null)second.abort();}
    }
    @Test void archivedPaidHistoryRemainsOnRealHttpWebSocketAndReportsWithoutScopeExpansion()throws Exception{
        var lifecycle=historicalArchive();Wire wire=new Wire();var client=java.net.http.HttpClient.newHttpClient();java.net.http.WebSocket socket=null;
        try{
            socket=client.newWebSocketBuilder().header("Authorization",auth(A).getFirst("Authorization")).buildAsync(java.net.URI.create("ws://127.0.0.1:"+port+"/ws/kitchen?shopId="+S),wire).get(5,TimeUnit.SECONDS);
            assertEquals(200,push("").httpStatus());
            TenantContext.runWithTenant(M,()->org.springframework.test.util.ReflectionTestUtils.invokeMethod(dispatcher,"dispatchOneMerchant",M));
            String message=wire.messages.poll(5,TimeUnit.SECONDS);assertNotNull(message);var event=json.readTree(message);assertEquals("kds.push",event.path("type").asText());assertEquals(Long.toString(S),event.path("shopId").asText());assertEquals(Long.toString(orderId),event.path("orderId").asText());
            assertNull(wire.messages.poll(100,TimeUnit.MILLISECONDS));
            long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);
            assertEquals(0,get("/admin/kitchen/order/"+ticket+"?shopId="+S).path("code").asInt());assertEquals(2003,get("/admin/kitchen/order/"+ticket+"?shopId="+(S+900)).path("code").asInt());
            String day=java.time.LocalDate.now().toString();var report=get("/admin/report/overview?date="+day+"&shopId="+S+"&days=7");assertEquals(0,report.path("code").asInt(),report.toString());assertEquals(100,report.path("data").path("cards").path("payAmount").asLong());
            var options=get("/admin/shop/options");assertEquals(0,options.path("code").asInt());assertTrue(options.toString().contains(Long.toString(S)));
            jdbc.update("UPDATE admin_user SET is_super=0,scope_mode='NONE' WHERE id=?",A);
            assertEquals(2003,get("/admin/kitchen/order/"+ticket+"?shopId="+S).path("code").asInt());assertEquals(2003,get("/admin/report/overview?date="+day+"&shopId="+S).path("code").asInt());
            assertEquals(lifecycle,lifecycleSnapshot());
        }finally{if(socket!=null)socket.abort();}
    }
    @Test void signedCallbackAndDuplicateCommitBusinessAndResultTogether()throws Exception{
        assertEquals(200,push("").httpStatus());assertEquals(200,push("").httpStatus());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        assertEquals(List.of(1,3),jdbc.queryForList("SELECT process_status FROM wxpay_notify_log WHERE merchant_id=? AND biz_order_no=? ORDER BY id",Integer.class,M,orderNo));
    }
    @ParameterizedTest @ValueSource(strings={"merchant","app","amount","signature"})
    void invalidCallbackCannotBindToShopOrConfirmPayment(String fault)throws Exception{push(fault);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND biz_order_no IS NOT NULL",Integer.class,M));assertEquals(0,jdbc.queryForObject("SELECT status FROM payment_order WHERE id=?",Integer.class,P));}
    @Test void cancelledOrderRetainsLatePaymentRefundWithoutSalesAdmission()throws Exception{
        orders.cancel(orderNo);jdbc.update("UPDATE shop SET business_status=0 WHERE id=?",S);
        assertEquals(200,push("").httpStatus());assertEquals(200,push("").httpStatus());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=?",Integer.class,M,orderNo));
        assertEquals(4,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
    }
    @Test void cashSettlementConflictIsPreservedThroughDuplicateCallback()throws Exception{
        // Explicit historical closed intent; current staff settlement correctly refuses an in-flight intent.
        jdbc.update("UPDATE payment_order SET status=2 WHERE id=?",P);
        staff.settle(new StaffOrderService.SettleRequest(orderNo,List.of(new StaffOrderService.SettlePayment(5,100L)),null));
        assertEquals(200,push("").httpStatus());assertEquals(200,push("").httpStatus());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND exception_code='LATE_PAYMENT_CONFLICT' AND process_status=2",Integer.class,M));
        assertEquals(100,jdbc.queryForObject("SELECT cash_amount FROM `order` WHERE id=?",Integer.class,orderId));
    }
    @Test void outerFailureCannotEraseTrustedBinding(){notices.bind(payment,TX,100,N);var before=jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",N);gateway.failUnbound(N,M,"outer-failure");assertEquals(before,jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",N));}
    @Test void parentChangedSinceSignatureReadCannotBind(){jdbc.update("UPDATE payment_order SET appid='changed' WHERE id=?",P);assertThrows(IllegalStateException.class,()->notices.bind(payment,TX,100,N));assertNull(jdbc.queryForObject("SELECT biz_order_no FROM wxpay_notify_log WHERE id=?",String.class,N));}
    @Test void resultWriteFailureRollsBackPaymentAndKitchenThenRetryRecovers()throws Exception{
        failAfterResult.set(true);assertEquals(500,push("").httpStatus());
        assertEquals(0,jdbc.queryForObject("SELECT status FROM payment_order WHERE id=?",Integer.class,P));
        assertEquals(0,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        var failed=jdbc.queryForMap("SELECT decrypt_status,process_status,biz_order_no,verified_amount FROM wxpay_notify_log WHERE merchant_id=? AND biz_order_no=?",M,orderNo);
        assertEquals(1,((Number)failed.get("decrypt_status")).intValue());assertEquals(2,((Number)failed.get("process_status")).intValue());assertEquals(100,((Number)failed.get("verified_amount")).intValue());
        assertEquals(200,push("").httpStatus());assertEquals(1,jdbc.queryForObject("SELECT status FROM payment_order WHERE id=?",Integer.class,P));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
        FixtureActors.admin(jdbc,M,A);long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);
        kitchen.accept(ticket);for(long line:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE merchant_id=?",Long.class,M))kitchen.finishItem(line);kitchen.finishOrder(ticket);tables.close(new TableService.CloseRequest(T));
        assertTrue(inspector.inspect(M,S).isEmpty(),inspector.inspect(M,S).toString());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2",Integer.class,M),"historical failure is retained");
    }
    @ParameterizedTest @ValueSource(strings={"fillTrustedPayment","fillResult"})
    void noticeWriterHoldsOriginalOrderUntilItsLogCommits(String method)throws Exception{
        if(method.equals("fillResult"))notices.bind(payment,TX,100,N);
        holdMethod=method;logWritten=new CountDownLatch(1);releaseLog=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var writer=pool.submit(()->TenantContext.supplyWithTenant(M,()->{if(method.equals("fillTrustedPayment"))notices.bind(payment,TX,100,N);else notices.confirm(payment,TX,N,"TRANSACTION.SUCCESS","EV");return true;}));
            assertTrue(logWritten.await(5,TimeUnit.SECONDS));
            var parent=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT id FROM `order` WHERE id=? FOR UPDATE",Long.class,orderId);return jdbc.queryForObject("SELECT process_status FROM wxpay_notify_log WHERE id=?",Integer.class,N);}));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);boolean seen=false;
            while(System.nanoTime()<until){if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='order'",Integer.class)>0){seen=true;break;}Thread.sleep(10);}
            assertTrue(seen,"reverse direction original-order wait");releaseLog.countDown();assertTrue(writer.get(5,TimeUnit.SECONDS));assertEquals(method.equals("fillResult")?1:0,parent.get(5,TimeUnit.SECONDS));
        }finally{releaseLog.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
    long recoveredFailure()throws Exception{
        failAfterResult.set(true);assertEquals(500,push("").httpStatus());assertEquals(200,push("").httpStatus());
        FixtureActors.admin(jdbc,M,A);
        long ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);
        kitchen.accept(ticket);for(long line:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE merchant_id=?",Long.class,M))kitchen.finishItem(line);
        kitchen.finishOrder(ticket);tables.close(new TableService.CloseRequest(T));
        assertTrue(inspector.inspect(M,S).isEmpty());
        return jdbc.queryForObject("SELECT id FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2",Long.class,M);
    }
    @ParameterizedTest @ValueSource(strings={"cash","mch-empty","app-empty","channel-back","channel-back-negative","channel-status","channel-refund-source","order-total"})
    void invalidCurrentBooksCannotCloseOldFailure(String fault)throws Exception{
        long failed=recoveredFailure();
        switch(fault){
            case "cash"->jdbc.update("UPDATE `order` SET cash_amount=1 WHERE id=?",orderId);
            case "mch-empty"->jdbc.update("UPDATE payment_order SET mch_id='' WHERE id=?",P);
            case "app-empty"->jdbc.update("UPDATE payment_order SET appid='' WHERE id=?",P);
            case "channel-back"->jdbc.update("UPDATE order_payment SET refunded_amount=101 WHERE merchant_id=?",M);
            case "channel-back-negative"->jdbc.update("UPDATE order_payment SET refunded_amount=-1 WHERE merchant_id=?",M);
            case "channel-status"->jdbc.update("UPDATE order_payment SET status=2 WHERE merchant_id=?",M);
            case "channel-refund-source"->jdbc.update("UPDATE order_payment SET status=2,refunded_amount=1 WHERE merchant_id=?",M);
            case "order-total"->jdbc.update("UPDATE `order` SET pay_amount=101 WHERE id=?",orderId);
        }
        var before=jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",failed);
        var blockers=inspector.inspect(M,S);
        assertTrue(blockers.stream().anyMatch(b->b.kind().equals("PENDING_COMPENSATION")),fault+" "+blockers);
        assertEquals(before,jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",failed));
    }
    @ParameterizedTest @ValueSource(strings={"tenant","order","payment","transaction","amount","transaction-case","payment-case","empty","null","event","undecrypted","pending","exception","empty-exception","failed-exception","failed-empty-exception","failed-conflict"})
    void successWitnessMustMatchWholeTrustedTransaction(String fault)throws Exception{
        long failed=recoveredFailure();
        long success=jdbc.queryForObject("SELECT id FROM wxpay_notify_log WHERE merchant_id=? AND process_status=1",Long.class,M);
        switch(fault){
            case "tenant"->jdbc.update("UPDATE wxpay_notify_log SET merchant_id=? WHERE id=?",M+999,success);
            case "order"->jdbc.update("UPDATE wxpay_notify_log SET biz_order_no='different-order' WHERE id=?",success);
            case "payment"->jdbc.update("UPDATE wxpay_notify_log SET payment_no='different-payment' WHERE id=?",success);
            case "transaction"->jdbc.update("UPDATE wxpay_notify_log SET wx_transaction_id='different-transaction' WHERE id=?",success);
            case "amount"->jdbc.update("UPDATE wxpay_notify_log SET verified_amount=101 WHERE id=?",success);
            case "transaction-case"->jdbc.update("UPDATE wxpay_notify_log SET wx_transaction_id=UPPER(wx_transaction_id) WHERE id=?",success);
            case "payment-case"->jdbc.update("UPDATE wxpay_notify_log SET payment_no=LOWER(payment_no) WHERE id=?",success);
            case "empty"->jdbc.update("UPDATE wxpay_notify_log SET wx_transaction_id='' WHERE id=?",success);
            case "null"->jdbc.update("UPDATE wxpay_notify_log SET wx_transaction_id=NULL WHERE id=?",success);
            case "event"->jdbc.update("UPDATE wxpay_notify_log SET event_type='OTHER.EVENT',process_status=3 WHERE id=?",success);
            case "undecrypted"->jdbc.update("UPDATE wxpay_notify_log SET decrypt_status=0 WHERE id=?",success);
            case "pending"->jdbc.update("UPDATE wxpay_notify_log SET process_status=0 WHERE id=?",success);
            case "exception"->jdbc.update("UPDATE wxpay_notify_log SET exception_code='UNKNOWN_ERROR' WHERE id=?",success);
            case "empty-exception"->jdbc.update("UPDATE wxpay_notify_log SET exception_code='' WHERE id=?",success);
            case "failed-exception"->jdbc.update("UPDATE wxpay_notify_log SET exception_code='UNKNOWN_ERROR' WHERE id=?",failed);
            case "failed-empty-exception"->jdbc.update("UPDATE wxpay_notify_log SET exception_code='' WHERE id=?",failed);
            case "failed-conflict"->jdbc.update("UPDATE wxpay_notify_log SET exception_code='LATE_PAYMENT_CONFLICT' WHERE id=?",failed);
        }
        var before=jdbc.queryForList("SELECT * FROM wxpay_notify_log WHERE notify_token=? ORDER BY id",TOKEN);
        assertTrue(inspector.inspect(M,S).stream().anyMatch(b->b.kind().equals("PENDING_COMPENSATION")),fault);
        assertEquals(before,jdbc.queryForList("SELECT * FROM wxpay_notify_log WHERE notify_token=? ORDER BY id",TOKEN));
    }
    @ParameterizedTest @ValueSource(strings={"payment0","payment2","payment3","payment4","payment-amount","payment-transaction","payment-notify","order0","order4","order-paid","channel-missing","channel-amount","channel-transaction","channel-paid"})
    void successLogCannotReplaceCurrentPaymentFacts(String fault)throws Exception{
        recoveredFailure();
        switch(fault){
            case "payment0","payment2","payment3","payment4"->jdbc.update("UPDATE payment_order SET status=? WHERE id=?",Integer.parseInt(fault.substring(7)),P);
            case "payment-amount"->jdbc.update("UPDATE payment_order SET amount=101 WHERE id=?",P);
            case "payment-transaction"->jdbc.update("UPDATE payment_order SET wx_transaction_id='other' WHERE id=?",P);
            case "payment-notify"->jdbc.update("UPDATE payment_order SET notify_at=NULL WHERE id=?",P);
            case "order0","order4"->jdbc.update("UPDATE `order` SET status=? WHERE id=?",Integer.parseInt(fault.substring(5)),orderId);
            case "order-paid"->jdbc.update("UPDATE `order` SET paid_at=NULL WHERE id=?",orderId);
            case "channel-missing"->jdbc.update("DELETE FROM order_payment WHERE merchant_id=?",M);
            case "channel-amount"->jdbc.update("UPDATE order_payment SET amount=101 WHERE merchant_id=?",M);
            case "channel-transaction"->jdbc.update("UPDATE order_payment SET trade_no='other' WHERE merchant_id=?",M);
            case "channel-paid"->jdbc.update("UPDATE order_payment SET paid_at=NULL WHERE merchant_id=?",M);
        }
        assertTrue(inspector.inspect(M,S).stream().anyMatch(b->b.kind().equals("PENDING_COMPENSATION")),fault);
    }
    @Test void duplicateChannelIsRejectedByActualUniqueConstraint()throws Exception{
        recoveredFailure();
        assertThrows(org.springframework.dao.DuplicateKeyException.class,()->jdbc.update("INSERT INTO order_payment(id,merchant_id,order_id,pay_channel,amount,status,trade_no,paid_at) VALUES(?,?,?,1,100,1,?,NOW(3))",M+300,M,orderId,TX));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM order_payment WHERE merchant_id=? AND order_id=? AND pay_channel=1",Integer.class,M,orderId));
        assertTrue(inspector.inspect(M,S).isEmpty());
    }
    @Test void duplicateSuccessAndReceiptOrderingDoNotEraseHistory()throws Exception{
        long failed=recoveredFailure();assertEquals(200,push("").httpStatus());
        jdbc.update("DELETE FROM wxpay_notify_log WHERE merchant_id=? AND process_status=1",M);
        jdbc.update("UPDATE wxpay_notify_log SET received_at=DATE_ADD(NOW(3),INTERVAL 1 DAY) WHERE id=?",failed);
        var before=jdbc.queryForList("SELECT * FROM wxpay_notify_log WHERE merchant_id=? ORDER BY id",M);
        assertTrue(inspector.inspect(M,S).isEmpty());assertTrue(inspector.inspect(M,S).isEmpty());
        assertEquals(before,jdbc.queryForList("SELECT * FROM wxpay_notify_log WHERE merchant_id=? ORDER BY id",M));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=?",Integer.class,M));
    }
    @ParameterizedTest @ValueSource(strings={"kitchen","session","pending"})
    void recoveredFailureDoesNotHideOtherPendingFacts(String fault)throws Exception{
        long failed=recoveredFailure();String expected;
        switch(fault){
            case "kitchen"->{jdbc.update("UPDATE kitchen_order SET status=1,finished_at=NULL WHERE merchant_id=?",M);expected="UNFINISHED_FULFILLMENT";}
            case "session"->{jdbc.update("UPDATE dining_session SET status=1,closed_at=NULL WHERE merchant_id=?",M);jdbc.update("UPDATE dining_table SET status=1,session_id=(SELECT id FROM dining_session WHERE merchant_id=?) WHERE id=?",M,T);expected="ACTIVE_SESSION";}
            default->{jdbc.update("UPDATE wxpay_notify_log SET process_status=0 WHERE id=?",failed);expected="UNKNOWN_BUSINESS_STATE";}
        }
        var blockers=inspector.inspect(M,S);assertTrue(blockers.stream().anyMatch(b->b.kind().equals(expected)),blockers.toString());
        assertFalse(blockers.stream().anyMatch(b->b.kind().equals("PENDING_COMPENSATION")),blockers.toString());
    }
    @ParameterizedTest @ValueSource(strings={"bind","confirm","failed"})
    void everyBusinessNoticeWriteWaitsForOriginalOrderParent(String action)throws Exception{
        if(!action.equals("bind"))notices.bind(payment,TX,100,N);
        var before=jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",N);
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var parent=pool.submit(()->tx().execute(t->{jdbc.queryForObject("SELECT id FROM `order` WHERE id=? FOR UPDATE",Long.class,orderId);held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new IllegalStateException(e);}return null;}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            var write=pool.submit(()->TenantContext.supplyWithTenant(M,()->{switch(action){case "bind"->notices.bind(payment,TX,100,N);case "confirm"->notices.confirm(payment,TX,N,"TRANSACTION.SUCCESS","EV");case "failed"->notices.failed(payment,TX,N,"TRANSACTION.SUCCESS","EV","test-failure");}return true;}));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);boolean seen=false;
            while(System.nanoTime()<until){if(jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='order'",Integer.class)>0){seen=true;break;}Thread.sleep(10);}
            assertTrue(seen,"actual original-order lock wait");assertEquals(before,jdbc.queryForMap("SELECT * FROM wxpay_notify_log WHERE id=?",N));
            release.countDown();parent.get(5,TimeUnit.SECONDS);assertTrue(write.get(5,TimeUnit.SECONDS));
            assertEquals(action.equals("confirm")?1:action.equals("failed")?2:0,jdbc.queryForObject("SELECT process_status FROM wxpay_notify_log WHERE id=?",Integer.class,N));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));}
    }
}
