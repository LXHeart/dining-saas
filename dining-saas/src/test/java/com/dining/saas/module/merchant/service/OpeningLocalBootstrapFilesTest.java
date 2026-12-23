package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.encode;

/** Real local file/JAR byte checks; fixture JAR is explicitly non-executable and grants no lease. */
class OpeningLocalBootstrapFilesTest {
    @TempDir Path temporary;Path root;String uid;
    @BeforeEach void setup()throws Exception{root=temporary.toRealPath();uid=String.valueOf(Files.getAttribute(root,"unix:uid"));}
    void directory(String path)throws Exception{Files.createDirectory(root.resolve(path),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));}
    ArtifactRef file(String name,byte[] bytes)throws Exception{Files.write(root.resolve(name),bytes);return new ArtifactRef(name,digest(bytes),bytes.length,"CUSTODY");}
    @Test void originalBytesAreBoundAndSameSizeReplacementIsDetected()throws Exception{
        var ref=file("evidence.json","{\"v\":1}".getBytes(StandardCharsets.UTF_8));var read=read(root,ref,uid);assertEquals("{\"v\":1}",read.text());assertTrue(unchanged(read.file(),uid));
        var mtime=Files.getLastModifiedTime(root.resolve("evidence.json"));Files.writeString(root.resolve("evidence.json"),"{\"v\":2}");Files.setLastModifiedTime(root.resolve("evidence.json"),mtime);
        assertFalse(unchanged(read.file(),uid));assertThrows(BizException.class,()->read(root,ref,uid));
    }
    @Test void redirectingAnAncestorToTheSameInodeInvalidatesTheFrozenFile()throws Exception{
        directory("a");var ref=file("a/evidence.json","{}".getBytes(StandardCharsets.UTF_8));var frozen=read(root,ref,uid).file();
        Files.move(root.resolve("a"),root.resolve("a-old"));Files.createSymbolicLink(root.resolve("a"),Path.of("a-old"));
        assertFalse(unchanged(frozen,uid),"Same inode and content cannot hide a redirected evidence path");
    }
    @Test void batchAllowsAckSiblingCreationAndRechecksEveryPass()throws Exception{
        directory("launch");var f=read(root,file("launch/evidence.json","{}".getBytes(StandardCharsets.UTF_8)),uid).file();
        var batch=freezeFiles(List.of(f,f),uid);assertTrue(batch.unchanged());
        file("launch/consumed.json","{}".getBytes(StandardCharsets.UTF_8));assertTrue(batch.unchanged());
        Files.writeString(f.path(),"[]");Files.setLastModifiedTime(f.path(),f.modifiedAt());assertFalse(batch.unchanged());
    }
    @ParameterizedTest @ValueSource(strings={"parent-symlink","parent-replaced","leaf-replaced","leaf-symlink","body-same-metadata","leaf-permission","parent-permission","leaf-writable","submillisecond","deleted"})
    void fixedBatchRejectsFilesystemChangesBetweenPasses(String kind)throws Exception{
        directory("a");Path leaf=root.resolve("a/evidence.json");var ref=file("a/evidence.json","{}".getBytes(StandardCharsets.UTF_8));
        Files.setPosixFilePermissions(leaf,PosixFilePermissions.fromString("rw-------"));
        Files.setLastModifiedTime(leaf,FileTime.from(java.time.Instant.parse("2026-11-10T00:00:00.123000000Z")));
        var f=read(root,ref,uid).file();var batch=freezeFiles(List.of(f),uid);assertTrue(batch.unchanged());
        switch(kind){
            case "parent-symlink"->{Files.move(root.resolve("a"),root.resolve("old"));Files.createSymbolicLink(root.resolve("a"),Path.of("old"));}
            case "parent-replaced"->{Files.move(root.resolve("a"),root.resolve("old"));directory("a");Files.move(root.resolve("old/evidence.json"),leaf);assertEquals(f.fileKey(),Files.readAttributes(leaf,BasicFileAttributes.class).fileKey());}
            case "leaf-replaced"->{Files.move(leaf,root.resolve("old.json"));Files.writeString(leaf,"{}");Files.setPosixFilePermissions(leaf,PosixFilePermissions.fromString("rw-------"));Files.setLastModifiedTime(leaf,f.modifiedAt());}
            case "leaf-symlink"->{Files.move(leaf,root.resolve("old.json"));Files.createSymbolicLink(leaf,Path.of("../old.json"));}
            case "body-same-metadata"->{Files.writeString(leaf,"[]");Files.setLastModifiedTime(leaf,f.modifiedAt());}
            case "leaf-permission"->Files.setPosixFilePermissions(leaf,PosixFilePermissions.fromString("r--------"));
            case "parent-permission"->Files.setPosixFilePermissions(root.resolve("a"),PosixFilePermissions.fromString("r-x------"));
            case "leaf-writable"->Files.setPosixFilePermissions(leaf,PosixFilePermissions.fromString("rw-rw----"));
            case "submillisecond"->Files.setLastModifiedTime(leaf,FileTime.from(java.time.Instant.parse("2026-11-10T00:00:00.123001000Z")));
            default->Files.delete(leaf);
        }
        try{assertFalse(batch.unchanged());}finally{if(kind.equals("parent-permission"))Files.setPosixFilePermissions(root.resolve("a"),PosixFilePermissions.fromString("rwx------"));}
    }
    @Test void batchRejectsConflictingIdentitiesAndAnAlreadyExpiredWholeRound()throws Exception{
        var f=read(root,file("evidence.json","{}".getBytes(StandardCharsets.UTF_8)),uid).file();var batch=freezeFiles(List.of(f),uid);
        var conflict=new FrozenFile(f.trustedRoot(),f.relativePath(),f.path(),"a".repeat(64),f.bytes(),f.fileKey(),f.modifiedAt());
        assertThrows(BizException.class,()->freezeFiles(List.of(f,conflict),uid));
        assertFalse(batch.unchanged(System.nanoTime()-EXTERNAL_BUDGET_NANOS-1,EXTERNAL_BUDGET_NANOS));
        assertFalse(batch.unchanged(System.nanoTime()+1_000_000_000L,EXTERNAL_BUDGET_NANOS));
        assertFalse(batch.unchanged(System.nanoTime(),0));assertTrue(batch.unchanged());
        assertThrows(BizException.class,()->withinBudget(System.nanoTime()-EXTERNAL_BUDGET_NANOS-1,EXTERNAL_BUDGET_NANOS));
    }
    @Test void aggregationCannotAcceptReplacedParentWithAllOriginalLeafInodes()throws Exception{
        directory("a");var f=read(root,file("a/evidence.json","{}".getBytes(StandardCharsets.UTF_8)),uid).file();var original=freezeFiles(List.of(f),uid);
        Files.move(root.resolve("a"),root.resolve("old"));directory("a");Files.move(root.resolve("old/evidence.json"),f.path());
        assertTrue(unchanged(f,uid),"The old leaf-only API has no stored parent identity");
        assertThrows(BizException.class,()->mergeFiles(List.of(original),List.of(),uid));
        var resampled=freezeFiles(List.of(f),uid);assertThrows(BizException.class,()->mergeFiles(List.of(original,resampled),List.of(),uid));
    }
    @Test void aggregationAllowsDirectoryMetadataChangesButPreservesLeafPermissions()throws Exception{
        directory("a");var f=read(root,file("a/evidence.json","{}".getBytes(StandardCharsets.UTF_8)),uid).file();var before=freezeFiles(List.of(f),uid);
        var ack=read(root,file("a/consumed.json","{}".getBytes(StandardCharsets.UTF_8)),uid).file();var later=freezeFiles(List.of(f,ack),uid);
        var merged=mergeFiles(List.of(before,later),List.of(),uid);assertTrue(merged.unchanged());
        Files.setPosixFilePermissions(f.path(),PosixFilePermissions.fromString("r--------"));
        assertThrows(BizException.class,()->mergeFiles(List.of(merged),List.of(),uid));
    }
    @ParameterizedTest @ValueSource(strings={"wrong-size","wrong-hash","symlink-file","symlink-directory","writable","root-readable","parent-readable","owner","deleted","oversize","bad-utf8","bom"})
    void evidenceCannotBeRedirectedTruncatedOrSilentlyRepaired(String kind)throws Exception{
        var ref=file("evidence.json","{}".getBytes(StandardCharsets.UTF_8));String user=uid;
        switch(kind){
            case "wrong-size"->ref=new ArtifactRef(ref.relativePath(),ref.sha256(),1,"CUSTODY");case "wrong-hash"->ref=new ArtifactRef(ref.relativePath(),"0".repeat(64),2,"CUSTODY");
            case "symlink-file"->{Files.move(root.resolve("evidence.json"),root.resolve("real.json"));Files.createSymbolicLink(root.resolve("evidence.json"),Path.of("real.json"));}
            case "symlink-directory"->{directory("actual");Files.move(root.resolve("evidence.json"),root.resolve("actual/evidence.json"));Files.createSymbolicLink(root.resolve("alias"),Path.of("actual"));ref=new ArtifactRef("alias/evidence.json",ref.sha256(),2,"CUSTODY");}
            case "root-readable"->Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwxr-xr-x"));
            case "parent-readable"->{directory("a");Files.move(root.resolve("evidence.json"),root.resolve("a/evidence.json"));Files.setPosixFilePermissions(root.resolve("a"),PosixFilePermissions.fromString("rwxr-xr-x"));ref=new ArtifactRef("a/evidence.json",ref.sha256(),2,"CUSTODY");}
            case "writable"->Files.setPosixFilePermissions(root.resolve("evidence.json"),PosixFilePermissions.fromString("rw-rw-r--"));case "owner"->user=uid.equals("0")?"1":"0";
            case "deleted"->Files.delete(root.resolve("evidence.json"));case "oversize"->ref=file("evidence.json",new byte[MAX_BYTES+1]);case "bad-utf8"->ref=file("evidence.json",new byte[]{(byte)0xc3,(byte)0x28});
            default->ref=file("evidence.json","\ufeff{}".getBytes(StandardCharsets.UTF_8));
        }
        var f=ref;String u=user;assertThrows(BizException.class,()->read(root,f,u));
    }
    @Test void subMillisecondFileTimeChangesAreNotLost()throws Exception{
        var ref=file("evidence.json","{}".getBytes(StandardCharsets.UTF_8));var p=root.resolve("evidence.json");
        Files.setLastModifiedTime(p,FileTime.from(java.time.Instant.parse("2026-11-10T00:00:00.123000000Z")));var frozen=read(root,ref,uid).file();
        Files.setLastModifiedTime(p,FileTime.from(java.time.Instant.parse("2026-11-10T00:00:00.123001000Z")));
        assertEquals(frozen.modifiedAt().toMillis(),Files.getLastModifiedTime(p).toMillis());assertNotEquals(frozen.modifiedAt(),Files.getLastModifiedTime(p));assertFalse(unchanged(frozen,uid));
    }
    @Test void targetRawPathsArePreservedButMustResolveToTheOwnedLocalServer()throws Exception{
        Path real=Path.of(CYCLE_ROOT).toRealPath();var h=OpeningLocalBootstrapProtocolTest.host();
        var host=new LocalHost(h.hostRecordId(),h.ownerUid(),real.toString(),h.serverPid(),h.serverStartedAt());
        var t=OpeningLocalBootstrapProtocolTest.target();localPaths(t,host);
        var alias=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),real.resolve("mysql.sock").toString(),real.resolve("mysql-data").toString()+"/",t.database(),t.account());
        assertEquals(alias,parse(encode(alias),OpeningCoverageDiagnosticOwner.Target.class));localPaths(alias,host);
        var wrong=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),root.resolve("other.sock").toString(),t.dataDirectory(),t.database(),t.account());
        assertThrows(BizException.class,()->localPaths(wrong,host));
    }
    void jarFile(String name,boolean includeCore,String main,String core)throws Exception{
        var m=new Manifest();m.getMainAttributes().putValue("Manifest-Version","1.0");m.getMainAttributes().putValue("Main-Class","org.springframework.boot.loader.launch.JarLauncher");m.getMainAttributes().putValue("Start-Class",main);
        try(var out=new JarOutputStream(Files.newOutputStream(root.resolve(name)),m)){
            out.putNextEntry(new JarEntry("BOOT-INF/classes/"+MAIN.replace('.','/')+".class"));out.write(new byte[]{0});out.closeEntry();
            if(includeCore){out.putNextEntry(new JarEntry("BOOT-INF/classes/opening-runtime-capabilities.json"));out.write(core.getBytes(StandardCharsets.UTF_8));out.closeEntry();}
        }
    }
    @Test void externalManifestCanBindCompletedJarWithoutEmbeddingItsOwnHash()throws Exception{
        jarFile("frozen.jar",true,MAIN,encode(OpeningLocalBootstrapProtocolTest.core()));String hash=digest(root.resolve("frozen.jar"));
        var bound=jar(root,"frozen.jar",uid,hash);assertEquals(hash,bound.file().sha256());assertEquals(OpeningLocalBootstrapProtocolTest.core(),bound.core());
        assertFalse(encode(bound.core()).contains("buildHash"));assertTrue(unchanged(bound.file(),uid));
    }
    @ParameterizedTest @ValueSource(strings={"changed-jar","missing-core","wrong-main","unknown-core","exploded","wrong-core-order"})
    void jarIdentityComesFromActualBytesAndEmbeddedCore(String kind)throws Exception{
        String raw=encode(OpeningLocalBootstrapProtocolTest.core());if(kind.equals("unknown-core"))raw="{\"buildHash\":\"fake\","+raw.substring(1);
        if(kind.equals("wrong-core-order"))raw=raw+"\n";
        jarFile("frozen.jar",!kind.equals("missing-core"),kind.equals("wrong-main")?"OtherApplication":MAIN,raw);String expected=digest(root.resolve("frozen.jar"));
        if(kind.equals("changed-jar"))Files.write(root.resolve("frozen.jar"),new byte[]{1},StandardOpenOption.APPEND);
        if(kind.equals("exploded")){Files.delete(root.resolve("frozen.jar"));Files.createDirectory(root.resolve("frozen.jar"));}
        assertThrows(BizException.class,()->jar(root,"frozen.jar",uid,expected));
    }
    @ParameterizedTest @ValueSource(strings={"jar-size","manifest-size","entry-count"})
    void jarReadLimitsApplyBeforeExpensiveOrUnboundedProcessing(String kind)throws Exception{
        if(kind.equals("jar-size")){
            try(var f=new RandomAccessFile(root.resolve("big.jar").toFile(),"rw")){f.setLength(MAX_JAR_BYTES+1);}
            assertThrows(BizException.class,()->jar(root,"big.jar",uid,"a".repeat(64)));return;
        }
        var m=new Manifest();m.getMainAttributes().putValue("Manifest-Version","1.0");m.getMainAttributes().putValue("Main-Class","org.springframework.boot.loader.launch.JarLauncher");m.getMainAttributes().putValue("Start-Class",MAIN);
        if(kind.equals("manifest-size"))m.getMainAttributes().putValue("Padding","x".repeat(MAX_MANIFEST_BYTES));
        try(var out=new JarOutputStream(Files.newOutputStream(root.resolve("big.jar")),m)){
            out.putNextEntry(new JarEntry("BOOT-INF/classes/"+MAIN.replace('.','/')+".class"));out.closeEntry();
            out.putNextEntry(new JarEntry("BOOT-INF/classes/opening-runtime-capabilities.json"));out.write(encode(OpeningLocalBootstrapProtocolTest.core()).getBytes(StandardCharsets.UTF_8));out.closeEntry();
            if(kind.equals("entry-count"))for(int i=0;i<MAX_JAR_ENTRIES;i++){out.putNextEntry(new JarEntry("extras/"+i));out.closeEntry();}
        }
        String hash=digest(root.resolve("big.jar"));assertThrows(BizException.class,()->jar(root,"big.jar",uid,hash));
    }
}
