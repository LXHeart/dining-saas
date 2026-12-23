package com.dining.saas.module.merchant.service;

import java.util.*;
import java.util.concurrent.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** SYNTHETIC_TEST_ONLY: bypasses issuance/evidence with private reflection and uninitialized envelope shells.
 * The actual gate, session, plan, connection binding, history queries and owner remain under test.
 * This helper is never packaged and cannot prove that a real creation launch is available. */
public final class OpeningCreationSyntheticLaunch implements AutoCloseable {
    final OpeningLocalLaunchSession session;
    private final OpeningCoverageEntryGate gate;
    private final ScheduledExecutorService beats;
    private long sequence=1;
    private OpeningCreationSyntheticLaunch(OpeningCoverageEntryGate gate,OpeningLocalLaunchSession session,
            OpeningLocalLaunchSession.Consumption consumed,boolean active){
        this.gate=gate;this.session=session;
        beats=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"SYNTHETIC_TEST_ONLY-creation-heartbeat");t.setDaemon(true);return t;});
        if(active)beats.scheduleAtFixedRate(()->{try{session.heartbeat(new OpeningLocalLaunchSession.Heartbeat(1,consumed.launchId(),"201",consumed.applicationStartedAt(),hash(encode(consumed)),Long.toString(++sequence),true,true));}catch(RuntimeException ignored){}},100,100,TimeUnit.MILLISECONDS);
    }
    public static OpeningCreationSyntheticLaunch attach(OpeningCoverageEntryGate gate,JdbcTemplate jdbc){
        var target=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        return create(gate,target,false,OpeningCreationSchemaBindingTest.binding("LIVE_QUERY","LIVE_QUERY",true),true,true);
    }
    /** Limited write entryScope variant for negative entry checks; issuance stays bypassed the same way. */
    public static OpeningCreationSyntheticLaunch attach(OpeningCoverageEntryGate gate,JdbcTemplate jdbc,List<String> writeScope){
        var target=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        return build(gate,target,false,OpeningCreationSchemaBindingTest.binding("LIVE_QUERY","LIVE_QUERY",true),true,true,(1<<FLAGS.size())-1,List.copyOf(writeScope));
    }
    public static OpeningCreationSyntheticLaunch attachLegacy(OpeningCoverageEntryGate gate,JdbcTemplate jdbc){
        var target=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
        return create(gate,target,false,null,true,true,0);
    }
    static OpeningCreationSyntheticLaunch create(OpeningCoverageEntryGate gate,OpeningCoverageDiagnosticOwner.Target target,
            boolean profile,OpeningCreationSchemaBinding.Binding creation,boolean active,boolean environment){
        return create(gate,target,profile,creation,active,environment,(1<<FLAGS.size())-1);
    }
    private static OpeningCreationSyntheticLaunch create(OpeningCoverageEntryGate gate,OpeningCoverageDiagnosticOwner.Target target,
            boolean profile,OpeningCreationSchemaBinding.Binding creation,boolean active,boolean environment,int mask){
        return build(gate,target,profile,creation,active,environment,mask,null);
    }
    private static OpeningCreationSyntheticLaunch build(OpeningCoverageEntryGate gate,OpeningCoverageDiagnosticOwner.Target target,
            boolean profile,OpeningCreationSchemaBinding.Binding creation,boolean active,boolean environment,int mask,List<String> writeOverride){
        try{
            var config=OpeningLocalBootstrapProtocolTest.config(mask);
            var wn=OpeningLocalBootstrapProtocolTest.tree(OpeningLocalBootstrapProtocolTest.permit());
            var hn=OpeningLocalBootstrapProtocolTest.tree(OpeningLocalLaunchSessionTest.history());long now=System.currentTimeMillis();
            for(var node:List.of(wn,hn)){node.set("target",JSON.valueToTree(target));node.put("issuedAt",now);node.put("expiresAt",now+3600000);node.put("configHash",hash(encode(config)));}
            // T-RESUME-CHECK-20261111: the W1a/W1c test families inherit commands that also save or recover an opening check,
            // so the default session carries the CHECK/MATERIAL entries (save = write+history, request = history).
            wn.set("entryScope",JSON.valueToTree(writeOverride!=null?writeOverride:List.of("OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
                    "PlatformMerchantService.disable","PlatformMerchantService.enable","PlatformMerchantService.onboard",
                    "PlatformOnboardingService.advance","PlatformOnboardingService.reject",
                    "ShopCalendarService.save",
                    "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update",
                    "TableConfigService.createArea","TableConfigService.createTable","TableConfigService.deleteTable","TableConfigService.updateTable","TableService.resetQrCode")));
            hn.set("entryScope",JSON.valueToTree(List.of("OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
                    "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
                    "ShopCalendarService.request","ShopCalendarService.save",
                    "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.legacy",
                    "ShopResourceService.request#ARCHIVE","ShopResourceService.request#CREATE","ShopResourceService.request#HOURS",
                    "ShopResourceService.request#RESTORE","ShopResourceService.request#UPDATE",
                    "ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update")));
            if(profile){wn.set("entryScope",JSON.valueToTree(List.of("OpeningProfileService.save")));hn.set("entryScope",JSON.valueToTree(List.of("OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save")));}
            var w=JSON.treeToValue(wn,LocalLaunchPermit.class);var h=JSON.treeToValue(hn,LocalLaunchPermit.class);
            var ctor=OpeningLocalLaunchSession.class.getDeclaredConstructor(String.class,long.class,String.class,long.class,LocalLaunchPermit.class,LocalLaunchPermit.class,long.class,long.class);
            ctor.setAccessible(true);var session=ctor.newInstance("201",now-100,"101",now-1000,w,h,now,System.nanoTime());
            var consumed=new OpeningLocalLaunchSession.Consumption(1,w.launchId(),"CONSUMED","201",now-100,"101",now-1000,hash(encode(w)),hash(encode(h)),now);
            if(active)session.consumed(consumed,hash(encode(consumed)),new OpeningLocalLaunchSession.Heartbeat(1,w.launchId(),"201",now-100,hash(encode(consumed)),"1",true,true));
            if(environment){
                var allocator=new org.objenesis.ObjenesisStd();
                var bundle=allocator.newInstance(OpeningLocalLaunchBundle.class);ReflectionTestUtils.setField(bundle,"writePermit",w);
                ReflectionTestUtils.setField(bundle,"config",config);ReflectionTestUtils.setField(bundle,"creation",creation);
                var verified=allocator.newInstance(OpeningLocalProfileLoader.VerifiedProfileLaunch.class);ReflectionTestUtils.setField(verified,"bundle",bundle);
                ReflectionTestUtils.setField(session,"environment",verified);
            }
            if(ReflectionTestUtils.getField(gate,"session")!=null)throw new AssertionError("synthetic session already installed");
            ReflectionTestUtils.setField(gate,"session",session);
            return new OpeningCreationSyntheticLaunch(gate,session,consumed,active);
        }catch(ReflectiveOperationException|com.fasterxml.jackson.core.JsonProcessingException e){throw new AssertionError(e);}
    }
    public void revokeWrite(){session.revokeWrite();}
    public void revokeHistory(){session.revokeHistory();}
    @Override public void close(){
        beats.shutdownNow();session.disconnected();
        if(ReflectionTestUtils.getField(gate,"session")==session)ReflectionTestUtils.setField(gate,"session",null);
    }
}
