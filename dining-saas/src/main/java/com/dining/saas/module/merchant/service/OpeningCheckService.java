package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.entitlement.service.ResourceAdmission;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.dao.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCheckStore.*;
import static com.dining.saas.module.merchant.service.ShopOpeningService.*;

/** New intents serialize on merchant authority, then take source locks only at the transaction tail. */
@Service
public class OpeningCheckService {
    private final OpeningSourceTx sources;private final OpeningCheckStore store;private final OpeningProfileStore profiles;private final ShopOpeningService opening;
    private final ResourceAdmission admission;private final ShopScopeResolver scopes;private final JdbcTemplate jdbc;private final IdGenerator ids;private final Clock clock;
    private final TransactionTemplate write,read,historyTx;
    private final OpeningCoverageEntryGate gate;
    private static final String CHECK_SAVE_ENTRY="OpeningCheckService.save#CHECK_RUN",MATERIAL_SAVE_ENTRY="OpeningCheckService.save#MATERIAL_ADD",
            CHECK_REQUEST_ENTRY="OpeningCheckService.request#CHECK_RUN",MATERIAL_REQUEST_ENTRY="OpeningCheckService.request#MATERIAL_ADD";
    public OpeningCheckService(OpeningSourceTx sources,OpeningCheckStore store,OpeningProfileStore profiles,ShopOpeningService opening,ResourceAdmission admission,ShopScopeResolver scopes,JdbcTemplate jdbc,IdGenerator ids,Clock clock,PlatformTransactionManager manager,OpeningCoverageEntryGate gate){
        this.sources=sources;this.store=store;this.profiles=profiles;this.opening=opening;this.admission=admission;this.scopes=scopes;this.jdbc=jdbc;this.ids=ids;this.clock=clock;this.gate=gate;
        write=new TransactionTemplate(manager);write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);write.setTimeout(10);
        read=new TransactionTemplate(manager);read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setTimeout(10);
        historyTx=new TransactionTemplate(manager);historyTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);historyTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);historyTx.setTimeout(10);historyTx.setReadOnly(true);
    }
    /** One entry identity spans the deployment gate, the history read, the write and rollback recovery. */
    private static final class Invocation {
        final Principal principal=Principal.capture();
        Identity identity=new Identity(principal,principal.scope);boolean failed;
        void verify(){
            if(failed)throw identityChanged();
            try{principal.verify(true);identity.verify();}catch(RuntimeException e){failed=true;throw e;}
        }
        ShopScope refresh(java.util.function.Supplier<ShopScope> action,java.util.function.Consumer<ShopScope> validate){
            verify();var previous=identity;
            try{
                var scope=action.get();principal.verify(true);previous.principal.verify(true);
                if(!Objects.equals(scope,UserContext.get().getShopScope()))throw identityChanged();
                validate.accept(scope);identity=Identity.capture();verify();return scope;
            }catch(RuntimeException e){failed=true;throw e;}
        }
    }
    private static final class RecoverExisting extends RuntimeException {}
    private static String saveEntry(String operation){return switch(operation){case "CHECK_RUN"->CHECK_SAVE_ENTRY;case "MATERIAL_ADD"->MATERIAL_SAVE_ENTRY;default->throw OpeningCheckInput.invalid();};}
    private static String requestEntry(String operation){return switch(operation){case "CHECK_RUN"->CHECK_REQUEST_ENTRY;case "MATERIAL_ADD"->MATERIAL_REQUEST_ENTRY;default->throw OpeningCheckInput.invalid();};}
    private record Request(long shop,long actor,int contract,String input,String payload,String resourceId,long version,String result,String hash,Long completed) {}
    private void entry(){
        OpeningWriterOwners.entry();
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Opening profile cannot inherit business locks");
        var a=UserContext.get();if(a==null||a.getTokenType()==null||a.isImpersonate()||TenantContext.isSkip())throw new BizException(ResultCode.UNAUTHORIZED);
        if(a.getTokenType()!=TokenType.ADMIN)throw new BizException(ResultCode.FORBIDDEN);
        if(a.getUserId()==null||a.getUserId()<=0||a.getMerchantId()==null||a.getMerchantId()<=0||!Objects.equals(a.getMerchantId(),TenantContext.peekTenantId()))throw new BizException(ResultCode.UNAUTHORIZED);
    }
    private void enabled(){if(!store.enabled())throw new BizException(3013,"检查保存和材料记录暂未开放，请保留原申请");}
    private void visible(long tenant,long shop,boolean lock){if(jdbc.query("SELECT id FROM shop WHERE merchant_id=? AND id=?"+(lock?" FOR SHARE":""),(r,n)->r.getLong(1),tenant,shop).size()!=1)throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");}
    private ResourceAdmission.Context readable(long shop){var c=admission.beginRead(true,false);c.scope().require(shop);visible(c.tenant(),shop,false);enabled();return c;}
    private static final String ACCOUNT="id,merchant_id,status,token_version,is_super,scope_mode,authorization_version";
    private static final String PROFILE="id,merchant_id,shop_id,version,opening_owner_id,fulfillment_mode,updated_by,created_at,updated_at";
    private static final String REQUEST="id,merchant_id,actor_type,actor_id,shop_id,operation,request_id,payload_hash,contract_version,input_json,resource_id,resource_version,result_json,result_hash,completed_at";
    private static final String RUN="id,merchant_id,shop_id,actor_id,checked_at,checker_version,profile_version,source_versions_json,results_json,input_hashes_json,result_hash";
    private static final String MATERIAL="id,merchant_id,shop_id,check_code,reference_text,note,status,actor_id,source_versions_json,created_at";
    private static final String AUDIT="id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip,created_at,updated_at";
    private final Object checkKey=new Object();
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private record Principal(CurrentUser instance,Long actor,Long tenant,TokenType type,int token,boolean superAdmin,boolean impersonate,Set<String> permissions,ShopScope scope,String appid,Long memberId,boolean skip){
        static Principal capture(){var u=UserContext.get();return new Principal(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()),u.getShopScope(),u.getAppid(),u.getMemberId(),TenantContext.isSkip());}
        void verify(boolean narrowed){var u=UserContext.get();
            if(u!=instance||!Objects.equals(actor,u.getUserId())||!Objects.equals(tenant,u.getMerchantId())||type!=u.getTokenType()||token!=u.getTokenVersion()||impersonate!=u.isImpersonate()
                    ||!Objects.equals(appid,u.getAppid())||!Objects.equals(memberId,u.getMemberId())||skip!=TenantContext.isSkip()||(!narrowed&&!Objects.equals(scope,u.getShopScope()))
                    ||!Objects.equals(tenant,TenantContext.peekTenantId())||(!narrowed&&superAdmin!=u.isSuperAdmin())||(narrowed&&!superAdmin&&u.isSuperAdmin())
                    ||(!narrowed&&!permissions.equals(u.getPermissions()))||(narrowed&&!superAdmin&&!permissions.containsAll(u.getPermissions())))throw identityChanged();
        }
    }
    private record Identity(Principal principal,ShopScope scope){
        static Identity capture(){return new Identity(Principal.capture(),UserContext.get().getShopScope());}
        void verify(){principal.verify(false);if(!Objects.equals(scope,UserContext.get().getShopScope()))throw identityChanged();}
    }
    /** Sample while locks are pending; only a new write makes the sampled clock a precondition. */
    private static final class ClockProbe {
        private static final long MAX=OpeningProfileStore.epoch(LocalDateTime.of(9999,12,31,23,59,59,999000000));
        final Clock clock;long last=-1;boolean failed,required,replay;
        ClockProbe(Clock clock){this.clock=clock;sample();}
        long sample(){if(replay)return last;try{long value=clock.millis();if(value<0||value>MAX||value<last)failed=true;else last=value;}catch(RuntimeException e){failed=true;}if(required&&failed)throw changed();return last;}
        void requireNewWrite(){required=true;sample();}
    }
    private static final class CheckOwner {
        final Object connection;final java.sql.Connection physical;final Invocation invocation;final Principal principal;final long tenant,actor,shop;final ClockProbe time;final long started=System.nanoTime();Long commitFence;
        final OpeningLocalConnectionBinding deployment;
        Phase phase=Phase.BUSINESS;boolean failed;
        Map<String,Object> merchant,parent,actorRow,ownerRow;
        Map<String,List<Map<String,Object>>> auth,expected;
        CheckOwner(Object connection,Invocation invocation,long shop,ClockProbe time,OpeningLocalConnectionBinding deployment){invocation.verify();this.connection=connection;this.physical=connection instanceof org.springframework.jdbc.datasource.ConnectionHolder holder?holder.getConnection():null;this.invocation=invocation;this.principal=invocation.identity.principal;this.tenant=principal.tenant;this.actor=principal.actor;this.shop=shop;this.time=time;this.deployment=deployment;}
    }
    private IllegalStateException invalid(CheckOwner s,String message){s.failed=true;return new IllegalStateException(message);}
    private long bound(CheckOwner s){
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                ||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED)
                ||TransactionSynchronizationManager.getResource(checkKey)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Check command belongs to another transaction");
        if(!(s.connection instanceof org.springframework.jdbc.datasource.ConnectionHolder h)||h.getConnection()!=s.physical||!h.hasTimeout())throw invalid(s,"Check command needs a bounded transaction");
        try{h.getTimeToLiveInMillis();s.deployment.verify();return s.time.sample();}catch(RuntimeException e){s.failed=true;throw e;}
    }
    private void checkpoint(CheckOwner s){try{bound(s);s.invocation.verify();if(System.nanoTime()-s.started>=10_000_000_000L)throw changed();if(s.commitFence!=null&&!s.time.replay&&s.time.last>=s.commitFence)throw conflict();if(s.failed)throw invalid(s,"Check command already failed");}catch(RuntimeException e){s.failed=true;throw e;}}
    private void bind(CheckOwner s){
        if(s.connection==null||TransactionSynchronizationManager.hasResource(checkKey))throw new IllegalStateException("Check binding unavailable");
        OpeningWriterOwners.bind(()->s.failed=true);TransactionSynchronizationManager.bindResource(checkKey,s);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(checkKey);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(checkKey,s);}
            @Override public void beforeCommit(boolean readOnly){checkpoint(s);if(readOnly||s.phase!=Phase.FINISHED)throw invalid(s,"Check command did not finish");}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(checkKey)==s)TransactionSynchronizationManager.unbindResource(checkKey);s.phase=Phase.COMPLETED;}
        });
    }
    public JsonNode save(long shop,OpeningCheckInput original){
        entry();String entry=saveEntry(original.operation());
        // The deployment gate precedes the enabled/closed branch: without a live deployment no business SQL runs.
        var invocation=new Invocation();var deployment=gate.requireDeployment(entry);
        if(!store.enabled())return read.execute(t->{readable(shop);throw new IllegalStateException();});
        var input=new OpeningCheckInput(original.operation(),original.requestId(),original.reason(),original.expectedProfileVersion(),original.checkCode(),original.reference(),original.note(),List.copyOf(original.expectedSourceVersions()));
        var replayed=history(shop,input,input.operation(),input.requestId(),entry,deployment,invocation,MANAGE_DENIED);if(replayed!=null)return replayed;
        var lease=gate.requireNewIntent(entry);
        var time=new ClockProbe(clock);JsonNode result;
        try{result=write.execute(t->saveInTransaction(shop,input,invocation,time,lease,entry));}
        catch(RecoverExisting ex){invocation.verify();return recover(shop,input,entry,invocation);}
        catch(DuplicateKeyException ex){
            if(!String.valueOf(ex.getMostSpecificCause().getMessage()).contains("uk_opening_request"))throw ex;
            invocation.verify();return recover(shop,input,entry,invocation);
        }
        // Commit may already be durable. A changed caller receives no result and must retain the original key.
        invocation.verify();return result;
    }
    private JsonNode recover(long shop,OpeningCheckInput input,String entry,Invocation invocation){
        invocation.verify();entry();
        var result=history(shop,input,input.operation(),input.requestId(),entry,gate.requireDeployment(entry),invocation,MANAGE_DENIED);if(result==null)throw changed();return result;
    }
    private JsonNode saveInTransaction(long shop,OpeningCheckInput input,Invocation invocation,ClockProbe time,OpeningDeploymentAuthority.WritePermit lease,String entry){
        invocation.verify();
        var deployment=OpeningLocalConnectionBinding.write(jdbc,lease,entry);
        var s=new CheckOwner(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),invocation,shop,time,deployment);bind(s);checkpoint(s);var principal=s.principal;
        s.merchant=one("SELECT id,status FROM merchant WHERE id=? FOR UPDATE",s.tenant);checkpoint(s);
        if(s.merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)s.merchant.get("status")).intValue()))throw new BizException(2001,"商户当前不可访问");
        s.actorRow=one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,s.actor);checkpoint(s);
        s.auth=authorization(s);checkpoint(s);
        var scope=invocation.refresh(()->scopes.attachLocked(principal.instance,account(s.actorRow)),attached->{if(!s.auth.equals(authorization(s)))throw changed();verifyAttached(s,attached);});checkpoint(s);
        if(!principal.instance.hasPermission("account:manage"))throw new BizException(2003,MANAGE_DENIED);scope.require(shop);
        s.parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=? FOR SHARE",s.tenant,shop);checkpoint(s);if(s.parent==null)throw new BizException(2003,"门店不存在或不可访问");
        enabled();input.validateScope(s.tenant,shop);var c=new ResourceAdmission.Context(s.tenant,s.actor,scope,((Long)s.merchant.get("status")).intValue(),null);
        // An original key that appeared after the history read is recovered through history again, never replayed under write locks.
        var stored=requestRow(s,input);checkpoint(s);
        if(stored!=null)throw new RecoverExisting();
        s.time.requireNewWrite();checkpoint(s);
        boolean check=input.operation().equals("CHECK_RUN");Map<String,Object> locked=null;
        if(check){locked=one("SELECT "+PROFILE+" FROM shop_opening_profile WHERE merchant_id=? AND shop_id=? FOR SHARE",s.tenant,shop);checkpoint(s);validateProfile(locked,s);
            if((locked==null?0:(Long)locked.get("version"))!=input.expectedProfileVersion())throw conflict();}
        var before=tables(s);checkpoint(s);
        if(check){var captured=before.get("shop_opening_profile").stream().filter(r->Objects.equals(r.get("shop_id"),shop)).toList();if(captured.size()>1||!Objects.equals(locked,captured.isEmpty()?null:captured.get(0)))throw changed();}
        List<String> domains=check?OpeningCheckInput.ALL:OpeningCheckInput.domains(input.checkCode());
        var keys=new HashSet<OpeningSourceTx.Key>();for(String domain:domains){var parts=domain.split("\\.");keys.add(new OpeningSourceTx.Key(s.tenant,parts[0],parts[0].equals("TENANT")?s.tenant:shop,parts[1]));}
        var captured=sources.captureLegacy(s,s.tenant,keys);var v0=captured.legacyV1();if(!v0.equals(input.expectedSourceVersions()))throw conflict();
        long now=bound(s);View facts=null;Map<String,List<Map<String,Object>>> raw=null;
        if(check){
            raw=new OpeningCheckWitness(jdbc).capture(s.tenant,shop);checkpoint(s);facts=opening.facts(c,shop,now);
            var immediate=new OpeningCheckWitness(jdbc).capture(s.tenant,shop);var v1=profiles.sources(s.tenant,shop,domains);
            compareSources(v0,v1);verifyFacts(facts,input,v0,now);if(!raw.equals(immediate))throw changed();
            s.commitFence=boundary(facts,raw,now);checkpoint(s);
        }else{compareSources(v0,profiles.sources(s.tenant,shop,domains));checkpoint(s);}
        var afterVector=v0;
        if(!check){for(var v:v0)if(v.domain().equals("MATERIAL")&&Long.toString(Long.MAX_VALUE-1).equals(v.revision()))throw conflict();afterVector=incrementMaterial(v0);}
        long resourceId=ids.nextId(),requestId=ids.nextId(),auditId=ids.nextId();String table=check?"shop_opening_check_run":"shop_opening_material";
        for(var pair:List.of(Map.entry(table,resourceId),Map.entry("opening_request",requestId),Map.entry("admin_operation_log",auditId)))
            if(pair.getValue()<=0||before.get(pair.getKey()).stream().anyMatch(r->Objects.equals(r.get("id"),pair.getValue())))throw changed();
        var date=OpeningProfileStore.date(now);Object result;Map<String,Object> resource;
        if(check){var run=create(resourceId,s.actor,facts);validate(run,s.tenant,shop);result=run;
            resource=row("id",resourceId,"merchant_id",s.tenant,"shop_id",shop,"actor_id",s.actor,"checked_at",date,"checker_version",run.checkerVersion(),"profile_version",Long.parseLong(run.profileVersion()),"source_versions_json",tree(run).get("sourceVersions").toString(),"results_json",tree(run).get("items").toString(),"input_hashes_json",inputHashes(run.items()).toString(),"result_hash",run.resultHash());
        }else{var material=new Material(Long.toString(resourceId),Long.toString(shop),input.checkCode(),input.reference(),input.note(),"PENDING",Long.toString(s.actor),now,afterVector);validate(material,s.tenant,shop);validateBinding(input,material);result=material;
            resource=row("id",resourceId,"merchant_id",s.tenant,"shop_id",shop,"check_code",material.checkCode(),"reference_text",material.reference(),"note",material.note(),"status","PENDING","actor_id",s.actor,"source_versions_json",tree(material).get("sourceVersions").toString(),"created_at",date);
        }
        var receipt=receipt(shop,input,Long.toString(resourceId),now,result);
        var requested=row("id",requestId,"merchant_id",s.tenant,"actor_type","ADMIN","actor_id",s.actor,"shop_id",shop,"operation",input.operation(),"request_id",input.requestId(),"payload_hash",input.hash(s.tenant,s.actor,shop),"contract_version",1,"input_json",input.canonical(s.tenant,s.actor,shop).toString(),"resource_id",Long.toString(resourceId),"resource_version",1,"result_json",receipt.toString(),"result_hash",hash(receipt),"completed_at",date);
        var audit=row("id",auditId,"merchant_id",s.tenant,"user_id",s.actor,"module","SHOP_OPENING","action",input.operation(),"target_type","SHOP","target_id",shop,"before_json",null,"after_json",tree(Map.of("requestId",input.requestId(),"reason",input.reason(),"resourceId",Long.toString(resourceId))).toString(),"ip",null,"created_at",date,"updated_at",date);
        s.expected=new TreeMap<>();before.forEach((name,rows)->s.expected.put(name,copyRows(rows)));s.expected.get(table).add(resource);s.expected.get("opening_request").add(requested);s.expected.get("admin_operation_log").add(audit);canonical(s.expected);checkpoint(s);
        if(!before.equals(tables(s)))throw changed();checkpoint(s);
        insert(table,check?RUN:MATERIAL,resource);checkpoint(s);insert("opening_request",REQUEST,requested);checkpoint(s);insert("admin_operation_log",AUDIT,audit);checkpoint(s);
        s.phase=Phase.VERIFYING;verifyAuthority(s);
        if(check){
            var rawBefore=new OpeningCheckWitness(jdbc).capture(s.tenant,shop);var again=opening.facts(c,shop,now);
            var rawAfter=new OpeningCheckWitness(jdbc).capture(s.tenant,shop);var fresh=profiles.sources(s.tenant,shop,domains);compareSources(v0,fresh);verifyFacts(again,input,v0,now);
            if(!raw.equals(rawBefore)||!raw.equals(rawAfter)||!factProjection(facts).equals(factProjection(again)))throw changed();
        }else compareSources(v0,profiles.sources(s.tenant,shop,domains));
        verifyAuthority(s);var verified=verified(c,input.operation(),input.requestId(),request(requested));if(!receipt.equals(verified))throw changed();
        if(!s.expected.equals(tables(s)))throw changed();checkpoint(s);sources.verifyCaptured(s,captured);checkpoint(s);s.phase=Phase.SEALED;
        var finished=sources.finishCaptured(s,captured,check?Set.of():Set.of(OpeningSourceTx.Key.shop(s.tenant,shop,"MATERIAL")),now);
        if(!finished.before().equals(v0)||!finished.after().equals(afterVector)||finished.at()!=now)throw changed();checkpoint(s);s.phase=Phase.FINISHED;
        return receipt.deepCopy().put("replayed",false);
    }
    private void insert(String table,String fields,Map<String,Object> row){
        var keys=fields.split(",");var args=Arrays.stream(keys).map(row::get).map(v->v instanceof JsonNode j?j.toString():v).toArray();
        if(jdbc.update("INSERT INTO "+table+"("+fields+") VALUES("+String.join(",",Collections.nCopies(keys.length,"?"))+")",args)!=1)throw changed();
    }
    private Map<String,List<Map<String,Object>>> tables(CheckOwner s){
        var out=new TreeMap<String,List<Map<String,Object>>>();for(var e:Map.of("shop_opening_profile",PROFILE,"shop_opening_check_run",RUN,"shop_opening_material",MATERIAL,"opening_request",REQUEST,"admin_operation_log",AUDIT).entrySet())
            out.put(e.getKey(),rows("SELECT "+e.getValue()+" FROM "+e.getKey()+" WHERE merchant_id=? ORDER BY id",s.tenant));return out;
    }
    private Map<String,Object> requestRow(CheckOwner s,OpeningCheckInput input){return one("SELECT "+REQUEST+" FROM opening_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation=? AND request_id=?",s.tenant,s.actor,input.operation(),input.requestId());}
    private List<Map<String,Object>> resourceRows(long tenant,long shop,String operation,String id){boolean check=operation.equals("CHECK_RUN");return rows("SELECT "+(check?RUN:MATERIAL)+" FROM "+(check?"shop_opening_check_run":"shop_opening_material")+" WHERE merchant_id=? AND shop_id=? AND id=?",tenant,shop,id);}
    private List<Map<String,Object>> resourceLinks(long tenant,long shop,String operation,String id){return rows("SELECT "+REQUEST+" FROM opening_request WHERE merchant_id=? AND shop_id=? AND actor_type='ADMIN' AND operation=? AND resource_id=? ORDER BY id",tenant,shop,operation,id);}
    private Request request(Map<String,Object> r){return new Request((Long)r.get("shop_id"),(Long)r.get("actor_id"),((Long)r.get("contract_version")).intValue(),r.get("input_json").toString(),(String)r.get("payload_hash"),(String)r.get("resource_id"),(Long)r.get("resource_version"),r.get("result_json").toString(),(String)r.get("result_hash"),OpeningProfileStore.epoch((LocalDateTime)r.get("completed_at")));}
    private static void compareSources(List<SourceVersion> before,List<SourceVersion> after){requireRetainedSources(before,after);if(!before.equals(after))throw conflict();}
    private static void verifyFacts(View facts,OpeningCheckInput input,List<SourceVersion> v0,long at){
        compareSources(v0,facts.sourceVersions());if(!facts.profile().version().equals(input.expectedProfileVersion().toString())||facts.evaluatedAt()!=at||facts.items().size()!=15)throw conflict();
        for(int i=0;i<15;i++){var item=facts.items().get(i);if(!item.code().equals(OpeningCheckInput.CODES.get(i)))throw changed();var domains=OpeningCheckInput.domains(item.code());compareSources(v0.stream().filter(v->domains.contains(v.scopeType()+"."+v.domain())).toList(),item.live().sourceVersions());if(item.live().evaluatedAt()!=at)throw changed();}
    }
    private static JsonNode factProjection(View facts){return tree(Map.of("shopId",facts.shopId(),"zone",facts.zone(),"at",facts.evaluatedAt(),"profileVersion",facts.profile().version(),"sourceVersions",facts.sourceVersions(),"items",facts.items().stream().map(i->Map.of("code",i.code(),"title",i.title(),"required",i.requiredForRehearsal(),"live",i.live())).toList()));}
    private static Long boundary(View facts,Map<String,List<Map<String,Object>>> raw,long at){
        Long result=null;for(var item:facts.items()){Long value=item.live().validUntil();if(value!=null&&value>at&&(result==null||value<result))result=value;}
        for(var row:raw.get("payment"))for(String field:List.of("verified_at","cert_expire_at")){Object value=row.get(field);if(value instanceof LocalDateTime t){Long time=OpeningProfileStore.epoch(t);if(time>at&&(result==null||time<result))result=time;}}
        return result;
    }
    private void verifyAuthority(CheckOwner s){
        checkpoint(s);if(!Objects.equals(s.actorRow,one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",s.tenant,s.actor))||!s.auth.equals(authorization(s))
                ||!s.merchant.equals(one("SELECT id,status FROM merchant WHERE id=?",s.tenant))||!s.parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",s.tenant,s.shop)))throw changed();
        checkpoint(s);
    }
    private Map<String,List<Map<String,Object>>> authorization(CheckOwner s){return authorization(s.tenant,s.actor,s.actorRow);}
    private Map<String,List<Map<String,Object>>> authorization(long tenant,long actor,Map<String,Object> actorRow){
        var out=new TreeMap<String,List<Map<String,Object>>>();
        out.putAll(scopeProjection(tenant,actor));
        out.put("links",rows("SELECT id,merchant_id,user_id,role_id,created_at,updated_at FROM admin_user_role WHERE merchant_id=? AND user_id=? ORDER BY id",tenant,actor));
        out.put("roles",rows("SELECT id,merchant_id,role_code,name,is_super,remark,created_at,updated_at FROM admin_role WHERE merchant_id=? AND id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,actor));
        out.put("grants",rows("SELECT id,merchant_id,role_id,perm_id,created_at,updated_at FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,actor));
        out.put("permissions",rows("SELECT id,perm_code,name,module,is_danger,sort,created_at FROM admin_permission WHERE id IN (SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?)) ORDER BY id",tenant,tenant,actor));
        if(actorRow!=null&&Objects.equals(actorRow.get("is_super"),1L))out.put("dictionary",rows("SELECT id,perm_code,name,module,is_danger,sort,created_at FROM admin_permission ORDER BY id"));return out;
    }
    private Map<String,List<Map<String,Object>>> scopeProjection(long tenant,long user){
        var out=new TreeMap<String,List<Map<String,Object>>>();out.put("scope",rows("SELECT id,merchant_id,user_id,shop_id,created_at,updated_at FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY id",tenant,user));
        out.put("parents",rows("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id IN (SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,user));return out;
    }
    private void verifyAttached(CheckOwner s,ShopScope actual){verifyAttached(s.principal,s.actorRow,s.auth,actual);}
    private void verifyAttached(Principal principal,Map<String,Object> actorRow,Map<String,List<Map<String,Object>>> auth,ShopScope actual){
        if(actorRow==null)throw identityChanged();boolean expectedSuper=principal.superAdmin&&Objects.equals(actorRow.get("is_super"),1L);
        Set<String> expectedPermissions=new HashSet<>();for(var row:auth.getOrDefault("dictionary",auth.get("permissions")))expectedPermissions.add((String)row.get("perm_code"));
        if(!expectedSuper)expectedPermissions.retainAll(principal.permissions);
        ShopScope.Mode mode;try{mode=ShopScope.Mode.valueOf((String)actorRow.get("scope_mode"));}catch(RuntimeException e){mode=ShopScope.Mode.NONE;}
        Set<Long> ids=new TreeSet<>();if(mode==ShopScope.Mode.SET)for(var row:auth.get("parents"))ids.add((Long)row.get("id"));
        var expectedScope=new ShopScope(mode,ids,actorRow.get("authorization_version")==null?0:(Long)actorRow.get("authorization_version"));
        var u=UserContext.get();if(expectedSuper!=u.isSuperAdmin()||!expectedPermissions.equals(u.getPermissions())||!expectedScope.equals(actual)||!actual.equals(u.getShopScope()))throw identityChanged();
    }
    private static void validateProfile(Map<String,Object> row,CheckOwner s){
        if(row==null)return;
        if(!(row.get("id") instanceof Long id)||id<=0||!Objects.equals(row.get("merchant_id"),s.tenant)||!Objects.equals(row.get("shop_id"),s.shop)
            ||!(row.get("version") instanceof Long version)||version<1||version>=Long.MAX_VALUE
            ||row.get("opening_owner_id")!=null&&(!(row.get("opening_owner_id") instanceof Long owner)||owner<=0)
            ||row.get("fulfillment_mode")!=null&&!Set.of("KDS","PRINT").contains(row.get("fulfillment_mode"))
            ||!(row.get("updated_by") instanceof Long by)||by<=0||!validDate(row.get("created_at"))||!validDate(row.get("updated_at")))throw changed();
    }
    private static boolean validDate(Object value){if(!(value instanceof LocalDateTime date))return false;try{long epoch=OpeningProfileStore.epoch(date);return epoch>=0&&epoch<=ClockProbe.MAX;}catch(RuntimeException e){return false;}}
    private static List<Map<String,Object>> copyRows(List<Map<String,Object>> input){var copy=new ArrayList<Map<String,Object>>();for(var row:input){var out=new TreeMap<String,Object>();row.forEach((k,v)->out.put(k,v instanceof JsonNode node?node.deepCopy():v));copy.add(out);}return copy;}
    private static AdminUser account(Map<String,Object> row){if(row==null)return null;var u=new AdminUser();u.setId((Long)row.get("id"));u.setMerchantId((Long)row.get("merchant_id"));u.setStatus(((Long)row.get("status")).intValue());u.setTokenVersion(((Long)row.get("token_version")).intValue());u.setIsSuper(((Long)row.get("is_super")).intValue());u.setScopeMode((String)row.get("scope_mode"));u.setAuthorizationVersion((Long)row.get("authorization_version"));return u;}
    private Map<String,Object> one(String sql,Object...args){var rows=rows(sql,args);return rows.size()==1?rows.get(0):null;}
    private List<Map<String,Object>> rows(String sql,Object...args){var out=new ArrayList<Map<String,Object>>();for(var raw:jdbc.queryForList(sql,args)){var normalized=new TreeMap<String,Object>();raw.forEach((key,value)->normalized.put(key,normalize(key,value)));out.add(normalized);}return out;}
    private static Map<String,Object> row(Object...pairs){var r=new TreeMap<String,Object>();for(int i=0;i<pairs.length;i+=2)r.put((String)pairs[i],normalize((String)pairs[i],pairs[i+1]));return r;}
    private static Object normalize(String key,Object value){if(value==null)return null;if(key.endsWith("_json"))return ShopResourceInput.strict(value.toString());return value instanceof Number n?n.longValue():value instanceof java.sql.Timestamp t?t.toLocalDateTime():value;}
    private static void canonical(Map<String,List<Map<String,Object>>> projection){projection.values().forEach(rows->rows.sort(Comparator.comparingLong(r->(Long)r.get("id"))));}
    private static BizException identityChanged(){return new BizException(2001,"保存身份已变化");}
    private static BizException changed(){return new BizException(3013,"开业资料写入依据已变化，请保留原申请核对");}
    /** Only database observations from this transaction establish that a row existed. */
    private static void requireRetainedSources(List<SourceVersion> captured,List<SourceVersion> observed){
        for(var prior:captured)if(prior.revision()!=null&&observed.stream().noneMatch(s->s.scopeType().equals(prior.scopeType())&&s.scopeId().equals(prior.scopeId())&&s.domain().equals(prior.domain())&&s.revision()!=null))throw OpeningProfileStore.corrupt();
    }
    public OpeningProfileService.RequestResult request(long shop,String operation,String key){
        entry();ShopResourceInput.request(TextNode.valueOf(key));if(!Set.of("CHECK_RUN","MATERIAL_ADD").contains(operation))throw new BizException(1000,"检查操作类型不正确");
        String entry=requestEntry(operation);var invocation=new Invocation();
        var result=history(shop,null,operation,key,entry,gate.requireDeployment(entry),invocation,READ_DENIED);
        return new OpeningProfileService.RequestResult(1,operation,key,result==null?"NOT_FOUND":"SUCCEEDED",result);
    }
    private static final String MANAGE_DENIED="没有开业检查管理权限",READ_DENIED="没有门店管理权限";
    /** Read-only history: current authorization first, then the independent history lease, then the original key. No lock, write or source access. */
    private ObjectNode history(long shop,OpeningCheckInput input,String operation,String key,String entry,OpeningDeploymentAuthority.Deployment deployment,Invocation invocation,String denied){
        invocation.verify();var principal=invocation.identity.principal;
        var value=historyTx.execute(status->{
            invocation.verify();var physical=OpeningLocalConnectionBinding.authorization(jdbc,deployment,entry);invocation.verify();
            long tenant=principal.tenant,actor=principal.actor;
            var merchant=one("SELECT id,status FROM merchant WHERE id=?",tenant);invocation.verify();
            if(merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)merchant.get("status")).intValue()))throw new BizException(2001,"商户当前不可访问");
            var account=one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",tenant,actor);
            var authority=authorization(tenant,actor,account);invocation.verify();
            var scope=invocation.refresh(()->scopes.resolve(principal.instance),attached->verifyAttached(principal,account,authority,attached));
            if(!principal.instance.hasPermission("account:manage"))throw new BizException(2003,denied);scope.require(shop);
            var parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",tenant,shop);invocation.verify();if(parent==null)throw new BizException(2003,"门店不存在或不可访问");
            physical.verify();enabled();if(input!=null)input.validateScope(tenant,shop);
            physical.authorizeHistory(gate.requireHistoryRead(entry));invocation.verify();
            var c=new ResourceAdmission.Context(tenant,actor,scope,((Number)merchant.get("status")).intValue(),null);
            var original=find(c,operation,key);invocation.verify();physical.verify();
            ObjectNode result=null;
            if(original!=null){
                if(input!=null){
                    var resource=resourceRows(tenant,shop,operation,original.resourceId());var links=resourceLinks(tenant,shop,operation,original.resourceId());
                    result=replay(c,shop,input,original);
                    if(!resource.equals(resourceRows(tenant,shop,operation,original.resourceId()))||!links.equals(resourceLinks(tenant,shop,operation,original.resourceId())))throw changed();
                }else if(original.shop()==shop)result=verified(c,operation,key,original).put("replayed",true);
            }
            // Current authorization and the exact receipt are re-read with ordinary SELECTs only.
            if(!Objects.equals(account,one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",tenant,actor))
                    ||!authority.equals(authorization(tenant,actor,account))
                    ||!merchant.equals(one("SELECT id,status FROM merchant WHERE id=?",tenant))
                    ||!parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",tenant,shop)))throw identityChanged();
            if(!Objects.equals(original,find(c,operation,key)))throw changed();invocation.verify();physical.verify();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void beforeCommit(boolean readOnly){invocation.verify();physical.verify();if(!readOnly)throw changed();}
            });
            return result;
        });
        invocation.verify();return value;
    }
    private Request find(ResourceAdmission.Context c,String operation,String key){var rows=jdbc.query("SELECT shop_id,actor_id,contract_version,input_json,payload_hash,resource_id,resource_version,result_json,result_hash,completed_at FROM opening_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation=? AND request_id=?",(r,n)->new Request(r.getLong(1),r.getLong(2),r.getInt(3),r.getString(4),r.getString(5),r.getString(6),r.getLong(7),r.getString(8),r.getString(9),OpeningProfileStore.epoch(r.getObject(10,LocalDateTime.class))),c.tenant(),c.actor(),operation,key);return rows.isEmpty()?null:rows.get(0);}
    private ObjectNode replay(ResourceAdmission.Context c,long shop,OpeningCheckInput input,Request old){if(shop!=old.shop())throw conflict();var receipt=verified(c,input.operation(),input.requestId(),old);if(!input.hash(c.tenant(),c.actor(),shop).equals(old.payload()))throw conflict();return receipt.put("replayed",true);}
    private ObjectNode verified(ResourceAdmission.Context c,String operation,String key,Request r){
        try{
            require(r.contract()==1&&r.actor()==c.actor()&&r.version()==1&&r.completed()!=null);long id=ShopResourceInput.decimal(TextNode.valueOf(r.resourceId()),true);var original=ShopResourceInput.strict(r.input());var body=((ObjectNode)original).deepCopy();body.remove(List.of("merchantId","actorType","actorId","shopId","operation"));var input=OpeningCheckInput.parse(body.toString(),operation,null);input.validateScope(c.tenant(),r.shop());
            require(input.requestId().equals(key)&&input.canonical(c.tenant(),c.actor(),r.shop()).equals(original)&&input.hash(c.tenant(),c.actor(),r.shop()).equals(r.payload()));Object result;
            if(operation.equals("CHECK_RUN")){var run=store.run(c.tenant(),r.shop(),id);require(run!=null&&run.actorId().equals(Long.toString(c.actor()))&&run.profileVersion().equals(input.expectedProfileVersion().toString())&&run.sourceVersions().equals(input.expectedSourceVersions())&&run.checkedAt()==r.completed());result=run;}
            else {var m=store.material(c.tenant(),r.shop(),id);require(m!=null&&m.actorId().equals(Long.toString(c.actor()))&&m.createdAt()==r.completed());validateBinding(input,m);result=m;}
            var expected=receipt(r.shop(),input,r.resourceId(),r.completed(),result);require(expected.equals(ShopResourceInput.strict(r.result()))&&hash(expected).equals(r.hash()));return expected;
        }catch(DataAccessException ex){throw ex;}catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    public PageResult<RunSummary> runs(long shop,long page,long size){entry();long offset=offset(page,size);return read.execute(t->{var c=readable(shop);long total=jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_check_run WHERE merchant_id=? AND shop_id=?",Long.class,c.tenant(),shop);var rows=store.runIds(c.tenant(),shop,size,offset).stream().map(id->{var run=store.run(c.tenant(),shop,id);int pass=0,fail=0,unknown=0;for(var i:run.items())switch(i.evaluation().result()){case "PASS"->pass++;case "FAIL"->fail++;default->unknown++;}return new RunSummary(run.id(),run.shopId(),run.checkedAt(),run.checkerVersion(),pass,fail,unknown);}).toList();return PageResult.of(page,size,total,rows);});}
    public RunView detail(long shop,long id){entry();return read.execute(t->{var c=readable(shop);var run=store.run(c.tenant(),shop,id);if(run==null)throw new BizException(ResultCode.FORBIDDEN,"检查记录不存在或不可访问");return new RunView(run,current(opening.facts(c,shop),run));});}
    public PageResult<Material> materials(long shop,long page,long size,String code){entry();long offset=offset(page,size);if(code!=null&&!OpeningCheckInput.external(code))throw OpeningCheckInput.invalid();return read.execute(t->{var c=readable(shop);String filter="merchant_id=? AND shop_id=?";var args=new ArrayList<Object>(List.of(c.tenant(),shop));if(code!=null){filter+=" AND check_code=?";args.add(code);}long total=jdbc.queryForObject("SELECT COUNT(*) FROM shop_opening_material WHERE "+filter,Long.class,args.toArray());args.add(size);args.add(offset);var ids=jdbc.query("SELECT id FROM shop_opening_material WHERE "+filter+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->r.getLong(1),args.toArray());return PageResult.of(page,size,total,ids.stream().map(id->store.material(c.tenant(),shop,id)).toList());});}
    private static long offset(long page,long size){if(page<1||size<1||size>100)throw OpeningCheckInput.invalid();try{return Math.multiplyExact(page-1,size);}catch(ArithmeticException ex){throw OpeningCheckInput.invalid();}}
    private static BizException conflict(){return new BizException(3014,"检查依据或原申请已变化，请先核对并重新确认");}
}
