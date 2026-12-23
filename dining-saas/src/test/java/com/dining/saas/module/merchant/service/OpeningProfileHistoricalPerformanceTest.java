package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;

/** Historical evidence performance only: never eligible for release approval and never grants a session. */
@EnabledIfSystemProperty(named="dining.test.profile-history-root",matches=".+")
class OpeningProfileHistoricalPerformanceTest {
    @Test void retainedFailedCandidateMeasuresFullBytesWithoutGrantingCurrentAuthorization()throws Exception{
        Path root=Path.of(System.getProperty("dining.test.profile-history-root")).toRealPath();
        assertNotEquals(OpeningLocalLauncherIdentity.ROOT,root);
        String uid=Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());
        String manifest=digest(root.resolve("draft-manifest.json"));
        var approval=OpeningProfilePackageEvidence.exact(java.nio.file.Files.readString(root.resolve(OpeningProfilePackageEvidence.APPROVAL)),OpeningProfilePackageEvidence.Approval.class);
        var method=OpeningProfilePackageEvidence.class.getDeclaredMethod("readAt",Path.class,String.class,long.class);method.setAccessible(true);
        var approved=(OpeningProfilePackageEvidence.VerifiedProfilePackage)method.invoke(null,root,uid,approval.approvedAt());
        var custody=OpeningProfileCustodyEvidence.read(approved,approval.approvedAt());
        var files=new ArrayList<FrozenFile>();files.add(approved.jar.file());
        for(var group:List.of(approved.files,custody.files,custody.origin.files))group.values().forEach(file->files.add(file.file()));
        var distinct=OpeningLocalProfileLoader.distinctFiles(files);assertEquals(931,distinct.size());
        var frozen=mergeFiles(List.of(approved.frozen,custody.frozen),List.of(),uid);
        for(int i=0;i<6;i++){
            long start=System.nanoTime();boolean valid=frozen.unchanged(start,EXTERNAL_BUDGET_NANOS);long elapsed=System.nanoTime()-start;
            System.out.println("HISTORICAL_PERFORMANCE_ONLY pass="+i+" files="+distinct.size()+" millis="+(elapsed/1_000_000)+" valid="+valid);
            assertTrue(valid);assertTrue(elapsed<=EXTERNAL_BUDGET_NANOS);
        }
        assertEquals(manifest,digest(root.resolve("draft-manifest.json")));
        assertThrows(com.dining.saas.common.BizException.class,()->new OpeningCoverageEntryGate().requireDeployment("OpeningProfileService.save"));
    }
}
