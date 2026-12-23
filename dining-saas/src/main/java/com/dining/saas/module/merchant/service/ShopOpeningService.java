package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.module.entitlement.service.*;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.store.service.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;

/** IF017 B0. A bounded local snapshot; deliberately has no ID generator, writer or gateway. */
@Service
public class ShopOpeningService {
    private final ResourceAdmission admission;
    private final ShopSaleEligibility shops;
    private final ShopCalendarStore calendars;
    private final OpeningConfigurationReader configurations;
    private final OpeningProfileStore openingProfiles;
    private final OpeningCheckStore checks;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate read;
    public ShopOpeningService(ResourceAdmission admission,ShopSaleEligibility shops,ShopCalendarStore calendars,
            OpeningConfigurationReader configurations,OpeningProfileStore openingProfiles,OpeningCheckStore checks,JdbcTemplate jdbc,Clock clock,PlatformTransactionManager manager) {
        this.admission=admission;this.shops=shops;this.calendars=calendars;this.configurations=configurations;this.openingProfiles=openingProfiles;this.checks=checks;this.jdbc=jdbc;this.clock=clock;
        read=new TransactionTemplate(manager);read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setTimeout(10);
        // Shared locking reads protect authority. All operations are SELECT; no read-only driver hint
        // because MySQL's READ ONLY transaction mode rejects these locking reads.
    }
    public record SourceVersion(String scopeType,String scopeId,String domain,String revision,String coverage) {}
    public record Fact(String key,Object value) {}
    public record Evaluation(String result,String sourceState,String evidenceLevel,List<String> reasonCodes,long evaluatedAt,
            Long validUntil,List<SourceVersion> sourceVersions,List<Fact> facts,Object material) {}
    public record Repair(String routeKey,String shopId,boolean enabled,String disabledReason) {}
    public record Item(String code,String title,boolean requiredForRehearsal,Evaluation live,Object last,String effectiveResult,
            String effectiveState,List<String> invalidationReasons,Repair repair) {}
    public record Profile(String version,String openingOwnerId,String openingOwnerName,String ownerState,String fulfillmentMode,Long updatedAt) {}
    public record View(int contractVersion,String shopId,long evaluatedAt,String zone,Profile profile,List<SourceVersion> sourceVersions,
            List<Item> items,String latestRunId,String localReadiness,String realReadiness,List<String> supportedOperations,
            List<String> requiredForRehearsal,boolean canStartRehearsal,List<String> startBlockedReasons,ShopTradingEvaluator.Trading trading) {}
    static record Result(String result,String sourceState,List<String> reasons,List<Fact> facts,Long validUntil) {}
    static Result result(String state,String source,String reason,Fact... facts){return new Result(state,source,reason==null?List.of():List.of(reason),List.of(facts),null);}
    static Fact fact(String key,Object value){return new Fact(key,value);}
    public View get(long shop) {
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Opening read must not inherit business locks");
        var actor=UserContext.get();
        if(actor==null)throw new BizException(ResultCode.UNAUTHORIZED);
        if(actor.getTokenType()!=TokenType.ADMIN)throw new BizException(ResultCode.FORBIDDEN);
        return read.execute(tx->snapshot(shop));
    }
    private View snapshot(long shop) {
        var c=admission.beginRead(true,true);c.scope().require(shop);
        var view=facts(c,shop);return checks.enabled()?OpeningCheckStore.project(view,checks.latest(c.tenant(),shop)):view;
    }
    /** Same-connection assembly: the caller already holds authority locks; this adds no locks/transactions. */
    View facts(ResourceAdmission.Context c,long shop) {
        return facts(c,shop,clock.millis());
    }
    /** A writer captures one command time and uses it for every subsequent fact observation. */
    View facts(ResourceAdmission.Context c,long shop,long evaluatedAt) {
        var profiles=jdbc.query("SELECT (CHAR_LENGTH(TRIM(name))>0 AND CHAR_LENGTH(TRIM(address))>0 AND contact_phone_enc IS NOT NULL AND OCTET_LENGTH(contact_phone_enc)>0) FROM shop WHERE merchant_id=? AND id=?",
                (r,n)->r.getBoolean(1),c.tenant(),shop);
        if(profiles.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"门店不存在或不可访问");
        Instant at=Instant.ofEpochMilli(evaluatedAt);long now=evaluatedAt;var evaluation=admission.current(c,now);var decision=evaluation.action(shop,"ORDER_CREATE");
        var base=shops.read(c.tenant(),shop,evaluation.view().entitlementVersion()!=null,false);var calendar=calendars.read(c.tenant(),shop);
        var trading=ShopTradingEvaluator.project(shop,base,decision,calendar,at);
        var items=new ArrayList<Item>();
        var openingProfile=openingProfiles.read(c.tenant(),shop);
        var service=result(decision.allowed()?"PASS":decision.errorCode()==3013?"UNKNOWN":"FAIL",
                decision.errorCode()==3013?"MISSING_CONFIGURATION":"AVAILABLE",decision.reason(),
                fact("serviceState",evaluation.view().serviceState()),fact("allowed",decision.allowed()),fact("reason",decision.reason()));
        service=new Result(service.result,service.sourceState,service.reasons,service.facts,serviceBoundary(c.tenant(),evaluation.view(),now));
        items.add(item(c.tenant(),shop,now,"SERVICE","服务与权益",true,service,"SERVICE",List.of("TENANT.SERVICE")));
        String profileState=!profiles.get(0)||!"ACTIVE".equals(calendar.status())?"FAIL":!"OPENED".equals(base.lifecycle())?("UNVERIFIED".equals(base.lifecycle())?"UNKNOWN":"FAIL"):"PASS";
        var profile=result(profileState,"PASS".equals(profileState)?"AVAILABLE":"INVALID".equals(calendar.status())?"INVALID_CONFIGURATION":"MISSING_CONFIGURATION",
                "PASS".equals(profileState)?null:!profiles.get(0)?"SHOP_PROFILE_INCOMPLETE":!"ACTIVE".equals(calendar.status())?"SHOP_CALENDAR_"+calendar.status():"SHOP_"+base.lifecycle(),
                fact("lifecycle",base.lifecycle()),fact("profileComplete",profiles.get(0)),fact("calendarStatus",calendar.status()));
        items.add(item(c.tenant(),shop,now,"SHOP","门店资料与营业日历",true,profile,"SHOP",checks.enabled()?List.of("SHOP.SHOP","SHOP.CALENDAR","TENANT.SERVICE"):List.of("SHOP.SHOP","SHOP.CALENDAR")));
        items.add(item(c.tenant(),shop,now,"MENU","菜单结构",true,configurations.menu(c.tenant(),shop),"MENU",List.of("SHOP.MENU")));
        items.add(item(c.tenant(),shop,now,"STAFF","人员与门店授权",true,configurations.staff(c.tenant(),shop),"STAFF",List.of("TENANT.STAFF")));
        items.add(item(c.tenant(),shop,now,"TABLE_CONFIG","桌台与入口配置",true,configurations.tables(c.tenant(),shop),"TABLE",List.of("SHOP.TABLE")));
        items.add(item(c.tenant(),shop,now,"PAYMENT_CONFIG","支付配置",false,configurations.payment(c.tenant(),now),"PAYMENT",List.of("TENANT.PAYMENT")));
        boolean selected=openingProfile.fulfillmentMode()!=null;
        items.add(item(c.tenant(),shop,now,"FULFILLMENT_SELECTION","演练出餐路径",true,result(selected?"UNKNOWN":"FAIL","MISSING_CONFIGURATION",selected?"FULFILLMENT_SIMULATOR_NOT_AVAILABLE":"FULFILLMENT_NOT_SELECTED",fact("mode",openingProfile.fulfillmentMode()),fact("scope","SIMULATION_SELECTION_ONLY")),"OPENING",List.of("SHOP.FULFILLMENT")));
        boolean assigned=openingProfile.openingOwnerId()!=null,active="ACTIVE".equals(openingProfile.ownerState());
        items.add(item(c.tenant(),shop,now,"OWNER","开业负责人",true,result(active?"PASS":"FAIL",active?"AVAILABLE":"MISSING_CONFIGURATION",active?null:assigned?"OWNER_INVALID":"OWNER_UNASSIGNED",fact("assigned",assigned),fact("activeInScope",active)),"OPENING",List.of("SHOP.OWNER","TENANT.STAFF")));
        String[][] external={{"APP_SUBJECT","小程序主体认证","APP","TENANT.APP"},{"APP_CATEGORY_TRADE","类目与交易规范","APP","TENANT.APP"},{"APP_PRIVACY_LOGIN","隐私与登录","APP","TENANT.APP"},{"APP_AUTH_RELEASE","授权与发布","APP","TENANT.APP"},{"PAYMENT_REAL","真实收退款","PAYMENT","TENANT.PAYMENT","TENANT.APP"},{"SCAN_REAL","真机扫码落店","TABLE","SHOP.TABLE","TENANT.APP"},{"FULFILLMENT_REAL","实际出餐链路","OPENING","SHOP.FULFILLMENT","SHOP.MENU"}};
        var materials=checks.enabled()?checks.latestMaterials(c.tenant(),shop):Map.<String,OpeningCheckStore.MaterialSummary>of();
        for(var x:external){
            var domains=new ArrayList<>(Arrays.asList(x).subList(3,x.length));if(checks.enabled())domains.add("SHOP.MATERIAL");
            var i=item(c.tenant(),shop,now,x[0],x[1],false,result("UNKNOWN","UNVERIFIED_EXTERNAL","EXTERNAL_EVIDENCE_NOT_VERIFIED",fact("evidenceAvailable",false)),x[2],domains);
            var material=materials.get(x[0]);if(material!=null){var e=i.live();var reasons=new ArrayList<>(e.reasonCodes());reasons.add("MATERIAL_PENDING");var next=new Evaluation("UNKNOWN","WRITER_UNCOVERED","MATERIAL_ONLY",List.copyOf(reasons),now,e.validUntil(),e.sourceVersions(),e.facts(),material);i=new Item(i.code(),i.title(),i.requiredForRehearsal(),next,null,"UNKNOWN","UNCHECKED",i.invalidationReasons(),i.repair());}items.add(i);
        }
        var sources=sources(c.tenant(),shop,List.of("TENANT.SERVICE","TENANT.STAFF","TENANT.PAYMENT","TENANT.APP","SHOP.SHOP","SHOP.CALENDAR","SHOP.MENU","SHOP.TABLE","SHOP.OWNER","SHOP.FULFILLMENT","SHOP.MATERIAL"));
        return new View(1,Long.toString(shop),now,"Asia/Shanghai",openingProfile,sources,List.copyOf(items),null,"UNKNOWN","NOT_VERIFIED",openingProfiles.enabled()?List.of("READ","PROFILE_SAVE"):List.of("READ"),items.stream().filter(Item::requiredForRehearsal).map(Item::code).toList(),false,List.of("CHECK_NOT_SAVED"),trading);
    }
    private Item item(long tenant,long shop,long at,String code,String title,boolean required,Result result,String route,List<String> domains){
        var eval=new Evaluation(result.result,result.sourceState,"UNVERIFIED_EXTERNAL".equals(result.sourceState)?"NONE":"LOCAL_FACT",result.reasons,at,result.validUntil,sources(tenant,shop,domains),result.facts,null);
        return new Item(code,title,required,eval,null,"UNKNOWN","UNCHECKED",List.of("CHECK_NOT_SAVED"),repair(route,shop,code));
    }
    private Repair repair(String route,long shop,String code){
        String permission=switch(route){case "SHOP","STAFF","OPENING"->"account:manage";case "SERVICE"->"service:view";case "MENU"->"dish:view";case "TABLE"->"table:operate";case "PAYMENT"->"pay:config";default->null;};
        boolean implemented=Set.of("SHOP","STAFF","SERVICE","PAYMENT").contains(route) || openingProfiles.enabled() && Set.of("OWNER","FULFILLMENT_SELECTION").contains(code);
        boolean allowed=permission!=null && UserContext.get().hasPermission(permission);
        return new Repair(route,Long.toString(shop),implemented&&allowed,!implemented?"TARGET_NOT_IMPLEMENTED":allowed?null:"TARGET_PERMISSION_REQUIRED");
    }
    private List<SourceVersion> sources(long tenant,long shop,List<String> domains){return openingProfiles.sources(tenant,shop,domains);}

    private Long serviceBoundary(long tenant,EntitlementView view,long now){
        var times=new ArrayList<Long>(Arrays.asList(view.serviceStart(),view.serviceEnd(),view.graceEnd()));
        for(var c:view.capabilities())for(var s:c.sources()){times.add(s.validFrom());times.add(s.validTo());}
        // Future ACTIVE sources are absent from the current evaluator projection. These
        // persisted boundaries conservatively expire the read; they never grant eligibility.
        var boundaries=jdbc.query("SELECT g.valid_from,g.valid_to FROM merchant_entitlement_grant g JOIN merchant_entitlement_guard guard ON guard.merchant_id=g.merchant_id AND guard.current_subscription_id=g.subscription_id WHERE g.merchant_id=? AND g.status='ACTIVE' AND g.valid_from IS NOT NULL AND g.valid_to>g.valid_from",
                (r,n)->new Long[]{r.getObject(1,LocalDateTime.class).atZone(ShopCalendarRules.ZONE).toInstant().toEpochMilli(),r.getObject(2,LocalDateTime.class).atZone(ShopCalendarRules.ZONE).toInstant().toEpochMilli()},tenant);
        for(var boundary:boundaries)times.addAll(Arrays.asList(boundary));
        return times.stream().filter(Objects::nonNull).filter(t->t>now).min(Long::compare).orElse(null);
    }
}
