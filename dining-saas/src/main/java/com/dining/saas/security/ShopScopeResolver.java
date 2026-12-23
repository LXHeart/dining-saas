package com.dining.saas.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.account.entity.*;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;

@Service @RequiredArgsConstructor
public class ShopScopeResolver {
    private final AdminUserMapper users;
    private final AdminUserShopMapper links;
    private final ShopMapper shops;
    private final AdminPermissionService permissions;

    public boolean isAdmin(CurrentUser u) {return u!=null && (u.getTokenType()==TokenType.ADMIN || u.getTokenType()==TokenType.ADMIN_IMPERSONATE);}
    public ShopScope resolve(CurrentUser u) {
        requirePrincipal(u);
        AdminUser account=users.selectOne(new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getId,u.getUserId()).eq(AdminUser::getMerchantId,u.getMerchantId()));
        return attach(u,account);
    }
    public ShopScope current() {
        CurrentUser u=UserContext.get();requirePrincipal(u);
        return u.getShopScope()==null?resolve(u):u.getShopScope();
    }
    /** Call at the beginning of the actual short write transaction, before object locks. */
    public ShopScope lockForWrite() {
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Scope write check requires an active short transaction");
        if(!Integer.valueOf(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Authorization writes require an actual READ_COMMITTED transaction");
        CurrentUser u=UserContext.get();requirePrincipal(u);
        AdminUser account=users.selectOne(new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getId,u.getUserId())
                .eq(AdminUser::getMerchantId,u.getMerchantId()).last("FOR UPDATE"));
        return attachLocked(u,account);
    }
    public ShopScope attach(CurrentUser u,AdminUser account) {return attach(u,account,false);}
    public ShopScope attachLocked(CurrentUser u,AdminUser account) {return attach(u,account,true);}
    private ShopScope attach(CurrentUser u,AdminUser account,boolean currentRead) {
        requirePrincipal(u);
        if(u.getTokenType()==TokenType.ADMIN_IMPERSONATE)
            throw new BizException(ResultCode.FORBIDDEN,"平台支持会话需要明确范围与时限，当前尚未启用");
        if(account==null || !Objects.equals(account.getMerchantId(),u.getMerchantId()) || !Integer.valueOf(1).equals(account.getStatus())
                || u.getTokenVersion()!=(account.getTokenVersion()==null?0:account.getTokenVersion()))
            throw new BizException(ResultCode.UNAUTHORIZED,"授权已变化，请重新登录");
        // Keep the narrower onboarding / impersonation claims; no promotion from role name or signed scope data.
        boolean trustedSuper=u.isSuperAdmin() && Integer.valueOf(1).equals(account.getIsSuper());
        Set<String> live=permissions.loadPermissionCodes(account.getId(),account.getMerchantId(),Integer.valueOf(1).equals(account.getIsSuper()),currentRead);
        if(!trustedSuper) {live=new HashSet<>(live);live.retainAll(u.getPermissions());}
        u.setSuperAdmin(trustedSuper);u.setPermissions(Set.copyOf(live));
        ShopScope scope=of(account,currentRead);u.setShopScope(scope);return scope;
    }
    public ShopScope of(AdminUser account) {return of(account,false);}
    public ShopScope ofLocked(AdminUser account) {return of(account,true);}
    private ShopScope of(AdminUser account,boolean currentRead) {
        ShopScope.Mode mode;
        try {mode=ShopScope.Mode.valueOf(account.getScopeMode());} catch(Exception ignored){mode=ShopScope.Mode.NONE;}
        Set<Long> ids=new TreeSet<>();
        if(mode==ShopScope.Mode.SET) {
            Set<Long> candidate=new HashSet<>();
            for(AdminUserShop link:links.selectList(new LambdaQueryWrapper<AdminUserShop>().eq(AdminUserShop::getMerchantId,account.getMerchantId()).eq(AdminUserShop::getUserId,account.getId()).last(currentRead,"FOR SHARE"))) candidate.add(link.getShopId());
            if(!candidate.isEmpty()) for(Shop shop:shops.selectList(new LambdaQueryWrapper<Shop>().eq(Shop::getMerchantId,account.getMerchantId()).in(Shop::getId,candidate))) ids.add(shop.getId());
        }
        return new ShopScope(mode,ids,account.getAuthorizationVersion()==null?0:account.getAuthorizationVersion());
    }
    public ShopScope requireWrite(String permission) {
        ShopScope scope=lockForWrite();
        if(!UserContext.get().hasPermission(permission)) throw new BizException(ResultCode.FORBIDDEN,"没有该操作权限："+permission);
        return scope;
    }
    public ShopScope requested(Long shopId) {
        ShopScope scope=current().narrow(shopId);
        if(shopId!=null && shops.selectById(shopId)==null) throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");
        return scope;
    }
    private void requirePrincipal(CurrentUser u) {
        if(!isAdmin(u) || u.getUserId()==null || u.getMerchantId()==null || !Objects.equals(u.getMerchantId(),TenantContext.peekTenantId()))
            throw new BizException(ResultCode.UNAUTHORIZED,"需要有效的员工身份");
    }
}
