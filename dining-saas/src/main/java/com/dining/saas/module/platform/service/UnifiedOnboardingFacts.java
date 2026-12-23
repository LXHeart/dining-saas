package com.dining.saas.module.platform.service;
import com.dining.saas.module.mini.service.PlatformMiniapp;
import com.dining.saas.module.pay.service.ServiceProviderSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;

/** Platform reads and the guarded opening writer share the same unified application facts. */
@Component @RequiredArgsConstructor
public class UnifiedOnboardingFacts {
    private final JdbcTemplate db;
    private final PlatformMiniapp app;
    private final ServiceProviderSettings provider;
    @Value("${dining.mini.published-version:}") private String publishedVersion;
    public boolean applicationReady(){return app.ready();}
    public String publishedVersion(){return applicationReady()&&publishedVersion!=null&&!publishedVersion.isBlank()?publishedVersion:null;}
    public List<Map<String,Object>> mini(){
        var fact=new LinkedHashMap<String,Object>();fact.put("id",0L);fact.put("auth_status",applicationReady()?1L:0L);fact.put("deployed_version",publishedVersion());return List.of(fact);
    }
    public List<Map<String,Object>> pay(long tenant,boolean lock){
        var rows=db.queryForList("SELECT o.active_route_id id,o.applyment_state,o.product_ready,r.sub_mchid,r.sp_mchid,r.appid FROM merchant_pay_onboarding o JOIN partner_pay_route r ON r.id=o.active_route_id AND r.merchant_id=o.merchant_id WHERE o.merchant_id=?"+(lock?" FOR SHARE":""),tenant);
        if(rows.size()!=1)return List.of();var row=rows.get(0);
        boolean ready=provider.ready()&&provider.authorized(Objects.toString(row.get("sub_mchid"),""))&&"APPLYMENT_STATE_FINISHED".equals(row.get("applyment_state"))
            &&(row.get("product_ready") instanceof Boolean b?b:((Number)row.get("product_ready")).intValue()==1)
            &&provider.getMchId().equals(row.get("sp_mchid"))&&provider.getAppid().equals(row.get("appid"));
        return List.of(Map.of("id",((Number)row.get("id")).longValue(),"status",ready?1L:0L));
    }
    public boolean paid(long tenant){var values=pay(tenant,false);return !values.isEmpty()&&Objects.equals(values.get(0).get("status"),1L);}
    public Set<String> approvedSubs(){return provider.ready()&&provider.getProductAuthorizations()!=null?provider.getProductAuthorizations().entrySet().stream().filter(e->e.getValue()!=null&&!e.getValue().isBlank()).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()):Set.of();}
    public String providerMch(){return provider.getMchId();}
    public String appid(){return provider.getAppid();}
}
