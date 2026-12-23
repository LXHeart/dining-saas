package com.dining.saas.module.pay.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.pay.entity.*;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;

/** IF014: active credentials, encrypted candidates and durable execution receipts are separate. */
@Service @RequiredArgsConstructor
public class MerchantPayConfigService {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final Set<String> TERMINAL=Set.of("SUCCEEDED","FAILED","STALE","DENIED");
    private final MerchantPayConfigMapper configMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private PartnerPayRoutes partnerRoutes;
    private final MerchantPayConfigRequestMapper requests;
    private final WxpayPlatformCertMapper certMapper;
    private final AdminUserMapper users;
    private final AdminOperationLogMapper logs;
    private final WxPayGateway gateway;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final TenantActionAccess access;
    private final PlatformTransactionManager transactions;
    private final ObjectMapper json;
    private final BCryptPasswordEncoder passwords=new BCryptPasswordEncoder();
    @Value("${dining.pay.public-base-url:}") private String publicBaseUrl;
    @Value("${dining.pay.gateway:http}") private String gatewayMode;
    @Value("${dining.pay.wxpay-timeout-seconds:10}") private int timeoutSeconds;

    public record SaveRequest(String appid,String mchId,String apiV3Key,String privateKeyPem,
                              String certSerialNo,String confirmPassword,String requestId,Long expectedVersion) {
        @Override public String toString(){return "SaveRequest[redacted]";}
    }
    public record VerifyRequest(String requestId,Long expectedVersion) {}
    public record ResumeRequest(String operation,String confirmPassword) {
        @Override public String toString(){return "ResumeRequest[redacted]";}
    }
    public record OperationVO(String requestId,String operation,String state,long expectedVersion,long targetVersion,
                              String validationSource,int attempt,Long startedAt,Long leaseUntil,Long completedAt,
                              String reasonCode,String reasonText,boolean canResume) {}
    public record LatestOperation(String operation,String state,long targetVersion,Long startedAt,Long completedAt,
                                  String reasonCode,String reasonText,boolean ownedByCurrentActor,String requestId,boolean canResume) {}
    public record PayConfigVO(String mchIdMasked,String appid,String certSerialNo,LocalDateTime certExpireAt,
                              String notifyUrl,Integer status,LocalDateTime verifiedAt,String failReason,
                              boolean apiV3KeySet,boolean privateKeySet,boolean certExpiringSoon,
                              long version,long activeVersion,String validationSource,
                              LatestOperation latestOperation,OperationVO operation) {}
    private record Prepared(MerchantPayConfigRequest request,boolean execute) {}
    private record Outcome(List<WxPayGateway.PlatformCertItem> certs,String state,String code,String text) {}

    public PayConfigVO getConfig(){access.read("pay:config");return view(null);}
    public PayConfigVO getRequest(String requestId,String operation){
        access.read("pay:config");validateId(requestId);validateOperation(operation);
        var request=requests.find(tenant(),UserContext.getUserId(),operation,requestId);
        if(request==null)throw new BizException(404,"请求不存在或不可访问");
        return view(request);
    }

    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public PayConfigVO saveConfig(SaveRequest input){
        if(partnerRoutes!=null)throw new BizException(3013,"请使用收款开通流程；原直连配置保留用于历史交易");
        access.read("pay:config");
        SaveRequest req=normalize(input);
        Prepared p;
        try {p=tx(()->prepareSave(req));}
        catch(DuplicateKeyException conflict){throw changed();}
        return execute(p);
    }
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public PayConfigVO verify(VerifyRequest req){
        access.read("pay:config");
        if(req==null)throw new BizException(ResultCode.PARAM_MISSING,"请提供请求编号和配置版本");
        validateId(req.requestId());validateVersion(req.expectedVersion());
        Prepared p=tx(()->{
            access.write("pay:config");
            String hash=digest(List.of("VERIFY",req.expectedVersion()));
            var old=requests.find(tenant(),UserContext.getUserId(),"VERIFY",req.requestId());
            if(old!=null)return replay(old,hash);
            var cfg=configMapper.lockByMerchant(tenant());
            if(cfg==null || cfg.getActiveVersion()==null || cfg.getActiveVersion()==0)
                throw new BizException(ResultCode.PAY_CONFIG_INVALID,"请先提交完整支付配置");
            requireVersion(cfg,req.expectedVersion());
            var draft=newRequest(cfg,"VERIFY",req.requestId(),req.expectedVersion(),hash);
            copyCandidate(draft,cfg.getAppid(),cfg.getMchId(),cfg.getCertSerialNo(),cfg.getApiV3KeyEnc(),cfg.getPrivateKeyEnc());
            return accept(cfg,draft);
        });
        return execute(p);
    }
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public PayConfigVO resume(String requestId,ResumeRequest req){
        access.read("pay:config");validateId(requestId);
        if(req==null)throw new BizException(ResultCode.PARAM_MISSING,"请选择原操作");
        validateOperation(req.operation());
        Prepared p=tx(()->{
            access.write("pay:config");
            var cfg=configMapper.lockByMerchant(tenant());
            var found=requests.find(tenant(),UserContext.getUserId(),req.operation(),requestId);
            if(found==null)throw new BizException(404,"请求不存在或不可访问");
            var original=requests.lock(tenant(),found.getId());
            if(TERMINAL.contains(original.getState()))return new Prepared(original,false);
            if(!current(cfg,original)){finish(original,"STALE","CONFIG_CHANGED","配置已被更新，请重新查看",true);return new Prepared(original,false);}
            if("VERIFYING".equals(original.getState()) && original.getLeaseUntil().isAfter(now()))return new Prepared(original,false);
            if(!Set.of("UNKNOWN","VERIFYING").contains(original.getState()))throw changed();
            if("SAVE".equals(original.getOperation()))requirePassword(req.confirmPassword());
            original.setState("VERIFYING");original.setAttempt(original.getAttempt()+1);
            original.setOwnerToken(UUID.randomUUID().toString());original.setLeaseUntil(now().plusSeconds(leaseSeconds()));
            original.setReasonCode(null);original.setReasonText(null);original.setCompletedAt(null);
            requests.updateById(original);audit(original,"RESUMED");return new Prepared(original,true);
        });
        return execute(p);
    }

    private Prepared prepareSave(SaveRequest req){
        access.write("pay:config");
        String hash=digest(List.of("SAVE",req.expectedVersion(),req.appid(),req.mchId(),req.apiV3Key(),req.privateKeyPem(),req.certSerialNo()));
        var old=requests.find(tenant(),UserContext.getUserId(),"SAVE",req.requestId());
        if(old!=null)return replay(old,hash);
        requirePassword(req.confirmPassword());
        var cfg=configMapper.lockByMerchant(tenant());
        if(cfg==null){
            if(req.expectedVersion()!=0)throw changed();
            cfg=new MerchantPayConfig();cfg.setId(ids.nextId());cfg.setMerchantId(tenant());cfg.setChannel("wechat");
            cfg.setNotifyToken(WxPayRequestSigner.randomNonce());cfg.setVersion(0L);cfg.setActiveVersion(0L);
            cfg.setStatus(0);cfg.setValidationSource("LEGACY_UNVERIFIED");
            cfg.setAppid(req.appid());cfg.setMchId(req.mchId());cfg.setCertSerialNo(req.certSerialNo());
            cfg.setApiV3KeyEnc(cipher.encryptString(req.apiV3Key()));cfg.setPrivateKeyEnc(cipher.encryptString(req.privateKeyPem()));
            configMapper.insert(cfg);
        }
        requireVersion(cfg,req.expectedVersion());
        if(cfg.getActiveVersion()>0 && (!cfg.getAppid().equals(req.appid()) || !cfg.getMchId().equals(req.mchId())))
            throw new BizException(3013,"ORIGINAL_PAYMENT_CONTEXT_REQUIRED：现有支付主体和应用不可在此替换");
        if(cfg.getActiveVersion()==0 && configMapper.conflictingPayments(tenant(),req.mchId(),req.appid())>0)
            throw new BizException(3013,"ORIGINAL_PAYMENT_CONTEXT_REQUIRED：存在不同主体的原支付记录，需先核对");
        var draft=newRequest(cfg,"SAVE",req.requestId(),req.expectedVersion(),hash);
        copyCandidate(draft,req.appid(),req.mchId(),req.certSerialNo(),cipher.encryptString(req.apiV3Key()),cipher.encryptString(req.privateKeyPem()));
        return accept(cfg,draft);
    }
    private Prepared replay(MerchantPayConfigRequest r,String hash){
        if(!r.getPayloadHash().equals(hash))throw new BizException(3014,"同一请求编号的内容不同，请查询原结果");
        return new Prepared(r,false);
    }
    private MerchantPayConfigRequest newRequest(MerchantPayConfig cfg,String operation,String requestId,long expected,String hash){
        var r=new MerchantPayConfigRequest();r.setId(ids.nextId());r.setMerchantId(tenant());r.setConfigId(cfg.getId());
        r.setChannel("wechat");r.setActorId(UserContext.getUserId());r.setOperation(operation);r.setRequestId(requestId);
        r.setExpectedVersion(expected);r.setTargetVersion(expected+1);r.setPayloadHash(hash);r.setState("VERIFYING");
        r.setValidationSource("stub".equals(gatewayMode)?"STUB":"WECHAT_CERTIFICATE");r.setAttempt(1);
        r.setOwnerToken(UUID.randomUUID().toString());r.setStartedAt(now());r.setLeaseUntil(now().plusSeconds(leaseSeconds()));return r;
    }
    private Prepared accept(MerchantPayConfig cfg,MerchantPayConfigRequest r){
        if(cfg.getLatestRequestId()!=null){
            var previous=requests.lock(tenant(),cfg.getLatestRequestId());
            if(previous!=null && !TERMINAL.contains(previous.getState()))finish(previous,"STALE","CONFIG_CHANGED","配置已被更新，请重新查看",true);
        }
        requests.insert(r);cfg.setVersion(r.getTargetVersion());cfg.setLatestRequestId(r.getId());
        configMapper.updateById(cfg);audit(r,"ACCEPTED");return new Prepared(r,true);
    }
    private void copyCandidate(MerchantPayConfigRequest r,String appid,String mchId,String serial,byte[] key,byte[] pem){
        r.setCandidateAppid(appid);r.setCandidateMchId(mchId);r.setCandidateCertSerialNo(serial);
        r.setCandidateApiV3KeyEnc(key);r.setCandidatePrivateKeyEnc(pem);
    }
    private PayConfigVO execute(Prepared p){
        if(!p.execute()){access.read("pay:config");return view(p.request());}
        var owner=p.request();Outcome outcome;
        try {
            var certs=gateway.fetchPlatformCerts(owner.getCandidateMchId(),owner.getCandidateCertSerialNo(),
                    cipher.decryptToString(owner.getCandidatePrivateKeyEnc()),cipher.decryptToString(owner.getCandidateApiV3KeyEnc()));
            if(certs==null || certs.isEmpty())throw new WxPayGateway.WxPayException("EMPTY_CERT","empty");
            for(var c:certs){
                if(c.serialNo()==null || !c.serialNo().matches("[A-Za-z0-9_-]{1,64}") || c.effectiveAt()==null || c.expireAt()==null
                        || !c.expireAt().isAfter(now()) || !c.expireAt().isAfter(c.effectiveAt()))
                    throw new WxPayGateway.WxPayException("INVALID_CERT","invalid");
                WxPayV3Crypto.parsePem(c.pem());
            }
            if(certs.stream().noneMatch(c->!c.effectiveAt().isAfter(now()) && c.expireAt().isAfter(now())))
                throw new WxPayGateway.WxPayException("INVALID_CERT","no currently effective certificate");
            outcome=new Outcome(certs,"SUCCEEDED",null,null);
        } catch(WxPayGateway.WxPayException e){
            String code=safeCode(e.getCode());boolean unknown=e.isUncertain() || "EMPTY_CERT".equals(code);
            outcome=new Outcome(List.of(),unknown?"UNKNOWN":"FAILED",code,safeReason(code,unknown));
        } catch(RuntimeException e){outcome=new Outcome(List.of(),"UNKNOWN","VALIDATION_UNKNOWN","验证结果未知，请查询原请求后恢复");}
        Outcome result=outcome;
        try {tx(()->{complete(owner,result);return null;});}
        catch(RuntimeException failure){
            boolean denied=failure instanceof BizException b && (b.getCode()==2001 || b.getCode()==2003 || b.getCode()==2004);
            recordInterrupted(owner,denied?"DENIED":"UNKNOWN",denied?"AUTHORIZATION_CHANGED":"COMMIT_UNKNOWN",
                    denied?"授权已变化，本次候选未生效":"提交结果未知，请查询原请求");
            throw failure;
        }
        access.read("pay:config");return view(requests.selectById(owner.getId()));
    }
    private void complete(MerchantPayConfigRequest owner,Outcome outcome){
        access.write("pay:config");
        var cfg=configMapper.lockByMerchant(tenant());var r=requests.lock(tenant(),owner.getId());
        if(r==null || !Objects.equals(r.getOwnerToken(),owner.getOwnerToken()) || !"VERIFYING".equals(r.getState()))return;
        if(!current(cfg,r)){finish(r,"STALE","CONFIG_CHANGED","配置已被更新，请重新查看",true);return;}
        if("SUCCEEDED".equals(outcome.state()) && outcome.certs().stream().noneMatch(c->!c.effectiveAt().isAfter(now()) && c.expireAt().isAfter(now())))
            outcome=new Outcome(List.of(),"FAILED","INVALID_CERT","配置检查未通过（INVALID_CERT），请重新获取有效证书");
        if("SUCCEEDED".equals(outcome.state())){
            if(cfg.getActiveVersion()>0){
                r.setPreviousActiveVersion(cfg.getActiveVersion());r.setPreviousAppid(cfg.getAppid());r.setPreviousMchId(cfg.getMchId());
                r.setPreviousApiV3KeyEnc(cfg.getApiV3KeyEnc());
            }
            cfg.setAppid(r.getCandidateAppid());cfg.setMchId(r.getCandidateMchId());cfg.setCertSerialNo(r.getCandidateCertSerialNo());
            cfg.setApiV3KeyEnc(r.getCandidateApiV3KeyEnc());cfg.setPrivateKeyEnc(r.getCandidatePrivateKeyEnc());
            cfg.setActiveVersion(r.getTargetVersion());cfg.setValidationSource(r.getValidationSource());cfg.setStatus(1);
            cfg.setVerifiedAt(now());cfg.setFailReason(null);
            LocalDateTime earliest=null;
            for(var item:outcome.certs()){
                var cert=new WxpayPlatformCert();cert.setId(ids.nextId());cert.setMerchantId(tenant());cert.setSerialNo(item.serialNo());
                cert.setCertPem(item.pem());cert.setEffectiveAt(item.effectiveAt());cert.setExpireAt(item.expireAt());cert.setStatus(1);
                certMapper.upsert(cert);
                if(earliest==null || item.expireAt().isBefore(earliest))earliest=item.expireAt();
            }
            cfg.setCertExpireAt(earliest);configMapper.updateById(cfg);
        } else if(cfg.getActiveVersion()==0){
            cfg.setStatus("FAILED".equals(outcome.state())?2:0);cfg.setValidationSource(r.getValidationSource());cfg.setFailReason(outcome.text());configMapper.updateById(cfg);
        }
        finish(r,outcome.state(),outcome.code(),outcome.text(),TERMINAL.contains(outcome.state()));
    }
    /** Narrow system bookkeeping: never updates active credentials, certificates or a newer owner. */
    private void recordInterrupted(MerchantPayConfigRequest owner,String state,String code,String message){
        tx(()->{var r=requests.lock(tenant(),owner.getId());
            if(r!=null && "VERIFYING".equals(r.getState()) && Objects.equals(r.getOwnerToken(),owner.getOwnerToken()))
                finish(r,state,code,message,TERMINAL.contains(state));
            return null;
        });
    }
    private void finish(MerchantPayConfigRequest r,String state,String code,String message,boolean terminal){
        r.setState(state);r.setReasonCode(code);r.setReasonText(message);
        r.setCompletedAt(terminal?now():null);
        if(terminal){r.setCandidateApiV3KeyEnc(null);r.setCandidatePrivateKeyEnc(null);}
        r.setResultJson(terminal?encode(operation(r,null)):null);requests.updateById(r);audit(r,state);
    }
    private void audit(MerchantPayConfigRequest r,String event){
        var log=new AdminOperationLog();log.setId(ids.nextId());log.setMerchantId(tenant());log.setUserId(r.getActorId());
        log.setModule("pay");log.setAction("config_"+event.toLowerCase(Locale.ROOT));log.setTargetType("pay_config_request");log.setTargetId(r.getId());
        log.setAfterJson(encode(Map.of("requestId",r.getRequestId(),"operation",r.getOperation(),"targetVersion",r.getTargetVersion(),
                "state",r.getState(),"attempt",r.getAttempt(),"reasonCode",Objects.toString(r.getReasonCode(),""))));logs.insert(log);
    }
    private boolean current(MerchantPayConfig cfg,MerchantPayConfigRequest r){
        return cfg!=null && Objects.equals(cfg.getId(),r.getConfigId()) && Objects.equals(cfg.getMerchantId(),r.getMerchantId())
                && Objects.equals(cfg.getVersion(),r.getTargetVersion()) && Objects.equals(cfg.getLatestRequestId(),r.getId());
    }
    private PayConfigVO view(MerchantPayConfigRequest r){
        var cfg=configMapper.findByMerchant(tenant());
        var latest=cfg==null||cfg.getLatestRequestId()==null?null:requests.selectById(cfg.getLatestRequestId());
        LatestOperation last=null;
        if(latest!=null){boolean mine=Objects.equals(latest.getActorId(),UserContext.getUserId());var op=operation(latest,cfg);
            last=new LatestOperation(op.operation(),op.state(),op.targetVersion(),op.startedAt(),op.completedAt(),op.reasonCode(),op.reasonText(),mine,mine?op.requestId():null,mine&&op.canResume());}
        if(cfg==null)return new PayConfigVO(null,null,null,null,null,0,null,"尚未配置支付参数",false,false,false,0,0,"LEGACY_UNVERIFIED",null,r==null?null:operation(r,null));
        return new PayConfigVO(mask(cfg.getMchId()),cfg.getAppid(),cfg.getCertSerialNo(),cfg.getCertExpireAt(),
                Objects.toString(publicBaseUrl,"")+"/pay/notify/"+cfg.getNotifyToken(),cfg.getStatus(),cfg.getVerifiedAt(),safeConfigReason(cfg),
                cfg.getApiV3KeyEnc()!=null,cfg.getPrivateKeyEnc()!=null,cfg.getCertExpireAt()!=null&&cfg.getCertExpireAt().isBefore(now().plusDays(30)),
                cfg.getVersion(),cfg.getActiveVersion(),cfg.getValidationSource(),last,r==null?null:operation(r,cfg));
    }
    private OperationVO operation(MerchantPayConfigRequest r,MerchantPayConfig cfg){
        String state=r.getState(),code=r.getReasonCode(),message=r.getReasonText();
        boolean pending=!TERMINAL.contains(state);
        if(pending && cfg!=null && !current(cfg,r)){state="STALE";code="CONFIG_CHANGED";message="配置已被更新，请重新查看";}
        else if("VERIFYING".equals(state) && r.getLeaseUntil()!=null && !r.getLeaseUntil().isAfter(now())){state="UNKNOWN";code="LEASE_EXPIRED";message="验证未及时完成，请查询后恢复原请求";}
        boolean canResume="UNKNOWN".equals(state) && cfg!=null && current(cfg,r) && Objects.equals(r.getActorId(),UserContext.getUserId());
        return new OperationVO(r.getRequestId(),r.getOperation(),state,r.getExpectedVersion(),r.getTargetVersion(),r.getValidationSource(),
                r.getAttempt(),epoch(r.getStartedAt()),epoch(r.getLeaseUntil()),epoch(r.getCompletedAt()),code,message,canResume);
    }
    /** Trusted payment path; no employee action requirement is added here. */
    public MerchantPayConfig requirePayable(){
        if(partnerRoutes!=null)return partnerRoutes.current(false);
        var cfg=configMapper.findByMerchant(tenant());
        if(cfg==null || !Integer.valueOf(1).equals(cfg.getStatus()))throw new BizException(ResultCode.PAY_CONFIG_INVALID);
        return cfg;
    }
    /** Short final payment transaction only: prevent active credentials changing before commit. */
    public MerchantPayConfig requirePayableForPreparation(){
        if(partnerRoutes!=null)return partnerRoutes.current(true);
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Payment signing requires an actual transaction");
        var cfg=configMapper.shareByMerchant(tenant());
        if(cfg==null || !Integer.valueOf(1).equals(cfg.getStatus()))throw new BizException(ResultCode.PAY_CONFIG_INVALID);
        return cfg;
    }
    public MerchantPayConfig forOriginalPayment(PaymentOrder payment){
        if("PARTNER".equals(payment.getPaymentMode()))return partnerRoutes.original(payment);
        var cfg=configMapper.findByMerchant(tenant());
        if(cfg==null||!Integer.valueOf(1).equals(cfg.getStatus()))throw new BizException(ResultCode.PAY_CONFIG_INVALID);
        PaymentRouting.requireMatch(payment,cfg);return cfg;
    }
    private SaveRequest normalize(SaveRequest r){
        if(r==null)throw new BizException(ResultCode.PARAM_MISSING,"请填写支付配置");
        validateId(r.requestId());validateVersion(r.expectedVersion());
        String app=trim(r.appid()),mch=trim(r.mchId()),serial=trim(r.certSerialNo()),key=r.apiV3Key(),pem=trim(r.privateKeyPem());
        if(app.isBlank() || mch.isBlank() || serial.isBlank() || pem.isBlank())throw new BizException(ResultCode.PARAM_MISSING,"商户号、AppID、证书序列号和私钥必填");
        if(!app.matches("[A-Za-z0-9_-]{1,64}") || !mch.matches("[0-9]{5,32}") || !serial.matches("[A-Za-z0-9_-]{1,64}"))throw new BizException(ResultCode.PARAM_ERROR,"请填写完整商户号、AppID和证书序列号，不能使用脱敏值");
        if(key==null || !key.matches("[\\x21-\\x7e]{32}"))throw new BizException(ResultCode.PARAM_ERROR,"APIv3 密钥必须是 32 位 ASCII 字符");
        if(pem.getBytes(StandardCharsets.UTF_8).length>4000)throw new BizException(ResultCode.PARAM_ERROR,"私钥内容过长");
        try{WxPayRequestSigner.loadPrivateKey(pem);}catch(RuntimeException bad){throw new BizException(ResultCode.PARAM_ERROR,"商户 RSA 私钥格式无效");}
        return new SaveRequest(app,mch,key,pem,serial,r.confirmPassword(),r.requestId(),r.expectedVersion());
    }
    private void requirePassword(String password){
        var u=users.selectById(UserContext.getUserId());
        if(password==null || password.isBlank())throw new BizException(ResultCode.PARAM_MISSING,"请再次输入当前登录密码");
        if(u==null || u.getPasswordHash()==null || !passwords.matches(password,u.getPasswordHash()))throw new BizException(ResultCode.UNAUTHORIZED,"密码不正确");
    }
    private void validateId(String id){if(id==null || !id.matches("[A-Za-z0-9_-]{1,64}"))throw new BizException(ResultCode.PARAM_ERROR,"requestId 必须为 1–64 位字母、数字、下划线或短横线");}
    private void validateVersion(Long v){if(v==null || v<0 || v==Long.MAX_VALUE)throw new BizException(ResultCode.PARAM_ERROR,"expectedVersion 必须为有效配置版本");}
    private void validateOperation(String op){if(!Set.of("SAVE","VERIFY").contains(Objects.toString(op,"")))throw new BizException(ResultCode.PARAM_ERROR,"operation 必须是 SAVE 或 VERIFY");}
    private void requireVersion(MerchantPayConfig cfg,long expected){if(!Objects.equals(cfg.getVersion(),expected))throw changed();}
    private BizException changed(){return new BizException(3014,"支付配置已被修改，请刷新后重新确认");}
    private long leaseSeconds(){return Math.max(30L,(long)Math.max(1,timeoutSeconds)*2+15);}
    private String safeConfigReason(MerchantPayConfig cfg){return cfg.getFailReason()==null?null:("LEGACY_UNVERIFIED".equals(cfg.getValidationSource())?"历史配置检查结果未确认，请重新检查或提交配置":cfg.getFailReason());}
    private String safeCode(String c){return Set.of("NETWORK_ERROR","PARSE_ERROR","SYSTEM_ERROR","SYSTEMERROR","SIGN_ERROR","PARAM_ERROR","PARAM_MISSING","DECRYPT_ERROR","EMPTY_CERT","INVALID_CERT","APPID_MCHID_NOT_MATCH","SIGNATURE_ERROR","NO_AUTH","MCH_NOT_EXISTS","INVALID_REQUEST").contains(Objects.toString(c,""))?c:(c!=null && c.matches("HTTP_[45][0-9]{2}")?c:"PROVIDER_ERROR");}
    private String safeReason(String code,boolean unknown){return unknown?"验证结果未知，请查询原请求后恢复":"配置检查未通过（"+code+"），请核对配置后重新提交";}
    private String trim(String s){return s==null?"":s.trim();}
    private String mask(String s){if(s==null)return null;return s.length()<=4?"****":s.substring(0,2)+"*".repeat(s.length()-4)+s.substring(s.length()-2);}
    private String encode(Object obj){try{return json.writeValueAsString(obj);}catch(Exception e){throw new IllegalStateException("安全回执编码失败");}}
    private String digest(Object obj){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(obj).getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException("请求摘要生成失败");}}
    private <T>T tx(Supplier<T> work){var t=new TransactionTemplate(transactions);t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return t.execute(s->work.get());}
    private Long tenant(){return TenantContext.getTenantId();}
    private LocalDateTime now(){return LocalDateTime.now(ZONE);}
    private Long epoch(LocalDateTime t){return t==null?null:t.atZone(ZONE).toInstant().toEpochMilli();}
}
