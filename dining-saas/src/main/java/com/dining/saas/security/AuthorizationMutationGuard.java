package com.dining.saas.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;

/** Authorization writers share one tenant mutex, then lock all participating accounts in ID order. */
@Service @RequiredArgsConstructor
public class AuthorizationMutationGuard {
    private final MerchantMapper merchants;
    private final AdminUserMapper users;
    private final ShopScopeResolver scopes;
    private final AdminPermissionService permissions;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final Object proofKey=new Object();
    private static final class Binding {Authority authority;}
    /** Unforgeable evidence of the original complete, ordered account lock and authorization check. */
    public final class Authority {
        private final Binding binding;
        private final Object connection;
        private final CurrentUser principal;
        private final Long tenant,actor;
        private final TokenType type;
        private final int token;
        private final boolean superAdmin,impersonate;
        private final Set<String> actions;
        private final ShopScope scope;
        private final Set<Long> accounts;
        private Authority(Binding binding,Collection<Long> accounts){
            this.binding=binding;this.accounts=Set.copyOf(accounts);connection=TransactionSynchronizationManager.getResource(jdbc.getDataSource());
            principal=UserContext.get();tenant=principal.getMerchantId();actor=principal.getUserId();type=principal.getTokenType();token=principal.getTokenVersion();
            superAdmin=principal.isSuperAdmin();impersonate=principal.isImpersonate();actions=Set.copyOf(principal.getPermissions());scope=principal.getShopScope();
        }
        public void verify(){
            if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(proofKey)!=binding
                    ||binding.authority!=this||connection==null||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=connection)
                throw new IllegalStateException("Authorization lock evidence belongs to another transaction");
            CurrentUser u=UserContext.get();
            if(u!=principal||!Objects.equals(tenant,TenantContext.peekTenantId())||!Objects.equals(actor,u.getUserId())
                    ||!Objects.equals(tenant,u.getMerchantId())||type!=u.getTokenType()||token!=u.getTokenVersion()
                    ||superAdmin!=u.isSuperAdmin()||impersonate!=u.isImpersonate()||!actions.equals(u.getPermissions())||!Objects.equals(scope,u.getShopScope()))
                throw new BizException(ResultCode.UNAUTHORIZED,"锁内授权身份已变化");
        }
        public void requireAccounts(Collection<Long> targets){verify();if(!accounts.containsAll(targets))throw new IllegalStateException("Staff target was not in the authorized lock set");}
    }
    private void publishProof(Collection<Long> accounts){
        Binding binding=(Binding)TransactionSynchronizationManager.getResource(proofKey);
        if(binding==null){
            binding=new Binding();Binding captured=binding;TransactionSynchronizationManager.bindResource(proofKey,binding);
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void suspend(){TransactionSynchronizationManager.unbindResource(proofKey);}
                @Override public void resume(){TransactionSynchronizationManager.bindResource(proofKey,captured);}
                @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(proofKey)==captured)TransactionSynchronizationManager.unbindResource(proofKey);}
            });
        }
        binding.authority=new Authority(binding,accounts);
    }
    public Authority authority(){
        Binding binding=(Binding)TransactionSynchronizationManager.getResource(proofKey);
        if(binding==null||binding.authority==null)throw new IllegalStateException("Missing original account authorization and locks");
        binding.authority.verify();return binding.authority;
    }
    public void tenantLock() {
        CurrentUser u=UserContext.get();
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Authorization mutation requires a transaction");
        if(!Integer.valueOf(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Authorization writes require an actual READ_COMMITTED transaction");
        if(u==null || u.getTokenType()!=TokenType.ADMIN || u.getUserId()==null || !Objects.equals(u.getMerchantId(),TenantContext.peekTenantId()))
            throw new BizException(ResultCode.FORBIDDEN,"当前身份不能变更员工授权");
        Merchant merchant=merchants.selectOne(new LambdaQueryWrapper<Merchant>().eq(Merchant::getId,u.getMerchantId()).last("FOR UPDATE"));
        if(merchant==null || !(MerchantAccess.permitsOrdinaryIdentity(merchant.getStatus()) || Integer.valueOf(2).equals(merchant.getStatus())))
            throw new BizException(ResultCode.UNAUTHORIZED,"商户已停用");
    }
    public AdminUser lockSelf() {
        tenantLock(); CurrentUser u=UserContext.get();
        AdminUser account=users.selectOne(new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getId,u.getUserId())
                .eq(AdminUser::getMerchantId,u.getMerchantId()).last("FOR UPDATE"));
        scopes.attachLocked(u,account);return account;
    }
    public Map<Long,AdminUser> lockAccounts(Collection<Long> targets) {
        tenantLock();CurrentUser u=UserContext.get();TreeSet<Long> ids=new TreeSet<>(targets);ids.add(u.getUserId());
        Map<Long,AdminUser> locked=new LinkedHashMap<>();
        for(Long id:ids) {
            AdminUser a=users.selectOne(new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getId,id)
                    .eq(AdminUser::getMerchantId,u.getMerchantId()).last("FOR UPDATE"));
            if(a==null) throw new BizException(ResultCode.FORBIDDEN,"账号不存在或不可管理");locked.put(id,a);
        }
        // The locked attach is the only trusted grant refresh; freeze it as the authorization boundary.
        ShopScope trustedScope=scopes.attachLocked(u,locked.get(u.getUserId()));
        boolean trustedSuper=u.isSuperAdmin();Set<String> trustedActions=Set.copyOf(u.getPermissions());
        if(!u.hasPermission("account:manage")) throw new BizException(ResultCode.FORBIDDEN,"无账号管理权限");
        for(Long id:targets) requireManage(locked.get(id));
        // Scope/permission drift of the same CurrentUser during target/holder queries must not be published as the Authority.
        if(u!=UserContext.get()||trustedSuper!=u.isSuperAdmin()||!trustedActions.equals(u.getPermissions())||!Objects.equals(trustedScope,u.getShopScope()))
            throw new BizException(ResultCode.UNAUTHORIZED,"锁内授权身份已变化");
        publishProof(locked.keySet());
        return locked;
    }
    public void requireManage(AdminUser target) {
        if(target==null || !Objects.equals(target.getMerchantId(),UserContext.get().getMerchantId()) || !scopes.current().covers(TransactionSynchronizationManager.isActualTransactionActive()?scopes.ofLocked(target):scopes.of(target)))
            throw new BizException(ResultCode.FORBIDDEN,"目标账号包含不可管理的门店范围");
    }
    public void requireCredentialControl(AdminUser target) {
        CurrentUser actor=UserContext.get();
        if(!actor.isSuperAdmin() && (Integer.valueOf(1).equals(target.getIsSuper()) ||
                !actor.getPermissions().containsAll(permissions.loadPermissionCodes(target.getId(),target.getMerchantId(),false))))
            throw new BizException(ResultCode.FORBIDDEN,"不能重置权限高于自己的账号密码");
    }
    public void requireGrant(ShopScope target) {
        StaffMutationRules.scope(scopes.current(),target);
    }
    public void requirePermissionGrant(Set<Long> ids) {
        CurrentUser u=UserContext.get();
        StaffMutationRules.grant(u.isSuperAdmin(),u.getPermissions(),permissions.permCodesOfIds(ids));
    }
    public void requireNoPermissionGain(Collection<Long> before,Collection<Long> after){
        Set<Long> gained=StaffMutationRules.gained(before,after);
        if(!gained.isEmpty())throw new BizException(ResultCode.FORBIDDEN,"不能给自己提权："+permissions.permCodesOfIds(gained));
    }
}
