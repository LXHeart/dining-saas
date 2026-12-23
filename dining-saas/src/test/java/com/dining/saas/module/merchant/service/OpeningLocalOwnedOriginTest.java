package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reads the actual frozen creation history. Attacks modify private temporary copies, never the origin or database. */
class OpeningLocalOwnedOriginTest {
    static final Path ROOT=Path.of("/Users/LXH/.codex/y2-local-control");
    @TempDir Path temporary;
    String database(){return OpeningLocalOwnedOrigin.approved().database();}
    String uid(){return Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());}
    Path copy()throws Exception{
        Path root=temporary.toRealPath();Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
        Path src=ROOT.resolve("origins/"+database()),dest=root.resolve("origins/"+database());
        Files.createDirectories(dest);Files.setPosixFilePermissions(root.resolve("origins"),PosixFilePermissions.fromString("rwx------"));
        try(var paths=Files.walk(src)){
            for(Path path:paths.toList()){
                Path out=dest.resolve(src.relativize(path));
                if(Files.isDirectory(path)){Files.createDirectories(out);Files.setPosixFilePermissions(out,PosixFilePermissions.fromString("rwx------"));}
                else{Files.copy(path,out);Files.setPosixFilePermissions(out,PosixFilePermissions.fromString("rw-------"));}
            }
        }return root;
    }
    @Test void exactRootReviewedOriginRequiresAllActualExecutionAndSnapshotEvidence(){
        var origin=OpeningLocalOwnedOrigin.read(ROOT,database(),uid());
        assertEquals(92,origin.snapshot.size());assertEquals(69,origin.snapshot.values().stream().mapToLong(OpeningLocalOwnedOrigin.TableState::rows).sum());
        assertEquals(297,origin.files.size());assertEquals("dining_saas_opening_owned005",origin.manifest.target().database());
        assertTrue(origin.unchanged(uid()));assertEquals(5,origin.result.neverInstalledTables().size());
        assertThrows(UnsupportedOperationException.class,()->origin.snapshot.clear());
        assertThrows(UnsupportedOperationException.class,()->origin.files.clear());
    }
    @ParameterizedTest @ValueSource(strings={"collector.py","source-ddl.sql","applied-v421.sql","creation-intent.json","empty-schema.json","result.json","after-snapshot.json","execution.jsonl","events/0001.json","events/0004.json","events/0006.json","schema/merchant.json","probe/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java"})
    void originalBytesOfEachEvidenceClassAreMandatory(String relative)throws Exception{
        Path root=copy();var origin=OpeningLocalOwnedOrigin.read(root,database(),uid());Path file=root.resolve("origins/"+database()+"/"+relative);
        Files.writeString(file," ",StandardOpenOption.APPEND);assertFalse(origin.unchanged(uid()));rejected(()->OpeningLocalOwnedOrigin.read(root,database(),uid()));
    }
    @Test void recomputingLocalHashesCannotReplaceTheCompiledApprovedOrigin()throws Exception{
        Path root=copy();Path base=root.resolve("origins/"+database());Path result=base.resolve("result.json");
        String changed=Files.readString(result).replace("\"tables\":92","\"tables\":91");Files.writeString(result,changed);
        var manifest=OpeningCoverageCodec.JSON.readTree(Files.readString(base.resolve("manifest.json")));
        ((com.fasterxml.jackson.databind.node.ObjectNode)manifest.get("files")).put("result.json",hash(changed));Files.writeString(base.resolve("manifest.json"),encode(manifest));
        rejected(()->OpeningLocalOwnedOrigin.read(root,database(),uid()));
    }
    @ParameterizedTest @ValueSource(strings={"missing","symlink","writable","parent-symlink","wrong-uid","unapproved-db"})
    void reviewedIdentityCannotBeSubstitutedByTheCaller(String kind)throws Exception{
        Path root=copy(),base=root.resolve("origins/"+database()),file=base.resolve("creation-intent.json");String user=uid(),db=database();
        switch(kind){
            case "missing"->Files.delete(file);case "symlink"->{Path other=base.resolve("other.json");Files.move(file,other);Files.createSymbolicLink(file,other);}
            case "writable"->Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-rw----"));
            case "parent-symlink"->{Path moved=base.resolveSibling("moved");Files.move(base,moved);Files.createSymbolicLink(base,moved);}
            case "wrong-uid"->user=uid().equals("0")?"1":"0";default->db="dining_saas_opening_cov02b001";
        }
        String u=user,d=db;rejected(()->OpeningLocalOwnedOrigin.read(root,d,u));
    }
    @Test void processProbeReadsAnActualProcessWithoutAcceptingInventedIdentity()throws Exception{
        var current=ProcessHandle.current();var identity=OpeningLocalProcessIdentity.read(current.pid());
        assertEquals(Long.toString(current.pid()),identity.pid());assertEquals(current.info().startInstant().orElseThrow().toEpochMilli(),identity.startedAt());
        assertEquals(Path.of(current.info().command().orElseThrow()).toRealPath().toString(),identity.executable());
        assertThrows(Exception.class,()->OpeningLocalProcessIdentity.read(0));assertThrows(Exception.class,()->OpeningLocalProcessIdentity.read(Long.MAX_VALUE));
    }
}
