package com.dining.saas.module.pay.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.mini.service.PlatformMiniapp;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.gateway.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;

/** Persist intent before external IO; a lost response must be queried using the original business code. */
@Service
public class PartnerOnboardingService {
    private final JdbcTemplate db;
    private final TenantActionAccess access;
    private final ServiceProviderSettings settings;
    private final PlatformMiniapp platform;
    private final PartnerWxPayClient client;
    private final SecretCipher cipher;
    private final ObjectMapper json;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    public PartnerOnboardingService(JdbcTemplate db,TenantActionAccess access,ServiceProviderSettings settings,
            PlatformMiniapp platform,PartnerWxPayClient client,SecretCipher cipher,ObjectMapper json,IdGenerator ids,PlatformTransactionManager manager){
        this.db=db;this.access=access;this.settings=settings;this.platform=platform;this.client=client;this.cipher=cipher;this.json=json;this.ids=ids;
        tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    public record Draft(long expectedVersion,JsonNode form) {}
    public record Version(long expectedVersion) {}
    public record Upload(String filename,String content) {}
    private record Intent(long tenant,String code,long version,MerchantPayConfig credentials,JsonNode body) {}
    public Map<String,Object> read(){authorize(false);return view(row(false));}
    public Map<String,Object> save(Draft input){
        if(input==null||input.expectedVersion()<0)throw invalid("资料版本无效");
        JsonNode form=PartnerApplicationForm.validate(input.form(),false);
        return transaction(()->{
            authorize(true);parent();var r=row(true);long version=r==null?0:number(r,"version");
            if(input.expectedVersion()!=version)throw changed();
            if(r!=null&&!Set.of("DRAFT","APPLYMENT_STATE_REJECTED","APPLYMENT_STATE_EDITTING").contains(value(r,"applyment_state")))throw invalid("申请已提交，请先查询审核进度");
            byte[] encoded=cipher.encryptString(form.toString());
            if(r==null)db.update("INSERT INTO merchant_pay_onboarding(merchant_id,business_code,version,form_enc,applyment_state,updated_at) VALUES(?,?,1,?,'DRAFT',?)",tenant(),"sp"+ids.nextId(),encoded,now());
            else db.update("UPDATE merchant_pay_onboarding SET version=version+1,form_enc=?,last_error=NULL,updated_at=? WHERE merchant_id=?",encoded,now(),tenant());
            return view(row(false));
        });
    }
    public Map<String,Object> submit(Version input){
        Intent intent=transaction(()->{
            authorize(true);parent();var r=required(row(true));
            if(input==null||input.expectedVersion()!=number(r,"version"))throw changed();
            if(!Set.of("DRAFT","APPLYMENT_STATE_REJECTED","APPLYMENT_STATE_EDITTING").contains(value(r,"applyment_state")))throw invalid("原申请已提交，请查询进度");
            var credentials=settings.credentials(cipher);platform.require(credentials.getAppid(),tenant());
            var form=decode((byte[])r.get("form_enc"));PartnerApplicationForm.validate(form,true);
            PartnerApplicationForm.requireMiniProgramPics(form,settings.requiresMiniProgramPics(tenant()));
            for(String media:PartnerApplicationForm.media(form))if(db.queryForObject("SELECT COUNT(*) FROM merchant_pay_media WHERE merchant_id=? AND media_id=?",Long.class,tenant(),media)!=1)throw invalid("申请材料不属于当前商户，请重新上传");
            String code=value(r,"business_code");var body=PartnerApplicationForm.build(json,form,code,settings,credentials);
            db.update("UPDATE merchant_pay_onboarding SET applyment_state='SUBMITTING',version=version+1,credential_enc=?,last_error=NULL,updated_at=? WHERE merchant_id=?",encrypt(credentials),now(),tenant());
            return new Intent(tenant(),code,number(r,"version")+1,credentials,body);
        });
        try {
            var response=client.call(intent.credentials(),"POST","/v3/applyment4sub/applyment/",intent.body());
            String id=response.path("applyment_id").asText("");if(!id.matches("[0-9]{1,64}"))throw invalid("提交结果未确认，请查询原申请");
            return transaction(()->{authorize(true);parent();var r=required(row(true));match(r,intent);
                // A concurrent query may already have advanced the application; never regress it.
                if("SUBMITTING".equals(value(r,"applyment_state")))db.update("UPDATE merchant_pay_onboarding SET applyment_id=?,applyment_state='QUERY_REQUIRED',version=version+1,updated_at=? WHERE merchant_id=?",id,now(),tenant());
                return view(row(false));});
        }catch(RuntimeException failure){recordUnknown(intent,failure);throw new BizException(3013,"提交结果待核对，请点击查询审核进度；申请编号已保留");}
    }
    public Map<String,Object> refresh(){
        Intent intent=transaction(()->{authorize(true);parent();var r=required(row(true));
            if(r.get("credential_enc")==null)throw invalid("请先提交申请");return new Intent(tenant(),value(r,"business_code"),number(r,"version"),credentials((byte[])r.get("credential_enc")),null);});
        JsonNode response;
        try {response=client.call(intent.credentials(),"GET","/v3/applyment4sub/applyment/business_code/"+PartnerWxPayClient.encode(intent.code()),null);}
        catch(RuntimeException failure){recordUnknown(intent,failure);throw new BizException(3013,"暂未取得可信审核结果，请稍后查询原申请");}
        String state=response.path("applyment_state").asText("");
        if(!Set.of("APPLYMENT_STATE_EDITTING","APPLYMENT_STATE_AUDITING","APPLYMENT_STATE_REJECTED","APPLYMENT_STATE_TO_BE_CONFIRMED","APPLYMENT_STATE_TO_BE_SIGNED","APPLYMENT_STATE_SIGNING","APPLYMENT_STATE_FINISHED","APPLYMENT_STATE_CANCELED").contains(state))throw invalid("未知审核状态，请联系平台核对");
        String sub=response.path("sub_mchid").asText("");String sign=signUrl(response.path("sign_url").asText(""));
        String application=response.path("applyment_id").asText("");
        if(!application.matches("[0-9]{1,64}")||(!sub.isEmpty()&&!sub.matches("[0-9]{5,32}")))throw invalid("审核响应标识无效");
        return transaction(()->{
            authorize(true);parent();var r=required(row(true));match(r,intent);
            // Discard a query started before any newer saved or observed state.
            if(number(r,"version")!=intent.version())return view(r);
            if(r.get("applyment_id")!=null&&!application.equals(value(r,"applyment_id")))throw invalid("审核申请不匹配");
            // Finished is final; an older request cannot replace its beneficiary or regress readiness.
            if("APPLYMENT_STATE_FINISHED".equals(value(r,"applyment_state"))&&(!"APPLYMENT_STATE_FINISHED".equals(state)||!sub.equals(value(r,"sub_mchid"))))return view(r);
            boolean ready="APPLYMENT_STATE_FINISHED".equals(state)&&settings.ready()&&settings.authorized(sub)
                &&settings.getMchId().equals(intent.credentials().getSpMchId())&&settings.getAppid().equals(intent.credentials().getAppid());
            if(ready)platform.require(intent.credentials().getAppid(),tenant());
            Long route=r.get("active_route_id")==null?null:number(r,"active_route_id");
            if(ready&&route==null){
                // A unique owner row serializes concurrent claims across different tenants.
                db.update("INSERT INTO partner_pay_owner(sp_mchid,sub_mchid,merchant_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE merchant_id=merchant_id",intent.credentials().getSpMchId(),sub,tenant());
                long owner=db.queryForObject("SELECT merchant_id FROM partner_pay_owner WHERE sp_mchid=? AND sub_mchid=? FOR UPDATE",Long.class,intent.credentials().getSpMchId(),sub);
                if(owner!=tenant())throw invalid("收款主体已关联其他商户，请联系平台");
                route=ids.nextId();var c=intent.credentials();String token="sp_"+UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","").substring(0,16);
                db.update("INSERT INTO partner_pay_route(id,merchant_id,sp_mchid,sub_mchid,appid,api_v3_key_enc,private_key_enc,cert_serial,wechat_serial,wechat_public_key,notify_token,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",route,tenant(),c.getSpMchId(),sub,c.getAppid(),c.getApiV3KeyEnc(),c.getPrivateKeyEnc(),c.getCertSerialNo(),c.getWechatSerial(),c.getWechatPublicKey(),token,now());
            }
            var feedback=json.createArrayNode();for(var item:response.path("audit_detail")){if(feedback.size()>=30)break;String message=item.path("reject_reason").asText("");feedback.add(message.substring(0,Math.min(message.length(),1000)));}
            db.update("UPDATE merchant_pay_onboarding SET applyment_state=?,applyment_id=?,sub_mchid=?,sign_url=?,feedback_json=?,product_ready=?,active_route_id=?,version=version+1,last_error=NULL,updated_at=? WHERE merchant_id=?",state,application,sub,sign,feedback.toString(),ready?1:0,route,now(),tenant());
            return view(row(false));
        });
    }
    public Map<String,String> upload(Upload input){
        authorize(false);if(input==null||input.content()==null||input.content().length()>7_000_000)throw invalid("图片不能超过5MB");
        byte[] bytes;try{bytes=Base64.getDecoder().decode(input.content());}catch(RuntimeException e){throw invalid("图片内容无效");}
        var c=settings.credentials(cipher);platform.require(c.getAppid(),tenant());
        String media=client.upload(c,bytes);String hash=com.dining.saas.module.dish.service.CatalogCommandStore.hash(Base64.getEncoder().encodeToString(bytes));
        return transaction(()->{authorize(true);db.update("INSERT INTO merchant_pay_media(merchant_id,media_id,sha256,created_at) VALUES(?,?,?,?)",tenant(),media,hash,now());return Map.of("mediaId",media);});
    }
    private void recordUnknown(Intent i,RuntimeException failure){transaction(()->{authorize(true);parent();var r=required(row(true));match(r,i);if("SUBMITTING".equals(value(r,"applyment_state")))db.update("UPDATE merchant_pay_onboarding SET applyment_state='QUERY_REQUIRED',last_error='RESULT_UNKNOWN',updated_at=? WHERE merchant_id=?",now(),tenant());return null;});}
    private void authorize(boolean write){if(UserContext.get()==null||UserContext.get().getTokenType()!=TokenType.ADMIN||TenantContext.isSkip())throw new BizException(ResultCode.FORBIDDEN);if(write)access.write("pay:config");else access.read("pay:config");}
    private void parent(){if(db.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",tenant()).size()!=1)throw new BizException(ResultCode.FORBIDDEN);}
    private Map<String,Object> row(boolean lock){var rows=db.queryForList("SELECT * FROM merchant_pay_onboarding WHERE merchant_id=?"+(lock?" FOR UPDATE":""),tenant());return rows.isEmpty()?null:rows.get(0);}
    private Map<String,Object> view(Map<String,Object> r){
        var out=new LinkedHashMap<String,Object>();out.put("configured",settings.ready());out.put("version",r==null?0:number(r,"version"));out.put("state",r==null?"DRAFT":value(r,"applyment_state"));
        out.put("miniProgramPicsRequired",settings.requiresMiniProgramPics(tenant()));
        out.put("form",r==null?json.createObjectNode():decode((byte[])r.get("form_enc")));out.put("businessCode",r==null?null:r.get("business_code"));out.put("signUrl",r==null?null:r.get("sign_url"));
        out.put("subMchid",r==null?null:r.get("sub_mchid"));out.put("productReady",r!=null&&number(r,"product_ready")==1&&settings.ready()&&settings.authorized(value(r,"sub_mchid")));
        out.put("feedback",r==null||r.get("feedback_json")==null?json.createArrayNode():parse(value(r,"feedback_json")));out.put("lastError",r==null?null:r.get("last_error"));return out;
    }
    public static String signUrl(String value){if(value.isBlank())return null;try{var uri=java.net.URI.create(value);if("https".equals(uri.getScheme())&&Set.of("pay.weixin.qq.com","pay.wechatpay.cn").contains(uri.getHost())&&uri.getUserInfo()==null&&uri.getPort()==-1)return value;}catch(RuntimeException ignored){}throw invalid("签约链接未通过核验");}
    private void match(Map<String,Object> r,Intent i){if(i.tenant()!=tenant()||!i.code().equals(value(r,"business_code")))throw changed();}
    private Map<String,Object> required(Map<String,Object> r){if(r==null)throw invalid("请先保存开通资料");return r;}
    private byte[] encrypt(MerchantPayConfig c){try{return cipher.encryptString(json.writeValueAsString(c));}catch(Exception e){throw new IllegalStateException("Credential snapshot unavailable",e);}}
    private MerchantPayConfig credentials(byte[] bytes){try{return json.readValue(cipher.decryptToString(bytes),MerchantPayConfig.class);}catch(Exception e){throw new IllegalStateException("Credential snapshot unavailable",e);}}
    private JsonNode decode(byte[] bytes){return parse(cipher.decryptToString(bytes));}
    private JsonNode parse(String text){try{return json.readTree(text);}catch(Exception e){throw new IllegalStateException("Stored application unavailable",e);}}
    private <T>T transaction(Supplier<T> action){return tx.execute(status->action.get());}
    private long tenant(){return TenantContext.getTenantId();}
    private static long number(Map<String,Object> r,String k){Object v=r.get(k);return v instanceof Boolean b?(b?1:0):v==null?0:((Number)v).longValue();}
    private static String value(Map<String,Object> r,String k){return Objects.toString(r.get(k),"");}
    private static LocalDateTime now(){return LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));}
    private static BizException invalid(String s){return new BizException(ResultCode.PARAM_ERROR,s);}
    private static BizException changed(){return new BizException(3014,"资料已更新，请重新读取后提交");}
}
