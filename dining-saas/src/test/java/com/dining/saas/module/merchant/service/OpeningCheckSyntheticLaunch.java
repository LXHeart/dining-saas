package com.dining.saas.module.merchant.service;

import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/**
 * SYNTHETIC_TEST_ONLY. Explicit private reflection; never packaged or enabled through a profile.
 * Carries the eight protocol-named CHECK/MATERIAL/Rehearsal entries of T-RESUME-CHECK-20261111:
 * the four save entries are both write and history scope, the four request entries are history scope only.
 * Issuance stays bypassed; gate, session, leases, physical binding and owners are the real production objects.
 */
public final class OpeningCheckSyntheticLaunch implements AutoCloseable {
    public static final List<String> WRITE_SCOPE=List.of(
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP");
    public static final List<String> HISTORY_SCOPE=List.of(
            "OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningRehearsalService.request#TRIAL_CREATE","OpeningRehearsalService.request#TRIAL_STEP",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP");
    /** The PROFILE pair every existing synthetic history permit already carries. */
    public static final List<String> PROFILE_HISTORY=List.of("OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save");
    private final OpeningCoverageEntryGate gate;
    private final OpeningLocalLaunchSession session;
    private final ScheduledExecutorService beats;
    private long sequence=1;
    private OpeningCheckSyntheticLaunch(OpeningCoverageEntryGate gate,OpeningLocalLaunchSession session,String consumptionHash,String launch,long start){
        this.gate=gate;this.session=session;
        beats=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"SYNTHETIC_TEST_ONLY-check-heartbeat");t.setDaemon(true);return t;});
        beats.scheduleAtFixedRate(()->{try{session.heartbeat(new OpeningLocalLaunchSession.Heartbeat(1,launch,"201",start,consumptionHash,Long.toString(++sequence),true,true));}catch(RuntimeException ignored){}},100,100,TimeUnit.MILLISECONDS);
    }
    /** Exactly the eight CHECK/MATERIAL/Rehearsal entries. */
    public static OpeningCheckSyntheticLaunch attach(OpeningCoverageEntryGate gate,JdbcTemplate jdbc){
        return attachWithExtraScope(gate,jdbc,null,null);
    }
    /** Combined scope for fixtures whose parent launch also carries PROFILE/MENU entries (the MENU extra-scope pattern). */
    public static OpeningCheckSyntheticLaunch attachWithExtraScope(OpeningCoverageEntryGate gate,JdbcTemplate jdbc,Collection<String> extraWrite,Collection<String> extraHistory){
        var write=new TreeSet<String>(WRITE_SCOPE);if(extraWrite!=null)write.addAll(extraWrite);
        var history=new TreeSet<String>(HISTORY_SCOPE);if(extraHistory!=null)history.addAll(extraHistory);
        return attachExact(gate,jdbc,List.copyOf(write),List.copyOf(history));
    }
    /** Negative fixtures choose both scopes explicitly; lists must already be strictly ordered. */
    public static OpeningCheckSyntheticLaunch attachExact(OpeningCoverageEntryGate gate,JdbcTemplate jdbc,List<String> writeScope,List<String> historyScope){
        try{
            // A real bundle never issues a write entry with a persisted request key without its history entry.
            for(String entry:writeScope)if(HISTORY_ENTRIES.contains(entry)&&!historyScope.contains(entry))throw new AssertionError("write entry lacks history scope: "+entry);
            var target=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
            var wn=OpeningLocalBootstrapProtocolTest.tree(OpeningLocalBootstrapProtocolTest.permit());var hn=OpeningLocalBootstrapProtocolTest.tree(OpeningLocalLaunchSessionTest.history());
            long now=System.currentTimeMillis();
            for(var node:List.of(wn,hn)){node.set("target",JSON.valueToTree(target));node.put("issuedAt",now);node.put("expiresAt",now+3600000);}
            wn.set("entryScope",JSON.valueToTree(writeScope));
            hn.set("entryScope",JSON.valueToTree(historyScope));
            var w=JSON.treeToValue(wn,LocalLaunchPermit.class);var h=JSON.treeToValue(hn,LocalLaunchPermit.class);
            var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);
            ctor.setAccessible(true);var session=ctor.newInstance("201",now-100,"101",now-1000,w,h,now,System.nanoTime());
            var consumed=new OpeningLocalLaunchSession.Consumption(1,w.launchId(),"CONSUMED","201",now-100,"101",now-1000,hash(encode(w)),hash(encode(h)),now);
            String hash=hash(encode(consumed));session.consumed(consumed,hash,new OpeningLocalLaunchSession.Heartbeat(1,w.launchId(),"201",now-100,hash,"1",true,true));
            var field=OpeningCoverageEntryGate.class.getDeclaredField("session");field.setAccessible(true);if(field.get(gate)!=null)throw new AssertionError("synthetic launch already installed");field.set(gate,session);
            return new OpeningCheckSyntheticLaunch(gate,session,hash,w.launchId(),now-100);
        }catch(Exception e){throw new AssertionError(e);}
    }
    public void revokeWrite(){session.revokeWrite();}
    public void revokeHistory(){session.revokeHistory();}
    public void disconnect(){session.disconnected();}
    @Override public void close(){
        beats.shutdownNow();session.disconnected();
        try{var field=OpeningCoverageEntryGate.class.getDeclaredField("session");field.setAccessible(true);if(field.get(gate)==session)field.set(gate,null);}
        catch(Exception e){throw new AssertionError(e);}
    }
}
