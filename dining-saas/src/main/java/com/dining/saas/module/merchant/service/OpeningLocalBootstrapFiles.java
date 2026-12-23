package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** Bounded immutable-file checks for the external loader/watchdog. Never called by a source tail. */
final class OpeningLocalBootstrapFiles {
    // Local release limits, distinct from the canonical evidence JSON limit. Current application is ~47 MB.
    static final long MAX_JAR_BYTES=128L*1024*1024,STARTUP_BUDGET_NANOS=30_000_000_000L,EXTERNAL_BUDGET_NANOS=1_500_000_000L;
    static final int MAX_JAR_ENTRIES=32768,MAX_MANIFEST_BYTES=65536;
    record FrozenFile(Path trustedRoot,String relativePath,Path path,String sha256,long bytes,Object fileKey,FileTime modifiedAt) {}
    record JarBinding(FrozenFile file,RuntimeCapabilityCore core) {}
    record ReadFile(FrozenFile file,String text) {}

    /** Fixed launcher output: size is sampled locally, while identity is anchored by the acknowledgement hash. */
    static ReadFile readExpected(Path root,String relative,String expectedHash,String uid){
        OpeningCoverageCodec.sha(expectedHash);
        try {
            long size=attributes(resolve(root,relative,uid)).size();
            return read(root,new ArtifactRef(relative,expectedHash,size,"CUSTODY"),uid);
        }catch(IOException|RuntimeException e){throw untrusted();}
    }

    static ReadFile read(Path trustedRoot,ArtifactRef ref,String expectedUid){
        artifact(ref);Path path=resolve(trustedRoot,ref.relativePath(),expectedUid);
        try {
            BasicFileAttributes before=attributes(path);check(before.size()==ref.bytes()&&before.size()<=MAX_BYTES);
            byte[] raw;
            try(var channel=Files.newByteChannel(path,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS))){
                var bytes=ByteBuffer.allocate((int)before.size()+1);while(bytes.hasRemaining()&&channel.read(bytes)!=-1){};
                check(bytes.position()==before.size());raw=Arrays.copyOf(bytes.array(),bytes.position());
            }
            BasicFileAttributes after=attributes(path);check(same(before,after)&&resolve(trustedRoot,ref.relativePath(),expectedUid).equals(path));
            String digest=digest(raw);check(digest.equals(ref.sha256()));
            var decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            String text=decoder.decode(ByteBuffer.wrap(raw)).toString();check(!text.startsWith("\ufeff"));
            return new ReadFile(frozen(trustedRoot,ref.relativePath(),path,after,digest),text);
        }catch(IOException|RuntimeException e){throw untrusted();}
    }
    static Map<String,ReadFile> evidence(Path root,List<ArtifactRef> refs,String expectedUid){
        artifacts(refs);var result=new LinkedHashMap<String,ReadFile>();
        for(var ref:refs)result.put(ref.relativePath(),read(root,ref,expectedUid));return Collections.unmodifiableMap(result);
    }
    static Path resolve(Path root,String relative,String uid){
        relative(relative);decimal(uid,true);
        try {
            check(root!=null&&root.isAbsolute()&&root.normalize().equals(root)&&root.toRealPath().equals(root));
            secured(root,uid,true);Path result=root;
            for(Path part:Path.of(relative)){result=result.resolve(part);secured(result,uid,!result.equals(root.resolve(relative)));}
            check(result.startsWith(root)&&result.toRealPath().equals(result));return result;
        }catch(IOException|RuntimeException e){throw untrusted();}
    }
    static void secured(Path path,String uid,boolean directory)throws IOException{
        check(!Files.isSymbolicLink(path));var basic=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        check(directory?basic.isDirectory():basic.isRegularFile());
        check(String.valueOf(Files.getAttribute(path,"unix:uid",LinkOption.NOFOLLOW_LINKS)).equals(uid));
        var permissions=Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS);
        check(!permissions.contains(PosixFilePermission.GROUP_WRITE)&&!permissions.contains(PosixFilePermission.OTHERS_WRITE));
        if(directory)check(permissions.stream().noneMatch(p->p.name().startsWith("GROUP_")||p.name().startsWith("OTHERS_")));
    }
    static JarBinding jar(Path trustedRoot,String relative,String expectedUid,String expectedHash){
        OpeningCoverageCodec.sha(expectedHash);Path path=resolve(trustedRoot,relative,expectedUid);
        try {
            long started=System.nanoTime();var before=attributes(path);check(before.size()>0&&before.size()<=MAX_JAR_BYTES);
            String digest=digest(path,MAX_JAR_BYTES,started);check(expectedHash.equals(digest));
            RuntimeCapabilityCore core;
            try(var jar=new JarFile(path.toFile(),true)){
                var me=jar.getJarEntry("META-INF/MANIFEST.MF");check(me!=null&&me.getSize()>=0&&me.getSize()<=MAX_MANIFEST_BYTES);
                Manifest manifest;try(var in=jar.getInputStream(me)){byte[] raw=in.readNBytes(MAX_MANIFEST_BYTES+1);check(raw.length==me.getSize()&&raw.length<=MAX_MANIFEST_BYTES);manifest=new Manifest(new ByteArrayInputStream(raw));}
                check(MAIN.equals(manifest.getMainAttributes().getValue("Start-Class"))
                        &&"org.springframework.boot.loader.launch.JarLauncher".equals(manifest.getMainAttributes().getValue("Main-Class")));
                check(jar.getJarEntry("BOOT-INF/classes/"+MAIN.replace('.','/')+".class")!=null);
                var entry=jar.getJarEntry("BOOT-INF/classes/opening-runtime-capabilities.json");check(entry!=null&&!entry.isDirectory()&&entry.getSize()>=0&&entry.getSize()<=MAX_BYTES);
                try(var input=jar.getInputStream(entry)){
                    byte[] raw=input.readNBytes(MAX_BYTES+1);check(raw.length<=MAX_BYTES&&raw.length==entry.getSize());
                    core=parse(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString(),RuntimeCapabilityCore.class);
                }
                var seen=new HashSet<String>();var entries=jar.entries();while(entries.hasMoreElements()){budget(started);check(seen.size()<MAX_JAR_ENTRIES&&seen.add(entries.nextElement().getName()));}
            }
            check(resolve(trustedRoot,relative,expectedUid).equals(path)&&digest.equals(digest(path,MAX_JAR_BYTES,started)));
            var after=attributes(path);check(same(before,after));budget(started);
            return new JarBinding(frozen(trustedRoot,relative,path,after,digest),core);
        }catch(IOException|RuntimeException e){throw protocol();}
    }
    static boolean unchanged(FrozenFile frozen,String uid){
        try {
            check(resolve(frozen.trustedRoot,frozen.relativePath,uid).equals(frozen.path));var before=attributes(frozen.path);
            if(frozen.bytes!=before.size()||!Objects.equals(frozen.fileKey,before.fileKey())||!frozen.modifiedAt.equals(before.lastModifiedTime()))return false;
            String hash=digest(frozen.path,frozen.bytes,System.nanoTime());var after=attributes(frozen.path);
            return same(before,after)&&resolve(frozen.trustedRoot,frozen.relativePath,uid).equals(frozen.path)&&frozen.sha256.equals(hash);
        }catch(IOException|RuntimeException e){return false;}
    }
    /** Fixed identities survive all watchdog passes. Successful earlier hashes never replace a new full read. */
    static final class FrozenFiles {
        private final String uid;
        private final List<FrozenFile> files;
        private final Set<Path> roots;
        private final Map<Path,NodeState> directories,leaves;
        private FrozenFiles(Collection<FrozenFile> incoming,String uid,Collection<FrozenFiles> inherited)throws IOException{
            decimal(uid,true);check(incoming!=null&&!incoming.isEmpty()&&incoming.size()<=4096);
            var previousDirectories=new LinkedHashMap<Path,NodeState>();var previousLeaves=new LinkedHashMap<Path,NodeState>();
            for(var group:inherited){
                check(group.ownedBy(uid));
                group.directories.forEach((path,state)->{var old=previousDirectories.putIfAbsent(path,state);check(old==null||old.sameDirectory(state));});
                group.leaves.forEach((path,state)->{var old=previousLeaves.putIfAbsent(path,state);check(old==null||old.equals(state));});
            }
            var files=new LinkedHashMap<Path,FrozenFile>();var roots=new LinkedHashSet<Path>();
            var directories=new TreeSet<Path>(Comparator.comparingInt(Path::getNameCount).thenComparing(Path::toString));
            for(var file:incoming){
                check(file!=null);relative(file.relativePath);OpeningCoverageCodec.sha(file.sha256);
                Path root=file.trustedRoot;check(root!=null&&root.isAbsolute()&&root.normalize().equals(root));
                check(root.resolve(file.relativePath).equals(file.path)&&file.bytes>=0&&file.bytes<=MAX_JAR_BYTES&&file.fileKey!=null&&file.modifiedAt!=null);
                var old=files.putIfAbsent(file.path,file);check(old==null||old.equals(file));roots.add(root);
                Path parent=file.path.getParent();while(parent!=null&&parent.startsWith(root)){directories.add(parent);if(parent.equals(root))break;parent=parent.getParent();}
            }
            for(Path root:roots)check(root.toRealPath().equals(root));
            var parents=new LinkedHashMap<Path,NodeState>();var leaves=new LinkedHashMap<Path,NodeState>();
            for(Path directory:directories){
                var observed=secureState(directory,uid,true);var original=previousDirectories.get(directory);
                check(original==null||original.sameDirectory(observed));parents.put(directory,original==null?observed:original);
            }
            for(var file:files.values()){
                var state=secureState(file.path,uid,false);var original=previousLeaves.get(file.path);
                check(state.matches(file)&&(original==null||original.equals(state)));leaves.put(file.path,original==null?state:original);
            }
            for(var entry:parents.entrySet())check(entry.getValue().sameDirectory(secureState(entry.getKey(),uid,true)));
            for(Path root:roots)check(root.toRealPath().equals(root));
            this.uid=uid;this.files=List.copyOf(files.values());this.roots=Set.copyOf(roots);
            this.directories=Collections.unmodifiableMap(parents);this.leaves=Collections.unmodifiableMap(leaves);
        }
        boolean ownedBy(String expectedUid){return uid.equals(expectedUid);}
        boolean unchanged(){return unchanged(System.nanoTime(),STARTUP_BUDGET_NANOS);}
        boolean unchanged(long started,long limit){
            try{
                withinBudget(started,limit);checkDirectories(started,limit);
                for(var file:files){
                    withinBudget(started,limit);var first=secureState(file.path,uid,false);
                    check(first.matches(file)&&first.equals(leaves.get(file.path)));
                    String hash=digest(file.path,file.bytes,started,limit);
                    check(first.equals(secureState(file.path,uid,false))&&file.sha256.equals(hash));
                }
                checkDirectories(started,limit);withinBudget(started,limit);return true;
            }catch(IOException|RuntimeException e){return false;}
        }
        private void checkDirectories(long started,long limit)throws IOException{
            for(Path root:roots){withinBudget(started,limit);check(root.toRealPath().equals(root));}
            for(var entry:directories.entrySet()){
                withinBudget(started,limit);check(entry.getValue().sameDirectory(secureState(entry.getKey(),uid,true)));
            }
        }
    }
    static FrozenFiles freezeFiles(Collection<FrozenFile> incoming,String uid){
        return mergeFiles(List.of(),incoming,uid);
    }
    static FrozenFiles mergeFiles(Collection<FrozenFiles> inherited,Collection<FrozenFile> incoming,String uid){
        try{
            check(inherited!=null&&incoming!=null);var all=new ArrayList<FrozenFile>(incoming);
            for(var group:inherited){check(group!=null);all.addAll(group.files);}
            return new FrozenFiles(all,uid,inherited);
        }catch(IOException|RuntimeException e){throw untrusted();}
    }
    static void withinBudget(long started,long limit){
        long elapsed=System.nanoTime()-started;check(limit>0&&limit<=STARTUP_BUDGET_NANOS&&elapsed>=0&&elapsed<=limit);
    }
    private record NodeState(Object key,long bytes,FileTime modified,long uid,int mode,boolean directory){
        boolean matches(FrozenFile file){return key.equals(file.fileKey)&&bytes==file.bytes&&modified.equals(file.modifiedAt);}
        boolean sameDirectory(NodeState other){return key.equals(other.key)&&uid==other.uid&&mode==other.mode&&directory&&other.directory;}
    }
    private static NodeState secureState(Path path,String uid,boolean directory)throws IOException{
        var a=Files.readAttributes(path,"unix:uid,mode,fileKey,size,lastModifiedTime,isDirectory,isRegularFile,isSymbolicLink",LinkOption.NOFOLLOW_LINKS);
        long owner=((Number)a.get("uid")).longValue();int mode=((Number)a.get("mode")).intValue();
        check(!Boolean.TRUE.equals(a.get("isSymbolicLink"))&&Boolean.TRUE.equals(a.get(directory?"isDirectory":"isRegularFile")));
        check(Long.toString(owner).equals(uid)&&(mode&(directory?0077:0022))==0&&a.get("fileKey")!=null);
        return new NodeState(a.get("fileKey"),((Number)a.get("size")).longValue(),(FileTime)a.get("lastModifiedTime"),owner,mode,directory);
    }
    static String digest(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw untrusted();}}
    static String digest(Path path){
        return digest(path,MAX_JAR_BYTES,System.nanoTime());
    }
    private static String digest(Path path,long maxBytes,long started){
        return digest(path,maxBytes,started,STARTUP_BUDGET_NANOS);
    }
    private static String digest(Path path,long maxBytes,long started,long limit){
        withinBudget(started,limit);
        try(var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
            var hash=MessageDigest.getInstance("SHA-256");byte[] block=new byte[65536];long total=0;int n;
            while((n=in.read(block))!=-1){total+=n;check(total<=maxBytes);withinBudget(started,limit);hash.update(block,0,n);}
            withinBudget(started,limit);return HexFormat.of().formatHex(hash.digest());
        }catch(Exception e){throw untrusted();}
    }
    /** Target keeps server-returned bytes; local containment is checked separately against actual real paths. */
    static void localPaths(OpeningCoverageDiagnosticOwner.Target target,LocalHost host){
        validate(target);validate(host);
        try {
            if(ACCEPTANCE_ROOT.equals(host.cycleRoot())){
                // env-trust-20261119 §2 acceptance branch: identical containment rules bound to ACCEPTANCE_ROOT.
                Path expected=Path.of(ACCEPTANCE_ROOT).toRealPath();check(host.cycleRoot().equals(expected.toString()));
                check(Path.of(target.socket()).toRealPath().equals(expected.resolve("mysql.sock").toRealPath()));
                check(Path.of(target.dataDirectory()).toRealPath().equals(expected.resolve("mysql-data").toRealPath()));
                check(Path.of(target.socket()).toRealPath().getParent().equals(expected));
                check(Path.of(target.dataDirectory()).toRealPath().equals(expected.resolve("mysql-data")));
            }else{
                Path expected=Path.of(CYCLE_ROOT).toRealPath();check(host.cycleRoot().equals(expected.toString()));
                check(Path.of(target.socket()).toRealPath().equals(expected.resolve("mysql.sock").toRealPath()));
                check(Path.of(target.dataDirectory()).toRealPath().equals(expected.resolve("mysql-data").toRealPath()));
                check(Path.of(target.socket()).toRealPath().getParent().equals(expected));
                check(Path.of(target.dataDirectory()).toRealPath().equals(expected.resolve("mysql-data")));
            }
        }catch(IOException|RuntimeException e){throw untrusted();}
    }
    private static void budget(long started){check(System.nanoTime()-started<STARTUP_BUDGET_NANOS);}
    private static FrozenFile frozen(Path root,String relative,Path p,BasicFileAttributes a,String hash){return new FrozenFile(root,relative,p,hash,a.size(),a.fileKey(),a.lastModifiedTime());}
    private static BasicFileAttributes attributes(Path p)throws IOException{var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);check(a.isRegularFile()&&a.fileKey()!=null);return a;}
    private static boolean same(BasicFileAttributes a,BasicFileAttributes b){return a.size()==b.size()&&Objects.equals(a.fileKey(),b.fileKey())&&a.lastModifiedTime().equals(b.lastModifiedTime());}
    private OpeningLocalBootstrapFiles(){}
}
