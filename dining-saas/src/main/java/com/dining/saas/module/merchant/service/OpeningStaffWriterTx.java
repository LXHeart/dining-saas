package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.*;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.service.OnboardingStepRules;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.Clock;
import java.util.*;
import java.util.function.*;

/** Staff mutations authorize on entry and verify the requested post-state before the source SQL tail. */
@Component
public final class OpeningStaffWriterTx {
    private final boolean enabled;
    private final JdbcTemplate jdbc;
    private final OpeningSourceTx sources;
    private final Clock clock;
    private final IdGenerator ids;
    private final AuthorizationMutationGuard guard;
    private final PlatformActionAccess platformAccess;
    private final OpeningOnboardingTx onboarding;
    private final OpeningCoverageEntryGate gate;
    private final ThreadLocal<State> owner=new ThreadLocal<>();
    private enum Command {
        UPDATE("AdminAccountService.update"), DISABLE("AdminAccountService.disable"), DELETE("AdminAccountService.delete"),
        ROLES("AdminAccountService.assignRoles"), SCOPE("AdminShopScopeService.update"),
        ROLE_CREATE("AdminRoleService.create"), ROLE_UPDATE("AdminRoleService.update"),
        ROLE_DELETE("AdminRoleService.delete"), ROLE_PERMISSIONS("AdminRoleService.bindPermissions");
        final String entry;Command(String entry){this.entry=entry;}
    }
    private final TransactionTemplate own,legacy,platformLegacy;
    private final Object key=new Object();
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private record Identity(CurrentUser instance,Long actor,Long merchant,TokenType type,int token,boolean superAdmin,boolean impersonate,Set<String> permissions,ShopScope scope,String appid,Long member,boolean skip) {
        static Identity current(){var u=UserContext.get();if(u==null)throw new BizException(2001,"当前身份已失效");return new Identity(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()),u.getShopScope(),u.getAppid(),u.getMemberId(),TenantContext.isSkip());}
        void verify(){if(UserContext.get()!=instance||!equals(current()))throw new BizException(2001,"提交身份已变化");}
        void verifyRefresh(){
            var next=current();
            if(next.instance!=instance||!Objects.equals(actor,next.actor)||!Objects.equals(merchant,next.merchant)||type!=next.type
                    ||token!=next.token||impersonate!=next.impersonate||!Objects.equals(appid,next.appid)||!Objects.equals(member,next.member)
                    ||skip!=next.skip||!Objects.equals(merchant,TenantContext.peekTenantId())
                    ||!superAdmin&&(next.superAdmin||!permissions.containsAll(next.permissions)))throw new BizException(2001,"入场身份已变化");
        }
    }
    private static final Map<String,String> COLUMNS=Map.of(
        "admin_user","id,merchant_id,shop_id,scope_mode,authorization_version,username,password_hash,real_name,is_super,status,token_version",
        "admin_role","id,merchant_id,role_code,name,remark,is_super",
        "admin_user_role","merchant_id,user_id,role_id",
        "admin_user_shop","merchant_id,user_id,shop_id",
        "admin_role_permission","merchant_id,role_id,perm_id");
    private static final Map<String,List<String>> ROW_KEYS=Map.of(
        "admin_user",List.of("id"),"admin_role",List.of("id"),
        "admin_user_role",List.of("merchant_id","user_id","role_id"),
        "admin_user_shop",List.of("merchant_id","user_id","shop_id"),
        "admin_role_permission",List.of("merchant_id","role_id","perm_id"));
    private static final class State {
        final Object connection;Long tenant;Identity identity;Phase phase=Phase.BUSINESS;boolean failed,changed;
        Command command;Long target;Identity entryIdentity;OpeningLocalConnectionBinding physical;
        OpeningDeploymentAuthority.Deployment deployment;boolean refreshing,authorized;
        Set<Long> scopeLinks=Set.of();
        Set<Long> requiredAccounts;
        Map<String,List<Map<String,Object>>> expected;
        Map<String,Object> merchant;
        AuthorizationMutationGuard.Authority authority;
        boolean platform,creating,guardPlanned,adminPlanned;
        int onboardingStep;
        Identity platformEntry;
        Merchant newMerchant;
        Map<String,Object> plannedMerchant;
        OpeningSourceTx.CapturedSourceContext captured;
        final List<Runnable> checks=new ArrayList<>();
        State(Object connection){this.connection=connection;}
    }
    public OpeningStaffWriterTx(PlatformTransactionManager manager,JdbcTemplate jdbc,OpeningSourceTx sources,Clock clock,IdGenerator ids,AuthorizationMutationGuard guard,PlatformActionAccess platformAccess,OpeningOnboardingTx onboarding,OpeningCoverageEntryGate gate,
            @Value("${dining.opening.writer-w1b-enabled:false}") boolean enabled){
        this.jdbc=jdbc;this.sources=sources;this.clock=clock;this.ids=ids;this.guard=guard;this.platformAccess=platformAccess;this.onboarding=onboarding;this.gate=gate;this.enabled=enabled;
        own=template(manager,TransactionDefinition.PROPAGATION_REQUIRES_NEW,TransactionDefinition.ISOLATION_READ_COMMITTED,10);
        legacy=template(manager,TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.ISOLATION_READ_COMMITTED,TransactionDefinition.TIMEOUT_DEFAULT);
        platformLegacy=template(manager,TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.ISOLATION_DEFAULT,TransactionDefinition.TIMEOUT_DEFAULT);
    }
    private static TransactionTemplate template(PlatformTransactionManager m,int propagation,int isolation,int timeout){var t=new TransactionTemplate(m);t.setPropagationBehavior(propagation);t.setIsolationLevel(isolation);t.setTimeout(timeout);return t;}
    @jakarta.annotation.PostConstruct void schema(){if(enabled)OpeningWriterSchema.verify(jdbc);}
    public boolean enabled(){return enabled;}
    public boolean active(){return owner.get()!=null||TransactionSynchronizationManager.getResource(key) instanceof State;}
    /** Retained only to reject old untyped callers; a callback cannot choose a production entry. */
    public <T>T write(Supplier<T> work){OpeningWriterOwners.entry();var s=owner.get();if(s!=null)throw invalid(s,"Untyped staff entry");throw new IllegalStateException("A fixed staff command is required");}
    public void run(Runnable work){write(()->null);}
    private Identity entry(){
        OpeningWriterOwners.entry();var s=owner.get();if(s!=null)throw invalid(s,"Staff writer cannot be nested");onboarding.rejectNested();
        var identity=Identity.current();
        if(identity.type!=TokenType.ADMIN||identity.actor==null||identity.merchant==null||identity.impersonate||identity.skip
                ||!Objects.equals(identity.merchant,TenantContext.peekTenantId()))throw new BizException(2001,"需要有效的员工身份");
        return identity;
    }
    private <T>T command(Command command,Long target,Supplier<T> work){return execute(command,target,entry(),work);}
    public void updateAccount(Long id,Runnable work){command(Command.UPDATE,id,()->{work.run();return null;});}
    public void disableAccount(Long id,Runnable work){command(Command.DISABLE,id,()->{work.run();return null;});}
    public void deleteAccount(Long id,Runnable work){command(Command.DELETE,id,()->{work.run();return null;});}
    public void assignAccountRoles(Long id,List<Long> roles,Consumer<List<Long>> work){
        var identity=entry();var copy=roles==null?null:Collections.unmodifiableList(new ArrayList<>(roles));
        execute(Command.ROLES,id,identity,()->{work.accept(copy);return null;});
    }
    public <T>T updateScope(Long id,com.dining.saas.module.account.service.AdminShopScopeService.Update request,Function<com.dining.saas.module.account.service.AdminShopScopeService.Update,T> work){
        var identity=entry();var copy=request==null?null:new com.dining.saas.module.account.service.AdminShopScopeService.Update(request.mode(),request.shopIds()==null?null:Collections.unmodifiableList(new ArrayList<>(request.shopIds())),request.expectedVersion(),request.reason());
        return execute(Command.SCOPE,id,identity,()->work.apply(copy));
    }
    public <T>T createRole(Supplier<T> work){return command(Command.ROLE_CREATE,null,work);}
    public void updateRole(Long id,Runnable work){command(Command.ROLE_UPDATE,id,()->{work.run();return null;});}
    public void deleteRole(Long id,Runnable work){command(Command.ROLE_DELETE,id,()->{work.run();return null;});}
    public void bindRolePermissions(Long id,List<Long> permissions,Consumer<List<Long>> work){
        var identity=entry();var copy=permissions==null?null:Collections.unmodifiableList(new ArrayList<>(permissions));
        execute(Command.ROLE_PERMISSIONS,id,identity,()->{work.accept(copy);return null;});
    }
    /** Existing STAFF quota stays closed; preserve its entitlement -> merchant lock order. */
    public <T>T closedAccountCreate(Supplier<T> work){
        OpeningWriterOwners.entry();onboarding.rejectNested();
        if(enabled&&TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Staff writer must own its transaction");
        return (enabled?own:legacy).execute(tx->{work.get();throw new BizException(3013,"新增员工资源尚未配置");});
    }
    public <T>T platformCreate(Supplier<T> work){return platformCreate(null,work);}
    public <T>T platformCreate(String ip,Supplier<T> work){
        OpeningWriterOwners.entry();return onboarding.create(this,ip,work);
    }
    public <T>T platformAdvance(Long tenant,Supplier<T> work){return platformAdvance(tenant,null,work);}
    public <T>T platformAdvance(Long tenant,String ip,Supplier<T> work){return onboarding.advance(tenant,this,ip,work);}
    public com.dining.saas.module.platform.service.PlatformOnboardingService.AdvanceResult platformAdvance(Long tenant,String ip,
            com.dining.saas.module.platform.service.OnboardingAdvanceCommand command,
            Supplier<com.dining.saas.module.platform.service.PlatformOnboardingService.OnboardingDetail> work) {
        return onboarding.advance(tenant,this,ip,command,work);
    }

    void beginCreate(){var s=bind(true);s.creating=true;}
    void rejectNestedAdvance(){var s=owner.get();if(s!=null)throw invalid(s,"Staff writer cannot be nested");}
    void beginAdvance(long tenant){
        if(!enabled)throw new IllegalStateException("Staff participant is disabled");
        var s=bind(true);s.tenant=tenant;s.merchant=merchant(tenant);s.identity=Identity.current();s.expected=read(tenant);captureOnboardingStep(s);
    }
    boolean sealAdvance(){var s=(State)TransactionSynchronizationManager.getResource(key);if(s==null)throw new IllegalStateException("Missing staff participant");verify(s);return s.changed;}
    void finishAdvance(){var s=(State)TransactionSynchronizationManager.getResource(key);if(s==null)throw new IllegalStateException("Missing staff participant");bound(s);identity(s);if(s.failed||s.phase!=Phase.SEALED)throw invalid(s,"Staff participant is not sealed");s.phase=Phase.FINISHED;}
    private State bind(boolean platform){
        var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()));s.platform=platform;
        if(s.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Staff writer binding unavailable");
        if(owner.get()!=null)throw invalid(owner.get(),"Staff writer cannot be nested");owner.set(s);
        TransactionSynchronizationManager.bindResource(key,s);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
            @Override public void beforeCommit(boolean readOnly){bound(s);identity(s);if(readOnly||s.failed||s.phase!=Phase.FINISHED)throw invalid(s,"Staff writer did not finish");}
            @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);if(owner.get()==s)owner.remove();s.phase=Phase.COMPLETED;}
        });return s;
    }
    private void verify(State s){
        bound(s);identity(s);if(s.failed)throw invalid(s,"Staff command has already failed");s.phase=Phase.VERIFYING;
        if(s.expected==null)throw invalid(s,"Missing authorized staff post-state");
        if(s.creating&&(!s.guardPlanned||!s.adminPlanned))throw invalid(s,"Incomplete planned tenant bootstrap");
        canonical(s);
        if(!s.expected.equals(read(s.tenant))||!s.merchant.equals(merchant(s.tenant)))throw new BizException(3013,"员工授权状态已变化，请刷新后重试");
        for(var check:s.checks)check.run();identity(s);if(s.failed)throw invalid(s,"Staff verification has already failed");s.phase=Phase.SEALED;
    }
    private <T>T execute(Command command,Long target,Identity initial,Supplier<T> work){
        initial.verify();var deployment=gate.requireDeployment(command.entry);
        if(enabled&&TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Staff writer must own its transaction");
        return (enabled?own:legacy).execute(t->{
            var s=bind(false);s.command=command;s.target=target;s.entryIdentity=initial;s.identity=initial;s.tenant=initial.merchant;s.deployment=deployment;
            OpeningWriterOwners.bind(()->s.failed=true);
            try{
                if(!Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                        ||TransactionSynchronizationManager.isCurrentTransactionReadOnly())throw invalid(s,"Authorization writes require an actual non-read-only READ_COMMITTED transaction");
                identity(s);s.physical=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,command.entry);identity(s);
                T result=work.get();bound(s);identity(s);
                if(!s.authorized||!s.changed)throw invalid(s,"Staff command did not register its mutation");
                if(enabled){
                    verify(s);sources.verifyCaptured(s,s.captured);identity(s);
                    sources.finishCaptured(s,s.captured,Set.of(new OpeningSourceTx.Key(s.tenant,"TENANT",s.tenant,"STAFF")),clock.millis());
                }
                identity(s);s.phase=Phase.FINISHED;
                // Preserve W1b REQUIRED compatibility without the W1c-only synchronization layout restriction.
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                    @Override public void beforeCommit(boolean readOnly){bound(s);identity(s);if(readOnly||!s.authorized||s.phase!=Phase.FINISHED)throw invalid(s,"Staff command did not finish");}
                });
                return result;
            }catch(RuntimeException failure){s.failed=true;throw failure;}
        });
    }
    private void bound(State s){if(owner.get()!=s||!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(key)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Staff writer belongs to another transaction");}
    private IllegalStateException invalid(State s,String message){s.failed=true;return new IllegalStateException(message);}
    private State business(){
        var s=owner.get();if(s==null)throw new IllegalStateException("Missing authorized staff transaction");
        bound(s);if(s.failed||s.phase!=Phase.BUSINESS)throw invalid(s,"Staff writer already sealed");if(s.identity!=null)identity(s);return s;
    }
    private void identity(State s){try{
        if(s.failed||s.identity==null||s.tenant==null)throw invalid(s,"Missing staff participant");
        if(!Objects.equals(s.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");
        s.identity.verify();if(s.authority!=null)s.authority.verify();if(s.physical!=null)s.physical.verify();
    }catch(RuntimeException failure){s.failed=true;throw failure;}}
    /** Only this controlled call may replace the initial claims with the guard's current locked authorization. */
    public <T>T withAccountLocks(Supplier<T> locks){
        var s=business();if(s.platform||s.authority!=null||s.refreshing)throw invalid(s,"Staff authorization can only be captured once");
        s.refreshing=true;
        try{
            s.entryIdentity.verify();T result=locks.get();s.entryIdentity.verifyRefresh();
            s.identity=Identity.current();s.authority=guard.authority();identity(s);
            if(!enabled)captureRequiredAccounts(s);
            return result;
        }catch(RuntimeException failure){s.failed=true;throw failure;}finally{s.refreshing=false;}
    }
    /** Freeze only this legacy command's original targets; checking the original proof belongs to change(). */
    private void captureRequiredAccounts(State s){
        bound(s);identity(s);if(s.requiredAccounts!=null)throw invalid(s,"Staff targets already captured");
        List<Long> accounts=switch(s.command){
            case UPDATE,DISABLE,DELETE,ROLES,SCOPE->List.of(s.target);
            case ROLE_CREATE->List.of();
            case ROLE_UPDATE,ROLE_DELETE,ROLE_PERMISSIONS->jdbc.queryForList(
                    "SELECT user_id FROM admin_user_role WHERE merchant_id=? AND role_id=? ORDER BY user_id",Long.class,s.tenant,s.target);
        };
        if(accounts.stream().anyMatch(id->id==null||id<=0))throw invalid(s,"Invalid staff target account");
        bound(s);identity(s);s.requiredAccounts=Set.copyOf(accounts);
    }
    /** Captures the already authorized business prerequisites, without re-login after intentional self-revocation. */
    public void authorize(){
        var s=business();checked(s,()->{
            if(s.platform||s.authority==null)throw invalid(s,"Missing original account authorization and locks");
            s.authority.verify();if(enabled&&s.expected==null){s.expected=read(s.tenant);s.merchant=merchant(s.tenant);}
        });
    }
    private Map<String,Object> merchant(long tenant){return merchant(tenant,false);}
    private Map<String,Object> merchant(long tenant,boolean lock){var r=jdbc.queryForList("SELECT id,merchant_no,name,short_name,contact_name,status,plan_code,expire_at FROM merchant WHERE id=?"+(lock?" FOR UPDATE":""),tenant);if(r.size()!=1)throw new BizException(lock?3000:3013,lock?"商户不存在":"商户来源异常");return normalized(r.get(0));}
    private static Map<String,Object> normalized(Map<String,Object> row){var out=new TreeMap<String,Object>();row.forEach((k,v)->out.put(k,v instanceof Number n?n.longValue():v));return out;}
    private Map<String,List<Map<String,Object>>> read(long tenant){
        var out=new TreeMap<String,List<Map<String,Object>>>();
        new TreeMap<>(COLUMNS).forEach((table,columns)->out.put(table,new ArrayList<>(jdbc.queryForList("SELECT "+columns+" FROM "+table+" WHERE merchant_id=?",tenant).stream().map(OpeningStaffWriterTx::normalized).toList())));
        canonical(out);return out;
    }
    private void canonical(State s){canonical(s.expected);}
    private static void canonical(Map<String,List<Map<String,Object>>> tables){
        // Keep every row, including duplicates; compare full rows after numeric key ordering.
        tables.forEach((table,rows)->rows.sort((left,right)->{
            for(String key:ROW_KEYS.get(table)){int order=Long.compare((Long)left.get(key),(Long)right.get(key));if(order!=0)return order;}
            return 0;
        }));
    }
    private Map<String,Object> row(State s,String table,long id){
        if(s.authority!=null)try{
            if(table.equals("admin_user"))s.authority.requireAccounts(List.of(id));
            else if(table.equals("admin_role"))s.authority.requireAccounts(s.expected.get("admin_user_role").stream().filter(r->Objects.equals(r.get("role_id"),id)).map(r->(Long)r.get("user_id")).toList());
        }catch(RuntimeException failure){s.failed=true;throw failure;}
        return s.expected.get(table).stream().filter(r->Objects.equals(r.get("id"),id)).findFirst().orElseThrow(()->invalid(s,"Missing expected target"));
    }
    private State change(Command command,Long target){
        var s=business();if(s.platform||s.command!=command||!Objects.equals(s.target,target)||s.authority==null||s.changed)throw invalid(s,"Missing matching authorized staff command");
        try{
            if(!enabled){
                if(s.requiredAccounts==null)throw invalid(s,"Missing original staff targets");
                s.authority.requireAccounts(s.requiredAccounts);
            }
            s.physical.authorizeWrite(gate.requireNewIntent(s.command.entry));s.authorized=true;identity(s);
            if(enabled){if(s.expected==null)throw invalid(s,"Missing staff post-state");s.captured=sources.captureLegacy(s,s.tenant,Set.of(new OpeningSourceTx.Key(s.tenant,"TENANT",s.tenant,"STAFF")));identity(s);}
            s.changed=true;return s;
        }catch(RuntimeException failure){s.failed=true;throw failure;}
    }
    private void checked(State s,Runnable validation){try{validation.run();}catch(RuntimeException failure){s.failed=true;throw failure;}}
    private void bump(Map<String,Object> row){for(String col:List.of("token_version","authorization_version")){long value=(Long)row.get(col);row.put(col,Math.addExact(value,1));}}
    public void accountUpdate(long id,String name){var s=change(Command.UPDATE,id);if(!enabled)return;checked(s,()->row(s,"admin_user",id).put("real_name",StaffMutationRules.name(name,"姓名")));}
    public void accountDisable(long id){var s=change(Command.DISABLE,id);if(!enabled)return;checked(s,()->{var r=row(s,"admin_user",id);StaffMutationRules.notSuper((Number)r.get("is_super"),2003,"超级管理员不可禁用");r.put("status",0L);bump(r);});}
    public void accountDelete(long id){var s=change(Command.DELETE,id);if(!enabled)return;checked(s,()->{StaffMutationRules.notSuper((Number)row(s,"admin_user",id).get("is_super"),2003,"超级管理员不可删除");s.expected.get("admin_user").removeIf(r->Objects.equals(r.get("id"),id));for(String t:List.of("admin_user_role","admin_user_shop"))s.expected.get(t).removeIf(r->Objects.equals(r.get("user_id"),id));});}
    public void accountRoles(long id,List<Long> roles){var s=change(Command.ROLES,id);if(!enabled)return;checked(s,()->{
        var r=row(s,"admin_user",id);StaffMutationRules.notSuper((Number)r.get("is_super"),2003,"超级管理员的角色不可变更（不可降级）");
        List<Long> next=roles==null?List.of():roles;Set<Long> grants=roleGrants(s,next);guard.requirePermissionGrant(grants);
        if(Objects.equals(id,s.identity.actor))guard.requireNoPermissionGain(roleGrants(s,userRoles(s,id)),grants);
        bump(r);replace(s,"admin_user_role","user_id",id,"role_id",next);
    });}
    public void accountScope(long id,ShopScope scope,Long expectedVersion,String reason){var s=change(Command.SCOPE,id);s.scopeLinks=new HashSet<>(scope.shopIds());if(!enabled)return;checked(s,()->{
        var r=row(s,"admin_user",id);StaffMutationRules.scope(s.identity.scope,scope);if(scope.mode()!=ShopScope.Mode.ALL)StaffMutationRules.notSuper((Number)r.get("is_super"),2003,"超级管理员不可降级");
        StaffMutationRules.scopeRequest(expectedVersion,reason);StaffMutationRules.scopeVersion((Long)r.get("authorization_version"),expectedVersion);
        if(!scope.shopIds().isEmpty()){String params=String.join(",",Collections.nCopies(scope.shopIds().size(),"?"));var args=new ArrayList<Object>();args.add(s.tenant);args.addAll(scope.shopIds());if(jdbc.queryForObject("SELECT COUNT(*) FROM shop WHERE merchant_id=? AND id IN ("+params+")",Long.class,args.toArray())!=scope.shopIds().size())throw new BizException(2003,"部分门店不存在或不属于当前商户");}
        r.put("scope_mode",scope.mode().name());bump(r);replace(s,"admin_user_shop","user_id",id,"shop_id",scope.shopIds());
    });}
    private List<Long> userRoles(State s,long user){return s.expected.get("admin_user_role").stream().filter(r->Objects.equals(r.get("user_id"),user)).map(r->(Long)r.get("role_id")).toList();}
    private Set<Long> roleGrants(State s,Collection<Long> roles){
        for(Long id:roles)if(s.expected.get("admin_role").stream().noneMatch(r->Objects.equals(r.get("id"),id)))throw invalid(s,"Permission plan refers to a foreign or missing role");
        var grants=new HashSet<Long>();for(var r:s.expected.get("admin_role_permission"))if(roles.contains((Long)r.get("role_id")))grants.add((Long)r.get("perm_id"));return grants;
    }
    private void replace(State s,String table,String parent,long id,String child,Collection<Long> values){var rows=s.expected.get(table);rows.removeIf(r->Objects.equals(r.get(parent),id));for(Long value:values)rows.add(new TreeMap<>(Map.of("merchant_id",s.tenant,parent,id,child,value)));}
    public void roleCreate(AdminRole role){var s=change(Command.ROLE_CREATE,null);if(!enabled)return;checked(s,()->{
        if(role.getId()!=null||role.getMerchantId()!=null&&!Objects.equals(role.getMerchantId(),s.tenant)||!Integer.valueOf(0).equals(role.getIsSuper()))throw invalid(s,"Role create requires a new server-owned non-super role");
        String code=StaffMutationRules.roleCode(role.getRoleCode());StaffMutationRules.customRole(code);String name=StaffMutationRules.name(role.getName(),"角色名称");
        if(!code.equals(role.getRoleCode())||!name.equals(role.getName()))throw invalid(s,"Role input must be normalized before registration");
        if(s.expected.get("admin_role").stream().anyMatch(r->code.equals(r.get("role_code"))))throw new BizException(3000,"已存在同编码的角色："+code);
        role.setId(ids.nextId());var r=new TreeMap<String,Object>();r.put("id",role.getId());r.put("merchant_id",s.tenant);r.put("role_code",code);r.put("name",name);r.put("remark",role.getRemark());r.put("is_super",0L);s.expected.get("admin_role").add(r);
    });}
    public void roleUpdate(long id,String name,String remark){var s=change(Command.ROLE_UPDATE,id);if(!enabled)return;checked(s,()->{var r=row(s,"admin_role",id);r.put("name",StaffMutationRules.name(name,"角色名称"));if(remark!=null)r.put("remark",remark);});}
    public void roleDelete(long id){var s=change(Command.ROLE_DELETE,id);if(!enabled)return;checked(s,()->{var r=row(s,"admin_role",id);
        StaffMutationRules.notSuper((Number)r.get("is_super"),2003,"超级管理员角色不可删除");StaffMutationRules.deletableRoleCode((String)r.get("role_code"),(String)r.get("name"));StaffMutationRules.unusedRole(s.expected.get("admin_user_role").stream().filter(link->Objects.equals(link.get("role_id"),id)).count());
        s.expected.get("admin_role").removeIf(role->Objects.equals(role.get("id"),id));s.expected.get("admin_role_permission").removeIf(link->Objects.equals(link.get("role_id"),id));
    });}
    public void rolePermissions(long id,Set<Long> permissions){var s=change(Command.ROLE_PERMISSIONS,id);if(!enabled)return;checked(s,()->{
        StaffMutationRules.notSuper((Number)row(s,"admin_role",id).get("is_super"),3000,"超级管理员自动拥有全部权限点，无需也不能按角色绑定");
        if(!permissions.isEmpty()){String params=String.join(",",Collections.nCopies(permissions.size(),"?"));if(jdbc.queryForObject("SELECT COUNT(*) FROM admin_permission WHERE id IN ("+params+")",Long.class,permissions.toArray())!=permissions.size())throw new BizException(1000,"权限点不存在");}
        guard.requirePermissionGrant(permissions);var actorRoles=userRoles(s,s.identity.actor);
        if(actorRoles.contains(id)){var next=roleGrants(s,actorRoles.stream().filter(role->role!=id).toList());next.addAll(permissions);guard.requireNoPermissionGain(roleGrants(s,actorRoles),next);}
        replace(s,"admin_role_permission","role_id",id,"perm_id",permissions);s.expected.get("admin_user_role").stream().filter(r->Objects.equals(r.get("role_id"),id)).map(r->(Long)r.get("user_id")).distinct().forEach(user->bump(row(s,"admin_user",user)));
    });}
    /** Auxiliary inserts are not independent authorized writers. Expected links were registered by their outer command. */
    public void scopeLink(long user,long shop){
        var s=business();if(s.platform||s.command!=Command.SCOPE||!s.authorized||!Objects.equals(s.target,user)||!s.scopeLinks.remove(shop))throw invalid(s,"Unplanned staff scope link");
        if(enabled&&(s.expected==null||s.expected.get("admin_user_shop").stream().noneMatch(r->Objects.equals(r.get("user_id"),user)&&Objects.equals(r.get("shop_id"),shop))))throw invalid(s,"Unplanned staff scope link");
    }
    public void requireAccountInitialization(){var s=business();throw invalid(s,"Ordinary account creation is unavailable");}
    public void requireParticipant(){
        // This legacy helper belongs to platform INIT; ordinary scope initialization has a separate closed guard.
        if(!enabled&&owner.get()==null&&TransactionSynchronizationManager.isActualTransactionActive()&&UserContext.get()!=null&&UserContext.get().getTokenType()==TokenType.PLATFORM)return;
        var s=business();if(!s.platform||s.expected==null)throw invalid(s,"Unowned platform staff helper");
    }

    /** Only the top-level owner allocates the ID and performs the INSERT. */
    void planNewMerchant(Merchant merchant){if(!enabled)return;var s=business();checked(s,()->{
        if(!s.platform||!s.creating||s.newMerchant!=null||merchant.getId()==null||merchant.getId()<=0)throw invalid(s,"Invalid tenant bootstrap plan");
        platformAccess.read("merchant:create");s.platformEntry=Identity.current();s.newMerchant=merchant;s.plannedMerchant=merchantFields(merchant);
        if(!Integer.valueOf(2).equals(merchant.getStatus())||merchant.getExpireAt()!=null)throw invalid(s,"Bootstrap must remain a draft without service period");
    });}
    void acceptNewMerchant(Merchant merchant){if(!enabled)return;var s=business();checked(s,()->{
        if(!s.platform||!s.creating||s.tenant!=null||s.newMerchant!=merchant||merchant.getId()==null||merchant.getId()<=0)throw invalid(s,"Tenant was not created by this bootstrap");
        s.platformEntry.verify();var actual=merchantFields(merchant);if(!actual.equals(s.plannedMerchant))throw invalid(s,"Bootstrap parent differs from its request");
        s.tenant=merchant.getId();TenantContext.setTenantId(s.tenant);var access=platformAccess.lock("merchant:create");s.identity=Identity.current();s.merchant=new TreeMap<>(s.plannedMerchant);s.merchant.put("id",s.tenant);
        s.expected=new TreeMap<>();COLUMNS.keySet().forEach(table->s.expected.put(table,new ArrayList<>()));s.checks.add(access::verify);
    });}
    private static Map<String,Object> merchantFields(Merchant merchant){
        var row=new TreeMap<String,Object>();row.put("id",merchant.getId());row.put("merchant_no",merchant.getMerchantNo());row.put("name",merchant.getName());row.put("short_name",merchant.getShortName());row.put("contact_name",merchant.getContactName());row.put("status",merchant.getStatus()==null?null:merchant.getStatus().longValue());row.put("plan_code",merchant.getPlanCode());row.put("expire_at",merchant.getExpireAt());return row;
    }
    private State platformState(boolean creating){var s=business();if(!s.platform||s.creating!=creating||s.expected==null)throw invalid(s,"Missing matching platform command");return s;}
    /** Captured before the callback can write, from this tenant's real business prerequisites. */
    private void captureOnboardingStep(State s){
        Integer status=((Number)s.merchant.get("status")).intValue();OnboardingStepRules.requireDraft(status);
        var pay=onboardingPay(s.tenant,true);var mini=onboardingMini(s.tenant,true);
        boolean initialized=jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Long.class,s.tenant)>0;
        boolean paid=pay.size()==1&&Objects.equals(((Number)pay.get(0).get("status")).intValue(),1);
        boolean authorized=!mini.isEmpty()&&Objects.equals(((Number)mini.get(0).get("auth_status")).intValue(),1);
        boolean deployed=!mini.isEmpty()&&mini.get(0).get("deployed_version") instanceof String version&&!version.isBlank();
        s.onboardingStep=OnboardingStepRules.current(status,paid,authorized,initialized,deployed);
        s.checks.add(()->{
            if(!pay.equals(onboardingPay(s.tenant,false))||!mini.equals(onboardingMini(s.tenant,false)))throw new BizException(3013,"开通流程前置已变化，请刷新后重试");
            if(s.onboardingStep==6&&jdbc.queryForObject("SELECT COUNT(*) FROM member_level_config WHERE merchant_id=?",Long.class,s.tenant)==0)throw new BizException(3013,"系统初始化状态已变化");
        });
    }
    private List<Map<String,Object>> onboardingPay(long tenant,boolean lock){return jdbc.queryForList("SELECT id,status FROM merchant_pay_config WHERE merchant_id=? AND channel='wechat' ORDER BY id"+(lock?" FOR SHARE":""),tenant);}
    private List<Map<String,Object>> onboardingMini(long tenant,boolean lock){return jdbc.queryForList("SELECT id,auth_status,deployed_version FROM merchant_miniapp WHERE merchant_id=? ORDER BY id DESC LIMIT 1"+(lock?" FOR SHARE":""),tenant);}
    public void planEmptyGuard(){if(!enabled)return;var s=platformState(true);if(s.guardPlanned)throw invalid(s,"Bootstrap guard already planned");s.guardPlanned=true;
        s.checks.add(()->{var rows=jdbc.queryForList("SELECT merchant_id,version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",s.tenant);if(rows.size()!=1||!Objects.equals(rows.get(0).get("merchant_id"),s.tenant)||((Number)rows.get(0).get("version")).longValue()!=0||rows.get(0).get("current_subscription_id")!=null)throw new BizException(3013,"商户初始权益状态已变化");});
    }
    public void planInitialAdmin(AdminUser admin){if(!enabled)return;var s=platformState(true);checked(s,()->{
        if(s.adminPlanned||admin.getId()==null||admin.getId()<=0||!Objects.equals(admin.getMerchantId(),s.tenant)||admin.getShopId()!=null
                ||!Integer.valueOf(1).equals(admin.getIsSuper())||!Integer.valueOf(1).equals(admin.getStatus())||!"ALL".equals(admin.getScopeMode())
                ||!Long.valueOf(0).equals(admin.getAuthorizationVersion())||admin.getTokenVersion()!=null&&admin.getTokenVersion()!=0
                ||admin.getUsername()==null||admin.getUsername().isBlank()||admin.getPasswordHash()==null||admin.getPasswordHash().isBlank())throw invalid(s,"Invalid initial administrator plan");
        var row=new TreeMap<String,Object>();row.put("id",admin.getId());row.put("merchant_id",s.tenant);row.put("shop_id",null);row.put("scope_mode","ALL");row.put("authorization_version",0L);row.put("username",admin.getUsername());row.put("password_hash",admin.getPasswordHash());row.put("real_name",admin.getRealName());row.put("is_super",1L);row.put("status",1L);row.put("token_version",0L);
        s.expected.get("admin_user").add(row);s.adminPlanned=true;s.changed=true;
    });}
    public void planDefaultRole(AdminRole role){if(!enabled)return;var s=platformState(false);checked(s,()->{
        if(s.onboardingStep!=4)throw invalid(s,"Default roles belong only to the authorized initialization step");
        String name=Map.of("manager","店长","cashier","收银员").get(role.getRoleCode());
        if(name==null||!name.equals(role.getName())||role.getId()!=null||!Objects.equals(role.getMerchantId(),s.tenant)||!Integer.valueOf(0).equals(role.getIsSuper())||role.getRemark()!=null
                ||s.expected.get("admin_role").stream().anyMatch(row->Objects.equals(row.get("role_code"),role.getRoleCode())))throw invalid(s,"Invalid default role insert plan");
        role.setId(ids.nextId());var row=new TreeMap<String,Object>();row.put("id",role.getId());row.put("merchant_id",s.tenant);row.put("role_code",role.getRoleCode());row.put("name",name);row.put("remark",null);row.put("is_super",0L);s.expected.get("admin_role").add(row);s.changed=true;
    });}
    /** The original STEP_OPEN changes service state and credentials, not staff qualification. */
    public void planPlatformOpen(){if(!enabled)return;var s=platformState(false);checked(s,()->{if(s.onboardingStep!=6||!Objects.equals(s.merchant.get("status"),2L))throw invalid(s,"Only a ready draft merchant can complete onboarding");s.merchant.put("status",1L);s.expected.get("admin_user").forEach(this::bump);});}
}
