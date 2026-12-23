package com.dining.saas.security;

/** Merchant safety gate only. Sales eligibility still requires the live service contract. */
public final class MerchantAccess {
    private MerchantAccess() {}

    public static boolean permitsOrdinaryIdentity(Integer status) {
        return Integer.valueOf(1).equals(status) || Integer.valueOf(3).equals(status);
    }
}
