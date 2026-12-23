package com.dining.saas.module.merchant.service;

import com.dining.saas.DiningSaasApplication;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import org.springframework.boot.system.ApplicationHome;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidence.*;

/** Fixed maintenance entry in the approved JAR. This never starts Spring, creates a session or installs a gate. */
public final class OpeningLocalProfileIssuer {
    static final String OPTION="--opening-profile-issue";
    static final String JAVA="/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java";
    private static final List<String> ENVIRONMENT=List.of("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","CLASSPATH","LOADER_PATH",
            "SPRING_APPLICATION_JSON","SPRING_CONFIG_LOCATION","SPRING_CONFIG_ADDITIONAL_LOCATION","SPRING_PROFILES_ACTIVE");
    record Prepared(int version,String cycleId,String launchId,String writeRecordId,String historyRecordId,List<String> applicationArguments){Prepared{applicationArguments=List.copyOf(applicationArguments);}}
    record AcceptanceMaterials(OwnedLegacyRecord writeRecord,HistoryReadRecord historyRecord,LocalLaunchPermit writePermit,LocalLaunchPermit historyPermit,
            OpeningCreationSchemaBinding.Binding creation,ArtifactRef creationReference){
        AcceptanceMaterials{}
    }
    public static boolean requested(String[] arguments){return Arrays.stream(arguments).anyMatch(a->a.equals(OPTION)||a.startsWith(OPTION+"="));}
    public static void execute(String[] arguments){
        try{check(Arrays.equals(arguments,new String[]{OPTION}));String launch=issue();System.out.print(encode(new LinkedHashMap<>(Map.of("status","PROFILE_PREPARED","launchId",launch))));}
        catch(Exception e){e.printStackTrace();System.err.println("{\"status\":\"REJECTED\",\"code\":3013,\"reason\":\"COV_ENVIRONMENT_UNTRUSTED\"}");System.exit(2);}
    }
    private static String issue(){
        long now=System.currentTimeMillis();var approved=OpeningProfilePackageEvidence.read(now);actualIssuer(approved);
        var custody=OpeningProfileCustodyEvidence.read(approved,now);coordinator(approved,custody);
        var a=approved.approval;String uid=a.ownerUid();Path root=OpeningLocalLauncherIdentity.ROOT;
        readExpected(root,OpeningLocalLauncherIdentity.SCRIPT,a.launcherHash(),uid);
        readExpected(root,OpeningLocalLauncherIdentity.PROBE,OpeningLocalLauncherIdentity.PROBE_HASH,uid);
        String launch=UUID.randomUUID().toString(),writeId=UUID.randomUUID().toString(),historyId=UUID.randomUUID().toString();
        directory(root,"authorizations",uid);newDirectory(root,"authorizations/"+launch,uid);
        directory(root,"prepared",uid);newDirectory(root,"prepared/"+launch,uid);directory(root,"records",uid);
        long issuedAt=System.currentTimeMillis(),expiresAt=a.expiresAt();validateApproval(a,uid,issuedAt);
        // env-trust-20261119: the approval evidence type selects the variant. PROFILE construction stays verbatim.
        boolean acceptance=ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
        var writeRef=authorization(approved,launch,WRITE_PURPOSE,issuedAt,expiresAt);var historyRef=authorization(approved,launch,HISTORY_PURPOSE,issuedAt,expiresAt);
        var writeAuth=OpeningProfileAuthorizationEvidence.read(approved,writeRef,WRITE_PURPOSE,launch,System.currentTimeMillis());
        var historyAuth=OpeningProfileAuthorizationEvidence.read(approved,historyRef,HISTORY_PURPOSE,launch,System.currentTimeMillis());
        var executable=new ExecutableBinding("JAR",MAIN,approved.body.jarHash());
        var originFile=custody.origin.files.get("manifest.json");var originRef=new ArtifactRef("origins/"+(acceptance?ACCEPTANCE_DATABASE:DATABASE)+"/manifest.json",originFile.file().sha256(),originFile.file().bytes(),"CREATION");
        OwnedLegacyRecord owned;HistoryReadRecord historical;LocalLaunchPermit write,history;OpeningCreationSchemaBinding.Binding creation=null;ArtifactRef creationRef=null;
        if(acceptance){
            var materials=acceptanceMaterials(approved.config.checkMaterialEnabled(),approved,launch,writeId,historyId,issuedAt,expiresAt,writeRef,historyRef,originFile);
            owned=materials.writeRecord();historical=materials.historyRecord();write=materials.writePermit();history=materials.historyPermit();
            creation=materials.creation();creationRef=materials.creationReference();
        }else {
            var writeArtifacts=sorted(List.of(originRef,a.packageEvidence(),a.custodyEvidence(),writeRef));
            var historyArtifacts=sorted(List.of(a.packageEvidence(),a.custodyEvidence(),historyRef));
            owned=new OwnedLegacyRecord(1,CYCLE,writeId,a.decisionId(),uid,a.localHost().hostRecordId(),a.target(),
                    new Provenance("OWNED_CREATION",a.originManifestHash(),List.of(a.originManifestHash()),"OWNED_NEVER_REGISTERED_LOCAL"),
                    List.of(executable),writeArtifacts,"ELIGIBLE_LOCAL",issuedAt);
            historical=new HistoryReadRecord(1,CYCLE,historyId,a.decisionId(),uid,a.localHost().hostRecordId(),a.target(),executable,HISTORY,historyArtifacts,"ELIGIBLE_READONLY",issuedAt);
            write=new LocalLaunchPermit(1,CYCLE,UUID.randomUUID().toString(),launch,WRITE_PURPOSE,"LEGACY_UNREGISTERED",a.target(),a.localHost(),hash(encode(owned)),writeRef.sha256(),
                    executable,approved.body.runtimeManifestHash(),a.resolvedConfig().sha256(),WRITE,issuedAt,expiresAt,a.launcherHash());
            history=new LocalLaunchPermit(1,CYCLE,UUID.randomUUID().toString(),launch,HISTORY_PURPOSE,null,a.target(),a.localHost(),null,hash(encode(historical)),
                    executable,approved.body.runtimeManifestHash(),a.resolvedConfig().sha256(),HISTORY,issuedAt,expiresAt,a.launcherHash());
        }
        ownership(write,owned);historyAuthorization(history,historical);writeAuth.match(write);historyAuth.match(history);
        custody.origin.match(owned,a.target(),a.localHost());
        for(var permit:List.of(write,history))bindings(permit,approved.manifest,approved.jar.core(),approved.config,a.target(),a.localHost(),approved.body.jarHash(),a.launcherHash(),System.currentTimeMillis());
        check(custody.unchanged()&&writeAuth.unchanged()&&historyAuth.unchanged());coordinator(approved,custody);
        durable(root,"records/"+writeId+".json",encode(owned),uid);durable(root,"records/"+historyId+".json",encode(historical),uid);
        if(creationRef!=null){directory(root,"creation",uid);directory(root,"creation/"+launch,uid);durable(root,creationRef.relativePath(),encode(creation),uid);}
        String prefix="prepared/"+launch+"/";
        durable(root,prefix+"runtime-manifest.json",encode(approved.manifest),uid);durable(root,prefix+"resolved-config.json",encode(approved.config),uid);
        durable(root,prefix+"write-permit.json",encode(write),uid);durable(root,prefix+"history-permit.json",encode(history),uid);
        // §5.3 AD-14: the audit line is appended after both permits and BEFORE the plan (the final
        // create-new marker). An append failure aborts signing here, so no launchable-but-unaudited
        // window exists; the reverse residue (line written, plan missing) is harmless detectable noise.
        if(acceptance)audit(root,launch,approved,custody,issuedAt,expiresAt,write,history,uid);
        // The plan is the final create-new marker. An interrupted release never becomes launchable.
        check(custody.unchanged());coordinator(approved,custody);
        durable(root,prefix+"plan.json",encode(new Prepared(1,acceptance?ACCEPTANCE_CYCLE:CYCLE,launch,writeId,historyId,
                acceptance?applicationArguments(true,approved.config.checkMaterialEnabled()):applicationArguments())),uid);
        return launch;
    }
    /** Shared acceptance construction: exercised verbatim by the synthetic acceptance launch tests. */
    static AcceptanceMaterials acceptanceMaterials(boolean full,VerifiedProfilePackage approved,String launch,String writeId,String historyId,
            long issuedAt,long expiresAt,ArtifactRef writeAuthorizationRef,ArtifactRef historyAuthorizationRef,ReadFile originManifest){
        var a=approved.approval;var executable=new ExecutableBinding("JAR",MAIN,approved.body.jarHash());
        var originRef=new ArtifactRef("origins/"+ACCEPTANCE_DATABASE+"/manifest.json",originManifest.file().sha256(),originManifest.file().bytes(),"CREATION");
        OpeningCreationSchemaBinding.Binding creation=null;ArtifactRef creationRef=null;
        if(full){
            var groups=new ArrayList<OpeningCreationSchemaBinding.Group>();var evidence=List.of(originRef.sha256());
            for(var descriptor:OpeningCreationSchemaBinding.DESCRIPTORS){
                if(descriptor.groupId().equals("V422_HISTORY")){
                    var counts=new LinkedHashMap<String,Long>();for(String table:descriptor.tables())counts.put(table,0L);
                    // Frozen-empty rehearsal evidence still names its origin witness (validate requires a non-empty chain).
                    groups.add(new OpeningCreationSchemaBinding.Group(descriptor.groupId(),"FROZEN_EMPTY",descriptor.fingerprint(),evidence,counts));
                }else groups.add(new OpeningCreationSchemaBinding.Group(descriptor.groupId(),"LIVE_QUERY",descriptor.fingerprint(),evidence,null));
            }
            creation=new OpeningCreationSchemaBinding.Binding(1,"CREATION_SCHEMA_BINDING",CYCLE,launch,hash(encode(a.target())),hash(encode(a.localHost())),
                    approved.body.runtimeManifestHash(),a.resolvedConfig().sha256(),false,false,OpeningCreationSchemaBinding.VERSION,OpeningCreationSchemaBinding.QUERY_SET_HASH,
                    issuedAt,a.custodyEvidence().sha256(),groups);
            validate(creation);
            String raw=encode(creation);
            creationRef=new ArtifactRef(OpeningCreationSchemaBinding.relativePath(launch),hash(raw),raw.getBytes(StandardCharsets.UTF_8).length,"CUSTODY");
        }
        var writeArtifacts=full?sorted(List.of(originRef,a.packageEvidence(),a.custodyEvidence(),writeAuthorizationRef,creationRef))
                :sorted(List.of(originRef,a.packageEvidence(),a.custodyEvidence(),writeAuthorizationRef));
        var historyArtifacts=sorted(List.of(a.packageEvidence(),a.custodyEvidence(),historyAuthorizationRef));
        var owned=new OwnedLegacyRecord(1,ACCEPTANCE_CYCLE,writeId,ACCEPTANCE_DECISION,a.ownerUid(),a.localHost().hostRecordId(),a.target(),
                new Provenance("OWNED_CREATION",a.originManifestHash(),List.of(a.originManifestHash()),"OWNED_NEVER_REGISTERED_LOCAL"),
                List.of(executable),writeArtifacts,"ELIGIBLE_LOCAL",issuedAt);
        var historical=new HistoryReadRecord(1,ACCEPTANCE_CYCLE,historyId,ACCEPTANCE_DECISION,a.ownerUid(),a.localHost().hostRecordId(),a.target(),executable,
                ACCEPTANCE_HISTORY,historyArtifacts,"ELIGIBLE_READONLY",issuedAt);
        var write=new LocalLaunchPermit(1,ACCEPTANCE_CYCLE,UUID.randomUUID().toString(),launch,WRITE_PURPOSE,"LEGACY_UNREGISTERED",a.target(),a.localHost(),hash(encode(owned)),writeAuthorizationRef.sha256(),
                executable,approved.body.runtimeManifestHash(),a.resolvedConfig().sha256(),ACCEPTANCE_WRITE,issuedAt,expiresAt,a.launcherHash());
        var history=new LocalLaunchPermit(1,ACCEPTANCE_CYCLE,UUID.randomUUID().toString(),launch,HISTORY_PURPOSE,null,a.target(),a.localHost(),null,hash(encode(historical)),
                executable,approved.body.runtimeManifestHash(),a.resolvedConfig().sha256(),ACCEPTANCE_HISTORY,issuedAt,expiresAt,a.launcherHash());
        return new AcceptanceMaterials(owned,historical,write,history,creation,creationRef);
    }
    private static void audit(Path root,String launch,VerifiedProfilePackage approved,OpeningProfileCustodyEvidence.VerifiedProfileCustody custody,long issuedAt,long expiresAt,LocalLaunchPermit write,LocalLaunchPermit history,String uid){
        try{
            directory(root,"launches",uid);
            boolean full=approved.config.checkMaterialEnabled();
            var a=approved.approval;
            var line=new LinkedHashMap<String,Object>();line.put("event","ISSUE");line.put("launchId",launch);line.put("variant",full?"FULL":"LEGACY");
            line.put("issuedAt",issuedAt);line.put("expiresAt",expiresAt);line.put("approvalSha256",hash(encode(a)));
            line.put("writePermitSha256",hash(encode(write)));line.put("historyPermitSha256",hash(encode(history)));
            line.put("targetIdentityHash",a.target().fingerprint());line.put("writeEntries",ACCEPTANCE_WRITE.size());line.put("historyEntries",ACCEPTANCE_HISTORY.size());
            line.put("creationAttached",full);line.put("issuerPid",Long.toString(ProcessHandle.current().pid()));
            line.put("coordinatorPid",Long.toString(ProcessHandle.current().parent().orElseThrow().pid()));
            // §5.3: a reissue signing carries the base launchId of the launch it renews (append-only index).
            if(OpeningProfileCustodyEvidence.ACCEPTANCE_REISSUE_BODY.equals(custody.body.evidenceType()))
                line.put("reissueOf",lastIndexedLaunch(root));
            append(root,"launches/index.jsonl",encode(line)+"\n",uid);
        }catch(Exception e){throw untrusted();}
    }
    private static String lastIndexedLaunch(Path root){
        try{var file=root.resolve("launches/index.jsonl");
            if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return null;
            var lines=java.nio.file.Files.readAllLines(file,StandardCharsets.UTF_8);
            for(int i=lines.size()-1;i>=0;i--){if(lines.get(i).isBlank())continue;
                var tree=new com.fasterxml.jackson.databind.ObjectMapper().readTree(lines.get(i));
                var id=tree.path("launchId").asText(null);if(id!=null)return id;}
            return null;
        }catch(Exception e){throw untrusted();}
    }
    private static void append(Path root,String relative,String line,String uid){
        try{
            relative(relative);byte[] bytes=line.getBytes(StandardCharsets.UTF_8);check(bytes.length<=MAX_BYTES);
            Path destination=root.resolve(relative);secured(destination.getParent(),uid,true);
            boolean exists=Files.exists(destination,LinkOption.NOFOLLOW_LINKS);
            if(exists)secured(destination,uid,false);
            try(var out=exists?FileChannel.open(destination,StandardOpenOption.WRITE,StandardOpenOption.APPEND,LinkOption.NOFOLLOW_LINKS)
                    :FileChannel.open(destination,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())out.write(buffer);out.force(true);}
            if(!exists){try(var dir=FileChannel.open(destination.getParent(),StandardOpenOption.READ)){dir.force(true);}}
        }catch(Exception e){throw untrusted();}
    }
    private static ArtifactRef authorization(VerifiedProfilePackage p,String launch,String purpose,long issued,long expires){
        var a=p.approval;boolean acceptance=ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
        var body=new Authorization(1,"PROFILE_LOCAL_AUTH_V1",acceptance?ACCEPTANCE_CYCLE:CYCLE,a.decisionId(),a.decisionEvidence().sha256(),a.originManifestHash(),a.target(),a.ownerUid(),a.localHost().hostRecordId(),
                a.packageEvidence().sha256(),purpose,launch,acceptance?(purpose.equals(WRITE_PURPOSE)?ACCEPTANCE_WRITE:ACCEPTANCE_HISTORY):(purpose.equals(WRITE_PURPOSE)?WRITE:HISTORY),
                acceptance?ACCEPTANCE_OPERATION:"PROFILE_SAVE",1,issued,expires);
        String raw=encode(body),path=path(launch,purpose);durable(OpeningLocalLauncherIdentity.ROOT,path,raw,a.ownerUid());return new ArtifactRef(path,hash(raw),raw.getBytes(StandardCharsets.UTF_8).length,"AUTHORIZATION");
    }
    static List<String> applicationArguments(){return List.of("--server.port=19608","--server.address=127.0.0.1","--dining.job.enabled=false","--dining.pay.gateway=stub",
            "--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/"+DATABASE+"?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true",
            "--spring.datasource.username="+OpeningProfileCustodyEvidence.ACCOUNT,"--spring.datasource.hikari.maximum-pool-size=4","--spring.datasource.hikari.minimum-idle=1",
            "--dining.snowflake.worker-id=27","--dining.opening.coverage-schema-enabled=false","--dining.opening.profile-enabled=true","--dining.opening.check-material-enabled=false",
            "--dining.opening.writer-w1a-enabled=false","--dining.opening.writer-w1b-enabled=false","--dining.opening.writer-w1c-enabled=false","--dining.opening.writer-w2-enabled=false","--dining.opening.writer-w3-enabled=false",
            "--dining.opening.rehearsal-schema-enabled=false","--dining.opening.rehearsal-write-enabled=false");}
    /** Acceptance-only public fixtures: local signature/AES processing, token exchange never leaves the stub. */
    static final List<String> ACCEPTANCE_COMPONENT_ARGUMENTS=List.of(
            "--dining.wx.component-gateway=stub",
            "--dining.wx.component-app-id=wx-q22-local-component",
            "--dining.wx.component-token=q22-local-test-token",
            "--dining.wx.component-aes-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8");
    /** env-trust-20261119 §2/§4.3: three exact invocation sets; acceptance includes frozen local callback fixtures. */
    static List<String> applicationArguments(boolean acceptance,boolean full){
        check(acceptance);
        var arguments=new ArrayList<>(List.of("--server.port=19608","--server.address=127.0.0.1","--dining.job.enabled=false","--dining.pay.gateway=stub",
                "--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/"+ACCEPTANCE_DATABASE+"?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true",
                "--spring.datasource.username="+ACCEPTANCE_USER,"--spring.datasource.hikari.maximum-pool-size=4","--spring.datasource.hikari.minimum-idle=1",
                "--dining.snowflake.worker-id=29","--dining.opening.coverage-schema-enabled=false","--dining.opening.profile-enabled=true","--dining.opening.check-material-enabled="+(full?"true":"false"),
                "--dining.opening.writer-w1a-enabled="+(full?"true":"false"),"--dining.opening.writer-w1b-enabled="+(full?"true":"false"),
                "--dining.opening.writer-w1c-enabled="+(full?"true":"false"),"--dining.opening.writer-w2-enabled="+(full?"true":"false"),
                "--dining.opening.writer-w3-enabled="+(full?"true":"false"),
                "--dining.opening.rehearsal-schema-enabled=false","--dining.opening.rehearsal-write-enabled=false"));
        arguments.addAll(ACCEPTANCE_COMPONENT_ARGUMENTS);return List.copyOf(arguments);}
    static void applicationInvocation(List<String> arguments){
        int jar=arguments.indexOf("-jar");check(jar>=0&&jar+1<arguments.size());
        var actual=arguments.subList(jar+2,arguments.size());
        check(actual.equals(applicationArguments())||actual.equals(applicationArguments(true,true))||actual.equals(applicationArguments(true,false)));
    }
    private static void actualIssuer(VerifiedProfilePackage p){
        try{
            var self=ProcessHandle.current();var info=self.info();check(Path.of(info.command().orElseThrow()).toRealPath().equals(Path.of(JAVA)));
            issuerInvocation(Arrays.asList(info.arguments().orElseThrow()),System.getenv(),p.jar.file().path());
            check(ManagementFactory.getRuntimeMXBean().getInputArguments().equals(List.of("-XX:+DisableAttachMechanism")));
            for(Class<?> type:List.of(DiningSaasApplication.class,OpeningLocalProfileIssuer.class,OpeningProfilePackageEvidence.class,OpeningProfileCustodyEvidence.class,OpeningProfileAuthorizationEvidence.class)){
                var source=new ApplicationHome(type).getSource();check(source!=null&&source.isFile()&&source.toPath().toRealPath().equals(p.jar.file().path())&&type.getClassLoader()==DiningSaasApplication.class.getClassLoader());}
        }catch(Exception e){throw untrusted();}
    }
    static void issuerInvocation(List<String> args,Map<String,String> environment,Path jar){
        check(args.equals(List.of("-XX:+DisableAttachMechanism","-jar",jar.toString(),OPTION)));
        for(String key:ENVIRONMENT)check(environment.get(key)==null||environment.get(key).isBlank());
    }
    private static void coordinator(VerifiedProfilePackage p,OpeningProfileCustodyEvidence.VerifiedProfileCustody custody){
        try{
            var parent=ProcessHandle.current().parent().orElseThrow();var info=parent.info();var expected=custody.body.coordinatorProcess();
            check(Long.toString(parent.pid()).equals(expected.pid())&&info.startInstant().orElseThrow().toEpochMilli()==expected.startedAt()
                    &&Path.of(info.command().orElseThrow()).toRealPath().toString().equals(expected.executable())
                    &&Arrays.asList(info.arguments().orElseThrow()).equals(List.of("-I","-B",OpeningLocalLauncherIdentity.ROOT.resolve(parentScript(p.approval,custody)).toString(),"--start")));
            var server=OpeningLocalProcessIdentity.read(Long.parseLong(p.approval.localHost().serverPid()));check(encode(server).equals(encode(custody.origin.intent.serverProcess())));
            localPaths(p.approval.target(),p.approval.localHost());check(custody.unchanged());
        }catch(Exception e){throw untrusted();}
    }
    private static List<ArtifactRef> sorted(List<ArtifactRef> refs){return refs.stream().sorted(Comparator.comparing(ArtifactRef::relativePath)).toList();}
    /** §5.2: the parent collector script is variant- and mode-specific (first issue vs reissue custody). */
    private static String parentScript(Approval a,OpeningProfileCustodyEvidence.VerifiedProfileCustody custody){
        if(!ACCEPTANCE_EVIDENCE.equals(a.evidenceType()))return OpeningProfileCustodyEvidence.COORDINATOR;
        return OpeningProfileCustodyEvidence.ACCEPTANCE_REISSUE_BODY.equals(custody.body.evidenceType())
                ?OpeningProfileCustodyEvidence.ACCEPTANCE_REISSUE_COORDINATOR:OpeningProfileCustodyEvidence.ACCEPTANCE_COORDINATOR;
    }
    static void durable(Path root,String relative,String raw,String uid){
        try{
            relative(relative);byte[] bytes=raw.getBytes(StandardCharsets.UTF_8);check(bytes.length<=MAX_BYTES);
            Path destination=root.resolve(relative);secured(destination.getParent(),uid,true);
            try(var out=FileChannel.open(destination,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())out.write(buffer);out.force(true);}
            try(var dir=FileChannel.open(destination.getParent(),StandardOpenOption.READ)){dir.force(true);}
            readExpected(root,relative,hash(raw),uid);
        }catch(Exception e){throw untrusted();}
    }
    private static void directory(Path root,String relative,String uid){
        try{relative(relative);Path path=root.resolve(relative);secured(root,uid,true);try{Files.createDirectory(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));}catch(FileAlreadyExistsException ignored){}secured(path,uid,true);}
        catch(Exception e){throw untrusted();}
    }
    private static void newDirectory(Path root,String relative,String uid){
        try{relative(relative);Path path=root.resolve(relative);secured(path.getParent(),uid,true);Files.createDirectory(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));secured(path,uid,true);}
        catch(Exception e){throw untrusted();}
    }
    private OpeningLocalProfileIssuer(){}
}
