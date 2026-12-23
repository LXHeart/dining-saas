package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;

/** Root's read-only draft check. Never issues authorizations, creates a session or installs a gate. */
@EnabledIfSystemProperty(named="dining.test.profile-draft-root",matches=".+")
class OpeningProfileReleasePreflightTest {
    @Test void exactCandidatePackageAndRealCustodyAreCoherentWithoutGrantingALease()throws Exception{
        Path root=Path.of(System.getProperty("dining.test.profile-draft-root")).toRealPath();
        assertNotEquals(OpeningLocalLauncherIdentity.ROOT,root);
        String draftHash=digest(root.resolve("draft-manifest.json"));
        String approvalHash=digest(root.resolve(OpeningProfilePackageEvidence.APPROVAL));
        String uid=Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());
        var read=OpeningProfilePackageEvidence.class.getDeclaredMethod("readAt",Path.class,String.class,long.class);read.setAccessible(true);
        var approved=(OpeningProfilePackageEvidence.VerifiedProfilePackage)read.invoke(null,root,uid,System.currentTimeMillis());
        var custody=OpeningProfileCustodyEvidence.read(approved,System.currentTimeMillis());
        assertEquals(92,custody.origin.snapshot.size());assertEquals(69,custody.origin.result.rows());
        var files=new ArrayList<FrozenFile>();files.add(approved.jar.file());
        for(var group:java.util.List.of(approved.files,custody.files,custody.origin.files))for(var file:group.values())files.add(file.file());
        var distinct=OpeningLocalProfileLoader.distinctFiles(files);var frozen=mergeFiles(java.util.List.of(approved.frozen,custody.frozen),java.util.List.of(),uid);long started=System.nanoTime();
        assertTrue(frozen.unchanged(started,EXTERNAL_BUDGET_NANOS));
        long elapsed=System.nanoTime()-started;
        System.out.println("PROFILE_DRAFT_EVIDENCE files="+distinct.size()+" externalVerificationMs="+(elapsed/1_000_000));
        assertTrue(elapsed<=1_500_000_000L,"Actual evidence closure must fit the existing external verification budget");
        assertEquals(draftHash,digest(root.resolve("draft-manifest.json")));
        assertEquals(approvalHash,digest(root.resolve(OpeningProfilePackageEvidence.APPROVAL)));
        System.out.println("PROFILE_DRAFT_IDENTITY manifest="+draftHash+" approval="+approvalHash);
        assertThrows(com.dining.saas.common.BizException.class,()->new OpeningCoverageEntryGate().requireDeployment("OpeningProfileService.save"));
    }
}
