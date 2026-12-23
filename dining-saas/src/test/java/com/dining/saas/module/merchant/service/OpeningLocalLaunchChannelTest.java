package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningLocalLaunchSession.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real OS pipes and files, SYNTHETIC_TEST_ONLY lease/runtime fixture. Not a verified application launch. */
class OpeningLocalLaunchChannelTest {
    @TempDir Path temp;
    static final String INPUT_HASH="9".repeat(64);
    static final String SERVER="""
        import sys,json,time
        def read():
            prefix,kind,size=sys.stdin.buffer.readline().decode('ascii').rstrip('\\n').split(' ')
            assert prefix=='OPENING-LOCAL/1' and kind=='HELLO'
            raw=sys.stdin.buffer.read(int(size)); assert sys.stdin.buffer.read(1)==b'\\n'
            hello=json.loads(raw); assert hello['inputHash']==sys.argv[3]
        def send(kind,raw):
            data=raw.encode('utf-8');sys.stdout.buffer.write(('OPENING-LOCAL/1 '+kind+' '+str(len(data))+'\\n').encode()+data+b'\\n');sys.stdout.buffer.flush()
        read()
        mode,ack=sys.argv[1:3]
        if mode=='timeout':
            time.sleep(5);sys.exit(0)
        if mode=='truncated':
            sys.stdout.buffer.write(b'OPENING-LOCAL/1 ACK 1000\\n{}');sys.stdout.buffer.flush();sys.exit(0)
        if mode=='wrong-type':
            send('HEARTBEAT',ack);sys.exit(0)
        send('ACK',ack)
        beat=json.loads(ack)['firstHeartbeat']
        if mode=='duplicate-ack':
            time.sleep(.1);send('ACK',ack);time.sleep(5);sys.exit(0)
        for i in range(2,100):
            time.sleep(.1)
            beat['sequence']='1' if mode=='replay' else str(i)
            send('HEARTBEAT',json.dumps(beat,separators=(',',':')))
        """;
    static final class Fixture {
        final OpeningLocalLaunchSession session;final Consumption consumption;final Heartbeat first;
        final OpeningLocalLaunchChannel.Acknowledgement ack;
        Fixture(boolean nearDeadline){
            var w=permit();var h=OpeningLocalLaunchSessionTest.history();
            long bootNow=nearDeadline?NOW+59500:NOW;
            if(nearDeadline)h=OpeningLocalLaunchSessionTest.lifetime(h,100000);
            try{
                var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);
                ctor.setAccessible(true);session=ctor.newInstance("201",NOW-100,"101",NOW-1000,w,h,bootNow,System.nanoTime());
            }catch(Exception e){throw new AssertionError(e);}
            consumption=new Consumption(1,LAUNCH,"CONSUMED","201",NOW-100,"101",NOW-1000,hash(encode(w)),hash(encode(h)),bootNow);
            first=new Heartbeat(1,LAUNCH,"201",NOW-100,hash(encode(consumption)),"1",true,true);
            ack=new OpeningLocalLaunchChannel.Acknowledgement(1,LAUNCH,INPUT_HASH,hash(encode(consumption)),first);
        }
    }
    Path root()throws Exception{Path root=temp.toRealPath();Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));return root;}
    String uid(){return Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());}
    Path save(Path root,Fixture f)throws Exception{
        Path launches=Files.createDirectory(root.resolve("launches"));Path launch=Files.createDirectory(launches.resolve(LAUNCH));
        Files.setPosixFilePermissions(launches,PosixFilePermissions.fromString("rwx------"));Files.setPosixFilePermissions(launch,PosixFilePermissions.fromString("rwx------"));
        Path consumed=Files.writeString(launch.resolve("consumed.json"),encode(f.consumption),StandardOpenOption.CREATE_NEW);
        Files.setPosixFilePermissions(consumed,PosixFilePermissions.fromString("rw-------"));return consumed;
    }
    Process server(String mode,String ack)throws IOException{return new ProcessBuilder("python3","-u","-c",SERVER,mode,ack,INPUT_HASH).redirectError(ProcessBuilder.Redirect.INHERIT).start();}
    void stop(Process process)throws Exception{process.destroy();if(!process.waitFor(2,TimeUnit.SECONDS)){process.destroyForcibly();assertTrue(process.waitFor(2,TimeUnit.SECONDS));}}
    OpeningLocalLaunchChannel connect(Process process,Path root,Fixture f){return OpeningLocalLaunchChannel.connect(process.getInputStream(),process.getOutputStream(),root,uid(),INPUT_HASH,f.session);}
    void eventuallyRevoked(Fixture f)throws Exception{
        long until=System.nanoTime()+4_000_000_000L;
        while(System.nanoTime()<until){try{f.session.requireWrite("ShopResourceService.create");}catch(com.dining.saas.common.BizException expected){rejected(()->f.session.requireHistory("ShopResourceService.create"));return;}Thread.sleep(10);}
        fail("pipe failure did not revoke both capabilities");
    }
    @Test void actualPipeHandshakeRequiresDurableRecordThenDisconnectionRevokesBoth()throws Exception{
        var f=new Fixture(false);Path root=root();save(root,f);Process process=server("normal",encode(f.ack));
        try(var channel=connect(process,root,f)){
            assertEquals(hash(encode(f.consumption)),channel.consumedFile().sha256());
            var w=f.session.requireWrite("ShopResourceService.create");var h=f.session.requireHistory("ShopResourceService.create");
            assertNotEquals(w.identity(),h.identity());stop(process);eventuallyRevoked(f);rejected(()->w.check("ShopResourceService.create"));
        }finally{if(process.isAlive())stop(process);}
    }
    @ParameterizedTest @ValueSource(strings={"missing","changed","symlink","writable","wrong-launch","wrong-input","wrong-consumption","wrong-type","truncated"})
    void acknowledgementOrFileFailureNeverActivates(String kind)throws Exception{
        var f=new Fixture(false);Path root=root();Path file=save(root,f);var ack=tree(f.ack);String mode="normal";
        switch(kind){
            case "missing"->Files.delete(file);
            case "changed"->Files.writeString(file,encode(f.consumption)+" ");
            case "symlink"->{Path other=file.resolveSibling("other.json");Files.move(file,other);Files.createSymbolicLink(file,other);}
            case "writable"->Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-rw----"));
            case "wrong-launch"->ack.put("launchId",ID);
            case "wrong-input"->ack.put("inputHash","8".repeat(64));
            case "wrong-consumption"->ack.put("consumptionHash","8".repeat(64));
            default->mode=kind;
        }
        Process process=server(mode,encode(ack));try{rejected(()->connect(process,root,f));rejected(()->f.session.requireWrite("ShopResourceService.create"));rejected(()->f.session.requireHistory("ShopResourceService.create"));}
        finally{stop(process);}
    }
    @ParameterizedTest @ValueSource(strings={"duplicate-ack","replay"})
    void protocolReplayAfterActivationPermanentlyRevokes(String mode)throws Exception{
        var f=new Fixture(false);Path root=root();save(root,f);Process process=server(mode,encode(f.ack));
        try(var channel=connect(process,root,f)){eventuallyRevoked(f);rejected(()->f.session.heartbeat(f.first));}finally{stop(process);}
    }
    @Test void stalledLauncherCannotExtendMonotonicHandshakeDeadline()throws Exception{
        var f=new Fixture(true);Path root=root();save(root,f);Process process=server("timeout",encode(f.ack));long start=System.nanoTime();
        try{rejected(()->connect(process,root,f));assertTrue(System.nanoTime()-start<2_000_000_000L);rejected(()->f.session.requireWrite("ShopResourceService.create"));}
        finally{stop(process);}
    }
    @Test void framingCountsUtf8BytesAndDoesNotConsumeTheNextFrame()throws Exception{
        var out=new ByteArrayOutputStream();OpeningLocalLaunchFrames.write(out,"HELLO","{\"text\":\"中文\"}");OpeningLocalLaunchFrames.write(out,"ACK","{}");
        var in=new ByteArrayInputStream(out.toByteArray());assertEquals("{\"text\":\"中文\"}",OpeningLocalLaunchFrames.read(in).json());assertEquals("ACK",OpeningLocalLaunchFrames.read(in).type());
    }
    @ParameterizedTest @ValueSource(strings={"prefix","unknown","zero","leading-zero","too-large","too-long-header","truncated","extra-space","crlf","no-delimiter","utf8","bom"})
    void framingRejectsMalformedInputBeforeDecodingItsPayload(String kind){
        byte[] bytes=switch(kind){
            case "prefix"->"OTHER/1 ACK 2\n{}\n".getBytes(StandardCharsets.UTF_8);
            case "unknown"->"OPENING-LOCAL/1 RESET 2\n{}\n".getBytes(StandardCharsets.UTF_8);
            case "zero"->"OPENING-LOCAL/1 ACK 0\n\n".getBytes(StandardCharsets.UTF_8);
            case "leading-zero"->"OPENING-LOCAL/1 ACK 02\n{}\n".getBytes(StandardCharsets.UTF_8);
            case "too-large"->"OPENING-LOCAL/1 ACK 524289\n".getBytes(StandardCharsets.UTF_8);
            case "too-long-header"->("x".repeat(81)+"\n").getBytes(StandardCharsets.UTF_8);
            case "truncated"->"OPENING-LOCAL/1 ACK 20\n{}".getBytes(StandardCharsets.UTF_8);
            case "extra-space"->"OPENING-LOCAL/1 ACK  2\n{}\n".getBytes(StandardCharsets.UTF_8);
            case "crlf"->"OPENING-LOCAL/1 ACK 2\r\n{}\n".getBytes(StandardCharsets.UTF_8);
            case "no-delimiter"->"OPENING-LOCAL/1 ACK 2\n{}".getBytes(StandardCharsets.UTF_8);
            case "utf8"->{var b="OPENING-LOCAL/1 ACK 1\nX\n".getBytes(StandardCharsets.UTF_8);b[b.length-2]=(byte)0xff;yield b;}
            default->"OPENING-LOCAL/1 ACK 5\n\ufeff{}\n".getBytes(StandardCharsets.UTF_8);
        };
        assertThrows(Exception.class,()->OpeningLocalLaunchFrames.read(new ByteArrayInputStream(bytes)));
    }
}
