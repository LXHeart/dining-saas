package com.dining.saas;

import com.dining.saas.module.store.service.ShopCalendarRules;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

/** Explicit isolated test schedule. Never invoked by production, inferred from old hours or backfilled into orders. */
final class FixtureShopCalendar {
    static final ObjectMapper JSON=new ObjectMapper();
    static ObjectNode allDay(){var n=JSON.createObjectNode().put("zone","Asia/Shanghai");var w=n.putArray("weekly");for(int d=1;d<=7;d++)w.addObject().put("dayOfWeek",d).put("mode","ALL_DAY").putArray("slots");n.putArray("exceptions");return n;}
    static ObjectNode closed(){var n=allDay();for(var day:n.get("weekly"))((ObjectNode)day).put("mode","CLOSED");return n;}
    static ObjectNode slots(String start,String end,int offset){var n=allDay();for(var day:n.get("weekly")){((ObjectNode)day).put("mode","SLOTS");((com.fasterxml.jackson.databind.node.ArrayNode)day.get("slots")).addObject().put("start",start).put("end",end).put("endDayOffset",offset);}return n;}
    static void set(JdbcTemplate jdbc,PlatformTransactionManager manager,long tenant,long shop,ObjectNode value){
        var valid=ShopCalendarRules.validate(value);if(!valid.valid())throw new AssertionError(valid.issues());
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.execute(t->{
            jdbc.queryForObject("SELECT version FROM merchant_entitlement_guard WHERE merchant_id=? FOR UPDATE",Long.class,tenant);
            jdbc.update("DELETE FROM shop_calendar_rule WHERE merchant_id=? AND shop_id=?",tenant,shop);
            jdbc.update("DELETE FROM shop_calendar WHERE merchant_id=? AND shop_id=?",tenant,shop);
            long id=id();jdbc.update("INSERT INTO shop_calendar(id,merchant_id,shop_id,zone,version,calendar_hash,created_at,updated_at) VALUES(?,?,?,'Asia/Shanghai',1,?,NOW(3),NOW(3))",id,tenant,shop,valid.calendar().hash());
            var canonical=valid.calendar().json();
            for(String type:java.util.List.of("weekly","exceptions"))for(var rule:canonical.get(type)){
                String key=type.equals("weekly")?Integer.toString(rule.get("dayOfWeek").intValue()):rule.get("date").textValue();
                jdbc.update("INSERT INTO shop_calendar_rule(id,merchant_id,shop_id,calendar_id,kind,rule_key,mode,slots_json,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,NOW(3),NOW(3))",id(),tenant,shop,id,type.equals("weekly")?"WEEKLY":"DATE",key,rule.get("mode").textValue(),rule.get("slots").toString());
            }return null;
        });
    }
    static void cleanup(JdbcTemplate jdbc,Long tenant){
        if(tenant==null)return;
        for(String table:java.util.List.of("shop_calendar_request","shop_calendar_rule","shop_calendar"))
            jdbc.update("DELETE FROM "+table+" WHERE merchant_id=?",tenant);
    }
    private static long id(){return UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;}
}
