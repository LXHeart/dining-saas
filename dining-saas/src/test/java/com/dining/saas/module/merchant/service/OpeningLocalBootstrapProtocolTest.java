package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.encode;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.hash;

/** SYNTHETIC_TEST_ONLY wire fixtures. No provider, runtime lease, issuer, or database permission. */
class OpeningLocalBootstrapProtocolTest {
    static final String ID="00000000-0000-0000-0000-000000000001",LAUNCH="00000000-0000-0000-0000-000000000002";
    static final String JAR="a".repeat(64),ISSUER="b".repeat(64),AUTH="c".repeat(64),ORIGIN="d".repeat(64);
    static final long NOW=1_794_292_000_000L;
    static final List<String> ENTRIES=List.of("PlatformMerchantService.onboard","ShopResourceService.create");
    static OpeningCoverageDiagnosticOwner.Target target(){return new OpeningCoverageDiagnosticOwner.Target(ID,3418,CYCLE_ROOT+"/mysql.sock",CYCLE_ROOT+"/mysql-data/","dining_saas_owned_wire_test","test@127.0.0.1");}
    static LocalHost host(){return new LocalHost(ID,"501",CYCLE_ROOT,"123",NOW-100000);}
    static RuntimeCapabilityCore core(){var versions=new LinkedHashMap<String,String>();for(String key:WRITERS)versions.put(key,key.equals("W2_MAINTENANCE")?"UNAVAILABLE":"source-capture-v1");return new RuntimeCapabilityCore("e".repeat(64),"source-capture-v1","opening-coverage-reader-v1",versions,ENTRIES);}
    static RuntimeCapabilityManifest manifest(){var c=core();return new RuntimeCapabilityManifest(JAR,c.protocolFingerprint(),c.sourceTailVersion(),c.coverageReaderVersion(),c.writerCapabilities(),c.entryGates());}
    static ResolvedConfig config(){return config(0);}
    static ResolvedConfig config(int bits){var flags=new LinkedHashMap<String,Boolean>();for(int i=0;i<FLAGS.size();i++)flags.put(FLAGS.get(i),(bits&(1<<i))!=0);return new ResolvedConfig(false,false,false,false,flags,"NEW_INTENTS");}
    static List<ArtifactRef> refs(){return List.of(new ArtifactRef("auth.json",AUTH,10,"AUTHORIZATION"),new ArtifactRef("creation.json",ORIGIN,11,"CREATION"),new ArtifactRef("custody.json","f".repeat(64),12,"CUSTODY"),new ArtifactRef("package.json","0".repeat(64),13,"PACKAGE"));}
    static OwnedLegacyRecord record(){return new OwnedLegacyRecord(1,CYCLE,ID,"D-SAAS-DEV-001","501",ID,target(),new Provenance("OWNED_CREATION",ORIGIN,List.of(ORIGIN),"OWNED_NEVER_REGISTERED_LOCAL"),List.of(new ExecutableBinding("JAR",MAIN,JAR)),refs(),"ELIGIBLE_LOCAL",NOW-1000);}
    static LocalLaunchPermit permit(){return new LocalLaunchPermit(1,CYCLE,ID,LAUNCH,"LOCAL_LEGACY_WRITE","LEGACY_UNREGISTERED",target(),host(),hash(encode(record())),AUTH,new ExecutableBinding("JAR",MAIN,JAR),hash(encode(manifest())),hash(encode(config())),ENTRIES,NOW,NOW+3_600_000,ISSUER);}
    static ObjectNode tree(Object value){return OpeningCoverageCodec.JSON.valueToTree(value);}
    static void rejected(Runnable body){assertEquals(3013,assertThrows(BizException.class,body::run).getCode());}

    @Test void canonicalValidWriteRecordAndExactCrossLinksAreAcceptedAsDataOnly(){
        var p=parse(encode(permit()),LocalLaunchPermit.class);var r=parse(encode(record()),OwnedLegacyRecord.class);
        assertEquals(permit(),p);ownership(p,r);bindings(p,manifest(),core(),config(),target(),host(),JAR,ISSUER,NOW+60000);
        assertThrows(UnsupportedOperationException.class,()->p.entryScope().add("Bad.enter"));
        assertThrows(UnsupportedOperationException.class,()->core().writerCapabilities().put("W1A","fake"));
    }
    @Test void canonicalSmallLongsAndZeroUidAreValidWithoutNumericCoercion(){
        var artifact=new ArtifactRef("empty.json",AUTH,0,"CUSTODY");assertEquals(artifact,parse(encode(artifact),ArtifactRef.class));
        var host=new LocalHost(ID,"0",CYCLE_ROOT,"1",0);assertEquals(host,parse(encode(host),LocalHost.class));
        assertEquals(config(),parse(encode(config()),ResolvedConfig.class));assertEquals(manifest(),parse(encode(manifest()),RuntimeCapabilityManifest.class));
        var n=tree(artifact);n.put("bytes","0");rejected(()->parse(encode(n),ArtifactRef.class));n.put("bytes",0.0);rejected(()->parse(encode(n),ArtifactRef.class));
    }
    @ParameterizedTest @ValueSource(strings={"unknown","missing","duplicate","reorder","whitespace","bom","trailing","numeric-string","null-boolean"})
    void wireIsExactAndCannotBeCoerced(String kind){
        String raw=encode(config());ObjectNode n=tree(config());
        raw=switch(kind){
            case "unknown"->encode(n.put("legacy",true));case "missing"->{n.remove("profileEnabled");yield encode(n);}
            case "duplicate"->raw.replace("\"profileEnabled\":false","\"profileEnabled\":false,\"profileEnabled\":false");
            case "reorder"->{var reversed=OpeningCoverageCodec.JSON.createObjectNode();reversed.put("operationMode","NEW_INTENTS");n.fields().forEachRemaining(e->{if(!e.getKey().equals("operationMode"))reversed.set(e.getKey(),e.getValue());});yield encode(reversed);}
            case "whitespace"->raw+"\n";case "bom"->"\ufeff"+raw;case "trailing"->raw+"{}";
            case "numeric-string"->encode(n.put("profileEnabled","false"));default->encode(n.putNull("profileEnabled"));
        };String changed=raw;assertEquals("COV_ENVIRONMENT_UNTRUSTED",assertThrows(BizException.class,()->parse(changed,ResolvedConfig.class)).getMessage());
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31})
    void legacyKeepsAllTwentyFourDocumentedCombinations(int bits){
        if(Set.of(8,10,12,14,24,26,28,30).contains(bits))assertEquals("COV_WRITER_PROTOCOL_UNAVAILABLE",assertThrows(BizException.class,()->validate(config(bits))).getMessage());
        else assertDoesNotThrow(()->validate(config(bits)));
    }
    @ParameterizedTest @ValueSource(strings={"port","uuid","database","socket","datadir","account"})
    void everyActualConnectionIdentityFieldMustMatch(String field){
        var n=tree(target());switch(field){case "port"->n.put("port",3306);case "uuid"->n.put("serverUuid",LAUNCH);case "database"->n.put("database","dining_saas_other");case "socket"->n.put("socket","/tmp/other.sock");case "datadir"->n.put("dataDirectory","/tmp/other/");default->n.put("account","other@127.0.0.1");}
        var altered=OpeningCoverageCodec.JSON.convertValue(n,OpeningCoverageDiagnosticOwner.Target.class);
        rejected(()->bindings(permit(),manifest(),core(),config(),altered,host(),JAR,ISSUER,NOW));
    }
    @ParameterizedTest @ValueSource(strings={"jar","issuer","manifest","core","config","entry","future","late-handshake","expired"})
    void startupBindingsRejectStaleOrInventedInputs(String kind){
        var n=tree(permit());var m=manifest();var c=core();var cfg=config();String jar=JAR,issuer=ISSUER;long now=NOW;
        switch(kind){
            case "jar"->jar="1".repeat(64);case "issuer"->issuer="2".repeat(64);case "manifest"->n.put("runtimeManifestHash","3".repeat(64));
            case "core"->c=new RuntimeCapabilityCore(c.protocolFingerprint(),"different-v1",c.coverageReaderVersion(),c.writerCapabilities(),c.entryGates());
            case "config"->cfg=config(1);case "entry"->n.putArray("entryScope").add("Unknown.write");case "future"->now=NOW-1;
            case "late-handshake"->now=NOW+60001;default->now=NOW+3_600_000;
        }
        var p=parse(encode(n),LocalLaunchPermit.class);var fc=c;var fcfg=cfg;String fj=jar,fi=issuer;long fn=now;
        rejected(()->bindings(p,m,fc,fcfg,target(),host(),fj,fi,fn));
    }
    @ParameterizedTest @ValueSource(strings={"too-long","negative","zero","governed","unknown-purpose","history-with-write-identity"})
    void permitCannotInventItsPurposeOrLifetime(String kind){
        var n=tree(permit());switch(kind){case "too-long"->n.put("expiresAt",NOW+3_600_001);case "negative"->n.put("issuedAt",-1);case "zero"->n.put("expiresAt",NOW);case "governed"->n.put("mode","GOVERNED");case "unknown-purpose"->n.put("purpose","ANYTHING");default->n.put("purpose","LOCAL_HISTORY_READ");}
        rejected(()->parse(encode(n),LocalLaunchPermit.class));
    }
    @ParameterizedTest @ValueSource(strings={"origin","chain-missing","chain-repeat","chain-order","authorization","state","target","uid","hash","bare-state"})
    void eligibleLabelWithoutCompleteAndBoundRecordIsNeverEnough(String kind){
        var n=tree(record());var p=permit();switch(kind){
            case "origin"->((ObjectNode)n.get("provenance")).put("originRecordHash","1".repeat(64));
            case "chain-missing"->((ObjectNode)n.get("provenance")).putArray("chain").add("1".repeat(64));
            case "chain-repeat"->((ObjectNode)n.get("provenance")).putArray("chain").add(ORIGIN).add(ORIGIN);
            case "chain-order"->((ObjectNode)n.get("provenance")).putArray("chain").add(AUTH).add(ORIGIN);
            case "authorization"->((ObjectNode)n.path("artifacts").get(0)).put("kind","CUSTODY");
            case "state"->n.put("state","SUSPENDED");case "target"->((ObjectNode)n.get("target")).put("database","other");case "uid"->n.put("ownerUid","0");
            case "hash"->n.put("decisionId","OTHER");default->{n.removeAll();n.put("state","ELIGIBLE_LOCAL");}
        }
        rejected(()->ownership(p,parse(encode(n),OwnedLegacyRecord.class)));
    }
    @ParameterizedTest @ValueSource(strings={"../outside","/absolute","a/../b","a//b","a/","./a","a\\b","","a\u0000b"})
    void artifactReferencesCannotEscapeOrBeNormalizedIntoDifferentPaths(String path){rejected(()->validate(new ArtifactRef(path,AUTH,1,"CUSTODY")));}
    @Test void historicalReadDoesNotAcquireOrRequireWriteOwnership(){
        var r=new HistoryReadRecord(1,CYCLE,ID,"D-SAAS-DEV-001","501",ID,target(),new ExecutableBinding("JAR",MAIN,JAR),List.of("ShopResourceService.create"),refs(),"ELIGIBLE_READONLY",NOW-1000);
        var p=new LocalLaunchPermit(1,CYCLE,ID,LAUNCH,"LOCAL_HISTORY_READ",null,target(),host(),null,hash(encode(r)),r.executable(),hash(encode(manifest())),hash(encode(config())),r.entryScope(),NOW,NOW+10000,ISSUER);
        historyAuthorization(p,r);bindings(p,manifest(),core(),config(),target(),host(),JAR,ISSUER,NOW);
        rejected(()->ownership(p,record()));rejected(()->historyAuthorization(permit(),r));
        var changed=tree(p);changed.putArray("entryScope").add("PlatformMerchantService.onboard");rejected(()->historyAuthorization(parse(encode(changed),LocalLaunchPermit.class),r));
    }
    @Test void historyScopeCannotContainACommandWithoutARequestIdEvenWhenManifestIncludesIt(){
        var r=new HistoryReadRecord(1,CYCLE,ID,"D-SAAS-DEV-001","501",ID,target(),new ExecutableBinding("JAR",MAIN,JAR),List.of("PlatformMerchantService.onboard"),refs(),"ELIGIBLE_READONLY",NOW-1000);
        var p=new LocalLaunchPermit(1,CYCLE,ID,LAUNCH,"LOCAL_HISTORY_READ",null,target(),host(),null,hash(encode(r)),r.executable(),hash(encode(manifest())),hash(encode(config())),r.entryScope(),NOW,NOW+10000,ISSUER);
        rejected(()->{historyAuthorization(p,r);bindings(p,manifest(),core(),config(),target(),host(),JAR,ISSUER,NOW);});
    }
    @Test void capabilitiesMustContainEveryFrozenWriterAndOrderedEntry(){
        var n=tree(core());((ObjectNode)n.get("writerCapabilities")).remove("W1C");rejected(()->parse(encode(n),RuntimeCapabilityCore.class));
        var m=tree(core());m.putArray("entryGates").add("ShopResourceService.create").add("PlatformMerchantService.onboard");rejected(()->parse(encode(m),RuntimeCapabilityCore.class));
        var x=tree(core());((ObjectNode)x.get("writerCapabilities")).put("W2_MAINTENANCE","source-capture-v1");rejected(()->parse(encode(x),RuntimeCapabilityCore.class));
    }
}
