package com.dining.saas.module.store.service;

import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.*;

/** Reads caller-owned guard facts. Invalid persisted rows never become a partial calendar. */
@Component @RequiredArgsConstructor
public class ShopCalendarStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public record State(Long id, String version, String status, String hash, ShopCalendarRules.Calendar calendar,
                        List<ShopCalendarRules.Issue> issues) {
        public ShopCalendarRules.Evaluation evaluate(Instant at) {
            return "ACTIVE".equals(status) ? ShopCalendarRules.evaluate(calendar, at) : ShopCalendarRules.empty(status, at);
        }
    }
    private record Header(long id, int schema, String zone, Long version, String hash) {}
    private record Row(long tenant, long shop, long calendar, String kind, String key, String mode, String slots) {}
    public State read(long tenant, long shop) {
        var headers=jdbc.query("SELECT id,schema_version,zone,version,calendar_hash FROM shop_calendar WHERE merchant_id=? AND shop_id=?",
                (r,n)->new Header(r.getLong(1),r.getInt(2),r.getString(3),r.getObject(4,Long.class),r.getString(5)),tenant,shop);
        if(headers.isEmpty()) {
            int extra=jdbc.queryForObject("SELECT COUNT(*) FROM shop_calendar_rule WHERE merchant_id=? AND shop_id=?",Integer.class,tenant,shop);
            return extra==0 ? new State(null,"0","UNCONFIGURED",null,null,List.of()) : invalid(null,"0","ORPHAN_RULE");
        }
        if(headers.size()!=1)return invalid(null,"0","DUPLICATE_CALENDAR");
        var h=headers.get(0);String version=h.version()!=null && h.version()>0 ? h.version().toString() : "0";
        if(h.id()<=0 || h.schema()!=1 || !"Asia/Shanghai".equals(h.zone()) || h.version()==null || h.version()<1 || h.hash()==null || !h.hash().matches("[0-9a-f]{64}"))return invalid(h.id(),version,"HEADER");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM shop s JOIN merchant m ON m.id=s.merchant_id WHERE s.merchant_id=? AND s.id=?",Integer.class,tenant,shop)!=1)return invalid(h.id(),version,"SHOP_PARENT");
        // Inspect extra children of the same header as well as wrongly attached children of this shop.
        var rows=jdbc.query("SELECT merchant_id,shop_id,calendar_id,kind,rule_key,mode,slots_json FROM shop_calendar_rule WHERE (merchant_id=? AND shop_id=?) OR calendar_id=? ORDER BY id LIMIT 375",
                (r,n)->new Row(r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7)),tenant,shop,h.id());
        if(rows.size()<7 || rows.size()>373)return invalid(h.id(),version,"RULE_COUNT");
        ObjectNode n=json.createObjectNode().put("zone",h.zone());var weekly=n.putArray("weekly");var exceptions=n.putArray("exceptions");
        try {
            for(var r:rows) {
                if(r.tenant()!=tenant || r.shop()!=shop || r.calendar()!=h.id())return invalid(h.id(),version,"RULE_PARENT");
                ObjectNode rule;
                if("WEEKLY".equals(r.kind()) && r.key()!=null && r.key().matches("[1-7]"))rule=weekly.addObject().put("dayOfWeek",Integer.parseInt(r.key()));
                else if("DATE".equals(r.kind()))rule=exceptions.addObject().put("date",r.key());
                else return invalid(h.id(),version,"RULE_KEY");
                rule.put("mode",r.mode());rule.set("slots",ShopResourceInput.strict(r.slots()));
            }
            var validation=ShopCalendarRules.validate(n);
            if(!validation.valid())return new State(h.id(),version,"INVALID",null,null,validation.issues());
            if(!validation.calendar().hash().equals(h.hash()))return invalid(h.id(),version,"CALENDAR_HASH");
            return new State(h.id(),version,"ACTIVE",h.hash(),validation.calendar(),List.of());
        } catch(RuntimeException e) { return invalid(h.id(),version,"RULE_JSON"); }
    }
    private static State invalid(Long id,String version,String code) { return new State(id,version,"INVALID",null,null,List.of(new ShopCalendarRules.Issue(code,"$"))); }
}
