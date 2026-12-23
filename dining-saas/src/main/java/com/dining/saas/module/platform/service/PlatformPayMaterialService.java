package com.dining.saas.module.platform.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.mini.service.PlatformMiniapp;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.gateway.PartnerWxPayClient;
import com.dining.saas.module.pay.service.*;
import com.dining.saas.security.PlatformActionAccess;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.*;

/** Platform may prepare store screenshots only, without exposing identity/bank application fields. */
@Service
public class PlatformPayMaterialService {
    private final JdbcTemplate db;
    private final PlatformActionAccess access;
    private final ServiceProviderSettings settings;
    private final PlatformMiniapp platform;
    private final PartnerWxPayClient client;
    private final SecretCipher cipher;
    private final ObjectMapper json;
    private final IdGenerator ids;
    private final PlatformLogService logs;
    private final TransactionTemplate tx;
    public PlatformPayMaterialService(JdbcTemplate db,PlatformActionAccess access,ServiceProviderSettings settings,
            PlatformMiniapp platform,PartnerWxPayClient client,SecretCipher cipher,ObjectMapper json,IdGenerator ids,
            PlatformLogService logs,PlatformTransactionManager manager){
        this.db=db;this.access=access;this.settings=settings;this.platform=platform;this.client=client;
        this.cipher=cipher;this.json=json;this.ids=ids;this.logs=logs;
        tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(10);
    }
    public record Upload(long expectedVersion,String content) {}
    public record Remove(long expectedVersion,String mediaId) {}
    public Map<String,Object> read(long merchant){access.read("merchant:view");merchant(merchant,false);return view(merchant,row(merchant,false));}
    public Map<String,Object> upload(long merchant,Upload input,String ip){
        access.read("merchant:edit");merchant(merchant,false);
        if(input==null||input.content()==null||input.content().length()>7_000_000)throw invalid("请选择5MB以内的JPG或PNG图片");
        var original=row(merchant,false);editable(original,input.expectedVersion());
        if(form(original).path("miniProgramPics").size()>=5)throw invalid("最多5张截图，请先移除不需要的图片");
        byte[] bytes;try{bytes=Base64.getDecoder().decode(input.content());}catch(IllegalArgumentException e){throw invalid("图片内容无效");}
        var credentials=settings.credentials(cipher);platform.require(credentials.getAppid(),merchant);
        String media=client.upload(credentials,bytes);
        return tx.execute(status->{
            merchant(merchant,true);var grant=access.lock("merchant:edit");var row=row(merchant,true);editable(row,input.expectedVersion());
            ObjectNode form=form(row);var pictures=form.withArray("miniProgramPics");
            if(pictures.size()>=5)throw invalid("最多5张截图，请重新读取材料");
            for(var id:pictures)if(media.equals(id.asText()))return view(merchant,row);
            String hash=com.dining.saas.module.dish.service.CatalogCommandStore.hash(Base64.getEncoder().encodeToString(bytes));
            db.update("INSERT INTO merchant_pay_media(merchant_id,media_id,sha256,created_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE sha256=sha256",merchant,media,hash,LocalDateTime.now());
            int before=pictures.size();pictures.add(media);persist(merchant,row,form);
            audit(merchant,"upload",before,pictures.size(),ip);grant.verify();return view(merchant,row(merchant,false));
        });
    }
    public Map<String,Object> remove(long merchant,Remove input,String ip){
        if(input==null||input.mediaId()==null||input.mediaId().isBlank())throw invalid("请选择要移除的截图");
        return tx.execute(status->{
            merchant(merchant,true);var grant=access.lock("merchant:edit");var row=row(merchant,true);editable(row,input.expectedVersion());
            var form=form(row);var pictures=form.withArray("miniProgramPics");int before=pictures.size(),index=-1;
            for(int i=0;i<pictures.size();i++)if(input.mediaId().equals(pictures.get(i).asText()))index=i;
            if(index<0)throw invalid("截图已变化，请重新读取材料");
            pictures.remove(index);persist(merchant,row,form);audit(merchant,"remove",before,pictures.size(),ip);
            grant.verify();return view(merchant,row(merchant,false));
        });
    }
    private void merchant(long id,boolean lock){
        if(id<=0||db.queryForList("SELECT id FROM merchant WHERE id=?"+(lock?" FOR UPDATE":""),id).size()!=1)throw invalid("商户不存在");
    }
    private Map<String,Object> row(long id,boolean lock){var rows=db.queryForList("SELECT * FROM merchant_pay_onboarding WHERE merchant_id=?"+(lock?" FOR UPDATE":""),id);return rows.isEmpty()?null:rows.get(0);}
    private long version(Map<String,Object> row){return row==null?0:((Number)row.get("version")).longValue();}
    private String state(Map<String,Object> row){return row==null?"DRAFT":String.valueOf(row.get("applyment_state"));}
    private boolean editable(Map<String,Object> row){return Set.of("DRAFT","APPLYMENT_STATE_REJECTED","APPLYMENT_STATE_EDITTING").contains(state(row));}
    private void editable(Map<String,Object> row,long expected){
        if(expected<0||expected!=version(row))throw new BizException(4090,"商户资料已变化，请重新读取后再处理截图");
        if(!editable(row))throw invalid("申请已提交，待微信允许修改资料后再补充截图");
    }
    private ObjectNode form(Map<String,Object> row){
        try{return row==null?json.createObjectNode():(ObjectNode)json.readTree(cipher.decryptToString((byte[])row.get("form_enc")));}
        catch(Exception e){throw new IllegalStateException("Stored application unavailable",e);}
    }
    private void persist(long merchant,Map<String,Object> row,ObjectNode form){
        PartnerApplicationForm.validate(form,false);byte[] data=cipher.encryptString(form.toString());
        if(row==null)db.update("INSERT INTO merchant_pay_onboarding(merchant_id,business_code,version,form_enc,applyment_state,updated_at) VALUES(?,?,1,?,'DRAFT',?)",merchant,"sp"+ids.nextId(),data,LocalDateTime.now());
        else db.update("UPDATE merchant_pay_onboarding SET form_enc=?,version=version+1,last_error=NULL,updated_at=? WHERE merchant_id=?",data,LocalDateTime.now(),merchant);
    }
    private Map<String,Object> view(long merchant,Map<String,Object> row){
        return Map.of("merchantId",Long.toString(merchant),"version",version(row),"state",state(row),"editable",editable(row),
            "configured",settings.ready(),"required",settings.requiresMiniProgramPics(merchant),"pictures",form(row).path("miniProgramPics").isArray()?form(row).path("miniProgramPics"):json.createArrayNode());
    }
    private void audit(long merchant,String action,int before,int after,String ip){
        logs.record(null,"pay-material",action,"merchant",merchant,merchant,false,
            logs.json(Map.of("screenshotCount",before)),logs.json(Map.of("screenshotCount",after)),ip,null);
    }
    private BizException invalid(String message){return new BizException(ResultCode.PARAM_ERROR,message);}
}
