package com.dining.saas;
import com.dining.saas.module.order.service.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import java.security.*;
import java.util.*;
import static com.dining.saas.AuditIntegrationFinanceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class AuditIntegrationMoneyRewardTest {
 static OrderService.CreateRequest req(long points,boolean stored){return new OrderService.CreateRequest(S,TB,SE,M,List.of(new OrderService.Line(D,1)),points,stored,null);}
 static void checkMoney(Order o,long point,long wx,long principal,long gift){assertEquals(point,o.getPointAmount());assertEquals(wx,o.getWxpayAmount());assertEquals(principal,o.getStoredPrincipalAmount());assertEquals(gift,o.getStoredGiftAmount());assertEquals(o.getPayAmount(),point+wx+principal+gift);}
 @Test void independentRoundingDebtsRewardsAndLegacyWaiver()throws Exception{
  var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();var channel=channel();var p=AuditIntegrationAccessTest.config(true);p.put("dining.pay.wxpay-host","http://127.0.0.1:"+channel.getAddress().getPort());
  try(var ctx=new SpringApplicationBuilder(DiningSaasApplication.class).profiles("prod").initializers(c->c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-money-reward",p))).run()){
   app=ctx;port=((ServletWebServerApplicationContext)ctx).getWebServer().getPort();seed();member();var j=fresh();var orders=ctx.getBean(OrderService.class);var pays=ctx.getBean(PaymentService.class);var confirm=ctx.getBean(PayConfirmTxService.class);var mapper=ctx.getBean(PaymentOrderMapper.class);var refunds=ctx.getBean(RefundService.class);var points=ctx.getBean(PointService.class);
   j.update("INSERT INTO point_rule_config(id,merchant_id,base_type,point_per_yuan,max_deduct_percent,point_value,status) VALUES(?,?,1,10,20,3,1)",T+20,T);
   j.update("INSERT INTO point_account(id,merchant_id,member_id,balance,status) VALUES(?,?,?,100,1)",T+21,T,M);
   j.update("UPDATE dish SET price=103,vip_price=103 WHERE id=?",D);
   var preview=orders.preview(req(100,false));assertEquals(6,preview.pointUsed());assertEquals(18,preview.pointAmount());assertEquals(85,preview.wxpayAmount());
   Order rounding=orders.create(req(100,false));checkMoney(rounding,18,85,0,0);
   assertEquals(-6L,j.queryForObject("SELECT SUM(amount) FROM point_flow WHERE merchant_id=? AND biz_no=? AND biz_type=2",Long.class,T,rounding.getOrderNo()));
   assertEquals(103L,j.queryForObject("SELECT SUM(amount) FROM order_payment WHERE merchant_id=? AND order_id=?",Long.class,T,rounding.getId()));
   ev("MONEY_103_SQL",j.queryForList("SELECT pay_channel,amount,refunded_amount FROM order_payment WHERE merchant_id=? AND order_id=? ORDER BY pay_channel",T,rounding.getId()));
   orders.cancelByMember(rounding.getOrderNo(),M);assertEquals(100L,j.queryForObject("SELECT balance FROM point_account WHERE merchant_id=?",Long.class,T));assertEquals(0L,j.queryForObject("SELECT SUM(amount) FROM point_flow WHERE merchant_id=? AND member_id=?",Long.class,T,M));
   for(boolean debtPrincipal:List.of(true,false)){
    j.update("UPDATE stored_account SET balance=?,gift_balance=? WHERE id=?",debtPrincipal?-50:50,debtPrincipal?50:-50,AC);
    Order o=orders.create(req(0,true));checkMoney(o,0,53,debtPrincipal?0:50,debtPrincipal?50:0);
    var pre=pays.prepay(o.getOrderNo());confirm.confirmPaidInTx(mapper.findByOrderNo(o.getOrderNo()),"IQ-TX-"+pre.paymentNo());
    assertEquals(debtPrincipal?-50L:0L,j.queryForObject("SELECT balance FROM stored_account WHERE id=?",Long.class,AC));assertEquals(debtPrincipal?0L:-50L,j.queryForObject("SELECT gift_balance FROM stored_account WHERE id=?",Long.class,AC));
    ev("DEBT_INDEPENDENT_TRACK_SQL",Map.of("debtPrincipal",debtPrincipal,"order",o.getOrderNo(),"account",j.queryForMap("SELECT balance,gift_balance,frozen_principal,frozen_gift FROM stored_account WHERE id=?",AC),"payments",j.queryForList("SELECT pay_channel,amount FROM order_payment WHERE merchant_id=? AND order_id=? ORDER BY pay_channel",T,o.getId())));
   }
   j.update("UPDATE stored_account SET balance=0,gift_balance=0 WHERE id=?",AC);j.update("UPDATE point_account SET balance=0 WHERE merchant_id=?",T);j.update("UPDATE dish SET price=1000,vip_price=1000 WHERE id=?",D);
   Order reward=orders.create(req(0,false));var pp=pays.prepay(reward.getOrderNo());confirm.confirmPaidInTx(mapper.findByOrderNo(reward.getOrderNo()),"IQ-TX-"+pp.paymentNo());
   assertEquals(100L,points.earnedOf(reward.getOrderNo()));String snapshot=j.queryForObject("SELECT reward_snapshot_json FROM `order` WHERE id=?",String.class,reward.getId());
   points.useForOrder(M,"IQ-SPENT-97-"+T,97);assertEquals(3,points.balance(M));admin();var first=refunds.apply(new RefundService.RefundRequest(reward.getOrderNo(),null,"short recovery",100L),"IQ-REWARD-1");assertEquals(200,AuditIntegrationFinanceTest.notify(first.refundNo(),"SUCCESS",100,null).statusCode());
   assertEquals(10L,j.queryForObject("SELECT point_earn_due FROM refund_order WHERE refund_no=?",Long.class,first.refundNo()));assertEquals(3L,j.queryForObject("SELECT point_earn_back FROM refund_order WHERE refund_no=?",Long.class,first.refundNo()));
   member();points.refundToMember(M,"IQ-TEST-TOPUP-"+T,100);j.update("UPDATE point_rule_config SET point_per_yuan=1,base_type=2 WHERE merchant_id=?",T);
   confirm.confirmPaidInTx(mapper.findByOrderNo(reward.getOrderNo()),"IQ-TX-"+pp.paymentNo());assertEquals(snapshot,j.queryForObject("SELECT reward_snapshot_json FROM `order` WHERE id=?",String.class,reward.getId()));assertEquals(100,points.balance(M));
   admin();var second=refunds.apply(new RefundService.RefundRequest(reward.getOrderNo(),null,"new due only",100L),"IQ-REWARD-2");assertEquals(200,AuditIntegrationFinanceTest.notify(second.refundNo(),"SUCCESS",100,null).statusCode());assertEquals(10L,j.queryForObject("SELECT point_earn_due FROM refund_order WHERE refund_no=?",Long.class,second.refundNo()));assertEquals(10L,j.queryForObject("SELECT point_earn_back FROM refund_order WHERE refund_no=?",Long.class,second.refundNo()));assertEquals(90L,j.queryForObject("SELECT balance FROM point_account WHERE merchant_id=?",Long.class,T));
   ev("REWARD_SHORTFALL_NO_CATCHUP_SQL",j.queryForList("SELECT refund_no,point_earn_due,point_earn_back,point_recovery_state,point_recovery_json FROM refund_order WHERE merchant_id=? ORDER BY id",T));
   // An explicitly marked legacy mixed-payment fixture has original earn flow but no original rule snapshot.
   member();j.update("UPDATE stored_account SET balance=500,gift_balance=0 WHERE id=?",AC);Order legacy=orders.create(req(0,true));var lp=pays.prepay(legacy.getOrderNo());confirm.confirmPaidInTx(mapper.findByOrderNo(legacy.getOrderNo()),"IQ-TX-"+lp.paymentNo());
   j.update("UPDATE `order` SET reward_snapshot_json=NULL WHERE id=?",legacy.getId());ev("LEGACY_FIXTURE_DOWNGRADE",Map.of("order",legacy.getOrderNo(),"purpose","test missing historical original reward rule; no production history inferred"));
   admin();var waived=refunds.apply(new RefundService.RefundRequest(legacy.getOrderNo(),null,"legacy waiver",199L),"IQ-LEGACY-1");assertEquals(200,AuditIntegrationFinanceTest.notify(waived.refundNo(),"SUCCESS",100,null).statusCode());
   assertEquals(100L,j.queryForObject("SELECT wxpay_amount FROM refund_order WHERE refund_no=?",Long.class,waived.refundNo()));ev("LEGACY_UNPROVABLE_PRECONDITION",Map.of("originalEarned",10,"paidExternal",500,"paidTotal",1000,"refundedExternal",100,"refundedTotal",199,"externalCandidateDue",2,"totalCandidateDue",1));
   var w=j.queryForMap("SELECT point_earn_due,point_earn_back,point_recovery_state,point_recovery_json FROM refund_order WHERE refund_no=?",waived.refundNo());ev("LEGACY_WAIVER_SQL",w);assertNull(w.get("point_earn_due"));assertEquals("WAIVED_LEGACY",w.get("point_recovery_state"));assertEquals(0L,((Number)w.get("point_earn_back")).longValue());assertTrue(w.get("point_recovery_json").toString().contains("D-AUDIT-LEGACY-REWARD-20261129-01"));
   AuditIntegrationAccessTest.save("money-reward-result",Map.of("result","PASS_SUBSET","tenant",T,"checks",List.of("103/3/20 => 6 points+18 fen+85 external","cancel restores 6","both debt directions preserve debt while spending positive track","100 earned /1000 basis =>10 due,3 recovered then only new10","changed rules and duplicate confirmation preserve snapshot","mixed legacy waiver SQL NULL due and decision evidence"),"remaining",List.of("reward snapshot DB-failure injection","old completed success no asset/time replay","partial refund final rounding tail","invalid historical negative ledger")));
  }finally{UserContext.clear();TenantContext.clear();channel.stop(0);ev("MONEY_STOP",Map.of("fixturesRetained",true));}
 }
}
