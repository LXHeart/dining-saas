package com.dining.saas.module.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.account.entity.*;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service @RequiredArgsConstructor
public class AdminShopScopeService {
    private final AdminUserMapper users;
    private final AdminUserShopMapper links;
    private final ShopMapper shops;
    private final ShopScopeResolver scopes;
    private final AuthorizationMutationGuard guard;
    private final AdminOperationLogMapper logs;
    private final ObjectMapper json;
    private final com.dining.saas.module.merchant.service.OpeningStaffWriterTx staffWriter;
    public record Update(String mode,List<Long> shopIds,Long expectedVersion,String reason) {}

    public ShopScope get(Long id) {
        AdminUser target=users.selectById(id);guard.requireManage(target);return scopes.of(target);
    }
    public ShopScope normalize(String mode,List<Long> ids) {
        ShopScope.Mode parsed;
        try {parsed=ShopScope.Mode.valueOf(mode);} catch(Exception e){throw new BizException(ResultCode.PARAM_ERROR,"门店范围必须为ALL/SET/NONE");}
        TreeSet<Long> unique=new TreeSet<>();
        if(ids!=null) for(Long id:ids) {if(id==null || id<=0) throw new BizException(ResultCode.PARAM_ERROR,"门店编号无效");unique.add(id);}
        if(parsed!=ShopScope.Mode.SET && !unique.isEmpty()) throw new BizException(ResultCode.PARAM_ERROR,"只有指定门店范围可以携带门店列表");
        if(!unique.isEmpty() && shops.selectCount(new LambdaQueryWrapper<Shop>().eq(Shop::getMerchantId,TenantContext.getTenantId()).in(Shop::getId,unique))!=unique.size())
            throw new BizException(ResultCode.FORBIDDEN,"部分门店不存在或不属于当前商户");
        return new ShopScope(parsed,unique,0);
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public ShopScope update(Long id,Update request,String ip) {return staffWriter.updateScope(id,request,copy->updateWork(id,copy,ip));}
    private ShopScope updateWork(Long id,Update request,String ip) {
        if(request==null)
            throw new BizException(ResultCode.PARAM_ERROR,"请提供当前授权版本和变更原因（最多256字）");
        StaffMutationRules.scopeRequest(request.expectedVersion(),request.reason());
        AdminUser target=staffWriter.withAccountLocks(()->guard.lockAccounts(List.of(id))).get(id);
        ShopScope before=scopes.ofLocked(target),next=normalize(request.mode(),request.shopIds());guard.requireGrant(next);
        if(next.mode()!=ShopScope.Mode.ALL)StaffMutationRules.notSuper(target.getIsSuper(),2003,"超级管理员不可降级");
        StaffMutationRules.scopeVersion(before.authorizationVersion(),request.expectedVersion());
        staffWriter.authorize();staffWriter.accountScope(id,next,request.expectedVersion(),request.reason());
        links.delete(new LambdaQueryWrapper<AdminUserShop>().eq(AdminUserShop::getUserId,id));
        for(Long shopId:next.shopIds()) insert(id,shopId);
        int changed=users.update(null,new LambdaUpdateWrapper<AdminUser>().eq(AdminUser::getId,id)
                .eq(AdminUser::getAuthorizationVersion,request.expectedVersion())
                .set(AdminUser::getScopeMode,next.mode().name()).set(AdminUser::getAuthorizationVersion,before.authorizationVersion()+1)
                .set(AdminUser::getTokenVersion,(target.getTokenVersion()==null?0:target.getTokenVersion())+1));
        if(changed!=1) throw new BizException(3014,"授权已变化，请刷新后重试");
        ShopScope result=new ShopScope(next.mode(),next.shopIds(),before.authorizationVersion()+1);
        AdminOperationLog log=new AdminOperationLog();log.setUserId(UserContext.getUserId());log.setModule("account");log.setAction("shop_scope_update");
        log.setTargetType("admin_user");log.setTargetId(id);log.setIp(ip);
        try {log.setBeforeJson(json.writeValueAsString(before));log.setAfterJson(json.writeValueAsString(Map.of("scope",result,"reason",request.reason().trim())));}
        catch(Exception e){throw new IllegalStateException(e);}logs.insert(log);
        return result;
    }
    /** Called only within authorized account creation transaction. */
    public void initialize(AdminUser user,Long oldShopId) {
        staffWriter.requireAccountInitialization();
        ShopScope scope=normalize(oldShopId==null?"NONE":"SET",oldShopId==null?List.of():List.of(oldShopId));guard.requireGrant(scope);
        user.setScopeMode(scope.mode().name());user.setAuthorizationVersion(0L);user.setTokenVersion(0);
    }
    public void insert(Long userId,Long shopId) {
        staffWriter.scopeLink(userId,shopId);
        AdminUserShop link=new AdminUserShop();link.setUserId(userId);link.setShopId(shopId);links.insert(link);
    }
}
