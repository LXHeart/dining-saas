package com.dining.saas;

import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independent real MySQL, HTTP gateway loopback and cryptographically valid HTTP notifications. */
class AuditIntegrationFinanceTest {
    static final ObjectMapper J=AuditIntegrationAccessTest.JSON;
    static final long T=8829120101L+100*Integer.parseInt(System.getenv("DINING_AUDIT_FIXTURE_RUN")),S=T+1,TB=T+2,SE=T+3,D=T+4,M=T+5,AC=T+6,U=T+7;
    static final String API="0123456789abcdef0123456789abcdef",SERIAL="IQCERT"+T,MCH="1900000912",TOKEN="AuditIntegrationRefund"+T,NONCE="1234567890ab";
    static final String SUCCESS="2026-11-28T23:59:00+08:00";
    static final Map<String,ObjectNode> CHANNEL=new ConcurrentHashMap<>();
    static final List<Object> EVENTS=new CopyOnWriteArrayList<>();
    static KeyPair pair; static int port; static ConfigurableApplicationContext app;
    static synchronized void ev(String kind,Object value)throws Exception{EVENTS.add(Map.of("at",Instant.now().toString(),"type",kind,"value",value));AuditIntegrationAccessTest.save("finance-events",EVENTS);}
    static JdbcTemplate fresh(){return AuditIntegrationAccessTest.fresh();}
    static String pem(String type,byte[] b){return "-----BEGIN "+type+"-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(b)+"\n-----END "+type+"-----";}
    static Map<String,String> headers(String body)throws Exception{
        String time=String.valueOf(Instant.now().getEpochSecond());var signature=Signature.getInstance("SHA256withRSA");signature.initSign(pair.getPrivate());
        signature.update((time+"\n"+NONCE+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));
        return Map.of("Wechatpay-Serial",SERIAL,"Wechatpay-Timestamp",time,"Wechatpay-Nonce",NONCE,"Wechatpay-Signature",Base64.getEncoder().encodeToString(signature.sign()));
    }
    static HttpServer channel()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",x->{try{
            String path=x.getRequestURI().getPath(),method=x.getRequestMethod(),body=new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);ObjectNode result;
            if(path.endsWith("/jsapi")){result=J.createObjectNode().put("prepay_id","integration-prepay");}
            else if(method.equals("POST")){
                var in=J.readTree(body);String no=in.path("out_refund_no").asText(),pay=in.path("out_trade_no").asText();
                result=J.createObjectNode().put("out_refund_no",no).put("out_trade_no",pay).put("transaction_id","IQ-TX-"+pay).put("refund_id","IQ-R-"+no).put("mchid",MCH).put("status","PROCESSING");result.set("amount",in.path("amount"));CHANNEL.put(no,result.deepCopy());
            }else{String no=path.substring(path.lastIndexOf('/')+1);result=CHANNEL.get(no).deepCopy().put("status","SUCCESS").put("success_time",SUCCESS);}
            String raw=result.toString();headers(raw).forEach((k,v)->x.getResponseHeaders().add(k,v));x.getResponseHeaders().add("Content-Type","application/json");
            byte[] bytes=raw.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
            ev("LOOPBACK_GATEWAY",Map.of("method",method,"path",path,"response",result,"requestAuthorization","present="+(x.getRequestHeaders().getFirst("Authorization")!=null)));
        }catch(Exception e){try{x.sendResponseHeaders(500,-1);x.close();}catch(Exception ignored){}throw new RuntimeException(e);}});server.start();return server;
    }
    static void member(){var u=new CurrentUser();u.setUserId(M);u.setMerchantId(T);u.setTokenType(TokenType.MEMBER);u.setTokenVersion(0);TenantContext.setTenantId(T);UserContext.set(u);}
    static void admin(){var u=new CurrentUser();u.setUserId(U);u.setMerchantId(T);u.setTokenType(TokenType.ADMIN);u.setTokenVersion(0);u.setSuperAdmin(true);u.setPermissions(Set.of("order:refund","account:manage"));TenantContext.setTenantId(T);UserContext.set(u);}
    static void seed()throws Exception{
        var j=fresh();assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM merchant WHERE id=?",Integer.class,T));
        j.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,?,'integration-finance',1)",T,"IQFIN"+T);
        j.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'integration-finance','unused-generated-jwt',1,1,'ALL')",U,T);
        j.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'integration-finance',1,1)",S,T);
        FixtureEntitlements.active(j,T);
        FixtureShopOpening.opened(j,app.getBean(PlatformTransactionManager.class),T,S,T+8);
        FixtureShopCalendar.set(j,app.getBean(PlatformTransactionManager.class),T,S,FixtureShopCalendar.allDay());
        j.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,'IF912',4,?,1)",TB,T,S,"IF912TABLETOKEN"+T);
        j.update("INSERT INTO dining_session(id,merchant_id,shop_id,table_id,session_no,status) VALUES(?,?,?,?,?,1)",SE,T,S,TB,"IF912SESSION"+T);
        j.update("INSERT INTO dish(id,merchant_id,shop_id,name,type,price,vip_price,status,sold_out) VALUES(?,?,?,'IF912 noodles',1,5000,4000,1,0)",D,T,S);
        j.update("INSERT INTO member(id,merchant_id,openid,status) VALUES(?,?,'IF912OPENID',1)",M,T);
        j.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",T+9,T,SE,M);
        j.update("INSERT INTO stored_account(id,merchant_id,member_id,balance,gift_balance,status) VALUES(?,?,?,3000,500,1)",AC,T,M);
        j.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) VALUES(?,?,?,?,NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 30 DAY,1)",T+10,T,SERIAL,pem("PUBLIC KEY",pair.getPublic().getEncoded()));
        var cipher=app.getBean(SecretCipher.class);
        j.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES(?,?,'wechat','wxIF912',?,?,?,?,?,1)",T+11,T,MCH,cipher.encryptString(API),cipher.encryptString(pem("PRIVATE KEY",pair.getPrivate().getEncoded())),SERIAL,TOKEN);
        ev("FIXTURE",Map.of("tenant",T,"shop",S,"table",TB,"session",SE,"dish",D,"member",M,"account",AC,"admin",U,"credentialMaterial","generated and encrypted in test tenant; no production values"));
    }
    static Map<String,Object> state(String refund,String order){var j=fresh();var r=new LinkedHashMap<String,Object>();
        r.put("refund",j.queryForList("SELECT status,channel_status,channel_result_json,channel_confirmed_at,refunded_at,point_earn_due,point_earn_back,point_back,execution_phase FROM refund_order WHERE merchant_id=? AND refund_no=?",T,refund));
        r.put("account",j.queryForList("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE merchant_id=? AND member_id=?",T,M));
        r.put("flows",j.queryForList("SELECT biz_no,account_type,amount,before_balance,after_balance,idempotent_key FROM stored_flow WHERE merchant_id=? ORDER BY id",T));
        r.put("points",j.queryForList("SELECT * FROM point_account WHERE merchant_id=?",T));r.put("pointFlows",j.queryForList("SELECT * FROM point_flow WHERE merchant_id=? ORDER BY id",T));
        r.put("payments",j.queryForList("SELECT pay_channel,amount,refunded_amount FROM order_payment WHERE merchant_id=? AND order_id=(SELECT id FROM `order` WHERE order_no=? AND merchant_id=?) ORDER BY pay_channel",T,order,T));
        r.put("session",j.queryForList("SELECT total_amount FROM dining_session WHERE id=?",SE));r.put("items",j.queryForList("SELECT refund_qty,refunded_amount FROM order_item WHERE merchant_id=? AND order_id=(SELECT id FROM `order` WHERE merchant_id=? AND order_no=?) ORDER BY id",T,T,order));return r;
    }
    static HttpResponse<String> notify(String refund,String status,long amount,String paymentOverride)throws Exception{
        ObjectNode p=CHANNEL.get(refund).deepCopy();p.remove("status");p.put("refund_status",status).put("success_time",SUCCESS);((ObjectNode)p.get("amount")).put("refund",amount);p.withObject("amount").remove("currency");if(paymentOverride!=null)p.put("out_trade_no",paymentOverride);
        String ciphertext=WxPayV3Crypto.encryptAesGcm(API,"refund",NONCE,p.toString());
        ObjectNode root=J.createObjectNode().put("id","IQ-EVENT-"+UUID.randomUUID()).put("event_type","REFUND."+status).put("resource_type","encrypt-resource");root.putObject("resource").put("algorithm","AEAD_AES_256_GCM").put("ciphertext",ciphertext).put("associated_data","refund").put("nonce",NONCE);
        String raw=root.toString();var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/pay/refund-notify/"+TOKEN)).timeout(Duration.ofSeconds(20)).header("Content-Type","application/json");headers(raw).forEach(request::header);
        var response=HttpClient.newHttpClient().send(request.POST(HttpRequest.BodyPublishers.ofString(raw)).build(),HttpResponse.BodyHandlers.ofString());
        ev("SIGNED_HTTP_NOTIFY",Map.of("plainSyntheticPayload",p,"status",response.statusCode(),"response",J.readTree(response.body())));return response;
    }
    @Test void cp2ApplyNotifyRollbackQueryAndRace()throws Exception{
        var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var mockChannel=channel();var props=AuditIntegrationAccessTest.config(true);props.put("dining.pay.wxpay-host","http://127.0.0.1:"+mockChannel.getAddress().getPort());
        try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("independent-finance",props))).run()){
            app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();member();
            var orders=ctx.getBean(OrderService.class);var payments=ctx.getBean(PaymentService.class);var refunds=ctx.getBean(RefundService.class);
            Order order=orders.create(new OrderService.CreateRequest(S,TB,SE,M,List.of(new OrderService.Line(D,3)),0,true,null));assertEquals(12000,order.getPayAmount());assertEquals(8500,order.getWxpayAmount());
            var pay=payments.prepay(order.getOrderNo());ctx.getBean(PayConfirmTxService.class).confirmPaidInTx(ctx.getBean(PaymentOrderMapper.class).findByOrderNo(order.getOrderNo()),"IQ-TX-"+pay.paymentNo());admin();
            var accepted=refunds.apply(new RefundService.RefundRequest(order.getOrderNo(),null,"integration partial",1000L),"IQ-FIN-APPLY-1");String no=accepted.refundNo();assertEquals(0,accepted.status());assertEquals(709,accepted.wxpayAmount());assertEquals(250,accepted.storedPrincipalAmount());assertEquals(41,accepted.storedGiftAmount());
            var before=state(no,order.getOrderNo());ev("APPLY_PENDING_SQL",before);assertEquals(0L,fresh().queryForObject("SELECT balance FROM stored_account WHERE id=?",Long.class,AC));
            var bad=notify(no,"SUCCESS",710,null);var after=state(no,order.getOrderNo());ev("BAD_AMOUNT_SQL",after);assertEquals(before,after);assertEquals(500,bad.statusCode());
            assertTrue(fresh().queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2",Integer.class,T)>0);
            var badPayment=notify(no,"SUCCESS",709,"OTHER-PAYMENT");assertEquals(before,state(no,order.getOrderNo()));assertEquals(500,badPayment.statusCode());
            // Reject a late point-ledger write, after refund status, session, stored ledger and channel updates.
            fresh().execute("ALTER TABLE point_flow ADD CONSTRAINT iq_finance_rollback CHECK (NOT (merchant_id="+T+" AND idempotent_key='POINT:EARN_BACK:"+no+"'))");
            try{var fault=notify(no,"SUCCESS",709,null);var rolled=state(no,order.getOrderNo());ev("LATE_MAPPER_FAILURE_ROLLBACK_SQL",rolled);assertEquals(before,rolled);assertEquals(500,fault.statusCode());}
            finally{fresh().execute("ALTER TABLE point_flow DROP CHECK iq_finance_rollback");ev("FAULT_RESTORED",Map.of("constraint","iq_finance_rollback","present",fresh().queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_name='iq_finance_rollback'",Integer.class)));}
            assertEquals(200,notify(no,"SUCCESS",709,null).statusCode());var completed=state(no,order.getOrderNo());ev("SUCCESS_SQL",completed);
            assertEquals(250L,fresh().queryForObject("SELECT balance FROM stored_account WHERE id=?",Long.class,AC));assertEquals(41L,fresh().queryForObject("SELECT gift_balance FROM stored_account WHERE id=?",Long.class,AC));
            assertEquals(LocalDateTime.of(2026,11,28,23,59),fresh().queryForObject("SELECT refunded_at FROM refund_order WHERE refund_no=?",LocalDateTime.class,no));
            assertEquals(200,notify(no,"SUCCESS",709,null).statusCode());assertEquals(completed,state(no,order.getOrderNo()));
            // Query uses real HttpWxPayGateway response verification and the same production closure transaction.
            admin();var second=refunds.apply(new RefundService.RefundRequest(order.getOrderNo(),null,"integration query",1000L),"IQ-FIN-APPLY-2");assertEquals(0,second.status());
            var executor=Executors.newFixedThreadPool(2);
            try(var lock=OpeningProductionTestSupport.source().getConnection()){
                lock.setAutoCommit(false);try(var st=lock.prepareStatement("SELECT id FROM dining_session WHERE merchant_id=? AND id=? FOR UPDATE")){st.setLong(1,T);st.setLong(2,SE);try(var rs=st.executeQuery()){assertTrue(rs.next());}}
                String token=ctx.getBean(JwtUtil.class).generate(U,TokenType.ADMIN,T,true,Set.of("order:refund"),false,30,0);
                var query=executor.submit(()->{var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/admin/refund/"+second.refundNo()+"/refresh")).timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+token).POST(HttpRequest.BodyPublishers.noBody()).build();return HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofString());});
                var callback=executor.submit(()->notify(second.refundNo(),"SUCCESS",709,null));
                List<Map<String,Object>> waits=List.of();long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
                try{
                    while(System.nanoTime()<deadline){
                        waits=fresh().queryForList("SELECT w.REQUESTING_ENGINE_TRANSACTION_ID request_trx,w.BLOCKING_ENGINE_TRANSACTION_ID blocker_trx,l.OBJECT_NAME,l.INDEX_NAME,l.LOCK_MODE,l.LOCK_DATA,t.PROCESSLIST_ID connection_id FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON w.REQUESTING_ENGINE_LOCK_ID=l.ENGINE_LOCK_ID JOIN performance_schema.threads t ON w.REQUESTING_THREAD_ID=t.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='dining_session'");
                        if(waits.stream().map(x->x.get("request_trx")).distinct().count()>=2)break;Thread.sleep(40);
                    }
                    ev("ACTUAL_TWO_TRANSACTION_LOCK_WAIT",waits);assertEquals(2,waits.stream().map(x->x.get("request_trx")).distinct().count(),"Both real HTTP handlers must reach the same session lock competition");
                }finally{lock.rollback();}
                var qr=query.get(20,TimeUnit.SECONDS);var nr=callback.get(20,TimeUnit.SECONDS);ev("RACE_HTTP_QUERY",Map.of("status",qr.statusCode(),"body",J.readTree(qr.body())));
                assertEquals(200,qr.statusCode());assertEquals(0,J.readTree(qr.body()).path("code").asInt());assertEquals(200,nr.statusCode());
            }finally{executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS));}
            assertEquals(1,fresh().queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,second.refundNo()));
            assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND idempotent_key=?",Integer.class,T,"REFUND:1:"+second.refundNo()));
            assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND idempotent_key=?",Integer.class,T,"REFUND:2:"+second.refundNo()));
            assertEquals(500L,fresh().queryForObject("SELECT balance FROM stored_account WHERE id=?",Long.class,AC));ev("QUERY_NOTIFY_RACE_SUCCESS_SQL",state(second.refundNo(),order.getOrderNo()));
            AuditIntegrationAccessTest.save("finance-result",Map.of("result","PASS_SUBSET","order",order.getOrderNo(),"payment",pay.paymentNo(),"refunds",List.of(no,second.refundNo()),"checks",List.of("APPLY pending","signed HTTP amount/original-payment rejection and P_FAIL","real mapper late ledger rollback","same-number retry","duplicate no replay","business success time","real signed query/notify closure","two actual transactions observed waiting for same session row"),"remaining","segmented and reward/money selections"));
        }finally{UserContext.clear();TenantContext.clear();mockChannel.stop(0);ev("STOP",Map.of("httpPort",port,"gatewayStopped",true,"fixturesRetained",true));}
    }
}
