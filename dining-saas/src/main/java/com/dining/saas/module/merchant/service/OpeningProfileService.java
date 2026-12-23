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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;

/** Profile maintenance has its own short transaction. It never acquires an entitlement guard. */
@Service
public class OpeningProfileService {
    private final OpeningProfileStore store;
    private final OpeningSourceTx sources;
    private final ResourceAdmission admission;
    private final ShopScopeResolver scopes;
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate historyTx;
    private final OpeningCoverageEntryGate gate;
    private static final String SAVE_ENTRY="OpeningProfileService.save",HISTORY_ENTRY="OpeningProfileService.request#PROFILE_SAVE";
    public OpeningProfileService(OpeningSourceTx sources,OpeningProfileStore store,ResourceAdmission admission,ShopScopeResolver scopes,JdbcTemplate jdbc,IdGenerator ids,ObjectMapper json,Clock clock,PlatformTransactionManager manager,OpeningCoverageEntryGate gate){
        this.sources=sources;this.store=store;this.admission=admission;this.scopes=scopes;this.jdbc=jdbc;this.ids=ids;this.json=json;this.clock=clock;
        this.gate=gate;
        tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setTimeout(10);
        historyTx=new TransactionTemplate(manager);historyTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);historyTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);historyTx.setTimeout(10);historyTx.setReadOnly(true);
    }
    public record OwnerOption(String id,String displayName) {}
    public record RequestResult(int contractVersion,String operation,String requestId,String state,JsonNode receipt) {}
    private record Context(long tenant,long actor) {}
    private record Request(long shop,int contract,String input,String payload,String resourceId,long version,String result,String hash,Long completed) {}
    private void entry(){
        OpeningWriterOwners.entry();
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Opening profile cannot inherit business locks");
        var a=UserContext.get();if(a==null||a.getTokenType()==null||a.isImpersonate()||TenantContext.isSkip())throw new BizException(ResultCode.UNAUTHORIZED);
        if(a.getTokenType()!=TokenType.ADMIN)throw new BizException(ResultCode.FORBIDDEN);
        if(a.getUserId()==null||a.getUserId()<=0||a.getMerchantId()==null||a.getMerchantId()<=0||!Objects.equals(a.getMerchantId(),TenantContext.peekTenantId()))throw new BizException(ResultCode.UNAUTHORIZED);
    }
    private Context readable(long shop){
        var c=admission.beginRead(true,false);c.scope().require(shop);visible(c.tenant(),shop,false);return new Context(c.tenant(),c.actor());
    }
    private void enabled(){if(!store.enabled())throw new BizException(3013,"开业资料保存暂未开放，请保留原申请");}
    private void visible(long tenant,long shop,boolean lock){
        if(jdbc.query("SELECT id FROM shop WHERE merchant_id=? AND id=?"+(lock?" FOR SHARE":""),(r,n)->r.getLong(1),tenant,shop).size()!=1)throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");
    }
    public PageResult<OwnerOption> owners(long shop,long page,long size,String keyword){
        entry();if(page<1||size<1||size>100||keyword==null||keyword.length()>80)throw new BizException(1000,"负责人查询参数不正确");
        long offset;try{offset=Math.multiplyExact(page-1,size);}catch(ArithmeticException ex){throw new BizException(1000,"查询页码超出范围");}
        return tx.execute(t->{var c=readable(shop);enabled();String filter=OpeningProfileStore.ELIGIBLE;List<Object> args=new ArrayList<>(List.of(c.tenant,shop));
            if(!keyword.isBlank()){filter+=" AND "+OpeningProfileStore.DISPLAY+" LIKE ? ESCAPE '!'";args.add("%"+keyword.trim().replace("!","!!").replace("%","!%").replace("_","!_")+"%");}
            long count=jdbc.queryForObject("SELECT COUNT(*) FROM admin_user u WHERE "+filter,Long.class,args.toArray());
            args.add(size);args.add(offset);var rows=jdbc.query("SELECT u.id,"+OpeningProfileStore.DISPLAY+" FROM admin_user u WHERE "+filter+" ORDER BY u.id LIMIT ? OFFSET ?",(r,n)->new OwnerOption(r.getString(1),r.getString(2)),args.toArray());return PageResult.of(page,size,count,rows);
        });
    }
    private static final String ACCOUNT="id,merchant_id,status,token_version,is_super,scope_mode,authorization_version";
    private static final String PROFILE="id,merchant_id,shop_id,version,opening_owner_id,fulfillment_mode,updated_by,created_at,updated_at";
    private static final String REQUEST="id,merchant_id,actor_type,actor_id,shop_id,operation,request_id,payload_hash,contract_version,input_json,resource_id,resource_version,result_json,result_hash,completed_at";
    private static final String AUDIT="id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip,created_at,updated_at";
    private final Object saveKey=new Object();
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
    /** One entry identity spans pre-read, write and rollback recovery, including transaction callbacks. */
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
    /** Sample while locks are pending; only a new write makes the sampled clock a precondition. */
    private static final class ClockProbe {
        private static final long MAX=OpeningProfileStore.epoch(LocalDateTime.of(9999,12,31,23,59,59,999000000));
        final Clock clock;long last=-1;boolean failed,required,replay;
        ClockProbe(Clock clock){this.clock=clock;sample();}
        long sample(){if(replay)return last;try{long value=clock.millis();if(value<0||value>MAX||value<last)failed=true;else last=value;}catch(RuntimeException e){failed=true;}if(required&&failed)throw changed();return last;}
        void requireNewWrite(){required=true;sample();}
    }
    private static final class SaveOwner {
        final Object connection;final java.sql.Connection physical;final Principal principal;final Invocation invocation;final long tenant,actor,shop;final ClockProbe time;
        final OpeningLocalConnectionBinding deployment;
        Phase phase=Phase.BUSINESS;boolean failed;
        Map<String,Object> merchant,parent,actorRow,ownerRow;
        Map<String,List<Map<String,Object>>> auth,expected;
        SaveOwner(Object connection,Invocation invocation,long shop,ClockProbe time,OpeningLocalConnectionBinding deployment){invocation.verify();this.connection=connection;this.physical=connection instanceof org.springframework.jdbc.datasource.ConnectionHolder holder?holder.getConnection():null;this.invocation=invocation;this.principal=invocation.identity.principal;this.tenant=principal.tenant;this.actor=principal.actor;this.shop=shop;this.time=time;this.deployment=deployment;}
    }
    private IllegalStateException invalid(SaveOwner s,String message){s.failed=true;return new IllegalStateException(message);}
    private long bound(SaveOwner s){
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                ||!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),TransactionDefinition.ISOLATION_READ_COMMITTED)
                ||TransactionSynchronizationManager.getResource(saveKey)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Profile command belongs to another transaction");
        if(!(s.connection instanceof org.springframework.jdbc.datasource.ConnectionHolder h)||h.getConnection()!=s.physical||!h.hasTimeout())throw invalid(s,"Profile command needs a bounded transaction");
        try{h.getTimeToLiveInMillis();s.deployment.verify();return s.time.sample();}catch(RuntimeException e){s.failed=true;throw e;}
    }
    private void checkpoint(SaveOwner s){try{bound(s);s.invocation.verify();if(s.failed)throw invalid(s,"Profile command already failed");}catch(RuntimeException e){s.failed=true;throw e;}}
    private void bind(SaveOwner s){
        if(s.connection==null||TransactionSynchronizationManager.hasResource(saveKey))throw new IllegalStateException("Profile binding unavailable");
        OpeningWriterOwners.bind(()->s.failed=true);TransactionSynchronizationManager.bindResource(saveKey,s);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(saveKey);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(saveKey,s);}
            @Override public void beforeCommit(boolean readOnly){checkpoint(s);if(readOnly||s.phase!=Phase.FINISHED)throw invalid(s,"Profile command did not finish");}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(saveKey)==s)TransactionSynchronizationManager.unbindResource(saveKey);s.phase=Phase.COMPLETED;}
        });
    }
    public JsonNode save(long shop,OpeningProfileInput input){
        OpeningWriterOwners.entry();OpeningProfileInput.validate(input);if(shop<=0)throw new BizException(1000,"门店参数不正确");entry();
        var invocation=new Invocation();var deployment=gate.requireDeployment(SAVE_ENTRY);
        var original=history(shop,input.requestId(),input,SAVE_ENTRY,deployment,invocation);if(original!=null)return original;
        var lease=gate.requireNewIntent(SAVE_ENTRY);
        var time=new ClockProbe(clock);JsonNode result;
        try{result=tx.execute(t->saveInTransaction(shop,input,invocation,time,lease));}
        catch(RecoverExisting ex){invocation.verify();return recover(shop,input,invocation);}
        catch(DuplicateKeyException ex){
            if(!String.valueOf(ex.getMostSpecificCause().getMessage()).contains("uk_opening_request"))throw ex;
            invocation.verify();return recover(shop,input,invocation);
        }
        // Commit may already be durable. A changed caller receives no result and must retain the original key.
        invocation.verify();return result;
    }
    private static final class RecoverExisting extends RuntimeException {}
    private JsonNode recover(long shop,OpeningProfileInput input,Invocation invocation){
        invocation.verify();entry();var result=history(shop,input.requestId(),input,SAVE_ENTRY,gate.requireDeployment(SAVE_ENTRY),invocation);if(result==null)throw changed();return result;
    }
    private JsonNode saveInTransaction(long shop,OpeningProfileInput input,Invocation invocation,ClockProbe time,OpeningDeploymentAuthority.WritePermit lease){
        invocation.verify();
        var deployment=OpeningLocalConnectionBinding.write(jdbc,lease,SAVE_ENTRY);
        var s=new SaveOwner(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),invocation,shop,time,deployment);bind(s);checkpoint(s);var principal=s.principal;
        s.merchant=one("SELECT id,status FROM merchant WHERE id=? FOR UPDATE",s.tenant);checkpoint(s);
        if(s.merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)s.merchant.get("status")).intValue()))throw new BizException(2001,"商户当前不可访问");
        var wanted=new TreeSet<Long>();wanted.add(s.actor);if(input.openingOwnerId()!=null)wanted.add(input.openingOwnerId());
        var accounts=new HashMap<Long,Map<String,Object>>();
        for(long id:wanted){var row=one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,id);if(row!=null)accounts.put(id,row);checkpoint(s);}
        s.actorRow=accounts.get(s.actor);s.ownerRow=input.openingOwnerId()==null?null:accounts.get(input.openingOwnerId());
        s.auth=authorization(s);checkpoint(s);
        var scope=invocation.refresh(()->scopes.attachLocked(principal.instance,account(s.actorRow)),attached->verifyAttached(principal,s.actorRow,s.auth,attached));checkpoint(s);
        if(!principal.instance.hasPermission("account:manage"))throw new BizException(2003,"没有开业资料管理权限");scope.require(shop);
        s.parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=? FOR SHARE",s.tenant,shop);checkpoint(s);if(s.parent==null)throw new BizException(2003,"门店不存在或不可访问");
        var c=new Context(s.tenant,s.actor);
        var stored=one("SELECT "+REQUEST+" FROM opening_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation='PROFILE_SAVE' AND request_id=?",s.tenant,s.actor,input.requestId());checkpoint(s);
        if(stored!=null)throw new RecoverExisting();
        s.time.requireNewWrite();checkpoint(s);
        var ownerAuth=input.openingOwnerId()==null?null:ownerAuthorization(s,input.openingOwnerId());
        if(input.openingOwnerId()!=null){var owner=account(s.ownerRow);if(owner==null||!Integer.valueOf(1).equals(owner.getStatus())||!scopes.ofLocked(owner).allows(shop))throw new BizException(1000,"负责人当前不可选");
            if(!ownerAuth.equals(ownerAuthorization(s,input.openingOwnerId())))throw changed();}
        checkpoint(s);
        var locked=one("SELECT "+PROFILE+" FROM shop_opening_profile WHERE merchant_id=? AND shop_id=? FOR UPDATE",s.tenant,shop);checkpoint(s);
        validateProfile(locked,s);long before=locked==null?0:(Long)locked.get("version");
        if(before!=input.expectedProfileVersion()||before>=Long.MAX_VALUE-1)throw conflict();
        var captured=sources.captureLegacy(s,s.tenant,Set.of(OpeningSourceTx.Key.shop(s.tenant,shop,"FULFILLMENT"),OpeningSourceTx.Key.shop(s.tenant,shop,"OWNER")));checkpoint(s);
        var requests=rows("SELECT "+REQUEST+" FROM opening_request WHERE merchant_id=? ORDER BY id",s.tenant);
        var profiles=rows("SELECT "+PROFILE+" FROM shop_opening_profile WHERE merchant_id=? ORDER BY id",s.tenant);
        Map<String,Object> previous=null;for(var row:profiles)if(Objects.equals(row.get("shop_id"),shop))previous=row;
        if(!Objects.equals(locked,previous))throw changed();
        var audits=rows("SELECT "+AUDIT+" FROM admin_operation_log WHERE merchant_id=? ORDER BY id",s.tenant);checkpoint(s);
        long now=bound(s),next=before+1,profileId=previous==null?ids.nextId():(Long)previous.get("id"),requestId=ids.nextId(),auditId=ids.nextId();
        if(profileId<=0||requestId<=0||auditId<=0||previous==null&&profiles.stream().anyMatch(r->Objects.equals(r.get("id"),profileId))||requests.stream().anyMatch(r->Objects.equals(r.get("id"),requestId))||audits.stream().anyMatch(r->Objects.equals(r.get("id"),auditId)))throw changed();
        var date=OpeningProfileStore.date(now);ObjectNode receipt=receipt(shop,input,Long.toString(profileId),next,now);
        String canonical=input.canonical(s.tenant,s.actor,shop).toString();
        var audit=json.createObjectNode().put("requestId",input.requestId()).put("reason",input.reason()).put("profileVersionBefore",Long.toString(before)).put("profileVersion",Long.toString(next));audit.set("result",receipt.get("result"));
        s.expected=new TreeMap<>();s.expected.put("shop_opening_profile",copyRows(profiles));s.expected.put("opening_request",copyRows(requests));s.expected.put("admin_operation_log",copyRows(audits));
        profiles=s.expected.get("shop_opening_profile");requests=s.expected.get("opening_request");
        profiles.removeIf(row->Objects.equals(row.get("shop_id"),shop));profiles.add(row("id",profileId,"merchant_id",s.tenant,"shop_id",shop,"version",next,"opening_owner_id",input.openingOwnerId(),"fulfillment_mode",input.fulfillmentMode(),"updated_by",s.actor,"created_at",previous==null?date:previous.get("created_at"),"updated_at",date));
        requests.add(row("id",requestId,"merchant_id",s.tenant,"actor_type","ADMIN","actor_id",s.actor,"shop_id",shop,"operation","PROFILE_SAVE","request_id",input.requestId(),"payload_hash",input.hash(s.tenant,s.actor,shop),"contract_version",1,"input_json",canonical,"resource_id",Long.toString(profileId),"resource_version",next,"result_json",receipt.toString(),"result_hash",ShopCalendarInput.hashJson(receipt),"completed_at",date));
        s.expected.get("admin_operation_log").add(row("id",auditId,"merchant_id",s.tenant,"user_id",s.actor,"module","SHOP_OPENING","action","PROFILE_SAVE","target_type","SHOP","target_id",shop,"before_json",null,"after_json",audit.toString(),"ip",null,"created_at",date,"updated_at",date));
        canonical(s.expected);checkpoint(s);
        if(!Objects.equals(locked,one("SELECT "+PROFILE+" FROM shop_opening_profile WHERE merchant_id=? AND shop_id=?",s.tenant,shop)))throw changed();checkpoint(s);
        if(previous==null){if(jdbc.update("INSERT INTO shop_opening_profile(id,merchant_id,shop_id,version,opening_owner_id,fulfillment_mode,updated_by,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?)",profileId,s.tenant,shop,next,input.openingOwnerId(),input.fulfillmentMode(),s.actor,date,date)!=1)throw conflict();}
        else if(jdbc.update("UPDATE shop_opening_profile SET version=?,opening_owner_id=?,fulfillment_mode=?,updated_by=?,updated_at=? WHERE merchant_id=? AND shop_id=? AND id=? AND version=?",next,input.openingOwnerId(),input.fulfillmentMode(),s.actor,date,s.tenant,shop,profileId,before)!=1)throw conflict();
        checkpoint(s);
        if(jdbc.update("INSERT INTO opening_request(id,merchant_id,actor_type,actor_id,shop_id,operation,request_id,payload_hash,contract_version,input_json,resource_id,resource_version,result_json,result_hash,completed_at) VALUES(?,?,'ADMIN',?,?,'PROFILE_SAVE',?,?,1,?,?,?,?,?,?)",requestId,s.tenant,s.actor,shop,input.requestId(),input.hash(s.tenant,s.actor,shop),canonical,Long.toString(profileId),next,receipt.toString(),ShopCalendarInput.hashJson(receipt),date)!=1)throw changed();checkpoint(s);
        if(jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip,created_at,updated_at) VALUES(?,?,?,'SHOP_OPENING','PROFILE_SAVE','SHOP',?,NULL,?,NULL,?,?)",auditId,s.tenant,s.actor,shop,audit.toString(),date,date)!=1)throw changed();checkpoint(s);
        s.phase=Phase.VERIFYING;verifyAuthority(s,input.openingOwnerId());
        if(ownerAuth!=null&&!ownerAuth.equals(ownerAuthorization(s,input.openingOwnerId())))throw changed();
        var actual=new TreeMap<String,List<Map<String,Object>>>();actual.put("shop_opening_profile",rows("SELECT "+PROFILE+" FROM shop_opening_profile WHERE merchant_id=? ORDER BY id",s.tenant));actual.put("opening_request",rows("SELECT "+REQUEST+" FROM opening_request WHERE merchant_id=? ORDER BY id",s.tenant));actual.put("admin_operation_log",rows("SELECT "+AUDIT+" FROM admin_operation_log WHERE merchant_id=? ORDER BY id",s.tenant));
        if(!s.expected.equals(actual))throw changed();checkpoint(s);sources.verifyCaptured(s,captured);checkpoint(s);s.phase=Phase.SEALED;
        sources.finishCaptured(s,captured,Set.of(OpeningSourceTx.Key.shop(s.tenant,shop,"FULFILLMENT"),OpeningSourceTx.Key.shop(s.tenant,shop,"OWNER")),now);
        checkpoint(s);s.phase=Phase.FINISHED;return receipt.deepCopy().put("replayed",false);
    }
    private void verifyAuthority(SaveOwner s,Long ownerId){
        checkpoint(s);if(!Objects.equals(s.actorRow,one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",s.tenant,s.actor))||!s.auth.equals(authorization(s))
                ||!s.merchant.equals(one("SELECT id,status FROM merchant WHERE id=?",s.tenant))||!s.parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",s.tenant,s.shop)))throw changed();
        if(ownerId!=null&&!Objects.equals(s.ownerRow,one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",s.tenant,ownerId)))throw changed();
        checkpoint(s);
    }
    private Map<String,List<Map<String,Object>>> authorization(SaveOwner s){
        return authorization(s.tenant,s.actor,s.actorRow);
    }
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
    private Map<String,List<Map<String,Object>>> ownerAuthorization(SaveOwner s,long owner){return scopeProjection(s.tenant,owner);}
    private void verifyAttached(Principal principal,Map<String,Object> actorRow,Map<String,List<Map<String,Object>>> auth,ShopScope actual){
        if(actorRow==null)throw identityChanged();boolean expectedSuper=principal.superAdmin&&Objects.equals(actorRow.get("is_super"),1L);
        Set<String> expectedPermissions=new HashSet<>();for(var row:auth.getOrDefault("dictionary",auth.get("permissions")))expectedPermissions.add((String)row.get("perm_code"));
        if(!expectedSuper)expectedPermissions.retainAll(principal.permissions);
        ShopScope.Mode mode;try{mode=ShopScope.Mode.valueOf((String)actorRow.get("scope_mode"));}catch(RuntimeException e){mode=ShopScope.Mode.NONE;}
        Set<Long> ids=new TreeSet<>();if(mode==ShopScope.Mode.SET)for(var row:auth.get("parents"))ids.add((Long)row.get("id"));
        var expectedScope=new ShopScope(mode,ids,actorRow.get("authorization_version")==null?0:(Long)actorRow.get("authorization_version"));
        var u=UserContext.get();if(expectedSuper!=u.isSuperAdmin()||!expectedPermissions.equals(u.getPermissions())||!expectedScope.equals(actual)||!actual.equals(u.getShopScope()))throw identityChanged();
    }
    private static void validateProfile(Map<String,Object> row,SaveOwner s){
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
    private Request request(Map<String,Object> r){return new Request((Long)r.get("shop_id"),((Long)r.get("contract_version")).intValue(),r.get("input_json").toString(),(String)r.get("payload_hash"),(String)r.get("resource_id"),(Long)r.get("resource_version"),r.get("result_json").toString(),(String)r.get("result_hash"),OpeningProfileStore.epoch((LocalDateTime)r.get("completed_at")));}
    private Map<String,Object> one(String sql,Object...args){var rows=rows(sql,args);return rows.size()==1?rows.get(0):null;}
    private List<Map<String,Object>> rows(String sql,Object...args){var out=new ArrayList<Map<String,Object>>();for(var raw:jdbc.queryForList(sql,args)){var normalized=new TreeMap<String,Object>();raw.forEach((key,value)->normalized.put(key,normalize(key,value)));out.add(normalized);}return out;}
    private static Map<String,Object> row(Object...pairs){var r=new TreeMap<String,Object>();for(int i=0;i<pairs.length;i+=2)r.put((String)pairs[i],normalize((String)pairs[i],pairs[i+1]));return r;}
    private static Object normalize(String key,Object value){if(value==null)return null;if(key.endsWith("_json"))return ShopResourceInput.strict(value.toString());return value instanceof Number n?n.longValue():value instanceof java.sql.Timestamp t?t.toLocalDateTime():value;}
    private static void canonical(Map<String,List<Map<String,Object>>> projection){projection.values().forEach(rows->rows.sort(Comparator.comparingLong(r->(Long)r.get("id"))));}
    private static BizException identityChanged(){return new BizException(2001,"保存身份已变化");}
    private static BizException changed(){return new BizException(3013,"开业资料写入依据已变化，请保留原申请核对");}
    private ObjectNode replay(Context c,long shop,OpeningProfileInput input,Request r){
        if(r.shop!=shop)throw conflict();var receipt=verified(c,input.requestId(),r);if(!input.hash(c.tenant,c.actor,shop).equals(r.payload))throw conflict();return receipt.put("replayed",true);
    }
    public RequestResult request(long shop,String operation,String key){
        OpeningWriterOwners.entry();ShopResourceInput.request(key==null?NullNode.instance:TextNode.valueOf(key));
        if(shop<=0)throw new BizException(1000,"门店参数不正确");
        if(!"PROFILE_SAVE".equals(operation)){if(operation!=null&&Set.of("CHECK_RUN","MATERIAL_ADD","TRIAL_CREATE","TRIAL_STEP").contains(operation))throw new BizException(3013,"此开业操作尚未开放");throw new BizException(1000,"开业操作类型不正确");}
        entry();var invocation=new Invocation();var result=history(shop,key,null,HISTORY_ENTRY,gate.requireDeployment(HISTORY_ENTRY),invocation);
        return new RequestResult(1,operation,key,result==null?"NOT_FOUND":"SUCCEEDED",result);
    }
    private ObjectNode history(long shop,String key,OpeningProfileInput input,String entry,OpeningDeploymentAuthority.Deployment deployment,Invocation invocation){
        invocation.verify();var principal=invocation.identity.principal;
        var value=historyTx.execute(status->{
            invocation.verify();var physical=OpeningLocalConnectionBinding.authorization(jdbc,deployment,entry);invocation.verify();
            long tenant=principal.tenant,actor=principal.actor;
            var merchant=one("SELECT id,status FROM merchant WHERE id=?",tenant);invocation.verify();
            if(merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)merchant.get("status")).intValue()))throw new BizException(2001,"商户当前不可访问");
            var account=one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",tenant,actor);
            var authority=authorization(tenant,actor,account);invocation.verify();
            var scope=invocation.refresh(()->scopes.resolve(principal.instance),attached->verifyAttached(principal,account,authority,attached));
            if(!principal.instance.hasPermission("account:manage"))throw new BizException(2003,"没有开业资料管理权限");scope.require(shop);
            var parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",tenant,shop);invocation.verify();if(parent==null)throw new BizException(2003,"门店不存在或不可访问");
            physical.verify();enabled();
            physical.authorizeHistory(gate.requireHistoryRead(entry));invocation.verify();
            var c=new Context(tenant,actor);var original=find(c,key);invocation.verify();physical.verify();
            ObjectNode result=null;
            if(original!=null){
                if(input!=null)result=replay(c,shop,input,original);
                else if(original.shop==shop)result=verified(c,key,original).put("replayed",true);
            }
            // Current authorization and exact receipt are re-read with ordinary SELECTs only.
            if(!Objects.equals(account,one("SELECT "+ACCOUNT+" FROM admin_user WHERE merchant_id=? AND id=?",tenant,actor))
                    ||!authority.equals(authorization(tenant,actor,account))
                    ||!merchant.equals(one("SELECT id,status FROM merchant WHERE id=?",tenant))
                    ||!parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",tenant,shop)))throw identityChanged();
            if(!Objects.equals(original,find(c,key)))throw changed();invocation.verify();physical.verify();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void beforeCommit(boolean readOnly){invocation.verify();physical.verify();if(!readOnly)throw changed();}
            });
            return result;
        });
        invocation.verify();return value;
    }
    private Request find(Context c,String key){
        var rows=jdbc.query("SELECT shop_id,contract_version,input_json,payload_hash,resource_id,resource_version,result_json,result_hash,completed_at FROM opening_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation='PROFILE_SAVE' AND request_id=?",(r,n)->new Request(r.getLong(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getLong(6),r.getString(7),r.getString(8),OpeningProfileStore.epoch(r.getObject(9,LocalDateTime.class))),c.tenant,c.actor,key);return rows.isEmpty()?null:rows.get(0);
    }
    private ObjectNode verified(Context c,String key,Request r){
        try{
            if(r.contract!=1||r.completed==null||r.version<1||r.version>=Long.MAX_VALUE)throw new IllegalArgumentException();
            long profileId=ShopResourceInput.decimal(TextNode.valueOf(r.resourceId),true);if(profileId<=0)throw new IllegalArgumentException();
            JsonNode stored=ShopResourceInput.strict(r.input);if(!stored.isObject())throw new IllegalArgumentException();ObjectNode envelope=((ObjectNode)stored).deepCopy();envelope.remove(List.of("merchantId","actorType","actorId","shopId","operation"));
            var input=OpeningProfileInput.parse(envelope.toString(),null);
            if(!input.requestId().equals(key)||!input.canonical(c.tenant,c.actor,r.shop).equals(stored)||!input.hash(c.tenant,c.actor,r.shop).equals(r.payload)||input.expectedProfileVersion()+1!=r.version)throw new IllegalArgumentException();
            ObjectNode expected=receipt(r.shop,input,r.resourceId,r.version,r.completed);JsonNode actual=ShopResourceInput.strict(r.result);
            if(!expected.equals(actual)||!ShopCalendarInput.hashJson(actual).equals(r.hash))throw new IllegalArgumentException();return expected;
        }catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    private ObjectNode receipt(long shop,OpeningProfileInput input,String id,long version,long time){
        var profile=new ShopOpeningService.Profile(Long.toString(version),input.openingOwnerId()==null?null:input.openingOwnerId().toString(),null,input.openingOwnerId()==null?"UNASSIGNED":"ACTIVE",input.fulfillmentMode(),time);
        var r=json.createObjectNode().put("contractVersion",1).put("operation","PROFILE_SAVE").put("requestId",input.requestId()).put("shopId",Long.toString(shop)).put("resourceId",id).put("resourceVersion",Long.toString(version)).put("completedAt",time);r.set("result",json.valueToTree(profile));return r;
    }
    private static BizException conflict(){return new BizException(3014,"开业资料或原申请已变化，请先核对原结果");}
}
