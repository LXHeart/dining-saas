package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.PROFILE_VERSION;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.TAIL_VERSION;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** SYNTHETIC_TEST_ONLY wire fixtures for the env-trust-20261119 acceptance variant. No lease, issuer or database. */
class OpeningAcceptanceBootstrapProtocolTest {
    static final String ACCOUNT="opening_acceptance901@127.0.0.1";
    static OpeningCoverageDiagnosticOwner.Target target(){
        return new OpeningCoverageDiagnosticOwner.Target(ID,3418,ACCEPTANCE_ROOT+"/mysql.sock",ACCEPTANCE_ROOT+"/mysql-data",ACCEPTANCE_DATABASE,ACCOUNT);
    }
    static LocalHost host(){return new LocalHost(ID,"501",ACCEPTANCE_ROOT,"123",NOW-100000);}
    /** The fingerprint equals the shipped resource so the test core pins the real frozen bytes. */
    static final String SHIPPED_FINGERPRINT="8e634fe147cf9c087aca86df958fe314ab33c997b00a2efffaf86c86ed9a22cb";
    static RuntimeCapabilityCore core(){
        var versions=new LinkedHashMap<String,String>();
        for(String key:WRITERS)versions.put(key,key.equals("PROFILE")?PROFILE_VERSION:key.equals("W2_MAINTENANCE")?"UNAVAILABLE":"ACCEPTANCE_V1");
        return new RuntimeCapabilityCore(SHIPPED_FINGERPRINT,TAIL_VERSION,"opening-coverage-reader-v1",versions,ACCEPTANCE_ENTRY_GATES);
    }
    static RuntimeCapabilityManifest manifest(){var c=core();return new RuntimeCapabilityManifest(JAR,c.protocolFingerprint(),c.sourceTailVersion(),c.coverageReaderVersion(),c.writerCapabilities(),c.entryGates());}
    static ResolvedConfig config(boolean full){
        var flags=new LinkedHashMap<String,Boolean>();for(String flag:FLAGS)flags.put(flag,full);
        return new ResolvedConfig(false,false,true,full,flags,"NEW_INTENTS");
    }
    static OwnedLegacyRecord record(){
        return new OwnedLegacyRecord(1,ACCEPTANCE_CYCLE,ID,"D-ENV-ACC-01","501",ID,target(),
                new Provenance("OWNED_CREATION",ORIGIN,List.of(ORIGIN),"OWNED_NEVER_REGISTERED_LOCAL"),
                List.of(new ExecutableBinding("JAR",MAIN,JAR)),refs(),"ELIGIBLE_LOCAL",NOW-1000);
    }
    static HistoryReadRecord historyRecord(){
        return new HistoryReadRecord(1,ACCEPTANCE_CYCLE,ID,"D-ENV-ACC-01","501",ID,target(),
                new ExecutableBinding("JAR",MAIN,JAR),ACCEPTANCE_HISTORY,refs(),"ELIGIBLE_READONLY",NOW-1000);
    }
    static LocalLaunchPermit permit(){return permit(ACCEPTANCE_WRITE);}
    static LocalLaunchPermit permit(List<String> scope){
        return new LocalLaunchPermit(1,ACCEPTANCE_CYCLE,ID,LAUNCH,"LOCAL_LEGACY_WRITE","LEGACY_UNREGISTERED",target(),host(),
                hash(encode(record())),AUTH,new ExecutableBinding("JAR",MAIN,JAR),hash(encode(manifest())),hash(encode(config(true))),scope,NOW,NOW+3_600_000,ISSUER);
    }
    static LocalLaunchPermit historyPermit(){
        return new LocalLaunchPermit(1,ACCEPTANCE_CYCLE,ID,LAUNCH,"LOCAL_HISTORY_READ",null,target(),host(),null,hash(encode(historyRecord())),
                new ExecutableBinding("JAR",MAIN,JAR),hash(encode(manifest())),hash(encode(config(true))),ACCEPTANCE_HISTORY,NOW,NOW+3_600_000,ISSUER);
    }
    @Test void frozenAcceptanceListsMatchTheArchitectureTablesExactly(){
        assertEquals(45,ACCEPTANCE_WRITE.size());assertEquals(23,ACCEPTANCE_HISTORY.size());assertEquals(59,ACCEPTANCE_ENTRY_GATES.size());
        assertEquals(ACCEPTANCE_WRITE,ACCEPTANCE_WRITE.stream().sorted().toList());
        assertEquals(ACCEPTANCE_HISTORY,ACCEPTANCE_HISTORY.stream().sorted().toList());
        assertEquals(ACCEPTANCE_ENTRY_GATES,ACCEPTANCE_ENTRY_GATES.stream().sorted().toList());
        assertEquals(ACCEPTANCE_HISTORY,new ArrayList<>(HISTORY_ENTRIES).stream().sorted().toList());
        var union=new TreeSet<String>();union.addAll(ACCEPTANCE_WRITE);union.addAll(ACCEPTANCE_HISTORY);
        assertEquals(ACCEPTANCE_ENTRY_GATES,new ArrayList<>(union));
        assertEquals(59,ACCEPTANCE_ENTRIES.size());
        assertEquals(Set.of("ENV-ACC-20261119-01"),Set.of(ACCEPTANCE_CYCLE));
        assertEquals("/Users/LXH/.codex/y2-acceptance-lane",ACCEPTANCE_ROOT);
        assertEquals("dining_saas_acceptance901",ACCEPTANCE_DATABASE);
    }
    @Test void acceptanceWireRoundTripsAreByteExactAndVariantMarkedByCycle(){
        assertEquals(target(),parse(encode(target()),OpeningCoverageDiagnosticOwner.Target.class));
        assertEquals(host(),parse(encode(host()),LocalHost.class));
        assertEquals(config(true),parse(encode(config(true)),ResolvedConfig.class));
        assertEquals(config(false),parse(encode(config(false)),ResolvedConfig.class));
        assertEquals(permit(),parse(encode(permit()),LocalLaunchPermit.class));
        assertEquals(historyPermit(),parse(encode(historyPermit()),LocalLaunchPermit.class));
        assertEquals(record(),parse(encode(record()),OwnedLegacyRecord.class));
        assertEquals(historyRecord(),parse(encode(historyRecord()),HistoryReadRecord.class));
        validate(config(true));validate(config(false));validate(permit());validate(historyPermit());
        ownership(permit(),record());historyAuthorization(historyPermit(),historyRecord());
        bindings(permit(),manifest(),core(),config(true),target(),host(),JAR,ISSUER,NOW+60000);
        bindings(historyPermit(),manifest(),core(),config(true),target(),host(),JAR,ISSUER,NOW+60000);
        assertThrows(UnsupportedOperationException.class,()->permit().entryScope().add("Bad.enter"));
    }
    @Test void profilePathKeepsItsOwnCycleAndNeverMixesWithAcceptance()throws Exception{
        // PROFILE fixtures from the shared wire test stay valid and cycle-disjoint from acceptance fixtures.
        var profilePermit=OpeningLocalBootstrapProtocolTest.permit();
        validate(profilePermit);assertEquals(CYCLE,profilePermit.cycleId());
        var mixed=tree(profilePermit);mixed.put("cycleId",ACCEPTANCE_CYCLE);mixed.set("entryScope",JSON.valueToTree(ACCEPTANCE_WRITE));
        rejected(()->ownership(parse(encode(mixed),LocalLaunchPermit.class),record()));
        // An acceptance write permit can never bind a manifest that does not carry the frozen acceptance gate set.
        var profileGates=tree(manifest());profileGates.set("entryGates",JSON.valueToTree(ENTRIES));
        var profileManifest=JSON.treeToValue(profileGates,RuntimeCapabilityManifest.class);
        rejected(()->bindings(permit(),profileManifest,core(),config(true),target(),host(),JAR,ISSUER,NOW));
    }
    @Test void acceptanceEntryScopeBeyondTheFrozenUnionIsRejected()throws Exception{
        var beyond=new ArrayList<>(ACCEPTANCE_WRITE);beyond.add("SomeOtherService.write");
        Collections.sort(beyond);rejected(()->parse(encode(permit(beyond)),LocalLaunchPermit.class));
        var unknown=tree(permit());((ObjectNode)unknown).putArray("entryScope").add("Unknown.writer");
        rejected(()->parse(encode(unknown),LocalLaunchPermit.class));
        // A write-side command without a request key is in the write union but never in the history scope.
        var history=((ObjectNode)tree(historyPermit())).putArray("entryScope").add("TableService.resetQrCode");
        rejected(()->parse(encode(history),LocalLaunchPermit.class));
        var gates=tree(manifest());gates.set("entryGates",JSON.valueToTree(new ArrayList<>(HISTORY_ENTRIES).stream().sorted().toList()));
        var narrowedManifest=JSON.treeToValue(gates,RuntimeCapabilityManifest.class);
        rejected(()->bindings(permit(),narrowedManifest,core(),config(true),target(),host(),JAR,ISSUER,NOW));
    }
    @Test void coverageOrRehearsalStyleConfigurationHardStopsBeforeAnyVariant(){// F9 regression with acceptance materials
        var schema=new ResolvedConfig(true,false,true,true,config(true).writerFlags(),"NEW_INTENTS");
        assertEquals("COV_WRITER_PROTOCOL_UNAVAILABLE",assertThrows(BizException.class,()->validate(schema)).getMessage());
        var control=new ResolvedConfig(false,true,true,true,config(true).writerFlags(),"NEW_INTENTS");
        assertEquals("COV_WRITER_PROTOCOL_UNAVAILABLE",assertThrows(BizException.class,()->validate(control)).getMessage());
        var flags=new LinkedHashMap<>(config(true).writerFlags());flags.put("W2",true);flags.put("W1A",false);
        assertEquals("COV_WRITER_PROTOCOL_UNAVAILABLE",assertThrows(BizException.class,()->validate(new ResolvedConfig(false,false,true,true,flags,"NEW_INTENTS"))).getMessage());
    }
    @ParameterizedTest @ValueSource(strings={"port","database","socket","datadir","account"})
    void acceptanceTargetIdentityIsFrozenOnEveryField(String field){
        var n=tree(target());switch(field){case "port"->n.put("port",3306);case "database"->n.put("database","dining_saas_other");
            case "socket"->n.put("socket",CYCLE_ROOT+"/mysql.sock");case "datadir"->n.put("dataDirectory",CYCLE_ROOT+"/mysql-data");
            default->n.put("account","opening_profile005@127.0.0.1");}
        var altered=JSON.convertValue(n,OpeningCoverageDiagnosticOwner.Target.class);
        if(field.equals("port"))rejected(()->validate(altered));
        rejected(()->bindings(permit(),manifest(),core(),config(true),altered,host(),JAR,ISSUER,NOW));
    }
    @ParameterizedTest @ValueSource(strings={"legacy-window","governed","expired","over-window"})
    void acceptancePermitsKeepEveryProfileLifetimeRule(String kind){
        var n=tree(permit());long now=NOW;
        switch(kind){case "legacy-window"->n.put("expiresAt",NOW+3_600_001);
            case "governed"->n.put("mode","GOVERNED");case "expired"->now=NOW+3_600_000;default->now=NOW+60001;}
        long at=now;
        rejected(()->bindings(parse(encode(n),LocalLaunchPermit.class),manifest(),core(),config(true),target(),host(),JAR,ISSUER,at));
    }
}
