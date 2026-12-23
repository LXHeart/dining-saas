package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidence.*;

/** SYNTHETIC_TEST_ONLY: the shared temporary package fixture is not executable and grants no runtime capability. */
class OpeningProfileAuthorizationEvidenceTest {
    @TempDir Path temporary;
    OpeningProfilePackageEvidenceTest fixture;
    VerifiedProfilePackage approved;
    static final String LAUNCH="12345678-1234-1234-1234-123456789abc";
    @BeforeEach void prepare()throws Exception{
        fixture=new OpeningProfilePackageEvidenceTest();fixture.temporary=temporary;fixture.fixture();approved=fixture.readFixture();
    }
    Authorization body(String purpose){
        var a=approved.approval;
        return new Authorization(1,"PROFILE_LOCAL_AUTH_V1",CYCLE,a.decisionId(),a.decisionEvidence().sha256(),a.originManifestHash(),
                a.target(),a.ownerUid(),a.localHost().hostRecordId(),a.packageEvidence().sha256(),purpose,LAUNCH,
                purpose.equals(WRITE_PURPOSE)?WRITE:HISTORY,"PROFILE_SAVE",1,3500,60000);
    }
    ArtifactRef put(String purpose,String raw)throws Exception{return fixture.put(path(LAUNCH,purpose),raw,"AUTHORIZATION");}
    LocalLaunchPermit permit(VerifiedProfileAuthorization auth){
        var b=auth.body;boolean write=b.purpose().equals(WRITE_PURPOSE);
        return new LocalLaunchPermit(1,CYCLE,"12345678-1234-1234-1234-123456789abd",LAUNCH,b.purpose(),write?"LEGACY_UNREGISTERED":null,
                b.target(),approved.approval.localHost(),write?"a".repeat(64):null,write?auth.reference.sha256():"b".repeat(64),
                new ExecutableBinding("JAR",MAIN,approved.body.jarHash()),approved.body.runtimeManifestHash(),approved.approval.resolvedConfig().sha256(),
                b.entryScope(),b.issuedAt(),b.expiresAt(),approved.approval.launcherHash());
    }
    @Test void purposesAreVerifiedIndependentlyAndCannotSubstituteForEachOther()throws Exception{
        var wr=put(WRITE_PURPOSE,encode(body(WRITE_PURPOSE)));var hr=put(HISTORY_PURPOSE,encode(body(HISTORY_PURPOSE)));
        var w=read(approved,wr,WRITE_PURPOSE,LAUNCH,4000);var h=read(approved,hr,HISTORY_PURPOSE,LAUNCH,4000);
        assertNotEquals(w.reference.sha256(),h.reference.sha256());w.match(permit(w));h.match(permit(h));
        assertThrows(BizException.class,()->read(approved,wr,HISTORY_PURPOSE,LAUNCH,4000));
        assertThrows(BizException.class,()->read(approved,hr,WRITE_PURPOSE,LAUNCH,4000));
        assertThrows(BizException.class,()->w.match(permit(h)));assertThrows(BizException.class,()->h.match(permit(w)));
        put(WRITE_PURPOSE,encode(body(HISTORY_PURPOSE)));assertFalse(w.unchanged());assertTrue(h.unchanged());
    }
    @ParameterizedTest @ValueSource(strings={"version","type","cycle","decision","decision-evidence","origin","target","uid","host","package","purpose","launch","scope","operation","receipt","before-approval","future","expired","past-approval","unknown","coercion"})
    void rejectsBroaderStaleOrUnrelatedAuthorization(String fault)throws Exception{
        var value=(ObjectNode)JSON.valueToTree(body(WRITE_PURPOSE));
        switch(fault){
            case "version"->value.put("version",2);case "type"->value.put("evidenceType","APPROVED");case "cycle"->value.put("cycleId","OTHER");
            case "decision"->value.put("decisionId","OTHER");case "decision-evidence"->value.put("decisionEvidenceHash","f".repeat(64));
            case "origin"->value.put("originManifestHash","f".repeat(64));case "target"->((ObjectNode)value.get("target")).put("account","other@localhost");
            case "uid"->value.put("ownerUid","9999");case "host"->value.put("hostRecordId","12345678-1234-1234-1234-123456789abe");
            case "package"->value.put("packageEvidenceHash","f".repeat(64));case "purpose"->value.put("purpose",HISTORY_PURPOSE);
            case "launch"->value.put("launchId","12345678-1234-1234-1234-123456789abe");case "scope"->value.set("entryScope",JSON.valueToTree(HISTORY));
            case "operation"->value.put("operation","CHECK_RUN");case "receipt"->value.put("receiptContractVersion",2);
            case "before-approval"->value.put("issuedAt",2999);case "future"->value.put("issuedAt",4001);case "expired"->value.put("expiresAt",4000);
            case "past-approval"->value.put("expiresAt",60001);case "coercion"->value.put("version","1");default->value.put("approved",true);
        }
        var ref=put(WRITE_PURPOSE,encode(value));assertThrows(BizException.class,()->read(approved,ref,WRITE_PURPOSE,LAUNCH,4000));
    }
    @Test void missingPurposeFileCannotBeDerivedFromOtherPurpose()throws Exception{
        var ref=put(WRITE_PURPOSE,encode(body(WRITE_PURPOSE)));
        read(approved,ref,WRITE_PURPOSE,LAUNCH,4000);
        var absent=new ArtifactRef(path(LAUNCH,HISTORY_PURPOSE),hash(encode(body(HISTORY_PURPOSE))),encode(body(HISTORY_PURPOSE)).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,"AUTHORIZATION");
        assertThrows(BizException.class,()->read(approved,absent,HISTORY_PURPOSE,LAUNCH,4000));
    }
    @Test void changedRootApprovalRevokesNewAuthorizationReads()throws Exception{
        var ref=put(WRITE_PURPOSE,encode(body(WRITE_PURPOSE)));
        var already=read(approved,ref,WRITE_PURPOSE,LAUNCH,4000);
        fixture.put(APPROVAL,"{}","AUTHORIZATION");assertFalse(already.unchanged());assertThrows(BizException.class,()->read(approved,ref,WRITE_PURPOSE,LAUNCH,4000));
    }
    @Test void artifactKindAndLocationMustBeExact()throws Exception{
        var ref=put(WRITE_PURPOSE,encode(body(WRITE_PURPOSE)));
        assertThrows(BizException.class,()->read(approved,new ArtifactRef(ref.relativePath(),ref.sha256(),ref.bytes(),"PACKAGE"),WRITE_PURPOSE,LAUNCH,4000));
        var alias=fixture.put("authorizations/copied.json",encode(body(WRITE_PURPOSE)),"AUTHORIZATION");
        assertThrows(BizException.class,()->read(approved,alias,WRITE_PURPOSE,LAUNCH,4000));
    }
    @Test void permitCannotChangeScopeExpiryOrBodyLink()throws Exception{
        var w=read(approved,put(WRITE_PURPOSE,encode(body(WRITE_PURPOSE))),WRITE_PURPOSE,LAUNCH,4000);
        for(String field:List.of("entryScope","expiresAt","authorizationRefHash","configHash","executable")){
            var p=(ObjectNode)JSON.valueToTree(permit(w));
            if(field.equals("entryScope"))p.set(field,JSON.valueToTree(HISTORY));
            else if(field.equals("expiresAt"))p.put(field,59999);
            else if(field.equals("executable"))((ObjectNode)p.get(field)).put("sha256","f".repeat(64));
            else p.put(field,"f".repeat(64));
            var changed=parse(encode(p),LocalLaunchPermit.class);assertThrows(BizException.class,()->w.match(changed),field);
        }
    }
}
