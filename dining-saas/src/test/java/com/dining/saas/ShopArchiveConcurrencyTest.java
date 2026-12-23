package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.DiningPaymentNoticeTx;
import com.dining.saas.module.table.mapper.*;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Actual archive service versus actual original-business services, with observed MySQL row waits.
 * Gates wrap real mapper SQL or pause after real archive parent locks; they do not replace business outcomes. */
@SpringBootTest @Import(ShopArchiveConcurrencyTest.GateConfig.class)
class ShopArchiveConcurrencyTest {
    static final long M=998463100,A=M+1,B=M+2,S=M+3,T=M+4,D=M+5,P=M+6,N=M+7;
    static volatile boolean armed,archiveFirst;static volatile String lockTable;
    static volatile Long archiveConnection,businessConnection;
    static volatile CountDownLatch held,release;
    static final AtomicBoolean gated=new AtomicBoolean();
    @Autowired JdbcTemplate jdbc;@Autowired PlatformTransactionManager manager;
    @Autowired ShopResourceService resources;@Autowired StaffOrderService staff;@Autowired OrderService orders;
    @Autowired RefundService refunds;@Autowired TableService tables;@Autowired KitchenService kitchen;
    @Autowired DiningPaymentNoticeTx notices;@Autowired PaymentOrderMapper payments;
    boolean owned;String orderNo,session,targetSession;long orderId,ticket;
    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;

    static void pause(){held.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS),"gate release");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    static <T> T mapper(Class<T> type,T actual,JdbcTemplate jdbc,String table){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            boolean locking=method.getName().equals("lockByOrderNo")||method.getName().equals("lockById")
                    ||method.getName().equals("selectOne")&&args!=null&&args.length>0
                    &&args[0] instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?,?,?> wrapper&&wrapper.getSqlSegment().contains("FOR UPDATE");
            boolean target=armed&&Thread.currentThread().getName().equals("archive-business")&&locking&&table.equals(lockTable);
            if(target)businessConnection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
            Object result;try{result=method.invoke(actual,args);}catch(InvocationTargetException e){throw e.getCause();}
            if(target&&!archiveFirst&&gated.compareAndSet(false,true))pause();return result;
        }));
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @Bean @Primary ShopArchiveParents gatedParents(JdbcTemplate jdbc){return new ShopArchiveParents(jdbc){
            @Override public Locked lock(long tenant,long shop){
                if(armed&&tenant==M)archiveConnection=jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
                var value=super.lock(tenant,shop);
                if(armed&&tenant==M&&archiveFirst&&gated.compareAndSet(false,true))pause();return value;
            }
        };}
        @Bean @Primary OrderMapper gatedOrders(@org.springframework.beans.factory.annotation.Qualifier("orderMapper") OrderMapper actual,JdbcTemplate jdbc){return mapper(OrderMapper.class,actual,jdbc,"order");}
        @Bean @Primary DiningTableMapper gatedTables(@org.springframework.beans.factory.annotation.Qualifier("diningTableMapper") DiningTableMapper actual,JdbcTemplate jdbc){return mapper(DiningTableMapper.class,actual,jdbc,"dining_table");}
        @Bean @Primary DiningSessionMapper gatedSessions(@org.springframework.beans.factory.annotation.Qualifier("diningSessionMapper") DiningSessionMapper actual,JdbcTemplate jdbc){return mapper(DiningSessionMapper.class,actual,jdbc,"dining_session");}
    }
    @BeforeEach void seed(){
        // 开业信封写门（F2/端口绑定族）：resources.archive 走 OpeningWriterTx 门控，需要受信
        // 3418 专用实例 + 合成 launch 会话（entryScope 含 ShopResourceService.archive）。
        // 仅在 3418 上 attach（cu1-family2 lane 口径）；共享 3407 上结构性不可过（COV_ENVIRONMENT_
        // UNTRUSTED），不 attach 以保持全量电池的既有红形态与计数。
        if(Integer.valueOf(3418).equals(jdbc.queryForObject("SELECT @@port",Integer.class)))
            openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='ARCHIVE_RACE_TEST'",Integer.class,M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'ARCHIVE_RACE_TEST','归档竞争合成测试',1)",M);owned=true;
        FixtureEntitlements.active(jdbc,M);FixtureActors.admin(jdbc,M,A);FixtureActors.admin(jdbc,M,B);actor(A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'归档竞争店',1,1)",S,M);
        FixtureShopOpening.opened(jdbc,manager,M,S,M+80);
        FixtureShopCalendar.set(jdbc,manager,M,S,FixtureShopCalendar.allDay());
        for(long id:List.of(T,T+100,T+101))jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,qr_token,status) VALUES(?,?,?,?,?,0)",id,M,S,"C"+id,"archive-race-"+id);
        jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES(?,?,?,'竞争菜',1,100,1,0)",D,M,S);
        session=tables.open(new TableService.OpenRequest(T,1)).sessionNo();
        orderNo=staff.create(new StaffOrderService.CreateRequest(session,List.of(new StaffOrderService.StaffLine(D,null,1)),"并发验证")).orderNo();
        orderId=jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?",Long.class,M,orderNo);
    }
    void actor(long id){CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(M);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);u.setTokenVersion(0);UserContext.set(u);TenantContext.setTenantId(M);}
    @AfterEach void cleanup(){
        armed=false;if(release!=null)release.countDown();UserContext.clear();TenantContext.clear();
        if(openingLaunch!=null){try{openingLaunch.close();}catch(Exception ignored){}openingLaunch=null;}
        if(!owned)return;
        for(String t:List.of("opening_source_revision","refund_order_item","refund_order","wxpay_notify_log","idempotent_commit","idempotent_record","local_message","kitchen_order_item","kitchen_order","order_sku_occupation","order_discount","order_payment","order_item","payment_order","order","dining_session_participant","dining_session","dining_table","dish","admin_operation_log","resource_request","shop_opening_evidence","shop","admin_user_role","admin_user_shop","admin_user"))jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id=?",M);
        FixtureShopCalendar.cleanup(jdbc,M);FixtureEntitlements.cleanup(jdbc,M);jdbc.update("DELETE FROM merchant WHERE id=?",M);
    }
    void prepare(String action){
        if(Set.of("merge","transfer","cancel").contains(action)){
            if(action.equals("merge"))targetSession=tables.open(new TableService.OpenRequest(T+100,1)).sessionNo();return;
        }
        if(action.startsWith("notice")){
            jdbc.update("INSERT INTO payment_order(id,merchant_id,order_no,payment_no,mch_id,appid,amount,status,pay_type,expire_at) VALUES(?,?,?,'P-ARCHIVE-RACE','local-mch','local-app',100,0,1,NOW()+INTERVAL 10 MINUTE)",P,M,orderNo);
            jdbc.update("INSERT INTO wxpay_notify_log(id,merchant_id,notify_token,notify_type,raw_body,decrypt_status,process_status) VALUES(?,?,'archive-race',1,'{}',1,0),(?,?,'archive-race',1,'{}',1,0)",N,M,N+100,M);
            var p=payments.findByPaymentNo("P-ARCHIVE-RACE");notices.bind(p,"race-transaction",100,N);notices.confirm(p,"race-transaction",N,"TRANSACTION.SUCCESS","race-event");
            if(!action.equals("notice"))notices.bind(p,"race-transaction",100,N+100);
        }else staff.settle(new StaffOrderService.SettleRequest(orderNo,List.of(new StaffOrderService.SettlePayment(5,100L)),null));
        ticket=jdbc.queryForObject("SELECT id FROM kitchen_order WHERE merchant_id=?",Long.class,M);
        kitchen.accept(ticket);for(long line:jdbc.queryForList("SELECT id FROM kitchen_order_item WHERE merchant_id=?",Long.class,M))kitchen.finishItem(line);
        if(!action.equals("kitchen"))kitchen.finishOrder(ticket);
        tables.close(new TableService.CloseRequest(T));
    }
    int archive(){
        Thread.currentThread().setName("archive-command");actor(A);
        try{resources.archive(S,ShopResourceInput.parse("{\"contractVersion\":2,\"requestId\":\"race-archive\",\"expectedVersion\":\"1\",\"reason\":\"竞争验证\"}","ARCHIVE",null));return 0;}
        catch(BizException e){System.out.println("C3 archive BizException code="+e.getCode()+" msg="+e.getMessage());return e.getCode();}
        catch(RuntimeException e){System.out.println("C3 archive thread failed: "+e.getClass().getName()+": "+e.getMessage());throw e;}
        finally{UserContext.clear();TenantContext.clear();}
    }
    boolean business(String action){
        Thread.currentThread().setName("archive-business");actor(B);
        try{
            switch(action){
                case "refund"->refunds.preparePlan(new RefundService.RefundRequest(orderNo,null,"原单售后",50L),"race-refund");
                case "kitchen"->kitchen.finishOrder(ticket);
                case "notice"->notices.bind(payments.findByPaymentNo("P-ARCHIVE-RACE"),"race-transaction",100,N+100);
                case "notice-confirm"->notices.confirm(payments.findByPaymentNo("P-ARCHIVE-RACE"),"race-transaction",N+100,"TRANSACTION.SUCCESS","race-event");
                case "notice-failed"->notices.failed(payments.findByPaymentNo("P-ARCHIVE-RACE"),"race-transaction",N+100,"TRANSACTION.SUCCESS","race-event","synthetic ordinary failure");
                case "merge"->tables.merge(new TableService.MergeRequest(session,targetSession));
                case "transfer"->tables.transfer(new TableService.TransferRequest(session,T+100));
                case "cancel"->orders.cancel(orderNo);
            }return true;
        }finally{UserContext.clear();TenantContext.clear();}
    }
    void observedWait(boolean archiveWaiting)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<until){
            Long connection=archiveWaiting?archiveConnection:businessConnection;
            if(connection!=null&&jdbc.queryForObject("SELECT COUNT(*) FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID JOIN performance_schema.threads t ON t.THREAD_ID=l.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=? AND t.PROCESSLIST_ID=?",Integer.class,lockTable,connection)>0){
                System.out.println("C3 actual archive/business wait: table="+lockTable+", archiveWaiting="+archiveWaiting+", connection="+connection);return;
            }Thread.sleep(10);
        }fail("No actual row wait: "+lockTable+" archiveWaiting="+archiveWaiting);
    }
    @ParameterizedTest @CsvSource({"refund,true","refund,false","kitchen,true","kitchen,false","notice,true","notice,false","notice-confirm,true","notice-confirm,false","notice-failed,true","notice-failed,false","merge,true","merge,false","transfer,true","transfer,false","cancel,true","cancel,false"})
    void archiveAndOriginalBusinessSerializeInBothDirections(String action,boolean first)throws Exception{
        prepare(action);lockTable=Set.of("merge","transfer").contains(action)?"dining_table":action.equals("cancel")?"dining_session":"order";
        archiveFirst=first;archiveConnection=null;businessConnection=null;gated.set(false);held=new CountDownLatch(1);release=new CountDownLatch(1);armed=true;
        var pool=Executors.newFixedThreadPool(2);Future<Integer> arch;Future<Boolean> business;
        try{
            if(first){arch=pool.submit(this::archive);assertTrue(held.await(5,TimeUnit.SECONDS));business=pool.submit(()->business(action));}
            else{business=pool.submit(()->business(action));assertTrue(held.await(5,TimeUnit.SECONDS));arch=pool.submit(this::archive);}
            observedWait(!first);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
            release.countDown();assertTrue(business.get(5,TimeUnit.SECONDS));
            boolean succeeds=first&&Set.of("refund","notice").contains(action)||!first&&Set.of("kitchen","notice-confirm","notice-failed").contains(action);
            assertEquals(succeeds?0:3013,arch.get(5,TimeUnit.SECONDS));
            assertEquals(succeeds?1:0,jdbc.queryForObject("SELECT COUNT(*) FROM resource_request WHERE merchant_id=?",Integer.class,M));
            assertEquals(succeeds?2:1,jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",Long.class,M));
            actor(A);assertEquals(succeeds?"ARCHIVED":"OPENED",resources.detail(S).lifecycle());
            if(action.equals("refund"))assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND execution_phase='PREPARED'",Integer.class,M));
            if(action.startsWith("notice")){
                assertEquals(orderNo,jdbc.queryForObject("SELECT biz_order_no FROM wxpay_notify_log WHERE id=?",String.class,N+100));
                assertEquals(action.equals("notice-confirm")?3:action.equals("notice-failed")?2:0,jdbc.queryForObject("SELECT process_status FROM wxpay_notify_log WHERE id=?",Integer.class,N+100));
            }
            if(action.equals("kitchen"))assertEquals(2,jdbc.queryForObject("SELECT status FROM kitchen_order WHERE id=?",Integer.class,ticket));
            if(action.equals("merge"))assertEquals(targetSession,jdbc.queryForObject("SELECT s.session_no FROM `order` o JOIN dining_session s ON s.id=o.session_id WHERE o.id=?",String.class,orderId));
            if(action.equals("transfer"))assertEquals(T+100,jdbc.queryForObject("SELECT table_id FROM dining_session WHERE merchant_id=? AND session_no=?",Long.class,M,session));
            if(action.equals("cancel"))assertEquals(4,jdbc.queryForObject("SELECT status FROM `order` WHERE id=?",Integer.class,orderId));
        }finally{release.countDown();pool.shutdown();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS));armed=false;}
    }
}
