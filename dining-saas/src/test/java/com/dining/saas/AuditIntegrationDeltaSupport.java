package com.dining.saas;
import com.dining.saas.module.stored.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.*;import java.net.http.*;import java.time.*;import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
class AuditIntegrationDeltaSupport {
 static JsonNode keyed(String path,String jwt,String key,Object body)throws Exception{
  var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(25)).header("Content-Type","application/json").header("Authorization","Bearer "+jwt).header("Idempotency-Key",key).POST(HttpRequest.BodyPublishers.ofString(J.writeValueAsString(body))).build();var response=HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString());var data=J.readTree(response.body());ev("DELTA_KEYED_HTTP",Map.of("path",path,"key",key,"request",body,"status",response.statusCode(),"response",data));return data;
 }
 static String recharge(long amount,long plan)throws Exception{member();var j=fresh();j.update("INSERT INTO stored_recharge_plan(id,merchant_id,name,recharge_amount,gift_amount,status) VALUES(?,?,'delta own recharge',?,0,1)",plan,T,amount);String key=UUID.randomUUID().toString();var r=app.getBean(RechargePreparationService.class).submit(new RechargePreparationService.Request(2,key,plan),key);app.getBean(PayConfirmTxService.class).confirmPaidInTx(app.getBean(PaymentOrderMapper.class).findByOrderNo(r.rechargeNo()),"IQ-TX-"+r.paymentNo());return r.rechargeNo();}
 static String stored(long amount,String key)throws Exception{admin();var r=keyed("/admin/member/"+M+"/stored-refund",AuditIntegrationR2Support.adminToken(),key,Map.of("refundAmount",amount,"reason","independent final delta"));assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data").path("refundNo").asText();}
 static HttpResponse<String> notifyAt(String no,long amount,String at)throws Exception{
  ObjectNode p=CHANNEL.get(no).deepCopy();p.remove("status");p.put("refund_status","SUCCESS").put("success_time",at);p.withObject("amount").put("refund",amount).remove("currency");String encrypted=WxPayV3Crypto.encryptAesGcm(API,"refund",NONCE,p.toString());ObjectNode root=J.createObjectNode().put("id","IQ-DELTA-"+UUID.randomUUID()).put("event_type","REFUND.SUCCESS").put("resource_type","encrypt-resource");root.putObject("resource").put("algorithm","AEAD_AES_256_GCM").put("ciphertext",encrypted).put("associated_data","refund").put("nonce",NONCE);String raw=root.toString();var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/pay/refund-notify/"+TOKEN)).timeout(Duration.ofSeconds(20)).header("Content-Type","application/json");headers(raw).forEach(req::header);var response=HttpClient.newHttpClient().send(req.POST(HttpRequest.BodyPublishers.ofString(raw)).build(),HttpResponse.BodyHandlers.ofString());ev("DELTA_SIGNED_NOTIFY_AT",Map.of("plainSyntheticPayload",p,"status",response.statusCode(),"body",response.body()));return response;
 }
}
