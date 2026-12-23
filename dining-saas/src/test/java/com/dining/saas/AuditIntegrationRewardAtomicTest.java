package com.dining.saas;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import java.security.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
class AuditIntegrationRewardAtomicTest {
 @Test void positiveHundredAwardRollsBackOnLateSnapshotWriteFailure()throws Exception{
  var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var channel=channel();var p=AuditIntegrationAccessTest.config(true);p.put("dining.pay.wxpay-host","http://127.0.0.1:"+channel.getAddress().getPort());
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-reward-atomic",p))).run()){
   app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();member();var j=fresh();j.update("INSERT INTO point_rule_config(id,merchant_id,base_type,point_per_yuan,max_deduct_percent,point_value,status) VALUES(?,?,1,10,20,3,1)",T+20,T);j.update("INSERT INTO point_account(id,merchant_id,member_id,balance,status) VALUES(?,?,?,100,1)",T+21,T,M);j.update("UPDATE dish SET price=1000,vip_price=1000 WHERE id=?",D);
   var o=ctx.getBean(OrderService.class).create(new OrderService.CreateRequest(S,TB,SE,M,List.of(new OrderService.Line(D,1)),0,false,null));var pay=ctx.getBean(PaymentService.class).prepay(o.getOrderNo());var confirm=ctx.getBean(PayConfirmTxService.class);var pm=ctx.getBean(PaymentOrderMapper.class);var before=AuditIntegrationExtraFinanceTest.paidState(o.getOrderNo());
   j.execute("ALTER TABLE `order` ADD CONSTRAINT iq_positive_reward_snapshot CHECK (NOT (id="+o.getId()+" AND reward_snapshot_json IS NOT NULL))");
   try{var error=assertThrows(RuntimeException.class,()->confirm.confirmPaidInTx(pm.findByOrderNo(o.getOrderNo()),"IQ-TX-"+pay.paymentNo()));assertTrue(error.toString().contains("iq_positive_reward_snapshot"));assertEquals(before,AuditIntegrationExtraFinanceTest.paidState(o.getOrderNo()));assertEquals(0,j.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND idempotent_key=?",Integer.class,T,"POINT:EARN:"+o.getOrderNo()));ev("POSITIVE_100_AWARD_ROLLBACK_SQL",Map.of("state",AuditIntegrationExtraFinanceTest.paidState(o.getOrderNo()),"constraint","iq_positive_reward_snapshot","expectedEarned",100,"failure",error.getClass().getName()));}finally{j.execute("ALTER TABLE `order` DROP CHECK iq_positive_reward_snapshot");ev("POSITIVE_REWARD_FAULT_RESTORED",Map.of("remaining",j.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND constraint_name='iq_positive_reward_snapshot'",Integer.class)));}
   confirm.confirmPaidInTx(pm.findByOrderNo(o.getOrderNo()),"IQ-TX-"+pay.paymentNo());assertEquals(200L,j.queryForObject("SELECT balance FROM point_account WHERE merchant_id=?",Long.class,T));assertEquals(100L,j.queryForObject("SELECT amount FROM point_flow WHERE merchant_id=? AND idempotent_key=?",Long.class,T,"POINT:EARN:"+o.getOrderNo()));String snapshot=j.queryForObject("SELECT reward_snapshot_json FROM `order` WHERE id=?",String.class,o.getId());assertEquals(100,J.readTree(snapshot).path("awardedPoints").asLong());var success=AuditIntegrationExtraFinanceTest.paidState(o.getOrderNo());confirm.confirmPaidInTx(pm.findByOrderNo(o.getOrderNo()),"IQ-TX-"+pay.paymentNo());assertEquals(success,AuditIntegrationExtraFinanceTest.paidState(o.getOrderNo()));ev("POSITIVE_100_AWARD_RETRY_ONCE_SQL",success);
   AuditIntegrationAccessTest.save("positive-reward-atomic-result",Map.of("result","PASS","tenant",T,"order",o.getOrderNo(),"originalBase",1000,"earnedPoints",100,"checks",List.of("late actual snapshot CHECK failure after point award logs","payment/order/channels/point balance/point flow/session all roll back","constraint removed and fresh schema query0","same payment retry credits100 exactly once and duplicate unchanged")));
  }finally{TenantContext.clear();UserContext.clear();channel.stop(0);ev("POSITIVE_REWARD_STOP",Map.of("retained",true));}
 }
}
