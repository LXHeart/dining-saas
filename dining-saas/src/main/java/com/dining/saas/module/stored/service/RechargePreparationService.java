package com.dining.saas.module.stored.service;

import com.dining.saas.module.pay.service.PaymentRouting;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.module.stored.entity.*;
import com.dining.saas.module.stored.mapper.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;

/** V2 recharge intent: committed binding -> gateway without locks -> fenced current admission. */
@Service
public class RechargePreparationService {
    private final JdbcTemplate jdbc;
    private final EntitlementAdmission admission;
    private final PaymentAdmissionAudit audit;
    private final StoredRechargePlanMapper plans;
    private final StoredRechargeOrderMapper recharges;
    private final PaymentOrderMapper payments;
    private final MerchantPayConfigService configurations;
    private final WxPayGateway gateway;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate transaction;
    @Value("${dining.pay.public-base-url:}") private String publicBaseUrl;
    public RechargePreparationService(JdbcTemplate jdbc,EntitlementAdmission admission,PaymentAdmissionAudit audit,
            StoredRechargePlanMapper plans,StoredRechargeOrderMapper recharges,PaymentOrderMapper payments,
            MerchantPayConfigService configurations,WxPayGateway gateway,SecretCipher cipher,IdGenerator ids,Clock clock,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.admission=admission;this.audit=audit;this.plans=plans;this.recharges=recharges;this.payments=payments;
        this.configurations=configurations;this.gateway=gateway;this.cipher=cipher;this.ids=ids;this.clock=clock;
        transaction=new TransactionTemplate(manager);transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);transaction.setTimeout(15);
    }
    public record Request(Integer contractVersion,String requestId,Long planId) {}
    public record PaymentParameters(String appId,String timeStamp,String nonceStr,String pkg,String signType,String paySign,long expireAt) {}
    public record View(String requestId,String rechargeNo,String paymentNo,String planId,Long rechargeAmount,Long giftAmount,
            String state,String paymentStatus,Long createdAt,Long expireAt,boolean canResume,String reasonCode,PaymentParameters paymentParameters) {}
    private record Journal(long id,long tenant,long member,Long customer,String key,String hash,long recharge,long payment,
            String state,long attempt,String owner,Long lease,long admission) {}
    private record Binding(Journal journal,PaymentOrder payment,StoredRechargeOrder recharge) {}
    private record Prepared(Binding binding,MerchantPayConfig config,String payer,View immediate) {}

    public View submit(Request request,String header){
        validate(request,header);
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Recharge preparation cannot inherit a transaction across the gateway");
        Prepared prepared=transaction.execute(tx->prepare(request));
        if(prepared.immediate()!=null)return prepared.immediate();
        var b=prepared.binding();String prepayId=null;
        try {
            var p=b.payment();var c=prepared.config();
            prepayId=PaymentRouting.prepay(gateway,c,cipher.decryptToString(c.getPrivateKeyEnc()),
                    new WxPayGateway.JsapiOrder(p.getAppid(),"储值充值-"+b.recharge().getRechargeNo(),p.getPaymentNo(),
                            (publicBaseUrl==null?"":publicBaseUrl)+"/pay/notify/"+c.getNotifyToken(),p.getAmount(),prepared.payer(),p.getExpireAt()));
        } catch(Exception unknown) {
            // Neither a transport failure nor a channel refusal erases the committed original intent.
        }
        final String result=prepayId;
        try{return transaction.execute(tx->finish(prepared,result));}
        catch(BizException changed){
            // A rejected final commit cannot erase the first committed intent or return its signature.
            if(Set.of(3011,3013,3019,3007,4002).contains(changed.getCode()))return byRequest(request.requestId());
            throw changed;
        }
    }
    public View byRequest(String requestId){
        validKey(requestId);
        return transaction.execute(tx->{var permit=admission.begin();long member=UserContext.requireMemberId();
            Journal j=find(requestId);if(j==null || j.member()!=member)throw invisible();
            Binding b=lock(j);return view(b,permit,null,null);});
    }
    public View byOrder(String rechargeNo){
        if(rechargeNo==null || rechargeNo.isBlank() || rechargeNo.length()>64)throw invisible();
        return transaction.execute(tx->{var permit=admission.begin();long member=UserContext.requireMemberId(),tenant=TenantContext.getTenantId();
            var recharge=recharges.findByRechargeNo(rechargeNo);
            if(recharge==null || !Objects.equals(recharge.getMerchantId(),tenant) || !Objects.equals(recharge.getMemberId(),member))throw invisible();
            var journals=jdbc.query("SELECT * FROM stored_recharge_request WHERE merchant_id=? AND recharge_order_id=?",(r,n)->journal(r),tenant,recharge.getId());
            if(!journals.isEmpty())return view(lock(journals.get(0)),permit,null,null);
            PaymentOrder p=payments.findByPaymentNo(recharge.getPaymentNo());
            if(p!=null && (!Objects.equals(p.getMerchantId(),tenant) || !Objects.equals(p.getOrderNo(),recharge.getRechargeNo()) || !Objects.equals(p.getAmount(),recharge.getRechargeAmount())))p=null;
            return view(new Binding(null,p,recharge),permit,null,"LEGACY_REQUEST_UNBOUND");});
    }
    private Prepared prepare(Request req){
        var permit=admission.begin();long tenant=TenantContext.getTenantId(),member=UserContext.requireMemberId();
        String hash=digest(tenant,member,req.planId());Journal j=find(req.requestId());
        if(j!=null){
            if(j.member()!=member)throw new BizException(ResultCode.FORBIDDEN,"原充值请求不可访问");
            if(!j.hash().equals(hash))throw new BizException(ResultCode.PARAM_ERROR,"原请求编号已用于其他充值内容");
            Binding b=lock(j);validatePlanBinding(b,req.planId());
            String financial=financial(b);if(!"PENDING".equals(financial))return immediate(view(b,permit,null,null));
            var decision=permit.decision(null,"STORED_RECHARGE");
            if(!decision.allowed())return blocked(b,permit,decision.reason());
            if(expired(b))return blocked(b,permit,"PAYMENT_EXPIRED");
            if("IN_FLIGHT".equals(b.journal().state()) && b.journal().lease()!=null && b.journal().lease()>clock.millis())
                return immediate(view(b,permit,null,null));
            MerchantPayConfig config;
            try{config=matchingConfig(b.payment());}catch(BizException unavailable){return blocked(b,permit,"PAYMENT_CONFIG_UNAVAILABLE");}
            String payer=payer(config);
            var attempt=audit.record(permit,b.payment(),null,"STORED_RECHARGE");String owner=owner();long lease=clock.millis()+60000;
            jdbc.update("UPDATE stored_recharge_request SET preparation_state='IN_FLIGHT',attempt=?,owner_token=?,lease_until=?,latest_admission_attempt_id=?,last_reason_code=NULL,updated_at=? WHERE merchant_id=? AND id=?",
                    attempt.number(),owner,date(lease),attempt.id(),now(),tenant,j.id());
            return new Prepared(new Binding(find(req.requestId()),b.payment(),b.recharge()),config,payer,null);
        }
        permit.require(null,"STORED_RECHARGE");
        StoredRechargePlan plan=plans.selectById(req.planId());
        if(plan==null || !Objects.equals(plan.getMerchantId(),tenant) || !Integer.valueOf(1).equals(plan.getStatus()))
            throw new BizException(ResultCode.PARAM_ERROR,"充值档位不存在或已下架");
        if(plan.getRechargeAmount()==null || plan.getRechargeAmount()<=0 || plan.getGiftAmount()==null || plan.getGiftAmount()<0)
            throw new BizException(3013,"充值档位金额待核对");
        MerchantPayConfig config=configurations.requirePayable();String payer=payer(config);
        PaymentOrder p=new PaymentOrder();p.setId(ids.nextId());p.setMerchantId(tenant);p.setOrderNo("RC"+ids.nextId());p.setPaymentNo("P"+ids.nextId());
        p.setMchId(config.getMchId());p.setAppid(config.getAppid());p.setAmount(plan.getRechargeAmount());p.setStatus(0);p.setPayType(1);p.setExpireAt(now().plusMinutes(15));p.setCreatedAt(now());PaymentRouting.snapshot(p,config);payments.insert(p);
        StoredRechargeOrder r=new StoredRechargeOrder();r.setId(ids.nextId());r.setMerchantId(tenant);r.setRechargeNo(p.getOrderNo());r.setMemberId(member);
        r.setPlanId(plan.getId());r.setPlanName(plan.getName());r.setRechargeAmount(plan.getRechargeAmount());r.setGiftAmount(plan.getGiftAmount());r.setPaymentNo(p.getPaymentNo());
        r.setStatus(0);r.setExpireAt(p.getExpireAt());r.setRefundedAmount(0L);r.setCreatedAt(now());recharges.insert(r);
        var attempt=audit.record(permit,p,null,"STORED_RECHARGE");long id=ids.nextId();String owner=owner();
        Long customer=UserContext.get().getTokenType()==TokenType.CUSTOMER?UserContext.getUserId():null;
        jdbc.update("INSERT INTO stored_recharge_request(id,merchant_id,member_id,customer_id,request_id,contract_version,request_hash,recharge_order_id,payment_order_id,created_at,updated_at,preparation_state,attempt,owner_token,lease_until,latest_admission_attempt_id) VALUES(?,?,?,?,?,2,?,?,?,?,?,'IN_FLIGHT',?,?,?,?)",
                id,tenant,member,customer,req.requestId(),hash,r.getId(),p.getId(),now(),now(),attempt.number(),owner,now().plusSeconds(60),attempt.id());
        return new Prepared(new Binding(find(req.requestId()),p,r),config,payer,null);
    }
    private View finish(Prepared prepared,String prepayId){
        var permit=admission.begin();Journal old=prepared.binding().journal();long member=UserContext.requireMemberId();
        Journal latest=find(old.key());if(latest==null || latest.member()!=member)throw invisible();Binding b=lock(latest);
        Journal j=b.journal();
        if(j.attempt()!=old.attempt() || !Objects.equals(j.owner(),old.owner()) || !"IN_FLIGHT".equals(j.state()))
            return view(b,permit,null,"ATTEMPT_SUPERSEDED");
        if(!"PENDING".equals(financial(b))){release(j,"READY",null);return view(refreshed(b),permit,null,null);}
        if(j.lease()==null || clock.millis()>=j.lease()){
            release(j,"UNKNOWN","PREPARATION_LEASE_EXPIRED");return view(refreshed(b),permit,null,"PREPARATION_LEASE_EXPIRED");
        }
        var decision=permit.decision(null,"STORED_RECHARGE");
        if(!decision.allowed()){release(j,"BLOCKED",decision.reason());return view(refreshed(b),permit,null,decision.reason());}
        if(expired(b)){release(j,"BLOCKED","PAYMENT_EXPIRED");return view(refreshed(b),permit,null,"PAYMENT_EXPIRED");}
        if(prepayId==null || prepayId.isBlank()){release(j,"UNKNOWN","PREPARATION_UNKNOWN");return view(new Binding(find(j.key()),b.payment(),b.recharge()),permit,null,"PREPARATION_UNKNOWN");}
        MerchantPayConfig config;
        try{config=matchingConfig(b.payment(),true);}catch(BizException unavailable){release(j,"BLOCKED","PAYMENT_CONFIG_UNAVAILABLE");return view(refreshed(b),permit,null,"PAYMENT_CONFIG_UNAVAILABLE");}
        permit.require(null,"STORED_RECHARGE");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            public void beforeCommit(boolean readOnly){
                permit.recheck();
                if(clock.millis()>=j.lease())throw new BizException(4002,"支付准备租约已过期，请查询原请求");
                if(expired(b))throw new BizException(ResultCode.ORDER_STATUS_INVALID,"原支付意图已过期，请查询原请求");
            }
        });
        String stamp=Long.toString(clock.millis()/1000),nonce=WxPayRequestSigner.randomNonce();
        String sign=WxPayRequestSigner.signPrepay(b.payment().getAppid(),stamp,nonce,prepayId,cipher.decryptToString(config.getPrivateKeyEnc()));
        var parameters=new PaymentParameters(b.payment().getAppid(),stamp,nonce,"prepay_id="+prepayId,"RSA",sign,epoch(b.payment().getExpireAt()));
        release(j,"READY",null);return view(new Binding(find(j.key()),b.payment(),b.recharge()),permit,parameters,null);
    }
    private Binding refreshed(Binding b){return new Binding(find(b.journal().key()),b.payment(),b.recharge());}
    private Prepared blocked(Binding b,EntitlementAdmission.Permit permit,String reason){release(b.journal(),"BLOCKED",reason);return immediate(view(refreshed(b),permit,null,reason));}
    private Prepared immediate(View view){return new Prepared(null,null,null,view);}
    private void release(Journal j,String state,String reason){
        if(jdbc.update("UPDATE stored_recharge_request SET preparation_state=?,owner_token=NULL,lease_until=NULL,last_reason_code=?,updated_at=? WHERE merchant_id=? AND id=? AND attempt=? AND owner_token <=> ? AND preparation_state=?",
                state,reason,now(),j.tenant(),j.id(),j.attempt(),j.owner(),j.state())!=1)
            throw new BizException(4002,"原请求准备权已变化，请查询原请求");
    }
    private View view(Binding b,EntitlementAdmission.Permit permit,PaymentParameters parameters,String override){
        String financial=financial(b),state,reason=override;boolean resume=false;Journal j=b.journal();
        if("PAID".equals(financial)||"REFUNDING".equals(financial)||"REFUNDED".equals(financial)){state="PAID";parameters=null;reason="PAYMENT_"+financial;}
        else if("CLOSED".equals(financial)){state="CLOSED";parameters=null;reason="PAYMENT_CLOSED";}
        else if(!"PENDING".equals(financial)){state="UNKNOWN";parameters=null;reason="FINANCIAL_STATE_UNAVAILABLE";}
        else if(j==null){state="UNKNOWN";parameters=null;reason="LEGACY_REQUEST_UNBOUND";}
        else {
            var decision=permit.decision(null,"STORED_RECHARGE");
            if(!decision.allowed()){state="BLOCKED";reason=decision.reason();parameters=null;}
            else if(expired(b)){state="BLOCKED";reason="PAYMENT_EXPIRED";parameters=null;}
            else if(parameters!=null){state="READY";reason="PAYMENT_PARAMETERS_PREPARED";}
            else if("IN_FLIGHT".equals(j.state()) && j.lease()!=null && j.lease()>clock.millis()){state="PREPARING";reason=reason==null?"PREPARATION_IN_FLIGHT":reason;}
            else {
                state="READY".equals(j.state())?"READY":"UNKNOWN";resume=true;reason=reason==null?"ORIGINAL_REQUEST_CAN_RESUME":reason;
                try{matchingConfig(b.payment());}catch(BizException e){resume=false;state="BLOCKED";reason="PAYMENT_CONFIG_UNAVAILABLE";}
            }
        }
        var r=b.recharge();var p=b.payment();
        return new View(j==null?null:j.key(),r.getRechargeNo(),p==null?r.getPaymentNo():p.getPaymentNo(),r.getPlanId()==null?null:r.getPlanId().toString(),r.getRechargeAmount(),r.getGiftAmount(),state,financial,
                epoch(r.getCreatedAt()),p==null?epoch(r.getExpireAt()):epoch(p.getExpireAt()),resume,reason,parameters);
    }
    private Binding lock(Journal located){
        long tenant=TenantContext.getTenantId();
        var p=payments.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PaymentOrder>().eq(PaymentOrder::getId,located.payment()).eq(PaymentOrder::getMerchantId,tenant).last("FOR UPDATE"));
        var r=recharges.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<StoredRechargeOrder>().eq(StoredRechargeOrder::getId,located.recharge()).eq(StoredRechargeOrder::getMerchantId,tenant).last("FOR UPDATE"));
        var list=jdbc.query("SELECT * FROM stored_recharge_request WHERE merchant_id=? AND id=? FOR UPDATE",(rs,n)->journal(rs),tenant,located.id());
        if(list.size()!=1 || r==null)throw new BizException(3013,"原充值请求来源待核对");var j=list.get(0);
        if(j.member()!=UserContext.requireMemberId() || !Objects.equals(r.getMemberId(),j.member()) || j.recharge()!=located.recharge() || j.payment()!=located.payment())throw invisible();
        if(p!=null && (!Objects.equals(r.getPaymentNo(),p.getPaymentNo()) || !Objects.equals(r.getRechargeNo(),p.getOrderNo()) || !Objects.equals(r.getRechargeAmount(),p.getAmount())))p=null;
        return new Binding(j,p,r);
    }
    private Journal find(String key){var rows=jdbc.query("SELECT * FROM stored_recharge_request WHERE merchant_id=? AND request_id=?",(r,n)->journal(r),TenantContext.getTenantId(),key);return rows.isEmpty()?null:rows.get(0);}
    private static Journal journal(ResultSet r)throws SQLException{return new Journal(r.getLong("id"),r.getLong("merchant_id"),r.getLong("member_id"),r.getObject("customer_id",Long.class),r.getString("request_id"),r.getString("request_hash"),r.getLong("recharge_order_id"),r.getLong("payment_order_id"),r.getString("preparation_state"),r.getLong("attempt"),r.getString("owner_token"),epoch(r.getObject("lease_until",LocalDateTime.class)),r.getLong("latest_admission_attempt_id"));}
    private String payer(MerchantPayConfig config){
        var u=UserContext.get();String openid;
        if(u.getTokenType()==TokenType.CUSTOMER){
            if(!Objects.equals(config.getAppid(),u.getAppid()))throw new BizException(ResultCode.PAY_CONFIG_INVALID,"支付应用与当前身份不一致");
            openid=jdbc.queryForObject("SELECT openid FROM customer_identity WHERE merchant_id=? AND id=?",String.class,TenantContext.getTenantId(),u.getUserId());
        }else openid=jdbc.queryForObject("SELECT openid FROM member WHERE merchant_id=? AND id=?",String.class,TenantContext.getTenantId(),u.getUserId());
        if(openid==null || openid.isBlank())throw new BizException(ResultCode.UNAUTHORIZED);return openid;
    }
    private MerchantPayConfig matchingConfig(PaymentOrder p){
        return matchingConfig(p,false);
    }
    private MerchantPayConfig matchingConfig(PaymentOrder p,boolean signing){
        var c=configurations.forOriginalPayment(p);
        var u=UserContext.get();
        if(p==null || !Objects.equals(c.getAppid(),p.getAppid()) || !Objects.equals(c.getMchId(),p.getMchId())
                || (u.getTokenType()==TokenType.CUSTOMER && !Objects.equals(c.getAppid(),u.getAppid())))
            throw new BizException(ResultCode.PAY_CONFIG_INVALID,"原支付主体配置待核对");return c;
    }
    private static void validatePlanBinding(Binding b,Long plan){if(!Objects.equals(b.recharge().getPlanId(),plan))throw new BizException(ResultCode.PARAM_ERROR,"原充值档位与请求不一致");}
    private static String financial(Binding b){
        var p=b.payment();var r=b.recharge();if(p==null || r==null || r.getStatus()==null || p.getStatus()==null)return "UNKNOWN";
        if(r.getStatus()==1)return switch(p.getStatus()){case 1->"PAID";case 3->"REFUNDING";case 4->"REFUNDED";default->"UNKNOWN";};
        if((r.getStatus()==0 || r.getStatus()==2) && p.getStatus()==2)return "CLOSED";
        if(r.getStatus()==2 && p.getStatus()==0)return "CLOSED";
        return r.getStatus()==0 && p.getStatus()==0?"PENDING":"UNKNOWN";
    }
    private boolean expired(Binding b){Long expiry=b.payment()==null?null:epoch(b.payment().getExpireAt());return expiry==null||clock.millis()>=expiry;}
    private static void validate(Request r,String header){
        if(r==null || !Integer.valueOf(2).equals(r.contractVersion()))throw new BizException(3013,"旧充值方式已停用，请先核对原充值；新操作需使用v2原请求恢复");
        validKey(r.requestId());if(!r.requestId().equals(header))throw new BizException(ResultCode.PARAM_ERROR,"请求编号与Idempotency-Key不一致");
        if(r.planId()==null || r.planId()<=0)throw new BizException(ResultCode.PARAM_ERROR,"缺少有效充值档位");
    }
    private static void validKey(String key){if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw new BizException(ResultCode.PARAM_ERROR,"请求编号必须为UUID");}
    private static String digest(long tenant,long member,long plan){try{
        var map=new TreeMap<String,Object>();map.put("contractVersion",2);map.put("merchantId",Long.toString(tenant));map.put("memberId",Long.toString(member));map.put("planId",Long.toString(plan));
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new ObjectMapper().writeValueAsString(map).getBytes(StandardCharsets.UTF_8)));
    }catch(Exception e){throw new IllegalStateException(e);}}
    private static String owner(){return UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");}
    private static BizException invisible(){return new BizException(404,"请求不存在或不可访问");}
    private static Long epoch(LocalDateTime t){return t==null?null:t.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();}
    private static LocalDateTime date(long millis){return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis),ZoneId.of("Asia/Shanghai"));}
    private LocalDateTime now(){return date(clock.millis());}
}
