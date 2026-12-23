package com.dining.saas.security;

import com.dining.saas.common.*;
import java.util.Set;

/** Fail closed while remaining business modules are being migrated; each route needs scoped service evidence. */
public final class ScopedAdminRoutes {
    private ScopedAdminRoutes() {}
    private static final Set<String> EXACT=Set.of(
            "/admin/shift/handover",
            "/admin/service/entitlements","/admin/me","/admin/logout","/admin/password/change",
            "/admin/member/list","/admin/member/asset-adjustment-policy","/admin/member/asset-adjustments",
            "/admin/pay/onboarding","/admin/pay/onboarding/submit","/admin/pay/onboarding/refresh","/admin/pay/onboarding/media",
            "/admin/shop-design","/admin/shop-design/preview","/admin/shop-design/publish",
            "/admin/pay/config","/admin/pay/config/status","/admin/pay/config/verify",
            "/admin/account","/admin/account/list","/admin/role","/admin/role/list","/admin/permission/list",
            "/admin/shop","/admin/shop/list","/admin/shop/options","/admin/shop/quota","/admin/shop/legacy-create-result",
            "/admin/table","/admin/table/list","/admin/table/open","/admin/table/merge","/admin/table/transfer","/admin/table/close",
            "/admin/table/qrcode/batch","/admin/table/config/list",
            "/admin/table-area","/admin/table-area/list",
            "/admin/dish/category/commands","/admin/dish/publish",
            "/admin/dish","/admin/dish/list","/admin/dish/category","/admin/dish/category/list","/admin/combo",
            "/admin/home/blocks","/admin/home/block","/admin/home/block/preview","/admin/home/block/publish",
            "/admin/order/create","/admin/order/settle","/admin/order/settle-plan",
            "/admin/refund/preview","/admin/refund/apply","/admin/refund/prepare","/admin/refund/plans",
            "/admin/kitchen/orders","/admin/kitchen/compensate","/admin/kitchen/dish/sold-out",
            "/admin/report/overview","/admin/report/order","/admin/report/dish","/admin/report/member","/admin/daily-settle");
    public static void requireCovered(CurrentUser user,String path) {
        if(user.getTokenType()!=TokenType.ADMIN || user.getShopScope().mode()==ShopScope.Mode.ALL) return;
        boolean covered=EXACT.contains(path)
                || path.matches("/admin/shop-design/requests/[A-Za-z0-9_-]{1,64}")
                || path.matches("/admin/shop/[0-9]+/entry(?:/rotate)?")
                || path.matches("/admin/exceptions(?:/[A-Za-z0-9_-]{1,64}(?:/(?:claim|release|assign|notes|wait|recheck|close))?)?")
                || path.matches("/admin/exception-sources/(?:WX_NOTIFY|REFUND_PLAN|ASSET_ADJUSTMENT)/[0-9]+(?:/case)?")
                || path.matches("/admin/exception-inbox(?:/[A-Za-z0-9_-]{1,64}/(?:read|retry))?")
                || path.matches("/admin/report/daily-check(?:/[0-9]+/sources)?")
                || path.matches("/admin/member/[0-9]+/assets")
                || path.matches("/admin/member/[0-9]+/asset-adjustments(?:/preview)?")
                || path.matches("/admin/member/asset-adjustments/[A-Za-z0-9_-]{1,64}(?:/(?:review|cancel|revise|resume))?")
                || path.matches("/admin/member/asset-adjustment-requests/[A-Za-z0-9_-]{1,64}")
                || path.matches("/admin/member/[0-9]+/asset-flows(?:/(?:POINT|GROWTH|PRINCIPAL|GIFT)/[0-9]+/source)?")
                || path.matches("/admin/pay/config/requests/[A-Za-z0-9_-]{1,64}(?:/resume)?")
                || path.matches("/admin/account/[0-9]+(?:/(?:shop-scope|roles|disable|reset-pwd))?")
                || path.matches("/admin/role/[0-9]+(?:/permissions)?")
                || path.matches("/admin/shop/[0-9]+(?:/(?:business-hour|archive-preview|archive|restore))?")
                || path.matches("/admin/shop/[0-9]+/(?:opening|trading-state|calendar(?:/preview|/requests/[A-Za-z0-9_-]{1,64})?)")
                || path.matches("/admin/shop/[0-9]+/opening/(?:rehearsals(?:/TRIAL-[1-9][0-9]*(?:/steps)?)?|owner-options|profile|checks(?:/[0-9]+)?|materials|requests/[A-Z_]+/[A-Za-z0-9_-]{1,64})")
                || path.matches("/admin/shop/requests/(?:CREATE|UPDATE|HOURS|ARCHIVE|RESTORE)/[A-Za-z0-9_-]{1,64}")
                || path.matches("/admin/table/[0-9]+(?:/qrcode(?:/material)?)?")
                || path.matches("/admin/table/session/[A-Za-z0-9_-]+/people")
                || path.matches("/admin/dish/requests/(?:CATEGORY_CREATE|DISH_PUBLISH)/[A-Za-z0-9_-]{1,64}")
                || path.matches("/admin/dish/[0-9]+(?:/(?:status|sold-out|price|spec|default-sku))?")
                || path.matches("/admin/dish/(?:category|spec)/[0-9]+")
                || path.matches("/admin/dish/combo/[0-9]+/items")
                || path.matches("/admin/dish/combo/item/[0-9]+")
                || path.matches("/admin/combo/[0-9]+(?:/items|/item/[0-9]+)?")
                || path.matches("/admin/sku/[0-9]+/stock")
                || path.matches("/admin/home/requests/[A-Za-z0-9_-]{1,64}")
                || path.matches("/admin/home/block/[0-9]+(?:/(?:items|sort|status|content))?")
                || path.matches("/admin/order/table/[0-9]+/bill")
                || path.matches("/admin/order/[0-9]+/items")
                || path.matches("/admin/order/[A-Za-z0-9_-]+/payment-anomalies")
                || path.matches("/admin/refund/[A-Za-z0-9_-]+(?:/(?:start|confirm|cancel|refresh))?")
                || path.matches("/admin/refund/system/R[0-9a-f]{20}(?:/(?:refresh|recover))?")
                || path.matches("/admin/kitchen/order/[0-9]+(?:/(?:items|accept|finish|cancel))?")
                || path.matches("/admin/kitchen/item/[0-9]+/(?:finish|refund)");
        if(!covered) throw new BizException(ResultCode.FORBIDDEN,"当前门店范围暂不支持访问此功能");
    }
}
