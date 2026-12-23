package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.entitlement.model.EntitlementFacts;
import com.dining.saas.module.merchant.service.OpeningWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import java.time.Clock;
import java.util.*;

/** Typed SHOP admission; the legacy generic resource entry stays closed. No external calls. */
@Component @RequiredArgsConstructor
public class ResourceAdmission {
    private final EntitlementAdmission admission;
    private final EntitlementReader reader;
    private final EntitlementEvaluator evaluator;
    private final ShopScopeResolver scopes;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final OpeningWriterTx writer;
    private final Object commandKey=new Object();

    public Context begin(boolean managementWrite){
        var permit=writer.active()?admission.beginExclusive():admission.begin();
        if(!MerchantAccess.permitsOrdinaryIdentity(permit.facts().merchantStatus()))throw new BizException(ResultCode.UNAUTHORIZED,"商户当前不可访问");
        var scope=scopes.lockForWrite();var actor=UserContext.get();
        boolean allowed=actor.hasPermission("account:manage") || !managementWrite && actor.hasPermission("overview:view");
        if(!allowed)throw new BizException(ResultCode.FORBIDDEN,"没有门店管理权限");
        var c=new Context(TenantContext.getTenantId(),actor.getUserId(),scope,permit.facts().merchantStatus(),permit);
        if(writer.active()){
            int tokenVersion=actor.getTokenVersion();
            Identity[] captured={Identity.capture(actor)};
            writer.participant(c.tenant(),()->{
                identity(c,tokenVersion);var live=scopes.resolve(UserContext.get());
                if(!UserContext.get().hasPermission("account:manage")||!live.equals(c.scope()))throw new BizException(ResultCode.FORBIDDEN,"门店管理授权已变化");
                var status=jdbc.query("SELECT status FROM merchant WHERE id=?",(r,n)->r.getObject(1,Integer.class),c.tenant());
                if(status.size()!=1||!MerchantAccess.permitsOrdinaryIdentity(status.get(0)))throw new BizException(ResultCode.UNAUTHORIZED,"商户当前不可访问");
                permit.sealForSourceTail(currentFacts(c,status.get(0)));captured[0]=Identity.capture(UserContext.get());
            },()->{
                identity(c,tokenVersion);
                if(!captured[0].equals(Identity.capture(UserContext.get())))throw new BizException(ResultCode.FORBIDDEN,"门店管理授权已变化");
            });
        }
        return c;
    }
    /** Management reads take guard S first; recovery reads deliberately do not wait for a new intent's guard. */
    public Context beginRead(boolean management,boolean lockGuard){
        long tenant=TenantContext.getTenantId();
        if(lockGuard)jdbc.query("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR SHARE",(r,n)->r.getLong(1),tenant);
        var status=jdbc.query("SELECT status FROM merchant WHERE id=? FOR SHARE",(r,n)->r.getObject(1,Integer.class),tenant);
        if(status.size()!=1 || !MerchantAccess.permitsOrdinaryIdentity(status.get(0)))throw new BizException(ResultCode.UNAUTHORIZED,"商户当前不可访问");
        var scope=scopes.resolve(UserContext.get());var actor=UserContext.get();
        if(!actor.hasPermission("account:manage") && (management || !actor.hasPermission("overview:view")))throw new BizException(ResultCode.FORBIDDEN,"没有门店管理权限");
        return new Context(tenant,actor.getUserId(),scope,status.get(0),null);
    }
    public record Context(long tenant,long actor,ShopScope scope,int merchantStatus,EntitlementAdmission.Permit permit){
        public void requireAll(){if(scope.mode()!=ShopScope.Mode.ALL)throw new BizException(ResultCode.FORBIDDEN,"此操作需要全门店管理范围");}
    }
    /** Re-read inside the already-held guard transaction, including our own inserts/receipts. */
    public EntitlementEvaluator.Evaluation current(Context c){
        return current(c,writer.active()?writer.checkedTime():clock.millis());
    }
    public EntitlementEvaluator.Evaluation current(Context c,long evaluatedAt){
        return evaluator.evaluate(currentFacts(c,c.merchantStatus()),evaluatedAt);
    }
    private EntitlementFacts currentFacts(Context c,int status){
        var g=jdbc.query("SELECT version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",(r,n)->new EntitlementReader.Guard(r.getLong(1),r.getObject(2,Long.class)),c.tenant());
        return reader.loadFacts(c.tenant(),g.isEmpty()?null:g.get(0),status);
    }
    private record Identity(boolean superAdmin,Set<String> permissions,ShopScope scope,boolean impersonate){
        static Identity capture(CurrentUser actor){return new Identity(actor.isSuperAdmin(),Set.copyOf(actor.getPermissions()),actor.getShopScope(),actor.isImpersonate());}
    }
    private static void identity(Context c,int tokenVersion){
        var actor=UserContext.get();
        if(actor==null||actor.getTokenType()!=TokenType.ADMIN||actor.getTokenVersion()!=tokenVersion
                ||!Objects.equals(actor.getUserId(),c.actor())||!Objects.equals(actor.getMerchantId(),c.tenant())
                ||!Objects.equals(TenantContext.peekTenantId(),c.tenant()))throw new BizException(ResultCode.UNAUTHORIZED,"门店操作身份已变化");
    }
    public EntitlementView.Quota quota(Context c){return shop(current(c));}
    /** One successful resource intent per transaction, with final versions bound before any write. */
    public void reserveShopCommand(Context c,long shop,long resourceVersion,long guardVersion){
        c.permit().facts();
        if(TransactionSynchronizationManager.hasResource(commandKey))
            throw new BizException(3013,"同一事务只能执行一项门店资源操作");
        Object marker=new Object();int tokenVersion=UserContext.get().getTokenVersion();
        TransactionSynchronizationManager.bindResource(commandKey,marker);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            public void suspend(){TransactionSynchronizationManager.unbindResource(commandKey);}
            public void resume(){TransactionSynchronizationManager.bindResource(commandKey,marker);}
            public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(commandKey)==marker)TransactionSynchronizationManager.unbindResource(commandKey);}
        });
        writer.beforeSource(()->{
            identity(c,tokenVersion);var actor=UserContext.get();var scope=scopes.resolve(actor);
            if(!actor.hasPermission("account:manage")||!scope.equals(c.scope()))throw new BizException(ResultCode.FORBIDDEN,"门店管理授权已变化");
            scope.require(shop);
            var statuses=jdbc.query("SELECT status FROM merchant WHERE id=?",(r,n)->r.getObject(1,Integer.class),c.tenant());
            if(statuses.size()!=1||!MerchantAccess.permitsOrdinaryIdentity(statuses.get(0)))throw new BizException(ResultCode.UNAUTHORIZED,"商户当前不可访问");
            var guards=jdbc.query("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=?",(r,n)->r.getLong(1),c.tenant());
            var resources=jdbc.query("SELECT resource_version FROM shop WHERE merchant_id=? AND id=?",(r,n)->r.getLong(1),c.tenant(),shop);
            if(guards.size()!=1||guards.get(0)!=guardVersion||resources.size()!=1||resources.get(0)!=resourceVersion)throw new BizException(3013,"门店或权益版本已变化，请核对原请求");
        });

    }

    public static EntitlementView.Quota shop(EntitlementEvaluator.Evaluation evaluation){return evaluation.view().quotas().stream().filter(q->"SHOP".equals(q.resource())).findFirst().orElseThrow(()->new BizException(3013,"门店额度待配置"));}
    public EntitlementView.Quota prepareShopCreate(Context c){
        c.requireAll();c.permit().require(null,"ORDER_CREATE");var q=shop(current(c));requireQuota(q,true);
        long expected=Math.addExact(q.used(),1);
        writer.beforeSource(()->verifyCreatedQuota(current(c),expected));
        if(writer.active())writer.atCommit(()->verifyCreatedQuota(c.permit().current(),expected));
        return new EntitlementView.Quota("SHOP",q.mode(),q.limit(),expected,"LIMITED".equals(q.mode())?Math.max(expected-q.limit(),0):0L,"OPENED_NOT_ARCHIVED","AVAILABLE");
    }
    private static void verifyCreatedQuota(EntitlementEvaluator.Evaluation finalState,long expected){
        finalState.action(null,"ORDER_CREATE").requireAllowed();var finalQuota=shop(finalState);requireQuota(finalQuota,false);
        if(!Objects.equals(expected,finalQuota.used()))throw new BizException(3013,"门店来源或计数发生变化，请核对原请求");
    }
    private static void requireQuota(EntitlementView.Quota q,boolean adding){
        if("DISABLED".equals(q.mode()))throw new BizException(3011,"当前服务未开放门店新增");
        if(!Set.of("LIMITED","UNLIMITED").contains(q.mode()) || !"AVAILABLE".equals(q.countingStatus()) || q.used()==null || !"OPENED_NOT_ARCHIVED".equals(q.countingPolicy()))throw new BizException(3013,"门店额度或来源待核对");
        if("LIMITED".equals(q.mode()) && (q.limit()==null || (adding?q.used()>=q.limit():q.used()>q.limit())))throw new BizException(3012,"门店额度已用完");
    }
}
