package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.entitlement.service.ResourceAdmission;
import com.dining.saas.module.entitlement.service.ResourceAdmission.Context;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.sql.*;
import java.time.*;
import java.util.*;

/** One resource command per RC transaction; every successful intent has an immutable receipt. */
@Service @RequiredArgsConstructor
@Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
public class ShopResourceService {
    private final ResourceAdmission admission;
    private final ShopQuotaReader sources;
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    private final ObjectMapper json;
    private final SecretCipher cipher;
    private final ResourceReceiptCodec receipts;
    private final ShopArchiveInspector archiveInspector;
    private final ShopArchiveParents archiveParents;
    private final Clock clock;
    private final OpeningWriterTx writer;
    private final OpeningShopAuthorization authorization;
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private record Row(long id,String name,int type,byte[] phone,String province,String city,String address,int status,int business,Long opened,Long archived,long version){}
    public record View(String id,String name,int type,String contactPhone,String province,String city,String address,int status,int businessStatus,String lifecycle,Long openedAt,Long archivedAt,String resourceVersion,Boolean quotaCounted){}
    public record HourView(String id,int dayType,String openTime,String closeTime,int status){}
    public record HoursView(String shopId,String resourceVersion,List<HourView> hours){}
    public record QuotaView(boolean scopeRestricted,EntitlementView.Quota quota,String entitlementVersion,long evaluatedAt,List<String> reasonCodes){}
    public record RequestResult(String operation,String requestId,String state,JsonNode receipt){}
    public record LegacyResult(String state,String shopId,boolean legacy){}
    public record ArchivePreview(String shopId,String resourceVersion,boolean canArchive,List<ShopArchiveInspector.Blocker> blockers,long evaluatedAt){}
    private record LegacyRow(long tenant,String business,String raw,Long expires){}
    private record RequestRow(long id,long shop,String payload,String status,int contract,String raw,String hash,Long created,Long completed){}

    public PageResult<View> list(long page,long pageSize,String lifecycle,String keyword){
        if(page<1 || pageSize<1 || pageSize>100 || page>Long.MAX_VALUE/pageSize)throw new BizException(1000,"分页范围不正确");
        if(lifecycle==null)lifecycle="ALL";if(!Set.of("ALL","OPENED","ARCHIVED","UNVERIFIED").contains(lifecycle))throw new BizException(1000,"门店状态筛选不正确");
        keyword=keyword==null?"":keyword.trim();if(keyword.length()>128)throw new BizException(1000,"搜索内容过长");
        Context c=admission.beginRead(false,true);var state=admission.current(c);var usage=sources.read(c.tenant(),state.view().entitlementVersion()!=null);
        StringBuilder where=new StringBuilder("merchant_id=?");List<Object> args=new ArrayList<>();args.add(c.tenant());
        if(c.scope().mode()==ShopScope.Mode.NONE)return PageResult.of(page,pageSize,0,List.of());
        if(c.scope().mode()==ShopScope.Mode.SET)in(where,args,"id",c.scope().shopIds());
        if(!lifecycle.equals("ALL")){List<Long> candidates=new ArrayList<>();for(var e:usage.lifecycles().entrySet())if(lifecycle.equals(e.getValue()))candidates.add(e.getKey());if(candidates.isEmpty())return PageResult.of(page,pageSize,0,List.of());in(where,args,"id",candidates);}
        if(!keyword.isEmpty()){where.append(" AND name LIKE ? ESCAPE '!'");args.add("%"+keyword.replace("!","!!").replace("%","!%").replace("_","!_")+"%");}
        Long count=jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE "+where,Long.class,args.toArray());args.add(pageSize);args.add((page-1)*pageSize);
        var rows=jdbc.query("SELECT * FROM shop WHERE "+where+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->row(r),args.toArray());
        return PageResult.of(page,pageSize,count,rows.stream().map(r->view(r,usage.lifecycles().getOrDefault(r.id(),"UNVERIFIED"))).toList());
    }
    public View detail(long shop){Context c=admission.beginRead(false,true);Row r=visible(c,shop,false);return view(r,life(c,shop));}
    public QuotaView quota(){Context c=admission.beginRead(true,true);if(c.scope().mode()!=ShopScope.Mode.ALL)return new QuotaView(true,null,null,clock.millis(),List.of("SCOPE_RESTRICTED"));var v=admission.current(c).view();return new QuotaView(false,ResourceAdmission.shop(admission.current(c)),v.entitlementVersion(),v.evaluatedAt(),v.reasonCodes());}
    public HoursView hours(long shop){Context c=admission.beginRead(true,true);Row r=visible(c,shop,false);return new HoursView(Long.toString(shop),Long.toString(r.version()),jdbc.query("SELECT id,day_type,open_time,close_time,status FROM business_hour WHERE merchant_id=? AND shop_id=? ORDER BY day_type,open_time,id",(rs,n)->new HourView(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getInt(5)),c.tenant(),shop));}
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode create(ShopResourceInput input){
        writer.creationBoundary();var validated=validatedCreate(input);var invocation=authorization.invocation();
        return writer.create(()->creationHistory(validated.requestId(),validated,invocation),()->createIntent(validated),invocation::verify);
    }
    private static ShopResourceInput validatedCreate(ShopResourceInput input){
        if(input==null||input.input()==null||input.expectedVersion()!=null)throw new BizException(1000,"门店参数不正确");
        var raw=input.input().deepCopy().put("contractVersion",2).put("requestId",input.requestId());
        return ShopResourceInput.parse(raw.toString(),"CREATE",null);
    }
    private JsonNode creationHistory(String key,ShopResourceInput input,OpeningShopAuthorization.Invocation invocation){
        return commandHistory(OpeningWriterTx.Command.CREATE,null,key,input,invocation);
    }
    private JsonNode commandHistory(OpeningWriterTx.Command command,Long shop,String key,ShopResourceInput input,OpeningShopAuthorization.Invocation invocation){
        boolean requireAllBeforeLookup=command.all&&(input!=null||command==OpeningWriterTx.Command.CREATE);
        var auth=authorization.authorize(invocation,requireAllBeforeLookup,shop);var c=auth.context();writer.authorizeCreationHistory();
        var original=find(c,command.name(),key);invocation.verify();writer.checkCreation();ObjectNode result=null;Map<String,Object> parent=null;
        if(original!=null){
            if(command.all)c.requireAll();
            parent=authorization.parent(c,original.shop());
            if(input!=null&&(shop!=null&&shop!=original.shop()||!Objects.equals(original.payload(),input.hash(c.tenant(),c.actor(),command.name(),shop))))throw conflict();
            result=verified(original,command.name(),key).put("replayed",true);
        }
        authorization.verify(invocation,auth);
        // A first miss is a valid observation: a competing commit is recovered under the write lock.
        if(original!=null&&(!Objects.equals(original,find(c,command.name(),key))||!parent.equals(authorization.parent(c,original.shop()))))throw new BizException(3013,"原资源回执已变化");
        invocation.verify();writer.checkCreation();return result;
    }
    private JsonNode maintain(long shop,ShopResourceInput input,OpeningWriterTx.Command command){
        writer.creationBoundary();if(shop<=0||input==null||input.input()==null||input.expectedVersion()==null)throw new BizException(1000,"门店参数不正确");
        var raw=input.input().deepCopy().put("contractVersion",2).put("requestId",input.requestId()).put("expectedVersion",Long.toString(input.expectedVersion()));
        var validated=ShopResourceInput.parse(raw.toString(),command.name(),null);var invocation=authorization.invocation();
        return writer.command(command,()->commandHistory(command,shop,validated.requestId(),validated,invocation),
                ()->switch(command){case UPDATE,HOURS->change(shop,validated,command.name());case ARCHIVE,RESTORE->lifecycle(shop,validated,command==OpeningWriterTx.Command.RESTORE);default->throw new IllegalStateException("Not a maintenance command");},invocation::verify);
    }
    private JsonNode createIntent(ShopResourceInput input){
        Context c=admission.begin(true);c.requireAll();String payload=input.hash(c.tenant(),c.actor(),"CREATE",null);RequestRow old=find(c,"CREATE",input.requestId());
        if(old!=null)throw new OpeningWriterTx.RecoverCreation();
        var quota=admission.prepareShopCreate(c);long shop=ids.nextId(),request=ids.nextId(),now=clock.millis();var n=input.input();byte[] phone=phone(n.path("contactPhone").textValue());
        writer.prepareNewShop(c.tenant(),shop,request,input.requestId(),payload,n.path("name").textValue(),n.path("type").intValue(),phone,text(n,"province"),text(n,"city"),n.path("address").textValue(),now,n.get("businessHours"));
        long guard=incrementGuard(c);
        admission.reserveShopCommand(c,shop,1,guard);
        if(!writer.insertNewShop())jdbc.update("INSERT INTO shop(id,merchant_id,name,type,contact_phone_enc,province,city,address,status,business_status,opened_at,opened_source,opened_reference,resource_version,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,1,0,?,'RESOURCE_CREATE',?,1,?,?)",shop,c.tenant(),n.path("name").textValue(),n.path("type").intValue(),phone,text(n,"province"),text(n,"city"),n.path("address").textValue(),date(now),"resource_request:"+request,date(now),date(now));
        if(!writer.insertNewShopHours())replaceHours(c,shop,n.get("businessHours"));Row row=visible(c,shop,true);ObjectNode receipt=receipt("CREATE",input.requestId(),row,"OPENED",guard,quota,now);
        persist(c,request,"CREATE",input,payload,row,null,receipt,now);writer.advance(c.tenant(),shop,"SHOP","CALENDAR","SERVICE");return receipt.deepCopy().put("replayed",false);
    }
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode update(long shop,ShopResourceInput input){return maintain(shop,input,OpeningWriterTx.Command.UPDATE);}
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode saveHours(long shop,ShopResourceInput input){return maintain(shop,input,OpeningWriterTx.Command.HOURS);}
    private JsonNode change(long shop,ShopResourceInput input,String operation){
        Context c=admission.begin(true);Row before=visible(c,shop,true);String payload=input.hash(c.tenant(),c.actor(),operation,shop);RequestRow old=find(c,operation,input.requestId());
        if(old!=null)throw new OpeningWriterTx.RecoverCreation();
        if(operation.equals("HOURS") && jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar WHERE merchant_id=? AND shop_id=?",Integer.class,c.tenant(),shop)>0)
            throw new BizException(3013,"该店已配置完整日历，请使用营业日历维护");
        if(input.expectedVersion()!=before.version())throw conflict();
        if(!Set.of(0,1).contains(before.status()) || !Set.of(0,1).contains(before.business()))
            throw new BizException(3013,"门店当前使用或接单状态待核对，请勿直接启用");
        var current=admission.current(c);String version=current.view().entitlementVersion();if(version==null)throw new BizException(3013,"门店资源版本待配置");
        String lifecycle=life(c,shop);List<Object> args=new ArrayList<>();StringBuilder changes=new StringBuilder("resource_version=resource_version+1");
        if(operation.equals("UPDATE")){
            JsonNode patch=input.input().get("patch");boolean enable=patch.path("status").asInt(-1)==1 || patch.path("businessStatus").asInt(-1)==1;
            if(enable){if(!lifecycle.equals("OPENED"))throw new BizException(3013,"门店生命周期待核对，请勿直接启用");c.permit().requireShopEnable(shop);}
            int status=patch.has("status")?patch.path("status").intValue():before.status();int business=patch.has("businessStatus")?patch.path("businessStatus").intValue():before.business();
            if(status==0 && business==1){if(patch.path("status").asInt(-1)==0 && !patch.has("businessStatus")){business=0;changes.append(",business_status=0");}else throw new BizException(1000,"停用门店不能接单");}
            Map<String,String> columns=Map.of("name","name","type","type","contactPhone","contact_phone_enc","province","province","city","city","address","address","status","status","businessStatus","business_status");
            for(var fields=patch.fields();fields.hasNext();){var e=fields.next();changes.append(',').append(columns.get(e.getKey())).append("=?");JsonNode v=e.getValue();args.add(e.getKey().equals("contactPhone")?phone(v.textValue()):v.isNull()?null:v.isIntegralNumber()?v.intValue():v.textValue());}
        }
        if(before.version()==Long.MAX_VALUE)throw conflict();
        writer.capture(c.tenant(),shop,operation.equals("HOURS")?"CALENDAR":"SHOP");
        admission.reserveShopCommand(c,shop,before.version()+1,Long.parseLong(version));
        args.add(c.tenant());args.add(shop);args.add(before.version());
        if(jdbc.update("UPDATE shop SET "+changes+" WHERE merchant_id=? AND id=? AND resource_version=?",args.toArray())!=1)throw conflict();
        if(operation.equals("HOURS"))replaceHours(c,shop,input.input().get("hours"));Row after=visible(c,shop,true);long now=clock.millis();ObjectNode receipt=receipt(operation,input.requestId(),after,lifecycle,Long.parseLong(version),ResourceAdmission.shop(admission.current(c)),now);
        persist(c,ids.nextId(),operation,input,payload,after,before,receipt,now);writer.advance(c.tenant(),shop,operation.equals("HOURS")?"CALENDAR":"SHOP");return receipt.deepCopy().put("replayed",false);
    }
    @Transactional(propagation=Propagation.SUPPORTS)
    public RequestResult request(String operation,String key){
        writer.creationBoundary();validateOperation(operation);ShopResourceInput.request(key==null?NullNode.instance:TextNode.valueOf(key));
        var command=OpeningWriterTx.Command.valueOf(operation);var invocation=authorization.invocation();
        var result=writer.requestCommand(command,()->commandHistory(command,null,key,null,invocation),invocation::verify);
        return new RequestResult(operation,key,result==null?"NOT_FOUND":"SUCCEEDED",result);
    }
    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED,timeout=10)
    public ArchivePreview archivePreview(long shop){
        Context c=admission.beginRead(true,true);c.requireAll();Row row=visible(c,shop,false);
        var blockers=new ArrayList<>(archiveInspector.inspect(c.tenant(),shop));
        if(!"OPENED".equals(life(c,shop)) || !Set.of(0,1).contains(row.status()) || !Set.of(0,1).contains(row.business()))
            blockers.add(new ShopArchiveInspector.Blocker("UNKNOWN_BUSINESS_STATE",null,"UNKNOWN",null));
        return new ArchivePreview(Long.toString(shop),Long.toString(row.version()),blockers.isEmpty(),List.copyOf(blockers),clock.millis());
    }
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode archive(long shop,ShopResourceInput input){return maintain(shop,input,OpeningWriterTx.Command.ARCHIVE);}
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode restore(long shop,ShopResourceInput input){return maintain(shop,input,OpeningWriterTx.Command.RESTORE);}
    private JsonNode lifecycle(long shop,ShopResourceInput input,boolean restore){
        String operation=restore?"RESTORE":"ARCHIVE";Context c=admission.begin(true);c.requireAll();Row before=visible(c,shop,true);
        String payload=input.hash(c.tenant(),c.actor(),operation,shop);RequestRow old=find(c,operation,input.requestId());
        if(old!=null)throw new OpeningWriterTx.RecoverCreation();
        if(input.expectedVersion()!=before.version() || before.version()==Long.MAX_VALUE)throw conflict();
        var usage=sources.read(c.tenant(),c.permit().facts().version()!=null);String life=usage.lifecycles().get(shop);
        if("UNVERIFIED".equals(life)||life==null||!Set.of(0,1).contains(before.status())||!Set.of(0,1).contains(before.business()))throw new BizException(3013,"门店来源或状态待核对");
        if(!(restore?"ARCHIVED":"OPENED").equals(life))throw conflict();
        ShopArchiveParents.Locked parents=null;EntitlementView.Quota afterQuota;
        if(restore)afterQuota=admission.prepareShopCreate(c);
        else{
            parents=archiveParents.lock(c.tenant(),shop);requireNoBusiness(c.tenant(),shop);
            var quota=ResourceAdmission.shop(admission.current(c));Long used=quota.used()==null?null:quota.used()-1;
            if(used!=null&&used<0)throw new BizException(3013,"门店用量待核对");
            Long over=null;
            if(used!=null){
                if("LIMITED".equals(quota.mode()) && quota.limit()!=null)over=Math.max(used-quota.limit(),0L);
                else if("UNLIMITED".equals(quota.mode()))over=0L;
            }
            afterQuota=new EntitlementView.Quota("SHOP",quota.mode(),quota.limit(),used,over,"OPENED_NOT_ARCHIVED",quota.countingStatus());
        }
        var original=opening(c.tenant(),shop);long request=ids.nextId(),now=clock.millis();
        writer.capture(c.tenant(),shop,"SHOP","SERVICE");long guard=incrementGuard(c);
        admission.reserveShopCommand(c,shop,before.version()+1,guard);
        int changed=restore?jdbc.update("UPDATE shop SET archived_at=NULL,archive_reason=NULL,archived_by=NULL,archived_reference=NULL,business_status=0,resource_version=resource_version+1 WHERE merchant_id=? AND id=? AND resource_version=?",c.tenant(),shop,before.version()):
                jdbc.update("UPDATE shop SET archived_at=?,archive_reason=?,archived_by=?,archived_reference=?,business_status=0,resource_version=resource_version+1 WHERE merchant_id=? AND id=? AND resource_version=?",date(now),input.input().path("reason").asText(),c.actor(),"resource_request:"+request,c.tenant(),shop,before.version());
        if(changed!=1)throw conflict();Row after=visible(c,shop,true);String resultLife=restore?"OPENED":"ARCHIVED";
        ObjectNode receipt=receipt(operation,input.requestId(),after,resultLife,guard,afterQuota,now);persist(c,request,operation,input,payload,after,before,receipt,now);
        Map<Long,String> expected=new HashMap<>(usage.lifecycles());expected.put(shop,resultLife);var lockedParents=parents;
        var finalRow=jdbc.queryForMap("SELECT status,business_status,archived_at,archive_reason,archived_by,archived_reference,resource_version FROM shop WHERE merchant_id=? AND id=?",c.tenant(),shop);
        writer.beforeSource(()->{
                if(!original.equals(opening(c.tenant(),shop)) || !finalRow.equals(jdbc.queryForMap("SELECT status,business_status,archived_at,archive_reason,archived_by,archived_reference,resource_version FROM shop WHERE merchant_id=? AND id=?",c.tenant(),shop)))throw new BizException(3013,"门店生命周期字段已变化");
                if(lockedParents!=null){archiveParents.assertUnchanged(lockedParents);requireNoBusiness(c.tenant(),shop);}
                var finalUsage=sources.read(c.tenant(),true);
                if(!expected.equals(finalUsage.lifecycles()) || !Objects.equals(afterQuota.used(),finalUsage.used()) || !afterQuota.countingStatus().equals(finalUsage.countingStatus()))throw new BizException(3013,"门店来源或用量已变化，请核对原申请");
        });
        writer.advance(c.tenant(),shop,"SHOP","SERVICE");
        return receipt.deepCopy().put("replayed",false);
    }
    private Map<String,Object> opening(long tenant,long shop){return jdbc.queryForMap("SELECT opened_at,opened_source,opened_reference,created_at FROM shop WHERE merchant_id=? AND id=?",tenant,shop);}
    private void requireNoBusiness(long tenant,long shop){if(!archiveInspector.inspect(tenant,shop).isEmpty())throw new BizException(3013,"门店仍有未完成或待核对业务，请重新查看归档检查");}
    @Transactional(propagation=Propagation.SUPPORTS)
    public LegacyResult legacy(String key){
        writer.creationBoundary();var invocation=authorization.invocation();return writer.legacyCreation(()->{
            var auth=authorization.authorize(invocation,true,null);writer.authorizeCreationHistory();var result=legacyLookup(auth.context(),key);
            authorization.verify(invocation,auth);return result;
        },invocation::verify);
    }
    private LegacyResult legacyLookup(Context c,String key){
        if(key==null || key.isEmpty() || key.length()>200)return new LegacyResult("UNKNOWN",null,true);
        String full="shop:create:"+c.tenant()+":"+key;Set<Long> found=new HashSet<>();boolean malformed=false;
        for(String table:List.of("idempotent_record","idempotent_commit")){
            var rows=jdbc.query("SELECT merchant_id,biz_type,result_json,expire_at FROM "+table+" WHERE BINARY idempotent_key=BINARY ?",(rs,n)->new LegacyRow(rs.getLong("merchant_id"),rs.getString("biz_type"),rs.getString("result_json"),time(rs,"expire_at")),full);
            for(var r:rows)try{
                if(r.tenant()!=c.tenant() || !"shop:create".equals(r.business()) || r.expires()==null || r.expires()<=clock.millis())throw new IllegalArgumentException();
                JsonNode value=ShopResourceInput.strict(r.raw());if(!value.path("code").isIntegralNumber() || !value.path("code").canConvertToInt() || value.path("code").intValue()!=0)throw new IllegalArgumentException();JsonNode id=value.get("data");long shop=id!=null&&id.isIntegralNumber()&&id.canConvertToLong()?id.longValue():ShopResourceInput.decimal(id,true);if(shop<=0)throw new IllegalArgumentException();found.add(shop);
            }catch(Exception e){malformed=true;}
        }
        if(malformed || found.size()!=1)return new LegacyResult("UNKNOWN",null,true);long shop=found.iterator().next();if(jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id=?",Long.class,c.tenant(),shop)!=1)return new LegacyResult("UNKNOWN",null,true);return new LegacyResult("LOCATED",Long.toString(shop),true);
    }
    private ObjectNode verified(RequestRow r,String op,String key){
        if(!"SUCCEEDED".equals(r.status()) || r.contract()!=2 || r.created()==null || r.completed()==null || r.completed()<r.created())throw new BizException(3013,"原资源回执待核对");return receipts.verify(r.raw(),r.hash(),op,key,r.shop(),r.completed());
    }
    private RequestRow find(Context c,String op,String key){var r=jdbc.query("SELECT * FROM resource_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation=? AND BINARY request_id=BINARY ?",(rs,n)->new RequestRow(rs.getLong("id"),rs.getLong("resource_id"),rs.getString("payload_hash"),rs.getString("status"),rs.getInt("contract_version"),rs.getString("result_json"),rs.getString("result_hash"),time(rs,"created_at"),time(rs,"completed_at")),c.tenant(),c.actor(),op,key);return r.isEmpty()?null:r.get(0);}
    private void persist(Context c,long request,String op,ShopResourceInput input,String payload,Row after,Row before,ObjectNode receipt,long now){
        String raw=receipt.toString(),hash=ShopResourceInput.sha(raw);receipts.verify(raw,hash,op,input.requestId(),after.id(),now);
        jdbc.update("INSERT INTO resource_request(id,merchant_id,actor_id,actor_type,operation,request_id,contract_version,payload_hash,resource_id,status,result_json,result_hash,created_at,completed_at) VALUES(?,?,?,'ADMIN',?,?,2,?,?,'SUCCEEDED',?,?,?,?)",request,c.tenant(),c.actor(),op,input.requestId(),payload,after.id(),raw,hash,date(now),date(now));
        ObjectNode audit=json.createObjectNode().put("operation",op).put("requestId",input.requestId()).put("resourceVersion",Long.toString(after.version())).put("entitlementVersion",receipt.path("entitlementVersion").asText()).put("status",after.status()).put("businessStatus",after.business()).put("reason",input.input().path("reason").asText());
        if(before!=null)audit.put("previousResourceVersion",Long.toString(before.version()));
        if(Set.of("ARCHIVE","RESTORE").contains(op))audit.put("lifecycle",receipt.path("lifecycle").asText())
                .put("previousLifecycle",op.equals("ARCHIVE")?"OPENED":"ARCHIVED")
                .put("previousEntitlementVersion",Long.toString(c.permit().facts().version()))
                .put("previousStatus",before.status()).put("previousBusinessStatus",before.business());
        long auditId=ids.nextId();writer.planNewShopAudit(c.tenant(),after.id(),auditId,c.actor(),op,audit.toString(),now);
        jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,after_json,created_at,updated_at) VALUES(?,?,?,'SHOP_RESOURCE',?,'SHOP',?,?,?,?)",auditId,c.tenant(),c.actor(),op,after.id(),audit.toString(),date(now),date(now));
    }
    private ObjectNode receipt(String op,String key,Row r,String lifecycle,long guard,EntitlementView.Quota quota,long now){
        ObjectNode n=json.createObjectNode().put("contractVersion",2).put("operation",op).put("requestId",key).put("shopId",Long.toString(r.id())).put("resourceVersion",Long.toString(r.version())).put("entitlementVersion",Long.toString(guard)).put("lifecycle",lifecycle).put("status",r.status()).put("businessStatus",r.business()).put("completedAt",now);nullable(n,"openedAt",r.opened());nullable(n,"archivedAt",r.archived());n.set("quota",json.valueToTree(quota));return n;
    }
    private void replaceHours(Context c,long shop,JsonNode hours){jdbc.update("DELETE FROM business_hour WHERE merchant_id=? AND shop_id=?",c.tenant(),shop);for(JsonNode h:hours)jdbc.update("INSERT INTO business_hour(id,merchant_id,shop_id,day_type,open_time,close_time,status) VALUES(?,?,?,?,?,?,1)",ids.nextId(),c.tenant(),shop,h.path("dayType").intValue(),h.path("openTime").textValue(),h.path("closeTime").textValue());}
    private long incrementGuard(Context c){Long old=c.permit().facts().version();if(old==null || old==Long.MAX_VALUE || jdbc.update("UPDATE merchant_entitlement_guard SET version=version+1 WHERE merchant_id=? AND version=?",c.tenant(),old)!=1)throw new BizException(3013,"权益版本待核对");return old+1;}
    private Row visible(Context c,long shop,boolean lock){c.scope().require(shop);var rows=jdbc.query("SELECT * FROM shop WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),(rs,n)->row(rs),c.tenant(),shop);if(rows.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");return rows.get(0);}
    private String life(Context c,long shop){return sources.read(c.tenant(),admission.current(c).view().entitlementVersion()!=null).lifecycles().getOrDefault(shop,"UNVERIFIED");}
    private View view(Row r,String life){String phone=r.phone()==null?null:cipher.decryptToString(r.phone());return new View(Long.toString(r.id()),r.name(),r.type(),phone,r.province(),r.city(),r.address(),r.status(),r.business(),life,r.opened(),r.archived(),Long.toString(r.version()),life.equals("UNVERIFIED")?null:life.equals("OPENED"));}
    private byte[] phone(String text){byte[] packed=cipher.encryptString(text);if(packed.length>64 || !cipher.decryptToString(packed).equals(text))throw new BizException(1000,"联系电话无法安全保存");return packed;}
    private static Row row(ResultSet r)throws SQLException{return new Row(r.getLong("id"),r.getString("name"),r.getInt("type"),r.getBytes("contact_phone_enc"),r.getString("province"),r.getString("city"),r.getString("address"),r.getInt("status"),r.getInt("business_status"),time(r,"opened_at"),time(r,"archived_at"),r.getLong("resource_version"));}
    private static Long time(ResultSet r,String k)throws SQLException{LocalDateTime t=r.getObject(k,LocalDateTime.class);return t==null?null:t.atZone(ZONE).toInstant().toEpochMilli();}
    private static LocalDateTime date(long ms){return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms),ZONE);}
    private static String text(JsonNode n,String k){return n.path(k).isNull()?null:n.path(k).textValue();}
    private static void nullable(ObjectNode n,String k,Long v){if(v==null)n.putNull(k);else n.put(k,v);}
    private static void in(StringBuilder sql,List<Object> args,String column,Collection<Long> values){sql.append(" AND ").append(column).append(" IN(").append(String.join(",",Collections.nCopies(values.size(),"?"))).append(')');args.addAll(values);}
    private static void validateOperation(String operation){if(!ShopResourceInput.OPERATIONS.contains(operation))throw new BizException(1000,"资源操作类型不正确");}
    private static BizException conflict(){return new BizException(3014,"原申请内容或门店版本已变化，请先核对原结果");}
}
