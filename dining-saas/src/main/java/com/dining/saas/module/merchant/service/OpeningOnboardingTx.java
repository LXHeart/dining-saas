package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminRole;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dining.saas.module.platform.service.OnboardingStepRules;
import com.dining.saas.module.platform.service.OnboardingAdvanceCommand;
import com.dining.saas.module.platform.service.PlatformOnboardingService;
import com.dining.saas.module.platform.service.PlatformOnboardingService.AdvanceResult;
import com.dining.saas.module.platform.service.PlatformOnboardingService.OnboardingDetail;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/** A single platform advance owner seals participants before its single source tail. */
@Component
public final class OpeningOnboardingTx {
    /** Method-level fixed command entries; INIT/OPEN share advance, carried by the owner step. */
    static final String ADVANCE_ENTRY="PlatformOnboardingService.advance";
    private static String statusEntry(OpeningServiceParticipant.Command command){
        return switch(command){
            case REJECT->"PlatformOnboardingService.reject";case DISABLE->"PlatformMerchantService.disable";case ENABLE->"PlatformMerchantService.enable";default->throw new IllegalArgumentException("Unsupported status command");};
    }
    private static final String AREA="id,merchant_id,shop_id,name,sort,status";
    private static final String ROLE="id,merchant_id,role_code,name,is_super,remark";
    private static final String LEVEL="id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,icon_url,description,status";
    private static final String AUDIT="id,user_id,module,action,target_type,target_id,merchant_id,impersonate,before_json,after_json,ip,ua";
    private final JdbcTemplate jdbc;private final OpeningSourceTx sources;private final PlatformActionAccess access;
    private final IdGenerator ids;private final Clock clock;private final boolean tablesEnabled,menusEnabled,staffEnabled;
    private final OpeningServiceParticipant service;
    private final OpeningCoverageEntryGate gate;
    private final ObjectMapper json;
    private final OpeningAdvanceReceipts advanceReceipts;
    @org.springframework.beans.factory.annotation.Autowired private com.dining.saas.module.platform.service.UnifiedOnboardingFacts unified;
    private final ThreadLocal<State> creationOwner=new ThreadLocal<>();
    private final TransactionTemplate own,legacy,legacyStatus;private final Object key=new Object();
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private record Identity(CurrentUser instance,Long actor,Long tenant,TokenType type,int version,boolean superAdmin,boolean impersonate,Set<String> permissions){
        static Identity current(){var u=UserContext.get();if(u==null)throw new BizException(2001,"平台身份已失效");return new Identity(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()));}
        void verify(){if(UserContext.get()!=instance||!equals(current()))throw new BizException(2001,"平台身份已变化");}
    }
    private static final class State {
        final Object connection;final OpeningWriterClock time;Long tenant;Identity identity;OpeningServiceParticipant.Facts serviceFacts;PlatformActionAccess.Locked authority;
        Phase phase=Phase.BUSINESS;boolean failed,areaPlanned,openPlanned,menuPlanned,menuDone,defaultsDone;int step;
        Map<String,Object> merchant,firstShop;List<Map<String,Object>> pay,mini,areas,tokens,tableConfig;
        List<Map<String,Object>> categories;Map<String,List<Map<String,Object>>> menu;
        List<Map<String,Object>> roles,levels,logs;Map<String,Object> audit;Long auditId;String ip;
        OpeningSourceTx.CapturedSourceContext captured;
        OpeningStaffWriterTx staff;NewTenantWitness creation;
        OpeningCreationAccess.Plan creationPlan;
        boolean creating,trackedCreation,guardConsumed;
        OpeningLocalConnectionBinding creationEntry;
        String entry;OpeningLocalConnectionBinding commandEntry;
        State(Object connection,Long tenant,Clock clock){this.connection=connection;this.tenant=tenant;this.time=new OpeningWriterClock(clock);}
    }
    /** Private evidence binds the allocated ID and immutable parent fields to this owner. */
    private static final class NewTenantWitness {
        final Merchant parent;final long id;final Map<String,Object> expected;boolean inserted;
        NewTenantWitness(Merchant parent){this.parent=parent;this.id=parent.getId();this.expected=Collections.unmodifiableMap(new TreeMap<>(OpeningServiceParticipant.merchantFields(parent)));}
    }
    public OpeningOnboardingTx(PlatformTransactionManager manager,JdbcTemplate jdbc,OpeningSourceTx sources,PlatformActionAccess access,IdGenerator ids,Clock clock,OpeningServiceParticipant service,ObjectMapper json,OpeningCoverageEntryGate gate,
            @Value("${dining.opening.writer-w1c-enabled:false}") boolean tablesEnabled,@Value("${dining.opening.writer-w3-enabled:false}") boolean menusEnabled,@Value("${dining.opening.writer-w1b-enabled:false}") boolean staffEnabled){
        this.jdbc=jdbc;this.sources=sources;this.access=access;this.ids=ids;this.clock=clock;this.tablesEnabled=tablesEnabled;this.menusEnabled=menusEnabled;this.service=service;this.json=json;this.gate=gate;
        this.staffEnabled=staffEnabled;this.advanceReceipts=new OpeningAdvanceReceipts(jdbc,ids,json);
        own=new TransactionTemplate(manager);own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);own.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);own.setTimeout(10);
        legacy=new TransactionTemplate(manager);legacy.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);legacy.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        legacyStatus=new TransactionTemplate(manager);legacyStatus.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);legacyStatus.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    @jakarta.annotation.PostConstruct void schema(){if(tablesEnabled||menusEnabled)OpeningWriterSchema.verify(jdbc);}
    private void fail(State s){s.failed=true;if(s.creationPlan!=null)s.creationPlan.failed();}
    private IllegalStateException invalid(State s,String message){fail(s);return new IllegalStateException(message);}
    private void bound(State s){
        try{
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(key)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Onboarding belongs to another transaction");
        if(!(s.connection instanceof ResourceHolderSupport holder)||!holder.hasTimeout())throw invalid(s,"Platform owner needs a bounded JDBC transaction");
        holder.getTimeToLiveInMillis();s.time.now();if(s.creationEntry!=null)s.creationEntry.verify();if(s.creationPlan!=null)s.creationPlan.check();
        }catch(RuntimeException expired){fail(s);throw expired;}
    }
    private void creationReady(State s){bound(s);if(!s.creating||s.creationPlan==null||s.creation==null||s.captured==null)throw invalid(s,"Incomplete tenant creation plan");}
    private void identity(State s){try{bound(s);if(!Objects.equals(s.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"开通目标已变化");s.identity.verify();if(s.commandEntry!=null)s.commandEntry.verify();}catch(RuntimeException e){fail(s);throw e;}}
    /** Connection and owner checks without the bounded-timeout requirement of the tracked owner transaction. */
    private void legacyIdentity(State s){try{
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Onboarding belongs to another transaction");
        if(!Objects.equals(s.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"开通目标已变化");s.identity.verify();if(s.commandEntry!=null)s.commandEntry.verify();
    }catch(RuntimeException e){s.failed=true;throw e;}}
    private State business(){var s=(State)TransactionSynchronizationManager.getResource(key);if(s==null)throw new IllegalStateException("Missing onboarding owner");bound(s);if(s.failed||s.phase!=Phase.BUSINESS)throw invalid(s,"Onboarding already sealed");identity(s);return s;}
    /** Used at other writer entries, including disabled legacy paths, to make nested misuse sticky. */
    void rejectNested(){OpeningWriterOwners.entry();if(TransactionSynchronizationManager.getResource(key) instanceof State s)throw invalid(s,"Onboarding cannot contain another writer owner");}
    /** The disabled compatibility path runs its fixed command's work on this physical binding, lease and owner (the MENU legacyCommand pattern).
     * No owner State is bound to the shared resource key: the original helper probes (planOpen and friends) must keep their legacy no-op semantics. */
    private <T>T legacyCommand(TransactionTemplate template,String entry,OpeningDeploymentAuthority.Deployment deployment,Identity principal,Long tenant,Supplier<T> work){
        return TenantContext.supplyWithTenant(tenant,()->template.execute(tx->{
            var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),tenant,clock);
            if(s.connection==null)throw new IllegalStateException("Onboarding binding unavailable");
            s.identity=principal;s.entry=entry;
            OpeningWriterOwners.bind(()->s.failed=true);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void beforeCommit(boolean readOnly){legacyIdentity(s);if(readOnly||s.failed)throw invalid(s,"Platform legacy command was misused");}
                @Override public void afterCompletion(int status){s.phase=Phase.COMPLETED;}
            });
            try{
                legacyIdentity(s);
                if(!Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                        ||TransactionSynchronizationManager.isCurrentTransactionReadOnly())throw invalid(s,"Platform legacy writes require an actual non-read-only READ_COMMITTED transaction");
                s.commandEntry=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,entry);legacyIdentity(s);
                s.commandEntry.authorizeWrite(gate.requireNewIntent(entry));legacyIdentity(s);
                T result=work.get();legacyIdentity(s);
                return result;
            }catch(RuntimeException failure){s.failed=true;throw failure;}
        }));
    }
    <T>T advance(Long tenant,OpeningStaffWriterTx staff,String ip,Supplier<T> work) {
        throw new BizException(1001,"缺少固定开通命令");
    }
    AdvanceResult advance(Long tenant,OpeningStaffWriterTx staff,String ip,OnboardingAdvanceCommand command,Supplier<OnboardingDetail> work){
        if(command==null)throw new BizException(1001,"缺少固定开通命令");
        rejectNested();var deployment=gate.requireDeployment(ADVANCE_ENTRY);
        if(TransactionSynchronizationManager.isActualTransactionActive()){
            staff.rejectNestedAdvance();throw new IllegalStateException("Onboarding must own its transaction");
        }
        if(!tablesEnabled&&!menusEnabled&&!staff.enabled()&&!service.enabled())
            return legacyCommand(legacy,ADVANCE_ENTRY,deployment,Identity.current(),tenant,()->{
                var parent=merchant(tenant,true);if(parent==null)throw new BizException(3000,"商户不存在");
                var authority=access.lock("onboard:operate");
                var replay=advanceReceipts.find(tenant,command.requestId(),command);
                if(replay!=null){authority.verify();return replay;}
                var detail=advanceDetail(tenant,parent);
                var rejected=rejectChanged(command,detail);
                if(rejected!=null){authority.verify();return rejected;}
                var after=work.get();authority.verify();
                var result=result(command,"SUCCEEDED",after);advanceReceipts.save(tenant,command,result);return result;
            });
        var principal=Identity.current();
        return TenantContext.supplyWithTenant(tenant,()->own.execute(tx->{
            principal.verify();var s=bind(tenant);s.identity=principal;s.entry=ADVANCE_ENTRY;
            s.commandEntry=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,ADVANCE_ENTRY);
            var lockedGuard=service.enabled()?service.lockGuard(tenant):null;
            s.merchant=merchant(tenant,true);if(s.merchant==null)throw new BizException(3000,"商户不存在");
            if(service.enabled())service.confirmGuard(tenant,lockedGuard);
            identity(s);s.authority=access.lock("onboard:operate");identity(s);
            s.commandEntry.authorizeWrite(gate.requireNewIntent(ADVANCE_ENTRY));identity(s);
            var replay=advanceReceipts.find(tenant,command.requestId(),command);
            if(replay!=null){s.authority.verify();s.phase=Phase.FINISHED;return replay;}
            var rejected=rejectChanged(command,advanceDetail(tenant,s.merchant));
            if(rejected!=null){s.authority.verify();s.phase=Phase.FINISHED;return rejected;}
            capture(s);
            if(menusEnabled){s.ip=ip;s.roles=roles(tenant);s.levels=levels(tenant);s.areas=areas(tenant);s.logs=rows("SELECT * FROM platform_operation_log WHERE merchant_id=? ORDER BY id",tenant);}
            if(service.enabled()){s.serviceFacts=service.begin(s.step==4?OpeningServiceParticipant.Command.INIT:OpeningServiceParticipant.Command.OPEN,null,ip,()->s.failed=true);service.capture(s.serviceFacts,tenant,lockedGuard);}
            if(staff.enabled())staff.beginAdvance(tenant);
            if((tablesEnabled||menusEnabled)&&s.step==4){
                s.firstShop=firstShop(tenant,true);
                if(tablesEnabled){s.areas=areas(tenant);if(s.firstShop!=null)s.tableConfig=tableConfig(tenant,(Long)s.firstShop.get("id"));}
                if(menusEnabled){s.categories=categories(tenant);if(s.firstShop!=null)s.menu=OpeningMenuWriterTx.configuration(jdbc,tenant,(Long)s.firstShop.get("id"));}
            }
            var potential=new HashSet<OpeningSourceTx.Key>();
            if(service.enabled())potential.add(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"SERVICE"));
            if(s.step==4){
                if(staff.enabled())potential.add(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"STAFF"));
                if(s.firstShop!=null){long shop=(Long)s.firstShop.get("id");if(tablesEnabled)potential.add(OpeningSourceTx.Key.shop(tenant,shop,"TABLE"));if(menusEnabled)potential.add(OpeningSourceTx.Key.shop(tenant,shop,"MENU"));}
            }
            if(!potential.isEmpty())s.captured=sources.captureLegacy(s,tenant,potential);
            OnboardingDetail result=work.get();identity(s);if(s.failed)throw invalid(s,"Onboarding command failed");s.phase=Phase.VERIFYING;
            boolean staffChanged=staff.enabled()&&staff.sealAdvance();
            s.authority.verify();if(service.enabled())service.seal(s.serviceFacts);
            if(!s.merchant.equals(merchant(tenant,false))||!s.pay.equals(pay(tenant,false))||!s.mini.equals(mini(tenant,false))||!s.tokens.equals(tokens(tenant)))throw changed();
            boolean initialized=jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Long.class,tenant)>0;
            if(!initialized||(s.step==6&&!s.openPlanned))throw invalid(s,"Onboarding step did not complete");
            if(tablesEnabled&&s.step==4){
                if(!Objects.equals(s.firstShop,firstShop(tenant,false))||!s.areas.equals(areas(tenant)))throw changed();
                if(s.firstShop!=null&&!s.tableConfig.equals(tableConfig(tenant,(Long)s.firstShop.get("id"))))throw changed();
                if(s.firstShop!=null&&s.areas.isEmpty())throw invalid(s,"Default area was not initialized");
            }
            if(menusEnabled&&s.step==4){
                if(!s.defaultsDone||!s.menuDone||!Objects.equals(s.firstShop,firstShop(tenant,false))||!s.categories.equals(categories(tenant)))throw changed();
                if(s.firstShop!=null){OpeningMenuWriterTx.canonical(s.menu);if(!s.menu.equals(OpeningMenuWriterTx.configuration(jdbc,tenant,(Long)s.firstShop.get("id"))))throw changed();}
            }
            if(menusEnabled){
                sort(s.roles);sort(s.levels);sort(s.areas);
                if(!s.roles.equals(roles(tenant))||!s.levels.equals(levels(tenant))||!s.areas.equals(areas(tenant)))throw changed();
                if(s.auditId==null||!s.logs.equals(rows("SELECT * FROM platform_operation_log WHERE merchant_id=? AND id<>? ORDER BY id",tenant,s.auditId)))throw changed();
                var audit=one("SELECT "+AUDIT+" FROM platform_operation_log WHERE id=?",s.auditId);
                if(audit==null)throw changed();audit.put("before_json",parse((String)audit.get("before_json")));audit.put("after_json",parse((String)audit.get("after_json")));if(!s.audit.equals(audit))throw changed();
            }
            int status=((Number)s.merchant.get("status")).intValue();
            String deployedVersion=s.mini.isEmpty()?null:(String)s.mini.get(0).get("deployed_version");
            var expected=com.dining.saas.module.platform.service.PlatformOnboardingService.describe(tenant,(String)s.merchant.get("merchant_no"),(String)s.merchant.get("name"),status,
                    s.pay.size()==1&&Objects.equals(s.pay.get(0).get("status"),1L),!s.mini.isEmpty()&&Objects.equals(s.mini.get(0).get("auth_status"),1L),initialized,deployedVersion);
            if(!expected.equals(result))throw invalid(s,"Onboarding response differs from its completed step");
            if(s.captured!=null)sources.verifyCaptured(s,s.captured);
            identity(s);if(s.failed)throw invalid(s,"Onboarding verification failed");s.phase=Phase.SEALED;
            var allowed=new HashSet<OpeningSourceTx.Key>();if(service.enabled())allowed.add(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"SERVICE"));if(staffChanged)allowed.add(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"STAFF"));if(s.areaPlanned)allowed.add(OpeningSourceTx.Key.shop(tenant,(Long)s.firstShop.get("id"),"TABLE"));if(s.menuPlanned)allowed.add(OpeningSourceTx.Key.shop(tenant,(Long)s.firstShop.get("id"),"MENU"));
            if(s.captured!=null)sources.finishCaptured(s,s.captured,allowed,s.time.now());else if(!allowed.isEmpty())throw invalid(s,"Missing platform capture");
            if(staff.enabled())staff.finishAdvance();identity(s);if(s.failed)throw invalid(s,"Onboarding was used after sealing");s.phase=Phase.FINISHED;
            var completed=result(command,"SUCCEEDED",expected);advanceReceipts.save(tenant,command,completed);return completed;
        }));
    }
    public PlatformOnboardingService.AdvanceLookup advanceResult(Long tenant,String requestId) {
        access.read("onboard:operate");
        var receipt=advanceReceipts.find(tenant,requestId,null);
        return new PlatformOnboardingService.AdvanceLookup(receipt==null?"NOT_FOUND":"SUCCEEDED",receipt);
    }
    private OnboardingDetail advanceDetail(Long tenant,Map<String,Object> parent) {
        var pays=pay(tenant,true);var minis=mini(tenant,true);
        boolean initialized=jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Long.class,tenant)>0;
        return PlatformOnboardingService.describe(tenant,(String)parent.get("merchant_no"),(String)parent.get("name"),((Number)parent.get("status")).intValue(),
                pays.size()==1&&Objects.equals(pays.get(0).get("status"),1L),!minis.isEmpty()&&Objects.equals(minis.get(0).get("auth_status"),1L),initialized,
                minis.isEmpty()?null:(String)minis.get(0).get("deployed_version"));
    }
    private static AdvanceResult rejectChanged(OnboardingAdvanceCommand command,OnboardingDetail detail) {
        if(command.expectedStep()!=detail.currentStep()||detail.completed()||!Integer.valueOf(2).equals(detail.merchantStatus()))
            return result(command,"STEP_CHANGED",detail);
        if(command.action()==OnboardingAdvanceCommand.Action.CONFIRM_DEPLOY)return result(command,"NOT_READY",detail);
        return null;
    }
    private static AdvanceResult result(OnboardingAdvanceCommand command,String outcome,OnboardingDetail detail) {
        return new AdvanceResult(command.requestId(),command.expectedStep(),command.action(),outcome,detail);
    }
    public boolean serviceEnabled(){return service.enabled();}
    private State bind(Long tenant){
        var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),tenant,clock);
            if(s.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Onboarding binding unavailable");
            OpeningWriterOwners.bind(()->s.failed=true);
            TransactionSynchronizationManager.bindResource(key,s);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
                @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
                @Override public void beforeCommit(boolean readOnly){identity(s);if(readOnly||s.failed||s.phase!=Phase.FINISHED)throw invalid(s,"Onboarding did not finish");}
                @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);s.phase=Phase.COMPLETED;if(creationOwner.get()==s)creationOwner.remove();}
            });
        return s;
    }
    @SuppressWarnings("unchecked")
    <T>T create(OpeningStaffWriterTx staff,String ip,Supplier<T> work){
        rejectNested();var deployment=gate.requireDeployment(OpeningCreationAccess.TENANT);
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Platform bootstrap must own its transaction");
        Long previous=TenantContext.peekTenantId();
        try{return own.execute(tx->{
            var s=bind(null);creationOwner.set(s);s.creating=true;s.trackedCreation=service.enabled()||staff.enabled();s.staff=staff;s.ip=ip;s.identity=Identity.current();
            s.creationEntry=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,OpeningCreationAccess.TENANT);
            access.read("merchant:create");identity(s);s.creationEntry.authorizeWrite(gate.requireNewIntent(OpeningCreationAccess.TENANT));identity(s);
            if(!s.trackedCreation){
                T result=work.get();identity(s);s.authority=access.lock("merchant:create");s.authority.verify();identity(s);
                if(s.failed)throw invalid(s,"Legacy bootstrap failed");s.phase=Phase.FINISHED;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){identity(s);if(s.failed)throw invalid(s,"Legacy bootstrap failed");}});
                return result;
            }
            if(service.enabled())s.serviceFacts=service.begin(OpeningServiceParticipant.Command.BOOTSTRAP,null,ip,()->s.failed=true);
            if(staff.enabled())staff.beginCreate();
            T result=work.get();identity(s);creationReady(s);if(s.failed||s.tenant==null)throw invalid(s,"Platform bootstrap failed");s.phase=Phase.VERIFYING;
            boolean staffChanged=staff.enabled()&&staff.sealAdvance();s.authority.verify();if(service.enabled())service.seal(s.serviceFacts);
            verifyCreation(s);
            var response=service.enabled()?service.freezeBootstrapResult(s.serviceFacts,result):freezeCreationResult(s,result);
            creationReady(s);sources.verifyCaptured(s,s.captured);
            identity(s);if(s.failed)throw invalid(s,"Bootstrap verification failed");s.phase=Phase.SEALED;
            var allowed=new HashSet<OpeningSourceTx.Key>();if(service.enabled())allowed.add(new OpeningSourceTx.Key(s.tenant,"TENANT",s.tenant,"SERVICE"));if(staffChanged)allowed.add(new OpeningSourceTx.Key(s.tenant,"TENANT",s.tenant,"STAFF"));
            sources.finishCaptured(s,s.captured,allowed,s.time.now());if(staff.enabled())staff.finishAdvance();identity(s);if(s.failed)throw invalid(s,"Bootstrap was used after sealing");s.phase=Phase.FINISHED;return (T)response;
        });}finally{TenantContext.setTenantId(previous);}
    }
    /** Owns the explicit-ID INSERT; callers cannot replace the witness through generated-key backfill. */
    public boolean insertNewMerchant(Merchant m){
        var s=creationOwner.get();if(s==null)throw OpeningLocalBootstrapProtocol.untrusted();bound(s);
        if(s.creating&&!s.trackedCreation){
            business();
            if(gate.requiresLegacyCreationHistory())try{
                if(m==null||m.getId()!=null||s.creationPlan!=null)throw invalid(s,"Invalid legacy bootstrap parent");
                access.read("merchant:create");long id=ids.nextId();if(id<=0)throw invalid(s,"Invalid new tenant ID");m.setId(id);
                s.creationPlan=gate.prepareTenantCreation(jdbc,id);OpeningCreationHistory.tenant(jdbc,id,s.creationPlan);identity(s);
            }catch(RuntimeException failure){fail(s);throw failure;}
            return false;
        }
        try{bound(s);s.identity.verify();if(!s.creating||s.phase!=Phase.BUSINESS||s.failed||s.creationPlan!=null||s.creation!=null||s.tenant!=null||m==null||m.getId()!=null)throw invalid(s,"Invalid bootstrap parent");
            access.read("merchant:create");long id=ids.nextId();if(id<=0)throw invalid(s,"Invalid new tenant ID");m.setId(id);s.creation=new NewTenantWitness(m);s.tenant=id;TenantContext.setTenantId(id);
            s.creationPlan=gate.prepareTenantCreation(jdbc,id);OpeningCreationHistory.tenant(jdbc,id,s.creationPlan);
            if(service.enabled())service.planNewMerchant(m);if(s.staff.enabled())s.staff.planNewMerchant(m);
            var potential=new HashSet<OpeningSourceTx.Key>();if(service.enabled())potential.add(new OpeningSourceTx.Key(id,"TENANT",id,"SERVICE"));if(s.staff.enabled())potential.add(new OpeningSourceTx.Key(id,"TENANT",id,"STAFF"));
            bound(s);
            s.captured=sources.captureLegacy(s,id,potential);
            sources.requireCapturedAbsent(s,s.captured,potential);
            creationReady(s);
            int count=jdbc.update("INSERT INTO merchant(id,merchant_no,name,short_name,contact_name,province,city,address,status,plan_code,expire_at,remark) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",id,m.getMerchantNo(),m.getName(),m.getShortName(),m.getContactName(),m.getProvince(),m.getCity(),m.getAddress(),m.getStatus(),m.getPlanCode(),m.getExpireAt(),m.getRemark());
            if(count!=1||!Objects.equals(m.getId(),id)||!s.creation.expected.equals(OpeningServiceParticipant.merchantFields(m))||!s.creation.expected.equals(one("SELECT "+OpeningServiceParticipant.MERCHANT+" FROM merchant WHERE id=?",id)))throw invalid(s,"New tenant INSERT does not match its witness");
            s.creation.inserted=true;s.authority=access.lock("merchant:create");
            if(s.staff.enabled())s.staff.acceptNewMerchant(m);if(service.enabled())service.acceptNewMerchant(m);
            return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    public boolean initializeNewMerchantGuard(long tenant){
        var s=creationOwner.get();if(s==null)throw OpeningLocalBootstrapProtocol.untrusted();bound(s);
        if(s.creating&&!s.trackedCreation){business();return false;}
        try{s=business();creationReady(s);if(!s.creation.inserted||s.creation.id!=tenant||s.guardConsumed)throw invalid(s,"Guard is not part of this creation");
            if(jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",tenant)!=1)throw invalid(s,"Initial guard INSERT must affect one row");
            s.guardConsumed=true;return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    private void verifyCreation(State s){
        if(s.creation==null||!s.creation.inserted||!s.guardConsumed||s.creation.id!=s.tenant||!s.creation.expected.equals(OpeningServiceParticipant.merchantFields(s.creation.parent))||!s.creation.expected.equals(one("SELECT "+OpeningServiceParticipant.MERCHANT+" FROM merchant WHERE id=?",s.tenant)))throw invalid(s,"Creation witness no longer matches");
        if(s.auditId==null||s.audit==null)throw invalid(s,"Creation audit was not registered");
        var actual=one("SELECT "+AUDIT+" FROM platform_operation_log WHERE id=?",s.auditId);
        if(actual==null)throw changed();actual.put("before_json",parse((String)actual.get("before_json")));actual.put("after_json",parse((String)actual.get("after_json")));
        if(!s.audit.equals(actual)||jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE merchant_id=?",Long.class,s.tenant)!=1)throw changed();
    }
    private Merchant freezeCreationResult(State s,Object result){
        if(result!=s.creation.parent)throw invalid(s,"Bootstrap response differs from its parent");
        Merchant copy=new Merchant();org.springframework.beans.BeanUtils.copyProperties(s.creation.parent,copy);
        var dates=jdbc.query("SELECT created_at,updated_at FROM merchant WHERE id=?",(r,n)->new java.time.LocalDateTime[]{r.getObject(1,java.time.LocalDateTime.class),r.getObject(2,java.time.LocalDateTime.class)},s.tenant);
        if(dates.size()!=1)throw changed();copy.setCreatedAt(dates.get(0)[0]);copy.setUpdatedAt(dates.get(0)[1]);return copy;
    }
    public void status(Long tenant,OpeningServiceParticipant.Command command,String reason,String ip,Runnable work){
        rejectNested();
        if(command!=OpeningServiceParticipant.Command.DISABLE&&command!=OpeningServiceParticipant.Command.ENABLE&&command!=OpeningServiceParticipant.Command.REJECT)throw new IllegalArgumentException("Unsupported status command");
        String entry=statusEntry(command);var deployment=gate.requireDeployment(entry);
        var principal=Identity.current();
        if(!service.enabled()){
            legacyCommand(command==OpeningServiceParticipant.Command.REJECT?legacy:legacyStatus,entry,deployment,principal,tenant,()->{
                var parent=merchant(tenant,true);if(parent==null)throw new BizException(3000,"商户不存在");
                var authority=access.lock(command==OpeningServiceParticipant.Command.REJECT?"onboard:operate":"merchant:disable");
                work.run();authority.verify();return null;
            });return;
        }
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Platform status must own its transaction");
        TenantContext.supplyWithTenant(tenant,()->own.execute(tx->{
            principal.verify();var s=bind(tenant);s.identity=principal;s.entry=entry;
            s.commandEntry=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,entry);
            var locked=service.lockGuard(tenant);s.merchant=merchant(tenant,true);if(s.merchant==null)throw new BizException(3000,"商户不存在");service.confirmGuard(tenant,locked);
            s.authority=access.lock(command==OpeningServiceParticipant.Command.REJECT?"onboard:operate":"merchant:disable");
            s.commandEntry.authorizeWrite(gate.requireNewIntent(entry));
            s.serviceFacts=service.begin(command,reason,ip,()->s.failed=true);service.capture(s.serviceFacts,tenant,locked);
            s.captured=sources.captureLegacy(s,tenant,Set.of(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"SERVICE")));
            work.run();identity(s);if(s.failed)throw invalid(s,"Platform status failed");s.phase=Phase.VERIFYING;
            s.authority.verify();service.seal(s.serviceFacts);sources.verifyCaptured(s,s.captured);identity(s);if(s.failed)throw invalid(s,"Platform status verification failed");s.phase=Phase.SEALED;
            sources.finishCaptured(s,s.captured,Set.of(new OpeningSourceTx.Key(tenant,"TENANT",tenant,"SERVICE")),s.time.now());
            identity(s);if(s.failed)throw invalid(s,"Platform status was used after sealing");s.phase=Phase.FINISHED;return null;
        }));
    }
    private void capture(State s){
        int status=((Number)s.merchant.get("status")).intValue();OnboardingStepRules.requireDraft(status);
        s.pay=pay(s.tenant,true);s.mini=mini(s.tenant,true);s.tokens=tokens(s.tenant);
        boolean initialized=jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Long.class,s.tenant)>0;
        boolean paid=s.pay.size()==1&&Objects.equals(s.pay.get(0).get("status"),1L);
        boolean authorized=!s.mini.isEmpty()&&Objects.equals(s.mini.get(0).get("auth_status"),1L);
        boolean deployed=!s.mini.isEmpty()&&s.mini.get(0).get("deployed_version") instanceof String v&&!v.isBlank();
        s.step=OnboardingStepRules.current(status,paid,authorized,initialized,deployed);
        if(s.step==2)throw new BizException(3000,"请商户在收款开通页完成申请、签约，并由平台核验支付权限");
        if(s.step==3)throw new BizException(3000,"平台统一小程序尚未配置完成，请联系平台");
        if(s.step!=4&&s.step!=6)throw new BizException(3000,"平台小程序尚未发布，发布核验完成后才能推进");
    }
    public void planDefaultArea(TableArea area){
        if(!tablesEnabled)return;var s=business();try{
            if(s.step!=4||s.areaPlanned||s.firstShop==null||!s.areas.isEmpty()||area.getId()!=null||!Objects.equals(area.getMerchantId(),s.tenant)||!Objects.equals(area.getShopId(),s.firstShop.get("id"))
                    ||!"大厅".equals(area.getName())||!Integer.valueOf(0).equals(area.getSort())||!Integer.valueOf(1).equals(area.getStatus()))throw invalid(s,"Invalid default area plan");
            area.setId(ids.nextId());var row=new TreeMap<String,Object>();row.put("id",area.getId());row.put("merchant_id",s.tenant);row.put("shop_id",area.getShopId());row.put("name","大厅");row.put("sort",0L);row.put("status",1L);s.areas.add(row);s.areaPlanned=true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    /** e owns all original INIT defaults; other participants only contribute their enabled source domains. */
    public boolean initializeDefaults(OpeningStaffWriterTx staff){
        if(!menusEnabled)return false;var s=business();try{
            if(s.step!=4||s.defaultsDone)throw invalid(s,"Invalid initialization phase");
            for(String code:List.of("manager","cashier"))if(s.roles.stream().noneMatch(r->Objects.equals(r.get("role_code"),code))){
                var role=new AdminRole();role.setMerchantId(s.tenant);role.setRoleCode(code);role.setName(code.equals("manager")?"店长":"收银员");role.setIsSuper(0);
                if(staff.enabled())staff.planDefaultRole(role);else role.setId(ids.nextId());
                s.roles.add(values("id",role.getId(),"merchant_id",s.tenant,"role_code",code,"name",role.getName(),"is_super",0L,"remark",null));
                jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name,is_super) VALUES(?,?,?,?,0)",role.getId(),s.tenant,code,role.getName());
            }
            if(s.levels.isEmpty()){
                long id=ids.nextId();s.levels.add(values("id",id,"merchant_id",s.tenant,"level",1L,"name","普通会员","growth_threshold",0L,"discount_percent",100L,"point_rate",100L,"icon_url",null,"description",null,"status",1L));
                jdbc.update("INSERT INTO member_level_config(id,merchant_id,level,name,growth_threshold,discount_percent,point_rate,status) VALUES(?,?,1,'普通会员',0,100,100,1)",id,s.tenant);
            }
            initializeMenuCategory();
            if(s.firstShop!=null&&s.areas.isEmpty()){
                var area=new TableArea();area.setMerchantId(s.tenant);area.setShopId((Long)s.firstShop.get("id"));area.setName("大厅");area.setSort(0);area.setStatus(1);
                if(tablesEnabled)planDefaultArea(area);else{area.setId(ids.nextId());s.areas.add(values("id",area.getId(),"merchant_id",s.tenant,"shop_id",area.getShopId(),"name","大厅","sort",0L,"status",1L));}
                jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'大厅',0,1)",area.getId(),s.tenant,area.getShopId());
            }
            s.defaultsDone=true;return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    /** The existing log insert is shared with SERVICE; e independently verifies INIT/OPEN audit completion. */
    public void registerAdvanceAudit(PlatformOperationLog rec){
        if(creationOwner.get()!=null){bound(creationOwner.get());registerCreationAudit(rec);return;}
        if(!menusEnabled||!(TransactionSynchronizationManager.getResource(key) instanceof State active)||active.step==0)return;
        var s=business();try{
            if(s.auditId!=null||rec.getId()==null)throw invalid(s,"Invalid advance audit");
            var expected=values("id",rec.getId(),"user_id",s.identity.actor,"module","onboard","action","advance","target_type","merchant","target_id",s.tenant,"merchant_id",s.tenant,"impersonate",0L,
                    "before_json",json.valueToTree(Map.of("step",s.step)),"after_json",json.valueToTree(Map.of("step",Math.min(s.step+1,6))),"ip",s.ip,"ua",null);
            var provided=values("id",rec.getId(),"user_id",rec.getUserId(),"module",rec.getModule(),"action",rec.getAction(),"target_type",rec.getTargetType(),"target_id",rec.getTargetId(),"merchant_id",rec.getMerchantId(),"impersonate",rec.getImpersonate()==null?null:rec.getImpersonate().longValue(),
                    "before_json",parse(rec.getBeforeJson()),"after_json",parse(rec.getAfterJson()),"ip",rec.getIp(),"ua",rec.getUa());
            if(!expected.equals(provided))throw invalid(s,"Advance audit differs from command");s.auditId=rec.getId();s.audit=expected;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    private void registerCreationAudit(PlatformOperationLog rec){
        var s=business();if(!s.trackedCreation)return;try{
            if(s.creation==null||!s.creation.inserted||s.auditId!=null||rec.getId()==null)throw invalid(s,"Invalid creation audit");
            var expected=values("id",rec.getId(),"user_id",s.identity.actor,"module","onboard","action","create","target_type","merchant","target_id",s.tenant,"merchant_id",s.tenant,"impersonate",0L,"before_json",null,"after_json",json.valueToTree(Map.of("merchantNo",s.creation.parent.getMerchantNo())),"ip",s.ip,"ua",null);
            var actual=values("id",rec.getId(),"user_id",rec.getUserId(),"module",rec.getModule(),"action",rec.getAction(),"target_type",rec.getTargetType(),"target_id",rec.getTargetId(),"merchant_id",rec.getMerchantId(),"impersonate",rec.getImpersonate()==null?null:rec.getImpersonate().longValue(),"before_json",parse(rec.getBeforeJson()),"after_json",parse(rec.getAfterJson()),"ip",rec.getIp(),"ua",rec.getUa());
            if(!expected.equals(actual))throw invalid(s,"Creation audit differs from command");s.auditId=rec.getId();s.audit=expected;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    private static Map<String,Object> values(Object...pairs){var r=new TreeMap<String,Object>();for(int i=0;i<pairs.length;i+=2)r.put((String)pairs[i],pairs[i+1]);return r;}
    private static void sort(List<Map<String,Object>> rows){rows.sort(Comparator.comparingLong(r->(Long)r.get("id")));}
    private Object parse(String value){try{return value==null?null:json.readTree(value);}catch(Exception e){throw changed();}}
    private List<Map<String,Object>> roles(long tenant){return rows("SELECT "+ROLE+" FROM admin_role WHERE merchant_id=? ORDER BY id",tenant);}
    private List<Map<String,Object>> levels(long tenant){return rows("SELECT "+LEVEL+" FROM member_level_config WHERE merchant_id=? ORDER BY id",tenant);}
    /** True means the owner handled the original tenant-wide default-category rule, including a legitimate skip. */
    public boolean initializeMenuCategory(){
        if(!menusEnabled)return false;var s=business();try{
            if(s.step!=4||s.menuDone||s.categories==null)throw invalid(s,"Invalid default category phase");s.menuDone=true;
            if(s.firstShop==null||!s.categories.isEmpty())return true;
            long id=ids.nextId(),shop=(Long)s.firstShop.get("id");var row=new TreeMap<String,Object>();row.put("id",id);row.put("merchant_id",s.tenant);row.put("shop_id",shop);row.put("name","默认分类");row.put("sort",0L);row.put("status",1L);
            s.categories.add(new TreeMap<>(row));s.menu.get("dish_category").add(new TreeMap<>(row));s.menuPlanned=true;
            jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'默认分类',0,1)",id,s.tenant,shop);return true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    public void planOpen(){
        if(!(TransactionSynchronizationManager.getResource(key) instanceof State)){if(tablesEnabled||menusEnabled)throw new IllegalStateException("Missing onboarding owner");return;}var s=business();try{
            if(s.step!=6||s.openPlanned||!Objects.equals(s.merchant.get("status"),2L))throw invalid(s,"Only ready draft can open");
            s.merchant.put("status",1L);for(var row:s.tokens)for(String col:List.of("token_version","authorization_version"))row.put(col,Math.addExact((Long)row.get(col),1));s.openPlanned=true;
        }catch(RuntimeException e){fail(s);throw e;}
    }
    private Map<String,Object> merchant(long tenant,boolean lock){return one("SELECT id,merchant_no,name,short_name,contact_name,status,plan_code,expire_at FROM merchant WHERE id=?"+(lock?" FOR UPDATE":""),tenant);}
    private Map<String,Object> firstShop(long tenant,boolean lock){return one("SELECT id,merchant_id FROM shop WHERE merchant_id=? ORDER BY id LIMIT 1"+(lock?" FOR UPDATE":""),tenant);}
    private List<Map<String,Object>> areas(long tenant){return rows("SELECT "+AREA+" FROM table_area WHERE merchant_id=? ORDER BY id",tenant);}
    private List<Map<String,Object>> categories(long tenant){return rows("SELECT "+OpeningMenuWriterTx.CATEGORY+" FROM dish_category WHERE merchant_id=? ORDER BY id",tenant);}
    private List<Map<String,Object>> tokens(long tenant){return rows("SELECT id,merchant_id,token_version,authorization_version FROM admin_user WHERE merchant_id=? ORDER BY id",tenant);}
    private List<Map<String,Object>> pay(long tenant,boolean lock){if(unified!=null)return unified.pay(tenant,lock);return rows("SELECT id,status FROM merchant_pay_config WHERE merchant_id=? AND channel='wechat' ORDER BY id"+(lock?" FOR SHARE":""),tenant);}
    private List<Map<String,Object>> mini(long tenant,boolean lock){if(unified!=null)return unified.mini();return rows("SELECT id,auth_status,deployed_version FROM merchant_miniapp WHERE merchant_id=? ORDER BY id DESC LIMIT 1"+(lock?" FOR SHARE":""),tenant);}
    private List<Map<String,Object>> tableConfig(long tenant,long shop){return rows("SELECT id,merchant_id,shop_id,area_id,table_no,seats,qr_token,CASE WHEN status IN (0,1,2) THEN 'ENABLED' WHEN status=3 THEN 'DISABLED' ELSE CONCAT('INVALID:',status) END AS enabled_class FROM dining_table WHERE merchant_id=? AND shop_id=? ORDER BY id",tenant,shop);}
    private List<Map<String,Object>> rows(String sql,Object...args){var result=new ArrayList<Map<String,Object>>();for(var row:jdbc.queryForList(sql,args)){var n=new TreeMap<String,Object>();row.forEach((k,v)->n.put(k,v instanceof Number number?number.longValue():v));result.add(n);}return result;}
    private Map<String,Object> one(String sql,Object...args){var rows=rows(sql,args);return rows.size()==1?rows.get(0):null;}
    private static BizException changed(){return new BizException(3013,"开通流程依据已变化，请刷新后重试");}
}
