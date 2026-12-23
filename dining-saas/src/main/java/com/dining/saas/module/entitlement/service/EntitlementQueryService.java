package com.dining.saas.module.entitlement.service;

import com.dining.saas.security.MerchantAccess;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.mini.service.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Authenticated projection boundary. Client tenant/clock/scope never enters the reader. */
@Service @RequiredArgsConstructor
public class EntitlementQueryService {
    private final TenantActionAccess tenantAccess;
    private final PlatformActionAccess platformAccess;
    private final EntitlementReader reader;
    private final CustomerIdentityService identities;
    private final MiniAppIdResolver apps;
    private final JdbcTemplate jdbc;
    public EntitlementView admin(){
        tenantAccess.read("service:view");long tenant=TenantContext.getTenantId();requireAvailableMerchant(tenant);
        var result=reader.read(tenant).view();tenantAccess.read("service:view");requireAvailableMerchant(tenant);return result;
    }
    public EntitlementView platform(long tenant){
        platformAccess.read("merchant:view");var result=reader.read(tenant).view();platformAccess.read("merchant:view");return result;
    }
    public EntitlementView.MiniStatus mini(){
        long tenant=miniIdentity();var result=reader.read(tenant).mini();miniIdentity();return result;
    }
    private long miniIdentity(){
        CurrentUser user=UserContext.get();
        if(user==null || user.getUserId()==null || user.getMerchantId()==null || !Objects.equals(user.getMerchantId(),TenantContext.peekTenantId()))throw new BizException(ResultCode.UNAUTHORIZED);
        long tenant=user.getMerchantId();requireAvailableMerchant(tenant);
        if(user.getTokenType()==TokenType.CUSTOMER){
            identities.current();var app=apps.requireAuthorizedByAppid(user.getAppid());
            if(!Objects.equals(app.getMerchantId(),tenant))throw new BizException(ResultCode.UNAUTHORIZED);
        }else if(user.getTokenType()==TokenType.MEMBER){
            var members=jdbc.query("SELECT status,token_version FROM member WHERE merchant_id=? AND id=?",(rs,n)->new int[]{rs.getInt(1),rs.getInt(2)},tenant,user.getUserId());
            if(members.size()!=1 || members.get(0)[0]!=1 || members.get(0)[1]!=user.getTokenVersion())throw new BizException(ResultCode.UNAUTHORIZED);
        }else throw new BizException(ResultCode.UNAUTHORIZED);
        return tenant;
    }
    private void requireAvailableMerchant(long tenant){
        var status=jdbc.query("SELECT status FROM merchant WHERE id=?",(rs,n)->rs.getObject(1,Integer.class),tenant);
        // Identity access and the live contractual projection are separate decisions.
        if(status.size()!=1 || !MerchantAccess.permitsOrdinaryIdentity(status.get(0)))throw new BizException(ResultCode.UNAUTHORIZED,"商户当前不可访问");
    }
}
