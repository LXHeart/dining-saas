package com.dining.saas.module.merchant.service;

import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalLaunchSession.*;

/** The loader owns these inherited pipes. Only this reader may deliver launcher messages to its session. */
final class OpeningLocalLaunchChannel implements AutoCloseable {
    record Hello(int version,String launchId,String inputHash,String applicationPid,long applicationStartedAt) {}
    record Acknowledgement(int version,String launchId,String inputHash,String consumptionHash,Heartbeat firstHeartbeat) {}
    static void validate(Hello h){check(h!=null&&h.version==1);uuid(h.launchId);sha(h.inputHash);decimal(h.applicationPid,false);timestamp(h.applicationStartedAt);}
    static void validate(Acknowledgement a){
        check(a!=null&&a.version==1);uuid(a.launchId);sha(a.inputHash);sha(a.consumptionHash);OpeningLocalLaunchSession.validate(a.firstHeartbeat);
        check(a.launchId.equals(a.firstHeartbeat.launchId())&&a.consumptionHash.equals(a.firstHeartbeat.consumptionHash())&&"1".equals(a.firstHeartbeat.sequence()));
    }
    private final InputStream commands;
    private final OpeningLocalLaunchSession session;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final CompletableFuture<Void> activated=new CompletableFuture<>();
    private volatile OpeningLocalBootstrapFiles.FrozenFile consumedFile;
    private OpeningLocalLaunchChannel(InputStream commands,OpeningLocalLaunchSession session){this.commands=commands;this.session=session;}

    /** Not a lease factory: a session must already bind the actual frozen java-jar runtime and its input. */
    static OpeningLocalLaunchChannel connect(InputStream commands,OutputStream notices,Path root,String uid,String inputHash,OpeningLocalLaunchSession session){
        check(commands!=null&&notices!=null&&session!=null);var channel=new OpeningLocalLaunchChannel(commands,session);
        try{
            Hello hello=session.hello(inputHash);long remaining=session.handshakeRemainingNanos();
            Thread reader=new Thread(()->channel.receive(notices,root,uid,hello),"opening-local-launch-channel");reader.setDaemon(true);reader.start();
            channel.activated.get(remaining,TimeUnit.NANOSECONDS);return channel;
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();channel.close();throw untrusted();}
        catch(Exception error){channel.close();throw untrusted();}
    }
    private void receive(OutputStream notices,Path root,String uid,Hello hello){
        try{
            OpeningLocalLaunchFrames.write(notices,"HELLO",encode(hello));
            var frame=OpeningLocalLaunchFrames.read(commands);check(frame.type().equals("ACK"));
            var ack=parse(frame.json(),Acknowledgement.class);check(hello.launchId.equals(ack.launchId)&&hello.inputHash.equals(ack.inputHash));
            var durable=OpeningLocalBootstrapFiles.readExpected(root,"launches/"+hello.launchId+"/consumed.json",ack.consumptionHash,uid);
            var consumption=parse(durable.text(),Consumption.class);check(!closed.get());
            session.consumed(consumption,durable.file().sha256(),ack.firstHeartbeat);
            consumedFile=durable.file();activated.complete(null);
            while(!closed.get()){
                frame=OpeningLocalLaunchFrames.read(commands);check(frame.type().equals("HEARTBEAT"));
                var beat=parse(frame.json(),Heartbeat.class);check(!closed.get());session.heartbeat(beat);
            }
        }catch(Exception failure){session.disconnected();activated.completeExceptionally(untrusted());}
        finally{close();}
    }
    /** For the loader/watchdog only; source owners never call file verification. */
    OpeningLocalBootstrapFiles.FrozenFile consumedFile(){check(consumedFile!=null&&!closed.get());return consumedFile;}
    @Override public void close(){
        session.disconnected();activated.completeExceptionally(untrusted());
        if(closed.compareAndSet(false,true))try{commands.close();}catch(IOException ignored){}
    }
}
