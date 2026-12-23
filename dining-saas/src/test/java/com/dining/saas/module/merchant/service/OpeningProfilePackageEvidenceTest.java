package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;

/** SYNTHETIC_TEST_ONLY: temporary approvals and a non-executable JAR never grant runtime authority. */
class OpeningProfilePackageEvidenceTest {
    @TempDir Path temporary;Path root;String uid;
    Approval approval;PackageBody body;RuntimeCapabilityManifest manifest;ResolvedConfig config;RuntimeCapabilityCore core;
    Build build;Verification verification;Map<String,String> inputs;Map<String,String> entityHashes;
    ArtifactRef put(String name,String text,String kind)throws Exception{
        var path=root.resolve(name);Files.createDirectories(path.getParent());
        for(var parent=path.getParent();parent.startsWith(root);parent=parent.getParent())Files.setPosixFilePermissions(parent,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Files.writeString(path,text);Files.setPosixFilePermissions(path,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        return new ArtifactRef(name,hash(text),text.getBytes(StandardCharsets.UTF_8).length,kind);
    }
    @BeforeEach void fixture()throws Exception{
        root=temporary.toRealPath();uid=String.valueOf(Files.getAttribute(root,"unix:uid"));
        var capabilities=new LinkedHashMap<String,String>();for(String key:WRITERS)capabilities.put(key,key.equals("PROFILE")?PROFILE_VERSION:"UNAVAILABLE");
        core=new RuntimeCapabilityCore("a".repeat(64),TAIL_VERSION,"COV_A_V1",capabilities,HISTORY);
        var mf=new java.util.jar.Manifest();mf.getMainAttributes().putValue("Manifest-Version","1.0");mf.getMainAttributes().putValue("Main-Class","org.springframework.boot.loader.launch.JarLauncher");mf.getMainAttributes().putValue("Start-Class",MAIN);
        var classes=new TreeMap<String,byte[]>();
        for(String name:List.of(MAIN,ISSUER,OpeningProfilePackageEvidence.class.getName(),"com.dining.saas.module.merchant.service.OpeningProfileService")){
            var writer=new org.springframework.asm.ClassWriter(0);writer.visit(org.springframework.asm.Opcodes.V17,org.springframework.asm.Opcodes.ACC_PUBLIC,name.replace('.','/'),null,"java/lang/Object",null);
            writer.visitSource(name.substring(name.lastIndexOf('.')+1)+".java",null);writer.visitEnd();classes.put(name,writer.toByteArray());
        }
        entityHashes=new TreeMap<>();entityHashes.put(ISSUER,OpeningLocalBootstrapFiles.digest(classes.get(ISSUER)));entityHashes.put(OpeningProfilePackageEvidence.class.getName(),OpeningLocalBootstrapFiles.digest(classes.get(OpeningProfilePackageEvidence.class.getName())));
        Path candidate=root.resolve("synthetic.jar");
        try(var jar=new JarOutputStream(Files.newOutputStream(candidate),mf)){
            for(var entry:classes.entrySet()){jar.putNextEntry(new JarEntry("BOOT-INF/classes/"+entry.getKey().replace('.','/')+".class"));jar.write(entry.getValue());jar.closeEntry();}
            jar.putNextEntry(new JarEntry("BOOT-INF/classes/opening-runtime-capabilities.json"));jar.write(encode(core).getBytes(StandardCharsets.UTF_8));jar.closeEntry();
        }
        String jarHash=OpeningLocalBootstrapFiles.digest(candidate);Files.createDirectory(root.resolve("packages"));Files.setPosixFilePermissions(root.resolve("packages"),java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));Files.move(candidate,root.resolve("packages/"+jarHash+".jar"));
        manifest=new RuntimeCapabilityManifest(jarHash,core.protocolFingerprint(),core.sourceTailVersion(),core.coverageReaderVersion(),core.writerCapabilities(),core.entryGates());
        var flags=new LinkedHashMap<String,Boolean>();for(String flag:FLAGS)flags.put(flag,false);config=new ResolvedConfig(false,false,true,false,flags,"NEW_INTENTS");
        inputs=new TreeMap<>();inputs.put("dining-saas/pom.xml","a".repeat(64));for(String name:classes.keySet())inputs.put("dining-saas/src/main/java/"+name.replace('.','/')+".java","b".repeat(64));inputs.put("dining-saas/src/main/resources/opening-runtime-capabilities.json",hash(encode(core)));
        var sourceRef=put("proof/build-inputs.json",encode(inputs),"PACKAGE");
        build=new Build(1,"PROFILE_BUILD_V1",CYCLE,jarHash,sourceRef,List.of("mvn","-f","dining-saas/pom.xml","-DskipTests","package"),put("proof/build.log","[INFO] BUILD SUCCESS\n","PACKAGE"),100,1000,0);
        var testInputs=new TreeMap<>(inputs);for(String name:REQUIRED)testInputs.put("dining-saas/src/test/java/"+name.replace('.','/')+".java","e".repeat(64));
        for(String path:FIXTURE_INPUTS)testInputs.put(path,"e".repeat(64));testInputs.put("dining-saas/scripts/opening-local-launcher.py",OpeningLocalLauncherIdentity.ISSUER_HASH);testInputs.put("dining-saas/scripts/opening-profile-coordinator.py","d".repeat(64));
        var testRef=put("proof/test-inputs.json",encode(testInputs),"PACKAGE");
        var declared=new ArrayList<Suite>();var xml=new ArrayList<ArtifactRef>();int total=0;
        for(String name:new TreeSet<>(REQUIRED)){
            var methods=new TreeSet<>(REQUIRED_CASES.getOrDefault(name,Set.of("syntheticBoundary")));total+=methods.size();declared.add(new Suite(name,String.valueOf(methods.size()),"0","0","0"));
            StringBuilder content=new StringBuilder("<testsuite name=\""+name+"\" tests=\""+methods.size()+"\" failures=\"0\" errors=\"0\" skipped=\"0\">");
            for(String method:methods)content.append("<testcase classname=\"").append(name).append("\" name=\"").append(method).append("\"/>");content.append("</testsuite>");
            xml.add(put("proof/"+name+".xml",content.toString(),"PACKAGE"));
        }
        var results=new Results("1970-01-01T00:00:01Z",0,false,declared,List.of(),testInputs.size(),total,"SYNTHETIC_TEST_ONLY");
        verification=new Verification(1,"PROFILE_VERIFICATION_V1",CYCLE,List.of(new Batch(put("proof/results.json",encode(results),"PACKAGE"),testRef,xml)));
        var vr=put("proof/verification.json",encode(verification),"PACKAGE");var mr=put("proof/manifest.json",encode(manifest),"PACKAGE");
        body=new PackageBody(1,"PROFILE_PACKAGE_V1",CYCLE,jarHash,mr.sha256(),hash(encode(core)),sourceRef.sha256(),vr.sha256(),PROFILE_VERSION,TAIL_VERSION,1,WRITE,HISTORY,2000);
        var t=OpeningLocalBootstrapProtocolTest.target();var target=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),t.socket(),t.dataDirectory(),DATABASE,"opening_profile005@127.0.0.1");var h=OpeningLocalBootstrapProtocolTest.host();
        approval=new Approval(1,"PROFILE_ROOT_APPROVAL_V1",CYCLE,"D-SAAS-DEV-001",uid,target,new LocalHost(h.hostRecordId(),uid,h.cycleRoot(),h.serverPid(),h.serverStartedAt()),"c".repeat(64),"d".repeat(64),OpeningLocalLauncherIdentity.ISSUER_HASH,ISSUER,OpeningProfilePackageEvidence.class.getName(),entityHashes,Map.of(),put("proof/package.json",encode(body),"PACKAGE"),mr,put("proof/config.json",encode(config),"PACKAGE"),put("proof/build.json",encode(build),"PACKAGE"),vr,put("proof/decision.md","D-SAAS-DEV-001\nD-SAAS-DEV-NEXT004-PROFILE-CONTINUITY\n","AUTHORIZATION"),put("custody/12345678-1234-1234-1234-123456789abc/custody.json","{}","CUSTODY"),3000,60000);
        put(APPROVAL,encode(approval),"AUTHORIZATION");
    }
    String xml(String name,String method){return "<testsuite name=\""+name+"\" tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\"><testcase classname=\""+name+"\" name=\""+method+"\"/></testsuite>";}
    VerifiedProfilePackage readFixture()throws Exception{
        var method=OpeningProfilePackageEvidence.class.getDeclaredMethod("readAt",Path.class,String.class,long.class);method.setAccessible(true);
        try{return (VerifiedProfilePackage)method.invoke(null,root,uid,3500L);}catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw e;}
    }
    @Test void coherentSyntheticPackageIsBoundToActualBytesButCreatesNoSession()throws Exception{
        var verified=readFixture();assertEquals(body,verified.body);assertTrue(verified.unchanged());
        Files.writeString(root.resolve("proof/build.log"),"[INFO] BUILD FAILURE\n");assertFalse(verified.unchanged());assertThrows(BizException.class,this::readFixture);
    }
    @ParameterizedTest @ValueSource(strings={"version","kind","cycle","owner","database","issuer","launcher","expired","unbounded","target-ref","unknown"})
    void fixedApprovalRejectsUnsupportedOrRedirectedScope(String fault)throws Exception{
        var a=JSON.valueToTree(approval);switch(fault){
            case "version"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("version",2);
            case "kind"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("evidenceType","APPROVED");
            case "cycle"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("cycleId","OTHER");
            case "owner"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("ownerUid",uid.equals("0")?"1":"0");
            case "database"->((com.fasterxml.jackson.databind.node.ObjectNode)a.get("target")).put("database","dining_saas_opening_owned002");
            case "issuer"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("issuerClass","Other");
            case "launcher"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("launcherHash","f".repeat(64));
            case "expired"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("expiresAt",3500);
            case "unbounded"->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("expiresAt",Long.MAX_VALUE);
            case "target-ref"->((com.fasterxml.jackson.databind.node.ObjectNode)a.get("packageEvidence")).put("relativePath","../package.json");
            default->((com.fasterxml.jackson.databind.node.ObjectNode)a).put("approved",true);
        }
        put(APPROVAL,encode(a),"AUTHORIZATION");assertThrows(BizException.class,this::readFixture);
    }
    @ParameterizedTest @ValueSource(strings={"jar","manifest","core","tests","receipt","profile","tail","write-scope","history-scope","future"})
    void packageBodyMustBindExactCapabilitiesAndReferences(String fault)throws Exception{
        var b=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(body);
        switch(fault){case "jar"->b.put("jarHash","f".repeat(64));case "manifest"->b.put("runtimeManifestHash","f".repeat(64));case "core"->b.put("coreHash","f".repeat(64));case "tests"->b.put("verificationManifestHash","f".repeat(64));case "receipt"->b.put("receiptContractVersion",2);case "profile"->b.put("profileCapability","UNAVAILABLE");case "tail"->b.put("sourceTailVersion","OLD");case "write-scope"->b.set("writeEntries",JSON.valueToTree(HISTORY));case "history-scope"->b.set("historyEntries",JSON.valueToTree(WRITE));default->b.put("reviewedAt",4000);}
        var changed=exact(encode(b),PackageBody.class);assertThrows(BizException.class,()->validatePackage(approval,changed,manifest,config,core,3500));
    }
    @ParameterizedTest @ValueSource(strings={"skip","failure","error","count","duplicate","foreign","doctype","nested","root-failure","root-error","root-skipped"})
    void suiteSummaryCannotHideMissingFailedOrForeignCases(String fault){
        String name="com.dining.saas.OpeningProfileHistoryGateTest",raw=xml(name,"boundary");
        raw=switch(fault){case "skip"->raw.replace("<testcase ","<skipped/><testcase ").replace("skipped=\"0\"","skipped=\"1\"");case "failure"->raw.replace("/>","><failure/></testcase>");case "error"->raw.replace("/>","><error/></testcase>");case "count"->raw.replace("tests=\"1\"","tests=\"2\"");case "duplicate"->raw.replace("tests=\"1\"","tests=\"2\"").replace("</testsuite>","<testcase classname=\""+name+"\" name=\"boundary\"/></testsuite>");case "foreign"->raw.replace("classname=\""+name+"\"","classname=\"Other\"");case "root-failure"->raw.replace("</testsuite>","<failure/></testsuite>");case "root-error"->raw.replace("</testsuite>","<error/></testsuite>");case "root-skipped"->raw.replace("</testsuite>","<skipped/></testsuite>");case "doctype"->"<!DOCTYPE testsuite [<!ENTITY secret SYSTEM 'file:///etc/passwd'>]>"+raw;default->raw.replace("<testcase ","<wrapper><testcase ").replace("</testsuite>","</wrapper></testsuite>");};
        String bad=raw;assertThrows(BizException.class,()->suite(bad));
    }
    @Test void productionReaderHasNoRootOrApprovalOverrideAndExpiredInstantAlwaysRejects(){
        assertThrows(BizException.class,()->OpeningProfilePackageEvidence.read(Long.MAX_VALUE));
        for(var method:OpeningProfilePackageEvidence.class.getDeclaredMethods())if(method.getName().equals("readAt"))assertTrue(java.lang.reflect.Modifier.isPrivate(method.getModifiers()));
    }
    @Test void missingApprovalAtTemporaryRootIsDenied()throws Exception{Files.delete(root.resolve(APPROVAL));assertThrows(BizException.class,this::readFixture);}
    void replaceApprovalRef(String field,ArtifactRef ref)throws Exception{var node=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(approval);node.set(field,JSON.valueToTree(ref));put(APPROVAL,encode(node),"AUTHORIZATION");}
    void replaceBuildInputs(Map<String,String> changed)throws Exception{
        var ref=put("proof/build-inputs.json",encode(changed),"PACKAGE");
        build=new Build(build.version(),build.evidenceType(),build.cycleId(),build.jarHash(),ref,build.command(),build.output(),build.startedAt(),build.completedAt(),build.exitCode());
        var buildRef=put("proof/build.json",encode(build),"PACKAGE");
        var batch=verification.batches().get(0);var tests=new TreeMap<>(inputManifest(Files.readString(root.resolve(batch.sourceInputs().relativePath()))));
        tests.keySet().removeIf(path->path.equals("dining-saas/pom.xml")||path.startsWith("dining-saas/src/main/"));tests.putAll(changed);
        var newBatch=rewriteTestInputs(batch,tests,"PACKAGE");
        var verificationRef=put("proof/verification.json",encode(new Verification(1,"PROFILE_VERIFICATION_V1",CYCLE,List.of(newBatch))),"PACKAGE");
        var b=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(body);b.put("buildInputsHash",ref.sha256());b.put("verificationManifestHash",verificationRef.sha256());
        var packageRef=put("proof/package.json",encode(b),"PACKAGE");
        var a=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(approval);a.set("buildManifest",JSON.valueToTree(buildRef));a.set("verificationManifest",JSON.valueToTree(verificationRef));a.set("packageEvidence",JSON.valueToTree(packageRef));put(APPROVAL,encode(a),"AUTHORIZATION");
    }
    Batch rewriteTestInputs(Batch batch,Map<String,String> changes,String kind)throws Exception{
        var ref=put("proof/test-inputs.json",encode(changes),kind);
        var results=exact(Files.readString(root.resolve(batch.results().relativePath())),Results.class);
        var newResults=new Results(results.at(),results.exitCode(),results.compilationFailure(),results.suites(),results.missingFreshXml(),changes.size(),results.cases(),results.boundary());
        var rr=put(batch.results().relativePath(),encode(newResults),"PACKAGE");return new Batch(rr,ref,batch.suites());
    }
    @ParameterizedTest @ValueSource(strings={"missing-source","extra-source","wrong-resource","missing-core"})
    void packageOutputRequiresExactProductionInputsAndResourceBytes(String fault)throws Exception{
        var changed=new TreeMap<>(inputs);
        switch(fault){case "missing-source"->changed.remove("dining-saas/src/main/java/"+ISSUER.replace('.','/')+".java");case "extra-source"->changed.put("dining-saas/src/main/java/Hidden.java","f".repeat(64));case "wrong-resource"->changed.put("dining-saas/src/main/resources/opening-runtime-capabilities.json","f".repeat(64));default->changed.remove("dining-saas/src/main/resources/opening-runtime-capabilities.json");}
        replaceBuildInputs(changed);assertThrows(BizException.class,this::readFixture);
    }
    @Test void issuerVerifierHashesBindActualJarClassBytes()throws Exception{
        var a=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(approval);((com.fasterxml.jackson.databind.node.ObjectNode)a.get("entityHashes")).put(ISSUER,"f".repeat(64));put(APPROVAL,encode(a),"AUTHORIZATION");assertThrows(BizException.class,this::readFixture);
    }
    @Test void requiredTestNameCannotBeReplacedByAnArbitraryPassingMethod()throws Exception{
        String name="com.dining.saas.OpeningProfileDeploymentGateTest",path="proof/"+name+".xml";
        String raw=Files.readString(root.resolve(path)).replace("directSaveWithoutBootstrapRefusesBeforeAnyBusinessSql","unrelatedPassingCase");
        var replacement=put(path,raw,"PACKAGE");var batch=verification.batches().get(0);var refs=new ArrayList<>(batch.suites());refs.replaceAll(ref->ref.relativePath().equals(path)?replacement:ref);
        updateVerification(new Verification(1,"PROFILE_VERIFICATION_V1",CYCLE,List.of(new Batch(batch.results(),batch.sourceInputs(),refs))));assertThrows(BizException.class,this::readFixture);
    }
    void updateVerification(Verification v)throws Exception{
        var ref=put("proof/verification.json",encode(v),"PACKAGE");var b=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(body);b.put("verificationManifestHash",ref.sha256());
        var p=put("proof/package.json",encode(b),"PACKAGE");var a=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.valueToTree(approval);a.set("verificationManifest",JSON.valueToTree(ref));a.set("packageEvidence",JSON.valueToTree(p));put(APPROVAL,encode(a),"AUTHORIZATION");
    }
    @ParameterizedTest @ValueSource(strings={"production-extra","fixture-missing","test-missing","nested-kind","coordinator-hash"})
    void verificationCannotChangeProductionOrOmitFrozenTests(String fault)throws Exception{
        var batch=verification.batches().get(0);var changes=new TreeMap<>(inputManifest(Files.readString(root.resolve(batch.sourceInputs().relativePath()))));
        switch(fault){case "coordinator-hash"->changes.put("dining-saas/scripts/opening-profile-coordinator.py","f".repeat(64));case "production-extra"->changes.put("dining-saas/src/main/java/Other.java","f".repeat(64));case "fixture-missing"->changes.remove(FIXTURE_INPUTS.get(0));case "test-missing"->changes.remove("dining-saas/src/test/java/com/dining/saas/OpeningProfileDeploymentGateTest.java");}
        var rewritten=rewriteTestInputs(batch,changes,fault.equals("nested-kind")?"CUSTODY":"PACKAGE");
        updateVerification(new Verification(1,"PROFILE_VERIFICATION_V1",CYCLE,List.of(rewritten)));assertThrows(BizException.class,this::readFixture);
    }
}
