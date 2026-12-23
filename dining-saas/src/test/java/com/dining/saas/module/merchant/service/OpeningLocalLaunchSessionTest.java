package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.lang.reflect.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningLocalLaunchSession.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.encode;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.hash;

/** SYNTHETIC_TEST_ONLY reflection reaches private time boundaries; never a production provider. */
class OpeningLocalLaunchSessionTest {
    static final long NANO=9_000_000_000L;
    static Object invoke(Object instance,String name,Class<?>[] types,Object...args){
        try{var method=OpeningLocalLaunchSession.class.getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(instance,args);}
        catch(InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw new AssertionError(e.getCause());}
        catch(Exception e){throw new AssertionError(e);}
    }
    static LocalLaunchPermit lifetime(LocalLaunchPermit p,long duration){return new LocalLaunchPermit(p.version(),p.cycleId(),p.permitId(),p.launchId(),p.purpose(),p.mode(),p.target(),p.localHost(),p.ownershipRecordHash(),p.authorizationRefHash(),p.executable(),p.runtimeManifestHash(),p.configHash(),p.entryScope(),p.issuedAt(),p.issuedAt()+duration,p.issuerArtifactHash());}
    static LocalLaunchPermit history(){var p=permit();return new LocalLaunchPermit(1,CYCLE,"00000000-0000-0000-0000-000000000003",p.launchId(),"LOCAL_HISTORY_READ",null,p.target(),p.localHost(),null,AUTH,p.executable(),p.runtimeManifestHash(),p.configHash(),List.of("ShopResourceService.create"),NOW,NOW+10000,ISSUER);}
    static final class Fixture {
        final OpeningLocalLaunchSession session;final LocalLaunchPermit w,h;final Consumption consumed;final String consumedHash;
        Fixture(LocalLaunchPermit w,LocalLaunchPermit h){
            this.w=w;this.h=h;
            try{var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);ctor.setAccessible(true);session=ctor.newInstance("201",NOW-100,"101",NOW-1000,w,h,NOW,NANO);}
            catch(InvocationTargetException e){throw (RuntimeException)e.getCause();}catch(Exception e){throw new AssertionError(e);}
            consumed=new Consumption(1,LAUNCH,"CONSUMED","201",NOW-100,"101",NOW-1000,w==null?null:hash(encode(w)),h==null?null:hash(encode(h)),NOW);consumedHash=hash(encode(consumed));
        }
        Heartbeat heartbeat(String seq,boolean write,boolean history){return new Heartbeat(1,LAUNCH,"201",NOW-100,consumedHash,seq,write,history);}
        void activate(){ack(consumed,consumedHash,heartbeat("1",true,true),0);}
        void ack(Consumption c,String hash,Heartbeat first,long delta){invoke(session,"consumedAt",new Class[]{Consumption.class,String.class,Heartbeat.class,long.class},c,hash,first,NANO+delta);}
        void beat(String seq,long delta,boolean write,boolean history){invoke(session,"heartbeatAt",new Class[]{Heartbeat.class,long.class},heartbeat(seq,write,history),NANO+delta);}
        void require(String kind,String entry,long delta){
            try{var field=OpeningLocalLaunchSession.class.getDeclaredField(kind);field.setAccessible(true);var lease=field.get(session);Class<?> type=Class.forName(OpeningLocalLaunchSession.class.getName()+"$Lease");invoke(session,"requireAt",new Class[]{type,String.class,long.class},lease,entry,NANO+delta);}
            catch(ReflectiveOperationException e){throw new AssertionError(e);}
        }
        void write(long delta){require("write","ShopResourceService.create",delta);}
        void read(long delta){require("history","ShopResourceService.create",delta);}
    }
    Fixture both(){return new Fixture(lifetime(permit(),5000),history());}
    static void environment(Fixture f,Runnable check){
        try{var field=OpeningLocalLaunchSession.class.getDeclaredField("environmentMemory");field.setAccessible(true);field.set(f.session,check);}
        catch(Exception e){throw new AssertionError(e);}
    }
    @Test void delayedHandshakeKeepsTransportLiveUntilPostConsumptionEnvironmentIsVerified(){
        var f=new Fixture(lifetime(permit(),30000),lifetime(history(),30000));var healthy=new java.util.concurrent.atomic.AtomicBoolean();var checked=new java.util.concurrent.atomic.AtomicInteger();
        environment(f,()->{checked.incrementAndGet();OpeningLocalBootstrapProtocol.check(healthy.get());});
        f.ack(f.consumed,f.consumedHash,f.heartbeat("1",true,true),5_000_000_000L);
        f.beat("2",5_500_000_000L,true,true);assertEquals(0,checked.get());
        healthy.set(true);invoke(f.session,"environmentVerifiedAt",new Class[]{long.class},NANO+5_700_000_000L);
        f.write(5_700_000_000L);f.read(5_700_000_000L);assertEquals(3,checked.get());
        healthy.set(false);rejected(()->f.write(5_800_000_000L));healthy.set(true);rejected(()->f.read(5_800_000_000L));
    }
    @Test void consumedTransportCannotExposeBusinessBeforeEnvironmentActivation(){
        var f=both();environment(f,()->{});f.activate();f.beat("2",500_000_000L,true,true);
        rejected(()->f.write(500_000_000L));rejected(()->invoke(f.session,"environmentVerifiedAt",new Class[]{long.class},NANO+600_000_000L));
    }
    @ParameterizedTest @ValueSource(strings={"disconnected","stale-heartbeat","bad-environment","duplicate-heartbeat"})
    void environmentActivationCannotRepairARejectedTransportOrValidation(String fault){
        var f=both();var valid=new java.util.concurrent.atomic.AtomicBoolean(true);environment(f,()->OpeningLocalBootstrapProtocol.check(valid.get()));f.activate();
        long delta=0;
        switch(fault){case "disconnected"->f.session.disconnected();case "stale-heartbeat"->delta=3_000_000_001L;case "bad-environment"->valid.set(false);default->rejected(()->f.beat("1",0,true,true));}
        long at=NANO+delta;rejected(()->invoke(f.session,"environmentVerifiedAt",new Class[]{long.class},at));valid.set(true);
        rejected(()->invoke(f.session,"environmentVerifiedAt",new Class[]{long.class},at));rejected(()->f.read(0));
    }
    @Test void noLeaseBeforeDurableConsumptionAndFirstValidHeartbeat(){var f=both();rejected(()->f.write(0));rejected(f::activate);}
    @Test void consumptionActivatesTwoDistinctImmutableLeases(){var f=both();f.activate();f.write(0);f.read(0);f.beat("2",1_000_000_000L,true,true);f.write(1_000_000_000L);f.read(1_000_000_000L);}
    @ParameterizedTest @ValueSource(strings={"hash","pid","start","parent","parent-start","launch","state","write-hash","history-hash","early","late","sequence"})
    void everyDurableConsumptionIdentityMustMatchTheActualLaunch(String kind){
        var f=both();var node=tree(f.consumed);String digest=f.consumedHash;Heartbeat beat=f.heartbeat("1",true,true);
        switch(kind){
            case "hash"->digest="1".repeat(64);case "pid"->node.put("applicationPid","202");case "start"->node.put("applicationStartedAt",NOW-101);case "parent"->node.put("launcherPid","102");
            case "parent-start"->node.put("launcherStartedAt",NOW-1001);case "launch"->node.put("launchId",ID);case "state"->node.put("state","ISSUED");
            case "write-hash"->node.put("writePermitHash","1".repeat(64));case "history-hash"->node.putNull("historyPermitHash");case "early"->node.put("consumedAt",NOW-1);case "late"->node.put("consumedAt",NOW+60001);
            default->beat=f.heartbeat("2",true,true);
        }
        var c=OpeningCoverageCodec.JSON.convertValue(node,Consumption.class);if(!kind.equals("hash"))digest=hash(encode(c));String value=digest;var h=beat;
        rejected(()->f.ack(c,value,h,0));rejected(f::activate);
    }
    @Test void duplicateConsumptionCannotReopenAnAlreadyActiveLaunch(){var f=both();f.activate();rejected(f::activate);rejected(()->f.read(0));}
    @ParameterizedTest @ValueSource(strings={"2","0","1","4","-1","01","9223372036854775807"})
    void heartbeatSequenceMustBeStrictAndCannotRepairFailure(String seq){var f=both();f.activate();f.beat("2",500_000_000L,true,true);rejected(()->f.beat(seq,1_000_000_000L,true,true));rejected(()->f.beat("3",1_100_000_000L,true,true));rejected(()->f.read(1_100_000_000L));}
    @Test void missedHeartbeatsAreCheckedAtEntryWithoutDependingOnWatchdogScheduling(){var f=both();f.activate();f.write(3_000_000_000L);rejected(()->f.read(3_000_000_001L));rejected(()->f.beat("2",3_000_000_002L,true,true));}
    @Test void lateHeartbeatCannotResurrectAnUnobservedExpiredChannel(){var f=both();f.activate();rejected(()->f.beat("2",3_000_000_001L,true,true));rejected(()->f.write(3_000_000_001L));}
    @Test void writeExpirationDoesNotInvalidateHistoryAndIsStickyAcrossNewHeartbeats(){
        var f=both();f.activate();for(int i=1;i<=5;i++)f.beat(""+(i+1),i*1_000_000_000L,true,true);
        rejected(()->f.write(5_000_000_000L));f.read(5_000_000_000L);f.beat("7",6_000_000_000L,true,true);rejected(()->f.write(6_000_000_000L));f.read(6_000_000_000L);
    }
    @Test void historyExpirationDoesNotAutomaticallyInvalidateWrite(){
        var f=new Fixture(lifetime(permit(),10000),lifetime(history(),1000));f.activate();f.beat("2",1_000_000_000L,true,true);rejected(()->f.read(1_000_000_000L));f.write(1_000_000_000L);
    }
    @ParameterizedTest @ValueSource(strings={"write","history","disconnect"})
    void explicitRevocationHasTheDocumentedScope(String kind){
        var f=both();f.activate();switch(kind){case "write"->f.session.revokeWrite();case "history"->f.session.revokeHistory();default->f.session.disconnected();}
        if(kind.equals("write")){rejected(()->f.write(0));f.read(0);}else if(kind.equals("history")){f.write(0);rejected(()->f.read(0));}else{rejected(()->f.write(0));rejected(()->f.read(0));}
    }
    @Test void heartbeatRevocationCannotBeUndoneByALaterAllowedBit(){var f=both();f.activate();f.beat("2",500_000_000L,false,true);f.read(500_000_000L);rejected(()->f.write(500_000_000L));f.beat("3",1_000_000_000L,true,true);rejected(()->f.write(1_000_000_000L));f.read(1_000_000_000L);}
    @Test void historyOnlyCannotObtainWriteEvenWithAValidConsumedLaunch(){var f=new Fixture(null,history());f.activate();f.read(0);rejected(()->f.write(0));f.read(0);}
    @Test void invalidHistoryScopeCannotUseTheWriteEntrySet(){var f=both();f.activate();rejected(()->f.require("history","PlatformMerchantService.onboard",0));f.write(0);}
    @Test void elapsedTimeCannotMoveBeforeBoot(){var f=both();f.activate();rejected(()->f.read(-1));rejected(()->f.read(0));}
    @Test void handshakeDeadlineUsesMonotonicTime(){var f=new Fixture(permit(),lifetime(history(),3_600_000));rejected(()->f.ack(f.consumed,f.consumedHash,f.heartbeat("1",true,true),60_000_000_001L));}
}
