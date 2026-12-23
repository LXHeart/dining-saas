package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.service.ResourceAdmission;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.util.*;
import java.util.function.Function;
import static com.dining.saas.module.merchant.service.OpeningRehearsalCodec.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;

/** C0 exposes authorized history and original successful intents only. It has no new-write call path. */
@Service
public class OpeningRehearsalService {
    private final OpeningRehearsalStore store;private final OpeningCheckStore checks;private final ShopOpeningService opening;
    private final ResourceAdmission admission;private final JdbcTemplate jdbc;private final TransactionTemplate read;
    private final OpeningCoverageEntryGate gate;
    public OpeningRehearsalService(OpeningRehearsalStore store,OpeningCheckStore checks,ShopOpeningService opening,ResourceAdmission admission,JdbcTemplate jdbc,PlatformTransactionManager manager,OpeningCoverageEntryGate gate){
        this.store=store;this.checks=checks;this.opening=opening;this.admission=admission;this.jdbc=jdbc;this.gate=gate;
        read=new TransactionTemplate(manager);read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setReadOnly(true);read.setTimeout(10);
    }
    public record TrialView(Trial trial,String effectiveState,List<String> staleReasons,List<Action> allowedActions,boolean canContinue,List<Event> events){}
    public record TrialSummary(String trialNo,String shopId,String version,Stage stage,Scenario scenario,long createdAt,long updatedAt,String environment,boolean simulationOnly,String effectiveState){}
    /** Fixed command identity: the caller supplies an operation constant, never an entry, domain or lease. */
    private static String entry(boolean save,String operation){
        return switch(operation){
            case "TRIAL_CREATE"->save?"OpeningRehearsalService.save#TRIAL_CREATE":"OpeningRehearsalService.request#TRIAL_CREATE";
            case "TRIAL_STEP"->save?"OpeningRehearsalService.save#TRIAL_STEP":"OpeningRehearsalService.request#TRIAL_STEP";
            default->throw OpeningRehearsalInput.invalid();
        };
    }
    /** entry==null is an ordinary authorized projection read; a history entry needs a live deployment before the transaction
     *  and, after current authorization and the schema switch, the independent history lease. It never opens a new write. */
    private <T>T authorized(long shop,String entry,Function<ResourceAdmission.Context,T> work){
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Rehearsal history cannot inherit business locks");
        var actor=UserContext.get();if(actor==null)throw new BizException(ResultCode.UNAUTHORIZED);
        if(actor.getTokenType()!=TokenType.ADMIN||actor.isImpersonate()||actor.getUserId()==null||actor.getMerchantId()==null||!Objects.equals(actor.getMerchantId(),TenantContext.peekTenantId()))throw new BizException(ResultCode.FORBIDDEN);
        long tenant=actor.getMerchantId(),id=actor.getUserId();int token=actor.getTokenVersion();
        var deployment=entry==null?null:gate.requireDeployment(entry);
        return read.execute(t->{
            var c=admission.beginRead(true,false);c.scope().require(shop);
            if(jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id=?",Integer.class,c.tenant(),shop)!=1)throw new BizException(ResultCode.FORBIDDEN);
            if(!store.enabled())throw closed();
            if(deployment!=null){
                var lease=gate.requireHistoryRead(entry);deployment.authorize(lease,entry);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                    @Override public void beforeCommit(boolean readOnly){deployment.authorize(lease,entry);}
                });
            }
            T result=work.apply(c);
            if(UserContext.get()!=actor||actor.getTokenType()!=TokenType.ADMIN||actor.isImpersonate()||!Objects.equals(actor.getMerchantId(),tenant)||!Objects.equals(actor.getUserId(),id)||actor.getTokenVersion()!=token||!Objects.equals(TenantContext.peekTenantId(),tenant))throw new BizException(ResultCode.UNAUTHORIZED);
            return result;
        });
    }
    public JsonNode save(long shop,OpeningRehearsalInput input){
        return authorized(shop,entry(true,input.operation()),c->{input.validateScope(c.tenant(),shop);var original=store.find(c.tenant(),c.actor(),input.operation(),input.requestId());
            if(original!=null)return store.replay(c.tenant(),shop,c.actor(),input,original);throw closed();});
    }
    public OpeningProfileService.RequestResult request(long shop,String operation,String key){
        if(!Set.of("TRIAL_CREATE","TRIAL_STEP").contains(operation))throw OpeningRehearsalInput.invalid();ShopResourceInput.request(TextNode.valueOf(key));
        return authorized(shop,entry(false,operation),c->{var original=store.find(c.tenant(),c.actor(),operation,key);
            return original==null||original.shop()!=shop?new OpeningProfileService.RequestResult(1,operation,key,"NOT_FOUND",null):new OpeningProfileService.RequestResult(1,operation,key,"SUCCEEDED",store.verified(c.tenant(),operation,key,original));});
    }
    public TrialView detail(long shop,String no){OpeningRehearsalInput.trial(no);return authorized(shop,null,c->{var h=store.history(c.tenant(),shop,no);if(h==null)throw new BizException(ResultCode.FORBIDDEN);return project(c,shop,h);});}
    public PageResult<TrialSummary> list(long shop,long page,long size,String stage){
        if(page<1||size<1||size>100)throw OpeningRehearsalInput.invalid();long offset;try{offset=Math.multiplyExact(page-1,size);if(stage!=null)Stage.valueOf(stage);}catch(RuntimeException ex){throw OpeningRehearsalInput.invalid();}
        return authorized(shop,null,c->{long total=store.count(c.tenant(),shop,stage);var rows=store.numbers(c.tenant(),shop,size,offset,stage).stream().map(no->{var h=store.history(c.tenant(),shop,no);require(h!=null);var view=project(c,shop,h);var t=h.trial();return new TrialSummary(t.trialNo(),t.shopId(),t.version(),t.stage(),t.scenario(),t.createdAt(),t.updatedAt(),"SIMULATION",true,view.effectiveState());}).toList();return PageResult.of(page,size,total,rows);});
    }
    private TrialView project(ResourceAdmission.Context c,long shop,OpeningRehearsalStore.History history){
        Trial trial=history.trial();var run=checks.run(c.tenant(),shop,Long.parseLong(trial.checkRunId()));require(run!=null);
        require(run.checkerVersion().equals(trial.checkerVersion())&&run.profileVersion().equals(trial.profileVersion())&&trial.createdAt()>=run.checkedAt());
        require(run.sourceVersions().stream().filter(s->OpeningRehearsalInput.DOMAINS.contains(s.scopeType()+"."+s.domain())).toList().equals(trial.sourceVersions()));
        var live=opening.facts(c,shop);var reasons=new LinkedHashSet<String>();
        if(!live.profile().version().equals(trial.profileVersion()))reasons.add("PROFILE_CHANGED");
        for(var item:OpeningCheckStore.current(live,run))if(item.requiredForRehearsal()){
            reasons.addAll(item.invalidationReasons());if(!item.effectiveResult().equals("PASS"))reasons.add("CHECK_NOT_PASSED");
        }
        return new TrialView(trial,reasons.isEmpty()?"CURRENT":"STALE",List.copyOf(reasons),List.of(),false,history.events());
    }
    private static BizException closed(){return new BizException(3013,"隔离演练新建与推进尚未开放，已保存记录可继续核对");}
}
