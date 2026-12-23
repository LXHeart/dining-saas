package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;

/** SYNTHETIC_TEST_ONLY acceptance approval/package fixture: non-executable JAR, no runtime authority. */
class OpeningAcceptancePackageEvidenceTest {
    /** Canonical synthetic origin witness; the origin manifest artifact hash must equal this content hash. */
    static final String ORIGIN_WITNESS="{\"SYNTHETIC_TEST_ONLY\":\"acceptance-origin\"}";
    @TempDir Path temporary;Path root;String uid;boolean full=true;
    Approval approval;PackageBody body;RuntimeCapabilityManifest manifest;ResolvedConfig config;RuntimeCapabilityCore core;
    Build build;Verification verification;Map<String,String> inputs;
    ArtifactRef put(String name,String text,String kind)throws Exception{
        var path=root.resolve(name);Files.createDirectories(path.getParent());
        for(var parent=path.getParent();parent.startsWith(root);parent=parent.getParent())Files.setPosixFilePermissions(parent,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Files.writeString(path,text);Files.setPosixFilePermissions(path,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        return new ArtifactRef(name,hash(text),text.getBytes(StandardCharsets.UTF_8).length,kind);
    }
    @BeforeEach void fixture()throws Exception{buildFixture(true);}
    void buildFixture(boolean fullVariant)throws Exception{
        full=fullVariant;root=temporary.toRealPath();
        try(var walk=Files.walk(root)){var stale=walk.filter(p->!p.equals(root)).sorted((a,b)->{int c=Integer.compare(b.getNameCount(),a.getNameCount());return c!=0?c:b.compareTo(a);}).toList();for(var p:stale)Files.deleteIfExists(p);}
        uid=String.valueOf(Files.getAttribute(root,"unix:uid"));
        core=OpeningAcceptanceBootstrapProtocolTest.core();
        var mf=new Manifest();mf.getMainAttributes().putValue("Manifest-Version","1.0");mf.getMainAttributes().putValue("Main-Class","org.springframework.boot.loader.launch.JarLauncher");mf.getMainAttributes().putValue("Start-Class",MAIN);
        var classes=new TreeMap<String,byte[]>();
        for(String name:List.of(MAIN,ISSUER,OpeningProfilePackageEvidence.class.getName(),"com.dining.saas.module.merchant.service.OpeningProfileService")){
            var writer=new org.springframework.asm.ClassWriter(0);writer.visit(org.springframework.asm.Opcodes.V17,org.springframework.asm.Opcodes.ACC_PUBLIC,name.replace('.','/'),null,"java/lang/Object",null);
            writer.visitSource(name.substring(name.lastIndexOf('.')+1)+".java",null);writer.visitEnd();classes.put(name,writer.toByteArray());
        }
        var entityHashes=new TreeMap<String,String>();entityHashes.put(ISSUER,OpeningLocalBootstrapFiles.digest(classes.get(ISSUER)));entityHashes.put(OpeningProfilePackageEvidence.class.getName(),OpeningLocalBootstrapFiles.digest(classes.get(OpeningProfilePackageEvidence.class.getName())));
        Path candidate=root.resolve("synthetic-acceptance.jar");
        try(var jar=new JarOutputStream(Files.newOutputStream(candidate),mf)){
            for(var entry:classes.entrySet()){jar.putNextEntry(new JarEntry("BOOT-INF/classes/"+entry.getKey().replace('.','/')+".class"));jar.write(entry.getValue());jar.closeEntry();}
            jar.putNextEntry(new JarEntry("BOOT-INF/classes/opening-runtime-capabilities.json"));jar.write(encode(core).getBytes(StandardCharsets.UTF_8));jar.closeEntry();
        }
        String jarHash=OpeningLocalBootstrapFiles.digest(candidate);Files.createDirectory(root.resolve("packages"));Files.setPosixFilePermissions(root.resolve("packages"),java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));Files.move(candidate,root.resolve("packages/"+jarHash+".jar"));
        manifest=new RuntimeCapabilityManifest(jarHash,core.protocolFingerprint(),core.sourceTailVersion(),core.coverageReaderVersion(),core.writerCapabilities(),core.entryGates());
        config=OpeningAcceptanceBootstrapProtocolTest.config(full);
        inputs=new TreeMap<>();inputs.put("dining-saas/pom.xml","a".repeat(64));for(String name:classes.keySet())inputs.put("dining-saas/src/main/java/"+name.replace('.','/')+".java","b".repeat(64));inputs.put("dining-saas/src/main/resources/opening-runtime-capabilities.json",hash(encode(core)));
        var sourceRef=put("proof/build-inputs.json",encode(inputs),"PACKAGE");
        build=new Build(1,"PROFILE_BUILD_V1",ACCEPTANCE_CYCLE,jarHash,sourceRef,List.of("mvn","-f","dining-saas/pom.xml","-DskipTests","package"),put("proof/build.log","[INFO] BUILD SUCCESS\n","PACKAGE"),100,1000,0);
        var testInputs=new TreeMap<>(inputs);for(String name:ACCEPTANCE_REQUIRED)testInputs.put("dining-saas/src/test/java/"+name.replace('.','/')+".java","e".repeat(64));
        for(String path:FIXTURE_INPUTS)testInputs.put(path,"e".repeat(64));testInputs.put("dining-saas/scripts/opening-local-launcher.py",OpeningLocalLauncherIdentity.ISSUER_HASH);testInputs.put("dining-saas/scripts/opening-profile-coordinator.py","d".repeat(64));
        var testRef=put("proof/test-inputs.json",encode(testInputs),"PACKAGE");
        var declared=new ArrayList<Suite>();var xml=new ArrayList<ArtifactRef>();int total=0;
        for(String name:new TreeSet<>(ACCEPTANCE_REQUIRED)){
            var methods=new TreeSet<>(REQUIRED_CASES.getOrDefault(name,Set.of("syntheticAcceptanceBoundary")));total+=methods.size();declared.add(new Suite(name,String.valueOf(methods.size()),"0","0","0"));
            StringBuilder content=new StringBuilder("<testsuite name=\""+name+"\" tests=\""+methods.size()+"\" failures=\"0\" errors=\"0\" skipped=\"0\">");
            for(String method:methods)content.append("<testcase classname=\"").append(name).append("\" name=\"").append(method).append("\"/>");content.append("</testsuite>");
            xml.add(put("proof/"+name+".xml",content.toString(),"PACKAGE"));
        }
        var results=new Results("1970-01-01T00:00:01Z",0,false,declared,List.of(),testInputs.size(),total,"SYNTHETIC_TEST_ONLY");
        verification=new Verification(1,"PROFILE_VERIFICATION_V1",ACCEPTANCE_CYCLE,List.of(new Batch(put("proof/results.json",encode(results),"PACKAGE"),testRef,xml)));
        var vr=put("proof/verification.json",encode(verification),"PACKAGE");var mr=put("proof/manifest.json",encode(manifest),"PACKAGE");
        body=new PackageBody(1,"PROFILE_PACKAGE_V1",ACCEPTANCE_CYCLE,jarHash,mr.sha256(),hash(encode(core)),sourceRef.sha256(),vr.sha256(),PROFILE_VERSION,TAIL_VERSION,1,ACCEPTANCE_WRITE,ACCEPTANCE_HISTORY,2000);
        var t=OpeningAcceptanceBootstrapProtocolTest.target();var h=OpeningLocalBootstrapProtocolTest.host();
        var target=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),t.socket(),t.dataDirectory(),ACCEPTANCE_DATABASE,ACCEPTANCE_ACCOUNT);
        var host=new LocalHost(h.hostRecordId(),uid,ACCEPTANCE_ROOT,h.serverPid(),h.serverStartedAt());
        approval=new Approval(1,ACCEPTANCE_EVIDENCE,ACCEPTANCE_CYCLE,ACCEPTANCE_DECISION,uid,target,host,hash(ORIGIN_WITNESS),"d".repeat(64),OpeningLocalLauncherIdentity.ISSUER_HASH,ISSUER,OpeningProfilePackageEvidence.class.getName(),entityHashes,Map.of(),
                put("proof/package.json",encode(body),"PACKAGE"),mr,put("proof/config.json",encode(config),"PACKAGE"),put("proof/build.json",encode(build),"PACKAGE"),vr,
                put("proof/decision.md","D-ENV-01\nD-ENV-ACC-01\n","AUTHORIZATION"),put("custody/12345678-1234-1234-1234-123456789abc/custody.json","{}","CUSTODY"),3000,60000);
        put(ACCEPTANCE_APPROVAL,encode(approval),"AUTHORIZATION");
    }
    VerifiedProfilePackage readAcceptanceFixture()throws Exception{
        var method=OpeningProfilePackageEvidence.class.getDeclaredMethod("readAt",Path.class,String.class,long.class,String.class);method.setAccessible(true);
        try{return (VerifiedProfilePackage)method.invoke(null,root,uid,3500L,ACCEPTANCE_APPROVAL);}catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw e;}
    }
    @Test void coherentAcceptancePackageBindsActualBytesButCreatesNoSession()throws Exception{
        var verified=readAcceptanceFixture();assertEquals(body,verified.body);assertEquals(ACCEPTANCE_WRITE,verified.body.writeEntries());assertTrue(verified.unchanged());
        Files.writeString(root.resolve("proof/build.log"),"[INFO] BUILD FAILURE\n");assertFalse(verified.unchanged());assertThrows(BizException.class,this::readAcceptanceFixture);
        buildFixture(false);var legacy=readAcceptanceFixture();assertEquals(ACCEPTANCE_HISTORY,legacy.body.historyEntries());assertTrue(legacy.config.writerFlags().values().stream().noneMatch(Boolean::booleanValue));assertTrue(legacy.unchanged());
    }
    @Test void shippedCapabilitiesResourceIsExactlyTheFrozenAcceptanceCore()throws Exception{
        String raw;try(var in=OpeningProfilePackageEvidence.class.getResourceAsStream("/opening-runtime-capabilities.json")){assertNotNull(in);raw=new String(in.readNBytes(1_000_000),StandardCharsets.UTF_8);}
        var shipped=parse(raw,RuntimeCapabilityCore.class);assertEquals(OpeningAcceptanceBootstrapProtocolTest.core(),shipped);
        assertEquals(ACCEPTANCE_ENTRY_GATES,shipped.entryGates());assertEquals("UNAVAILABLE",shipped.writerCapabilities().get("W2_MAINTENANCE"));
        assertEquals("PROFILE_OWNED_V1",shipped.writerCapabilities().get("PROFILE"));assertEquals("ACCEPTANCE_V1",shipped.writerCapabilities().get("W1C"));
        assertEquals("ACCEPTANCE_V1",shipped.writerCapabilities().get("CHECK_MATERIAL"));
    }
    @Test void profileApprovalCanNeverPairWithTheNewAcceptanceCore(){
        var profileBody=new PackageBody(1,"PROFILE_PACKAGE_V1",CYCLE,body.jarHash(),body.runtimeManifestHash(),body.coreHash(),body.buildInputsHash(),body.verificationManifestHash(),PROFILE_VERSION,TAIL_VERSION,1,WRITE,HISTORY,2000);
        var t=OpeningLocalBootstrapProtocolTest.target();
        var profileTarget=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),t.socket(),t.dataDirectory(),DATABASE,"opening_profile005@127.0.0.1");
        var h=OpeningLocalBootstrapProtocolTest.host();
        var profileApproval=new Approval(1,"PROFILE_ROOT_APPROVAL_V1",CYCLE,"D-SAAS-DEV-001",uid,profileTarget,new LocalHost(h.hostRecordId(),uid,h.cycleRoot(),h.serverPid(),h.serverStartedAt()),"c".repeat(64),"d".repeat(64),OpeningLocalLauncherIdentity.ISSUER_HASH,ISSUER,OpeningProfilePackageEvidence.class.getName(),Map.of(),Map.of(),
                approval.packageEvidence(),approval.runtimeManifest(),approval.resolvedConfig(),approval.buildManifest(),approval.verificationManifest(),approval.decisionEvidence(),approval.custodyEvidence(),3000,60000);
        var newCore=core;var manifestNew=manifest;
        assertThrows(BizException.class,()->validatePackage(profileApproval,profileBody,manifestNew,OpeningLocalBootstrapProtocolTest.config(),newCore,3500));
        // The shipped resource is the new core: a PROFILE approval therefore cannot pair with the shipped JAR either.
        var acceptanceConfig=config;
        assertThrows(BizException.class,()->validatePackage(profileApproval,body,manifest,acceptanceConfig,newCore,3500));
    }
    @Test void acceptanceApprovalCanNeverPairWithAnOldUnavailableCore(){
        var oldCore=OpeningLocalBootstrapProtocolTest.core();
        var oldManifest=new RuntimeCapabilityManifest(body.jarHash(),oldCore.protocolFingerprint(),oldCore.sourceTailVersion(),oldCore.coverageReaderVersion(),oldCore.writerCapabilities(),oldCore.entryGates());
        assertThrows(BizException.class,()->validatePackage(approval,body,oldManifest,config,oldCore,3500));
        var half=((ObjectNode)JSON.valueToTree(OpeningAcceptanceBootstrapProtocolTest.core()));
        ((ObjectNode)half.get("writerCapabilities")).put("W3","UNAVAILABLE");
        var halfCore=parse(encode(half),RuntimeCapabilityCore.class);
        assertThrows(BizException.class,()->validatePackage(approval,body,manifest,config,halfCore,3500));
    }
    @Test void packageScopeBeyondTheFrozenEntryListsIsRejected(){
        var beyond=new PackageBody(1,"PROFILE_PACKAGE_V1",ACCEPTANCE_CYCLE,body.jarHash(),body.runtimeManifestHash(),body.coreHash(),body.buildInputsHash(),body.verificationManifestHash(),PROFILE_VERSION,TAIL_VERSION,1,
                new ArrayList<>(ACCEPTANCE_WRITE).stream().map(e->e+"X").sorted().toList(),ACCEPTANCE_HISTORY,2000);
        assertThrows(BizException.class,()->validatePackage(approval,beyond,manifest,config,core,3500));
        var narrowed=new PackageBody(1,"PROFILE_PACKAGE_V1",ACCEPTANCE_CYCLE,body.jarHash(),body.runtimeManifestHash(),body.coreHash(),body.buildInputsHash(),body.verificationManifestHash(),PROFILE_VERSION,TAIL_VERSION,1,List.of("OpeningProfileService.save"),ACCEPTANCE_HISTORY,2000);
        assertThrows(BizException.class,()->validatePackage(approval,narrowed,manifest,config,core,3500));
    }
    @Test void variantConfigurationSetsAreExactAndCoverageFlagsStayHardFalse(){
        var legacy=OpeningAcceptanceBootstrapProtocolTest.config(false);
        validatePackage(approval,body,manifest,legacy,core,3500);
        var mixedFlags=new LinkedHashMap<>(legacy.writerFlags());mixedFlags.put("W3",true);
        var mixed=new ResolvedConfig(false,false,true,false,mixedFlags,"NEW_INTENTS");
        assertThrows(BizException.class,()->validatePackage(approval,body,manifest,mixed,core,3500));
        var coverage=new ResolvedConfig(true,false,true,true,config.writerFlags(),"NEW_INTENTS");
        assertThrows(BizException.class,()->validatePackage(approval,body,manifest,coverage,core,3500));
        var withoutCheck=new ResolvedConfig(false,false,true,false,config.writerFlags(),"NEW_INTENTS");
        assertThrows(BizException.class,()->validatePackage(approval,body,manifest,withoutCheck,core,3500));
        assertFalse(coverage.coverageControlEnabled());
    }
    @Test void acceptanceApprovalRejectsWrongDatabaseOrAccountAndStaleWindows()throws Exception{
        for(String fault:List.of("database","account","cycle","decision","expired","unbounded","profile-type")){
            var a=(ObjectNode)JSON.valueToTree(approval);
            switch(fault){case "database"->((ObjectNode)a.get("target")).put("database",DATABASE);case "account"->((ObjectNode)a.get("target")).put("account","opening_profile005@127.0.0.1");
                case "cycle"->a.put("cycleId",CYCLE);case "decision"->a.put("decisionId","D-SAAS-DEV-001");case "expired"->a.put("expiresAt",3500);
                case "unbounded"->a.put("expiresAt",Long.MAX_VALUE);default->a.put("evidenceType","PROFILE_ROOT_APPROVAL_V1");}
            put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");assertThrows(BizException.class,this::readAcceptanceFixture,fault);
        }
    }
    @Test void decisionEvidenceMustCarryTheAcceptanceDecisionId()throws Exception{
        put("proof/decision.md","D-SAAS-DEV-001 only\n","AUTHORIZATION");
        var a=(ObjectNode)JSON.valueToTree(approval);a.set("decisionEvidence",JSON.valueToTree(put("proof/decision.md","D-SAAS-DEV-001 only\n","AUTHORIZATION")));
        put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");assertThrows(BizException.class,this::readAcceptanceFixture);
        put("proof/decision.md","D-ENV-01\nD-ENV-ACC-01\n","AUTHORIZATION");
        var b=(ObjectNode)JSON.valueToTree(approval);b.set("decisionEvidence",JSON.valueToTree(put("proof/decision.md","D-ENV-01\nD-ENV-ACC-01\n","AUTHORIZATION")));
        put(ACCEPTANCE_APPROVAL,encode(b),"AUTHORIZATION");assertDoesNotThrow(this::readAcceptanceFixture);
    }
    @Test void acceptanceVerificationMustCoverTheExtendedRequiredSuites()throws Exception{
        var batch=verification.batches().get(0);var changes=new TreeMap<>(inputManifest(Files.readString(root.resolve(batch.sourceInputs().relativePath()))));
        changes.remove("dining-saas/src/test/java/com/dining/saas/module/merchant/service/OpeningAcceptanceBootstrapProtocolTest.java");
        var ref=put("proof/test-inputs-2.json",encode(changes),"PACKAGE");
        var results=exact(Files.readString(root.resolve(batch.results().relativePath())),Results.class);
        var narrowed=new Results(results.at(),results.exitCode(),false,results.suites().stream().filter(s->!s.name().endsWith("OpeningAcceptanceBootstrapProtocolTest")).toList(),results.missingFreshXml(),changes.size(),results.cases(),results.boundary());
        var rr=put(batch.results().relativePath(),encode(narrowed),"PACKAGE");
        var rewritten=new Batch(rr,ref,batch.suites().stream().filter(r->!r.relativePath().endsWith("OpeningAcceptanceBootstrapProtocolTest.xml")).toList());
        var vr=put("proof/verification-2.json",encode(new Verification(1,"PROFILE_VERIFICATION_V1",ACCEPTANCE_CYCLE,List.of(rewritten))),"PACKAGE");
        var b=(ObjectNode)JSON.valueToTree(body);b.put("verificationManifestHash",vr.sha256());
        var p=put("proof/package-2.json",encode(JSON.treeToValue(b,PackageBody.class)),"PACKAGE");
        var a=(ObjectNode)JSON.valueToTree(approval);a.set("verificationManifest",JSON.valueToTree(vr));a.set("packageEvidence",JSON.valueToTree(p));put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");
        assertThrows(BizException.class,this::readAcceptanceFixture);
    }
}
