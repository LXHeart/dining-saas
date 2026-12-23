package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCreationSchemaBinding.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.encode;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.hash;

/** SYNTHETIC_TEST_ONLY schema wire evidence; no actual issuer or source provenance is claimed. */
class OpeningCreationSchemaBindingTest {
    static Binding binding(String v421,String v422,boolean schema){
        var groups=new ArrayList<Group>();for(var d:DESCRIPTORS){
            String mode=d.groupId().equals("V421_HISTORY")?v421:d.groupId().equals("V422_HISTORY")?v422:"LIVE_QUERY";
            Map<String,Long> counts=null;if(mode.equals("FROZEN_EMPTY")){counts=new LinkedHashMap<>();for(String table:d.tables())counts.put(table,0L);}
            groups.add(new Group(d.groupId(),mode,d.fingerprint(),List.of(ORIGIN),counts));
        }
        return new Binding(1,"CREATION_SCHEMA_BINDING",CYCLE,LAUNCH,hash(encode(target())),hash(encode(host())),hash(encode(manifest())),hash(encode(config())),schema,false,VERSION,QUERY_SET_HASH,NOW-5000,"f".repeat(64),groups);
    }
    record Bundle(String raw,OwnedLegacyRecord record,LocalLaunchPermit permit) {}
    static Bundle bundle(Binding binding){
        String raw=encode(binding);var refs=new ArrayList<>(refs());refs.add(new ArtifactRef(relativePath(LAUNCH),hash(raw),raw.getBytes(StandardCharsets.UTF_8).length,"CUSTODY"));refs.sort(Comparator.comparing(ArtifactRef::relativePath));
        var base=record();var record=new OwnedLegacyRecord(base.version(),base.cycleId(),base.recordId(),base.decisionId(),base.ownerUid(),base.hostRecordId(),base.target(),base.provenance(),base.executables(),refs,base.state(),base.createdAt());
        var p=permit();var permit=new LocalLaunchPermit(p.version(),p.cycleId(),p.permitId(),p.launchId(),p.purpose(),p.mode(),p.target(),p.localHost(),hash(encode(record)),p.authorizationRefHash(),p.executable(),p.runtimeManifestHash(),p.configHash(),p.entryScope(),p.issuedAt(),p.expiresAt(),p.issuerArtifactHash());
        return new Bundle(raw,record,permit);
    }
    static Binding checked(Binding b){var x=bundle(b);return bind(x.raw,x.permit,x.record,config(),b.rehearsalSchemaEnabled(),false);}
    @ParameterizedTest @ValueSource(strings={"NEVER_PRESENT_PROVEN","FROZEN_EMPTY"})
    void falseRehearsalUsesExplicitEvidenceAndKeepsBothOldConfigBytesAndQuerySetBound(String mode){
        var b=binding("NEVER_PRESENT_PROVEN",mode,false);assertEquals(b,checked(b));assertTrue(canCreate(b));
        assertEquals(6,tree(config()).size());assertEquals(List.of("BASE_CREATE","V420_HISTORY","V420_SOURCE","V421_HISTORY","V422_HISTORY"),b.groups().stream().map(Group::groupId).toList());
        assertEquals(List.of("opening_request","shop_opening_profile"),DESCRIPTORS.get(1).tables());
    }
    @Test void liveCQueriesRequireExplicitSchemaTrueAndNeverGrantWriteC(){
        var b=binding("LIVE_QUERY","LIVE_QUERY",true);assertEquals(b,checked(b));assertTrue(canCreate(b));
        var x=bundle(b);rejected(()->bind(x.raw,x.permit,x.record,config(),false,false));rejected(()->bind(x.raw,x.permit,x.record,config(),true,true));
    }
    @ParameterizedTest @ValueSource(strings={"BASE_CREATE","V420_HISTORY","V420_SOURCE","V421_HISTORY","V422_HISTORY"})
    void anyUnknownGroupDisablesTrackedCreationWithoutFabricatingAnEmptyHistory(String id){
        var b=binding("LIVE_QUERY","FROZEN_EMPTY",false);var groups=new ArrayList<>(b.groups());int i=groups.stream().map(Group::groupId).toList().indexOf(id);var prior=groups.get(i);groups.set(i,new Group(id,"DENY",prior.descriptorHash(),List.of(),null));
        var changed=copy(b,groups);assertEquals(changed,checked(changed));assertFalse(canCreate(changed));
    }
    static Binding copy(Binding b,List<Group> groups){return new Binding(b.version(),b.kind(),b.cycleId(),b.launchId(),b.targetHash(),b.localHostHash(),b.runtimeManifestHash(),b.configHash(),b.rehearsalSchemaEnabled(),b.rehearsalWriteEnabled(),b.querySetVersion(),b.querySetHash(),b.capturedAt(),b.maintenanceEvidenceHash(),groups);}
    @ParameterizedTest @ValueSource(strings={"nonempty","missing-table","extra-table","wrong-order","null-counts","false-live","source-never","v421-frozen","invented-mode","unknown-group","missing-group"})
    void modesAndExactWholeGroupEvidenceCannotBeInvented(String kind){
        var node=tree(binding("LIVE_QUERY","FROZEN_EMPTY",false));var g=(ObjectNode)node.path("groups").get(4);var counts=(ObjectNode)g.get("rowCounts");
        switch(kind){
            case "nonempty"->counts.put("shop_rehearsal_event",1);case "missing-table"->counts.remove("shop_rehearsal_event");case "extra-table"->counts.put("foreign_table",0);
            case "wrong-order"->{g.putObject("rowCounts").put("shop_rehearsal_event",0).put("shop_rehearsal",0);}
            case "null-counts"->g.putNull("rowCounts");case "false-live"->{g.put("mode","LIVE_QUERY");g.putNull("rowCounts");}
            case "source-never"->((ObjectNode)node.path("groups").get(2)).put("mode","NEVER_PRESENT_PROVEN");
            case "v421-frozen"->((ObjectNode)node.path("groups").get(3)).put("mode","FROZEN_EMPTY");case "invented-mode"->g.put("mode","FLAG_DISABLED");
            case "unknown-group"->g.put("groupId","FAKE");default->((com.fasterxml.jackson.databind.node.ArrayNode)node.path("groups")).remove(4);
        }
        rejected(()->parse(encode(node),Binding.class));
    }
    @ParameterizedTest @ValueSource(strings={"launchId","targetHash","localHostHash","runtimeManifestHash","configHash","querySetHash","maintenanceEvidenceHash","rehearsalSchemaEnabled","rehearsalWriteEnabled","capturedAt","kind","querySetVersion"})
    void sidecarDoesNotEscapeTargetLaunchPackageConfigurationOrEvidenceBindings(String field){
        var node=tree(binding("LIVE_QUERY","FROZEN_EMPTY",false));
        switch(field){case "launchId"->node.put(field,ID);case "capturedAt"->node.put(field,NOW+1);case "rehearsalSchemaEnabled","rehearsalWriteEnabled"->node.put(field,true);case "kind","querySetVersion"->node.put(field,"different");default->node.put(field,"1".repeat(64));}
        rejected(()->{var b=parse(encode(node),Binding.class);checked(b);});
    }
    @Test void exactSidecarReferenceAndEveryEvidenceHashMustBelongToTheSameOwnedRecord(){
        var b=binding("LIVE_QUERY","FROZEN_EMPTY",false);var x=bundle(b);rejected(()->bind(x.raw,permit(),record(),config(),false,false));
        var groups=new ArrayList<>(b.groups());var g=groups.get(0);groups.set(0,new Group(g.groupId(),g.mode(),g.descriptorHash(),List.of("1".repeat(64)),null));rejected(()->checked(copy(b,groups)));
        var changed=tree(b);((ObjectNode)changed.path("groups").get(0)).put("descriptorHash","1".repeat(64));rejected(()->parse(encode(changed),Binding.class));
    }
    @Test void checkedFeatureCannotClaimItsHistoryGroupNeverExisted(){
        var b=binding("NEVER_PRESENT_PROVEN","FROZEN_EMPTY",false);var config=new ResolvedConfig(false,false,true,true,config().writerFlags(),"NEW_INTENTS");
        var n=tree(b);n.put("configHash",hash(encode(config)));var changed=parse(encode(n),Binding.class);var x=bundle(changed);
        var p=tree(x.permit);p.put("configHash",hash(encode(config)));var permit=parse(encode(p),LocalLaunchPermit.class);
        rejected(()->bind(x.raw,permit,x.record,config,false,false));
    }
}
