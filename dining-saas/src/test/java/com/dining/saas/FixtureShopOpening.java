package com.dining.saas;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.HexFormat;

/** Explicit test-only records. Callers hold the test tenant guard; no production implicit backfill. */
final class FixtureShopOpening {
    /** Explicit isolated fixture setup, never applied to production shops or inferred from arbitrary rows. */
    static void opened(org.springframework.jdbc.core.JdbcTemplate jdbc,org.springframework.transaction.PlatformTransactionManager manager,long tenant,long shop,long evidence){
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(t->{jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,tenant);legacy(jdbc,tenant,shop,evidence);return null;});
    }
    static final ObjectMapper JSON=new ObjectMapper();
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    static String hash(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    static long epoch(LocalDateTime d){return d.atZone(ZONE).toInstant().toEpochMilli();}
    static LocalDateTime date(long t){return LocalDateTime.ofInstant(Instant.ofEpochMilli(t),ZONE);}
    static void legacy(JdbcTemplate jdbc,long tenant,long shop,long evidence){
        LocalDateTime opened=jdbc.queryForObject("SELECT created_at FROM shop WHERE merchant_id=? AND id=?",LocalDateTime.class,tenant,shop);
        long verified=System.currentTimeMillis();String manifest="TEST-SYNTHETIC-MANIFEST:"+shop,entry="tenant:"+tenant+"/shop:"+shop,ref="TEST-SYNTHETIC-REVIEW:"+shop,verifier="test/fixture-author",rowHash=hash("EXPLICIT-SYNTHETIC-ROW:"+tenant+":"+shop);
        ObjectNode n=JSON.createObjectNode().put("schemaVersion",1).put("merchantId",Long.toString(tenant)).put("shopId",Long.toString(shop)).put("sourceType","LEGACY_OPENED").put("evidenceClass","LOCAL_SYNTHETIC").put("openedAt",epoch(opened)).put("timeSource","SOURCE_CREATED_AT").put("legacyRowHash",rowHash);
        n.putObject("manifest").put("reference",manifest).put("sha256",hash(manifest)).put("entryKey",entry);
        n.putArray("sourceArtifacts").addObject().put("reference","TEST:FixtureShopOpening.java").put("sha256",hash("TEST explicit seed")).put("entryKey",entry);
        n.putObject("verification").put("verifiedBy",verifier).put("reference",ref).put("verifiedAt",verified);
        String raw=n.toString();jdbc.update("INSERT INTO shop_opening_evidence(id,merchant_id,shop_id,schema_version,source_type,evidence_class,opened_at,time_source,manifest_reference,manifest_sha256,legacy_row_hash,evidence_json,evidence_hash,verified_by,verification_reference,verified_at,created_at,status) VALUES(?,?,?,1,'LEGACY_OPENED','LOCAL_SYNTHETIC',?,'SOURCE_CREATED_AT',?,?,?,?,?,?,?,?,?,'VERIFIED')",evidence,tenant,shop,opened,manifest,hash(manifest),rowHash,raw,hash(raw),verifier,ref,date(verified),date(verified));
        jdbc.update("UPDATE shop SET opened_at=?,opened_source='LEGACY_OPENED',opened_reference=?,resource_version=resource_version+1,updated_at=updated_at WHERE merchant_id=? AND id=?",opened,"shop_opening_evidence:"+evidence,tenant,shop);
    }
    static ObjectNode receipt(JdbcTemplate jdbc,long tenant,long shop,long id,String operation,long version,long actor){
        return receipt(jdbc,tenant,shop,id,operation,version,actor,System.currentTimeMillis());
    }
    static ObjectNode receipt(JdbcTemplate jdbc,long tenant,long shop,long id,String operation,long version,long actor,long completed){
        var opened=jdbc.queryForObject("SELECT opened_at FROM shop WHERE merchant_id=? AND id=?",LocalDateTime.class,tenant,shop);String request="TEST-"+id;
        ObjectNode n=JSON.createObjectNode().put("contractVersion",2).put("operation",operation).put("requestId",request).put("shopId",Long.toString(shop)).put("resourceVersion",Long.toString(version)).put("entitlementVersion","1").put("lifecycle",operation.equals("ARCHIVE")?"ARCHIVED":"OPENED").put("openedAt",epoch(opened)).putNull("archivedAt").put("status",1).put("businessStatus",0).put("completedAt",completed);
        if(operation.equals("ARCHIVE"))n.put("archivedAt",completed);
        n.putObject("quota").put("resource","SHOP").put("mode","LIMITED").put("limit",10).put("used",operation.equals("ARCHIVE")?0:1).put("overLimit",0).put("countingPolicy","OPENED_NOT_ARCHIVED").put("countingStatus","AVAILABLE");
        String raw=n.toString();jdbc.update("INSERT INTO resource_request(id,merchant_id,actor_id,actor_type,operation,request_id,contract_version,payload_hash,resource_id,status,result_json,result_hash,created_at,completed_at) VALUES(?,?,?,'ADMIN',?,?,2,?,?,'SUCCEEDED',?,?,?,?)",id,tenant,actor,operation,request,hash("TEST-PAYLOAD-"+request),shop,raw,hash(raw),date(completed),date(completed));return n;
    }
    static void created(JdbcTemplate jdbc,long tenant,long shop,long receipt){
        jdbc.update("UPDATE shop SET opened_at=created_at,opened_source='RESOURCE_CREATE',opened_reference=?,resource_version=1,updated_at=updated_at WHERE merchant_id=? AND id=?","resource_request:"+receipt,tenant,shop);
        receipt(jdbc,tenant,shop,receipt,"CREATE",1,tenant+50);
    }
    static void archive(JdbcTemplate jdbc,long tenant,long shop,long receipt){
        archive(jdbc,tenant,shop,receipt,System.currentTimeMillis());
    }
    static void archive(JdbcTemplate jdbc,long tenant,long shop,long receipt,long completed){
        long version=jdbc.queryForObject("SELECT resource_version FROM shop WHERE merchant_id=? AND id=?",Long.class,tenant,shop)+1;
        var n=receipt(jdbc,tenant,shop,receipt,"ARCHIVE",version,tenant+50,completed);
        jdbc.update("UPDATE shop SET archived_at=?,archive_reason='TEST explicit archive',archived_by=?,archived_reference=?,business_status=0,resource_version=?,updated_at=updated_at WHERE merchant_id=? AND id=?",date(n.path("archivedAt").asLong()),tenant+50,"resource_request:"+receipt,version,tenant,shop);
    }
}
