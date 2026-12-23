package com.dining.saas.module.exception.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.exception.dto.ExceptionInput;
import com.dining.saas.module.exception.dto.ExceptionInput.Policy;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import static com.dining.saas.module.exception.service.ExceptionStore.*;

/** Narrow exception.notify outbox. External channels are deliberately not configured in this release. */
@Service
public class ExceptionNotificationService {
    static final Set<String> TRANSACTION_TYPES=Set.of("REFUND_REVIEW","PAYMENT_REVIEW","ASSET_ADJUSTMENT_REVIEW");
    static final Set<String> SHOP_TYPES=Set.of("KDS_DELIVERY","PRINT_DELIVERY");
    private final ExceptionStore s;private final ExceptionAccess access;private long routeAfterId;
    public ExceptionNotificationService(ExceptionStore s,ExceptionAccess access){this.s=s;this.access=access;}
    public Map<String,Object> policy(boolean platform,String type,Long shop){var a=policyActor(platform,type,shop,false);return policyView(load(type,a.merchant(),shop,false),type,a.merchant(),shop);}
    public Map<String,Object> savePolicy(boolean platform,String type,Long shop,Policy input){return s.transaction(()->{
        TreeSet<Long> actors=new TreeSet<>();actors.add(UserContext.getUserId());if(input.primaryActorId()!=null)actors.add(input.primaryActorId());if(input.backupActorId()!=null)actors.add(input.backupActorId());
        for(long actor:actors)if(platform)s.db.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",actor);else s.db.queryForList("SELECT id FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",com.dining.saas.tenant.TenantContext.getTenantId(),actor);
        var a=policyActor(platform,type,shop,true);
        // Dictionary/merchant parent serializes first-row configuration without a race on an absent row.
        if(platform)s.db.queryForList("SELECT id FROM platform_permission WHERE perm_code='platform:exception:config' FOR UPDATE");else s.db.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",a.merchant());
        var before=load(type,a.merchant(),shop,true);long revision=before.path("revision").asLong();if(revision!=input.expectedRevision())throw conflict("POLICY_VERSION_CONFLICT");
        long merchant=a.merchant()==null?0:a.merchant();String actorType=platform?"PLATFORM":"ADMIN";
        for(Long recipient:Arrays.asList(input.primaryActorId(),input.backupActorId()))if(recipient!=null&&!access.qualified(actorType,recipient,merchant,shop,true))throw ExceptionAccess.forbidden();
        var next=new LinkedHashMap<String,Object>();next.put("revision",revision+1);next.put("enabled",input.enabled());next.put("primaryActorId",input.primaryActorId()==null?null:input.primaryActorId().toString());next.put("backupActorId",input.backupActorId()==null?null:input.backupActorId().toString());next.put("dutyWindows",input.dutyWindows());next.put("timezone","Asia/Shanghai");next.put("unclaimedEscalationMinutes",input.unclaimedEscalationMinutes());next.put("severityThreshold",input.severityThreshold());next.put("channels",input.channels());String encoded=s.encode(next);
        if(platform)s.db.update("INSERT INTO platform_exception_policy(type,revision,policy_json,updated_by) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE revision=VALUES(revision),policy_json=VALUES(policy_json),updated_by=VALUES(updated_by)",type,revision+1,encoded,a.id());
        else{if(encoded.length()>2000)throw new BizException(1000,"政策超过2000字符容量");s.db.update("INSERT INTO merchant_config(id,merchant_id,config_key,config_value,updated_by) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE config_value=VALUES(config_value),updated_by=VALUES(updated_by)",s.ids.nextId(),merchant,key(type,shop),encoded,a.id());}
        s.audit(a.type(),a.id(),merchant,"notification_policy",null,before,next);a.verify();return policyView(s.tree(encoded),type,a.merchant(),shop);
    });}
    private ExceptionAccess.Actor policyActor(boolean platform,String type,Long shop,boolean write){
        if(!(platform?TRANSACTION_TYPES:SHOP_TYPES).contains(type))throw new BizException(1000,"当前类型不属于本端通知配置范围");
        var a=write?access.write(platform,platform?"exception:config":"account:manage"):access.read(platform,platform?"exception:config":"account:manage");
        if(!platform){if(a.scope().mode()!=ShopScope.Mode.ALL||!UserContext.get().hasPermission("exception:assign")||shop==null)throw ExceptionAccess.forbidden();s.one("SELECT id FROM shop WHERE merchant_id=? AND id=?",a.merchant(),shop);}else if(shop!=null)throw new BizException(1000,"平台交易政策不按当前门店配置");return a;
    }
    private String key(String type,Long shop){return "exception.notification."+type+"."+shop;}
    JsonNode load(String type,Long merchant,Long shop,boolean lock){
        var rows=TRANSACTION_TYPES.contains(type)?s.db.queryForList("SELECT policy_json content FROM platform_exception_policy WHERE type=?"+(lock?" FOR SHARE":""),type):s.db.queryForList("SELECT config_value content FROM merchant_config WHERE merchant_id=? AND config_key=?"+(lock?" FOR SHARE":""),merchant,key(type,shop));
        return rows.isEmpty()?s.json.valueToTree(Map.of("revision",0,"enabled",false,"dutyWindows",List.of(),"channels",List.of())):s.tree(rows.get(0).get("content"));
    }
    private Map<String,Object> policyView(JsonNode p,String type,Long merchant,Long shop){var out=new LinkedHashMap<String,Object>();p.fields().forEachRemaining(e->out.put(e.getKey(),e.getValue()));out.put("type",type);out.put("shopId",shop==null?null:shop.toString());out.put("configGaps",gaps(p,type,merchant==null?0:merchant,shop));out.put("onDuty",onDuty(p,s.now()));return out;}
    List<String> gaps(JsonNode p,String type,long merchant,Long shop){
        List<String> gaps=new ArrayList<>();if(!p.path("enabled").asBoolean())gaps.add("NOT_CONFIGURED");String actorType=TRANSACTION_TYPES.contains(type)?"PLATFORM":"ADMIN";
        Long primary=recipient(p,"primaryActorId"),backup=recipient(p,"backupActorId");
        if(primary==null||backup==null||primary.equals(backup))gaps.add("DISTINCT_PRIMARY_BACKUP_REQUIRED");
        if(primary!=null&&!access.qualified(actorType,primary,merchant,shop,false))gaps.add("PRIMARY_NOT_ELIGIBLE");if(backup!=null&&!access.qualified(actorType,backup,merchant,shop,false))gaps.add("BACKUP_NOT_ELIGIBLE");
        if(!p.path("unclaimedEscalationMinutes").canConvertToInt()||p.path("unclaimedEscalationMinutes").asInt()<1)gaps.add("ESCALATION_NOT_CONFIGURED");
        if(!Set.of("INFO","WARNING","CRITICAL").contains(p.path("severityThreshold").asText()))gaps.add("SEVERITY_NOT_CONFIGURED");
        if(!coversWeek(p))gaps.add("DUTY_COVERAGE_GAP");if(!onDuty(p,s.now()))gaps.add("NO_CURRENT_DUTY");
        if(!hasChannel(p,"IN_APP"))gaps.add("IN_APP_NOT_CONFIGURED");for(String channel:List.of("WECOM","SMS","PHONE"))if(hasChannel(p,channel))gaps.add("EXTERNAL_CHANNEL_NOT_CONFIGURED_"+channel);return gaps;
    }
    static boolean onDuty(JsonNode p,LocalDateTime now){int day=now.getDayOfWeek().getValue(),minute=now.getHour()*60+now.getMinute();for(JsonNode w:p.path("dutyWindows"))if(w.path("weekday").asInt()==day&&minutes(w.path("start").asText())<=minute&&minute<minutes(w.path("end").asText()))return true;return false;}
    private static int minutes(String text){try{String[] parts=text.split(":");if(parts.length!=2)return -1;return Integer.parseInt(parts[0])*60+Integer.parseInt(parts[1]);}catch(Exception e){return -1;}}
    static boolean coversWeek(JsonNode p){for(int day=1;day<=7;day++){List<int[]> spans=new ArrayList<>();for(JsonNode w:p.path("dutyWindows"))if(w.path("weekday").asInt()==day)spans.add(new int[]{minutes(w.path("start").asText()),minutes(w.path("end").asText())});spans.sort(Comparator.comparingInt(x->x[0]));int end=0;for(var span:spans){if(span[0]>end)return false;end=Math.max(end,span[1]);}if(end<1440)return false;}return true;}
    private Long recipient(JsonNode p,String key){try{long id=Long.parseLong(p.path(key).asText());return id>0?id:null;}catch(Exception e){return null;}}
    private boolean hasChannel(JsonNode p,String channel){for(var c:p.path("channels"))if(channel.equals(c.asText()))return true;return false;}
    private int severity(String value){return List.of("INFO","WARNING","CRITICAL").indexOf(value);}
    /** Caller owns the case transaction. Only inserts new intent rows; dispatcher rechecks authority before delivery. */
    void route(Map<String,Object> c,int level){
        String type=str(c,"type");JsonNode p=load(type,n(c,"merchant_id"),nullableId(c,"shop_id"),false);String actorType=TRANSACTION_TYPES.contains(type)?"PLATFORM":"ADMIN";Long primary=recipient(p,"primaryActorId"),backup=recipient(p,"backupActorId");
        if(!p.path("enabled").asBoolean()||primary==null||backup==null||primary.equals(backup)||!onDuty(p,s.now())||!p.path("unclaimedEscalationMinutes").canConvertToInt()||p.path("unclaimedEscalationMinutes").asInt()<1||severity(p.path("severityThreshold").asText())<0||severity(str(c,"severity"))<severity(p.path("severityThreshold").asText()))return;
        if(!access.qualified(actorType,primary,n(c,"merchant_id"),nullableId(c,"shop_id"),false)||!access.qualified(actorType,backup,n(c,"merchant_id"),nullableId(c,"shop_id"),false))return;
        if(level==1&&(c.get("owner_actor_id")!=null||s.now().isBefore(time(c.get("first_seen_at")).plusMinutes(p.path("unclaimedEscalationMinutes").asInt()))))return;
        long recipient=level==0?primary:backup;
        if(s.db.queryForObject("SELECT COUNT(*) FROM exception_case_event WHERE merchant_id=? AND case_id=? AND dedupe_key=?",Long.class,n(c,"merchant_id"),n(c,"id"),"ROUTE:"+n(c,"episode")+":"+level)>0)return;
        if(!hasChannel(p,"IN_APP"))return;
        for(String channel:List.of("IN_APP","WECOM","SMS","PHONE"))if(hasChannel(p,channel)){
            long id=s.ids.nextId();String no="EN"+id;String state=channel.equals("IN_APP")?"QUEUED":"NOT_CONFIGURED";
            s.db.update("INSERT INTO exception_notice(id,notice_no,merchant_id,case_id,episode,level,recipient_actor_type,recipient_actor_id,channel,delivery_state,provider_request_id,last_error_code,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",id,no,n(c,"merchant_id"),n(c,"id"),n(c,"episode"),level,actorType,recipient,channel,state,no,channel.equals("IN_APP")?null:"EXTERNAL_CHANNEL_NOT_CONFIGURED",s.now());
            String biz="EX:"+n(c,"merchant_id")+":"+n(c,"id")+":"+n(c,"episode")+":"+level+":"+actorType+":"+recipient+":"+channel;
            s.db.update("INSERT INTO local_message(id,merchant_id,topic,biz_key,payload_json,status) VALUES(?,?,'exception.notify',?,?,?)",s.ids.nextId(),n(c,"merchant_id"),biz,s.encode(Map.of("noticeNo",no)),channel.equals("IN_APP")?0:3);
        }
        s.db.update("INSERT INTO exception_case_event(id,merchant_id,case_id,episode,actor_type,actor_id,action,dedupe_key,payload_hash,before_version,after_version,content_json,result_json,created_at) VALUES(?,?,?,?,'SYSTEM',0,?,?,?,?,?,?,?,?)",s.ids.nextId(),n(c,"merchant_id"),n(c,"id"),n(c,"episode"),level==0?"NOTIFY":"ESCALATE","ROUTE:"+n(c,"episode")+":"+level,s.hash(Map.of("recipient",recipient,"level",level)),n(c,"version"),n(c,"version"),s.encode(Map.of("recipientActorType",actorType,"recipientActorId",Long.toString(recipient),"level",level)),"{}",s.now());
    }
    public int dispatch(){var pending=s.db.queryForList("SELECT id FROM exception_notice WHERE channel='IN_APP' AND delivery_state='QUEUED' ORDER BY id LIMIT 100");int done=0;for(var row:pending){Boolean sent=s.transaction(()->deliver(n(row,"id")));if(Boolean.TRUE.equals(sent))done++;}return done;}
    private boolean deliver(long id){
        var before=s.one("SELECT * FROM exception_notice WHERE id=?",id);long merchant=n(before,"merchant_id");var first=s.one("SELECT * FROM exception_case WHERE merchant_id=? AND id=?",merchant,n(before,"case_id"));
        boolean qualified=access.qualified(str(before,"recipient_actor_type"),n(before,"recipient_actor_id"),merchant,nullableId(first,"shop_id"),true);
        JsonNode p=load(str(first,"type"),merchant,nullableId(first,"shop_id"),true);var c=s.one("SELECT * FROM exception_case WHERE merchant_id=? AND id=? FOR UPDATE",merchant,n(first,"id"));var n=s.one("SELECT * FROM exception_notice WHERE id=? FOR UPDATE",id);
        if(!"QUEUED".equals(n.get("delivery_state")))return false;
        String error=null;Long configured=recipient(p,n(n,"level")==0?"primaryActorId":"backupActorId");
        if("RESOLVED".equals(c.get("status")))error="SOURCE_RESOLVED";else if(n(c,"episode")!=n(n,"episode"))error="EPISODE_CHANGED";else if(n(n,"level")==1&&c.get("owner_actor_id")!=null)error="ALREADY_CLAIMED";else if(!qualified||configured==null||configured!=n(n,"recipient_actor_id"))error="RECIPIENT_NOT_ELIGIBLE";else if(!p.path("enabled").asBoolean()||!hasChannel(p,"IN_APP")||!onDuty(p,s.now()))error="NOT_CONFIGURED";
        if(error!=null){s.db.update("UPDATE exception_notice SET delivery_state='FAILED',last_error_code=?,version=version+1 WHERE id=?",error,id);s.db.update("UPDATE local_message SET status=3,error_msg=? WHERE topic='exception.notify' AND merchant_id=? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.noticeNo'))=?",error,merchant,n.get("notice_no"));return false;}
        if(s.db.update("UPDATE exception_notice SET delivery_state='SENDING',attempt_count=attempt_count+1,version=version+1 WHERE id=? AND delivery_state='QUEUED'",id)!=1)return false;
        s.db.update("UPDATE exception_notice SET delivery_state='DELIVERED',delivered_at=?,last_error_code=NULL,version=version+1 WHERE id=? AND delivery_state='SENDING'",s.now(),id);
        s.db.update("UPDATE local_message SET status=1,error_msg=NULL WHERE topic='exception.notify' AND merchant_id=? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.noticeNo'))=?",merchant,n.get("notice_no"));return true;
    }
    void cancelPending(Map<String,Object> c){s.db.update("UPDATE exception_notice SET delivery_state='FAILED',last_error_code='SOURCE_RESOLVED',version=version+1 WHERE merchant_id=? AND case_id=? AND episode=? AND delivery_state IN ('QUEUED','FAILED','NOT_CONFIGURED')",n(c,"merchant_id"),n(c,"id"),n(c,"episode"));s.db.update("UPDATE local_message m JOIN exception_notice n ON n.notice_no=JSON_UNQUOTE(JSON_EXTRACT(m.payload_json,'$.noticeNo')) AND n.merchant_id=m.merchant_id SET m.status=3,m.error_msg='SOURCE_RESOLVED' WHERE m.topic='exception.notify' AND n.case_id=? AND n.episode=? AND n.last_error_code='SOURCE_RESOLVED'",n(c,"id"),n(c,"episode"));}
    public Map<String,Object> inbox(boolean platform,int page,int size,String state){ExceptionInput.page(page,size);var a=access.read(platform,"exception:view");List<Object> args=new ArrayList<>(List.of(a.type(),a.id()));String where=" WHERE n.recipient_actor_type=? AND n.recipient_actor_id=?"+access.restriction(a,"c",args,null);if(state!=null){if(!Set.of("READ","UNREAD").contains(state))throw new BizException(1000,"readState不合法");where+=" AND n.read_at IS "+(state.equals("READ")?"NOT ":"")+"NULL";}long count=s.db.queryForObject("SELECT COUNT(*) FROM exception_notice n JOIN exception_case c ON c.id=n.case_id AND c.merchant_id=n.merchant_id"+where,Long.class,args.toArray());args.add(size);args.add((long)(page-1)*size);var rows=s.db.queryForList("SELECT n.*,c.case_no,c.type,c.severity FROM exception_notice n JOIN exception_case c ON c.id=n.case_id AND c.merchant_id=n.merchant_id"+where+" ORDER BY n.id DESC LIMIT ? OFFSET ?",args.toArray());return Map.of("page",page,"pageSize",size,"total",count,"records",rows.stream().map(this::noticeView).toList());}
    public Map<String,Object> read(boolean platform,String no){return s.transaction(()->{var a=access.write(platform,"exception:view");var n=ownNotice(a,no,true);s.db.update("UPDATE exception_notice SET read_at=COALESCE(read_at,?),version=version+1 WHERE id=? AND read_at IS NULL",s.now(),n(n,"id"));a.verify();return noticeView(ownNotice(a,no,false));});}
    public Map<String,Object> retry(boolean platform,String no){return s.transaction(()->{
        boolean config=UserContext.get()!=null&&UserContext.get().hasPermission(platform?"platform:exception:config":"account:manage")&&(platform||UserContext.get().hasPermission("exception:assign"));
        var a=access.read(platform,config?(platform?"exception:config":"account:manage"):"exception:handle");
        if(config&&!platform&&a.scope().mode()!=ShopScope.Mode.ALL)throw ExceptionAccess.forbidden();
        var first=config?s.one("SELECT n.*,c.case_no,c.type,c.severity,c.shop_id FROM exception_notice n JOIN exception_case c ON c.id=n.case_id AND c.merchant_id=n.merchant_id WHERE n.notice_no=?",no):ownNotice(a,no,false);
        access.visible(a,n(first,"merchant_id"),nullableId(first,"shop_id"));
        TreeSet<Long> adminIds=new TreeSet<>(),platformIds=new TreeSet<>();(platform?platformIds:adminIds).add(a.id());("PLATFORM".equals(first.get("recipient_actor_type"))?platformIds:adminIds).add(n(first,"recipient_actor_id"));
        for(long id:adminIds)s.db.queryForList("SELECT id FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",n(first,"merchant_id"),id);for(long id:platformIds)s.db.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",id);
        a=access.write(platform,config?(platform?"exception:config":"account:manage"):"exception:handle");
        access.visible(a,n(first,"merchant_id"),nullableId(first,"shop_id"));
        if(config&&!platform&&a.scope().mode()!=ShopScope.Mode.ALL)throw ExceptionAccess.forbidden();
        if(!access.qualified(str(first,"recipient_actor_type"),n(first,"recipient_actor_id"),n(first,"merchant_id"),nullableId(first,"shop_id"),true))throw ExceptionAccess.forbidden();
        var p=load(str(first,"type"),n(first,"merchant_id"),nullableId(first,"shop_id"),true);var c=s.one("SELECT * FROM exception_case WHERE merchant_id=? AND id=? FOR UPDATE",n(first,"merchant_id"),n(first,"case_id"));var notice=s.one("SELECT n.*,c.case_no,c.type,c.severity,c.shop_id FROM exception_notice n JOIN exception_case c ON c.id=n.case_id AND c.merchant_id=n.merchant_id WHERE n.id=? FOR UPDATE",n(first,"id"));
        if(!"IN_APP".equals(notice.get("channel")))throw conflict("EXTERNAL_CHANNEL_NOT_CONFIGURED：未知结果不自动重发");
        if(!"FAILED".equals(notice.get("delivery_state")))throw conflict("NOTICE_NOT_RETRYABLE");
        if("SOURCE_RESOLVED".equals(notice.get("last_error_code")))throw conflict("NOTICE_NOT_RETRYABLE：SOURCE_RESOLVED");
        Long recipient=recipient(p,n(notice,"level")==0?"primaryActorId":"backupActorId");
        if("RESOLVED".equals(c.get("status"))||n(c,"episode")!=n(notice,"episode")||n(notice,"level")==1&&c.get("owner_actor_id")!=null)throw conflict("NOTICE_NO_LONGER_APPLICABLE");
        if(recipient==null||recipient!=n(notice,"recipient_actor_id")||!p.path("enabled").asBoolean()||!onDuty(p,s.now())||!hasChannel(p,"IN_APP"))throw conflict("NOT_CONFIGURED");
        s.db.update("UPDATE exception_notice SET delivery_state='QUEUED',last_error_code=NULL,version=version+1 WHERE id=?",n(notice,"id"));s.db.update("UPDATE local_message SET status=0,error_msg=NULL WHERE topic='exception.notify' AND merchant_id=? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.noticeNo'))=?",n(notice,"merchant_id"),no);a.verify();notice.put("delivery_state","QUEUED");notice.put("last_error_code",null);return noticeView(notice);
    });}
    private Map<String,Object> ownNotice(ExceptionAccess.Actor a,String no,boolean lock){var n=s.one("SELECT n.*,c.case_no,c.type,c.severity,c.shop_id FROM exception_notice n JOIN exception_case c ON c.id=n.case_id AND c.merchant_id=n.merchant_id WHERE n.notice_no=? AND n.recipient_actor_type=? AND n.recipient_actor_id=?"+(lock?" FOR UPDATE":""),no,a.type(),a.id());access.visible(a,n(n,"merchant_id"),nullableId(n,"shop_id"));return n;}
    Map<String,Object> noticeView(Map<String,Object> n){var out=new LinkedHashMap<String,Object>();for(String key:List.of("notice_no","case_no","episode","type","severity","channel","delivery_state","read_at","created_at","delivered_at","last_error_code","level","attempt_count")){String[] parts=key.split("_");StringBuilder name=new StringBuilder(parts[0]);for(int i=1;i<parts.length;i++)name.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));Object value=n.get(key);if(key.endsWith("_at"))value=time(value);out.put(name.toString(),value);}out.put("title",Objects.toString(n.get("type"),"交易异常")+" 待核查");return out;}
    public synchronized int routePending(){var candidates=s.db.queryForList("SELECT id,merchant_id FROM exception_case c WHERE c.id>? AND status='OPEN' AND owner_actor_id IS NULL AND (NOT EXISTS(SELECT 1 FROM exception_case_event e WHERE e.case_id=c.id AND e.dedupe_key=CONCAT('ROUTE:',c.episode,':0')) OR NOT EXISTS(SELECT 1 FROM exception_case_event e WHERE e.case_id=c.id AND e.dedupe_key=CONCAT('ROUTE:',c.episode,':1'))) ORDER BY id LIMIT 100",routeAfterId);routeAfterId=candidates.size()<100?0:n(candidates.get(candidates.size()-1),"id");for(var first:candidates)s.transaction(()->{var c=s.one("SELECT * FROM exception_case WHERE merchant_id=? AND id=? FOR UPDATE",first.get("merchant_id"),first.get("id"));if("OPEN".equals(c.get("status"))&&c.get("owner_actor_id")==null){route(c,0);route(c,1);}return null;});return candidates.size();}
    private BizException conflict(String message){return new BizException(3014,message);}
}
