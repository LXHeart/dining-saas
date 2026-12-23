package com.dining.saas.module.mini.service;

import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Application validation only. Tenant identity comes from a verified entry or signed JWT. */
@Service @RequiredArgsConstructor
public class MiniAppIdResolver {
    private final PlatformMiniapp platform;
    public MerchantMiniapp requireAuthorizedByAppid(String appid) {
        return platform.require(appid, TenantContext.peekTenantId());
    }
    public void assertMatch(String appidHeader) {
        if (appidHeader != null && !appidHeader.isBlank()) platform.require(appidHeader, TenantContext.getTenantId());
    }
    public MerchantMiniapp currentApp() { return platform.application(TenantContext.getTenantId()); }
}
