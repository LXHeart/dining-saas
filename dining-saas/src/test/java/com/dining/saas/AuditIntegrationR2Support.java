package com.dining.saas;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class AuditIntegrationR2Support {
 static final AtomicInteger PREPAY=new AtomicInteger(),APPLY=new AtomicInteger(),QUERY=new AtomicInteger();
 static final Map<String,String> MODES=new ConcurrentHashMap<>();
 static volatile Runnable prepayAction,queryAction,applyAction;
 static volatile CountDownLatch entered,release;
 static HttpServer server()throws Exception{
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/",x->{try{
   String path=x.getRequestURI().getPath(),method=x.getRequestMethod(),body=new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);ObjectNode result;int status=200;
   if(path.endsWith("/jsapi")){PREPAY.incrementAndGet();if(prepayAction!=null)prepayAction.run();result=J.createObjectNode().put("prepay_id","r2-synthetic-prepay");}
   else if(method.equals("POST")){APPLY.incrementAndGet();var in=J.readTree(body);String no=in.path("out_refund_no").asText(),pay=in.path("out_trade_no").asText();result=J.createObjectNode().put("out_refund_no",no).put("out_trade_no",pay).put("transaction_id","IQ-TX-"+pay).put("refund_id","IQ-R-"+no).put("mchid",MCH).put("status","PROCESSING");result.set("amount",in.path("amount"));CHANNEL.put(no,result.deepCopy());if(applyAction!=null)applyAction.run();}
   else{QUERY.incrementAndGet();String no=path.substring(path.lastIndexOf('/')+1);if(entered!=null){entered.countDown();assertTrue(release.await(15,TimeUnit.SECONDS));}if(queryAction!=null)queryAction.run();String mode=MODES.getOrDefault(no,"PROCESSING");if(mode.equals("NOT_FOUND")||mode.equals("WRONG_404")){status=404;result=J.createObjectNode().put("code",mode.equals("NOT_FOUND")?"RESOURCE_NOT_EXISTS":"OTHER_CODE").put("message","signed controlled absence");}else if(mode.equals("SERVER_ERROR")){status=500;result=J.createObjectNode().put("code","RESOURCE_NOT_EXISTS").put("message","signed error not trusted absence");}else{result=CHANNEL.get(no).deepCopy().put("status",mode);if(mode.equals("SUCCESS"))result.put("success_time",SUCCESS);}}
   String raw=result.toString();headers(raw).forEach((k,v)->x.getResponseHeaders().add(k,v));x.getResponseHeaders().add("Content-Type","application/json");byte[] bytes=raw.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);x.close();ev("R2_REAL_GATEWAY_HTTP",Map.of("method",method,"path",path,"status",status,"response",result));
  }catch(Throwable e){try{x.sendResponseHeaders(500,-1);x.close();ev("R2_GATEWAY_HANDLER_ERROR",Map.of("class",e.getClass().getName(),"message",String.valueOf(e.getMessage())));}catch(Exception ignored){}}});server.start();return server;
 }
 static String token(long actor,long tenant,int version,boolean isSuper,Set<String> permissions){return app.getBean(JwtUtil.class).generate(actor,TokenType.ADMIN,tenant,isSuper,permissions,false,30,version);}
 static String adminToken(){int v=fresh().queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,U);return token(U,T,v,true,Set.of("order:refund","stored:refund","member:asset:view","dish:edit","kitchen:operate"));}
 static String memberToken(){return app.getBean(JwtUtil.class).generate(M,TokenType.MEMBER,T,false,Set.of(),false,30,0);}
 static com.fasterxml.jackson.databind.JsonNode http(String method,String path,String token,Object body)throws Exception{AuditIntegrationAccessTest.port=port;return AuditIntegrationAccessTest.http(method,path,token,body);}
 static com.dining.saas.module.order.entity.Order paid(long amount)throws Exception{member();fresh().update("UPDATE dish SET price=?,vip_price=? WHERE id=?",amount,amount,D);var o=app.getBean(OrderService.class).create(new OrderService.CreateRequest(S,TB,SE,M,List.of(new OrderService.Line(D,1)),0,false,null));var p=app.getBean(PaymentService.class).prepay(o.getOrderNo());app.getBean(PayConfirmTxService.class).confirmPaidInTx(app.getBean(PaymentOrderMapper.class).findByOrderNo(o.getOrderNo()),"IQ-TX-"+p.paymentNo());return o;}
 static RefundService.RefundResult pending(String order,String key){admin();return app.getBean(RefundService.class).apply(new RefundService.RefundRequest(order,null,"R2 controlled",100L),key);}
 static Map<String,Object> funds(String refund,String order){return AuditIntegrationFinanceTest.state(refund,order);}
 static List<Map<String,Object>> waits(String table,String id){return fresh().queryForList("SELECT w.REQUESTING_ENGINE_TRANSACTION_ID trx,w.BLOCKING_ENGINE_TRANSACTION_ID blocker,l.OBJECT_NAME,l.LOCK_DATA,t.PROCESSLIST_ID connection_id FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l ON w.REQUESTING_ENGINE_LOCK_ID=l.ENGINE_LOCK_ID JOIN performance_schema.threads t ON w.REQUESTING_THREAD_ID=t.THREAD_ID WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=? AND l.LOCK_DATA=?",table,id);}
}
