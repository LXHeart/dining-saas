package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.module.merchant.dto.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.ShopOpeningService.*;

/** Immutable historical readers and pure effective-state projection. No business writer lives here. */
@Component
public class OpeningCheckStore {
    public static final String CHECKER="opening-local-v1";
    private static final ObjectMapper JSON=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final JdbcTemplate jdbc;private final boolean enabled;
    public OpeningCheckStore(JdbcTemplate jdbc,OpeningProfileStore profiles,@Value("${dining.opening.check-material-enabled:false}") boolean enabled){
        if(enabled&&!profiles.enabled())throw new IllegalStateException("Opening checks require opening profiles");this.jdbc=jdbc;this.enabled=enabled;
    }
    public boolean enabled(){return enabled;}
    public record RunItem(String code,Evaluation evaluation) {}
    public record CheckRun(String id,String shopId,String checkerVersion,String profileVersion,String actorId,long checkedAt,List<SourceVersion> sourceVersions,List<RunItem> items,String resultHash) {}
    public record RunSummary(String id,String shopId,long checkedAt,String checkerVersion,int passCount,int failCount,int unknownCount) {}
    public record RunView(CheckRun run,List<Item> current) {}
    public record Last(String runId,String checkerVersion,long checkedAt,Evaluation original) {}
    public record Material(String id,String shopId,String checkCode,String reference,String note,String status,String actorId,long createdAt,List<SourceVersion> sourceVersions) {}
    public record MaterialSummary(String id,String status,long createdAt) {}
    static ObjectNode tree(Object o){return JSON.valueToTree(o);}
    static String hash(Object o){return ShopCalendarInput.hashJson(JSON.valueToTree(o));}
    static String runHash(CheckRun run){var n=tree(run);n.remove("resultHash");return ShopCalendarInput.hashJson(n);}
    static ArrayNode inputHashes(List<RunItem> items){var n=JSON.createArrayNode();for(var i:items)n.addObject().put("code",i.code()).put("hash",hash(i.evaluation()));return n;}
    static CheckRun create(long id,long actor,View facts){
        var items=facts.items().stream().map(i->new RunItem(i.code(),saved(i.live()))).toList();
        var run=new CheckRun(Long.toString(id),facts.shopId(),CHECKER,facts.profile().version(),Long.toString(actor),facts.evaluatedAt(),facts.sourceVersions(),items,null);
        return new CheckRun(run.id(),run.shopId(),run.checkerVersion(),run.profileVersion(),run.actorId(),run.checkedAt(),run.sourceVersions(),run.items(),runHash(run));
    }
    static Evaluation saved(Evaluation e){
        if(e.sourceVersions().stream().allMatch(s->"COMPLETE".equals(s.coverage())&&s.revision()!=null))return e;
        var reasons=new LinkedHashSet<>(e.reasonCodes());reasons.add("WRITER_UNCOVERED");
        return new Evaluation("UNKNOWN","WRITER_UNCOVERED",e.evidenceLevel(),List.copyOf(reasons),e.evaluatedAt(),e.validUntil(),e.sourceVersions(),e.facts(),e.material());
    }
    CheckRun run(long tenant,long shop,long id){
        var rows=jdbc.query("SELECT id,actor_id,checked_at,checker_version,profile_version,source_versions_json,results_json,input_hashes_json,result_hash FROM shop_opening_check_run WHERE merchant_id=? AND shop_id=? AND id=?",(r,n)->new Object[]{r.getString(1),r.getString(2),OpeningProfileStore.epoch(r.getObject(3,LocalDateTime.class)),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9)},tenant,shop,id);
        if(rows.isEmpty())return null;var v=rows.get(0);
        try{
            JsonNode rawItems=ShopResourceInput.strict((String)v[6]);var items=Arrays.asList(JSON.treeToValue(rawItems,RunItem[].class));
            var run=new CheckRun((String)v[0],Long.toString(shop),(String)v[3],(String)v[4],(String)v[1],(Long)v[2],OpeningCheckInput.sources(ShopResourceInput.strict((String)v[5])),items,(String)v[8]);
            require(rawItems.equals(JSON.valueToTree(items)));validate(run,tenant,shop);
            require(ShopResourceInput.strict((String)v[7]).equals(inputHashes(items)));verifyResourceReceipt(tenant,shop,run.id(),run.actorId(),run.checkedAt(),"CHECK_RUN",run);return run;
        }catch(org.springframework.dao.DataAccessException ex){throw ex;}catch(Exception ex){throw OpeningProfileStore.corrupt();}
    }
    CheckRun latest(long tenant,long shop){var ids=jdbc.query("SELECT id FROM shop_opening_check_run WHERE merchant_id=? AND shop_id=? ORDER BY checked_at DESC,id DESC LIMIT 1",(r,n)->r.getLong(1),tenant,shop);return ids.isEmpty()?null:run(tenant,shop,ids.get(0));}
    List<Long> runIds(long tenant,long shop,long size,long offset){return jdbc.query("SELECT id FROM shop_opening_check_run WHERE merchant_id=? AND shop_id=? ORDER BY checked_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->r.getLong(1),tenant,shop,size,offset);}
    Material material(long tenant,long shop,long id){
        var rows=jdbc.query("SELECT id,check_code,reference_text,note,status,actor_id,source_versions_json,created_at FROM shop_opening_material WHERE merchant_id=? AND shop_id=? AND id=?",(r,n)->new Object[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),OpeningProfileStore.epoch(r.getObject(8,LocalDateTime.class))},tenant,shop,id);
        if(rows.isEmpty())return null;var v=rows.get(0);
        try{var m=new Material((String)v[0],Long.toString(shop),(String)v[1],(String)v[2],(String)v[3],(String)v[4],(String)v[5],(Long)v[7],OpeningCheckInput.sources(ShopResourceInput.strict((String)v[6])));validate(m,tenant,shop);verifyResourceReceipt(tenant,shop,m.id(),m.actorId(),m.createdAt(),"MATERIAL_ADD",m);return m;}catch(org.springframework.dao.DataAccessException ex){throw ex;}catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    private void verifyResourceReceipt(long tenant,long shop,String id,String actor,long completed,String operation,Object result){
        var rows=jdbc.query("SELECT request_id,input_json,payload_hash,result_json,result_hash,resource_version,completed_at,actor_id,contract_version FROM opening_request WHERE merchant_id=? AND shop_id=? AND operation=? AND actor_type='ADMIN' AND resource_id=?",(r,n)->new Object[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getLong(6),OpeningProfileStore.epoch(r.getObject(7,LocalDateTime.class)),r.getString(8),r.getInt(9)},tenant,shop,operation,id);
        require(rows.size()==1);var r=rows.get(0);JsonNode full=ShopResourceInput.strict((String)r[1]);var body=((ObjectNode)full).deepCopy();body.remove(List.of("merchantId","actorType","actorId","shopId","operation"));var input=OpeningCheckInput.parse(body.toString(),operation,null);input.validateScope(tenant,shop);
        require(input.canonical(tenant,Long.parseLong(actor),shop).equals(full)&&input.hash(tenant,Long.parseLong(actor),shop).equals(r[2])&&input.requestId().equals(r[0])&&actor.equals(r[7])&&Long.valueOf(1).equals(r[5])&&Integer.valueOf(1).equals(r[8])&&Long.valueOf(completed).equals(r[6]));
        if(result instanceof Material m)validateBinding(input,m);else {var run=(CheckRun)result;require(run.profileVersion().equals(input.expectedProfileVersion().toString())&&run.sourceVersions().equals(input.expectedSourceVersions()));}
        var expected=receipt(shop,input,id,completed,result);require(expected.equals(ShopResourceInput.strict((String)r[3]))&&hash(expected).equals(r[4]));
    }
    Map<String,MaterialSummary> latestMaterials(long tenant,long shop){
        var out=new HashMap<String,MaterialSummary>();for(String code:OpeningCheckInput.CODES.subList(8,15)){
            var ids=jdbc.query("SELECT id FROM shop_opening_material WHERE merchant_id=? AND shop_id=? AND check_code=? ORDER BY created_at DESC,id DESC LIMIT 1",(r,n)->r.getLong(1),tenant,shop,code);
            if(!ids.isEmpty()){var m=material(tenant,shop,ids.get(0));out.put(code,new MaterialSummary(m.id(),m.status(),m.createdAt()));}
        }return out;
    }
    static ObjectNode receipt(long shop,OpeningCheckInput input,String id,long time,Object result){var n=JSON.createObjectNode().put("contractVersion",1).put("operation",input.operation()).put("requestId",input.requestId()).put("shopId",Long.toString(shop)).put("resourceId",id).put("resourceVersion","1").put("completedAt",time);n.set("result",JSON.valueToTree(result));return n;}
    static void validateBinding(OpeningCheckInput input,Material m){
        require(input.checkCode().equals(m.checkCode())&&input.reference().equals(m.reference())&&Objects.equals(input.note(),m.note()));var expected=incrementMaterial(input.expectedSourceVersions());require(expected.equals(m.sourceVersions()));
    }
    static List<SourceVersion> incrementMaterial(List<SourceVersion> values){return values.stream().map(s->{if(!s.domain().equals("MATERIAL"))return s;long v=s.revision()==null?0:Long.parseLong(s.revision());require(v<Long.MAX_VALUE-1);return new SourceVersion(s.scopeType(),s.scopeId(),s.domain(),Long.toString(v+1),s.coverage());}).toList();}
    static View project(View view,CheckRun run){
        if(run==null)return new View(view.contractVersion(),view.shopId(),view.evaluatedAt(),view.zone(),view.profile(),view.sourceVersions(),view.items(),null,"UNKNOWN","NOT_VERIFIED",List.of("READ","PROFILE_SAVE","CHECK_RUN","MATERIAL_ADD"),view.requiredForRehearsal(),false,List.of("CHECK_NOT_SAVED"),view.trading());
        var items=current(view,run);String readiness=items.stream().filter(Item::requiredForRehearsal).anyMatch(i->i.effectiveState().equals("CURRENT")&&i.effectiveResult().equals("FAIL"))?"NOT_READY":items.stream().filter(Item::requiredForRehearsal).allMatch(i->i.effectiveState().equals("CURRENT")&&i.effectiveResult().equals("PASS"))?"READY":"UNKNOWN";
        return new View(view.contractVersion(),view.shopId(),view.evaluatedAt(),view.zone(),view.profile(),view.sourceVersions(),items,run.id(),readiness,"NOT_VERIFIED",List.of("READ","PROFILE_SAVE","CHECK_RUN","MATERIAL_ADD"),view.requiredForRehearsal(),false,List.of("REHEARSAL_NOT_IMPLEMENTED"),view.trading());
    }
    static List<Item> current(View view,CheckRun run){
        var out=new ArrayList<Item>();for(int n=0;n<15;n++){var live=view.items().get(n);var old=run.items().get(n).evaluation();var reasons=new LinkedHashSet<String>();
            if(old.sourceVersions().stream().anyMatch(s->!s.coverage().equals("COMPLETE")||s.revision()==null)||live.live().sourceVersions().stream().anyMatch(s->!s.coverage().equals("COMPLETE")||s.revision()==null))reasons.add("WRITER_UNCOVERED");
            if(!CHECKER.equals(run.checkerVersion()))reasons.add("CHECKER_CHANGED");if(!old.sourceVersions().equals(live.live().sourceVersions()))reasons.add("SOURCE_CHANGED");if(old.validUntil()!=null&&view.evaluatedAt()>=old.validUntil())reasons.add("TIME_BOUNDARY_REACHED");
            out.add(new Item(live.code(),live.title(),live.requiredForRehearsal(),live.live(),new Last(run.id(),run.checkerVersion(),run.checkedAt(),old),reasons.isEmpty()?old.result():"UNKNOWN",reasons.isEmpty()?"CURRENT":"STALE",List.copyOf(reasons),live.repair()));
        }return List.copyOf(out);
    }
    static void require(boolean value){if(!value)throw OpeningProfileStore.corrupt();}
    static void id(String value,boolean positive){ShopResourceInput.decimal(TextNode.valueOf(value),positive);}
    static void time(long value){require(value>=0&&value<=9007199254740991L);}
    static void vector(List<SourceVersion> values,List<String> domains,long tenant,long shop){
        require(values.stream().map(s->s.scopeType()+"."+s.domain()).toList().equals(domains));
        for(var s:values)require(s.scopeId().equals(Long.toString(s.scopeType().equals("TENANT")?tenant:shop))&&s.coverage().equals("INCOMPLETE"));
    }
    static void validate(Material m,long tenant,long shop){
        id(m.id(),true);id(m.actorId(),true);time(m.createdAt());require(m.shopId().equals(Long.toString(shop))&&OpeningCheckInput.external(m.checkCode())&&m.status().equals("PENDING"));
        require(OpeningCheckInput.text(TextNode.valueOf(m.reference()),1000,false).equals(m.reference()));if(m.note()!=null)require(Objects.equals(OpeningCheckInput.text(TextNode.valueOf(m.note()),1000,true),m.note())&&!m.note().isEmpty());
        vector(m.sourceVersions(),OpeningCheckInput.domains(m.checkCode()),tenant,shop);require(m.sourceVersions().stream().filter(s->s.domain().equals("MATERIAL")).allMatch(s->s.revision()!=null));
    }
    private static final Map<String,List<String>> FACTS=Map.of("SERVICE",List.of("serviceState","allowed","reason"),"SHOP",List.of("lifecycle","profileComplete","calendarStatus"),"MENU",List.of("eligibleSkuCount","invalidConfigurationCount","availabilityScope"),"STAFF",List.of("activeScopedCount"),"TABLE_CONFIG",List.of("enabledCount","invalidCount","scanVerified"),"PAYMENT_CONFIG",List.of("configured","validationSource","activeVersion","localStatus"),"FULFILLMENT_SELECTION",List.of("mode","scope"),"OWNER",List.of("assigned","activeInScope"));
    static void validate(CheckRun run,long tenant,long shop){
        require(run!=null&&run.checkerVersion()!=null);
        switch(run.checkerVersion()) {
            case "opening-local-v1" -> validateV1(run,tenant,shop);
            default -> throw OpeningProfileStore.corrupt();
        }
    }
    private static void validateV1(CheckRun run,long tenant,long shop){
        id(run.id(),true);id(run.actorId(),true);id(run.profileVersion(),false);require(!run.profileVersion().equals(Long.toString(Long.MAX_VALUE)));time(run.checkedAt());require(run.shopId().equals(Long.toString(shop))&&"opening-local-v1".equals(run.checkerVersion())&&runHash(run).equals(run.resultHash()));vector(run.sourceVersions(),OpeningCheckInput.ALL,tenant,shop);require(run.items().size()==15);
        for(int n=0;n<15;n++){var i=run.items().get(n);var e=i.evaluation();require(i.code().equals(OpeningCheckInput.CODES.get(n))&&e.evaluatedAt()==run.checkedAt()&&e.result().equals("UNKNOWN")&&e.sourceState().equals("WRITER_UNCOVERED")&&e.reasonCodes().contains("WRITER_UNCOVERED"));
            require(Set.of("LOCAL_FACT","NONE","MATERIAL_ONLY").contains(e.evidenceLevel())&&e.reasonCodes().size()==new HashSet<>(e.reasonCodes()).size());for(String reason:e.reasonCodes())require(REASONS.contains(reason));
            if(e.validUntil()!=null){time(e.validUntil());require(e.validUntil()>e.evaluatedAt());}vector(e.sourceVersions(),OpeningCheckInput.domains(i.code()),tenant,shop);require(e.sourceVersions().stream().allMatch(run.sourceVersions()::contains));
            require(e.facts().stream().map(Fact::key).toList().equals(FACTS.getOrDefault(i.code(),List.of("evidenceAvailable"))));for(var f:e.facts())validateFact(f);
            if(e.material()!=null){require(OpeningCheckInput.external(i.code())&&e.evidenceLevel().equals("MATERIAL_ONLY")&&e.reasonCodes().contains("MATERIAL_PENDING"));var raw=JSON.valueToTree(e.material());OpeningCheckInput.fields(raw,Set.of("id","status","createdAt"));id(raw.path("id").textValue(),true);require(raw.path("status").asText().equals("PENDING")&&raw.path("createdAt").isIntegralNumber()&&raw.path("createdAt").canConvertToLong());time(raw.path("createdAt").longValue());require(raw.path("createdAt").longValue()<=run.checkedAt());}
            else require(!e.evidenceLevel().equals("MATERIAL_ONLY"));
        }
    }
    private static void validateFact(Fact f){
        var v=JSON.valueToTree(f.value());switch(f.key()){
            case "allowed","profileComplete","configured","assigned","activeInScope","scanVerified","evidenceAvailable"->require(v.isBoolean()&&(!Set.of("scanVerified","evidenceAvailable").contains(f.key())||!v.booleanValue()));
            case "eligibleSkuCount","invalidConfigurationCount","activeScopedCount","enabledCount","invalidCount"->require(v.isIntegralNumber()&&v.canConvertToLong()&&v.longValue()>=0&&v.longValue()<=9007199254740991L);
            case "activeVersion"->{if(!v.isNull())id(v.textValue(),false);}
            case "availabilityScope"->require(v.asText().equals("CONFIG_ONLY"));case "scope"->require(v.asText().equals("SIMULATION_SELECTION_ONLY"));
            case "mode"->require(v.isNull()||v.isTextual()&&Set.of("KDS","PRINT").contains(v.textValue()));case "validationSource"->require(v.isNull()||v.isTextual()&&Set.of("STUB","WECHAT_CERTIFICATE","LEGACY_UNVERIFIED").contains(v.textValue()));
            case "serviceState"->require(v.isTextual()&&Set.of("UNCONFIGURED","NOT_STARTED","TRIAL","ACTIVE","GRACE","RESTRICTED_NEW","UNAVAILABLE","ENDED","DISABLED").contains(v.textValue()));
            case "lifecycle"->require(v.isTextual()&&Set.of("OPENED","ARCHIVED","UNVERIFIED").contains(v.textValue()));case "calendarStatus"->require(v.isTextual()&&Set.of("ACTIVE","UNCONFIGURED","INVALID").contains(v.textValue()));case "localStatus"->require(v.isTextual()&&Set.of("ACTIVE","ERROR","INACTIVE","INVALID","UNCONFIGURED").contains(v.textValue()));case "reason"->require(v.isNull()||v.isTextual()&&REASONS.contains(v.textValue()));default->throw OpeningProfileStore.corrupt();
        }
    }
    static final Set<String> REASONS=Set.of("WRITER_UNCOVERED","MATERIAL_PENDING","SHOP_PROFILE_INCOMPLETE","SHOP_CALENDAR_UNCONFIGURED","SHOP_CALENDAR_INVALID","SHOP_ARCHIVED","SHOP_UNVERIFIED","MENU_EMPTY","MENU_INVALID_CONFIGURATION","MENU_NO_ENABLED_SKU","SKU_SOURCE_UNVERIFIED","SPEC_SKU_MAPPING_UNVERIFIED","STAFF_MISSING","STAFF_ROLE_UNCONFIGURED","STAFF_AUTHORIZATION_UNVERIFIED","TABLE_MISSING","TABLE_INVALID_CONFIGURATION","PAYMENT_UNCONFIGURED","PAYMENT_NOT_ACTIVE","PAYMENT_METADATA_INVALID","PAYMENT_CONFIGURATION_ERROR","PAYMENT_FIELDS_MISSING","PAYMENT_VERIFICATION_REQUIRED","FULFILLMENT_SIMULATOR_NOT_AVAILABLE","OWNER_INVALID","FULFILLMENT_NOT_SELECTED","OWNER_UNASSIGNED","EXTERNAL_EVIDENCE_NOT_VERIFIED","CONFIGURATION_READ_LIMIT","NOT_STARTED","RESTRICTED_NEW","ENDED","DISABLED","UNAVAILABLE","UNCONFIGURED","MERCHANT_UNAVAILABLE","SHOP_UNAVAILABLE","SOURCE_CONFLICT","CAPABILITY_DISABLED","SHOP_CONTEXT_REQUIRED");
}
