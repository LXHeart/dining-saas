package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.*;
import com.dining.saas.module.entitlement.model.EntitlementFacts;
import com.dining.saas.module.merchant.service.OpeningWriterTx;
import com.dining.saas.module.store.service.ShopCalendarStore;
import com.dining.saas.module.store.service.ShopTradingEvaluator;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.time.Clock;
import java.util.*;

/** Transaction-scoped admission. Acquire before actor/business locks; never hold across a gateway call. */
@Component @RequiredArgsConstructor
public class EntitlementAdmission {
    private final JdbcTemplate jdbc;
    private final EntitlementReader reader;
    private final EntitlementEvaluator evaluator;
    private final Clock clock;
    private final OpeningWriterTx writer;
    private final MiniAdmissionIdentity miniIdentity;
    private final ShopSaleEligibility shopSales;
    private final ShopCalendarStore calendars;
    private final Object resourceKey=new Object();
    private record Requirement(Long shop,String action) {}

    public Permit begin(){return begin(false);}
    /** Authorization writers already need the merchant exclusive lock; never upgrade an S lock. */
    public Permit beginExclusive(){return begin(true);}
    private Permit begin(boolean exclusive){
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Entitlement admission requires an actual READ_COMMITTED transaction");
        long tenant=TenantContext.getTenantId();
        var actor=UserContext.get();
        if(actor!=null && !Objects.equals(actor.getMerchantId(),tenant))
            throw new BizException(ResultCode.FORBIDDEN,"当前身份与商户不一致");
        Permit bound=(Permit)TransactionSynchronizationManager.getResource(resourceKey);
        if(bound!=null){
            if(bound.facts.tenant()!=tenant || exclusive&&!bound.exclusive)
                throw new IllegalStateException("Cannot change admission tenant or upgrade merchant lock inside a transaction");
            return bound;
        }
        var guards=jdbc.query("SELECT version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",
                (rs,n)->new EntitlementReader.Guard(rs.getLong(1),rs.getObject(2,Long.class)),tenant);
        var merchants=jdbc.query("SELECT status FROM merchant WHERE id=? "+(exclusive?"FOR UPDATE":"FOR SHARE"),
                (rs,n)->rs.getObject(1,Integer.class),tenant);
        if(merchants.size()!=1)throw new BizException(ResultCode.FORBIDDEN,"商户不存在或不可访问");
        var facts=reader.loadFacts(tenant,guards.isEmpty()?null:guards.get(0),merchants.get(0)==null?-1:merchants.get(0));
        miniIdentity.verify();
        Permit permit=new Permit(facts,exclusive);
        TransactionSynchronizationManager.bindResource(resourceKey,permit);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            public void suspend(){TransactionSynchronizationManager.unbindResource(resourceKey);}
            public void resume(){TransactionSynchronizationManager.bindResource(resourceKey,permit);}
            public void beforeCommit(boolean readOnly){permit.recheck();}
            public void afterCompletion(int status){
                if(TransactionSynchronizationManager.getResource(resourceKey)==permit)
                    TransactionSynchronizationManager.unbindResource(resourceKey);
            }
        });
        return permit;
    }

    public final class Permit {
        // Keep ALL raw grants, including future sources. Re-evaluate at each check and before commit.
        private final EntitlementFacts facts;
        private final boolean exclusive;
        private EntitlementFacts sealedFacts;
        private boolean sealMisused;
        private Map<Requirement,SaleInputs> sealedSales=Map.of();
        private Map<Long,ShopSaleEligibility.State> sealedEnabling=Map.of();
        private record SaleInputs(ShopSaleEligibility.State shop,ShopCalendarStore.State calendar){}
        private final Set<Requirement> required=new LinkedHashSet<>();
        private final Set<Long> enabling=new LinkedHashSet<>();
        private Permit(EntitlementFacts facts,boolean exclusive){this.facts=facts;this.exclusive=exclusive;}
        private void requireCurrent(){
            if(TransactionSynchronizationManager.getResource(resourceKey)!=this
                    || !Objects.equals(TenantContext.peekTenantId(),facts.tenant()))
                throw new IllegalStateException("Admission permit is not bound to the current transaction");
        }
        private long nowMillis(){requireCurrent();return writer.active()?writer.checkedTime():clock.millis();}
        private java.time.Instant nowInstant(){requireCurrent();return writer.active()?java.time.Instant.ofEpochMilli(writer.checkedTime()):clock.instant();}
        public EntitlementEvaluator.Evaluation current(){requireCurrent();return evaluator.evaluate(sealedFacts==null?facts:sealedFacts,nowMillis());}
        private void mutable(){requireCurrent();if(sealedFacts!=null){sealMisused=true;throw new IllegalStateException("Admission permit is already sealed");}}
        public EntitlementEvaluator.Decision decision(Long shop,String action){
            mutable();var at=nowInstant();var tenant=evaluator.evaluate(facts,at.toEpochMilli()).action(shop,action);
            if(!ShopSaleEligibility.applies(shop,action))return tenant;
            var target=shopSales.read(facts.tenant(),shop,facts.version()!=null,false);
            return ShopTradingEvaluator.decision(target,tenant,calendars.read(facts.tenant(),shop).evaluate(at));
        }
        /** Immutable creation evidence; original orders are never backfilled or rewritten at payment. */
        public String tradingSnapshot(long shop){
            mutable();var at=nowInstant();var calendar=calendars.read(facts.tenant(),shop);var schedule=calendar.evaluate(at);
            ShopTradingEvaluator.decision(shopSales.read(facts.tenant(),shop,facts.version()!=null,false),evaluator.evaluate(facts,at.toEpochMilli()).action(shop,"ORDER_CREATE"),schedule).requireAllowed();
            required.add(new Requirement(shop,"ORDER_CREATE"));
            return new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("schemaVersion",1)
                    .put("calendarVersion",calendar.version()).put("calendarHash",calendar.hash()).put("evaluatedAt",at.toEpochMilli())
                    .put("scheduleDate",schedule.scheduleDate()).put("windowStart",schedule.windowStart()).put("windowEnd",schedule.windowEnd()).put("zone",schedule.zone()).toString();
        }
        public void require(Long shop,String action){
            decision(shop,action).requireAllowed();
            required.add(new Requirement(shop,action));
        }
        /** Maintenance may enable a paused shop; it still needs a valid service and trusted OPENED source. */
        public void requireShopEnable(long shop){
            mutable();current().action(shop,"TABLE_OPEN").requireAllowed();
            shopSales.read(facts.tenant(),shop,facts.version()!=null,true).decision().requireAllowed();
            enabling.add(shop);
        }
        public void recheck(){
            requireCurrent();if(sealedFacts!=null){recheckSealed();return;}miniIdentity.verify();
            for(var requirement:required)decision(requirement.shop(),requirement.action()).requireAllowed();
            for(var shop:enabling){
                current().action(shop,"TABLE_OPEN").requireAllowed();
                shopSales.read(facts.tenant(),shop,facts.version()!=null,true).decision().requireAllowed();
            }
        }
        /** Explicit opt-in only after all resource/database checks, before the first source lock. */
        public void sealForSourceTail(EntitlementFacts fresh){
            mutable();
            var actor=UserContext.get();
            if(!exclusive||actor==null||actor.getTokenType()!=com.dining.saas.security.TokenType.ADMIN||fresh.tenant()!=facts.tenant())throw new IllegalStateException("Only an authorized exclusive admin writer may seal admission");
            miniIdentity.verify();
            var sales=new LinkedHashMap<Requirement,SaleInputs>();
            for(var requirement:required)if(ShopSaleEligibility.applies(requirement.shop(),requirement.action()))
                sales.put(requirement,new SaleInputs(shopSales.read(fresh.tenant(),requirement.shop(),fresh.version()!=null,false),calendars.read(fresh.tenant(),requirement.shop())));
            var enablingFacts=new LinkedHashMap<Long,ShopSaleEligibility.State>();
            for(var shop:enabling)enablingFacts.put(shop,shopSales.read(fresh.tenant(),shop,fresh.version()!=null,true));
            sealedFacts=fresh;sealedSales=Map.copyOf(sales);sealedEnabling=Map.copyOf(enablingFacts);recheckSealed();
        }
        /** No IO: evaluate complete final raw facts at the actual commit time, including future grants. */
        private void recheckSealed(){
            if(sealMisused)throw new IllegalStateException("Admission permit was used after sealing");
            var at=nowInstant();var evaluation=evaluator.evaluate(sealedFacts,at.toEpochMilli());
            for(var requirement:required){
                var tenant=evaluation.action(requirement.shop(),requirement.action());var sale=sealedSales.get(requirement);
                if(sale==null)tenant.requireAllowed();else ShopTradingEvaluator.decision(sale.shop(),tenant,sale.calendar().evaluate(at)).requireAllowed();
            }
            for(var shop:enabling){evaluation.action(shop,"TABLE_OPEN").requireAllowed();sealedEnabling.get(shop).decision().requireAllowed();}
        }
        public void requireResource(String resource){
            require(null,"ORDER_CREATE");
            // No BE004 opened/archive usage yet; STAFF/DEVICE policies are explicitly unresolved.
            throw new BizException(3013,"资源计数配置待完善，当前不能新增或扩容");
        }
        public EntitlementFacts facts(){requireCurrent();return sealedFacts==null?facts:sealedFacts;}
        /** Earliest relevant temporal boundary, including a future source becoming effective. */
        public long validTo(String action){
            return validTo(null,action);
        }
        public long validTo(Long shop,String action){
            mutable();long now=nowMillis();var c=facts.contract();
            if(c==null || c.graceEnd()==null)throw new BizException(3013,"服务配置待完善");
            long next=c.graceEnd();
            String capability="STORED_RECHARGE".equals(action)?"stored_card":action;
            for(var grant:facts.grants())if("ACTIVE".equals(grant.status()) && capability.equals(grant.code())){
                if(grant.from()!=null && grant.from()>now)next=Math.min(next,grant.from());
                if(grant.to()!=null && grant.to()>now)next=Math.min(next,grant.to());
            }
            if(ShopSaleEligibility.applies(shop,action)){
                var schedule=calendars.read(facts.tenant(),shop).evaluate(java.time.Instant.ofEpochMilli(now));
                ShopTradingEvaluator.calendarDecision(schedule).requireAllowed();
                if(schedule.nextBoundaryAt()!=null)next=Math.min(next,schedule.nextBoundaryAt());
            }
            return next;
        }
    }
}
