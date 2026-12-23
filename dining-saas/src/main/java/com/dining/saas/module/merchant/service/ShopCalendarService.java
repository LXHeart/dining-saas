package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.module.entitlement.service.ResourceAdmission.Context;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.store.service.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
@Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED,timeout=10)
public class ShopCalendarService {
    private final ResourceAdmission admission;
    private final ShopCalendarStore calendars;
    private final ShopSaleEligibility shops;
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    private final ObjectMapper json;
    private final Clock clock;
    private final OpeningWriterTx writer;
    private final OpeningShopAuthorization authorization;
    public record View(int contractVersion,String shopId,String resourceVersion,String calendarVersion,String configurationStatus,
                       JsonNode calendar,List<ShopResourceService.HourView> legacyHours,List<ShopCalendarRules.Issue> issues,long evaluatedAt) {}
    public record Preview(boolean preview,boolean valid,List<ShopCalendarRules.Issue> issues,String currentResourceVersion,String currentCalendarVersion,ShopTradingEvaluator.Trading trading) {}
    public record RequestResult(String requestId,String state,JsonNode receipt) {}
    private record Request(long shop,int contract,long resourceVersion,long calendarVersion,String input,String payload,String result,String hash,Long completed) {}

    public View get(long shop) {
        var c=admission.beginRead(true,true);long version=visible(c,shop,false);var s=calendars.read(c.tenant(),shop);
        var hours=jdbc.query("SELECT id,day_type,open_time,close_time,status FROM business_hour WHERE merchant_id=? AND shop_id=? ORDER BY day_type,open_time,id",
                (r,n)->new ShopResourceService.HourView(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getInt(5)),c.tenant(),shop);
        return new View(1,Long.toString(shop),Long.toString(version),s.version(),s.status(),s.calendar()==null?null:s.calendar().json(),hours,s.issues(),clock.millis());
    }
    public Preview preview(long shop,ShopCalendarInput input) {
        var c=admission.beginRead(true,true);long version=visible(c,shop,false);var current=calendars.read(c.tenant(),shop);
        if(version!=input.expectedResourceVersion() || !current.version().equals(Long.toString(input.expectedCalendarVersion())))throw conflict();
        var v=input.validation();var candidate=new ShopCalendarStore.State(current.id(),current.version(),v.valid()?"ACTIVE":"INVALID",v.valid()?v.calendar().hash():null,v.calendar(),v.issues());
        Instant at=input.at()==null?clock.instant():input.at();return new Preview(true,v.valid(),v.issues(),Long.toString(version),current.version(),trading(c,shop,candidate,at));
    }
    public ShopTradingEvaluator.Trading trading(long shop) {
        var c=admission.beginRead(false,true);visible(c,shop,false);return trading(c,shop,calendars.read(c.tenant(),shop),clock.instant());
    }
    private ShopTradingEvaluator.Trading trading(Context c,long shop,ShopCalendarStore.State calendar,Instant at) {
        var current=admission.current(c,at.toEpochMilli());var base=shops.read(c.tenant(),shop,current.view().entitlementVersion()!=null,false);
        return ShopTradingEvaluator.project(shop,base,current.action(shop,"ORDER_CREATE"),calendar,at);
    }
    @Transactional(propagation=Propagation.SUPPORTS)
    public JsonNode save(long shop,ShopCalendarInput input) {
        writer.creationBoundary();var validated=validatedSave(shop,input);var invocation=authorization.invocation();
        return writer.command(OpeningWriterTx.Command.CALENDAR,()->history(shop,validated.requestId(),validated,invocation),
                ()->saveIntent(shop,validated),invocation::verify);
    }
    private ShopCalendarInput validatedSave(long shop,ShopCalendarInput input){
        if(shop<=0||input==null||input.validation()==null||!input.validation().valid()||input.at()!=null)throw new BizException(1000,"营业日历参数不正确");
        var raw=json.createObjectNode().put("contractVersion",1).put("requestId",input.requestId())
                .put("expectedResourceVersion",Long.toString(input.expectedResourceVersion())).put("expectedCalendarVersion",Long.toString(input.expectedCalendarVersion())).put("reason",input.reason());
        raw.set("calendar",input.validation().calendar().json());return ShopCalendarInput.parse(raw.toString(),false,null);
    }
    private JsonNode history(long shop,String key,ShopCalendarInput input,OpeningShopAuthorization.Invocation invocation){
        var auth=authorization.authorize(invocation,false,shop);var c=auth.context();writer.authorizeCreationHistory();
        var original=find(c,key);invocation.verify();writer.checkCreation();ObjectNode result=null;
        if(original!=null){
            if(original.shop()!=shop){if(input!=null)throw conflict();}
            else{
                if(input!=null&&!input.hash(c.tenant(),c.actor(),shop).equals(original.payload()))throw conflict();
                result=verified(c,key,original).put("replayed",true);
            }
        }
        authorization.verify(invocation,auth);
        if(original!=null&&!Objects.equals(original,find(c,key)))throw new BizException(3013,"原日历回执已变化");
        invocation.verify();writer.checkCreation();return result;
    }
    private JsonNode saveIntent(long shop,ShopCalendarInput input) {
        var c=admission.begin(true);long before=visible(c,shop,true);var old=find(c,input.requestId());
        if(old!=null)throw new OpeningWriterTx.RecoverCreation();
        var previous=calendars.read(c.tenant(),shop);
        if("INVALID".equals(previous.status()))throw new BizException(3013,"原日历记录待核对，请保留原申请");
        if(before!=input.expectedResourceVersion() || !previous.version().equals(Long.toString(input.expectedCalendarVersion())) || before==Long.MAX_VALUE || input.expectedCalendarVersion()==Long.MAX_VALUE)throw conflict();
        Long guard=c.permit().facts().version();if(guard==null)throw new BizException(3013,"门店维护版本待配置");
        long next=before+1,version=input.expectedCalendarVersion()+1,now=clock.millis(),calendarId=previous.id()==null?ids.nextId():previous.id();
        var calendar=input.validation().calendar();if(calendar==null)throw new BizException(1000,"日历未通过校验");
        writer.capture(c.tenant(),shop,"CALENDAR");
        admission.reserveShopCommand(c,shop,next,guard);
        if(previous.id()==null)jdbc.update("INSERT INTO shop_calendar(id,merchant_id,shop_id,schema_version,zone,version,calendar_hash,created_at,updated_at) VALUES(?,?,?,1,'Asia/Shanghai',?,?,?,?)",calendarId,c.tenant(),shop,version,calendar.hash(),date(now),date(now));
        else if(jdbc.update("UPDATE shop_calendar SET version=?,calendar_hash=?,updated_at=? WHERE id=? AND merchant_id=? AND shop_id=? AND version=?",version,calendar.hash(),date(now),calendarId,c.tenant(),shop,input.expectedCalendarVersion())!=1)throw conflict();
        jdbc.update("DELETE FROM shop_calendar_rule WHERE merchant_id=? AND shop_id=? AND calendar_id=?",c.tenant(),shop,calendarId);
        calendar.weekly().forEach((day,rule)->insertRule(c,shop,calendarId,"WEEKLY",day.toString(),rule,now));
        calendar.exceptions().forEach((day,rule)->insertRule(c,shop,calendarId,"DATE",day.toString(),rule,now));
        if(jdbc.update("UPDATE shop SET resource_version=resource_version+1 WHERE merchant_id=? AND id=? AND resource_version=?",c.tenant(),shop,before)!=1)throw conflict();
        ObjectNode receipt=json.createObjectNode().put("contractVersion",1).put("operation","CALENDAR_SAVE").put("requestId",input.requestId())
                .put("shopId",Long.toString(shop)).put("resourceVersion",Long.toString(next)).put("calendarVersion",Long.toString(version)).put("calendarHash",calendar.hash()).put("completedAt",now);
        String rawInput=input.canonical(c.tenant(),c.actor(),shop).toString(),payload=input.hash(c.tenant(),c.actor(),shop),hash=ShopCalendarInput.hashJson(receipt);
        verified(c,input.requestId(),new Request(shop,1,before,input.expectedCalendarVersion(),rawInput,payload,receipt.toString(),hash,now));
        jdbc.update("INSERT INTO shop_calendar_request(id,merchant_id,actor_id,shop_id,request_id,payload_hash,contract_version,expected_resource_version,expected_calendar_version,input_json,result_json,result_hash,completed_at) VALUES(?,?,?,?,?,?,1,?,?,?,?,?,?)",
                ids.nextId(),c.tenant(),c.actor(),shop,input.requestId(),payload,before,input.expectedCalendarVersion(),rawInput,receipt.toString(),hash,date(now));
        var audit=json.createObjectNode().put("requestId",input.requestId()).put("reason",input.reason()).put("previousResourceVersion",Long.toString(before)).put("resourceVersion",Long.toString(next)).put("previousCalendarVersion",previous.version()).put("calendarVersion",Long.toString(version)).put("calendarHash",calendar.hash());
        jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,after_json,created_at,updated_at) VALUES(?,?,?,'SHOP_CALENDAR','CALENDAR_SAVE','SHOP',?,?,?,?)",ids.nextId(),c.tenant(),c.actor(),shop,audit.toString(),date(now),date(now));
        writer.beforeSource(()->{
                var current=calendars.read(c.tenant(),shop);
                if(!"ACTIVE".equals(current.status()) || !Long.toString(version).equals(current.version()) || !calendar.hash().equals(current.hash()))throw new BizException(3013,"日历提交前状态待核对");
        });
        writer.advance(c.tenant(),shop,"CALENDAR");
        return receipt.deepCopy().put("replayed",false);
    }
    @Transactional(propagation=Propagation.SUPPORTS)
    public RequestResult request(long shop,String key) {
        writer.creationBoundary();if(shop<=0)throw new BizException(1000,"门店标识不正确");
        ShopResourceInput.request(key==null?NullNode.instance:TextNode.valueOf(key));var invocation=authorization.invocation();
        var result=writer.requestCommand(OpeningWriterTx.Command.CALENDAR,()->history(shop,key,null,invocation),invocation::verify);
        return new RequestResult(key,result==null?"NOT_FOUND":"SUCCEEDED",result);
    }
    private ObjectNode verified(Context c,String key,Request r) {
        try {
            if(r.contract()!=1 || r.completed()==null || r.resourceVersion()<0 || r.calendarVersion()<0 || r.resourceVersion()==Long.MAX_VALUE || r.calendarVersion()==Long.MAX_VALUE)throw new IllegalArgumentException();
            JsonNode stored=ShopResourceInput.strict(r.input());if(!stored.isObject())throw new IllegalArgumentException();
            ObjectNode envelope=((ObjectNode)stored).deepCopy();envelope.remove(List.of("operation","merchantId","actorId","shopId"));envelope.put("requestId",key);
            var input=ShopCalendarInput.parse(envelope.toString(),false,null);
            if(!input.canonical(c.tenant(),c.actor(),r.shop()).equals(stored) || input.expectedResourceVersion()!=r.resourceVersion() || input.expectedCalendarVersion()!=r.calendarVersion() || !input.hash(c.tenant(),c.actor(),r.shop()).equals(r.payload()))throw new IllegalArgumentException();
            JsonNode receipt=ShopResourceInput.strict(r.result());
            ObjectNode expected=json.createObjectNode().put("contractVersion",1).put("operation","CALENDAR_SAVE").put("requestId",key).put("shopId",Long.toString(r.shop())).put("resourceVersion",Long.toString(r.resourceVersion()+1)).put("calendarVersion",Long.toString(r.calendarVersion()+1)).put("calendarHash",input.validation().calendar().hash()).put("completedAt",r.completed());
            if(!expected.equals(receipt) || !ShopCalendarInput.hashJson(receipt).equals(r.hash()))throw new IllegalArgumentException();
            return expected;
        } catch(RuntimeException e) { throw new BizException(3013,"原日历回执待核对，请保留原申请"); }
    }
    private Request find(Context c,String key) {
        var rows=jdbc.query("SELECT * FROM shop_calendar_request WHERE merchant_id=? AND actor_id=? AND request_id=?",(r,n)->{
            var completed=r.getObject("completed_at",LocalDateTime.class);
            return new Request(r.getLong("shop_id"),r.getInt("contract_version"),r.getLong("expected_resource_version"),r.getLong("expected_calendar_version"),r.getString("input_json"),r.getString("payload_hash"),r.getString("result_json"),r.getString("result_hash"),completed==null?null:completed.atZone(ShopCalendarRules.ZONE).toInstant().toEpochMilli());
        },c.tenant(),c.actor(),key);
        return rows.isEmpty()?null:rows.get(0);
    }
    private long visible(Context c,long shop,boolean lock) {
        c.scope().require(shop);var rows=jdbc.query("SELECT resource_version FROM shop WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),(r,n)->r.getLong(1),c.tenant(),shop);
        if(rows.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");if(rows.get(0)<0)throw new BizException(3013,"门店维护版本待核对");return rows.get(0);
    }
    private void insertRule(Context c,long shop,long calendar,String kind,String key,ShopCalendarRules.Rule rule,long now) {
        var slots=json.createArrayNode();rule.slots().forEach(s->slots.addObject().put("start",s.start()).put("end",s.end()).put("endDayOffset",s.endDayOffset()));
        jdbc.update("INSERT INTO shop_calendar_rule(id,merchant_id,shop_id,calendar_id,kind,rule_key,mode,slots_json,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",ids.nextId(),c.tenant(),shop,calendar,kind,key,rule.mode(),slots.toString(),date(now),date(now));
    }
    private static LocalDateTime date(long ms) { return Instant.ofEpochMilli(ms).atZone(ShopCalendarRules.ZONE).toLocalDateTime(); }
    private static BizException conflict() { return new BizException(3014,"门店或日历版本已变化，请先核对原申请"); }
}
