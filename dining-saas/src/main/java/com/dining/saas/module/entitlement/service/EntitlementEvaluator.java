package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.model.*;
import com.dining.saas.module.entitlement.model.EntitlementView.*;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.*;

/** Pure decision over one detached authority snapshot; no IO or wall-clock reads here. */
@Component @RequiredArgsConstructor
public class EntitlementEvaluator {
    private final EntitlementSnapshotCodec codec;
    private static final ObjectMapper JSON=new ObjectMapper();
    public static final Set<String> KNOWN=Set.of("stored_card","paid_card","multi_shop","advanced_report","coupon_package");
    private static final Set<String> ORDER_ACTIONS=Set.of("ORDER_CREATE","ORDER_PREPAY","ORDER_SETTLE","ORDER_MODIFY_NEW","TABLE_OPEN");
    private static final Scope TENANT=new Scope("TENANT",List.of());
    private static final List<String> AFTERCARE=List.of("ORDER_QUERY","PAID_FULFILLMENT","REFUND","RECONCILE");
    private record Fact(String code,Source source) {}
    public record Decision(boolean allowed,int errorCode,String reason) {
        public void requireAllowed(){if(!allowed)throw new BizException(errorCode,switch(errorCode){
            case 3019->"权益来源存在冲突，请联系负责人核对";case 3013->"服务配置待完善，请联系负责人";default->"当前服务不支持新增此项业务";});}
    }
    public static final class Evaluation {
        private final EntitlementView view;
        private final List<Fact> facts;
        private final Set<String> invalidCodes;
        private final Set<Long> shops;
        private final boolean coreReady,securityAllowed;
        private Evaluation(EntitlementView v,List<Fact> f,Set<String> invalid,Set<Long> shops,boolean core,boolean security){
            view=v;facts=List.copyOf(f);invalidCodes=Set.copyOf(invalid);this.shops=Set.copyOf(shops);coreReady=core;securityAllowed=security;}
        public EntitlementView view(){return view;}
        public Decision action(Long shop,String action){
            if(action==null)return new Decision(false,3013,"UNCONFIGURED");
            if(!securityAllowed)return new Decision(false,3011,"MERCHANT_UNAVAILABLE");
            if(!coreReady)return new Decision(false,3013,"UNCONFIGURED");
            if(!Set.of("ACTIVE","TRIAL","GRACE").contains(view.serviceState()))return new Decision(false,3011,view.serviceState());
            if(shop!=null && !shops.contains(shop))return new Decision(false,3011,"SHOP_UNAVAILABLE");
            if(ORDER_ACTIONS.contains(action))return new Decision(true,0,null);
            String capability=switch(action){case "STORED_RECHARGE"->"stored_card";case "PAID_CARD_BUY"->"paid_card";default->action;};
            if(!KNOWN.contains(capability) || invalidCodes.contains(capability))return new Decision(false,3013,"UNCONFIGURED");
            var source=facts.stream().filter(f->f.code().equals(capability) && active(f.source(),view.evaluatedAt()) && f.source().scope().includes(shop)).toList();
            if(source.isEmpty())return new Decision(false,3013,shop==null?"SHOP_CONTEXT_REQUIRED":"UNCONFIGURED");
            boolean on=source.stream().anyMatch(f->f.source().enabled()),off=source.stream().anyMatch(f->!f.source().enabled());
            if(on && off)return new Decision(false,3019,"SOURCE_CONFLICT");
            if(shop==null && facts.stream().anyMatch(f->f.code().equals(capability) && active(f.source(),view.evaluatedAt())
                    && "SHOP_SET".equals(f.source().scope().mode()) && f.source().enabled()!=on))
                return new Decision(false,3013,"SHOP_CONTEXT_REQUIRED");
            return new Decision(on,on?0:3011,on?null:"CAPABILITY_DISABLED");
        }
        public MiniStatus mini(){Decision d=action(null,"ORDER_CREATE");boolean available=securityAllowed;
            return new MiniStatus(d.allowed(),d.reason(),available,available);}
    }

    public Evaluation evaluate(EntitlementFacts input,long now){
        boolean security=input.merchantStatus()==1 || input.merchantStatus()==3;
        var c=input.contract();String version=input.version()==null?null:input.version().toString();
        if(c==null || input.version()==null)return empty(input,now,"NO_CURRENT_CONTRACT",security);
        try {
            JsonNode root=codec.verified(c.json(),c.hash());
            need(c.merchantId()==input.tenant() && c.schemaVersion()==1 && integer(root,"schemaVersion")==1,"INVALID_CONTRACT");
            var p=input.packageIdentity();JsonNode identity=obj(root,"package");
            need(p!=null && Objects.equals(c.packageVersionId(),p.id()) && p.schemaVersion()==1 && p.version()>0
                    && Set.of("PUBLISHED","RETIRED").contains(p.status()),"INVALID_PACKAGE");
            need(decimalId(identity.get("id"))==p.id() && text(identity,"code").equals(p.code()) && integer(identity,"version")==p.version(),"PACKAGE_MISMATCH");
            need(Set.of("SUBSCRIPTION","TRIAL").contains(c.kind()) && c.kind().equals(text(root,"contractKind"))
                    && Set.of("MONTH","YEAR").contains(c.cycle()) && c.cycle().equals(text(root,"billingCycle")),"INVALID_CONTRACT_KIND");
            need(c.start()!=null && c.end()!=null && c.graceEnd()!=null && c.start()<=c.end() && c.end()<=c.graceEnd(),"INVALID_WINDOW");
            JsonNode w=obj(root,"explicitWindow");need(epoch(w,"serviceStart")==c.start() && epoch(w,"serviceEnd")==c.end() && epoch(w,"graceEnd")==c.graceEnd()
                    && "EXPLICIT_CONTRACT".equals(c.timeSource()) && c.timeSource().equals(text(w,"timeSource")),"WINDOW_MISMATCH");
            need(nonblank(c.source()) && c.source().equals(text(root,"sourceReference")),"INVALID_SOURCE");
            need(c.version()>0 && c.version()<=input.version() && "READY".equals(c.configurationStatus())
                    && Set.of("ACTIVE","ENDED","CANCELLED").contains(c.status()) && (c.trialDays()==null || c.trialDays()>=0)
                    && (c.graceDays()==null || c.graceDays()>=0),"CONTRACT_NOT_READY");
            prices(obj(root,"prices"));
            String state=now<c.start()?"NOT_STARTED":now<c.end()?("TRIAL".equals(c.kind())?"TRIAL":"ACTIVE"):now<c.graceEnd()?"GRACE":"RESTRICTED_NEW";
            if(!"ACTIVE".equals(c.status()))state="RESTRICTED_NEW";
            List<Fact> facts=new ArrayList<>();Set<String> invalid=new TreeSet<>();List<String> reasons=new ArrayList<>();
            for(JsonNode item:array(root,"capabilities")){
                String code=text(item,"code");need(code.matches("[a-z][a-z0-9_]{0,63}"),"INVALID_CAPABILITY");
                boolean enabled=bool(item,"enabled");Scope scope=scope(obj(item,"scope"),input.shops());
                facts.add(new Fact(code,new Source("CONTRACT",c.source(),Long.toString(c.version()),enabled,scope,c.start(),c.graceEnd())));
                if(!KNOWN.contains(code)){invalid.add(code);reasons.add("UNKNOWN_CAPABILITY:"+code);}
            }
            for(var grant:input.grants()) {
                if("DRAFT".equals(grant.status()) || "REVOKED".equals(grant.status()) || "EXPIRED".equals(grant.status()))continue;
                try {
                    need("ACTIVE".equals(grant.status()) && grant.merchantId()==input.tenant() && grant.subscriptionId()==c.id() && grant.version()>0
                        && nonblank(grant.reference()) && Set.of("CONTRACT_OVERRIDE","GIFT","MIGRATION_OBSERVED").contains(grant.type()),"INVALID_GRANT");
                    need(grant.from()!=null && grant.to()!=null && grant.from()<grant.to(),"INVALID_GRANT_WINDOW");
                    if(now<grant.from() || now>=grant.to())continue;
                    JsonNode value=JSON.readTree(grant.valueJson());boolean enabled=bool(value,"enabled");
                    JsonNode scopeNode=JSON.createObjectNode().put("mode",grant.scopeMode()).set("shopIds",JSON.readTree(grant.shopIdsJson()));
                    Scope scope=scope(scopeNode,input.shops());
                    facts.add(new Fact(grant.code(),new Source(grant.type(),grant.reference(),Long.toString(grant.version()),enabled,scope,grant.from(),grant.to())));
                    if(!KNOWN.contains(grant.code()))throw new IllegalArgumentException();
                }catch(Exception e){invalid.add(grant.code());reasons.add("INVALID_GRANT:"+grant.code());}
            }
            List<Quota> quotas=quotas(root,input.shopUsage());
            reasons.addAll(input.shopUsage().reasonCodes());
            boolean operating=Set.of("ACTIVE","TRIAL","GRACE").contains(state) && security;
            List<Capability> caps=new ArrayList<>();Set<String> codes=new TreeSet<>(KNOWN);facts.forEach(f->codes.add(f.code()));codes.addAll(invalid);
            boolean conflict=false;
            for(String code:codes){
                List<Source> sources=facts.stream().filter(f->f.code().equals(code)).map(Fact::source).toList();
                List<Source> current=sources.stream().filter(source->"ACTIVE".equals(c.status()) && active(source,now)).toList();
                boolean on=current.stream().anyMatch(Source::enabled),off=current.stream().anyMatch(s->!s.enabled());
                boolean overlapping=false;
                for(Source a:current)for(Source b:current)if(a.enabled()!=b.enabled() && overlaps(a.scope(),b.scope()))overlapping=true;
                conflict|=overlapping;
                Scope scope=on&&off?null:union(current.isEmpty()?sources:current);
                String reason=invalid.contains(code)?"UNCONFIGURED":sources.isEmpty()?"UNCONFIGURED":overlapping?"SOURCE_CONFLICT":on&&off?"SHOP_CONTEXT_REQUIRED":!security?"MERCHANT_UNAVAILABLE":!operating?state:!on?"CAPABILITY_DISABLED":null;
                Long until=sources.stream().map(Source::validTo).filter(Objects::nonNull).min(Long::compareTo).orElse(null);
                caps.add(new Capability(code,reason==null,scope,sources,until,reason));
            }
            if(conflict)reasons.add("SOURCE_CONFLICT");if(!security)reasons.add("MERCHANT_UNAVAILABLE");
            String configuration=conflict?"CONFLICT":invalid.isEmpty()?"READY":"INCOMPLETE";
            var view=new EntitlementView(c.subscriptionNo(),p.version(),version,state,c.start(),c.end(),c.graceEnd(),configuration,caps,quotas,
                    security?AFTERCARE:List.of(),reasons,now,c.hash());
            return new Evaluation(view,facts,invalid,input.shops(),true,security);
        } catch(BizException e){return empty(input,now,e.getCode()==3019?"SNAPSHOT_HASH_MISMATCH":"INVALID_SNAPSHOT",security);}
        catch(IllegalArgumentException e){return empty(input,now,e.getMessage()==null?"INVALID_SNAPSHOT":e.getMessage(),security);}
    }
    private Evaluation empty(EntitlementFacts f,long now,String reason,boolean security){
        var caps=KNOWN.stream().sorted().map(c->new Capability(c,false,TENANT,List.of(),null,"UNCONFIGURED")).toList();
        return new Evaluation(new EntitlementView(null,null,f.version()==null?null:f.version().toString(),"UNCONFIGURED",null,null,null,"INCOMPLETE",
            caps,List.of(quota("SHOP","UNCONFIGURED",null,"OPENED_NOT_ARCHIVED",f.shopUsage())),security?AFTERCARE:List.of(),java.util.stream.Stream.concat(java.util.stream.Stream.of(reason),f.shopUsage().reasonCodes().stream()).toList(),now,null),List.of(),Set.of(),f.shops(),false,security);
    }
    private static boolean active(Source s,long now){return s.validFrom()!=null && s.validTo()!=null && now>=s.validFrom() && now<s.validTo();}
    private static boolean overlaps(Scope a,Scope b){return "TENANT".equals(a.mode()) || "TENANT".equals(b.mode()) || a.shopIds().stream().anyMatch(b.shopIds()::contains);}
    private static Scope union(List<Source> sources){
        if(sources.isEmpty() || sources.stream().anyMatch(s->"TENANT".equals(s.scope().mode())))return TENANT;
        return new Scope("SHOP_SET",sources.stream().flatMap(s->s.scope().shopIds().stream()).distinct().sorted().toList());
    }
    private static Scope scope(JsonNode n,Set<Long> shops){
        String mode=text(n,"mode");List<String> ids=new ArrayList<>();
        for(JsonNode id:array(n,"shopIds")){long value=decimalId(id);need(shops.contains(value),"FOREIGN_SHOP_SCOPE");ids.add(Long.toString(value));}
        need(ids.size()==new HashSet<>(ids).size(),"DUPLICATE_SHOP_SCOPE");
        need("TENANT".equals(mode)&&ids.isEmpty() || "SHOP_SET".equals(mode)&&!ids.isEmpty(),"INVALID_SCOPE");
        return new Scope(mode,ids.stream().sorted().toList());
    }
    private static List<Quota> quotas(JsonNode root,com.dining.saas.module.merchant.model.ShopQuotaUsage usage){
        List<Quota> result=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(JsonNode q:array(root,"quotas")){
            String resource=text(q,"resource"),mode=text(q,"mode");need(seen.add(resource),"DUPLICATE_QUOTA");
            need(Set.of("LIMITED","UNLIMITED","DISABLED","UNCONFIGURED").contains(mode),"INVALID_QUOTA_MODE");
            JsonNode l=q.get("limit");need(l!=null,"INVALID_QUOTA_LIMIT");Long limit=l.isNull()?null:nonnegative(l);
            need("LIMITED".equals(mode)?limit!=null:"DISABLED".equals(mode)?limit==null||limit==0:limit==null,"INVALID_QUOTA_LIMIT");
            String policy=q.path("countingPolicy").isTextual()?q.get("countingPolicy").asText():null;
            // Only SHOP has an agreed counting policy; STAFF/DEVICE remain unavailable.
            if(!"SHOP".equals(resource) || !"OPENED_NOT_ARCHIVED".equals(policy)){
                mode="UNCONFIGURED";limit=null;
                // The agreed SHOP counting rule is independent of an invalid contract quota.
                policy="SHOP".equals(resource)?"OPENED_NOT_ARCHIVED":null;
            }
            result.add(quota(resource,mode,limit,policy,usage));
        }
        if(!seen.contains("SHOP"))result.add(quota("SHOP","UNCONFIGURED",null,"OPENED_NOT_ARCHIVED",usage));
        return List.copyOf(result);
    }
    private static Quota quota(String resource,String mode,Long limit,String policy,com.dining.saas.module.merchant.model.ShopQuotaUsage usage){
        boolean available="SHOP".equals(resource) && "OPENED_NOT_ARCHIVED".equals(policy) && "AVAILABLE".equals(usage.countingStatus());
        Long used=available?usage.used():null;
        Long over=used==null?null:switch(mode){case "LIMITED"->Math.max(used-limit,0);case "UNLIMITED"->0L;default->null;};
        return new Quota(resource,mode,limit,used,over,policy,available?"AVAILABLE":"UNAVAILABLE");
    }
    private static void prices(JsonNode n){
        need("CNY".equals(text(n,"currency")) && "FEN".equals(text(n,"unit")) && nonblank(text(n,"source")),"INVALID_PRICE_SOURCE");
        for(String field:List.of("base","extraShop")){JsonNode v=n.get(field);need(v!=null,"INVALID_PRICE");if(!v.isNull())nonnegative(v);}
        for(JsonNode price:array(n,"featurePackages")){need(price.isObject(),"INVALID_PRICE");JsonNode amount=price.get("amount");need(amount!=null,"INVALID_PRICE");if(!amount.isNull())nonnegative(amount);}
    }
    private static JsonNode obj(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null&&v.isObject(),"INVALID_"+key);return v;}
    private static JsonNode array(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null&&v.isArray(),"INVALID_"+key);return v;}
    private static String text(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null&&v.isTextual()&&nonblank(v.asText()),"INVALID_"+key);return v.asText();}
    private static long integer(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null&&v.isIntegralNumber()&&v.canConvertToLong(),"INVALID_"+key);return v.asLong();}
    private static long epoch(JsonNode n,String key){long value=integer(n,key);need(value>=0,"INVALID_TIME");return value;}
    private static boolean bool(JsonNode n,String key){JsonNode v=n==null?null:n.get(key);need(v!=null&&v.isBoolean(),"INVALID_"+key);return v.asBoolean();}
    private static long nonnegative(JsonNode v){need(v.isIntegralNumber()&&v.canConvertToLong()&&v.asLong()>=0,"INVALID_NUMBER");return v.asLong();}
    private static long decimalId(JsonNode n){need(n!=null&&n.isTextual()&&n.asText().matches("[1-9][0-9]{0,18}"),"INVALID_ID");return Long.parseLong(n.asText());}
    private static boolean nonblank(String value){return value!=null&&!value.isBlank();}
    private static void need(boolean valid,String message){if(!valid)throw new IllegalArgumentException(message);}
}
