package com.dining.saas.module.merchant.service;

import com.dining.saas.module.merchant.model.ShopQuotaUsage;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/** Read under the caller's entitlement guard. Ordinary APIs never manufacture opening evidence. */
@Component @RequiredArgsConstructor
public class ShopQuotaReader {
    private final JdbcTemplate jdbc;
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private record ShopRow(long id,Long opened,String source,String reference,Long archived,String reason,
            Long archivedBy,String archivedReference,long version,Long created) {}
    private record Evidence(long id,long tenant,long shop,int schema,String source,String kind,Long opened,String timeSource,
            String manifest,String manifestHash,String rowHash,String json,String hash,String verifier,String verification,
            Long verified,Long created,String status) {}
    private record Receipt(long id,long tenant,long actor,String actorType,String operation,String request,int contract,
            String payloadHash,long shop,String status,String json,String hash,Long created,Long completed) {}

    public ShopQuotaUsage read(long tenant,boolean guardPresent) {
        List<ShopRow> shops=jdbc.query("SELECT id,opened_at,opened_source,opened_reference,archived_at,archive_reason,archived_by,archived_reference,resource_version,created_at FROM shop WHERE merchant_id=? ORDER BY id",
                (r,n)->new ShopRow(r.getLong("id"),time(r,"opened_at"),r.getString("opened_source"),r.getString("opened_reference"),time(r,"archived_at"),r.getString("archive_reason"),r.getObject("archived_by",Long.class),r.getString("archived_reference"),r.getLong("resource_version"),time(r,"created_at")),tenant);
        // Only the explicitly referenced versions are fetched. No latest-row or arbitrary-string fallback.
        var evidence=jdbc.query("SELECT e.* FROM shop_opening_evidence e JOIN shop s ON s.merchant_id=e.merchant_id AND s.id=e.shop_id AND BINARY s.opened_reference=BINARY CONCAT('shop_opening_evidence:',e.id) WHERE e.merchant_id=?",
                (r,n)->new Evidence(r.getLong("id"),r.getLong("merchant_id"),r.getLong("shop_id"),r.getInt("schema_version"),r.getString("source_type"),r.getString("evidence_class"),time(r,"opened_at"),r.getString("time_source"),r.getString("manifest_reference"),r.getString("manifest_sha256"),r.getString("legacy_row_hash"),r.getString("evidence_json"),r.getString("evidence_hash"),r.getString("verified_by"),r.getString("verification_reference"),time(r,"verified_at"),time(r,"created_at"),r.getString("status")),tenant);
        var receipts=jdbc.query("SELECT DISTINCT r.* FROM resource_request r JOIN shop s ON s.merchant_id=r.merchant_id AND s.id=r.resource_id AND (BINARY s.opened_reference=BINARY CONCAT('resource_request:',r.id) OR BINARY s.archived_reference=BINARY CONCAT('resource_request:',r.id)) WHERE r.merchant_id=?",
                (r,n)->new Receipt(r.getLong("id"),r.getLong("merchant_id"),r.getLong("actor_id"),r.getString("actor_type"),r.getString("operation"),r.getString("request_id"),r.getInt("contract_version"),r.getString("payload_hash"),r.getLong("resource_id"),r.getString("status"),r.getString("result_json"),r.getString("result_hash"),time(r,"created_at"),time(r,"completed_at")),tenant);
        Map<Long,Evidence> byEvidence=new HashMap<>();evidence.forEach(e->byEvidence.put(e.id(),e));
        Map<Long,Receipt> byReceipt=new HashMap<>();receipts.forEach(r->byReceipt.put(r.id(),r));
        Map<Long,String> states=new LinkedHashMap<>();Set<String> reasons=new LinkedHashSet<>();long used=0;
        if(!guardPresent)reasons.add("NO_ENTITLEMENT_GUARD");
        for(var s:shops){
            String state="UNVERIFIED";
            try {
                need(s.id()>0 && s.version()>=1 && s.opened()!=null && s.opened()>=0);
                if("LEGACY_OPENED".equals(s.source()))legacy(tenant,s,byEvidence.get(reference(s.reference(),"shop_opening_evidence:")));
                else if("RESOURCE_CREATE".equals(s.source()))created(tenant,s,byReceipt.get(reference(s.reference(),"resource_request:")));
                else throw new IllegalArgumentException();
                if(s.archived()==null){need(s.reason()==null && s.archivedBy()==null && s.archivedReference()==null);state="OPENED";used++;}
                else {archived(tenant,s,byReceipt.get(reference(s.archivedReference(),"resource_request:")));state="ARCHIVED";}
            }catch(IllegalArgumentException e){reasons.add("SHOP_SOURCE_INVALID");reasons.add("SHOP_USAGE_UNVERIFIED");}
            states.put(s.id(),state);
        }
        return new ShopQuotaUsage(reasons.isEmpty()?used:null,reasons.isEmpty()?"AVAILABLE":"UNAVAILABLE",List.copyOf(reasons),states);
    }
    private static void legacy(long tenant,ShopRow s,Evidence e){
        need(e!=null && e.id()>0 && e.tenant()==tenant && e.shop()==s.id() && e.schema()==1
                && "VERIFIED".equals(e.status()) && "LEGACY_OPENED".equals(e.source())
                && Set.of("LOCAL_SYNTHETIC","HISTORICAL_VERIFIED").contains(e.kind()) && "SOURCE_CREATED_AT".equals(e.timeSource())
                && Objects.equals(e.opened(),s.opened()) && Objects.equals(e.opened(),s.created())
                && e.verified()!=null && e.verified()>=e.opened() && e.created()!=null && e.created()>=e.verified());
        text(e.manifest(),255);hash(e.manifestHash());hash(e.rowHash());text(e.verifier(),128);text(e.verification(),255);
        JsonNode n=verified(e.json(),e.hash());keys(n,"schemaVersion","merchantId","shopId","sourceType","evidenceClass","openedAt","timeSource","legacyRowHash","manifest","sourceArtifacts","verification");
        need(number(n,"schemaVersion")==1 && id(n,"merchantId")==tenant && id(n,"shopId")==s.id()
                && "LEGACY_OPENED".equals(string(n,"sourceType")) && e.kind().equals(string(n,"evidenceClass"))
                && number(n,"openedAt")==e.opened() && e.timeSource().equals(string(n,"timeSource")) && e.rowHash().equals(string(n,"legacyRowHash")));
        JsonNode m=n.get("manifest");keys(m,"reference","sha256","entryKey");
        need(e.manifest().equals(string(m,"reference")) && e.manifestHash().equals(string(m,"sha256")));text(string(m,"entryKey"),255);
        JsonNode a=n.get("sourceArtifacts");need(a!=null && a.isArray() && !a.isEmpty());
        for(var item:a){keys(item,"reference","sha256","entryKey");text(string(item,"reference"),255);hash(string(item,"sha256"));text(string(item,"entryKey"),255);}
        JsonNode v=n.get("verification");keys(v,"verifiedBy","reference","verifiedAt");
        need(e.verifier().equals(string(v,"verifiedBy")) && e.verification().equals(string(v,"reference")) && number(v,"verifiedAt")==e.verified());
    }
    private static JsonNode receipt(long tenant,ShopRow s,Receipt r,String operation){
        need(r!=null && r.id()>0 && r.tenant()==tenant && r.shop()==s.id() && r.actor()>0 && "ADMIN".equals(r.actorType())
                && operation.equals(r.operation()) && r.contract()==2 && "SUCCEEDED".equals(r.status()) && r.request()!=null
                && r.request().matches("[A-Za-z0-9_-]{1,64}") && r.created()!=null && r.created()>=0 && r.completed()!=null && r.completed()>=r.created());
        hash(r.payloadHash());JsonNode n=verified(r.json(),r.hash());
        keys(n,"contractVersion","operation","requestId","shopId","resourceVersion","entitlementVersion","lifecycle","openedAt","archivedAt","status","businessStatus","quota","completedAt");
        need(number(n,"contractVersion")==2 && operation.equals(string(n,"operation")) && r.request().equals(string(n,"requestId"))
                && id(n,"shopId")==s.id() && id(n,"resourceVersion")<=s.version() && id(n,"entitlementVersion")>0
                && number(n,"openedAt")==s.opened() && number(n,"completedAt")==r.completed()
                && r.completed()>=s.opened() && Set.of(0L,1L).contains(number(n,"status")) && Set.of(0L,1L).contains(number(n,"businessStatus")));
        JsonNode q=n.get("quota");keys(q,"resource","mode","limit","used","overLimit","countingPolicy","countingStatus");
        need("SHOP".equals(string(q,"resource")) && "OPENED_NOT_ARCHIVED".equals(string(q,"countingPolicy")));
        String mode=string(q,"mode"),counting=string(q,"countingStatus");need(Set.of("LIMITED","UNLIMITED","DISABLED","UNCONFIGURED").contains(mode));
        Long limit=nullable(q,"limit"),used=nullable(q,"used"),over=nullable(q,"overLimit");
        need("LIMITED".equals(mode)?limit!=null:"DISABLED".equals(mode)?limit==null||limit==0:limit==null);
        need(Set.of("AVAILABLE","UNAVAILABLE").contains(counting));
        if("UNAVAILABLE".equals(counting))need(used==null && over==null);
        else {need(used!=null);Long expected=switch(mode){case "LIMITED"->Math.max(used-limit,0);case "UNLIMITED"->0L;default->null;};need(Objects.equals(expected,over));}
        return n;
    }
    private static void created(long tenant,ShopRow s,Receipt r){
        JsonNode n=receipt(tenant,s,r,"CREATE");need(id(n,"resourceVersion")==1 && "OPENED".equals(string(n,"lifecycle")) && n.get("archivedAt").isNull() && number(n,"status")==1 && number(n,"businessStatus")==0);
    }
    private static void archived(long tenant,ShopRow s,Receipt r){
        need(s.archived()>=s.opened() && s.archivedBy()!=null);text(s.reason(),500);
        JsonNode n=receipt(tenant,s,r,"ARCHIVE");need(r.actor()==s.archivedBy() && "ARCHIVED".equals(string(n,"lifecycle")) && number(n,"archivedAt")==s.archived() && id(n,"resourceVersion")>=2 && number(n,"businessStatus")==0);
    }
    private static long reference(String value,String prefix){need(value!=null && value.startsWith(prefix));String n=value.substring(prefix.length());need(n.matches("[1-9][0-9]{0,18}"));try{return Long.parseLong(n);}catch(NumberFormatException e){throw new IllegalArgumentException();}}
    private static JsonNode verified(String value,String expected){hash(expected);need(value!=null);try {need(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))).equals(expected));return JSON.readTree(value);}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}catch(java.io.IOException e){throw new IllegalArgumentException();}}
    private static void keys(JsonNode n,String... keys){need(n!=null && n.isObject());Set<String> actual=new HashSet<>();n.fieldNames().forEachRemaining(actual::add);need(actual.equals(Set.of(keys)));}
    private static String string(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null && v.isTextual());return v.textValue();}
    private static long number(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null && v.isIntegralNumber() && v.canConvertToLong() && v.longValue()>=0);return v.longValue();}
    private static Long nullable(JsonNode n,String key){JsonNode v=n.get(key);need(v!=null);return v.isNull()?null:number(n,key);}
    private static long id(JsonNode n,String key){String v=string(n,key);need(v.matches("[1-9][0-9]{0,18}"));try{return Long.parseLong(v);}catch(NumberFormatException e){throw new IllegalArgumentException();}}
    private static void hash(String s){need(s!=null && s.matches("[0-9a-f]{64}"));}
    private static void text(String s,int max){need(s!=null && !s.isBlank() && s.equals(s.trim()) && s.length()<=max);}
    private static void need(boolean ok){if(!ok)throw new IllegalArgumentException();}
    private static Long time(ResultSet r,String field)throws SQLException{LocalDateTime t=r.getObject(field,LocalDateTime.class);return t==null?null:t.atZone(ZONE).toInstant().toEpochMilli();}
}
