package com.dining.saas.module.exception.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.entity.PaymentOrder;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.dining.saas.module.exception.service.ExceptionStore.*;

/** Trusted persisted source adapters. Never interpret callback rawBody or an unverified business number. */
@Service
public class ExceptionSourceService {
    private final ExceptionStore s;
    public ExceptionSourceService(ExceptionStore s){this.s=s;}
    public record Fact(String sourceType,long sourceId,String sourceVersion,long merchantId,Long shopId,String businessNo,
                       Object occurredAt,String observedStatus,String currentBusinessStatus,String exceptionCode,
                       Map<String,Object> knownFacts,List<String> unknownFacts,String canonicalKey,boolean exceptional,boolean resolved,
                       Map<String,Object> evidence,Long originalActorId,String originalActorType) {}
    static final String REFUND_VERSION="SHA2(CONCAT_WS('|',r.status,r.execution_phase,r.plan_version,COALESCE(r.channel_status,''),COALESCE(r.confirmed_cash_amount,''),COALESCE(r.confirmed_at,''),COALESCE(r.completion_result,''),COALESCE(r.point_recovery_state,''),COALESCE(r.point_earn_due,''),COALESCE(r.point_earn_back,''),COALESCE(r.point_back,''),COALESCE(r.growth_back,''),COALESCE(r.fail_reason,''),COALESCE(r.actor_type,''),COALESCE(r.actor_id,''),COALESCE(r.request_snapshot,''),COALESCE(r.payment_no,'')),256)";
    static final String NOTIFY_VERSION="SHA2(CONCAT_WS('|',r.process_status,r.decrypt_status,COALESCE(r.biz_order_no,''),COALESCE(r.payment_no,''),COALESCE(r.wx_transaction_id,''),COALESCE(r.verified_amount,''),COALESCE(r.exception_code,'')),256)";
    static final String ADJUST_VERSION="CONCAT(r.revision,':',r.version,':',r.status)";
    public Fact read(long merchant,String type,long id,boolean lock){
        if(merchant<=0||id<=0)throw new BizException(1000,"来源参数不合法");
        return switch(type){case "REFUND_PLAN"->refund(merchant,id,lock);case "WX_NOTIFY"->notify(merchant,id,lock);case "ASSET_ADJUSTMENT"->adjustment(merchant,id,lock);default->throw new BizException(1000,"未知来源类型");};
    }
    private Map<String,Object> order(long merchant,String no,boolean lock){
        var before=s.one("SELECT id,merchant_id,shop_id,table_id,session_id,member_id,order_no,status,pay_amount,wxpay_amount,cash_amount,paid_at FROM `order` WHERE merchant_id=? AND order_no=?",merchant,no);
        if(lock&&before.get("session_id")!=null)s.one("SELECT id FROM dining_session WHERE merchant_id=? AND shop_id=? AND id=? FOR UPDATE",merchant,before.get("shop_id"),before.get("session_id"));
        var row=lock?s.one("SELECT id,merchant_id,shop_id,table_id,session_id,member_id,order_no,status,pay_amount,wxpay_amount,cash_amount,paid_at FROM `order` WHERE merchant_id=? AND order_no=? FOR UPDATE",merchant,no):before;
        if(!Objects.equals(row.get("session_id"),before.get("session_id"))||!Objects.equals(row.get("shop_id"),before.get("shop_id")))throw new BizException(3014,"原订单归属已变化，请重读");
        s.one("SELECT id FROM shop WHERE merchant_id=? AND id=?",merchant,row.get("shop_id"));
        if(row.get("session_id")!=null)s.one("SELECT id FROM dining_session WHERE merchant_id=? AND shop_id=? AND id=?",merchant,row.get("shop_id"),row.get("session_id"));return row;
    }
    private Fact refund(long merchant,long id,boolean lock){
        Map<String,Object> initial=s.one("SELECT order_no FROM refund_order WHERE merchant_id=? AND id=?",merchant,id);
        Map<String,Object> o;try{o=order(merchant,str(initial,"order_no"),lock);}catch(BizException missing){
            if(missing.getCode()==3014)throw missing;
            var r=s.one("SELECT r.*,"+REFUND_VERSION+" source_fact_version FROM refund_order r WHERE r.merchant_id=? AND r.id=?"+(lock?" FOR UPDATE":""),merchant,id);
            return new Fact("REFUND_PLAN",id,str(r,"source_fact_version"),merchant,null,null,time(r.get("created_at")),"REFUND_"+n(r,"status"),Objects.toString(r.get("execution_phase"),"UNKNOWN"),"REFUND_BINDING_MISSING",Map.of("refundNo",str(r,"refund_no")),List.of("ORIGINAL_ORDER_BINDING_MISSING"),str(r,"refund_no"),true,false,Map.of("sourceId",Long.toString(id),"sourceVersion",str(r,"source_fact_version"),"verified",false),null,null);
        }
        var r=s.one("SELECT r.*,"+REFUND_VERSION+" source_fact_version FROM refund_order r WHERE r.merchant_id=? AND r.id=?"+(lock?" FOR UPDATE":""),merchant,id);
        if(!Objects.equals(r.get("order_no"),o.get("order_no")))throw new BizException(3014,"退款来源已变化");
        String no=str(r,"refund_no"),phase=str(r,"execution_phase");List<String> unknown=new ArrayList<>();var facts=new LinkedHashMap<String,Object>();
        facts.put("refundNo",no);facts.put("orderNo",str(r,"order_no"));facts.put("planVersion",n(r,"plan_version"));facts.put("refundAmount",n(r,"refund_amount"));facts.put("cashAmount",n(r,"cash_amount"));facts.put("wxpayAmount",n(r,"wxpay_amount"));facts.put("channelStatus",r.get("channel_status"));facts.put("pointRecoveryState",r.get("point_recovery_state"));facts.put("originalActorId",r.get("actor_id")==null?null:r.get("actor_id").toString());
        var payments=s.db.queryForList("SELECT merchant_id,payment_no,order_no,wx_transaction_id,amount,mch_id,status FROM payment_order WHERE merchant_id=? AND payment_no=?",merchant,r.get("payment_no"));
        boolean systemLate=systemLatePayment(r,o,payments);
        boolean systemCandidate="SYSTEM".equals(str(r,"actor_type"))||r.get("actor_id")==null&&(str(r,"actor_type")==null||str(r,"actor_type").isBlank());
        String origin=systemLate?"SYSTEM_LATE_PAYMENT":systemCandidate?"LEGACY_UNVERIFIED":"STAFF";
        facts.put("origin",origin);facts.put("originLabel",systemLate?"迟到支付自动补偿":systemCandidate?"历史来源待核实":"员工退款");
        if(systemCandidate&&!systemLate)unknown.add("SYSTEM_SOURCE_UNVERIFIED");
        var snapshot=systemCandidate?s.json.nullNode():s.tree(r.get("request_snapshot"));Long tableId=systemLate?nullableId(o,"table_id"):snapshot.path("tableId").canConvertToLong()?snapshot.path("tableId").longValue():null;
        if(tableId!=null&&(tableId<=0||!Objects.equals(tableId,nullableId(o,"table_id"))||s.db.queryForObject("SELECT COUNT(*) FROM dining_table WHERE merchant_id=? AND shop_id=? AND id=?",Long.class,merchant,n(o,"shop_id"),tableId)!=1))tableId=null;
        facts.put("tableId",tableId==null?null:tableId.toString());
        if(n(r,"cash_amount")>0&&(r.get("confirmed_at")==null||r.get("confirmed_by")==null||n(r,"confirmed_cash_amount")!=n(r,"cash_amount")))unknown.add("CASH_HANDOVER_NOT_CONFIRMED");
        if(n(r,"wxpay_amount")>0){
            var p=payments;
            if(p.size()!=1||!Objects.equals(p.get(0).get("order_no"),r.get("order_no"))||p.get(0).get("wx_transaction_id")==null)unknown.add("PAYMENT_BINDING_MISSING");
            if(!"SUCCESS".equals(r.get("channel_status"))||r.get("channel_confirmed_at")==null||r.get("channel_result_json")==null)unknown.add("CHANNEL_SUCCESS_UNCONFIRMED");
            else {var e=s.tree(r.get("channel_result_json"));if(!Set.of("QUERY","NOTIFY").contains(e.path("source").asText())||!no.equals(e.path("outRefundNo").asText())||!Objects.equals(r.get("payment_no"),e.path("paymentNo").asText())||e.path("refundAmount").asLong(-1)!=n(r,"wxpay_amount")||!"SUCCESS".equals(e.path("channelStatus").asText())||p.size()!=1||!Objects.equals(p.get(0).get("wx_transaction_id"),e.path("transactionId").asText())||!Objects.equals(p.get(0).get("mch_id"),e.path("mchId").asText())||e.path("totalAmount").asLong(-1)!=n(p.get(0),"amount"))unknown.add("CHANNEL_EVIDENCE_MISSING");}
        }
        boolean complete=n(r,"status")==1&&"COMPLETED".equals(phase)&&r.get("refunded_at")!=null&&r.get("completion_result")!=null;
        if(complete){var result=s.tree(r.get("completion_result"));if(!no.equals(result.path("refundNo").asText())||result.path("status").asInt()!=1||result.path("refundAmount").asLong(-1)!=n(r,"refund_amount"))unknown.add("COMPLETION_RECEIPT_MISMATCH");
            for(var field:Map.of("wxpayAmount","wxpay_amount","cashAmount","cash_amount","storedPrincipalAmount","stored_principal_amount","storedGiftAmount","stored_gift_amount","pointAmount","point_amount").entrySet())if(result.path(field.getKey()).asLong(-1)!=n(r,field.getValue()))unknown.add("COMPLETION_CHANNEL_MISMATCH");
            long sum=n(r,"wxpay_amount")+n(r,"cash_amount")+n(r,"stored_principal_amount")+n(r,"stored_gift_amount")+n(r,"point_amount");if(sum!=n(r,"refund_amount"))unknown.add("REFUND_ALLOCATION_MISMATCH");
            Map<Integer,String> channels=Map.of(1,"wxpay_amount",2,"stored_principal_amount",3,"stored_gift_amount",4,"point_amount",5,"cash_amount");
            for(var channel:channels.entrySet())if(!systemLate&&n(r,channel.getValue())>0){Long paid=s.db.queryForObject("SELECT COALESCE(SUM(refunded_amount),0) FROM order_payment WHERE merchant_id=? AND order_id=? AND pay_channel=?",Long.class,merchant,o.get("id"),channel.getKey());Long refunded=s.db.queryForObject("SELECT COALESCE(SUM("+channel.getValue()+"),0) FROM refund_order WHERE merchant_id=? AND order_no=? AND status=1",Long.class,merchant,r.get("order_no"));if(!Objects.equals(paid,refunded))unknown.add("CHANNEL_LEDGER_MISMATCH_"+channel.getKey());}
            for(var pair:Map.of(1,"stored_principal_amount",2,"stored_gift_amount").entrySet())if(n(r,pair.getValue())>0&&s.db.queryForObject("SELECT COUNT(*) FROM stored_flow WHERE merchant_id=? AND member_id=? AND biz_no=? AND idempotent_key=? AND account_type=? AND amount=?",Long.class,merchant,o.get("member_id"),no,"REFUND:"+pair.getKey()+":"+no,pair.getKey(),n(r,pair.getValue()))!=1)unknown.add("STORED_REFUND_FLOW_MISSING");
            if(!Set.of("NOT_REQUIRED","COMPLETED","SHORTFALL","WAIVED_LEGACY").contains(Objects.toString(r.get("point_recovery_state"),"")))unknown.add("POINT_RECOVERY_UNRESOLVED");
            if(n(r,"point_back")>0&&s.db.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND member_id=? AND biz_no=? AND idempotent_key=? AND amount=?",Long.class,merchant,o.get("member_id"),no,"POINT:REFUND:"+no,n(r,"point_back"))!=1)unknown.add("POINT_REFUND_FLOW_MISSING");
            if(n(r,"point_earn_back")>0&&s.db.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND member_id=? AND biz_no=? AND idempotent_key=? AND amount=?",Long.class,merchant,o.get("member_id"),o.get("order_no"),"POINT:EARN_BACK:"+no,-n(r,"point_earn_back"))!=1)unknown.add("POINT_RECOVERY_FLOW_MISSING");
            String recovery=Objects.toString(r.get("point_recovery_state"),"");
            if(!recovery.equals(result.path("pointRecoveryState").asText())||r.get("point_earn_back")==null||n(r,"point_earn_back")<0||result.path("pointEarnBack").asLong(-1)!=n(r,"point_earn_back"))unknown.add("POINT_RECOVERY_RECEIPT_MISMATCH");
            if(Set.of("COMPLETED","SHORTFALL","NOT_REQUIRED").contains(recovery)){
                if(r.get("point_earn_due")==null||n(r,"point_earn_due")<0||result.path("pointEarnDue").isNull()||result.path("pointEarnDue").asLong(-1)!=n(r,"point_earn_due")||n(r,"point_earn_back")>n(r,"point_earn_due"))unknown.add("POINT_RECOVERY_AMOUNT_MISMATCH");
                if(recovery.equals("COMPLETED")&&n(r,"point_earn_due")!=n(r,"point_earn_back")||recovery.equals("SHORTFALL")&&n(r,"point_earn_due")<=n(r,"point_earn_back")||recovery.equals("NOT_REQUIRED")&&(n(r,"point_earn_due")!=0||n(r,"point_earn_back")!=0))unknown.add("POINT_RECOVERY_STATE_MISMATCH");
                if(recovery.equals("SHORTFALL")&&(r.get("point_recovery_json")==null||s.tree(r.get("point_recovery_json")).path("source").asText().isBlank()))unknown.add("POINT_RECOVERY_BASIS_MISSING");
            }
            if(recovery.equals("WAIVED_LEGACY")&&(r.get("point_earn_due")!=null||!result.path("pointEarnDue").isNull()||n(r,"point_earn_back")!=0||!"D-AUDIT-LEGACY-REWARD-20261129-01".equals(s.tree(r.get("point_recovery_json")).path("decisionId").asText())))unknown.add("LEGACY_RECOVERY_DECISION_MISSING");
            if(n(r,"point_earn_back")==0&&s.db.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=? AND idempotent_key=?",Long.class,merchant,"POINT:EARN_BACK:"+no)!=0)unknown.add("POINT_RECOVERY_ZERO_FLOW_MISMATCH");
            if(n(r,"growth_back")>0&&s.db.queryForObject("SELECT COUNT(*) FROM growth_flow WHERE merchant_id=? AND member_id=? AND biz_no=? AND idempotent_key=? AND growth=?",Long.class,merchant,o.get("member_id"),no,"GROWTH:REFUND:"+no,-n(r,"growth_back"))!=1)unknown.add("GROWTH_REFUND_FLOW_MISSING");
            if(s.db.queryForObject("SELECT COUNT(*) FROM refund_order_item ri LEFT JOIN order_item oi ON oi.merchant_id=ri.merchant_id AND oi.id=ri.order_item_id AND oi.order_id=? WHERE ri.merchant_id=? AND ri.refund_no=? AND (oi.id IS NULL OR oi.refund_qty < (SELECT COALESCE(SUM(x.qty),0) FROM refund_order_item x JOIN refund_order rr ON rr.merchant_id=x.merchant_id AND rr.refund_no=x.refund_no AND rr.status=1 WHERE x.merchant_id=ri.merchant_id AND x.order_item_id=ri.order_item_id))",Long.class,o.get("id"),merchant,no)>0)unknown.add("REFUND_ITEM_POSTCONDITION_MISSING");
            if(systemLate)verifySystemCompletion(merchant,no,r,result,unknown);
        }else unknown.add("ORIGINAL_PLAN_NOT_COMPLETED");
        if(systemCandidate&&!systemLate){facts.keySet().retainAll(Set.of("refundNo","orderNo","origin","originLabel"));}
        boolean resolved=complete&&unknown.isEmpty();boolean exceptional=!"CANCELLED".equals(phase)&&(!resolved&&(n(r,"status")==2||Set.of("HANDOVER_PENDING","CONFIRMED","FAILED","LEGACY","COMPLETED").contains(phase)));
        Map<String,Object> evidence=new LinkedHashMap<>();evidence.put("refundNo",no);evidence.put("planVersion",n(r,"plan_version"));evidence.put("sourceVersion",r.get("source_fact_version"));evidence.put("completedAt",time(r.get("refunded_at")));evidence.put("completionReceiptHash",s.hash(s.tree(r.get("completion_result"))));evidence.put("verified",resolved);
        return new Fact("REFUND_PLAN",id,str(r,"source_fact_version"),merchant,n(o,"shop_id"),no,time(r.get("created_at")),"REFUND_"+n(r,"status"),phase,resolved?null:"REFUND_REVIEW_REQUIRED",facts,List.copyOf(unknown),no,exceptional,resolved,evidence,nullableId(r,"actor_id"),str(r,"actor_type"));
    }
    /** The JDBC adapter and live recovery share the same positive source proof. */
    private boolean systemLatePayment(Map<String,Object> r,Map<String,Object> o,List<Map<String,Object>> payments){
        if(payments.size()!=1)return false;
        RefundOrder refund=new RefundOrder();refund.setMerchantId(nullableId(r,"merchant_id"));refund.setOrderNo(str(r,"order_no"));refund.setRefundNo(str(r,"refund_no"));refund.setPaymentNo(str(r,"payment_no"));
        refund.setRefundAmount(nullableId(r,"refund_amount"));refund.setWxpayAmount(nullableId(r,"wxpay_amount"));refund.setCashAmount(nullableId(r,"cash_amount"));refund.setStoredPrincipalAmount(nullableId(r,"stored_principal_amount"));refund.setStoredGiftAmount(nullableId(r,"stored_gift_amount"));refund.setPointAmount(nullableId(r,"point_amount"));
        refund.setActorId(nullableId(r,"actor_id"));refund.setActorType(str(r,"actor_type"));refund.setOperatorId(nullableId(r,"operator_id"));refund.setConfirmedBy(nullableId(r,"confirmed_by"));refund.setConfirmedAt(time(r.get("confirmed_at")));refund.setStartedAt(time(r.get("started_at")));refund.setConfirmedCashAmount(nullableId(r,"confirmed_cash_amount"));refund.setSourceKitchenItemId(nullableId(r,"source_kitchen_item_id"));
        refund.setOperationNamespace(str(r,"operation_namespace"));refund.setIdempotencyKeyHash(str(r,"idempotency_key_hash"));refund.setRequestHash(str(r,"request_hash"));refund.setRequestSnapshot(str(r,"request_snapshot"));
        Order order=new Order();order.setMerchantId(nullableId(o,"merchant_id"));order.setOrderNo(str(o,"order_no"));order.setStatus((int)n(o,"status"));order.setWxpayAmount(nullableId(o,"wxpay_amount"));
        var row=payments.get(0);PaymentOrder payment=new PaymentOrder();payment.setMerchantId(nullableId(row,"merchant_id"));payment.setOrderNo(str(row,"order_no"));payment.setPaymentNo(str(row,"payment_no"));payment.setWxTransactionId(str(row,"wx_transaction_id"));payment.setMchId(str(row,"mch_id"));payment.setAmount(nullableId(row,"amount"));payment.setStatus((int)n(row,"status"));
        return RefundService.verifiedSystemLatePayment(refund,order,payment,s.json)
                &&s.db.queryForObject("SELECT COUNT(*) FROM refund_order_item WHERE merchant_id=? AND refund_no=?",Long.class,r.get("merchant_id"),r.get("refund_no"))==0;
    }

    private void verifySystemCompletion(long merchant,String no,Map<String,Object> r,com.fasterxml.jackson.databind.JsonNode result,List<String> unknown){
        var recovery=s.tree(r.get("point_recovery_json"));
        if(!"NOT_REQUIRED".equals(r.get("point_recovery_state"))||n(r,"point_back")!=0||n(r,"growth_back")!=0
                ||n(r,"point_earn_back")!=0||n(r,"point_earn_due")!=0||!"LATE_PAYMENT".equals(recovery.path("source").asText())
                ||!"CANCELLED_ORDER_UNCHANGED".equals(recovery.path("localAssets").asText())||result.path("pointEarnBack").asLong(-1)!=0)
            unknown.add("SYSTEM_LOCAL_ASSETS_UNCONFIRMED");
        var channel=s.tree(r.get("channel_result_json"));
        try {
            if(!"SUCCESS".equals(result.path("channelStatus").asText())||!"CNY".equals(channel.path("currency").asText())
                    ||channel.path("refundId").asText().isBlank()||!Objects.equals(str(r,"wx_refund_id"),channel.path("refundId").asText())
                    ||r.get("channel_confirmed_at")==null||!Objects.equals(time(r.get("channel_confirmed_at")),s.json.convertValue(channel.path("successTime"),java.time.LocalDateTime.class))
                    ||!Objects.equals(time(r.get("channel_confirmed_at")),time(r.get("refunded_at")))
                    ||!Objects.equals(time(r.get("refunded_at")),s.json.convertValue(result.path("refundedAt"),java.time.LocalDateTime.class)))
                unknown.add("SYSTEM_COMPLETION_TIME_OR_CHANNEL_MISMATCH");
        } catch(IllegalArgumentException invalid){unknown.add("SYSTEM_COMPLETION_TIME_OR_CHANNEL_MISMATCH");}
        // No second asset reversal may be hidden behind a zero-valued completion receipt.
        for(String table:List.of("stored_flow","point_flow","growth_flow"))
            if(s.db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=? AND (biz_no=? OR idempotent_key IN (?,?,?,?,?))",Long.class,
                    merchant,no,"POINT:REFUND:"+no,"POINT:EARN_BACK:"+no,"GROWTH:REFUND:"+no,"REFUND:1:"+no,"REFUND:2:"+no)!=0)
                unknown.add("SYSTEM_DUPLICATE_LOCAL_FLOW");
    }

    private Fact adjustment(long merchant,long id,boolean lock){
        var before=s.one("SELECT applicant_id,reviewer_id FROM member_asset_adjustment WHERE merchant_id=? AND id=?",merchant,id);
        if(lock){TreeSet<Long> users=new TreeSet<>();users.add(n(before,"applicant_id"));if(before.get("reviewer_id")!=null)users.add(n(before,"reviewer_id"));for(long user:users)s.db.queryForList("SELECT id FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",merchant,user);s.db.queryForList("SELECT id FROM merchant_config WHERE merchant_id=? AND config_key='member.asset.adjustment.policy.v1' FOR UPDATE",merchant);}
        var r=s.one("SELECT r.*,"+ADJUST_VERSION+" source_fact_version FROM member_asset_adjustment r WHERE r.merchant_id=? AND r.id=?"+(lock?" FOR UPDATE":""),merchant,id);
        String no=str(r,"application_no"),status=str(r,"status");List<String> unknown=new ArrayList<>();boolean completed="SUCCEEDED".equals(status);
        String table="POINT".equals(r.get("kind"))?"point_flow":"stored_flow";
        if(completed){if(r.get("flow_id")==null||s.db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=? AND member_id=? AND id=? AND biz_no=? AND idempotent_key=? AND amount=? AND before_balance=? AND after_balance=?",Long.class,merchant,r.get("member_id"),r.get("flow_id"),no,"ASSET_ADJUST:"+merchant+":"+no,r.get("delta"),r.get("before_value"),r.get("after_value"))!=1)unknown.add("ADJUSTMENT_FLOW_MISSING");
            if(s.db.queryForObject("SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id=? AND target_type='member_asset_adjustment' AND target_id=? AND action='asset_adjustment_execute'",Long.class,merchant,id)!=1)unknown.add("ADJUSTMENT_AUDIT_MISSING");
            if(r.get("executed_at")==null)unknown.add("EXECUTION_TIME_MISSING");
        }else unknown.add("ORIGINAL_APPLICATION_NOT_COMPLETED");
        var facts=new LinkedHashMap<String,Object>();facts.put("applicationNo",no);facts.put("kind",r.get("kind"));facts.put("delta",r.get("delta"));facts.put("applicationVersion",r.get("version"));facts.put("flowId",r.get("flow_id")==null?null:r.get("flow_id").toString());
        boolean resolved=completed&&unknown.isEmpty();return new Fact("ASSET_ADJUSTMENT",id,str(r,"source_fact_version"),merchant,null,no,time(r.get("updated_at")),status,status,resolved?null:"ASSET_ADJUSTMENT_REVIEW_REQUIRED",facts,List.copyOf(unknown),no,!resolved&&Set.of("EXECUTING","FAILED","RECHECK_REQUIRED","SUCCEEDED").contains(status),resolved,Map.of("applicationNo",no,"sourceVersion",str(r,"source_fact_version"),"verified",resolved),nullableId(r,"reviewer_id"),"admin");
    }
    private Fact notify(long merchant,long id,boolean lock){
        var initial=s.one("SELECT r.*,"+NOTIFY_VERSION+" source_fact_version FROM wxpay_notify_log r WHERE r.merchant_id=? AND r.id=?",merchant,id);
        Map<String,Object> p=null,o=null;List<String> unknown=new ArrayList<>();
        if(n(initial,"notify_type")==1&&n(initial,"decrypt_status")==1&&initial.get("payment_no")!=null&&initial.get("biz_order_no")!=null&&initial.get("wx_transaction_id")!=null&&n(initial,"verified_amount")>0){
            var candidates=s.db.queryForList("SELECT id,payment_no,order_no,amount,status,wx_transaction_id FROM payment_order WHERE merchant_id=? AND payment_no=? AND order_no=? AND amount=? AND wx_transaction_id=?",merchant,initial.get("payment_no"),initial.get("biz_order_no"),initial.get("verified_amount"),initial.get("wx_transaction_id"));
            if(candidates.size()==1){p=candidates.get(0);try{o=order(merchant,str(p,"order_no"),lock);}catch(BizException unavailable){unknown.add("BUSINESS_POSTCONDITION_UNAVAILABLE");}}
        }
        if(lock&&p!=null)p=s.one("SELECT id,payment_no,order_no,amount,status,wx_transaction_id FROM payment_order WHERE merchant_id=? AND id=? FOR SHARE",merchant,p.get("id"));
        var r=lock?s.one("SELECT r.*,"+NOTIFY_VERSION+" source_fact_version FROM wxpay_notify_log r WHERE r.merchant_id=? AND r.id=? FOR UPDATE",merchant,id):initial;
        if(!Objects.equals(r.get("source_fact_version"),initial.get("source_fact_version")))throw new BizException(3014,"通知来源已变化，请重读");
        boolean trusted=p!=null&&o!=null;if(!trusted)unknown.add(n(r,"notify_type")==2?"TRUSTED_REFUND_BINDING_MISSING":"TRUSTED_PAYMENT_BINDING_MISSING");
        boolean resolved=false;
        if(trusted){
            Long ledger=s.db.queryForObject("SELECT COUNT(*) FROM order_payment WHERE merchant_id=? AND order_id=? AND pay_channel=1 AND amount=? AND trade_no=? AND status IN (1,2,3)",Long.class,merchant,o.get("id"),r.get("verified_amount"),r.get("wx_transaction_id"));
            resolved=Set.of(1L,3L,4L).contains(n(p,"status"))&&Set.of(1L,2L,3L,5L,6L).contains(n(o,"status"))&&o.get("paid_at")!=null&&n(o,"wxpay_amount")==n(r,"verified_amount")&&n(o,"cash_amount")==0&&ledger==1;
            if(!resolved)unknown.add("PAYMENT_BUSINESS_POSTCONDITION_UNCONFIRMED");
        }
        String canonical=trusted&&r.get("resource_id")!=null?"EVENT:"+n(r,"notify_type")+":"+s.hash(str(r,"resource_id")):"LOG:"+id;
        var facts=new LinkedHashMap<String,Object>();facts.put("notifyType",n(r,"notify_type"));facts.put("trustedBinding",trusted);if(trusted){facts.put("paymentNo",p.get("payment_no"));facts.put("orderNo",o.get("order_no"));facts.put("verifiedAmount",r.get("verified_amount"));}
        return new Fact("WX_NOTIFY",id,str(r,"source_fact_version"),merchant,trusted?n(o,"shop_id"):null,trusted?str(p,"payment_no"):null,time(r.get("received_at")),"P_"+switch((int)n(r,"process_status")){case 1->"SUCCESS";case 2->"FAIL";case 3->"DUPLICATE";default->"PENDING";},trusted?"PAYMENT_"+n(p,"status"):"UNKNOWN",str(r,"exception_code")==null?"NOTIFY_PROCESS_FAILED":str(r,"exception_code"),facts,List.copyOf(unknown),canonical,n(r,"process_status")==2,resolved,Map.of("sourceId",Long.toString(id),"sourceVersion",str(r,"source_fact_version"),"verified",resolved),null,null);
    }

    Map<String,Object> originalRefundPlan(Fact f){
        var r=s.one("SELECT * FROM refund_order WHERE merchant_id=? AND id=?",f.merchantId(),f.sourceId());var p=new LinkedHashMap<String,Object>();p.put("refundNo",f.businessNo());p.put("orderNo",r.get("order_no"));p.put("tableId",f.knownFacts().get("tableId"));p.put("planVersion",r.get("plan_version"));p.put("executionPhase",r.get("execution_phase"));p.put("status",r.get("status"));
        for(var field:Map.of("refundAmount","refund_amount","wxpayAmount","wxpay_amount","cashAmount","cash_amount","storedPrincipalAmount","stored_principal_amount","storedGiftAmount","stored_gift_amount","pointAmount","point_amount").entrySet())p.put(field.getKey(),n(r,field.getValue()));
        p.put("confirmedCashAmount",r.get("confirmed_cash_amount"));p.put("confirmedAt",time(r.get("confirmed_at")));p.put("channelStatus",r.get("channel_status"));p.put("refundedAt",time(r.get("refunded_at")));p.put("pointRecoveryState",r.get("point_recovery_state"));p.put("pointEarnDue",r.get("point_earn_due"));p.put("pointEarnBack",r.get("point_earn_back"));p.put("result",s.tree(r.get("completion_result")));p.put("cashConfirmationRequired",n(r,"cash_amount")>0&&r.get("confirmed_at")==null);
        var actions=new ArrayList<String>();actions.add("GET");String phase=str(r,"execution_phase");if("PREPARED".equals(phase))actions.add("START");if(Set.of("HANDOVER_PENDING","CONFIRMED").contains(phase))actions.add("CONFIRM");if(n(r,"wxpay_amount")>0&&Set.of("CONFIRMED","COMPLETED","FAILED","LEGACY").contains(phase))actions.add("REFRESH");p.put("allowedOperations",actions);return p;
    }
    /** Bounded anti-join excludes every already-observed fact, so the old first 100 failures cannot starve later rows. */
    public List<Map<String,Object>> undiscovered(String type,int limit){return undiscovered(type,limit,null);}
    public List<Map<String,Object>> undiscovered(String type,int limit,Long merchant){return undiscovered(type,limit,merchant,0);}
    public List<Map<String,Object>> undiscovered(String type,int limit,Long merchant,long afterId){
        String table,version,predicate;
        switch(type){case "REFUND_PLAN"->{table="refund_order";version=REFUND_VERSION;predicate="(r.execution_phase IN ('HANDOVER_PENDING','CONFIRMED','FAILED','LEGACY') AND r.status<>1 OR EXISTS(SELECT 1 FROM exception_case c WHERE c.merchant_id=r.merchant_id AND c.source_type='REFUND_PLAN' AND c.source_id=r.id))";}case "WX_NOTIFY"->{table="wxpay_notify_log";version=NOTIFY_VERSION;predicate="r.process_status=2";}case "ASSET_ADJUSTMENT"->{table="member_asset_adjustment";version=ADJUST_VERSION;predicate="(r.status IN ('EXECUTING','FAILED','RECHECK_REQUIRED') OR EXISTS(SELECT 1 FROM exception_case c WHERE c.merchant_id=r.merchant_id AND c.source_type='ASSET_ADJUSTMENT' AND c.source_id=r.id))";}default->throw new IllegalArgumentException(type);}
        if(limit<1||limit>100)throw new IllegalArgumentException("bounded source scan");
        var args=new ArrayList<Object>();if(merchant!=null)args.add(merchant);args.add(afterId);args.add(type);args.add(limit);
        return s.db.queryForList("SELECT r.id,r.merchant_id FROM "+table+" r JOIN merchant m ON m.id=r.merchant_id WHERE "+(merchant==null?"":"r.merchant_id=? AND ")+predicate+" AND r.id>? AND NOT EXISTS(SELECT 1 FROM exception_case_event e WHERE e.merchant_id=r.merchant_id AND e.source_type=? AND e.source_id=r.id AND e.source_version="+version+") ORDER BY r.id LIMIT ?",args.toArray());
    }
}
