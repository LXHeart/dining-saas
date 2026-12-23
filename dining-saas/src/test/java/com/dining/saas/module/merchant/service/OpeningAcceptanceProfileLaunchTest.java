package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** SYNTHETIC_TEST_ONLY acceptance launch materials built through the issuer's own factories. No session is issued. */
class OpeningAcceptanceProfileLaunchTest {
    @TempDir Path temporary;Path root;String uid;
    static final String LAUNCH="12345678-1234-1234-1234-123456789abc",WRITE_ID="12345678-1234-1234-1234-123456789abd",HISTORY_ID="12345678-1234-1234-1234-123456789abe";
    static final String ORIGIN=OpeningAcceptancePackageEvidenceTest.ORIGIN_WITNESS;

    static List<String> invocation(List<String> applicationArguments){
        var arguments=new ArrayList<String>();arguments.addAll(List.of("-XX:+DisableAttachMechanism","-jar","/approved/approved.jar"));arguments.addAll(applicationArguments);return arguments;
    }
    @Test void callbackFixturesAreFrozenInBothAcceptanceVariantsOnly(){
        var fixtures=OpeningLocalProfileIssuer.ACCEPTANCE_COMPONENT_ARGUMENTS;
        assertEquals(4,fixtures.size());
        for(boolean full:List.of(true,false)){
            var accepted=OpeningLocalProfileIssuer.applicationArguments(true,full);
            assertTrue(accepted.containsAll(fixtures));
            for(String fixture:fixtures){
                var missing=new ArrayList<>(accepted);missing.remove(fixture);
                assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(invocation(missing)));
                var changed=new ArrayList<>(accepted);changed.set(changed.indexOf(fixture),fixture+"-changed");
                assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(invocation(changed)));
            }
        }
        var profile=OpeningLocalProfileIssuer.applicationArguments();
        assertTrue(profile.stream().noneMatch(arg->arg.startsWith("--dining.wx.component-")));
        var injected=new ArrayList<>(profile);injected.addAll(fixtures);
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(invocation(injected)));
    }
    @Test void issuerInvocationsHaveThreeDistinctFrozenSetsAndNoFourthForm(){
        var profile=OpeningLocalProfileIssuer.applicationArguments();var full=OpeningLocalProfileIssuer.applicationArguments(true,true);var legacy=OpeningLocalProfileIssuer.applicationArguments(true,false);
        assertNotEquals(profile,full);assertNotEquals(profile,legacy);assertNotEquals(full,legacy);
        OpeningLocalProfileIssuer.applicationInvocation(invocation(profile));
        OpeningLocalProfileIssuer.applicationInvocation(invocation(full));
        OpeningLocalProfileIssuer.applicationInvocation(invocation(legacy));
        for(var arguments:List.of(profile,full,legacy))
            assertDoesNotThrow(()->OpeningLocalRuntimeArtifact.invocation(invocation(arguments),Map.of(),Path.of("/approved/approved.jar")));
        assertTrue(profile.contains("--dining.snowflake.worker-id=27"));assertTrue(full.contains("--dining.snowflake.worker-id=29"));assertTrue(legacy.contains("--dining.snowflake.worker-id=29"));
        assertTrue(profile.stream().anyMatch(a->a.contains(DATABASE)));assertTrue(full.stream().anyMatch(a->a.contains(ACCEPTANCE_DATABASE)));assertTrue(legacy.stream().anyMatch(a->a.contains(ACCEPTANCE_DATABASE)));
        assertTrue(full.contains("--dining.opening.check-material-enabled=true")&&full.contains("--dining.opening.writer-w1a-enabled=true")&&full.contains("--dining.opening.writer-w1c-enabled=true")&&full.contains("--dining.opening.writer-w2-enabled=true"));
        assertTrue(legacy.contains("--dining.opening.check-material-enabled=false")&&legacy.contains("--dining.opening.writer-w1a-enabled=false"));
        assertTrue(profile.contains("--dining.opening.check-material-enabled=false"));
        for(String flag:List.of("--dining.opening.coverage-schema-enabled=false","--dining.opening.rehearsal-schema-enabled=false","--dining.opening.rehearsal-write-enabled=false")){
            assertTrue(profile.contains(flag)&&full.contains(flag)&&legacy.contains(flag),flag);}
        assertTrue(profile.contains("--spring.datasource.username="+OpeningProfileCustodyEvidence.ACCOUNT));
        assertTrue(full.contains("--spring.datasource.username="+ACCEPTANCE_USER));
        var broken=new ArrayList<>(full);broken.set(9,"--spring.datasource.username=opening_other");
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(invocation(broken)));
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(new ArrayList<>(List.of("-XX:+DisableAttachMechanism","-jar","/approved/approved.jar","--server.port=19608"))));
    }

    VerifiedProfilePackage acceptancePackage(boolean full)throws Exception{
        var fixture=new OpeningAcceptancePackageEvidenceTest();fixture.temporary=temporary;fixture.buildFixture(full);
        return fixture.readAcceptanceFixture();
    }
    VerifiedProfilePackage profilePackage()throws Exception{
        return profileFixture().readFixture();
    }
    OpeningProfilePackageEvidenceTest profileFixture()throws Exception{
        cleanRoot();
        var fixture=new OpeningProfilePackageEvidenceTest();fixture.temporary=temporary;fixture.fixture();
        return fixture;
    }
    private void cleanRoot()throws Exception{
        root=temporary.toRealPath();
        try(var walk=Files.walk(root)){var stale=walk.filter(p->!p.equals(root)).sorted((a,b)->{int c=Integer.compare(b.getNameCount(),a.getNameCount());return c!=0?c:b.compareTo(a);}).toList();for(var p:stale)Files.deleteIfExists(p);}
    }

    /** Synthetic control root holding one acceptance launch; mirrors the real issuer durable layout. */
    final class Bundle {
        final String uid,jarHash;final VerifiedProfilePackage approved;final boolean full;
        final ResolvedConfig config;final OpeningLocalLaunchInput input;
        final OwnedLegacyRecord owned;final HistoryReadRecord historical;final OpeningCreationSchemaBinding.Binding creation;
        final OpeningLocalLaunchInput.Issued issuance;
        Bundle(VerifiedProfilePackage approvedPackage,boolean fullVariant)throws Exception{
            approved=approvedPackage;full=fullVariant;root=temporary.toRealPath();this.uid=String.valueOf(Files.getAttribute(root,"unix:uid"));
            for(String path:List.of("","packages","records","origins","origins/"+ACCEPTANCE_DATABASE,"creation","creation/"+LAUNCH,
                    "launches","launches/"+LAUNCH,"authorizations","authorizations/"+LAUNCH,"proof")){
                Files.createDirectories(root.resolve(path));Files.setPosixFilePermissions(root.resolve(path),java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));}
            write("origins/"+ACCEPTANCE_DATABASE+"/manifest.json",ORIGIN);
            var originRead=OpeningLocalBootstrapFiles.read(root,new ArtifactRef("origins/"+ACCEPTANCE_DATABASE+"/manifest.json",hash(ORIGIN),ORIGIN.getBytes(StandardCharsets.UTF_8).length,"CREATION"),uid);
            jarHash=approvedPackage.body.jarHash();config=approvedPackage.config;
            var a=approvedPackage.approval;
            var writeAuth=new Authorization(1,"PROFILE_LOCAL_AUTH_V1",ACCEPTANCE_CYCLE,ACCEPTANCE_DECISION,a.decisionEvidence().sha256(),a.originManifestHash(),a.target(),a.ownerUid(),
                    a.localHost().hostRecordId(),a.packageEvidence().sha256(),WRITE_PURPOSE,LAUNCH,ACCEPTANCE_WRITE,ACCEPTANCE_OPERATION,1,NOW-1000,NOW+600000);
            var historyAuth=new Authorization(1,"PROFILE_LOCAL_AUTH_V1",ACCEPTANCE_CYCLE,ACCEPTANCE_DECISION,a.decisionEvidence().sha256(),a.originManifestHash(),a.target(),a.ownerUid(),
                    a.localHost().hostRecordId(),a.packageEvidence().sha256(),HISTORY_PURPOSE,LAUNCH,ACCEPTANCE_HISTORY,ACCEPTANCE_OPERATION,1,NOW-1000,NOW+600000);
            String writeRaw=encode(writeAuth),historyRaw=encode(historyAuth);
            write(path(LAUNCH,WRITE_PURPOSE),writeRaw);write(path(LAUNCH,HISTORY_PURPOSE),historyRaw);
            var writeRef=new ArtifactRef(path(LAUNCH,WRITE_PURPOSE),hash(writeRaw),writeRaw.getBytes(StandardCharsets.UTF_8).length,"AUTHORIZATION");
            var historyRef=new ArtifactRef(path(LAUNCH,HISTORY_PURPOSE),hash(historyRaw),historyRaw.getBytes(StandardCharsets.UTF_8).length,"AUTHORIZATION");
            var materials=OpeningLocalProfileIssuer.acceptanceMaterials(full,approvedPackage,LAUNCH,WRITE_ID,HISTORY_ID,NOW-1000,NOW+600000,writeRef,historyRef,originRead);
            owned=materials.writeRecord();historical=materials.historyRecord();creation=materials.creation();
            if(full)write(materials.creationReference().relativePath(),encode(creation));
            write("records/"+WRITE_ID+".json",encode(owned));write("records/"+HISTORY_ID+".json",encode(historical));
            write("launches/"+LAUNCH+"/runtime-manifest.json",encode(approvedPackage.manifest));write("launches/"+LAUNCH+"/resolved-config.json",encode(config));
            write("launches/"+LAUNCH+"/write-permit.json",encode(materials.writePermit()));write("launches/"+LAUNCH+"/history-permit.json",encode(materials.historyPermit()));
            issuance=new OpeningLocalLaunchInput.Issued(1,LAUNCH,"ISSUED","101",NOW-1000,hash(encode(materials.writePermit())),hash(encode(materials.historyPermit())),NOW);
            write("launches/"+LAUNCH+"/issuance.json",encode(issuance));
            input=new OpeningLocalLaunchInput(1,CYCLE,LAUNCH,root.toString(),"packages/"+jarHash+".jar",WRITE_ID,HISTORY_ID,
                    hash(encode(materials.writePermit())),hash(encode(materials.historyPermit())),hash(encode(approvedPackage.manifest)),hash(encode(issuance)));
        }
        /** The package fixture and this bundle share one synthetic root, so approval-carried refs resolve in place. */
        void write(String path,String raw)throws Exception{
            var target=root.resolve(path);Files.createDirectories(target.getParent());Files.writeString(target,raw);
            Files.setPosixFilePermissions(target,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));}
        OpeningLocalLaunchBundle read(){return OpeningLocalLaunchBundle.read(encode(input),hash(encode(input)),LAUNCH,uid,config,false,false,NOW);}
    }

    @Test void fullAcceptanceBundleLoadsAttachedCreationAndBindsAllPermits()throws Exception{
        var bundle=new Bundle(acceptancePackage(true),true);var loaded=bundle.read();
        assertNotNull(loaded.creation);assertEquals(bundle.owned,loaded.writeRecord);assertEquals(bundle.historical,loaded.historyRecord);
        assertTrue(OpeningCreationSchemaBinding.canCreate(loaded.creation));
        assertEquals(OpeningCreationSchemaBinding.DESCRIPTORS.size(),loaded.creation.groups().size());
        assertTrue(loaded.unchanged(bundle.uid));
        assertEquals(ACCEPTANCE_WRITE,loaded.writePermit.entryScope());assertEquals(ACCEPTANCE_HISTORY,loaded.historyPermit.entryScope());
        // every LIVE_QUERY group binds the creation origin hash chain; the rehearsal group is frozen empty.
        var originHash=hash(ORIGIN);
        for(var group:loaded.creation.groups()){
            if(group.groupId().equals("V422_HISTORY")){assertEquals("FROZEN_EMPTY",group.mode());assertEquals(List.of(originHash),group.evidenceHashes());
                group.rowCounts().values().forEach(count->assertEquals(0L,count));}
            else {assertEquals("LIVE_QUERY",group.mode());assertEquals(List.of(originHash),group.evidenceHashes());}
        }
        // ACC-FULL loader rule: the attachment must be present; PROFILE rule with an attachment must reject.
        assertDoesNotThrow(()->OpeningLocalProfileLoader.checkCreationAttachment(bundle.approved,bundle.config,loaded));
        var profileApproved=profilePackage();
        assertThrows(BizException.class,()->OpeningLocalProfileLoader.checkCreationAttachment(profileApproved,bundle.config,loaded));
    }
    @Test void legacyAcceptanceBundleStaysGreenWithoutAttachmentAndRejectsMisattachedCreation()throws Exception{
        var bundle=new Bundle(acceptancePackage(false),false);var loaded=bundle.read();
        assertNull(loaded.creation);assertNull(bundle.creation);assertTrue(loaded.unchanged(bundle.uid));
        assertDoesNotThrow(()->OpeningLocalProfileLoader.checkCreationAttachment(bundle.approved,bundle.config,loaded));
        // Misattached creation on a legacy flag set is rejected by the loader attachment rule.
        var fullBundle=new Bundle(acceptancePackage(true),true);var fullLoaded=fullBundle.read();
        var legacyConfig=OpeningAcceptanceBootstrapProtocolTest.config(false);
        assertThrows(BizException.class,()->OpeningLocalProfileLoader.checkCreationAttachment(fullBundle.approved,legacyConfig,fullLoaded));
        // PROFILE-approved packages keep requiring absence even against a legacy acceptance configuration.
        var profileApproved=profilePackage();
        assertThrows(BizException.class,()->OpeningLocalProfileLoader.checkCreationAttachment(profileApproved,legacyConfig,fullLoaded));
    }
    @Test void expiredAcceptanceLaunchCannotLoadAndWrongActualTargetIsRejected()throws Exception{
        var bundle=new Bundle(acceptancePackage(true),true);
        long late=NOW+700000;
        assertThrows(BizException.class,()->OpeningLocalLaunchBundle.read(encode(bundle.input),hash(encode(bundle.input)),LAUNCH,bundle.uid,bundle.config,false,false,late));
        var actual=bundle.approved.approval.target();
        var altered=new OpeningCoverageDiagnosticOwner.Target(actual.serverUuid(),3307,actual.socket(),actual.dataDirectory(),DATABASE,actual.account());
        var permit=parse(encode(bundle.read().writePermit),LocalLaunchPermit.class);
        rejected(()->bindings(permit,bundle.approved.manifest,bundle.approved.jar.core(),bundle.config,altered,bundle.approved.approval.localHost(),bundle.jarHash,bundle.approved.approval.launcherHash(),NOW+60000));
    }
    @Test void authorizationBodiesFollowTheAcceptanceOperationAndFrozenScopes()throws Exception{
        var fixture=new OpeningAcceptancePackageEvidenceTest();fixture.temporary=temporary;fixture.buildFixture(true);var approved=fixture.readAcceptanceFixture();
        var a=approved.approval;
        var body=new Authorization(1,"PROFILE_LOCAL_AUTH_V1",ACCEPTANCE_CYCLE,ACCEPTANCE_DECISION,
                a.decisionEvidence().sha256(),a.originManifestHash(),a.target(),a.ownerUid(),a.localHost().hostRecordId(),a.packageEvidence().sha256(),
                WRITE_PURPOSE,LAUNCH,ACCEPTANCE_WRITE,ACCEPTANCE_OPERATION,1,3500,60000);
        var historyBody=new Authorization(1,"PROFILE_LOCAL_AUTH_V1",ACCEPTANCE_CYCLE,ACCEPTANCE_DECISION,
                a.decisionEvidence().sha256(),a.originManifestHash(),a.target(),a.ownerUid(),a.localHost().hostRecordId(),a.packageEvidence().sha256(),
                HISTORY_PURPOSE,LAUNCH,ACCEPTANCE_HISTORY,ACCEPTANCE_OPERATION,1,3500,60000);
        var writeRef=fixture.put(path(LAUNCH,WRITE_PURPOSE),encode(body),"AUTHORIZATION");
        var historyRef=fixture.put(path(LAUNCH,HISTORY_PURPOSE),encode(historyBody),"AUTHORIZATION");
        var write=read(approved,writeRef,WRITE_PURPOSE,LAUNCH,4000);var history=read(approved,historyRef,HISTORY_PURPOSE,LAUNCH,4000);
        write.match(permit(approved,write));history.match(permit(approved,history));
        var beyond=new ArrayList<>(ACCEPTANCE_WRITE);beyond.add("SomeOtherService.write");Collections.sort(beyond);
        for(var fault:List.of("scope-profile","scope-beyond","operation-profile","cycle-profile","expired","operation-acceptance-on-profile-approval")){
            var node=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(body);
            switch(fault){case "scope-profile"->node.set("entryScope",JSON.valueToTree(WRITE));case "scope-beyond"->node.set("entryScope",JSON.valueToTree(beyond));
                case "operation-profile"->node.put("operation","PROFILE_SAVE");case "cycle-profile"->node.put("cycleId",CYCLE);
                case "expired"->node.put("expiresAt",3500);default->{node.put("operation",ACCEPTANCE_OPERATION);}}
            var changed=JSON.treeToValue(node,Authorization.class);
            var badRef=fixture.put(path(LAUNCH,WRITE_PURPOSE),encode(changed),"AUTHORIZATION");
            if(fault.equals("operation-acceptance-on-profile-approval")){
                var profileFixture=profileFixture();var profileApproved=profileFixture.readFixture();
                var profileRef=profileFixture.put(path(LAUNCH,WRITE_PURPOSE),encode(changed),"AUTHORIZATION");
                assertThrows(BizException.class,()->read(profileApproved,profileRef,WRITE_PURPOSE,LAUNCH,4000),fault);
            }else assertThrows(BizException.class,()->read(approved,badRef,WRITE_PURPOSE,LAUNCH,4000),fault);
        }
    }
    static LocalLaunchPermit permit(VerifiedProfilePackage approved,VerifiedProfileAuthorization auth){
        var b=auth.body;boolean write=b.purpose().equals(WRITE_PURPOSE);
        return new LocalLaunchPermit(1,ACCEPTANCE_CYCLE,"12345678-1234-1234-1234-123456789abf",LAUNCH,b.purpose(),write?"LEGACY_UNREGISTERED":null,
                b.target(),approved.approval.localHost(),write?"a".repeat(64):null,write?auth.reference.sha256():"b".repeat(64),
                new ExecutableBinding("JAR",MAIN,approved.body.jarHash()),approved.body.runtimeManifestHash(),approved.approval.resolvedConfig().sha256(),
                b.entryScope(),b.issuedAt(),b.expiresAt(),approved.approval.launcherHash());
    }

    @Test void heartbeatRevocationDeniesAcceptanceWritesAtTheGateBeforeAnySql()throws Exception{
        var bundle=new Bundle(acceptancePackage(true),true);var loaded=bundle.read();
        // Session built with this launch's own permits; monotonic clock discipline follows OpeningLocalLaunchSessionTest.
        var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);
        ctor.setAccessible(true);
        var session=(OpeningLocalLaunchSession)ctor.newInstance("201",NOW-100,"101",NOW-1000,loaded.writePermit,loaded.historyPermit,NOW,System.nanoTime());
        var consumed=new OpeningLocalLaunchSession.Consumption(1,LAUNCH,"CONSUMED","201",NOW-100,"101",NOW-1000,hash(encode(loaded.writePermit)),hash(encode(loaded.historyPermit)),NOW);
        String consumedHash=hash(encode(consumed));
        // Real monotonic clock for consumption and heartbeats (OpeningProfileSyntheticLaunch discipline).
        OpeningLocalLaunchSessionTest.invoke(session,"consumedAt",new Class<?>[]{OpeningLocalLaunchSession.Consumption.class,String.class,OpeningLocalLaunchSession.Heartbeat.class,long.class},
                consumed,consumedHash,new OpeningLocalLaunchSession.Heartbeat(1,LAUNCH,"201",NOW-100,consumedHash,"1",true,true),System.nanoTime());
        var gate=new OpeningCoverageEntryGate();
        var field=OpeningCoverageEntryGate.class.getDeclaredField("session");field.setAccessible(true);field.set(gate,session);
        try{
            gate.requireDeployment("OpeningProfileService.save");
            gate.requireNewIntent("DishService.changePrice");gate.requireNewIntent("TableService.resetQrCode");gate.requireNewIntent("PlatformMerchantService.onboard");
            session.heartbeat(new OpeningLocalLaunchSession.Heartbeat(1,LAUNCH,"201",NOW-100,consumedHash,"2",false,true));
            assertThrows(BizException.class,()->gate.requireNewIntent("DishService.changePrice"));
            assertThrows(BizException.class,()->gate.requireNewIntent("AdminRoleService.create"));
            gate.requireDeployment("OpeningProfileService.save");
            gate.requireHistoryRead("ShopCalendarService.save");
            rejected(()->gate.requireNewIntent("KitchenService.setSoldOut"));
        }finally{if(field.get(gate)==session)field.set(gate,null);session.disconnected();}
    }
}
