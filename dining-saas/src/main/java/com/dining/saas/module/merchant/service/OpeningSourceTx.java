package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import static com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion;

/** Explicit source tail for an authorized transaction. It never obtains business locks. */
@Component
public final class OpeningSourceTx {
    private static final Set<String> TENANT_DOMAINS=Set.of("SERVICE","STAFF","PAYMENT","APP");
    private static final Set<String> SHOP_DOMAINS=Set.of("SHOP","CALENDAR","MENU","TABLE","OWNER","FULFILLMENT","MATERIAL");
    private static final Comparator<Key> ORDER=Comparator.comparingLong(Key::tenant).thenComparing(Key::scopeType)
            .thenComparingLong(Key::scopeId).thenComparing(Key::domain);
    private final JdbcTemplate jdbc;
    private final Object resourceKey=new Object();
    public OpeningSourceTx(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public record Key(long tenant,String scopeType,long scopeId,String domain){
        public Key {
            if(tenant<=0||scopeId<=0||!("TENANT".equals(scopeType)&&scopeId==tenant&&TENANT_DOMAINS.contains(domain)
                    ||"SHOP".equals(scopeType)&&SHOP_DOMAINS.contains(domain)))throw new IllegalArgumentException("Invalid trusted source key");
        }
        public static Key shop(long tenant,long shop,String domain){return new Key(tenant,"SHOP",shop,domain);}
    }
    public record Finished(List<SourceVersion> before,List<SourceVersion> after,long at) {
        public Finished {before=List.copyOf(before);after=List.copyOf(after);}
    }
    private enum Stage {COLLECTING,FINALIZING,FINALIZED,FAILED,COMPLETED}

    /** Only a private writer owner can retain this snapshot; wire vectors cannot construct it. */
    static final class CapturedSourceContext {
        private final Capture owner;
        private final NavigableMap<Key,SourceRow> rows;
        private CapturedSourceContext(Capture owner,NavigableMap<Key,SourceRow> rows){
            this.owner=owner;this.rows=Collections.unmodifiableNavigableMap(new TreeMap<>(rows));
        }
        List<SourceVersion> legacyV1(){return rows.entrySet().stream().map(e->version(e.getKey(),e.getValue()==null?null:e.getValue().revision())).toList();}
    }
    private enum CaptureStage {CAPTURING,BUSINESS,VERIFYING,SEALED,SOURCES,FINISHED,FAILED,COMPLETED}
    private final class Capture {
        final Object identity,connection;final java.sql.Connection physical;final Thread thread=Thread.currentThread();
        final long tenant,started=System.nanoTime();
        CaptureStage stage=CaptureStage.CAPTURING;CapturedSourceContext context;
        Capture(Object identity,long tenant){
            this.identity=Objects.requireNonNull(identity);this.tenant=tenant;
            connection=TransactionSynchronizationManager.getResource(jdbc.getDataSource());
            physical=connection instanceof org.springframework.jdbc.datasource.ConnectionHolder h?h.getConnection():null;
        }
        IllegalStateException invalid(String message){stage=CaptureStage.FAILED;return new IllegalStateException(message);}
        void active(){
            if(Thread.currentThread()!=thread||!TransactionSynchronizationManager.isActualTransactionActive()
                    ||TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                    ||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED)
                    ||TransactionSynchronizationManager.getResource(resourceKey)!=this
                    ||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=connection
                    ||!(connection instanceof org.springframework.jdbc.datasource.ConnectionHolder h)||h.getConnection()!=physical||!h.hasTimeout())
                throw invalid("Captured source belongs to another owner transaction or connection");
            if(!Objects.equals(TenantContext.peekTenantId(),tenant)){stage=CaptureStage.FAILED;throw new BizException(ResultCode.UNAUTHORIZED,"保存身份已变化");}
            try{h.getTimeToLiveInMillis();}catch(RuntimeException e){stage=CaptureStage.FAILED;throw e;}
            if(System.nanoTime()-started>=10_000_000_000L||stage==CaptureStage.FAILED||stage==CaptureStage.COMPLETED)
                throw invalid("Captured source is failed or expired");
        }
        void at(CaptureStage wanted){active();if(stage!=wanted)throw invalid("Captured source phase is invalid");}
    }
    /** LEGACY source capture only; the deployment lease is checked by the enclosing entry owner. */
    CapturedSourceContext captureLegacy(Object owner,long tenant,Set<Key> potential){
        requireTransaction(tenant);var keys=new TreeSet<Key>(ORDER);keys.addAll(potential);
        Object existing=TransactionSynchronizationManager.getResource(resourceKey);
        if(existing instanceof OpeningSourceTx.Plan p)throw p.invalid("A captured writer cannot inherit a raw source plan");
        if(existing instanceof OpeningSourceTx.Capture c){
            c.at(CaptureStage.BUSINESS);
            if(c.identity!=owner||c.tenant!=tenant||!c.context.rows.navigableKeySet().equals(keys))throw c.invalid("Source capture cannot be replaced or expanded");
            return c.context;
        }
        var c=new Capture(owner,tenant);TransactionSynchronizationManager.bindResource(resourceKey,c);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){c.stage=CaptureStage.FAILED;TransactionSynchronizationManager.unbindResource(resourceKey);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(resourceKey,c);}
            @Override public void beforeCommit(boolean readOnly){c.at(CaptureStage.FINISHED);if(readOnly)throw c.invalid("Captured writer cannot commit read only");}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(resourceKey)==c)TransactionSynchronizationManager.unbindResource(resourceKey);c.stage=CaptureStage.COMPLETED;}
        });
        try{
            c.at(CaptureStage.CAPTURING);if(keys.isEmpty()||keys.stream().anyMatch(k->k.tenant()!=tenant))throw c.invalid("Invalid captured source keys");
            var rows=new TreeMap<Key,SourceRow>(ORDER);
            for(var key:keys){rows.put(key,sourceRow(key,""));c.at(CaptureStage.CAPTURING);}
            c.context=new CapturedSourceContext(c,rows);c.stage=CaptureStage.BUSINESS;return c.context;
        }catch(RuntimeException e){c.stage=CaptureStage.FAILED;throw e;}
    }
    private Capture captured(Object owner,CapturedSourceContext context){
        Objects.requireNonNull(context);var c=context.owner;c.active();
        if(c.identity!=owner||c.context!=context)throw c.invalid("Source capture belongs to another owner");return c;
    }
    /** A new-parent witness cannot adopt a source that appeared between history checks and capture. */
    void requireCapturedAbsent(Object owner,CapturedSourceContext context,Set<Key> newKeys){
        var c=captured(owner,context);c.at(CaptureStage.BUSINESS);
        if(!context.rows.keySet().containsAll(newKeys))throw c.invalid("New-parent keys exceed the capture");
        if(newKeys.stream().anyMatch(k->context.rows.get(k)!=null)){c.stage=CaptureStage.FAILED;throw OpeningProfileStore.corrupt();}
    }
    /** Called only after the owner's complete business fresh reads and before it seals. */
    void verifyCaptured(Object owner,CapturedSourceContext context){
        var c=captured(owner,context);c.at(CaptureStage.BUSINESS);c.stage=CaptureStage.VERIFYING;
        try{
            for(var entry:context.rows.entrySet()){
                var actual=sourceRow(entry.getKey(),"");c.at(CaptureStage.VERIFYING);compareCaptured(entry.getValue(),actual);
            }
            c.stage=CaptureStage.SEALED;
        }catch(RuntimeException e){c.stage=CaptureStage.FAILED;throw e;}
    }
    Finished finishCaptured(Object owner,CapturedSourceContext context,Set<Key> advancing,long at){
        var c=captured(owner,context);c.at(CaptureStage.SEALED);var advance=new TreeSet<Key>(ORDER);advance.addAll(advancing);
        try{
            if(at<0||!context.rows.keySet().containsAll(advance))throw c.invalid("Source advance exceeds its captured keys");
            var date=OpeningProfileStore.date(at);c.stage=CaptureStage.SOURCES;
            var locked=new TreeMap<Key,SourceRow>(ORDER);
            // Acquire every source lock before inspecting any row or issuing the first source write.
            for(var key:context.rows.keySet()){
                locked.put(key,rawSourceRow(key,advance.contains(key)?" FOR UPDATE":" FOR SHARE"));c.at(CaptureStage.SOURCES);
            }
            for(var entry:locked.entrySet()){
                validateSourceRow(entry.getValue());
                compareCaptured(context.rows.get(entry.getKey()),entry.getValue());
                if(advance.contains(entry.getKey())&&entry.getValue()!=null&&entry.getValue().revision()==Long.MAX_VALUE-1)throw conflict();
            }
            var expected=new TreeMap<>(locked);
            for(var key:advance){
                var old=locked.get(key);int count;
                if(old==null)count=jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,?,?,?,1,?)",c.tenant,key.scopeType(),key.scopeId(),key.domain(),date);
                else count=jdbc.update("UPDATE opening_source_revision SET revision=revision+1,updated_at=? WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=? AND revision=? AND updated_at=?",date,c.tenant,key.scopeType(),key.scopeId(),key.domain(),old.revision(),old.updatedAt());
                c.at(CaptureStage.SOURCES);if(count!=1)throw conflict();expected.put(key,new SourceRow(old==null?1:old.revision()+1,date));
            }
            var actual=new ArrayList<SourceVersion>();
            for(var key:context.rows.keySet()){
                var row=sourceRow(key,"");c.at(CaptureStage.SOURCES);
                if(expected.get(key)==null&&row!=null)throw conflict();
                if(!Objects.equals(expected.get(key),row))throw OpeningProfileStore.corrupt();actual.add(version(key,row==null?null:row.revision()));
            }
            c.stage=CaptureStage.FINISHED;return new Finished(context.legacyV1(),actual,at);
        }catch(RuntimeException e){c.stage=CaptureStage.FAILED;throw e;}
    }
    private static void compareCaptured(SourceRow before,SourceRow actual){
        if(before!=null&&actual==null)throw OpeningProfileStore.corrupt();
        if(before==null){if(actual!=null)throw conflict();return;}
        if(before.revision()!=actual.revision())throw conflict();
        if(!before.updatedAt().equals(actual.updatedAt()))throw OpeningProfileStore.corrupt();
    }

    public List<SourceVersion> read(long tenant,long shop,List<String> domains,boolean enabled){
        Object active=TransactionSynchronizationManager.getResource(resourceKey);
        if(active instanceof OpeningSourceTx.Capture c){c.active();if(c.stage!=CaptureStage.BUSINESS)throw c.invalid("Read after captured source sealing");}
        if(active instanceof OpeningSourceTx.Plan p && p.stage!=Stage.COLLECTING)throw p.invalid("Read after source finalization");
        var keys=new TreeSet<Key>(ORDER);
        for(String domain:domains){String[] parts=domain.split("\\.",-1);if(parts.length!=2)throw new IllegalArgumentException("Invalid source domain");keys.add(new Key(tenant,parts[0],"TENANT".equals(parts[0])?tenant:shop,parts[1]));}
        return keys.stream().map(key->version(key,enabled?revision(key,""):null)).toList();
    }
    public Plan plan(long tenant){
        Object old=TransactionSynchronizationManager.getResource(resourceKey);
        if(old instanceof OpeningSourceTx.Capture c)throw c.invalid("A raw source plan cannot replace a capture");
        if(old instanceof OpeningSourceTx.Plan p){p.collecting();if(p.tenant!=tenant)throw p.invalid("Mixed source tenants");return p;}
        requireTransaction(tenant);
        Plan p=new Plan(tenant,TransactionSynchronizationManager.getResource(jdbc.getDataSource()));
        if(p.connection==null)throw new IllegalStateException("Source plan needs a bound JDBC transaction");
        TransactionSynchronizationManager.bindResource(resourceKey,p);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){if(TransactionSynchronizationManager.getResource(resourceKey)==p)TransactionSynchronizationManager.unbindResource(resourceKey);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(resourceKey,p);}
            @Override public void beforeCommit(boolean readOnly){
                p.transactionActive();
                if(!Objects.equals(TenantContext.peekTenantId(),tenant)){p.stage=Stage.FAILED;throw new BizException(ResultCode.UNAUTHORIZED,"保存身份已变化");}
                if(readOnly||p.stage!=Stage.FINALIZED)throw p.invalid("Source plan was not finalized");
            }
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(resourceKey)==p)TransactionSynchronizationManager.unbindResource(resourceKey);p.stage=Stage.COMPLETED;}
        });
        return p;
    }
    /** A writer's private post-state determines the complete allowed key set, not its callback. */
    public void finishAdvancingOnly(long tenant,Set<Key> allowed,long at){
        var exact=Set.copyOf(allowed);Object existing=TransactionSynchronizationManager.getResource(resourceKey);
        if(existing instanceof OpeningSourceTx.Capture c)throw c.invalid("Captured source requires its closed tail");
        if(exact.isEmpty()){
            if(existing instanceof OpeningSourceTx.Plan p)throw p.invalid("No source plan is allowed for this command");
            return;
        }
        var p=plan(tenant);p.collecting();
        if(!p.expected.isEmpty()||!exact.containsAll(p.advance))throw p.invalid("Source plan exceeds the authorized writer keys");
        for(var k:exact)p.advance(k);p.finish(at);
    }
    /** Closed CHECK/MATERIAL tail: exact keys and actual source-only post-state validation. */
    Finished finishFencedOnly(long tenant,List<SourceVersion> captured,Set<Key> advancing,long at){
        Object existing=TransactionSynchronizationManager.getResource(resourceKey);
        if(existing instanceof OpeningSourceTx.Plan prior)throw prior.invalid("Exact source tail cannot inherit a plan");
        var expected=List.copyOf(captured);var allowed=Set.copyOf(advancing);var p=plan(tenant);
        try{
            p.fence(expected);
            if(expected.isEmpty()||!expected.equals(List.copyOf(p.expected.values()))||!p.expected.keySet().containsAll(allowed))throw p.invalid("Exact source keys are invalid");
            for(var key:allowed)p.advance(key);
            if(at<0)throw p.invalid("Invalid source capture time");p.stage=Stage.FINALIZING;
            var before=new LinkedHashMap<Key,SourceRow>();
            for(var key:p.expected.keySet()){
                var row=sourceRow(key,allowed.contains(key)?" FOR UPDATE":" FOR SHARE");p.finalizing();
                var prior=p.expected.get(key);if(prior.revision()!=null&&row==null)throw OpeningProfileStore.corrupt();
                if(!prior.equals(version(key,row==null?null:row.revision())))throw conflict();
                if(allowed.contains(key)&&row!=null&&row.revision()==Long.MAX_VALUE-1)throw conflict();before.put(key,row);
            }
            var after=new LinkedHashMap<>(before);var date=OpeningProfileStore.date(at);
            for(var key:p.advance){
                var old=before.get(key);long next=old==null?1:old.revision()+1;int count;
                if(old==null)count=jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,?,?,?,1,?)",tenant,key.scopeType(),key.scopeId(),key.domain(),date);
                else count=jdbc.update("UPDATE opening_source_revision SET revision=revision+1,updated_at=? WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=? AND revision=?",date,tenant,key.scopeType(),key.scopeId(),key.domain(),old.revision());
                p.finalizing();if(count!=1)throw conflict();after.put(key,new SourceRow(next,date));
            }
            var actual=new ArrayList<SourceVersion>();
            for(var key:p.expected.keySet()){
                var observed=sourceRow(key,"");p.finalizing();var wanted=after.get(key);
                if(wanted==null&&observed!=null)throw conflict();
                if(!Objects.equals(wanted,observed))throw OpeningProfileStore.corrupt();
                actual.add(version(key,observed==null?null:observed.revision()));
            }
            p.finalizing();p.stage=Stage.FINALIZED;return new Finished(expected,actual,at);
        }catch(RuntimeException e){p.stage=Stage.FAILED;throw e;}
    }
    private record SourceRow(long revision,java.time.LocalDateTime updatedAt) {}
    private SourceRow sourceRow(Key key,String lock){
        var row=rawSourceRow(key,lock);validateSourceRow(row);return row;
    }
    private static void validateSourceRow(SourceRow row){
        if(row!=null&&(row.revision()<1||row.revision()>=Long.MAX_VALUE||row.updatedAt()==null))throw OpeningProfileStore.corrupt();
    }
    private SourceRow rawSourceRow(Key key,String lock){
        var rows=jdbc.query("SELECT revision,updated_at FROM opening_source_revision WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=?"+lock,
                (r,n)->new SourceRow(r.getLong(1),r.getObject(2,java.time.LocalDateTime.class)),key.tenant(),key.scopeType(),key.scopeId(),key.domain());
        if(rows.size()>1)throw OpeningProfileStore.corrupt();return rows.isEmpty()?null:rows.get(0);
    }
    public final class Plan {
        private final long tenant;
        private final Object connection;
        private final NavigableMap<Key,SourceVersion> expected=new TreeMap<>(ORDER);
        private final NavigableSet<Key> advance=new TreeSet<>(ORDER);
        private Stage stage=Stage.COLLECTING;
        private Plan(long tenant,Object connection){this.tenant=tenant;this.connection=connection;}
        private IllegalStateException invalid(String message){stage=Stage.FAILED;return new IllegalStateException(message);}
        private void transactionActive(){
            if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(resourceKey)!=this
                    ||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=connection)throw invalid("Source plan belongs to another transaction");
        }
        private void active(){
            transactionActive();if(!Objects.equals(TenantContext.peekTenantId(),tenant))throw invalid("Source plan belongs to another tenant");
        }
        private void collecting(){active();if(stage!=Stage.COLLECTING)throw invalid("Source plan is already closed");}
        private void finalizing(){transactionActive();if(stage!=Stage.FINALIZING)throw invalid("Source plan failed during finalization");}
        public Plan fence(List<SourceVersion> sources){
            collecting();
            for(var s:sources){
                Key key;
                try{key=new Key(tenant,s.scopeType(),Long.parseLong(s.scopeId()),s.domain());if(!Long.toString(key.scopeId()).equals(s.scopeId())||!"INCOMPLETE".equals(s.coverage()))throw new IllegalArgumentException();if(s.revision()!=null){long v=Long.parseLong(s.revision());if(v<1||v>=Long.MAX_VALUE||!Long.toString(v).equals(s.revision()))throw new IllegalArgumentException();}}
                catch(RuntimeException e){throw invalid("Invalid captured source vector");}
                var old=expected.putIfAbsent(key,s);if(old!=null&&!old.equals(s))throw invalid("Conflicting captured source vectors");
            }return this;
        }
        /** Caller must have checked and locked each parent shop before registering this key. */
        public Plan advance(Key key){collecting();if(key.tenant()!=tenant)throw invalid("Mixed source tenants");advance.add(key);return this;}
        public Finished finish(long at){
            collecting();if(at<0)throw invalid("Invalid source capture time");stage=Stage.FINALIZING;
            var keys=new TreeSet<Key>(ORDER);keys.addAll(expected.keySet());keys.addAll(advance);
            var before=new LinkedHashMap<Key,Long>();
            for(var key:keys){Long value=revision(key,advance.contains(key)?" FOR UPDATE":" FOR SHARE");finalizing();before.put(key,value);var prior=expected.get(key);
                if(prior!=null){if(prior.revision()!=null&&value==null)throw OpeningProfileStore.corrupt();if(!prior.equals(version(key,value)))throw conflict();}
                if(advance.contains(key)&&value!=null&&value==Long.MAX_VALUE-1)throw conflict();
            }
            var after=new LinkedHashMap<>(before);var date=OpeningProfileStore.date(at);
            for(var key:advance){Long value=before.get(key);int count;
                if(value==null)count=jdbc.update("INSERT INTO opening_source_revision(merchant_id,scope_type,scope_id,domain,revision,updated_at) VALUES(?,?,?,?,1,?)",tenant,key.scopeType(),key.scopeId(),key.domain(),date);
                else count=jdbc.update("UPDATE opening_source_revision SET revision=revision+1,updated_at=? WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=? AND revision=?",date,tenant,key.scopeType(),key.scopeId(),key.domain(),value);
                finalizing();if(count!=1)throw conflict();after.put(key,value==null?1:value+1);
            }
            finalizing();
            stage=Stage.FINALIZED;
            return new Finished(before.entrySet().stream().map(e->version(e.getKey(),e.getValue())).toList(),after.entrySet().stream().map(e->version(e.getKey(),e.getValue())).toList(),at);
        }
    }
    private Long revision(Key key,String lock){
        var rows=jdbc.query("SELECT revision FROM opening_source_revision WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=?"+lock,(r,n)->r.getObject(1,Long.class),key.tenant(),key.scopeType(),key.scopeId(),key.domain());
        if(rows.size()>1)throw OpeningProfileStore.corrupt();if(rows.isEmpty())return null;Long value=rows.get(0);if(value==null||value<1||value>=Long.MAX_VALUE)throw OpeningProfileStore.corrupt();return value;
    }
    private static SourceVersion version(Key key,Long revision){return new SourceVersion(key.scopeType(),Long.toString(key.scopeId()),key.domain(),revision==null?null:Long.toString(revision),"INCOMPLETE");}
    private static void requireTransaction(long tenant){
        if(tenant<=0||!Objects.equals(TenantContext.peekTenantId(),tenant)||!TransactionSynchronizationManager.isActualTransactionActive()
                ||!TransactionSynchronizationManager.isSynchronizationActive()||TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                ||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED))throw new IllegalStateException("Source finalization requires its authorized RC write transaction");
    }
    private static BizException conflict(){return new BizException(3014,"检查依据或来源版本已变化，请重新核对");}
}
