package com.dining.saas.module.merchant.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/** Owns the six opt-in writer transactions and their explicit, last-SQL source phase. */
@Component
public final class OpeningWriterTx {
    private final boolean enabled;
    private final TransactionTemplate own,legacyBounded,history;
    private final OpeningSourceTx sources;
    private final OpeningCoverageEntryGate gate;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final com.dining.saas.id.IdGenerator ids;
    private final Object key=new Object(),creationKey=new Object();
    private final ThreadLocal<CreateEntry> creationOwner=new ThreadLocal<>();
    private static final String CREATE_ENTRY="ShopResourceService.create";
    /** Server-owned entries; neither an HTTP value nor a DTO can choose a capability scope. */
    enum Command {
        CREATE(CREATE_ENTRY,"ShopResourceService.request#CREATE",true,"SHOP","CALENDAR","SERVICE"),
        UPDATE("ShopResourceService.update","ShopResourceService.request#UPDATE",false,"SHOP"),
        HOURS("ShopResourceService.saveHours","ShopResourceService.request#HOURS",false,"CALENDAR"),
        ARCHIVE("ShopResourceService.archive","ShopResourceService.request#ARCHIVE",true,"SHOP","SERVICE"),
        RESTORE("ShopResourceService.restore","ShopResourceService.request#RESTORE",true,"SHOP","SERVICE"),
        CALENDAR("ShopCalendarService.save","ShopCalendarService.request",false,"CALENDAR");
        final String entry,history;final boolean all;final Set<String> domains;
        Command(String entry,String history,boolean all,String...domains){this.entry=entry;this.history=history;this.all=all;this.domains=Set.of(domains);}
    }
    private static final class CreateEntry {
        final OpeningLocalConnectionBinding physical;final String entry;final boolean read;final Runnable identity;
        OpeningCreationAccess.Plan legacyCreationPlan;
        boolean failed,finished;
        CreateEntry(OpeningLocalConnectionBinding physical,String entry,boolean read,Runnable identity){this.physical=physical;this.entry=entry;this.read=read;this.identity=identity;}
    }
    static final class RecoverCreation extends RuntimeException {}
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private static final class State {
        final Object connection;
        final OpeningWriterClock time;
        final List<Runnable> checks=new ArrayList<>(),commitChecks=new ArrayList<>();
        final Set<OpeningSourceTx.Key> changed=new HashSet<>();
        Phase phase=Phase.BUSINESS;
        Long tenant;
        boolean failed;
        Runnable seal,identity;
        OpeningSourceTx.CapturedSourceContext captured;
        NewShopWitness creation;
        OpeningCreationAccess.Plan creationPlan;
        State(Object connection,Clock clock){this.connection=connection;this.time=new OpeningWriterClock(clock);}
    }
    private static final String SHOP_FIELDS="id,merchant_id,name,type,contact_phone_enc,province,city,address,status,business_status,opened_at,opened_source,opened_reference,resource_version,created_at,updated_at,archived_at,archive_reason,archived_by,archived_reference";
    private static final class NewShopWitness {
        final long tenant,shop,request,at;final String requestKey,payload;final Map<String,Object> expected;boolean inserted,hoursInserted;
        final List<Map<String,Object>> hours=new ArrayList<>();Map<String,Object> audit;long auditId;
        NewShopWitness(long tenant,long shop,long request,long at,String requestKey,String payload,Map<String,Object> expected){this.tenant=tenant;this.shop=shop;this.request=request;this.at=at;this.requestKey=requestKey;this.payload=payload;this.expected=Collections.unmodifiableMap(new TreeMap<>(expected));}
    }
    public OpeningWriterTx(PlatformTransactionManager manager,OpeningSourceTx sources,JdbcTemplate jdbc,Clock clock,com.dining.saas.id.IdGenerator ids,OpeningCoverageEntryGate gate,
                           @Value("${dining.opening.writer-w1a-enabled:false}") boolean enabled){
        this.enabled=enabled;this.sources=sources;this.jdbc=jdbc;this.clock=clock;this.ids=ids;this.gate=gate;
        own=template(manager,TransactionDefinition.PROPAGATION_REQUIRES_NEW,10);
        legacyBounded=template(manager,TransactionDefinition.PROPAGATION_REQUIRED,10);
        history=template(manager,TransactionDefinition.PROPAGATION_REQUIRES_NEW,10);history.setReadOnly(true);
    }
    private static TransactionTemplate template(PlatformTransactionManager manager,int propagation,int timeout){
        var t=new TransactionTemplate(manager);t.setPropagationBehavior(propagation);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);t.setReadOnly(false);t.setTimeout(timeout);return t;
    }
    @jakarta.annotation.PostConstruct void verifySchema(){if(enabled)OpeningWriterSchema.verify(jdbc);}
    void creationBoundary(){OpeningWriterOwners.entry();if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Creation must own its transaction");}
    <T>T create(Supplier<T> read,Supplier<T> work,Runnable identity){
        return command(Command.CREATE,read,work,identity);
    }
    <T>T command(Command command,Supplier<T> read,Supplier<T> work,Runnable identity){
        OpeningWriterOwners.entry();if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Creation must own its transaction");
        T old=creationHistory(command.entry,read,identity);if(old!=null)return old;
        var lease=gate.requireNewIntent(command.entry);
        try{T result=write(work,lease,command.entry,identity);identity.run();return result;}
        catch(RecoverCreation recovered){T result=creationHistory(command.entry,read,identity);if(result==null)throw OpeningLocalBootstrapProtocol.untrusted();return result;}
    }
    <T>T requestCommand(Command command,Supplier<T> work,Runnable identity){return creationHistory(command.history,work,identity);}
    <T>T legacyCreation(Supplier<T> work,Runnable identity){return creationHistory("ShopResourceService.legacy",work,identity);}
    private <T>T creationHistory(String entry,Supplier<T> work,Runnable identity){
        OpeningWriterOwners.entry();if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Creation history must own its transaction");
        identity.run();var deployment=gate.requireDeployment(entry);
        T result=history.execute(tx->{
            var c=bindCreation(OpeningLocalConnectionBinding.authorization(jdbc,deployment,entry),entry,true,identity,true);
            T value=work.get();finishCreation(c);return value;
        });identity.run();return result;
    }
    void authorizeCreationHistory(){
        var c=creationEntry();try{
            if(!c.read)throw OpeningLocalBootstrapProtocol.untrusted();
            c.physical.authorizeHistory(gate.requireHistoryRead(c.entry));checkCreation(c);
        }catch(RuntimeException error){c.failed=true;throw error;}
    }
    void checkCreation(){checkCreation(creationEntry());}
    private CreateEntry commandWrite(){var c=creationEntry();if(c.read||c.finished){c.failed=true;throw OpeningLocalBootstrapProtocol.untrusted();}return c;}
    private void requireCreationWrite(){var c=commandWrite();if(!CREATE_ENTRY.equals(c.entry)){c.failed=true;throw OpeningLocalBootstrapProtocol.untrusted();}}
    private void commandDomains(String...domains){
        var c=commandWrite();try{
            var command=Arrays.stream(Command.values()).filter(value->value.entry.equals(c.entry)).findFirst().orElseThrow();
            if(c.read||c.finished||domains.length!=new HashSet<>(Arrays.asList(domains)).size()||!command.domains.equals(new HashSet<>(Arrays.asList(domains))))throw OpeningLocalBootstrapProtocol.untrusted();
        }catch(RuntimeException e){c.failed=true;throw e;}
    }
    private CreateEntry creationEntry(){var c=creationOwner.get();if(c==null)throw OpeningLocalBootstrapProtocol.untrusted();checkCreation(c);return c;}
    private void checkCreation(CreateEntry c){try{
        if(c.failed||TransactionSynchronizationManager.getResource(creationKey)!=c)throw OpeningLocalBootstrapProtocol.untrusted();c.physical.verify();c.identity.run();
        if(c.legacyCreationPlan!=null)c.legacyCreationPlan.check();
    }catch(RuntimeException e){c.failed=true;throw e;}}
    private CreateEntry bindCreation(OpeningLocalConnectionBinding physical,String entry,boolean read,Runnable identity,boolean bindOwner){
        if(creationOwner.get()!=null||TransactionSynchronizationManager.hasResource(creationKey))throw OpeningLocalBootstrapProtocol.untrusted();
        var c=new CreateEntry(physical,entry,read,identity);creationOwner.set(c);TransactionSynchronizationManager.bindResource(creationKey,c);
        if(bindOwner)OpeningWriterOwners.bind(()->c.failed=true);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(creationKey);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(creationKey,c);}
            @Override public void beforeCommit(boolean readOnly){checkCreation(c);if(!c.finished||c.read!=readOnly)throw OpeningLocalBootstrapProtocol.untrusted();}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(creationKey)==c)TransactionSynchronizationManager.unbindResource(creationKey);if(creationOwner.get()==c)creationOwner.remove();}
        });checkCreation(c);return c;
    }
    private void finishCreation(CreateEntry c){
        checkCreation(c);c.finished=true;
        // Registered after legacy business callbacks, so their last SQL cannot outlive the lease.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){checkCreation(c);}});
    }
    private <T>T write(Supplier<T> work,OpeningDeploymentAuthority.WritePermit lease,String entry,Runnable identity){
        OpeningWriterOwners.entry();
        if(!enabled)return legacyBounded.execute(t->{
            var c=bindCreation(OpeningLocalConnectionBinding.write(jdbc,lease,entry),entry,false,identity,true);
            T result=work.get();finishCreation(c);return result;
        });
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Opening writer must own its transaction");
        return own.execute(t->{
            State s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),clock);
            if(s.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Opening writer transaction is not available");
            OpeningWriterOwners.bind(()->s.failed=true);
            TransactionSynchronizationManager.bindResource(key,s);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
                @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
                @Override public void beforeCommit(boolean readOnly){
                    bound(s);if(readOnly||s.failed||s.phase!=Phase.FINISHED||s.identity==null)throw new IllegalStateException("Opening writer did not finish");
                    s.identity.run();for(var check:s.commitChecks)check.run();
                }
                @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);s.phase=Phase.COMPLETED;}
            });
            var creationEntry=bindCreation(OpeningLocalConnectionBinding.write(jdbc,lease,entry),entry,false,identity,false);
            T result=work.get();bound(s);if(s.creationPlan!=null||s.creation!=null)creationReady(s);
            if(s.identity==null||s.seal==null)throw new IllegalStateException("Opening writer has no authorized participant");
            if(!s.changed.isEmpty()){
                if(s.captured==null)throw invalid(s,"Opening writer did not capture sources before business");
                s.identity.run();s.phase=Phase.VERIFYING;for(var check:s.checks)check.run();if(s.creation!=null)verifyNewShop(s);s.seal.run();
                bound(s);sources.verifyCaptured(s,s.captured);bound(s);s.identity.run();s.phase=Phase.SEALED;
                sources.finishCaptured(s,s.captured,s.changed,s.time.now());
            }else if(!s.checks.isEmpty()||!s.commitChecks.isEmpty())throw new IllegalStateException("A new writer intent has no source keys");
            bound(s);if(s.failed)throw new IllegalStateException("Opening writer was used after sealing");
            s.phase=Phase.FINISHED;finishCreation(creationEntry);return result;
        });
    }
    public boolean active(){return TransactionSynchronizationManager.getResource(key) instanceof State;}
    private long bound(State s){try{
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(key)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw new IllegalStateException("Opening writer belongs to another transaction");
        if(TransactionSynchronizationManager.getResource(creationKey) instanceof CreateEntry c)checkCreation(c);
        if(s.creationPlan!=null)s.creationPlan.check();return s.time.now();
    }catch(RuntimeException error){fail(s);throw error;}}
    private void fail(State s){s.failed=true;if(s.creationPlan!=null)s.creationPlan.failed();}
    private void creationReady(State s){bound(s);if(s.creationPlan==null||s.creation==null||s.captured==null)throw invalid(s,"Incomplete creation plan");}
    /** Shared owner clock for every admission sample, including later commit callbacks. */
    private State trackedState(){
        var s=(State)TransactionSynchronizationManager.getResource(key);
        if(s==null){var owner=creationOwner.get();if(owner!=null)owner.failed=true;throw new IllegalStateException("No opening writer transaction");}
        return s;
    }
    public long checkedTime(){return bound(trackedState());}
    private State collecting(){var s=trackedState();bound(s);if(s.failed||s.phase!=Phase.BUSINESS)throw invalid(s,"Opening writer is already sealed");return s;}
    private IllegalStateException invalid(State s,String message){fail(s);return new IllegalStateException(message);}
    public void participant(long tenant,Runnable seal,Runnable identity){
        var s=collecting();if(s.tenant!=null)throw invalid(s,"Opening writer already has a participant");s.tenant=tenant;s.seal=seal;s.identity=identity;
    }
    /** The trusted resource service freezes its full potential domain set before the first DML. */
    void capture(long tenant,long shop,String... domains){
        commandDomains(domains);if(!active())return;var s=collecting();if(!Objects.equals(s.tenant,tenant)||s.identity==null)throw invalid(s,"Opening writer lacks its authorized participant");
        s.identity.run();var keys=new HashSet<OpeningSourceTx.Key>();
        for(String domain:domains)keys.add(domain.equals("SERVICE")?new OpeningSourceTx.Key(tenant,"TENANT",tenant,domain):OpeningSourceTx.Key.shop(tenant,shop,domain));
        s.captured=sources.captureLegacy(s,tenant,keys);
    }
    void prepareNewShop(long tenant,long shop,long request,String requestKey,String payload,String name,int type,byte[] phone,String province,String city,String address,long now,com.fasterxml.jackson.databind.JsonNode hours){
        requireCreationWrite();if(!active()){
            if(gate.requiresLegacyCreationHistory()){
                var c=commandWrite();try{
                    if(c.legacyCreationPlan!=null)throw OpeningLocalBootstrapProtocol.untrusted();
                    c.legacyCreationPlan=gate.prepareShopCreation(jdbc,tenant,shop);
                    OpeningCreationHistory.shop(jdbc,tenant,shop,c.legacyCreationPlan);checkCreation(c);
                }catch(RuntimeException failure){c.failed=true;throw failure;}
            }
            return;
        }var s=collecting();try{
            if(s.creationPlan!=null||s.creation!=null||s.captured!=null||shop<=0||request<=0||!Objects.equals(s.tenant,tenant)||s.identity==null)throw invalid(s,"Invalid new shop witness");
            s.identity.run();s.creationPlan=gate.prepareShopCreation(jdbc,tenant,shop);OpeningCreationHistory.shop(jdbc,tenant,shop,s.creationPlan);
            var expected=new TreeMap<String,Object>();expected.put("id",shop);expected.put("merchant_id",tenant);expected.put("name",name);expected.put("type",(long)type);expected.put("contact_phone_enc",phone==null?null:Base64.getEncoder().encodeToString(phone));
            expected.put("province",province);expected.put("city",city);expected.put("address",address);expected.put("status",1L);expected.put("business_status",0L);expected.put("resource_version",1L);
            var date=OpeningProfileStore.date(now);for(String field:List.of("opened_at","created_at","updated_at"))expected.put(field,date);
            expected.put("opened_source","RESOURCE_CREATE");expected.put("opened_reference","resource_request:"+request);
            for(String field:List.of("archived_at","archive_reason","archived_by","archived_reference"))expected.put(field,null);
            s.creation=new NewShopWitness(tenant,shop,request,now,requestKey,payload,expected);
            for(var h:hours)s.creation.hours.add(Map.of("id",ids.nextId(),"merchant_id",tenant,"shop_id",shop,"day_type",h.path("dayType").longValue(),"open_time",h.path("openTime").textValue(),"close_time",h.path("closeTime").textValue(),"status",1L));
            capture(tenant,shop,"SHOP","CALENDAR","SERVICE");
            sources.requireCapturedAbsent(s,s.captured,Set.of(OpeningSourceTx.Key.shop(tenant,shop,"SHOP"),OpeningSourceTx.Key.shop(tenant,shop,"CALENDAR")));
            creationReady(s);
        }catch(RuntimeException e){fail(s);throw e;}
    }
    boolean insertNewShopHours(){
        requireCreationWrite();if(!active())return false;var s=collecting();try{
            creationReady(s);var w=s.creation;if(!w.inserted||w.hoursInserted)throw invalid(s,"Missing new shop hours witness");
            for(var h:w.hours)if(jdbc.update("INSERT INTO business_hour(id,merchant_id,shop_id,day_type,open_time,close_time,status) VALUES(?,?,?,?,?,?,1)",h.get("id"),w.tenant,w.shop,h.get("day_type"),h.get("open_time"),h.get("close_time"))!=1)throw invalid(s,"New shop hours INSERT must affect one row");
            w.hoursInserted=true;return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    void planNewShopAudit(long tenant,long shop,long auditId,long actor,String operation,String after,long at){
        commandWrite();if("CREATE".equals(operation))requireCreationWrite();if(!active())return;var s=collecting();if(s.creation==null)return;try{creationReady(s);var w=s.creation;
        if(!w.inserted||!w.hoursInserted||w.audit!=null||tenant!=w.tenant||shop!=w.shop||at!=w.at||!"CREATE".equals(operation)||!Objects.equals(com.dining.saas.security.UserContext.getUserId(),actor))throw invalid(s,"New shop audit differs from creation");
        var e=new TreeMap<String,Object>();e.put("id",auditId);e.put("merchant_id",tenant);e.put("user_id",actor);e.put("module","SHOP_RESOURCE");e.put("action","CREATE");e.put("target_type","SHOP");e.put("target_id",shop);e.put("before_json",null);e.put("after_json",com.dining.saas.module.merchant.dto.ShopResourceInput.strict(after));e.put("ip",null);e.put("created_at",OpeningProfileStore.date(at));e.put("updated_at",OpeningProfileStore.date(at));w.auditId=auditId;w.audit=Collections.unmodifiableMap(e);
        }catch(RuntimeException e){fail(s);throw e;}
    }
    boolean insertNewShop(){
        requireCreationWrite();if(!active())return false;var s=collecting();try{
            creationReady(s);var w=s.creation;if(w.inserted)throw invalid(s,"Missing new shop witness");s.identity.run();var e=w.expected;
            int count=jdbc.update("INSERT INTO shop(id,merchant_id,name,type,contact_phone_enc,province,city,address,status,business_status,opened_at,opened_source,opened_reference,resource_version,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,1,0,?,'RESOURCE_CREATE',?,1,?,?)",
                    w.shop,w.tenant,e.get("name"),e.get("type"),e.get("contact_phone_enc")==null?null:Base64.getDecoder().decode((String)e.get("contact_phone_enc")),e.get("province"),e.get("city"),e.get("address"),e.get("opened_at"),e.get("opened_reference"),e.get("created_at"),e.get("updated_at"));
            if(count!=1)throw invalid(s,"New shop INSERT must affect exactly one row");w.inserted=true;verifyNewShopParent(s);return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    private void verifyNewShopParent(State s){
        var w=s.creation;var rows=jdbc.queryForList("SELECT "+SHOP_FIELDS+" FROM shop WHERE id=?",w.shop);
        if(!w.inserted||rows.size()!=1)throw invalid(s,"New shop parent is missing");var actual=new TreeMap<String,Object>();
        rows.get(0).forEach((k,v)->actual.put(k,v instanceof byte[] b?Base64.getEncoder().encodeToString(b):v instanceof Number n?n.longValue():v instanceof java.sql.Timestamp t?t.toLocalDateTime():v));
        if(!w.expected.equals(actual))throw new com.dining.saas.common.BizException(3013,"新门店与本次创建依据不一致");
    }
    private void verifyNewShop(State s){
        verifyNewShopParent(s);var w=s.creation;
        if(!w.hoursInserted||w.audit==null)throw invalid(s,"New shop hours or audit did not finish");
        var hours=jdbc.queryForList("SELECT id,merchant_id,shop_id,day_type,open_time,close_time,status FROM business_hour WHERE merchant_id=? AND shop_id=?",w.tenant,w.shop);
        var actualHours=new ArrayList<Map<String,Object>>();for(var row:hours){var n=new TreeMap<String,Object>();row.forEach((k,v)->n.put(k,v instanceof Number number?number.longValue():v));actualHours.add(n);}
        var byId=Comparator.comparingLong((Map<String,Object> r)->(Long)r.get("id"));actualHours.sort(byId);var expectedHours=new ArrayList<>(w.hours);expectedHours.sort(byId);
        if(!expectedHours.equals(actualHours))throw new com.dining.saas.common.BizException(3013,"新门店营业时段与创建依据不一致");
        var audits=jdbc.queryForList("SELECT id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip,created_at,updated_at FROM admin_operation_log WHERE id=?",w.auditId);
        if(audits.size()!=1)throw new com.dining.saas.common.BizException(3013,"新门店创建审计缺失");var actualAudit=new TreeMap<String,Object>();
        audits.get(0).forEach((k,v)->actualAudit.put(k,v==null?null:k.endsWith("_json")?com.dining.saas.module.merchant.dto.ShopResourceInput.strict((String)v):v instanceof Number n?n.longValue():v instanceof java.sql.Timestamp t?t.toLocalDateTime():v));
        if(!w.audit.equals(actualAudit))throw new com.dining.saas.common.BizException(3013,"新门店创建审计与依据不一致");
        var receipt=jdbc.queryForList("SELECT merchant_id,resource_id,request_id,payload_hash,operation FROM resource_request WHERE id=?",w.request);
        if(receipt.size()!=1)throw invalid(s,"New shop receipt is missing");var r=receipt.get(0);
        if(!Objects.equals(r.get("merchant_id"),w.tenant)||!Objects.equals(r.get("resource_id"),w.shop)||!Objects.equals(r.get("request_id"),w.requestKey)||!Objects.equals(r.get("payload_hash"),w.payload)||!Objects.equals(r.get("operation"),"CREATE"))throw invalid(s,"New shop receipt differs from its witness");
    }
    public void advance(long tenant,long shop,String... domains){
        if(active())collecting();commandDomains(domains);if(!active())return;var s=collecting();if(!Objects.equals(s.tenant,tenant))throw invalid(s,"Opening writer tenant mismatch");
        for(String domain:domains)s.changed.add(domain.equals("SERVICE")?new OpeningSourceTx.Key(tenant,"TENANT",tenant,domain):OpeningSourceTx.Key.shop(tenant,shop,domain));
    }
    /** Legacy callers retain the original callback timing; opt-in callers execute all DB checks explicitly. */
    public void beforeSource(Runnable check){
        commandWrite();
        if(active())collecting().checks.add(check);
        else {var c=(CreateEntry)TransactionSynchronizationManager.getResource(creationKey);TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){if(c!=null)checkCreation(c);try{check.run();}catch(RuntimeException e){if(c!=null)c.failed=true;throw e;}if(c!=null)checkCreation(c);}});}
    }
    public void atCommit(Runnable memoryCheck){collecting().commitChecks.add(memoryCheck);}
}
