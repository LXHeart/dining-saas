package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidence.*;

/** The only production constructor of a verified launch. All other bootstrap objects remain evidence/data. */
@Component
final class OpeningLocalProfileLoader implements SmartInitializingSingleton {
    static final class VerifiedProfileLaunch {
        final OpeningLocalRuntimeArtifact.Current runtime;
        final OpeningLocalLaunchBundle bundle;
        final VerifiedProfilePackage approved;
        final OpeningLocalLauncherIdentity.Current parent;
        final OpeningProfileCustodyEvidence.VerifiedProfileCustody custody;
        final VerifiedProfileAuthorization write,history;
        private final AtomicBoolean revoked=new AtomicBoolean();
        private final FrozenFiles files;
        private FrozenFiles consumedFiles;
        private final Environment environment;
        private volatile long lastChecked;
        private OpeningLocalLaunchSession session;
        private OpeningLocalLaunchChannel channel;
        private Thread watchdog;
        private VerifiedProfileLaunch(OpeningLocalRuntimeArtifact.Current runtime,OpeningLocalLaunchBundle bundle,VerifiedProfilePackage approved,
                OpeningLocalLauncherIdentity.Current parent,OpeningProfileCustodyEvidence.VerifiedProfileCustody custody,
                VerifiedProfileAuthorization write,VerifiedProfileAuthorization history,Environment environment){
            this.runtime=runtime;this.bundle=bundle;this.approved=approved;this.parent=parent;this.custody=custody;this.write=write;this.history=history;this.environment=environment;
            var all=new ArrayList<FrozenFile>(List.of(runtime.artifact.file(),bundle.jar.file(),approved.jar.file(),parent.script,parent.probe,write.frozenFile(),history.frozenFile()));
            for(var group:List.of(bundle.files,approved.files,custody.origin.files,custody.files))for(var file:group.values())all.add(file.file());
            files=mergeFiles(List.of(bundle.frozen,approved.frozen,custody.frozen,parent.files),all,parent.uid);
        }
        /** Called by business tails: monotonic time and in-memory sticky state only. */
        void memory(){long age=System.nanoTime()-lastChecked;check(!revoked.get()&&lastChecked!=0&&age>=0&&age<=2_000_000_000L);}
        OpeningLocalLaunchSession active(){memory();check(session!=null&&channel!=null);session.requireDeployment("OpeningProfileService.save");return session;}
        private void checkExternal(boolean consumed){
            long start=System.nanoTime();check(!revoked.get()&&files.unchanged(start,EXTERNAL_BUDGET_NANOS));
            configurationMatches(environment,approved.config);localSettings(environment);
            withinBudget(start,EXTERNAL_BUDGET_NANOS);custody.matchLauncher(parent,start,EXTERNAL_BUDGET_NANOS);
            server(approved,custody.origin);withinBudget(start,EXTERNAL_BUDGET_NANOS);
            check(approved.approval.expiresAt()>System.currentTimeMillis());
            if(consumed)check(consumedFiles!=null&&consumedFiles.unchanged(start,EXTERNAL_BUDGET_NANOS));
            withinBudget(start,EXTERNAL_BUDGET_NANOS);lastChecked=System.nanoTime();
        }
        private void activate(String inputHash){
            try{
                checkExternal(false);session=OpeningLocalLaunchSession.awaiting(this);
                channel=OpeningLocalLaunchChannel.connect(System.in,System.out,OpeningLocalLauncherIdentity.ROOT,parent.uid,inputHash,session);
                consumedFiles=freezeFiles(List.of(channel.consumedFile()),parent.uid);
                checkExternal(true);session.environmentVerified(this);active();
                watchdog=new Thread(()->{
                    try{while(!revoked.get()){Thread.sleep(250);checkExternal(true);}}
                    catch(Exception e){close();}
                },"opening-profile-environment-watchdog");watchdog.setDaemon(true);watchdog.start();
            }catch(Exception e){close();throw untrusted();}
        }
        private void close(){
            revoked.set(true);if(session!=null)session.disconnected();if(channel!=null)channel.close();
            if(watchdog!=null&&watchdog!=Thread.currentThread())watchdog.interrupt();
        }
    }
    private final JdbcTemplate jdbc;
    private final Environment environment;
    private final OpeningCoverageEntryGate gate;
    private volatile VerifiedProfileLaunch active;
    OpeningLocalProfileLoader(JdbcTemplate jdbc,Environment environment,OpeningCoverageEntryGate gate){this.jdbc=jdbc;this.environment=environment;this.gate=gate;}

    /** Only the verified ACC-FULL launch can opt into the local callback diagnostic. */
    Optional<String> activeAcceptanceFullLaunchId() {
        var launch = active;
        if (launch == null || launch.bundle.creation == null
                || !ACCEPTANCE_EVIDENCE.equals(launch.approved.approval.evidenceType())) {
            return Optional.empty();
        }
        try {
            launch.active();
            return Optional.of(launch.bundle.input.launchId());
        } catch (BizException unavailable) {
            return Optional.empty();
        }
    }

    @Override public void afterSingletonsInstantiated(){
        boolean local=com.dining.saas.config.ProdConfigGuard.hasLocalLaunchInput(environment);
        check(!local || (!Arrays.asList(environment.getActiveProfiles()).contains("prod")
                && !Set.of("production","integration").contains(environment.getProperty("dining.opening.authorization-mode","none"))));
        String launch=System.getProperty("opening.local.launch"),expected=System.getProperty("opening.local.input-sha256");
        if(launch==null&&expected==null)return;
        String stage="PARENT";
        try{
            uuid(launch);sha(expected);var parent=OpeningLocalLauncherIdentity.current(launch);
            stage="INPUT";
            String raw=input();check(hash(raw).equals(expected));var input=parse(raw,OpeningLocalLaunchInput.class);
            check(input.launchId().equals(launch)&&input.controlRoot().equals(OpeningLocalLauncherIdentity.ROOT.toString()));
            var config=configuration(environment);long now=System.currentTimeMillis();
            stage="BUNDLE";
            var bundle=OpeningLocalLaunchBundle.read(raw,expected,launch,parent.uid,config,flag(environment,"rehearsal-schema-enabled"),flag(environment,"rehearsal-write-enabled"),now);
            OpeningLocalLaunchInput.issued(input,bundle.issuance,parent.pid,parent.startedAt,now);
            stage="RUNTIME";
            var runtime=OpeningLocalRuntimeArtifact.current(OpeningLocalLauncherIdentity.ROOT,input.jarRelativePath(),parent.uid,bundle.manifest.buildHash());
            OpeningLocalProfileIssuer.applicationInvocation(Arrays.asList(ProcessHandle.current().info().arguments().orElseThrow()));localSettings(environment);
            check(runtime.parentPid.equals(parent.pid)&&runtime.parentStartedAt==parent.startedAt);
            stage="PACKAGE";
            var approved=OpeningProfilePackageEvidence.read(now);
            boolean acceptance=ACCEPTANCE_EVIDENCE.equals(approved.approval.evidenceType());
            check(approved.jar.file().equals(runtime.artifact.file())&&approved.config.equals(config)
                    &&approved.manifest.equals(bundle.manifest)&&bundle.writePermit!=null&&bundle.historyPermit!=null);
            // env-trust-20261119 §4.3: ACC-FULL requires the creation attachment, ACC-LEGACY and PROFILE require absence.
            checkCreationAttachment(approved,config,bundle);
            stage="DATABASE";
            var actual=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->
                    new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
            check(approved.approval.target().equals(actual));localPaths(actual,approved.approval.localHost());
            stage="CUSTODY";
            var custody=OpeningProfileCustodyEvidence.read(approved,now);custody.matchLauncher(parent);server(approved,custody.origin);
            custody.origin.match(bundle.writeRecord,actual,approved.approval.localHost());
            stage="AUTHORIZATION";
            var write=authorization(approved,bundle.writeRecord.artifacts(),WRITE_PURPOSE,launch,now);
            var history=authorization(approved,bundle.historyRecord.artifacts(),HISTORY_PURPOSE,launch,now);
            write.match(bundle.writePermit);history.match(bundle.historyPermit);
            check(bundle.writePermit.entryScope().equals(acceptance?ACCEPTANCE_WRITE:WRITE)
                    &&bundle.historyPermit.entryScope().equals(acceptance?ACCEPTANCE_HISTORY:HISTORY));
            for(var permit:List.of(bundle.writePermit,bundle.historyPermit))bindings(permit,approved.manifest,runtime.artifact.core(),config,actual,approved.approval.localHost(),runtime.artifact.file().sha256(),OpeningLocalLauncherIdentity.ISSUER_HASH,now);
            stage="ACTIVATION";
            active=new VerifiedProfileLaunch(runtime,bundle,approved,parent,custody,write,history,environment);active.activate(expected);gate.install(active);
        }catch(Exception e){
            // Fixed stage names only: never log launcher arguments, credentials, input bodies or exception text.
            org.slf4j.LoggerFactory.getLogger(OpeningLocalProfileLoader.class).warn("Opening profile rejected at {}",stage);
            close();throw untrusted();
        }
    }
    /** env-trust-20261119 §4.3: only an ACC-FULL launch may carry the creation attachment artifact. */
    static void checkCreationAttachment(VerifiedProfilePackage approved,ResolvedConfig config,OpeningLocalLaunchBundle bundle){
        if(ACCEPTANCE_EVIDENCE.equals(approved.approval.evidenceType())){
            if(config.checkMaterialEnabled())check(bundle.creation!=null);else check(bundle.creation==null);
        }else check(bundle.creation==null);
    }
    private static VerifiedProfileAuthorization authorization(VerifiedProfilePackage p,List<ArtifactRef> artifacts,String purpose,String launch,long now){
        var auth=artifacts.stream().filter(a->a.kind().equals("AUTHORIZATION")).toList();check(auth.size()==1);
        check(artifacts.stream().filter(a->a.kind().equals("PACKAGE")).toList().equals(List.of(p.approval.packageEvidence())));
        var custodyRefs=artifacts.stream().filter(a->a.kind().equals("CUSTODY")).toList();
        if(ACCEPTANCE_EVIDENCE.equals(p.approval.evidenceType())&&p.config.checkMaterialEnabled()&&purpose.equals(WRITE_PURPOSE)){
            var binding=artifacts.stream().filter(a->a.relativePath().equals(OpeningCreationSchemaBinding.relativePath(launch))).toList();
            check(binding.size()==1&&custodyRefs.equals(List.of(binding.get(0),p.approval.custodyEvidence())));
        }else check(custodyRefs.equals(List.of(p.approval.custodyEvidence())));
        return OpeningProfileAuthorizationEvidence.read(p,auth.get(0),purpose,launch,now);
    }
    private static void server(VerifiedProfilePackage p,OpeningLocalOwnedOrigin origin){
        try{var process=OpeningLocalProcessIdentity.read(Long.parseLong(p.approval.localHost().serverPid()));check(encode(process).equals(encode(origin.intent.serverProcess())));}
        catch(Exception e){throw untrusted();}
    }
    static List<FrozenFile> distinctFiles(Collection<FrozenFile> incoming){
        var result=new LinkedHashMap<java.nio.file.Path,FrozenFile>();
        for(var file:incoming){check(file!=null);var old=result.putIfAbsent(file.path(),file);check(old==null||old.equals(file));}
        return List.copyOf(result.values());
    }
    static void localSettings(Environment environment){
        check("127.0.0.1".equals(environment.getProperty("server.address"))&&"19608".equals(environment.getProperty("server.port"))
                &&Boolean.FALSE.equals(environment.getProperty("dining.job.enabled",Boolean.class))&&"stub".equals(environment.getProperty("dining.pay.gateway")));
    }
    static void configurationMatches(Environment environment,ResolvedConfig expected){
        check(expected.equals(configuration(environment))&&!flag(environment,"rehearsal-schema-enabled")&&!flag(environment,"rehearsal-write-enabled"));
    }
    private static ResolvedConfig configuration(Environment environment){
        var flags=new LinkedHashMap<String,Boolean>();for(String flag:FLAGS)flags.put(flag,flag(environment,"writer-"+flag.toLowerCase(Locale.ROOT)+"-enabled"));
        return new ResolvedConfig(flag(environment,"coverage-schema-enabled"),flag(environment,"coverage-control-enabled"),flag(environment,"profile-enabled"),flag(environment,"check-material-enabled"),flags,"NEW_INTENTS");
    }
    private static boolean flag(Environment environment,String name){return environment.getProperty("dining.opening."+name,Boolean.class,false);}
    private static String input(){
        var executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"opening-profile-input");t.setDaemon(true);return t;});
        try{var future=executor.submit(()->{var frame=OpeningLocalLaunchFrames.read(System.in);check(frame.type().equals("INPUT"));return frame.json();});return future.get(10,TimeUnit.SECONDS);}
        catch(Exception e){throw untrusted();}finally{executor.shutdownNow();}
    }
    @PreDestroy public void close(){if(active!=null)active.close();}
}
