package com.dining.saas.module.merchant.service;

import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** Creation-schema wire evidence and fixed query definitions. This is not a runtime authorization provider. */
final class OpeningCreationSchemaBinding {
    static final String VERSION="opening-creation-history-v1";
    enum Mode {LIVE_QUERY,NEVER_PRESENT_PROVEN,FROZEN_EMPTY,DENY}
    record Query(String sql,String arguments,String result) {}
    record Descriptor(String groupId,List<String> tables,List<Query> tenantQueries,List<Query> shopQueries) {
        Descriptor {tables=List.copyOf(tables);tenantQueries=List.copyOf(tenantQueries);shopQueries=List.copyOf(shopQueries);}
        String fingerprint(){return hash(encode(this));}
    }
    record Group(String groupId,String mode,String descriptorHash,List<String> evidenceHashes,Map<String,Long> rowCounts) {
        Group {evidenceHashes=List.copyOf(evidenceHashes);rowCounts=rowCounts==null?null:ordered(rowCounts);}
    }
    record Binding(int version,String kind,String cycleId,String launchId,String targetHash,String localHostHash,
            String runtimeManifestHash,String configHash,boolean rehearsalSchemaEnabled,boolean rehearsalWriteEnabled,
            String querySetVersion,String querySetHash,long capturedAt,String maintenanceEvidenceHash,List<Group> groups) {
        Binding {groups=List.copyOf(groups);}
    }
    private static final List<String> BASE_TENANT=List.of("catalog_command_receipt","resource_request","shop_calendar_request","shop_opening_evidence",
            "admin_operation_log","platform_operation_log","idempotent_record","idempotent_commit","merchant_entitlement_guard",
            "merchant_subscription_revision","merchant_entitlement_grant","shop","admin_user","admin_role","admin_user_role",
            "admin_user_shop","admin_role_permission","platform_bill","merchant_pay_config","merchant_miniapp");
    private static final List<String> BASE_SHOP=List.of("catalog_command_receipt","business_hour","shop_calendar","shop_calendar_rule","shop_calendar_request",
            "shop_opening_evidence","table_area","dining_table","dish_category","dish","home_block");
    static final List<Descriptor> DESCRIPTORS=descriptors();
    static final String QUERY_SET_HASH=hash(encode(DESCRIPTORS));
    static String relativePath(String launchId){uuid(launchId);return "creation/"+launchId+"/schema.json";}
    static List<Descriptor> descriptors(){
        var tenant=new ArrayList<Query>();tenant.add(new Query("SELECT COUNT(*) FROM merchant WHERE id=?","TENANT","COUNT"));
        for(String table:BASE_TENANT)tenant.add(count(table,"merchant_id=?","TENANT"));
        var shop=new ArrayList<Query>();shop.add(new Query("SELECT COUNT(*) FROM shop WHERE id=?","SHOP","COUNT"));
        for(String table:BASE_SHOP)shop.add(count(table,"merchant_id=? AND shop_id=?","TENANT_SHOP"));
        shop.add(count("resource_request","merchant_id=? AND resource_id=?","TENANT_SHOP"));
        for(String table:List.of("admin_operation_log","platform_operation_log"))shop.add(count(table,"merchant_id=? AND UPPER(target_type)='SHOP' AND target_id=?","TENANT_SHOP"));
        for(String table:List.of("idempotent_record","idempotent_commit"))shop.add(new Query("SELECT result_json FROM "+table+" WHERE merchant_id=? AND biz_type='shop:create' AND result_json IS NOT NULL","TENANT","IDEMPOTENT_SHOP_RESULT"));
        var tables=new TreeSet<String>(BASE_TENANT);tables.addAll(BASE_SHOP);tables.add("merchant");
        return List.of(new Descriptor("BASE_CREATE",List.copyOf(tables),tenant,shop),
                pair("V420_HISTORY",List.of("opening_request","shop_opening_profile")),
                new Descriptor("V420_SOURCE",List.of("opening_source_revision"),List.of(count("opening_source_revision","merchant_id=?","TENANT")),
                        List.of(count("opening_source_revision","merchant_id=? AND scope_type='SHOP' AND scope_id=?","TENANT_SHOP"))),
                pair("V421_HISTORY",List.of("shop_opening_check_run","shop_opening_material")),
                pair("V422_HISTORY",List.of("shop_rehearsal","shop_rehearsal_event")));
    }
    private static Query count(String table,String where,String args){return new Query("SELECT COUNT(*) FROM "+table+" WHERE "+where,args,"COUNT");}
    private static Descriptor pair(String id,List<String> tables){return new Descriptor(id,tables,tables.stream().map(t->count(t,"merchant_id=?","TENANT")).toList(),tables.stream().map(t->count(t,"merchant_id=? AND shop_id=?","TENANT_SHOP")).toList());}
    static void validate(Binding b){
        check(b!=null&&b.version==1&&"CREATION_SCHEMA_BINDING".equals(b.kind)&&CYCLE.equals(b.cycleId));uuid(b.launchId);
        sha(b.targetHash);sha(b.localHostHash);sha(b.runtimeManifestHash);sha(b.configHash);sha(b.maintenanceEvidenceHash);timestamp(b.capturedAt);
        check(!b.rehearsalWriteEnabled&&VERSION.equals(b.querySetVersion)&&QUERY_SET_HASH.equals(b.querySetHash)&&b.groups.size()==DESCRIPTORS.size());
        for(int i=0;i<DESCRIPTORS.size();i++){
            var expected=DESCRIPTORS.get(i);var group=b.groups.get(i);check(expected.groupId.equals(group.groupId)&&expected.fingerprint().equals(group.descriptorHash));
            Mode mode=Mode.valueOf(group.mode);String last=null;for(String ref:group.evidenceHashes){sha(ref);check(last==null||last.compareTo(ref)<0);last=ref;}
            check(mode==Mode.DENY||!group.evidenceHashes.isEmpty());
            if(Set.of("BASE_CREATE","V420_HISTORY","V420_SOURCE").contains(group.groupId))check(mode==Mode.LIVE_QUERY||mode==Mode.DENY);
            if(group.groupId.equals("V421_HISTORY"))check(mode!=Mode.FROZEN_EMPTY);
            if(group.groupId.equals("V422_HISTORY")){
                if(b.rehearsalSchemaEnabled)check(mode==Mode.LIVE_QUERY||mode==Mode.DENY);
                else check(mode!=Mode.LIVE_QUERY);
            }
            if(mode==Mode.FROZEN_EMPTY){check(group.rowCounts!=null&&new ArrayList<>(group.rowCounts.keySet()).equals(expected.tables));check(group.rowCounts.values().stream().allMatch(n->n!=null&&n==0L));}
            else check(group.rowCounts==null);
        }
    }
    /** Checks byte/reference/config bindings; the trusted issuer must still verify the evidence contents. */
    static Binding bind(String raw,LocalLaunchPermit permit,OwnedLegacyRecord record,ResolvedConfig config,boolean rehearsalSchema,boolean rehearsalWrite){
        var b=parse(raw,Binding.class);ownership(permit,record);OpeningLocalBootstrapProtocol.validate(config);
        check(b.launchId.equals(permit.launchId())&&b.targetHash.equals(hash(encode(permit.target())))&&b.localHostHash.equals(hash(encode(permit.localHost())))
                &&b.runtimeManifestHash.equals(permit.runtimeManifestHash())&&b.configHash.equals(permit.configHash())&&b.configHash.equals(hash(encode(config)))
                &&b.rehearsalSchemaEnabled==rehearsalSchema&&b.rehearsalWriteEnabled==rehearsalWrite
                &&b.capturedAt>=permit.localHost().serverStartedAt()&&b.capturedAt<=record.createdAt()&&record.createdAt()<=permit.issuedAt());
        String ownHash=hash(raw);var refs=new HashMap<String,ArtifactRef>();ArtifactRef bindingRef=null;
        for(var ref:record.artifacts()){
            check(refs.put(ref.sha256(),ref)==null);
            if(ref.relativePath().equals(relativePath(b.launchId))){check(bindingRef==null);bindingRef=ref;}
        }
        check(bindingRef!=null&&bindingRef.kind().equals("CUSTODY")&&bindingRef.sha256().equals(ownHash)
                &&bindingRef.bytes()==raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        check(refs.containsKey(b.maintenanceEvidenceHash)&&!ownHash.equals(b.maintenanceEvidenceHash)&&refs.get(b.maintenanceEvidenceHash).kind().equals("CUSTODY"));
        for(var group:b.groups){
            for(String ref:group.evidenceHashes)check(refs.containsKey(ref)&&!ownHash.equals(ref));
            if(group.groupId.equals("V421_HISTORY")&&config.checkMaterialEnabled())check(group.mode.equals("LIVE_QUERY")||group.mode.equals("DENY"));
        }
        return b;
    }
    static boolean canCreate(Binding b){validate(b);return b.groups.stream().noneMatch(g->Mode.DENY.name().equals(g.mode));}
    private OpeningCreationSchemaBinding(){}
}
