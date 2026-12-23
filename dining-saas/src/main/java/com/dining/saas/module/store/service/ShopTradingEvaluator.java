package com.dining.saas.module.store.service;

import com.dining.saas.module.entitlement.service.EntitlementEvaluator;
import com.dining.saas.module.entitlement.service.ShopSaleEligibility;
import java.time.Instant;

/** Preserve C3 reason precedence; a schedule never bypasses shop, identity or service restrictions. */
public final class ShopTradingEvaluator {
    private ShopTradingEvaluator() {}
    public record Trading(int tradingContractVersion,String shopId,String lifecycle,String statusReason,boolean canAcceptNewOrder,
                          Integer businessStatus,String calendarVersion,String calendarStatus,String scheduleState,String scheduleDate,
                          Long windowStart,Long windowEnd,String businessDate,String businessDayStatus,String zone,long evaluatedAt,Long nextBoundaryAt) {}
    public static EntitlementEvaluator.Decision calendarDecision(ShopCalendarRules.Evaluation schedule) {
        return switch(schedule.scheduleState()) {
            case "OPEN" -> new EntitlementEvaluator.Decision(true,0,null);
            case "CLOSED" -> new EntitlementEvaluator.Decision(false,3011,"SHOP_CALENDAR_CLOSED");
            case "OUTSIDE_HOURS" -> new EntitlementEvaluator.Decision(false,3011,"SHOP_OUTSIDE_HOURS");
            case "UNCONFIGURED" -> new EntitlementEvaluator.Decision(false,3013,"SHOP_CALENDAR_UNCONFIGURED");
            default -> new EntitlementEvaluator.Decision(false,3013,"SHOP_CALENDAR_INVALID");
        };
    }
    public static EntitlementEvaluator.Decision decision(ShopSaleEligibility.State shop,EntitlementEvaluator.Decision tenant,ShopCalendarRules.Evaluation schedule) {
        return !shop.decision().allowed() ? shop.decision() : !tenant.allowed() ? tenant : calendarDecision(schedule);
    }
    public static Trading project(long id,ShopSaleEligibility.State shop,EntitlementEvaluator.Decision tenant,ShopCalendarStore.State calendar,Instant at) {
        var s=calendar.evaluate(at);var d=decision(shop,tenant,s);
        return new Trading(1,Long.toString(id),shop.lifecycle(),d.reason(),d.allowed(),shop.businessStatus(),calendar.version(),calendar.status(),s.scheduleState(),s.scheduleDate(),s.windowStart(),s.windowEnd(),null,"UNCONFIGURED",s.zone(),s.evaluatedAt(),s.nextBoundaryAt());
    }
}
