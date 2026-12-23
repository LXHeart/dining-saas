package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import java.util.*;

/** Private SERVICE facts and expected audit, sealed by the platform transaction owner before source SQL. */
@Component
public final class OpeningServiceParticipant {
    public enum Command { BOOTSTRAP, INIT, OPEN, DISABLE, ENABLE, REJECT }
    static final String MERCHANT="id,merchant_no,name,short_name,contact_name,province,city,address,status,plan_code,expire_at,remark";
    private static final String ADMINS="id,merchant_id,shop_id,scope_mode,authorization_version,username,password_hash,real_name,is_super,status,token_version";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PlatformActionAccess access;
    private final boolean enabled,resourcesEnabled;
    private final Object key=new Object();
    static final class Facts {
        final Object connection;final Command command;final String ip,reason;final Runnable fail;
        Long tenant,auditId;boolean sealed,guardPlanned,adminPlanned;Merchant parent;
        Map<String,Object> merchant;
        List<Map<String,Object>> admins;
        JsonNode guard,contracts,packages,grants,shops,bills,logs;
        JsonNode beforeAudit,afterAudit;
        String module,action;
        Facts(Object connection,Command command,String reason,String ip,Runnable fail){this.connection=connection;this.command=command;this.reason=reason;this.ip=ip;this.fail=fail;}
    }
    public OpeningServiceParticipant(JdbcTemplate jdbc,ObjectMapper json,PlatformActionAccess access,
            @Value("${dining.opening.writer-w2-enabled:false}") boolean enabled,
            @Value("${dining.opening.writer-w1a-enabled:false}") boolean resourcesEnabled){
        this.jdbc=jdbc;this.json=json;this.access=access;this.enabled=enabled;this.resourcesEnabled=resourcesEnabled;
    }
    public boolean enabled(){return enabled;}
    @jakarta.annotation.PostConstruct void schema(){if(enabled){if(!resourcesEnabled)throw new IllegalStateException("writer-w2-enabled requires writer-w1a-enabled=true");OpeningWriterSchema.verify(jdbc);}}
    JsonNode lockGuard(long tenant){return tree("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",tenant);}
    void confirmGuard(long tenant,JsonNode locked){if(!locked.equals(tree("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",tenant)))throw new BizException(3014,"权益锁已变化，请重新提交");}
    Facts begin(Command command,String reason,String ip,Runnable fail){
        if(!enabled)throw new IllegalStateException("SERVICE participant disabled");
        var f=new Facts(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),Objects.requireNonNull(command),reason,ip,fail);
        if(f.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("SERVICE participant already bound");
        TransactionSynchronizationManager.bindResource(key,f);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(key,f);}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==f)TransactionSynchronizationManager.unbindResource(key);}
        });return f;
    }
    void capture(Facts f,long tenant,JsonNode locked){
        f.tenant=tenant;f.guard=locked;f.merchant=one("SELECT "+MERCHANT+" FROM merchant WHERE id=?",tenant);
        f.admins=rows("SELECT "+ADMINS+" FROM admin_user WHERE merchant_id=? ORDER BY id",tenant);
        frozen(f);
        int before=((Number)f.merchant.get("status")).intValue();
        switch(f.command){
            case DISABLE,ENABLE,REJECT -> {
                int after=f.command==Command.ENABLE?1:0;
                if(f.command==Command.REJECT){if(before!=2)throw new BizException(3000,"当前商户不在开通流程中");if(f.reason==null||f.reason.isBlank())throw new BizException(1001,"驳回必须填写原因");}
                f.merchant.put("status",(long)after);
                if(f.command!=Command.ENABLE&&f.reason!=null)f.merchant.put("remark",f.reason);
                if(f.command!=Command.REJECT)bump(f.admins);
                f.module=f.command==Command.REJECT?"onboard":"merchant";f.action=f.command.name().toLowerCase(Locale.ROOT);
                f.beforeAudit=json.valueToTree(Map.of("status",before));
                f.afterAudit=json.valueToTree(f.command==Command.REJECT?Map.of("status",after,"reason",f.reason):Map.of("status",after));
            }
            case OPEN,INIT -> {
                if(f.command==Command.OPEN){f.merchant.put("status",1L);bump(f.admins);}
                f.module="onboard";f.action="advance";int step=f.command==Command.OPEN?6:4;
                f.beforeAudit=json.valueToTree(Map.of("step",step));f.afterAudit=json.valueToTree(Map.of("step",Math.min(step+1,6)));
            }
            default -> throw invalid(f,"Bootstrap must register its new parent");
        }
    }
    private void frozen(Facts f){
        long tenant=f.tenant;
        f.contracts=tree("SELECT * FROM merchant_subscription_revision WHERE merchant_id=? ORDER BY id",tenant);
        f.packages=tree("SELECT id,package_code,version,schema_version,status FROM saas_package_version WHERE id IN (SELECT package_version_id FROM merchant_subscription_revision WHERE merchant_id=?) ORDER BY id",tenant);
        f.grants=tree("SELECT * FROM merchant_entitlement_grant WHERE merchant_id=? ORDER BY id",tenant);
        f.shops=tree("SELECT * FROM shop WHERE merchant_id=? ORDER BY id",tenant);
        f.bills=tree("SELECT * FROM platform_bill WHERE merchant_id=? ORDER BY id",tenant);
        f.logs=tree("SELECT * FROM platform_operation_log WHERE merchant_id=? ORDER BY id",tenant);
    }
    void planNewMerchant(Merchant m){if(!enabled)return;var f=business();try{
        if(f.command!=Command.BOOTSTRAP||f.parent!=null||m==null||(m.getId()==null||m.getId()<=0)||!Integer.valueOf(2).equals(m.getStatus())||m.getExpireAt()!=null)throw invalid(f,"Invalid SERVICE bootstrap");
        access.read("merchant:create");f.parent=m;f.merchant=merchantFields(m);
    }catch(RuntimeException e){f.fail.run();throw e;}}
    void acceptNewMerchant(Merchant m){var f=business();try{
        if(f.command!=Command.BOOTSTRAP||f.parent!=m||f.tenant!=null||m.getId()==null||m.getId()<=0)throw invalid(f,"Unplanned SERVICE parent");
        var actual=merchantFields(m);if(!actual.equals(f.merchant))throw invalid(f,"SERVICE parent differs from plan");
        f.tenant=m.getId();f.merchant.put("id",f.tenant);f.admins=new ArrayList<>();f.guard=json.valueToTree(List.of(Map.of("merchant_id",f.tenant,"version",0L)));
        frozen(f);if(!f.contracts.isEmpty()||!f.grants.isEmpty()||!f.shops.isEmpty()||!f.bills.isEmpty()||!f.logs.isEmpty())throw invalid(f,"New SERVICE tenant is not empty");
        f.module="onboard";f.action="create";f.beforeAudit=null;f.afterAudit=json.valueToTree(Map.of("merchantNo",m.getMerchantNo()));
    }catch(RuntimeException e){f.fail.run();throw e;}}
    public void planEmptyGuard(){if(!enabled)return;var f=business();if(f.command!=Command.BOOTSTRAP||f.tenant==null||f.guardPlanned)throw invalid(f,"Invalid SERVICE guard plan");f.guardPlanned=true;}
    public void planInitialAdmin(AdminUser a){if(!enabled)return;var f=business();try{
        if(f.command!=Command.BOOTSTRAP||f.tenant==null||f.adminPlanned||a==null||a.getId()==null||a.getId()<=0||!f.tenant.equals(a.getMerchantId())||a.getShopId()!=null||!"ALL".equals(a.getScopeMode())||!Integer.valueOf(1).equals(a.getIsSuper())||!Integer.valueOf(1).equals(a.getStatus())||!Long.valueOf(0).equals(a.getAuthorizationVersion())||a.getTokenVersion()!=null&&a.getTokenVersion()!=0||a.getUsername()==null||a.getUsername().isBlank()||a.getPasswordHash()==null||a.getPasswordHash().isBlank())throw invalid(f,"Invalid SERVICE initial admin");
        var r=new TreeMap<String,Object>();r.put("id",a.getId());r.put("merchant_id",f.tenant);r.put("shop_id",null);r.put("scope_mode","ALL");r.put("authorization_version",0L);r.put("username",a.getUsername());r.put("password_hash",a.getPasswordHash());r.put("real_name",a.getRealName());r.put("is_super",1L);r.put("status",1L);r.put("token_version",0L);f.admins.add(r);f.adminPlanned=true;
    }catch(RuntimeException e){f.fail.run();throw e;}}
    /** The log service supplies its server-generated ID before inserting; content is checked against the command. */
    public void registerAudit(PlatformOperationLog rec){
        if(!(TransactionSynchronizationManager.getResource(key) instanceof Facts))return;
        var f=business();try{
            if(f.auditId!=null||rec.getId()==null||!Objects.equals(rec.getMerchantId(),f.tenant)||!Objects.equals(rec.getTargetId(),f.tenant)||!"merchant".equals(rec.getTargetType())||!Objects.equals(rec.getUserId(),UserContext.get().getUserId())||!Objects.equals(rec.getModule(),f.module)||!Objects.equals(rec.getAction(),f.action)||!Integer.valueOf(0).equals(rec.getImpersonate())||!Objects.equals(rec.getIp(),f.ip)||rec.getUa()!=null||!Objects.equals(parse(rec.getBeforeJson()),f.beforeAudit)||!Objects.equals(parse(rec.getAfterJson()),f.afterAudit))throw invalid(f,"SERVICE audit differs from command");
            f.auditId=rec.getId();
        }catch(RuntimeException e){f.fail.run();throw e;}
    }
    void seal(Facts f){
        bound(f);if(f.sealed||f.auditId==null)throw invalid(f,"SERVICE command has no completed audit");
        if(f.command==Command.BOOTSTRAP){
            if(!f.guardPlanned||!f.adminPlanned)throw invalid(f,"SERVICE bootstrap is incomplete");
            var g=rows("SELECT merchant_id,version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",f.tenant);
            if(g.size()!=1||!Objects.equals(g.get(0).get("merchant_id"),f.tenant)||!Objects.equals(g.get(0).get("version"),0L)||g.get(0).get("current_subscription_id")!=null)throw changed();
            for(String table:List.of("admin_role","admin_user_role","admin_role_permission","admin_user_shop"))if(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=?",Long.class,f.tenant)!=0)throw changed();
        }else if(!f.guard.equals(tree("SELECT * FROM merchant_entitlement_guard WHERE merchant_id=?",f.tenant)))throw changed();
        if(!f.merchant.equals(one("SELECT "+MERCHANT+" FROM merchant WHERE id=?",f.tenant))||!f.admins.equals(rows("SELECT "+ADMINS+" FROM admin_user WHERE merchant_id=? ORDER BY id",f.tenant)))throw changed();
        if(!f.contracts.equals(tree("SELECT * FROM merchant_subscription_revision WHERE merchant_id=? ORDER BY id",f.tenant))||!f.packages.equals(tree("SELECT id,package_code,version,schema_version,status FROM saas_package_version WHERE id IN (SELECT package_version_id FROM merchant_subscription_revision WHERE merchant_id=?) ORDER BY id",f.tenant))||!f.grants.equals(tree("SELECT * FROM merchant_entitlement_grant WHERE merchant_id=? ORDER BY id",f.tenant))||!f.shops.equals(tree("SELECT * FROM shop WHERE merchant_id=? ORDER BY id",f.tenant))||!f.bills.equals(tree("SELECT * FROM platform_bill WHERE merchant_id=? ORDER BY id",f.tenant)))throw changed();
        var logs=tree("SELECT * FROM platform_operation_log WHERE merchant_id=? AND id<>? ORDER BY id",f.tenant,f.auditId);if(!f.logs.equals(logs))throw changed();
        var audits=jdbc.queryForList("SELECT user_id,module,action,target_type,target_id,merchant_id,impersonate,before_json,after_json,ip,ua FROM platform_operation_log WHERE id=?",f.auditId);
        if(audits.size()!=1)throw changed();var a=audits.get(0);
        if(!Objects.equals(a.get("user_id"),UserContext.get().getUserId())||!Objects.equals(a.get("module"),f.module)||!Objects.equals(a.get("action"),f.action)||!"merchant".equals(a.get("target_type"))||!Objects.equals(a.get("target_id"),f.tenant)||!Objects.equals(a.get("merchant_id"),f.tenant)||((Number)a.get("impersonate")).intValue()!=0||!Objects.equals(parse((String)a.get("before_json")),f.beforeAudit)||!Objects.equals(parse((String)a.get("after_json")),f.afterAudit)||!Objects.equals(a.get("ip"),f.ip)||a.get("ua")!=null)throw changed();
        f.sealed=true;
    }
    Merchant freezeBootstrapResult(Facts f,Object result){
        bound(f);
        if(!f.sealed||!(result instanceof Merchant m)||m!=f.parent||!merchantFields(m).equals(f.merchant))throw invalid(f,"Bootstrap response differs from its private post-state");
        // Merchant contains only scalars and immutable date/time values. No callback-visible alias escapes.
        Merchant copy=new Merchant();org.springframework.beans.BeanUtils.copyProperties(m,copy);
        var dates=jdbc.query("SELECT created_at,updated_at FROM merchant WHERE id=?",(r,n)->new java.time.LocalDateTime[]{r.getObject(1,java.time.LocalDateTime.class),r.getObject(2,java.time.LocalDateTime.class)},f.tenant);
        if(dates.size()!=1)throw changed();copy.setCreatedAt(dates.get(0)[0]);copy.setUpdatedAt(dates.get(0)[1]);return copy;
    }
    private Facts business(){var f=(Facts)TransactionSynchronizationManager.getResource(key);if(f==null)throw new IllegalStateException("Missing SERVICE owner");bound(f);if(f.sealed)throw invalid(f,"SERVICE already sealed");return f;}
    private void bound(Facts f){if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(key)!=f||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=f.connection)throw invalid(f,"SERVICE belongs to another transaction");}
    private IllegalStateException invalid(Facts f,String msg){f.fail.run();return new IllegalStateException(msg);}
    private BizException changed(){return new BizException(3013,"服务来源或操作后态已变化，请刷新后重试");}
    private JsonNode parse(String value){try{return value==null?null:json.readTree(value);}catch(Exception e){throw new BizException(3013,"操作审计格式不正确");}}
    private JsonNode tree(String sql,Object...args){return json.valueToTree(jdbc.queryForList(sql,args));}
    private List<Map<String,Object>> rows(String sql,Object...args){var out=new ArrayList<Map<String,Object>>();for(var row:jdbc.queryForList(sql,args)){var r=new TreeMap<String,Object>();row.forEach((k,v)->r.put(k,v instanceof Number n?n.longValue():v));out.add(r);}return out;}
    private Map<String,Object> one(String sql,Object...args){var r=rows(sql,args);if(r.size()!=1)throw new BizException(3000,"商户不存在");return r.get(0);}
    private static void bump(List<Map<String,Object>> admins){for(var a:admins)for(String k:List.of("token_version","authorization_version"))a.put(k,Math.addExact((Long)a.get(k),1));}
    static Map<String,Object> merchantFields(Merchant m){var r=new TreeMap<String,Object>();r.put("id",m.getId());r.put("merchant_no",m.getMerchantNo());r.put("name",m.getName());r.put("short_name",m.getShortName());r.put("contact_name",m.getContactName());r.put("province",m.getProvince());r.put("city",m.getCity());r.put("address",m.getAddress());r.put("status",m.getStatus()==null?null:m.getStatus().longValue());r.put("plan_code",m.getPlanCode());r.put("expire_at",m.getExpireAt());r.put("remark",m.getRemark());return r;}
}
