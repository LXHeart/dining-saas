package com.dining.saas.module.merchant.service;

import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Fail-closed per-process lease state. No file/network/database work is performed after activation. */
final class OpeningLocalLaunchSession implements OpeningDeploymentAuthority {
    record Consumption(int version,String launchId,String state,String applicationPid,long applicationStartedAt,
            String launcherPid,long launcherStartedAt,String writePermitHash,String historyPermitHash,long consumedAt) {}
    record Heartbeat(int version,String launchId,String applicationPid,long applicationStartedAt,String consumptionHash,
            String sequence,boolean writeAllowed,boolean historyAllowed) {}
    static void validate(Consumption c){
        check(c!=null&&c.version==1&&"CONSUMED".equals(c.state));uuid(c.launchId);
        decimal(c.applicationPid,false);decimal(c.launcherPid,false);timestamp(c.applicationStartedAt);timestamp(c.launcherStartedAt);timestamp(c.consumedAt);
        check(c.launcherStartedAt<=c.applicationStartedAt&&c.applicationStartedAt<=c.consumedAt&&!c.applicationPid.equals(c.launcherPid));
        check(c.writePermitHash!=null||c.historyPermitHash!=null);if(c.writePermitHash!=null)sha(c.writePermitHash);if(c.historyPermitHash!=null)sha(c.historyPermitHash);
    }
    static void validate(Heartbeat h){
        check(h!=null&&h.version==1);uuid(h.launchId);decimal(h.applicationPid,false);timestamp(h.applicationStartedAt);sha(h.consumptionHash);decimal(h.sequence,false);
    }
    private enum State {WAITING,VERIFYING,ACTIVE,REVOKED}
    private final String launchId,pid,parentPid;
    private final long startedAt,parentStartedAt,bootNano,handshakeNanos;
    private final LegacyWriteLease write;
    private final HistoryReadLease history;
    private State state=State.WAITING;
    private long lastHeartbeat,sequence;
    private String consumptionHash;
    private Runnable environmentMemory;
    private OpeningLocalProfileLoader.VerifiedProfileLaunch environment;

    /** Only a previously verified actual java-jar runtime can enter the production factory. */
    static OpeningLocalLaunchSession awaiting(OpeningLocalProfileLoader.VerifiedProfileLaunch launch){
        check(launch!=null);launch.memory();var runtime=launch.runtime;var bundle=launch.bundle;var approved=launch.approved;long now=System.currentTimeMillis();
        for(var p:permits(bundle.writePermit,bundle.historyPermit))bindings(p,approved.manifest,runtime.artifact.core(),approved.config,approved.approval.target(),approved.approval.localHost(),runtime.artifact.file().sha256(),approved.approval.launcherHash(),now);
        var session=new OpeningLocalLaunchSession(runtime.pid,runtime.startedAt,runtime.parentPid,runtime.parentStartedAt,bundle.writePermit,bundle.historyPermit,now,System.nanoTime());
        session.environment=launch;session.environmentMemory=launch::memory;return session;
    }
    private OpeningLocalLaunchSession(String pid,long start,String parentPid,long parentStart,LocalLaunchPermit writePermit,LocalLaunchPermit historyPermit,long now,long nano){
        check(writePermit!=null||historyPermit!=null);decimal(pid,false);decimal(parentPid,false);timestamp(start);timestamp(parentStart);timestamp(now);
        var permits=permits(writePermit,historyPermit);for(var p:permits){OpeningLocalBootstrapProtocol.validate(p);check(p.issuedAt()<=now&&now-p.issuedAt()<=60000&&now<p.expiresAt());}
        if(writePermit!=null)check(writePermit.purpose().equals("LOCAL_LEGACY_WRITE"));
        if(historyPermit!=null)check(historyPermit.purpose().equals("LOCAL_HISTORY_READ"));
        var first=permits.get(0);launchId=first.launchId();
        for(var p:permits)check(p.launchId().equals(launchId)&&p.target().equals(first.target())&&p.localHost().equals(first.localHost())
                &&p.executable().equals(first.executable())&&p.runtimeManifestHash().equals(first.runtimeManifestHash())&&p.configHash().equals(first.configHash()));
        if(permits.size()==2)check(!writePermit.permitId().equals(historyPermit.permitId()));
        this.pid=pid;startedAt=start;this.parentPid=parentPid;parentStartedAt=parentStart;bootNano=nano;
        handshakeNanos=permits.stream().mapToLong(p->60000-(now-p.issuedAt())).min().orElseThrow()*1_000_000L;
        write=writePermit==null?null:new LegacyWriteLease(writePermit,(writePermit.expiresAt()-now)*1_000_000L);
        history=historyPermit==null?null:new HistoryReadLease(historyPermit,(historyPermit.expiresAt()-now)*1_000_000L);
    }
    private static List<LocalLaunchPermit> permits(LocalLaunchPermit w,LocalLaunchPermit h){var out=new ArrayList<LocalLaunchPermit>();if(w!=null)out.add(w);if(h!=null)out.add(h);return out;}
    synchronized OpeningLocalLaunchChannel.Hello hello(String inputHash){
        sha(inputHash);check(state==State.WAITING);
        return new OpeningLocalLaunchChannel.Hello(1,launchId,inputHash,pid,startedAt);
    }
    synchronized long handshakeRemainingNanos(){
        check(state==State.WAITING);long left=handshakeNanos-elapsed(System.nanoTime());check(left>0);return left;
    }
    /** Caller must read the durable CONSUMED record before passing the launcher's acknowledgement. */
    synchronized void consumed(Consumption record,String durableHash,Heartbeat first){consumedAt(record,durableHash,first,System.nanoTime());}
    private synchronized void consumedAt(Consumption c,String durableHash,Heartbeat first,long nano){
        try{
            check(state==State.WAITING);long elapsed=elapsed(nano);check(elapsed<=handshakeNanos);
            validate(c);
            check(c!=null&&c.version==1&&c.launchId.equals(launchId)&&c.state.equals("CONSUMED")&&c.applicationPid.equals(pid)&&c.applicationStartedAt==startedAt
                    &&c.launcherPid.equals(parentPid)&&c.launcherStartedAt==parentStartedAt);
            sha(durableHash);check(durableHash.equals(hash(encode(c))));
            check(Objects.equals(c.writePermitHash,write==null?null:write.permitHash)&&Objects.equals(c.historyPermitHash,history==null?null:history.permitHash));
            for(var lease:leases())check(c.consumedAt>=lease.permit.issuedAt()&&c.consumedAt-lease.permit.issuedAt()<=60000&&c.consumedAt<lease.permit.expiresAt());
            consumptionHash=durableHash;check(first!=null&&"1".equals(first.sequence));checkHeartbeat(first);state=environmentMemory==null?State.ACTIVE:State.VERIFYING;
            sequence=1;lastHeartbeat=nano;apply(first);
        }catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    synchronized void heartbeat(Heartbeat heartbeat){heartbeatAt(heartbeat,System.nanoTime());}
    private synchronized void heartbeatAt(Heartbeat h,long nano){
        try{
            transport(nano);checkHeartbeat(h);long next=number(h.sequence);check(sequence<Long.MAX_VALUE-1&&next==sequence+1);
            sequence=next;lastHeartbeat=nano;apply(h);
        }catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    /** A consumed pipe may receive heartbeats while the loader finishes external verification. No business lease is usable yet. */
    synchronized void environmentVerified(OpeningLocalProfileLoader.VerifiedProfileLaunch launch){
        try{check(launch!=null&&launch==environment);environmentVerifiedAt(System.nanoTime());}
        catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    private void environmentVerifiedAt(long nano){
        try{check(state==State.VERIFYING&&environmentMemory!=null);transport(nano);environmentMemory.run();state=State.ACTIVE;}
        catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    private void transport(long nano){
        try{check(state==State.VERIFYING||state==State.ACTIVE);elapsed(nano);check(nano-lastHeartbeat>=0&&nano-lastHeartbeat<=3_000_000_000L);}
        catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    private void checkHeartbeat(Heartbeat h){
        validate(h);
        check(h!=null&&h.version==1&&h.launchId.equals(launchId)&&h.applicationPid.equals(pid)&&h.applicationStartedAt==startedAt&&Objects.equals(h.consumptionHash,consumptionHash));
    }
    private void apply(Heartbeat h){if(write!=null&&!h.writeAllowed)write.revoked=true;if(history!=null&&!h.historyAllowed)history.revoked=true;}
    public synchronized LegacyWriteLease requireWrite(String entry){requireAt(write,entry,System.nanoTime());return write;}
    public synchronized HistoryReadLease requireHistory(String entry){requireAt(history,entry,System.nanoTime());return history;}
    public boolean requiresLegacyCreationHistory(){return false;}
    public OpeningCreationAccess.Plan prepareShopCreation(org.springframework.jdbc.core.JdbcTemplate jdbc,long tenant,long shop){
        return prepareCreation(jdbc,OpeningCreationAccess.SHOP,tenant,shop);
    }
    public OpeningCreationAccess.Plan prepareTenantCreation(org.springframework.jdbc.core.JdbcTemplate jdbc,long tenant){
        return prepareCreation(jdbc,OpeningCreationAccess.TENANT,tenant,null);
    }
    private OpeningCreationAccess.Plan prepareCreation(org.springframework.jdbc.core.JdbcTemplate jdbc,String entry,long tenant,Long shop){
        final OpeningLocalLaunchBundle bundle;final LegacyWriteLease lease;
        synchronized(this){
            live(System.nanoTime());check(environment!=null);bundle=environment.bundle;
            // A Profile-only launch has no creation attachment. Reject before a scope failure revokes its valid write lease.
            check(bundle!=null&&bundle.creation!=null&&OpeningCreationSchemaBinding.canCreate(bundle.creation));
            lease=requireWrite(entry);
        }
        // Target binding executes SQL. Heartbeats must not wait on this monitor while a connection is acquired.
        return OpeningCreationAccess.prepare(bundle,lease,jdbc,entry,tenant,shop);
    }
    /** A live deployment permits current authorization reads, but grants no history or write capability. */
    public synchronized Deployment requireDeployment(String entry){
        live(System.nanoTime());check(leases().stream().anyMatch(l->l.permit.entryScope().contains(entry)));
        return new Deployment(entry,leases().get(0).permit.target());
    }
    final class Deployment implements OpeningDeploymentAuthority.Deployment {
        private final String entry;
        private final OpeningCoverageDiagnosticOwner.Target target;
        private Deployment(String entry,OpeningCoverageDiagnosticOwner.Target target){this.entry=entry;this.target=target;}
        public void check(String expected){synchronized(OpeningLocalLaunchSession.this){live(System.nanoTime());OpeningLocalBootstrapProtocol.check(entry.equals(expected));}}
        public void checkDataSource(javax.sql.DataSource source){OpeningLocalBootstrapProtocol.check(source!=null);}
        public OpeningCoverageDiagnosticOwner.Target target(){return target;}
        public void authorize(OpeningDeploymentAuthority.WritePermit lease,String expected){synchronized(OpeningLocalLaunchSession.this){
            check(expected);OpeningLocalBootstrapProtocol.check(lease!=null&&lease==write);requireAt(write,expected,System.nanoTime());
        }}
        public void authorize(OpeningDeploymentAuthority.HistoryPermit lease,String expected){synchronized(OpeningLocalLaunchSession.this){
            check(expected);OpeningLocalBootstrapProtocol.check(lease!=null&&lease==history);requireAt(history,expected,System.nanoTime());
        }}
    }
    private synchronized void requireAt(Lease lease,String entry,long nano){
        live(nano);check(lease!=null);try{lease.require(entry,elapsed(nano));}catch(RuntimeException e){lease.revoked=true;throw untrusted();}
    }
    synchronized void revokeWrite(){if(write!=null)write.revoked=true;}
    synchronized void revokeHistory(){if(history!=null)history.revoked=true;}
    synchronized void disconnected(){revokeAll();}
    private void revokeAll(){state=State.REVOKED;if(write!=null)write.revoked=true;if(history!=null)history.revoked=true;}
    private long elapsed(long nano){long elapsed=nano-bootNano;check(elapsed>=0);return elapsed;}
    private void live(long nano){
        try{check(state==State.ACTIVE);transport(nano);if(environmentMemory!=null)environmentMemory.run();}
        catch(RuntimeException e){revokeAll();throw untrusted();}
    }
    private List<Lease> leases(){var out=new ArrayList<Lease>();if(write!=null)out.add(write);if(history!=null)out.add(history);return out;}
    private abstract class Lease {
        final LocalLaunchPermit permit;final String permitHash;final long durationNanos;boolean revoked;
        private Lease(LocalLaunchPermit p,long duration){permit=p;permitHash=hash(encode(p));durationNanos=duration;}
        final void require(String entry,long elapsed){check(!revoked&&elapsed<durationNanos&&permit.entryScope().contains(entry));}
    }
    final class LegacyWriteLease extends Lease implements OpeningDeploymentAuthority.WritePermit {
        private LegacyWriteLease(LocalLaunchPermit p,long duration){super(p,duration);}
        public void check(String entry){synchronized(OpeningLocalLaunchSession.this){requireAt(this,entry,System.nanoTime());}}
        public String identity(){return permitHash;}
        public void checkDataSource(javax.sql.DataSource source){OpeningLocalBootstrapProtocol.check(source!=null);}
        public OpeningCoverageDiagnosticOwner.Target target(){return permit.target();}
    }
    final class HistoryReadLease extends Lease implements OpeningDeploymentAuthority.HistoryPermit {
        private HistoryReadLease(LocalLaunchPermit p,long duration){super(p,duration);}
        public void check(String entry){synchronized(OpeningLocalLaunchSession.this){requireAt(this,entry,System.nanoTime());}}
        public String identity(){return permitHash;}
        public void checkDataSource(javax.sql.DataSource source){OpeningLocalBootstrapProtocol.check(source!=null);}
        public OpeningCoverageDiagnosticOwner.Target target(){return permit.target();}
    }
}
