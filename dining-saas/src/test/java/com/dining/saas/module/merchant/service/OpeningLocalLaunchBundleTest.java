package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static org.junit.jupiter.api.Assertions.*;

/** SYNTHETIC_TEST_ONLY records and non-executable JAR. Bundle integrity does not prove evidence truth or issue a lease. */
class OpeningLocalLaunchBundleTest {
    @TempDir Path temp;
    final class Fixture {
        final Path root;final String uid,jarHash,historyId="00000000-0000-0000-0000-000000000003";
        final String launch="launches/"+LAUNCH+"/";
        final RuntimeCapabilityManifest manifest;final ResolvedConfig config;final OwnedLegacyRecord owned;final HistoryReadRecord historical;
        LocalLaunchPermit write,history;OpeningLocalLaunchInput input;OpeningLocalLaunchInput.Issued issuance;
        Fixture(String mode)throws Exception{
            root=temp.toRealPath();uid=Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());
            for(String path:List.of("","packages","records","evidence","launches","launches/"+LAUNCH)){
                Files.createDirectories(root.resolve(path));Files.setPosixFilePermissions(root.resolve(path),PosixFilePermissions.fromString("rwx------"));
            }
            var jars=new OpeningLocalBootstrapFilesTest();jars.root=root;jars.jarFile("fixture.jar",true,MAIN,encode(core()));
            jarHash=OpeningLocalBootstrapFiles.digest(root.resolve("fixture.jar"));Files.move(root.resolve("fixture.jar"),root.resolve("packages/"+jarHash+".jar"));
            var c=core();manifest=new RuntimeCapabilityManifest(jarHash,c.protocolFingerprint(),c.sourceTailVersion(),c.coverageReaderVersion(),c.writerCapabilities(),c.entryGates());
            var cfg=OpeningLocalBootstrapProtocolTest.config();config=new ResolvedConfig(false,false,false,false,cfg.writerFlags(),mode.equals("history")?"READ_REPLAY_ONLY":"NEW_INTENTS");
            var refs=new ArrayList<ArtifactRef>();
            for(String kind:List.of("AUTHORIZATION","CREATION","CUSTODY","PACKAGE")){
                String raw="{\"SYNTHETIC_TEST_ONLY\":\""+kind+"\"}",path="evidence/"+kind.toLowerCase(Locale.ROOT)+".json";save(path,raw);
                refs.add(new ArtifactRef(path,hash(raw),raw.getBytes(StandardCharsets.UTF_8).length,kind));
            }
            refs.sort(Comparator.comparing(ArtifactRef::relativePath));String origin=refs.stream().filter(r->r.kind().equals("CREATION")).findFirst().orElseThrow().sha256();
            var executable=new ExecutableBinding("JAR",MAIN,jarHash);var host=new LocalHost(ID,uid,CYCLE_ROOT,"123",NOW-100000);
            owned=new OwnedLegacyRecord(1,CYCLE,ID,"D-SAAS-DEV-001",uid,ID,target(),new Provenance("OWNED_CREATION",origin,List.of(origin),"OWNED_NEVER_REGISTERED_LOCAL"),List.of(executable),refs,"ELIGIBLE_LOCAL",NOW-1000);
            historical=new HistoryReadRecord(1,CYCLE,historyId,"D-SAAS-DEV-001",uid,ID,target(),executable,List.of("ShopResourceService.create"),refs,"ELIGIBLE_READONLY",NOW-1000);
            if(!mode.equals("history"))write=new LocalLaunchPermit(1,CYCLE,ID,LAUNCH,"LOCAL_LEGACY_WRITE","LEGACY_UNREGISTERED",target(),host,hash(encode(owned)),refs.get(0).sha256(),executable,hash(encode(manifest)),hash(encode(config)),mode.equals("write")?List.of("PlatformMerchantService.onboard"):ENTRIES,NOW,NOW+600000,ISSUER);
            if(!mode.equals("write"))history=new LocalLaunchPermit(1,CYCLE,historyId,LAUNCH,"LOCAL_HISTORY_READ",null,target(),host,null,hash(encode(historical)),executable,hash(encode(manifest)),hash(encode(config)),historical.entryScope(),NOW,NOW+600000,ISSUER);
            save(launch+"runtime-manifest.json",encode(manifest));save(launch+"resolved-config.json",encode(config));save("records/"+ID+".json",encode(owned));save("records/"+historyId+".json",encode(historical));reissue();
        }
        void save(String path,String raw)throws Exception{Files.writeString(root.resolve(path),raw);Files.setPosixFilePermissions(root.resolve(path),PosixFilePermissions.fromString("rw-------"));}
        void reissue()throws Exception{
            if(write!=null)save(launch+"write-permit.json",encode(write));if(history!=null)save(launch+"history-permit.json",encode(history));
            issuance=new OpeningLocalLaunchInput.Issued(1,LAUNCH,"ISSUED","101",NOW-1000,write==null?null:hash(encode(write)),history==null?null:hash(encode(history)),NOW);
            save(launch+"issuance.json",encode(issuance));
            input=new OpeningLocalLaunchInput(1,CYCLE,LAUNCH,root.toString(),"packages/"+jarHash+".jar",write==null?null:ID,history==null?null:historyId,
                    issuance.writePermitHash(),issuance.historyPermitHash(),hash(encode(manifest)),hash(encode(issuance)));
        }
        OpeningLocalLaunchBundle read(){return OpeningLocalLaunchBundle.read(encode(input),hash(encode(input)),LAUNCH,uid,config,false,false,NOW);}
    }
    @ParameterizedTest @ValueSource(strings={"both","write","history"})
    void bindsAllPresentFilesButCannotGrantCreationOrRuntimeAuthority(String mode)throws Exception{
        var f=new Fixture(mode);var bundle=f.read();assertNull(bundle.creation);assertTrue(bundle.unchanged(f.uid));
        assertEquals(f.jarHash,bundle.jar.file().sha256());assertEquals(f.write,bundle.writePermit);assertEquals(f.history,bundle.historyPermit);
        assertThrows(UnsupportedOperationException.class,()->bundle.files.clear());
        assertFalse(Files.exists(f.root.resolve(f.launch+"consumed.json")),"reading a bundle cannot consume a launch");
    }
    @ParameterizedTest @ValueSource(strings={"write-permit","history-permit","runtime-manifest","resolved-config","issuance","write-record","history-record","evidence","jar"})
    void changesToEveryDependencyFailInitialReadAndInvalidateExistingSnapshot(String item)throws Exception{
        var f=new Fixture("both");var bundle=f.read();String path=switch(item){
            case "write-record"->"records/"+ID+".json";case "history-record"->"records/"+f.historyId+".json";
            case "evidence"->"evidence/custody.json";case "jar"->"packages/"+f.jarHash+".jar";
            default->f.launch+item+".json";
        };
        Files.writeString(f.root.resolve(path)," ",StandardOpenOption.APPEND);assertFalse(bundle.unchanged(f.uid));rejected(f::read);
    }
    @ParameterizedTest @ValueSource(strings={"root","jar-path","write-pair","history-pair","same-record","same-permit","no-purpose","unknown","missing","duplicate"})
    void canonicalInputCannotRedirectFilesOrInventMissingPurpose(String kind)throws Exception{
        var f=new Fixture("both");var n=tree(f.input);String raw=encode(n);
        raw=switch(kind){
            case "root"->encode(n.put("controlRoot",f.root+"/.."));
            case "jar-path"->encode(n.put("jarRelativePath","other.jar"));
            case "write-pair"->encode(n.putNull("writeRecordId"));case "history-pair"->encode(n.putNull("historyPermitHash"));
            case "same-record"->encode(n.put("historyRecordId",ID));case "same-permit"->encode(n.put("historyPermitHash",f.input.writePermitHash()));
            case "no-purpose"->encode(n.putNull("writeRecordId").putNull("writePermitHash").putNull("historyRecordId").putNull("historyPermitHash"));
            case "unknown"->encode(n.put("legacy",true));case "missing"->{n.remove("issuanceHash");yield encode(n);}
            default->raw.replace("\"version\":1","\"version\":1,\"version\":1");
        };String changed=raw;rejected(()->parse(changed,OpeningLocalLaunchInput.class));
    }
    @ParameterizedTest @ValueSource(strings={"input-hash","launch","uid","configuration","rehearsal-write","late"})
    void expectedRuntimeInputsCannotBeReplacedByBundleClaims(String item)throws Exception{
        var f=new Fixture("both");String digest=hash(encode(f.input)),launchId=LAUNCH,uid=f.uid;var cfg=f.config;boolean rehearsal=false;long now=NOW;
        switch(item){case "input-hash"->digest="7".repeat(64);case "launch"->launchId=ID;case "uid"->uid=f.uid.equals("0")?"1":"0";case "configuration"->cfg=OpeningLocalBootstrapProtocolTest.config(1);case "rehearsal-write"->rehearsal=true;default->now=NOW+60001;}
        String h=digest,l=launchId,u=uid;var c=cfg;boolean r=rehearsal;long at=now;
        rejected(()->OpeningLocalLaunchBundle.read(encode(f.input),h,l,u,c,false,r,at));
    }
    @Test void issuingParentMustBeCheckedAgainstActualRuntimeAgain()throws Exception{
        var f=new Fixture("both");f.read();OpeningLocalLaunchInput.issued(f.input,f.issuance,"101",NOW-1000,NOW);
        rejected(()->OpeningLocalLaunchInput.issued(f.input,f.issuance,"102",NOW-1000,NOW));
        rejected(()->OpeningLocalLaunchInput.issued(f.input,f.issuance,"101",NOW-1001,NOW));
    }
    @ParameterizedTest @ValueSource(strings={"issuer","target","host","purpose","launch","manifest","config"})
    void independentlyHashedPermitsMustStillDescribeOneLaunch(String kind)throws Exception{
        var f=new Fixture("both");var n=tree(f.history);
        switch(kind){case "issuer"->n.put("issuerArtifactHash","7".repeat(64));case "target"->((com.fasterxml.jackson.databind.node.ObjectNode)n.get("target")).put("database","other");
            case "host"->((com.fasterxml.jackson.databind.node.ObjectNode)n.get("localHost")).put("serverPid","124");case "purpose"->n.put("purpose","LOCAL_LEGACY_WRITE");case "launch"->n.put("launchId",ID);case "manifest"->n.put("runtimeManifestHash","7".repeat(64));default->n.put("configHash","7".repeat(64));}
        f.history=JSON.treeToValue(n,LocalLaunchPermit.class);f.reissue();rejected(f::read);
    }
    @Test void writeScopeWithRequestKeysRequiresItsIndependentHistoryPermit()throws Exception{
        var f=new Fixture("both");f.history=null;f.reissue();rejected(f::read);
    }
    @Test void historyOnlyRequiresExplicitReadReplayConfiguration()throws Exception{
        var f=new Fixture("both");f.write=null;f.reissue();rejected(f::read);
    }
}
