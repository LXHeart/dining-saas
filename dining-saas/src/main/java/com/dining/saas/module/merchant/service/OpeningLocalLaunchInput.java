package com.dining.saas.module.merchant.service;

import java.util.Objects;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Canonical launcher input. This data has no authority until the fixed parent issuer has been verified. */
record OpeningLocalLaunchInput(int version,String cycleId,String launchId,String controlRoot,String jarRelativePath,
        String writeRecordId,String historyRecordId,String writePermitHash,String historyPermitHash,String runtimeManifestHash,String issuanceHash) {
    record Issued(int version,String launchId,String state,String launcherPid,long launcherStartedAt,
            String writePermitHash,String historyPermitHash,long issuedAt) {}
    static void validate(OpeningLocalLaunchInput i){
        check(i!=null&&i.version==1&&(CYCLE.equals(i.cycleId)||ACCEPTANCE_CYCLE.equals(i.cycleId)));uuid(i.launchId);absolute(i.controlRoot);relative(i.jarRelativePath);
        check(i.jarRelativePath.matches("packages/[0-9a-f]{64}\\.jar"));
        purpose(i.writeRecordId,i.writePermitHash);purpose(i.historyRecordId,i.historyPermitHash);
        check(i.writePermitHash!=null||i.historyPermitHash!=null);
        if(i.writeRecordId!=null&&i.historyRecordId!=null)check(!i.writeRecordId.equals(i.historyRecordId)&&!i.writePermitHash.equals(i.historyPermitHash));
        sha(i.runtimeManifestHash);sha(i.issuanceHash);
    }
    static void validate(Issued i){
        check(i!=null&&i.version==1&&"ISSUED".equals(i.state));uuid(i.launchId);decimal(i.launcherPid,false);timestamp(i.launcherStartedAt);timestamp(i.issuedAt);
        check(i.launcherStartedAt<=i.issuedAt&&(i.writePermitHash!=null||i.historyPermitHash!=null));
        if(i.writePermitHash!=null)sha(i.writePermitHash);if(i.historyPermitHash!=null)sha(i.historyPermitHash);
    }
    static void issued(OpeningLocalLaunchInput input,Issued issued,String parentPid,long parentStartedAt,long now){
        validate(input);validate(issued);timestamp(now);
        check(input.launchId.equals(issued.launchId)&&input.issuanceHash.equals(hash(encode(issued)))
                &&Objects.equals(input.writePermitHash,issued.writePermitHash)&&Objects.equals(input.historyPermitHash,issued.historyPermitHash)
                &&issued.launcherPid.equals(parentPid)&&issued.launcherStartedAt==parentStartedAt&&issued.issuedAt<=now&&now-issued.issuedAt<=60_000L);
    }
    private static void purpose(String id,String digest){check((id==null)==(digest==null));if(id!=null){uuid(id);sha(digest);}}
}
