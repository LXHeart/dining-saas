package com.dining.saas;

import com.dining.saas.module.pay.crypto.SecretCipher;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.*;
import org.springframework.context.ConfigurableApplicationContext;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** QA-owned loopback external boundary. Production HTTP gateway/crypto/transactions remain intact. */
class OptQaSystemRefundSupport extends OptQaSupport {
 static HttpServer channel;static ExecutorService channelPool;static KeyPair keys;static String certPem;static String serial;
 static final byte[] API_KEY=new byte[32];
 static final Map<String,Late> refunds=new ConcurrentHashMap<>();
 static final Map<String,String> statuses=new ConcurrentHashMap<>();
 static final Map<String,AtomicInteger> posts=new ConcurrentHashMap<>(),queries=new ConcurrentHashMap<>();
 static final Map<String,Gate> gates=new ConcurrentHashMap<>();
 record Late(Fixture fixture,Staff operator,String orderNo,String paymentNo,String transactionId,String refundNo,long refundId,String notifyToken){}
 static class Gate{final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);}
 static void startChannel()throws Exception{
  System.arraycopy(UUID.randomUUID().toString().replace("-","").getBytes(StandardCharsets.UTF_8),0,API_KEY,0,32);var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);keys=gen.generateKeyPair();serial="OPTQA"+id();
  Path privateDir=Files.createTempDirectory("optqa-channel-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
  try{
   Path key=privateDir.resolve("key.pem"),cert=privateDir.resolve("cert.pem");
   Files.writeString(key,"-----BEGIN PRIVATE KEY-----\n"+Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(keys.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----\n");Files.setPosixFilePermissions(key,PosixFilePermissions.fromString("rw-------"));
   var proc=new ProcessBuilder("/usr/bin/openssl","req","-new","-x509","-key",key.toString(),"-out",cert.toString(),"-days","2","-subj","/CN=OPT-QA-loopback-only").redirectErrorStream(true).start();
   assertTrue(proc.waitFor(10,TimeUnit.SECONDS));assertEquals(0,proc.exitValue(),new String(proc.getInputStream().readAllBytes(),StandardCharsets.UTF_8));certPem=Files.readString(cert);
  }finally{try(var files=Files.list(privateDir)){for(Path p:files.toList())Files.delete(p);}Files.delete(privateDir);}
  channel=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);channelPool=Executors.newCachedThreadPool();channel.setExecutor(channelPool);channel.createContext("/",OptQaSystemRefundSupport::external);channel.start();
  event("CONTROLLED_CHANNEL_STARTED",Map.of("host",channelHost(),"signature","test-owned RSA X509 and AES-GCM; production parser/verifier active","privateKeyFile","deleted after cert creation","scope","loopback only; not WeChat evidence"));
 }
 static String channelHost(){return "http://127.0.0.1:"+channel.getAddress().getPort();}
 static void stopChannel()throws Exception{for(var g:gates.values())g.release.countDown();if(channel!=null)channel.stop(0);if(channelPool!=null)channelPool.shutdownNow();event("CONTROLLED_CHANNEL_STOPPED",Map.of("stopped",true));}
 static String sign(String timestamp,String nonce,String body)throws Exception{var s=Signature.getInstance("SHA256withRSA");s.initSign(keys.getPrivate());s.update((timestamp+"\n"+nonce+"\n"+body+"\n").getBytes(StandardCharsets.UTF_8));return Base64.getEncoder().encodeToString(s.sign());}
 static void external(HttpExchange e){
  try{
   String path=e.getRequestURI().getPath(),method=e.getRequestMethod(),raw=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);JsonNode body=raw.isBlank()?JSON.createObjectNode():JSON.readTree(raw);
   assertTrue(e.getRequestHeaders().getFirst("Authorization").startsWith("WECHATPAY2-SHA256-RSA2048"));
   if(path.equals("/v3/pay/transactions/jsapi")){event("CHANNEL_PREPAY",Map.of("method",method,"paymentNo",body.path("out_trade_no").asText(),"amount",body.path("amount")));respond(e,200,"{\"prepay_id\":\"OPTQA_PREPAY\"}");return;}
   String no=method.equals("POST")?body.path("out_refund_no").asText():path.substring(path.lastIndexOf('/')+1);Late l=refunds.get(no);assertNotNull(l,"Unknown external refund request "+no);
   if(method.equals("POST")){
    assertEquals(l.paymentNo,body.path("out_trade_no").asText());assertEquals(5000,body.path("amount").path("refund").asLong());assertEquals(5000,body.path("amount").path("total").asLong());posts.computeIfAbsent(no,x->new AtomicInteger()).incrementAndGet();
   }else{assertEquals("GET",method);queries.computeIfAbsent(no,x->new AtomicInteger()).incrementAndGet();}
   event("CHANNEL_REQUEST",Map.of("method",method,"refundNo",no,"paymentNo",l.paymentNo,"sqlCommittedClaim",refundRead(no)));
   Gate gate=gates.get(no);if(method.equals("POST")&&gate!=null){gate.entered.countDown();assertTrue(gate.release.await(15,TimeUnit.SECONDS),"gateway barrier timed out");}
   String status=method.equals("POST")?"PROCESSING":statuses.getOrDefault(no,"PROCESSING");respond(e,200,channelFact(l,status,false).toString());
  }catch(Throwable failure){try{event("CHANNEL_FIXTURE_FAILURE",Map.of("error",failure.toString()));respond(e,500,"{\"code\":\"QA_BOUNDARY_FAILURE\"}");}catch(Exception ignored){e.close();}}
 }
 static void respond(HttpExchange e,int code,String body)throws Exception{
  String ts=Long.toString(Instant.now().getEpochSecond()),nonce=UUID.randomUUID().toString();e.getResponseHeaders().set("Content-Type","application/json");e.getResponseHeaders().set("Wechatpay-Serial",serial);e.getResponseHeaders().set("Wechatpay-Timestamp",ts);e.getResponseHeaders().set("Wechatpay-Nonce",nonce);e.getResponseHeaders().set("Wechatpay-Signature",sign(ts,nonce,body));byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(code,bytes.length);try(var out=e.getResponseBody()){out.write(bytes);}
 }
 static com.fasterxml.jackson.databind.node.ObjectNode channelFact(Late l,String status,boolean notify){
  var n=JSON.createObjectNode().put("mchid","OPTLOCAL").put("out_trade_no",l.paymentNo).put("out_refund_no",l.refundNo).put("refund_id","OQWX"+l.refundId).put("transaction_id",l.transactionId).put(notify?"refund_status":"status",status);
  n.putObject("amount").put("refund",5000).put("total",5000).put("currency","CNY");if(status.equals("SUCCESS"))n.put("success_time",OffsetDateTime.now(ZoneOffset.ofHours(8)).withNano(0).toString());return n;
 }
 static JsonNode notifyHttp(String path,String eventType,JsonNode plain)throws Exception{
  String resourceNonce=UUID.randomUUID().toString().replace("-","").substring(0,12);String ad="OPT-QA-resource";var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(API_KEY,"AES"),new GCMParameterSpec(128,resourceNonce.getBytes(StandardCharsets.UTF_8)));cipher.updateAAD(ad.getBytes(StandardCharsets.UTF_8));
  var root=JSON.createObjectNode().put("id","oqevt"+id()).put("event_type",eventType);root.putObject("resource").put("algorithm","AEAD_AES_256_GCM").put("associated_data",ad).put("nonce",resourceNonce).put("ciphertext",Base64.getEncoder().encodeToString(cipher.doFinal(plain.toString().getBytes(StandardCharsets.UTF_8))));
  String raw=root.toString(),ts=Long.toString(Instant.now().getEpochSecond()),nonce=UUID.randomUUID().toString();
  var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20)).header("Content-Type","application/json").header("Wechatpay-Serial",serial).header("Wechatpay-Timestamp",ts).header("Wechatpay-Nonce",nonce).header("Wechatpay-Signature",sign(ts,nonce,raw)).POST(HttpRequest.BodyPublishers.ofString(raw)).build();
  var response=HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString());var parsed=JSON.readTree(response.body());event("SIGNED_NOTIFY_HTTP",Map.of("path",path,"event",eventType,"httpStatus",response.statusCode(),"response",parsed,"businessFact",plain));assertEquals(200,response.statusCode(),parsed.toString());assertEquals("SUCCESS",parsed.path("code").asText());return parsed;
 }
 static Late late(ConfigurableApplicationContext app,String label)throws Exception{
  var f=fixture(app,label);var j=fresh();String notify="optqanotify"+f.cashier().tenant();
  j.update("UPDATE merchant_pay_config SET api_v3_key_enc=?,notify_token=? WHERE merchant_id=?",app.getBean(SecretCipher.class).encrypt(API_KEY),notify,f.cashier().tenant());
  j.update("INSERT INTO wxpay_platform_cert(id,merchant_id,serial_no,cert_pem,effective_at,expire_at,status) VALUES(?,?,?,?,?,?,1)",id(),f.cashier().tenant(),serial,certPem,LocalDateTime.now().minusDays(1),LocalDateTime.now().plusDays(2));
  var operator=staff(f.cashier().tenant(),f.cashier().shop(),"system recovery and exception owner","table:operate","order:refund","exception:view","exception:handle");
  String key="late-"+UUID.randomUUID();var body=new LinkedHashMap<String,Object>();body.put("sessionNo",f.sessionNo());body.put("items",List.of(line(f.dishA(),f.skuA(),1)));body.put("usePoint",0);body.put("useStored",false);
  var quote=ok(http("POST","/mini/order/preview",f.memberToken(),body,key));body.put("quoteProof",quote.path("quote").path("proof").asText());String no=ok(http("POST","/mini/order/create",f.memberToken(),body,key)).path("orderNo").asText();
  String payment=ok(http("POST","/mini/order/"+no+"/prepay",f.memberToken(),Map.of(),null)).path("paymentNo").asText();assertFalse(payment.isBlank());
  ok(http("POST","/mini/order/"+no+"/cancel",f.memberToken(),Map.of(),null));assertEquals(4,number(order(no),"status"));
  String tx="OQTRAN"+id();var fact=JSON.createObjectNode().put("appid","wxoq"+f.cashier().tenant()).put("mchid","OPTLOCAL").put("out_trade_no",payment).put("transaction_id",tx).put("trade_state","SUCCESS");fact.putObject("amount").put("total",5000).put("currency","CNY");
  notifyHttp("/pay/notify/"+notify,"TRANSACTION.SUCCESS",fact);
  String expected="R"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((f.cashier().tenant()+":"+no+":LATE:"+payment).getBytes(StandardCharsets.UTF_8))).substring(0,20);
  var rows=j.queryForList("SELECT id,refund_no,actor_type,actor_id,refund_amount,status,execution_phase,request_snapshot FROM refund_order WHERE merchant_id=? AND order_no=?",f.cashier().tenant(),no);assertEquals(1,rows.size());var r=rows.get(0);assertEquals(expected,r.get("refund_no"));assertEquals("SYSTEM",r.get("actor_type"));assertNull(r.get("actor_id"));assertEquals(0,number(r,"status"));assertEquals(5000,number(r,"refund_amount"));
  var late=new Late(f,operator,no,payment,tx,expected,number(r,"id"),notify);refunds.put(expected,late);event("SYSTEM_PRODUCER_COMMITTED",Map.of("order",order(no),"payment",j.queryForMap("SELECT payment_no,order_no,amount,status,wx_transaction_id FROM payment_order WHERE payment_no=?",payment),"refund",r,"operator",operator.user()));return late;
 }
 static Map<String,Object> refundRead(String no){return fresh().queryForMap("SELECT id,refund_no,order_no,payment_no,actor_type,actor_id,refund_amount,wxpay_amount,status,execution_phase,plan_version,channel_status,channel_result_json,completion_result,point_recovery_state FROM refund_order WHERE refund_no=?",no);}
 static Map<String,Object> assets(Late l){return Map.of("session",fresh().queryForList("SELECT status,total_amount FROM dining_session WHERE id=?",l.fixture.session()),"stored",fresh().queryForList("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE member_id=?",l.fixture.member()),"storedFlows",fresh().queryForList("SELECT biz_no,biz_type,amount FROM stored_flow WHERE merchant_id=?",l.fixture.cashier().tenant()),"pointFlows",fresh().queryForList("SELECT biz_no,biz_type,amount FROM point_flow WHERE merchant_id=?",l.fixture.cashier().tenant()),"orderPayments",fresh().queryForList("SELECT pay_channel,amount,refunded_amount,status FROM order_payment WHERE order_id=?",number(order(l.orderNo),"id")));}
 static void completed(Late l)throws Exception{var r=refundRead(l.refundNo);assertEquals(1,number(r,"status"));assertEquals("COMPLETED",r.get("execution_phase"));assertEquals("SYSTEM",r.get("actor_type"));assertNull(r.get("actor_id"));assertEquals("SUCCESS",r.get("channel_status"));assertNotNull(r.get("completion_result"));assertEquals(4,number(order(l.orderNo),"status"));assertEquals(1,fresh().queryForObject("SELECT COUNT(*) FROM refund_order WHERE merchant_id=? AND order_no=?",Long.class,l.fixture.cashier().tenant(),l.orderNo));event("SYSTEM_COMPLETION_SQL",Map.of("refund",r,"assets",assets(l),"postCount",posts.getOrDefault(l.refundNo,new AtomicInteger()).get(),"queryCount",queries.getOrDefault(l.refundNo,new AtomicInteger()).get()));}
 static String systemPath(Late l){return "/admin/refund/system/"+l.refundNo;}
}
