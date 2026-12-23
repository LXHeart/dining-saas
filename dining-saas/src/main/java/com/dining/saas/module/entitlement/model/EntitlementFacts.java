package com.dining.saas.module.entitlement.model;

import java.util.*;

/** Detached state read under one guard lock. All temporal fields use business-zone epoch milliseconds. */
public record EntitlementFacts(long tenant, int merchantStatus, Long version, Contract contract,
        PackageIdentity packageIdentity, List<Grant> grants, Set<Long> shops, com.dining.saas.module.merchant.model.ShopQuotaUsage shopUsage) {
    public EntitlementFacts {grants=List.copyOf(grants);shops=Set.copyOf(shops);}
    public record Contract(long id,long merchantId,String subscriptionNo,Long packageVersionId,int schemaVersion,
        String json,String hash,String cycle,String kind,Long start,Long end,Long graceEnd,Integer trialDays,Integer graceDays,
        String timeSource,String status,String configurationStatus,long version,String source) {}
    public record PackageIdentity(long id,String code,int version,int schemaVersion,String status) {}
    public record Grant(long id,long merchantId,long subscriptionId,String type,String reference,String code,
        String scopeMode,String shopIdsJson,String valueJson,Long from,Long to,String status,long version) {}
}
