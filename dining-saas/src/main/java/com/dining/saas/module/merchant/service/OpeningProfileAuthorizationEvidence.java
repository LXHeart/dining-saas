package com.dining.saas.module.merchant.service;

import java.util.List;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;

/** Independent purpose authorization from the fixed root approval. It never creates a session or a lease. */
final class OpeningProfileAuthorizationEvidence {
    static final String WRITE_PURPOSE="LOCAL_LEGACY_WRITE",HISTORY_PURPOSE="LOCAL_HISTORY_READ";
    /** env-trust-20261119 §2 acceptance operation value; the PROFILE value stays PROFILE_SAVE. */
    static final String ACCEPTANCE_OPERATION="ACCEPTANCE_WRITE_SUITE_V1";
    record Authorization(int version,String evidenceType,String cycleId,String decisionId,String decisionEvidenceHash,
            String originManifestHash,OpeningCoverageDiagnosticOwner.Target target,String ownerUid,String hostRecordId,
            String packageEvidenceHash,String purpose,String launchId,List<String> entryScope,String operation,
            int receiptContractVersion,long issuedAt,long expiresAt){
        Authorization {entryScope=List.copyOf(entryScope);}
    }
    static final class VerifiedProfileAuthorization {
        final Authorization body;
        final ArtifactRef reference;
        final VerifiedProfilePackage approvedPackage;
        private final OpeningLocalBootstrapFiles.ReadFile file;
        private VerifiedProfileAuthorization(Authorization body,ArtifactRef reference,VerifiedProfilePackage approvedPackage,
                OpeningLocalBootstrapFiles.ReadFile file){
            this.body=body;this.reference=reference;this.approvedPackage=approvedPackage;this.file=file;
        }
        OpeningLocalBootstrapFiles.FrozenFile frozenFile(){return file.file();}
        boolean unchanged(){return approvedPackage.unchanged()&&OpeningLocalBootstrapFiles.unchanged(file.file(),body.ownerUid());}
        void match(LocalLaunchPermit permit){
            validate(permit);
            check(permit.purpose().equals(body.purpose)&&permit.launchId().equals(body.launchId)
                    &&permit.target().equals(body.target)&&permit.localHost().equals(approvedPackage.approval.localHost())
                    &&permit.entryScope().equals(body.entryScope)&&permit.issuedAt()==body.issuedAt&&permit.expiresAt()==body.expiresAt
                    &&permit.executable().sha256().equals(approvedPackage.body.jarHash())
                    &&permit.runtimeManifestHash().equals(approvedPackage.body.runtimeManifestHash())
                    &&permit.configHash().equals(approvedPackage.approval.resolvedConfig().sha256())
                    &&permit.issuerArtifactHash().equals(approvedPackage.approval.launcherHash()));
            if(body.purpose.equals(WRITE_PURPOSE))check(permit.authorizationRefHash().equals(reference.sha256()));
            // History's permit points to its HistoryReadRecord; the loader separately checks that record's exact artifact.
        }
    }
    static String path(String launchId,String purpose){
        uuid(launchId);check(purpose.equals(WRITE_PURPOSE)||purpose.equals(HISTORY_PURPOSE));
        return "authorizations/"+launchId+"/"+(purpose.equals(WRITE_PURPOSE)?"write":"history")+".json";
    }
    static VerifiedProfileAuthorization read(VerifiedProfilePackage approved,ArtifactRef ref,String purpose,String launchId,long now){
        try{
            check(approved!=null&&approved.unchanged());
            validateApproval(approved.approval,approved.approval.ownerUid(),now);
            artifact(ref);check(ref.kind().equals("AUTHORIZATION")&&ref.relativePath().equals(path(launchId,purpose)));
            var file=OpeningLocalBootstrapFiles.read(approved.jar.file().trustedRoot(),ref,approved.approval.ownerUid());
            var body=exact(file.text(),Authorization.class);validateAuthorization(body,approved,purpose,launchId,now);
            var verified=new VerifiedProfileAuthorization(body,ref,approved,file);check(verified.unchanged());return verified;
        }catch(Exception e){throw untrusted();}
    }
    private static void validateAuthorization(Authorization body,VerifiedProfilePackage approved,String purpose,String launchId,long now){
        var a=approved.approval;
        boolean acceptance=ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
        check(body.version==1&&body.evidenceType.equals("PROFILE_LOCAL_AUTH_V1")&&body.cycleId.equals(acceptance?ACCEPTANCE_CYCLE:CYCLE)
                &&body.decisionId.equals(a.decisionId())&&body.decisionEvidenceHash.equals(a.decisionEvidence().sha256())
                &&body.originManifestHash.equals(a.originManifestHash())&&body.target.equals(a.target())
                &&body.ownerUid.equals(a.ownerUid())&&body.hostRecordId.equals(a.localHost().hostRecordId())
                &&body.packageEvidenceHash.equals(a.packageEvidence().sha256())&&body.purpose.equals(purpose)&&body.launchId.equals(launchId)
                &&body.operation.equals(acceptance?ACCEPTANCE_OPERATION:"PROFILE_SAVE")&&body.receiptContractVersion==1);
        check(body.entryScope.equals(purpose.equals(WRITE_PURPOSE)?(acceptance?ACCEPTANCE_WRITE:WRITE):(acceptance?ACCEPTANCE_HISTORY:HISTORY)));
        timestamp(now);timestamp(body.issuedAt);timestamp(body.expiresAt);
        check(a.approvedAt()<=body.issuedAt&&body.issuedAt<=now&&now-body.issuedAt<=60_000L
                &&now<body.expiresAt&&body.expiresAt<=a.expiresAt()&&body.expiresAt-body.issuedAt<=3_600_000L);
    }
    private OpeningProfileAuthorizationEvidence(){}
}
