package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.model.EntitlementFacts;
import com.dining.saas.module.entitlement.model.EntitlementFacts.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.*;
import java.time.*;
import java.util.*;

/** Internal authority reader. HTTP callers go through EntitlementQueryService authentication. */
@Component
public class EntitlementReader {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final EntitlementEvaluator evaluator;
    private final Clock clock;
    private final com.dining.saas.module.merchant.service.ShopQuotaReader shopQuota;
    private final ShopSaleEligibility shopSales;
    private final com.dining.saas.module.store.service.ShopCalendarStore calendars;
    private final TransactionTemplate read;
    private final com.dining.saas.module.merchant.service.OpeningOnboardingTx onboarding;
    public EntitlementReader(JdbcTemplate jdbc,EntitlementEvaluator evaluator,Clock clock,PlatformTransactionManager manager,com.dining.saas.module.merchant.service.ShopQuotaReader shopQuota,ShopSaleEligibility shopSales,com.dining.saas.module.store.service.ShopCalendarStore calendars,com.dining.saas.module.merchant.service.OpeningOnboardingTx onboarding){
        this.jdbc=jdbc;this.evaluator=evaluator;this.clock=clock;this.shopQuota=shopQuota;
        this.shopSales=shopSales;
        this.calendars=calendars;this.onboarding=onboarding;
        read=new TransactionTemplate(manager);read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);read.setTimeout(10);
    }
    public record ShopStatus(String lifecycle,String statusReason,boolean canAcceptNewOrder,Integer businessStatus,com.dining.saas.module.store.service.ShopTradingEvaluator.Trading trading){}
    /** Bounded public-read projection. Do not call while holding write admission/business locks. */
    public <T> T readShop(long tenant,long shop,java.util.function.Function<ShopStatus,T> projection){
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Shop projection must not inherit business locks");
        return read.execute(tx->{
            var guards=jdbc.query("SELECT version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=? FOR SHARE",
                    (rs,n)->new Guard(rs.getLong(1),rs.getObject(2,Long.class)),tenant);
            var statuses=jdbc.query("SELECT status FROM merchant WHERE id=? FOR SHARE",(rs,n)->rs.getObject(1,Integer.class),tenant);
            if(statuses.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"商户不存在或不可访问");
            var at=clock.instant();var state=shopSales.read(tenant,shop,!guards.isEmpty(),false);
            var tenantDecision=evaluator.evaluate(loadFacts(tenant,guards.isEmpty()?null:guards.get(0),statuses.get(0)==null?-1:statuses.get(0)),at.toEpochMilli()).action(shop,"ORDER_CREATE");
            var trading=com.dining.saas.module.store.service.ShopTradingEvaluator.project(shop,state,tenantDecision,calendars.read(tenant,shop),at);
            return projection.apply(new ShopStatus(state.lifecycle(),trading.statusReason(),trading.canAcceptNewOrder(),state.businessStatus(),trading));
        });
    }
    public EntitlementEvaluator.Evaluation read(long tenant){
        if(tenant<=0)throw new BizException(ResultCode.PARAM_ERROR,"商户标识格式不正确");
        return read.execute(tx->{
            // Lock exists only for this bounded local read; no external operations or row initialization.
            var guards=jdbc.query("SELECT version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=? FOR SHARE",
                    (rs,n)->new Guard(rs.getLong(1),rs.getObject(2,Long.class)),tenant);
            var statuses=jdbc.query("SELECT status FROM merchant WHERE id=?",(rs,n)->rs.getObject(1,Integer.class),tenant);
            if(statuses.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"商户不存在或不可访问");
            return evaluator.evaluate(loadFacts(tenant,guards.isEmpty()?null:guards.get(0),statuses.get(0)==null?-1:statuses.get(0)),clock.millis());
        });
    }
    /** Internal only: caller holds the tenant guard for the duration of this transaction. */
    EntitlementFacts loadFacts(long tenant,Guard guard,int merchantStatus){
            Contract c=null;PackageIdentity p=null;List<Grant> grants=List.of();
            if(guard!=null && guard.current()!=null){
                var contracts=jdbc.query("SELECT * FROM merchant_subscription_revision WHERE merchant_id=? AND id=?",(rs,n)->contract(rs),tenant,guard.current());
                if(!contracts.isEmpty()){
                    c=contracts.get(0);
                    var packages=jdbc.query("SELECT id,package_code,version,schema_version,status FROM saas_package_version WHERE id=?",
                        (rs,n)->new PackageIdentity(rs.getLong(1),rs.getString(2),rs.getInt(3),rs.getInt(4),rs.getString(5)),c.packageVersionId());
                    if(!packages.isEmpty())p=packages.get(0);
                    grants=jdbc.query("SELECT * FROM merchant_entitlement_grant WHERE merchant_id=? AND subscription_id=? ORDER BY id",(rs,n)->grant(rs),tenant,c.id());
                }
            }
            Set<Long> shops=new HashSet<>(jdbc.query("SELECT id FROM shop WHERE merchant_id=?",(rs,n)->rs.getLong(1),tenant));
            return new EntitlementFacts(tenant,merchantStatus,guard==null?null:guard.version(),c,p,grants,shops,shopQuota.read(tenant,guard!=null));
    }
    /** Called only when a new merchant root is created inside its existing transaction. */
    public void initializeForNewMerchant(long tenant){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Merchant initialization requires transaction");
        if(!onboarding.initializeNewMerchantGuard(tenant))jdbc.update("INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id) VALUES(?,0,NULL)",tenant);
    }
    private static Contract contract(ResultSet r)throws SQLException{return new Contract(r.getLong("id"),r.getLong("merchant_id"),r.getString("subscription_no"),r.getObject("package_version_id",Long.class),
        r.getInt("snapshot_schema_version"),r.getString("snapshot_json"),r.getString("snapshot_hash"),r.getString("billing_cycle"),r.getString("contract_kind"),time(r,"service_start"),time(r,"service_end"),time(r,"grace_end"),
        r.getObject("trial_days",Integer.class),r.getObject("grace_days",Integer.class),r.getString("time_source"),r.getString("status"),r.getString("configuration_status"),r.getLong("entitlement_version"),r.getString("source_reference"));}
    private static Grant grant(ResultSet r)throws SQLException{return new Grant(r.getLong("id"),r.getLong("merchant_id"),r.getLong("subscription_id"),r.getString("source_type"),r.getString("source_reference"),r.getString("capability_code"),
        r.getString("scope_mode"),r.getString("shop_ids_json"),r.getString("value_json"),time(r,"valid_from"),time(r,"valid_to"),r.getString("status"),r.getLong("version"));}
    private static Long time(ResultSet rs,String field)throws SQLException{LocalDateTime value=rs.getObject(field,LocalDateTime.class);return value==null?null:value.atZone(ZONE).toInstant().toEpochMilli();}
    record Guard(long version,Long current) {}
}
