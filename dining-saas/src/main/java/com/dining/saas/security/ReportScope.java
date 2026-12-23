package com.dining.saas.security;

import java.util.Objects;
import java.util.Set;

/** Immutable, server-resolved query and export authorization snapshot. */
public record ReportScope(Long merchantId, ShopScope shops, Long actorId, int tokenVersion, TokenType tokenType) {
    public ReportScope { Objects.requireNonNull(merchantId); Objects.requireNonNull(shops); }
    public Long getMerchantId() { return merchantId; }
    public boolean isAll() { return shops.mode() == ShopScope.Mode.ALL; }
    public boolean isNone() { return shops.mode() == ShopScope.Mode.NONE; }
    public Set<Long> getShopIds() { return shops.shopIds(); }
}
