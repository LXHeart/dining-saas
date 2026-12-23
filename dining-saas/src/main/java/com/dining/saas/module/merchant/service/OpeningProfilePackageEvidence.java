package com.dining.saas.module.merchant.service;

import java.io.StringReader;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import org.springframework.asm.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;

/** Fixed root approval plus actual package/build/test evidence. This object alone grants no lease. */
final class OpeningProfilePackageEvidence {
    static final String APPROVAL="approvals/profile-owned005.json",DATABASE="dining_saas_opening_owned005";
    static final String PROFILE_VERSION="PROFILE_OWNED_V1",TAIL_VERSION="PROFILE_CAPTURE_V1";
    static final String ISSUER="com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer";
    static final List<String> WRITE=List.of("OpeningProfileService.save");
    static final List<String> HISTORY=List.of("OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save");
    // env-trust-20261119 §2/§4.3/§4.4 acceptance constants. The acceptance approval never shares the PROFILE path.
    static final String ACCEPTANCE_APPROVAL="approvals/acceptance-owned901.json";
    static final String ACCEPTANCE_EVIDENCE="ACCEPTANCE_ROOT_APPROVAL_V1";
    static final String ACCEPTANCE_DECISION="D-ENV-ACC-01";
    static final String ACCEPTANCE_ACCOUNT="opening_acceptance901@127.0.0.1",ACCEPTANCE_USER="opening_acceptance901";
    static final String ACCEPTANCE_CAPABILITY="ACCEPTANCE_V1";
    private static final String SERVICE="com.dining.saas.module.merchant.service.";
    static final Set<String> REQUIRED=Set.of("com.dining.saas.OpeningProfileDeploymentGateTest",
            "com.dining.saas.OpeningProfileHistoryGateTest","com.dining.saas.OpeningProfileOwnerTest",
            "com.dining.saas.OpeningProfileOwnerBoundaryTest","com.dining.saas.OpeningProfileFlowTest",
            "com.dining.saas.OpeningCheckFlowTest","com.dining.saas.OpeningCapturedWriterTest",
            SERVICE+"OpeningLocalLauncherIdentityTest",SERVICE+"OpeningLocalLauncherTransportTest",
            SERVICE+"OpeningProfilePackageEvidenceTest",SERVICE+"OpeningProfileAuthorizationEvidenceTest",
            SERVICE+"OpeningProfileCustodyEvidenceTest",SERVICE+"OpeningProfileCoordinatorTest",SERVICE+"OpeningLocalProfileLoaderTest");
    /** Acceptance verification keeps the whole PROFILE list and adds the acceptance variant suites. */
    static final Set<String> ACCEPTANCE_REQUIRED=Set.of("com.dining.saas.OpeningProfileDeploymentGateTest",
            "com.dining.saas.OpeningProfileHistoryGateTest","com.dining.saas.OpeningProfileOwnerTest",
            "com.dining.saas.OpeningProfileOwnerBoundaryTest","com.dining.saas.OpeningProfileFlowTest",
            "com.dining.saas.OpeningCheckFlowTest","com.dining.saas.OpeningCapturedWriterTest",
            SERVICE+"OpeningLocalLauncherIdentityTest",SERVICE+"OpeningLocalLauncherTransportTest",
            SERVICE+"OpeningProfilePackageEvidenceTest",SERVICE+"OpeningProfileAuthorizationEvidenceTest",
            SERVICE+"OpeningProfileCustodyEvidenceTest",SERVICE+"OpeningProfileCoordinatorTest",SERVICE+"OpeningLocalProfileLoaderTest",
            SERVICE+"OpeningAcceptanceBootstrapProtocolTest",SERVICE+"OpeningAcceptancePackageEvidenceTest",
            SERVICE+"OpeningAcceptanceProfileLaunchTest",SERVICE+"OpeningAcceptanceCustodyOriginTest",SERVICE+"OpeningAcceptanceCustodyReissueTest");
    static final Map<String,Set<String>> REQUIRED_CASES=Map.of(
            "com.dining.saas.OpeningProfileDeploymentGateTest",Set.of("directSaveWithoutBootstrapRefusesBeforeAnyBusinessSql","missingHistoricalRequestStillRequiresDeploymentBeforeSql"),
            "com.dining.saas.OpeningProfileHistoryGateTest",Set.of("revokedWriteStillRecoversExistingKeyWithoutLocksSourcesOrWrites",
                    "historicalMissNeverCreatesNewIntentWhenWriteRevoked","revokedHistoryCannotBeReplacedByAnActiveWriteLease",
                    "replayPayloadConflictPrecedesRevokedWrite","currentTokenFailurePrecedesHistoryLeaseFailure","currentScopeFailurePrecedesHistoryLeaseFailure",
                    "historicalRecoveryDoesNotRequireNewWriteClock","leaseRevocationAfterAuditRollsBackAllBusinessRows","typedInputCannotSkipFullSyntaxChecks",
                    "identityChangeDuringHistoryReadIsRejected","newPrincipalAfterParentReadCannotAdoptAnotherActorsHistoricalRequest",
                    "historyCompletionCannotReplaceEntryPrincipal(String)[1]","historyCompletionCannotReplaceEntryPrincipal(String)[2]",
                    "historyCompletionCannotReplaceEntryPrincipal(String)[3]","committedWriteCannotReturnToAReplacementPrincipal","rollbackRecoveryCannotAdoptAReplacementPrincipal"));
    static final List<String> FIXTURE_INPUTS=List.of("dining-saas/src/test/java/com/dining/saas/OpeningWriterW3Test.java",
            "dining-saas/src/test/java/com/dining/saas/OpeningWriterW1aTest.java",
            "dining-saas/src/test/java/com/dining/saas/module/merchant/service/OpeningProfileSyntheticLaunch.java",
            "dining-saas/src/test/java/com/dining/saas/FixtureActors.java",
            "dining-saas/src/test/python/test_opening_local_launcher.py","dining-saas/scripts/opening-local-launcher.py",
            "dining-saas/src/test/python/test_opening_profile_coordinator.py","dining-saas/scripts/opening-profile-coordinator.py");
    record Approval(int version,String evidenceType,String cycleId,String decisionId,String ownerUid,
            OpeningCoverageDiagnosticOwner.Target target,LocalHost localHost,String originManifestHash,
            String coordinatorHash,String launcherHash,String issuerClass,String verifierClass,Map<String,String> entityHashes,Map<String,String> allowedOtherProcesses,
            ArtifactRef packageEvidence,ArtifactRef runtimeManifest,ArtifactRef resolvedConfig,
            ArtifactRef buildManifest,ArtifactRef verificationManifest,ArtifactRef decisionEvidence,ArtifactRef custodyEvidence,
            long approvedAt,long expiresAt) {Approval{entityHashes=ordered(entityHashes);allowedOtherProcesses=ordered(allowedOtherProcesses);}}
    record PackageBody(int version,String evidenceType,String cycleId,String jarHash,String runtimeManifestHash,
            String coreHash,String buildInputsHash,String verificationManifestHash,String profileCapability,
            String sourceTailVersion,int receiptContractVersion,List<String> writeEntries,List<String> historyEntries,long reviewedAt){
        PackageBody{writeEntries=List.copyOf(writeEntries);historyEntries=List.copyOf(historyEntries);}
    }
    record Build(int version,String evidenceType,String cycleId,String jarHash,ArtifactRef sourceInputs,
            List<String> command,ArtifactRef output,long startedAt,long completedAt,int exitCode){Build{command=List.copyOf(command);}}
    record Batch(ArtifactRef results,ArtifactRef sourceInputs,List<ArtifactRef> suites){Batch{suites=List.copyOf(suites);}}
    record Verification(int version,String evidenceType,String cycleId,List<Batch> batches){Verification{batches=List.copyOf(batches);}}
    record Suite(String name,String tests,String failures,String errors,String skipped) {}
    record Results(String at,int exitCode,boolean compilationFailure,List<Suite> suites,List<String> missingFreshXml,
            int sourceFiles,int cases,String boundary){Results{suites=List.copyOf(suites);missingFreshXml=List.copyOf(missingFreshXml);}}

    static final class VerifiedProfilePackage {
        final Approval approval;final PackageBody body;final RuntimeCapabilityManifest manifest;final ResolvedConfig config;
        final JarBinding jar;final Map<String,ReadFile> files;
        final FrozenFiles frozen;
        private VerifiedProfilePackage(Approval a,PackageBody b,RuntimeCapabilityManifest m,ResolvedConfig c,JarBinding j,Map<String,ReadFile> f){
            approval=a;body=b;manifest=m;config=c;jar=j;files=Collections.unmodifiableMap(new LinkedHashMap<>(f));
            var all=new ArrayList<FrozenFile>();all.add(j.file());files.values().forEach(file->all.add(file.file()));
            frozen=freezeFiles(all,a.ownerUid);
        }
        boolean unchanged(){return frozen.unchanged();}
    }
    /** Neither the caller nor a permit chooses the approval path or root. A currently valid PROFILE approval
     * always dominates; the acceptance approval is only consulted when no PROFILE approval validates. */
    static VerifiedProfilePackage read(long now){
        String uid=Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());
        try{return readAt(OpeningLocalLauncherIdentity.ROOT,uid,now,APPROVAL);}
        catch(RuntimeException profileUnavailable){return readAt(OpeningLocalLauncherIdentity.ROOT,uid,now,ACCEPTANCE_APPROVAL);}
    }
    private static VerifiedProfilePackage readAt(Path root,String uid,long now){
        return readAt(root,uid,now,APPROVAL);
    }
    private static VerifiedProfilePackage readAt(Path root,String uid,long now,String approvalPath){
        try{
            var files=new LinkedHashMap<String,ReadFile>();
            var approvalFile=readExpected(root,approvalPath,digest(resolve(root,approvalPath,uid)),uid);files.put(approvalPath,approvalFile);
            var a=exact(approvalFile.text(),Approval.class);validateApproval(a,uid,now);
            boolean acceptance=ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
            var b=exact(read(root,a.packageEvidence,uid,files),PackageBody.class);
            var manifest=parse(read(root,a.runtimeManifest,uid,files),RuntimeCapabilityManifest.class);
            var config=parse(read(root,a.resolvedConfig,uid,files),ResolvedConfig.class);
            var jar=jar(root,"packages/"+b.jarHash+".jar",uid,b.jarHash);
            validatePackage(a,b,manifest,config,jar.core(),now);
            var build=exact(read(root,a.buildManifest,uid,files),Build.class);
            var inputs=inputManifest(read(root,build.sourceInputs,uid,files));
            validateBuild(build,b,inputs,read(root,build.output,uid,files));
            jarInputs(jar,a,inputs);
            var verification=exact(read(root,a.verificationManifest,uid,files),Verification.class);
            check(verification.version==1&&verification.evidenceType.equals("PROFILE_VERIFICATION_V1")
                    &&verification.cycleId.equals(a.cycleId())
                    &&!verification.batches.isEmpty()&&verification.batches.size()<=16);
            var passed=new HashSet<String>();var testedCases=new HashMap<String,Set<String>>();Map<String,String> firstTestInputs=null;
            for(var batch:verification.batches){
                packageRefs(batch.results,batch.sourceInputs);batch.suites.forEach(r->packageRefs(r));
                var result=exact(read(root,batch.results,uid,files),Results.class);
                var testedInputs=inputManifest(read(root,batch.sourceInputs,uid,files));
                var testedProduction=new TreeMap<String,String>();testedInputs.forEach((path,h)->{if(path.equals("dining-saas/pom.xml")||path.startsWith("dining-saas/src/main/"))testedProduction.put(path,h);});
                check(inputs.equals(testedProduction));
                if(firstTestInputs==null)firstTestInputs=testedInputs;else check(firstTestInputs.equals(testedInputs));
                for(String name:acceptance?ACCEPTANCE_REQUIRED:REQUIRED)check(testedInputs.containsKey("dining-saas/src/test/java/"+name.replace('.','/')+".java"));
                check(testedInputs.keySet().containsAll(FIXTURE_INPUTS)
                        &&testedInputs.get("dining-saas/scripts/opening-local-launcher.py").equals(a.launcherHash)
                        &&testedInputs.get("dining-saas/scripts/opening-profile-coordinator.py").equals(a.coordinatorHash));
                check(result.exitCode==0&&!result.compilationFailure&&result.missingFreshXml.isEmpty()
                        &&result.sourceFiles==testedInputs.size()&&result.cases>0&&result.suites.size()==batch.suites.size());
                long completed=java.time.OffsetDateTime.parse(result.at).toInstant().toEpochMilli();
                check(completed<=b.reviewedAt&&completed<=a.approvedAt);
                var declared=new LinkedHashMap<String,Suite>();int cases=0;
                for(var suite:result.suites){check(declared.put(suite.name,suite)==null);validSuite(suite);cases=Math.addExact(cases,Integer.parseInt(suite.tests));}
                check(cases==result.cases);var observed=new HashSet<String>();
                for(var xml:batch.suites){var parsed=parsedSuite(read(root,xml,uid,files));var suite=parsed.suite;
                    check(suite.equals(declared.get(suite.name))&&observed.add(suite.name));passed.add(suite.name);
                    testedCases.computeIfAbsent(suite.name,k->new HashSet<>()).addAll(parsed.cases);}
                check(observed.equals(declared.keySet()));
            }
            check(passed.containsAll(acceptance?ACCEPTANCE_REQUIRED:REQUIRED));
            REQUIRED_CASES.forEach((name,cases)->check(testedCases.getOrDefault(name,Set.of()).containsAll(cases)));
            String decision=read(root,a.decisionEvidence,uid,files);
            if(acceptance)check(decision.contains(ACCEPTANCE_DECISION));
            else check(decision.contains("D-SAAS-DEV-001")&&decision.contains("D-SAAS-DEV-NEXT004-PROFILE-CONTINUITY"));
            var result=new VerifiedProfilePackage(a,b,manifest,config,jar,files);
            check(result.unchanged());return result;
        }catch(Exception e){throw untrusted();}
    }
    static void validateApproval(Approval a,String uid,long now){
        if(a!=null&&ACCEPTANCE_EVIDENCE.equals(a.evidenceType())){
            check(a.version==1&&a.cycleId.equals(ACCEPTANCE_CYCLE)
                    &&a.decisionId.equals(ACCEPTANCE_DECISION)&&a.ownerUid.equals(uid));
            target(a.target);host(a.localHost);check(a.target.database().equals(ACCEPTANCE_DATABASE)&&a.target.account().equals(ACCEPTANCE_ACCOUNT)
                    &&a.localHost.ownerUid().equals(uid));
        }else {
            check(a!=null&&a.version==1&&a.evidenceType.equals("PROFILE_ROOT_APPROVAL_V1")&&a.cycleId.equals(CYCLE)
                    &&a.decisionId.equals("D-SAAS-DEV-001")&&a.ownerUid.equals(uid));
            target(a.target);host(a.localHost);check(a.target.database().equals(DATABASE)&&a.localHost.ownerUid().equals(uid));
        }
        for(var h:List.of(a.originManifestHash,a.coordinatorHash,a.launcherHash))sha(h);
        check(a.launcherHash.equals(OpeningLocalLauncherIdentity.ISSUER_HASH)&&a.issuerClass.equals(ISSUER)
                &&a.verifierClass.equals(OpeningProfilePackageEvidence.class.getName()));
        check(a.entityHashes.keySet().equals(Set.of(a.issuerClass,a.verifierClass)));a.entityHashes.values().forEach(OpeningCoverageCodec::sha);
        check(a.allowedOtherProcesses.size()<=128);a.allowedOtherProcesses.forEach((pid,path)->{decimal(pid,false);absolute(path);});
        for(var ref:List.of(a.packageEvidence,a.runtimeManifest,a.resolvedConfig,a.buildManifest,a.verificationManifest)){
            artifact(ref);check(ref.kind().equals("PACKAGE"));
        }
        artifact(a.decisionEvidence);check(a.decisionEvidence.kind().equals("AUTHORIZATION"));
        artifact(a.custodyEvidence);check(a.custodyEvidence.kind().equals("CUSTODY"));
        timestamp(a.approvedAt);timestamp(a.expiresAt);timestamp(now);
        check(a.approvedAt<=now&&now<a.expiresAt&&a.expiresAt-a.approvedAt<=3_600_000L);
    }
    static void validatePackage(Approval a,PackageBody b,RuntimeCapabilityManifest m,ResolvedConfig c,RuntimeCapabilityCore core,long now){
        boolean acceptance=a!=null&&ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
        check(b!=null&&b.version==1&&b.evidenceType.equals("PROFILE_PACKAGE_V1")&&b.cycleId.equals(acceptance?ACCEPTANCE_CYCLE:CYCLE));
        for(var h:List.of(b.jarHash,b.runtimeManifestHash,b.coreHash,b.buildInputsHash,b.verificationManifestHash))sha(h);
        validate(m);validate(core);validate(c);
        check(b.jarHash.equals(m.buildHash())&&b.runtimeManifestHash.equals(hash(encode(m)))&&b.runtimeManifestHash.equals(a.runtimeManifest.sha256())
                &&b.coreHash.equals(hash(encode(core)))&&core.equals(m.core())&&b.verificationManifestHash.equals(a.verificationManifest.sha256())
                &&b.receiptContractVersion==1&&b.profileCapability.equals(PROFILE_VERSION)&&b.sourceTailVersion.equals(TAIL_VERSION)
                &&core.writerCapabilities().get("PROFILE").equals(PROFILE_VERSION)&&core.sourceTailVersion().equals(TAIL_VERSION));
        if(acceptance){
            // architecture.md §4.3/§4.4: exact acceptance capability mapping plus the exact §4.3 variant config set.
            check(b.writeEntries.equals(ACCEPTANCE_WRITE)&&b.historyEntries.equals(ACCEPTANCE_HISTORY)&&core.entryGates().equals(ACCEPTANCE_ENTRY_GATES));
            var expected=new LinkedHashMap<String,String>();for(String writer:WRITERS)expected.put(writer,writer.equals("PROFILE")?PROFILE_VERSION:writer.equals("W2_MAINTENANCE")?"UNAVAILABLE":ACCEPTANCE_CAPABILITY);
            check(core.writerCapabilities().equals(expected));
            boolean full=c.checkMaterialEnabled();
            check(c.profileEnabled()&&c.operationMode().equals("NEW_INTENTS")&&!c.coverageSchemaEnabled()&&!c.coverageControlEnabled()
                    &&c.writerFlags().get("W1A")==full&&c.writerFlags().get("W1B")==full&&c.writerFlags().get("W1C")==full
                    &&c.writerFlags().get("W2")==full&&c.writerFlags().get("W3")==full
                    &&b.reviewedAt<=a.approvedAt&&b.reviewedAt<=now);
        }else {
            check(b.writeEntries.equals(WRITE)&&b.historyEntries.equals(HISTORY)&&core.entryGates().equals(HISTORY));
            for(var capability:core.writerCapabilities().entrySet())if(!capability.getKey().equals("PROFILE"))check(capability.getValue().equals("UNAVAILABLE"));
            check(c.profileEnabled()&&!c.checkMaterialEnabled()&&c.writerFlags().values().stream().noneMatch(Boolean::booleanValue)
                    &&c.operationMode().equals("NEW_INTENTS")&&b.reviewedAt<=a.approvedAt&&b.reviewedAt<=now);
        }
        timestamp(b.reviewedAt);
    }
    static void validateBuild(Build build,PackageBody body,Map<String,String> inputs,String output){
        packageRefs(build.sourceInputs,build.output);
        check(build.version==1&&build.evidenceType.equals("PROFILE_BUILD_V1")&&build.cycleId.equals(body.cycleId())
                &&build.jarHash.equals(body.jarHash)&&build.sourceInputs.sha256().equals(body.buildInputsHash)
                &&build.exitCode==0&&build.command.equals(List.of("mvn","-f","dining-saas/pom.xml","-DskipTests","package"))
                &&build.startedAt>=0&&build.completedAt>=build.startedAt&&build.completedAt<=body.reviewedAt
                &&output.contains("[INFO] BUILD SUCCESS")&&!output.contains("[INFO] BUILD FAILURE"));
        check(inputs.containsKey("dining-saas/pom.xml")&&inputs.containsKey("dining-saas/src/main/resources/opening-runtime-capabilities.json")
                &&inputs.containsKey("dining-saas/src/main/java/com/dining/saas/module/merchant/service/OpeningProfileService.java"));
        for(String path:inputs.keySet())check(path.equals("dining-saas/pom.xml")||path.startsWith("dining-saas/src/main/"));
    }
    /** Output/source completeness and resource bytes supplement the original build log and root approval. */
    private static void jarInputs(JarBinding binding,Approval approval,Map<String,String> inputs){
        try(var jar=new JarFile(binding.file().path().toFile(),true)){
            var expected=new TreeSet<String>();expected.add("dining-saas/pom.xml");var entities=new HashMap<String,String>();
            var entries=jar.entries();
            while(entries.hasMoreElements()){
                var entry=entries.nextElement();if(entry.isDirectory()||!entry.getName().startsWith("BOOT-INF/classes/"))continue;
                String relative=entry.getName().substring("BOOT-INF/classes/".length());relative(relative);
                check(entry.getSize()>=0&&entry.getSize()<=MAX_BYTES);byte[] raw;
                try(var in=jar.getInputStream(entry)){raw=in.readNBytes(MAX_BYTES+1);}check(raw.length==entry.getSize()&&raw.length<=MAX_BYTES);
                if(relative.endsWith(".class")){
                    var reader=new ClassReader(raw);check(relative.equals(reader.getClassName()+".class"));var source=new String[1];
                    reader.accept(new ClassVisitor(Opcodes.ASM9){@Override public void visitSource(String name,String debug){check(source[0]==null);source[0]=name;}},ClassReader.SKIP_CODE|ClassReader.SKIP_FRAMES);
                    check(source[0]!=null&&source[0].matches("[A-Za-z_$][A-Za-z0-9_$]*\\.java"));
                    int slash=relative.lastIndexOf('/');expected.add("dining-saas/src/main/java/"+relative.substring(0,slash+1)+source[0]);
                    String name=reader.getClassName().replace('/','.');if(approval.entityHashes.containsKey(name))entities.put(name,OpeningLocalBootstrapFiles.digest(raw));
                }else{
                    String path="dining-saas/src/main/resources/"+relative;expected.add(path);check(OpeningLocalBootstrapFiles.digest(raw).equals(inputs.get(path)));
                }
            }
            check(expected.equals(inputs.keySet())&&entities.equals(approval.entityHashes));
        }catch(Exception e){throw untrusted();}
    }
    private static void packageRefs(ArtifactRef... refs){for(var ref:refs){artifact(ref);check(ref.kind().equals("PACKAGE"));}}
    static Map<String,String> inputManifest(String raw){
        try{
            var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(raw);check(tree.isObject()&&tree.size()>0&&tree.size()<=8192);
            var result=new LinkedHashMap<String,String>();var fields=tree.fields();String last=null;
            while(fields.hasNext()){var e=fields.next();relative(e.getKey());check(e.getValue().isTextual());sha(e.getValue().textValue());
                check(last==null||last.compareTo(e.getKey())<0);last=e.getKey();result.put(e.getKey(),e.getValue().textValue());}
            check(raw.equals(encode(result)));return Collections.unmodifiableMap(result);
        }catch(Exception e){throw untrusted();}
    }
    record ParsedSuite(Suite suite,Set<String> cases){}
    static Suite suite(String raw){return parsedSuite(raw).suite;}
    private static ParsedSuite parsedSuite(String raw){
        try{
            var factory=DocumentBuilderFactory.newInstance();factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            var root=factory.newDocumentBuilder().parse(new InputSource(new StringReader(raw))).getDocumentElement();check(root.getTagName().equals("testsuite"));
            check(root.getElementsByTagName("failure").getLength()==0&&root.getElementsByTagName("error").getLength()==0&&root.getElementsByTagName("skipped").getLength()==0);
            var suite=new Suite(root.getAttribute("name"),root.getAttribute("tests"),root.getAttribute("failures"),root.getAttribute("errors"),root.getAttribute("skipped"));validSuite(suite);
            var cases=root.getElementsByTagName("testcase");check(cases.getLength()==Integer.parseInt(suite.tests));var names=new HashSet<String>();
            for(int i=0;i<cases.getLength();i++){
                var test=(org.w3c.dom.Element)cases.item(i);check(test.getParentNode()==root&&test.getAttribute("classname").equals(suite.name)
                        &&!test.getAttribute("name").isBlank()&&names.add(test.getAttribute("name"))
                        &&test.getElementsByTagName("failure").getLength()==0&&test.getElementsByTagName("error").getLength()==0&&test.getElementsByTagName("skipped").getLength()==0);
            }
            return new ParsedSuite(suite,Set.copyOf(names));
        }catch(Exception e){throw untrusted();}
    }
    private static void validSuite(Suite s){check(s.name!=null&&s.name.startsWith("com.dining.saas.")&&s.tests.matches("[1-9][0-9]{0,5}")
            &&s.failures.equals("0")&&s.errors.equals("0")&&s.skipped.equals("0"));}
    private static String read(Path root,ArtifactRef ref,String uid,Map<String,ReadFile> files){
        artifact(ref);var value=OpeningLocalBootstrapFiles.read(root,ref,uid);var old=files.putIfAbsent(ref.relativePath(),value);check(old==null||old.equals(value));return value.text();
    }
    static <T>T exact(String raw,Class<T> type){
        try{check(raw!=null&&raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=MAX_BYTES);var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(raw);check(tree.isObject());
            var value=JSON.treeToValue(tree,type);check(raw.equals(encode(value)));return value;
        }catch(Exception e){throw untrusted();}
    }
    private OpeningProfilePackageEvidence(){}
}
