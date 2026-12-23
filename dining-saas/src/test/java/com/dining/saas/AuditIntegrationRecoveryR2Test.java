package com.dining.saas;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.stored.service.*;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import java.security.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
import static com.dining.saas.AuditIntegrationR2Support.*;
class AuditIntegrationRecoveryR2Test {
 static void assertPFail(int before){var j=fresh();assertEquals(before+1,j.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2",Integer.class,T));}
 static int fails(){return fresh().queryForObject("SELECT COUNT(*) FROM wxpay_notify_log WHERE merchant_id=? AND process_status=2",Integer.class,T);}
 @Test void unknownSameNumberAutomaticRecoveryBindingAndLateRollback()throws Exception{
  var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var gateway=server();var p=AuditIntegrationAccessTest.config(true);p.put("dining.pay.wxpay-host","http://127.0.0.1:"+gateway.getAddress().getPort());
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-r2-recovery",p))).run()){
   app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();var j=fresh();var o=paid(1000);applyAction=()->{throw new IllegalStateException("controlled response lost after channel received original number");};var accepted=pending(o.getOrderNo(),"R2-UNKNOWN");applyAction=null;String no=accepted.refundNo();assertEquals(0,accepted.status());assertEquals(1,APPLY.get());var before=funds(no,o.getOrderNo());var intent=j.queryForMap("SELECT id,refund_no,payment_no,refund_amount,wxpay_amount,created_at FROM refund_order WHERE refund_no=?",no);var svc=ctx.getBean(RefundService.class);
   for(String mode:List.of("SERVER_ERROR","WRONG_404")){MODES.put(no,mode);admin();int q=QUERY.get(),a=APPLY.get();svc.retryStuck(LocalDateTime.now().plusMinutes(1));assertEquals(q+1,QUERY.get());assertEquals(a,APPLY.get());assertEquals(before,funds(no,o.getOrderNo()));ev("R2_AUTOMATIC_UNTRUSTED_ABSENCE_NO_RESEND",Map.of("mode",mode,"funds",funds(no,o.getOrderNo())));}
   MODES.put(no,"NOT_FOUND");admin();int q=QUERY.get(),a=APPLY.get();svc.retryStuck(LocalDateTime.now().plusMinutes(1));assertEquals(q+1,QUERY.get());assertEquals(a+1,APPLY.get());assertEquals(intent,j.queryForMap("SELECT id,refund_no,payment_no,refund_amount,wxpay_amount,created_at FROM refund_order WHERE refund_no=?",no));assertEquals(0,j.queryForObject("SELECT status FROM refund_order WHERE refund_no=?",Integer.class,no));ev("R2_AUTOMATIC_EXACT_SIGNED404_ORIGINAL_APPLY",Map.of("intent",intent,"apply",APPLY.get(),"query",QUERY.get(),"funds",funds(no,o.getOrderNo())));
   var pendingState=funds(no,o.getOrderNo());var original=CHANNEL.get(no).deepCopy();CHANNEL.put(no,original.deepCopy().put("mchid","OTHER-MCH"));int f=fails();var mismatch=AuditIntegrationFinanceTest.notify(no,"SUCCESS",100,null);CHANNEL.put(no,original);assertEquals(403,mismatch.statusCode());assertPFail(f);assertEquals(pendingState,funds(no,o.getOrderNo()));ev("R2_ORIGINAL_MERCHANT_MISMATCH_NO_FINANCE",Map.of("status",mismatch.statusCode(),"pFail",fails(),"funds",funds(no,o.getOrderNo())));
   j.execute("ALTER TABLE point_flow ADD CONSTRAINT iq_r2_late_rollback CHECK (NOT (merchant_id="+T+" AND idempotent_key='POINT:EARN_BACK:"+no+"'))");
   try{f=fails();var fault=AuditIntegrationFinanceTest.notify(no,"SUCCESS",100,null);assertEquals(500,fault.statusCode());assertPFail(f);assertEquals(pendingState,funds(no,o.getOrderNo()));ev("R2_ACTUAL_LATE_POINT_FAILURE_ATOMIC_ROLLBACK",pendingState);}finally{j.execute("ALTER TABLE point_flow DROP CHECK iq_r2_late_rollback");assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_name='iq_r2_late_rollback'",Integer.class));}
   assertEquals(200,AuditIntegrationFinanceTest.notify(no,"SUCCESS",100,null).statusCode());var done=funds(no,o.getOrderNo());assertEquals(200,AuditIntegrationFinanceTest.notify(no,"SUCCESS",100,null).statusCode());assertEquals(done,funds(no,o.getOrderNo()));
   // Real preparation and confirmation create independently identifiable FIFO segments.
   j.update("UPDATE stored_account SET balance=0,gift_balance=0 WHERE id=?",AC);member();var prep=ctx.getBean(RechargePreparationService.class);var pm=ctx.getBean(PaymentOrderMapper.class);var confirm=ctx.getBean(PayConfirmTxService.class);var payments=new ArrayList<String>();
   for(int i=1;i<=2;i++){long plan=T+30+i;j.update("INSERT INTO stored_recharge_plan(id,merchant_id,name,recharge_amount,gift_amount,status) VALUES(?,?,'QA R2 FIFO',?,0,1)",plan,T,i*100);String key=UUID.randomUUID().toString();var r=prep.submit(new RechargePreparationService.Request(2,key,plan),key);confirm.confirmPaidInTx(pm.findByOrderNo(r.rechargeNo()),"IQ-TX-"+r.paymentNo());payments.add(r.paymentNo());}
   admin();String key=UUID.randomUUID().toString();var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/admin/member/"+M+"/stored-refund")).header("Content-Type","application/json").header("Authorization","Bearer "+adminToken()).header("Idempotency-Key",key).POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"refundAmount\":300,\"reason\":\"R2 binding\"}")).build();var response=java.net.http.HttpClient.newHttpClient().send(request,java.net.http.HttpResponse.BodyHandlers.ofString());var result=J.readTree(response.body());assertEquals(0,result.path("code").asInt(),result.toString());String sn=result.path("data").path("refundNo").asText();ev("R2_STORED_APPLY_HTTP",result);var segmentBefore=AuditIntegrationExtraFinanceTest.segmentState(sn);
   f=fails();var wrongSegment=AuditIntegrationFinanceTest.notify(sn+"-1","SUCCESS",100,payments.get(1));assertEquals(500,wrongSegment.statusCode());assertPFail(f);assertEquals(segmentBefore,AuditIntegrationExtraFinanceTest.segmentState(sn));ev("R2_SEGMENT_ORIGINAL_PAYMENT_MISMATCH",Map.of("httpStatus",wrongSegment.statusCode(),"pFail",fails(),"unchanged",segmentBefore));
   assertEquals(200,AuditIntegrationFinanceTest.notify(sn+"-1","SUCCESS",100,null).statusCode());assertEquals(200,AuditIntegrationFinanceTest.notify(sn+"-2","CLOSED",200,null).statusCode());assertEquals(200L,j.queryForObject("SELECT balance FROM stored_account WHERE id=?",Long.class,AC));ev("R2_SEGMENT_VALID_CONTROL",AuditIntegrationExtraFinanceTest.segmentState(sn));
   AuditIntegrationAccessTest.save("r2-recovery-result",Map.of("result","PASS","tenant",T,"order",o.getOrderNo(),"refund",no,"storedRefund",sn,"checks",List.of("actual unknown send retains original intent","signed500 samecode and404 wrongcode no automatic APPLY","signed404 exactcode automatic same-number APPLY","actual signed merchant403 and segment500 P_FAIL no finance","late mapper constraint actual rollback restored then same-number success duplicate unchanged","stored valid controls only unsuccessful200 restored")));
  }finally{applyAction=null;UserContext.clear();TenantContext.clear();gateway.stop(0);ev("R2_RECOVERY_STOP",Map.of("retained",true));}
 }
}
