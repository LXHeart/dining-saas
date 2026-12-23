package com.dining.saas.module.entitlement.model;

import java.util.List;

/** No raw contract prices or credentials leave this projection. IDs/versions are decimal strings. */
public record EntitlementView(String subscriptionNo, Integer packageVersion, String entitlementVersion,
        String serviceState, Long serviceStart, Long serviceEnd, Long graceEnd, String configurationStatus,
        List<Capability> capabilities, List<Quota> quotas, List<String> allowedAftercareActions,
        List<String> reasonCodes, long evaluatedAt, String snapshotHash) {
    public EntitlementView {capabilities=List.copyOf(capabilities);quotas=List.copyOf(quotas);
        allowedAftercareActions=List.copyOf(allowedAftercareActions);reasonCodes=List.copyOf(reasonCodes);}
    public record Scope(String mode,List<String> shopIds) {
        public Scope {shopIds=List.copyOf(shopIds);}
        public boolean includes(Long shopId) {return "TENANT".equals(mode) || shopId!=null && shopIds.contains(shopId.toString());}
    }
    public record Source(String type,String reference,String version,boolean enabled,Scope scope,Long validFrom,Long validTo) {}
    public record Capability(String code,boolean allowed,Scope scope,List<Source> sources,Long validTo,String reason) {
        public Capability {sources=List.copyOf(sources);}
    }
    public record Quota(String resource,String mode,Long limit,Long used,Long overLimit,String countingPolicy,String countingStatus) {}
    public record MiniStatus(boolean canCreateOrder,String reason,boolean canViewOwnOrders,boolean aftercareAvailable) {}
}
