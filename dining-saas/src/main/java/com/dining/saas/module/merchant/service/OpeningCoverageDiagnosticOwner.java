package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.sql.Connection;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Internal diagnostic owner. No application bean, HTTP route or production authority in A. */
final class OpeningCoverageDiagnosticOwner {
    /** The trusted provider freezes all external evidence before the database transaction begins. */
    interface Authority { Grant freeze(); }
    record Target(String serverUuid,int port,String socket,String dataDirectory,String database,String account) {
        String fingerprint(){return hash(encode(this));}
    }
    record Grant(long actor,long tenant,Set<Long> shops,Target target,VerifiedCoverageEvidence.Permit permit,VerifiedCoverageEvidence.Frozen evidence) {
        Grant {shops=Set.copyOf(shops);}
    }
    private record Principal(CurrentUser instance,Long actor,Long tenant,TokenType type,int token,boolean impersonate,boolean superAdmin,Set<String> permissions,ShopScope scope,String appid,Long member) {
        static Principal capture(){
            var u=UserContext.get();
            if(u==null||u.getTokenType()!=TokenType.ADMIN||u.isImpersonate()||TenantContext.isSkip()||u.getUserId()==null||u.getMerchantId()==null||!Objects.equals(u.getMerchantId(),TenantContext.peekTenantId()))throw error(2001,"COV_IDENTITY_CHANGED");
            return new Principal(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isImpersonate(),u.isSuperAdmin(),Set.copyOf(u.getPermissions()),u.getShopScope(),u.getAppid(),u.getMemberId());
        }
        void check(){if(!equals(capture()))throw error(2001,"COV_IDENTITY_CHANGED");}
    }
    private static final ThreadLocal<Context> ACTIVE=new ThreadLocal<>();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final boolean enabled;
    private final Authority authority;
    OpeningCoverageDiagnosticOwner(JdbcTemplate jdbc,PlatformTransactionManager manager,boolean enabled,Authority authority){
        this.jdbc=jdbc;this.enabled=enabled;this.authority=authority;
        var ownedManager=new OpeningCoverageReadTransaction(Objects.requireNonNull(jdbc.getDataSource()));
        transaction=new TransactionTemplate(ownedManager);transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);transaction.setTimeout(10);
    }
    OpeningCoverageReader.Snapshot read(List<KeyJson> keys){return execute(keys,false);}
    OpeningCoverageReader.Snapshot readDisabled(){if(enabled)throw error(1000,"COV_INVALID_QUERY");return execute(List.of(),true);}
    private OpeningCoverageReader.Snapshot execute(List<KeyJson> original,boolean emptyAllowed){
        Context active=ACTIVE.get();if(active!=null){active.failed=true;throw error(2001,"COV_IDENTITY_CHANGED");}
        if(TransactionSynchronizationManager.isActualTransactionActive())throw error(2001,"COV_IDENTITY_CHANGED");
        List<KeyJson> keys=syntax(original,emptyAllowed);Principal identity=Principal.capture();
        Grant grant;
        try{grant=Objects.requireNonNull(authority).freeze();validateGrant(grant);}
        catch(BizException e){throw e;}catch(RuntimeException e){throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");}
        identity.check();
        if(grant.actor()!=identity.actor||grant.tenant()!=identity.tenant)throw error(2003,"COV_SCOPE_DENIED");
        authorize(grant,identity,keys);
        OpeningCoveragePolicy.verify(); // Resource loading is completed before the transaction.
        var schema=OpeningCoveragePolicy.schema();
        var firstFailure=new java.util.concurrent.atomic.AtomicReference<RuntimeException>();
        var completedContext=new java.util.concurrent.atomic.AtomicReference<Context>();
        try{var result=transaction.execute(status->{
            Context context=new Context(grant,identity,status,schema,emptyAllowed);ACTIVE.set(context);completedContext.set(context);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void suspend(){context.failed=true;}
                @Override public void beforeCommit(boolean readOnly){context.check();}
                @Override public void afterCompletion(int completion){context.close();if(ACTIVE.get()==context)ACTIVE.remove();}
            });
            try{
                context.check();
                Target actual=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
                if(!grant.target.equals(actual))throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");
                context.check();context.validate(keys);
                if(enabled)OpeningCoverageSchema.diagnosticPrivileges(jdbc);
                for(KeyJson key:keys)context.requestParent(key);
                var snapshot=new OpeningCoverageReader(jdbc).read(context,keys);context.check();status.setRollbackOnly();return snapshot;
            }catch(RuntimeException e){context.failed=true;firstFailure.compareAndSet(null,e);throw e;}
        });completedContext.get().finish();return result;}catch(BizException e){throw e;}
        catch(DataAccessException|TransactionException e){if(firstFailure.get() instanceof BizException first)throw first;if(firstFailure.get()==null&&completedContext.get()!=null)completedContext.get().finish();throw error(5000,"COV_STORAGE_UNAVAILABLE");}
        catch(RuntimeException e){throw error(3013,"COV_CONTROL_CORRUPT");}
        finally{Context c=ACTIVE.get();if(c!=null){c.close();ACTIVE.remove();}}
    }
    private void validateGrant(Grant g){
        if(g==null||g.actor<=0||g.tenant<=0||g.target==null||g.permit==null)throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");
        var p=g.permit;
        try{
            sha(p.packageHash());sha(p.targetIdentityHash());
            if(!g.target.fingerprint().equals(p.targetIdentityHash()))throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");
            if(!enabled){if(!"LEGACY_UNREGISTERED".equals(p.mode())||p.registrationHash()!=null||p.environmentId()!=null||p.lineageId()!=null||p.environmentEpoch()!=null)throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");}
            else {
                if(!"PREPARE_READONLY".equals(p.mode()))throw error(3013,"COV_ACTIVATION_NOT_IMPLEMENTED");
                sha(p.protocolFingerprint());
                if(p.registrationHash()!=null){sha(p.registrationHash());uuid(p.environmentId());uuid(p.lineageId());number(p.environmentEpoch());}
                else if(p.environmentId()!=null||p.lineageId()!=null||p.environmentEpoch()!=null)throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");
            }
        }catch(BizException e){if("COV_ACTIVATION_NOT_IMPLEMENTED".equals(e.getMessage()))throw e;throw error(3013,"COV_ENVIRONMENT_UNTRUSTED");}
    }
    private static List<KeyJson> syntax(List<KeyJson> values,boolean emptyAllowed){
        try{
            if(values==null||values.size()>152||(!emptyAllowed&&values.isEmpty()))throw new IllegalArgumentException();
            List<KeyJson> keys=List.copyOf(values);KeyJson prior=null;Set<String> shops=new HashSet<>();String tenant=null;
            for(KeyJson key:keys){validateKey(key);if(prior!=null&&prior.compareTo(key)>=0)throw new IllegalArgumentException();prior=key;
                if(tenant==null)tenant=key.tenant();if(!tenant.equals(key.tenant()))throw new IllegalArgumentException();if("SHOP".equals(key.scopeType()))shops.add(key.scopeId());}
            if(shops.size()>25)throw new IllegalArgumentException();return keys;
        }catch(RuntimeException e){throw error(1000,"COV_INVALID_QUERY");}
    }
    private static void authorize(Grant g,Principal p,List<KeyJson> keys){
        for(KeyJson key:keys){if(number(key.tenant())!=g.tenant)throw error(1000,"COV_INVALID_QUERY");
            if("SHOP".equals(key.scopeType())&&(!g.shops.contains(number(key.scopeId()))||p.scope==null||!p.scope.allows(number(key.scopeId()))))throw error(2003,"COV_SCOPE_DENIED");}
    }
    final class Context {
        final long tenant;final VerifiedCoverageEvidence.Permit permit;final VerifiedCoverageEvidence evidence;
        final com.fasterxml.jackson.databind.JsonNode schema;
        private final Grant grant;private final Principal identity;private final TransactionStatus status;
        private final ConnectionHolder holder;private final Connection connection;private final Thread thread=Thread.currentThread();
        private final long started=System.nanoTime();private final boolean emptyAllowed;private final Set<KeyJson> parents=new HashSet<>();
        private boolean failed,closed,entered;
        private Context(Grant g,Principal p,TransactionStatus status,com.fasterxml.jackson.databind.JsonNode schema,boolean emptyAllowed){
            grant=g;identity=p;tenant=g.tenant;permit=g.permit;evidence=g.evidence;this.status=status;this.schema=schema;this.emptyAllowed=emptyAllowed;
            Object resource=TransactionSynchronizationManager.getResource(jdbc.getDataSource());holder=resource instanceof ConnectionHolder h?h:null;connection=holder==null?null:holder.getConnection();
        }
        void check(){
            try{
                if(failed||closed||thread!=Thread.currentThread()||ACTIVE.get()!=this||status.isCompleted()||status.isRollbackOnly()||!TransactionSynchronizationManager.isActualTransactionActive()
                    ||!TransactionSynchronizationManager.isCurrentTransactionReadOnly()||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_REPEATABLE_READ)
                    ||holder==null||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=holder||holder.getConnection()!=connection||!holder.hasTimeout())throw error(2001,"COV_IDENTITY_CHANGED");
                identity.check();holder.getTimeToLiveInMillis();
                if(System.nanoTime()-started>=10_000_000_000L)throw error(3013,"COV_VALIDATION_LIMIT");
            }catch(RuntimeException e){failed=true;throw e;}
        }
        private void close(){
            closed=true;
            if(holder!=null&&holder.getConnection()!=connection&&connection!=null){failed=true;try{connection.close();}catch(java.sql.SQLException ignored){}}
        }
        private void finish(){
            if(failed||thread!=Thread.currentThread())throw error(2001,"COV_IDENTITY_CHANGED");
            identity.check();if(System.nanoTime()-started>=10_000_000_000L)throw error(3013,"COV_VALIDATION_LIMIT");
        }
        void enter(){check();if(entered){failed=true;throw error(2001,"COV_IDENTITY_CHANGED");}entered=true;}
        void fail(){failed=true;}
        void validate(List<KeyJson> keys){try{check();syntax(keys,emptyAllowed&&!enabled);authorize(grant,identity,keys);}catch(RuntimeException e){failed=true;throw e;}}
        void requestParent(KeyJson key){parent(key,2003,"COV_SCOPE_DENIED");}
        void parent(KeyJson key){parent(key,3013,"COV_CONTROL_CORRUPT");}
        private void parent(KeyJson key,int code,String reason){
            check();if(parents.contains(key))return;
            if(number(key.tenant())!=tenant)throw error(code,reason);
            String sql="SHOP".equals(key.scopeType())?"SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id=?":"SELECT COUNT(*) FROM merchant WHERE id=? AND id=?";
            if(jdbc.queryForObject(sql,Long.class,tenant,number(key.scopeId()))!=1)throw error(code,reason);check();parents.add(key);
        }
    }
    private static BizException error(int code,String reason){return new BizException(code,reason);}
}
