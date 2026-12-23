package com.dining.saas.module.merchant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.ShopOpeningService.*;

/** SELECT-only safe projections. Limits produce UNKNOWN, never a prefix-based PASS. */
@Component @RequiredArgsConstructor
class OpeningConfigurationReader {
    private final JdbcTemplate jdbc;
    private static final int LIMIT=20000;
    private static final long SAFE=9007199254740991L;
    private List<Map<String,Object>> rows(String sql,Object... args){return jdbc.queryForList(sql+" LIMIT "+(LIMIT+1),args);}
    private static Long num(Map<String,Object> r,String key){Object v=r.get(key);return v instanceof Number n?n.longValue():null;}
    private static String str(Map<String,Object> r,String key){Object v=r.get(key);return v==null?null:v.toString();}
    private static boolean eq(Map<String,Object> r,String key,long v){return Objects.equals(num(r,key),v);}
    private static boolean yes(Map<String,Object> r,String key){Object v=r.get(key);return Boolean.TRUE.equals(v)||v instanceof Number n&&n.longValue()==1;}
    private static boolean text(String s){return s!=null&&!s.isBlank();}
    private static boolean money(Long n){return n!=null && n>=0 && n<=SAFE;}
    private static boolean sum(Long a,Long b){if(a==null||b==null)return false;var total=BigInteger.valueOf(a).add(BigInteger.valueOf(b));return total.signum()>=0 && total.compareTo(BigInteger.valueOf(SAFE))<=0;}
    private static Map<Long,List<Map<String,Object>>> group(List<Map<String,Object>> rows,String key){var out=new HashMap<Long,List<Map<String,Object>>>();for(var r:rows)out.computeIfAbsent(num(r,key),k->new ArrayList<>()).add(r);return out;}
    Result menu(long tenant,long shop){
        var dishes=rows("SELECT d.id,d.name,d.type,d.price,d.vip_price,d.status,d.sold_out,d.category_id,c.id AS category_exists,c.shop_id AS category_shop FROM dish d LEFT JOIN dish_category c ON c.id=d.category_id AND c.merchant_id=d.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY d.id",tenant,shop);
        var skus=rows("SELECT k.dish_id,k.spec_signature,k.price_delta,k.status FROM sku k JOIN dish d ON d.id=k.dish_id AND d.merchant_id=k.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY k.id",tenant,shop);
        var specs=rows("SELECT s.dish_id,s.spec_group,s.spec_value,s.price_delta,s.status FROM dish_spec s JOIN dish d ON d.id=s.dish_id AND d.merchant_id=s.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY s.id",tenant,shop);
        var combos=rows("SELECT i.combo_id,i.dish_id,i.qty,i.replaceable,c.id AS child_exists,c.shop_id AS child_shop,c.type AS child_type FROM combo_item i JOIN dish d ON d.id=i.combo_id AND d.merchant_id=i.merchant_id LEFT JOIN dish c ON c.id=i.dish_id AND c.merchant_id=i.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY i.id",tenant,shop);
        if(List.of(dishes,skus,specs,combos).stream().anyMatch(r->r.size()>LIMIT))return result("UNKNOWN","WRITER_UNCOVERED","CONFIGURATION_READ_LIMIT",fact("eligibleSkuCount",0),fact("invalidConfigurationCount",0),fact("availabilityScope","CONFIG_ONLY"));
        var bySku=group(skus,"dish_id");var bySpec=group(specs,"dish_id");var byCombo=group(combos,"combo_id");
        int eligible=0,invalid=0,candidates=0;var reasons=new LinkedHashSet<String>();
        for(var d:dishes){
            if(!Set.of(0L,1L).contains(num(d,"status"))||!Set.of(0L,1L).contains(num(d,"sold_out"))){invalid++;continue;}
            if(!eq(d,"status",1)||!eq(d,"sold_out",0))continue;candidates++;
            long id=num(d,"id");boolean bad=!text(str(d,"name"))||!Set.of(1L,2L).contains(num(d,"type"))||!money(num(d,"price"))||num(d,"vip_price")!=null&&!money(num(d,"vip_price"));
            if(num(d,"category_id")!=null && (num(d,"category_exists")==null||!eq(d,"category_shop",shop)))bad=true;
            var variants=bySku.getOrDefault(id,List.of());var options=bySpec.getOrDefault(id,List.of());boolean unknown=false;
            if(variants.isEmpty()){unknown=true;reasons.add("SKU_SOURCE_UNVERIFIED");}
            boolean hasSpec=false;
            for(var spec:options){
                if(!Set.of(0L,1L).contains(num(spec,"status"))){bad=true;continue;}
                if(eq(spec,"status",1)){
                    hasSpec=true;
                    if(!text(str(spec,"spec_group"))||!text(str(spec,"spec_value"))||num(spec,"price_delta")==null)bad=true;
                    else for(var sku:variants)if(eq(sku,"status",1)&&num(d,"price")!=null&&num(sku,"price_delta")!=null){
                        var total=BigInteger.valueOf(num(d,"price")).add(BigInteger.valueOf(num(sku,"price_delta"))).add(BigInteger.valueOf(num(spec,"price_delta")));
                        if(total.signum()<0||total.compareTo(BigInteger.valueOf(SAFE))>0)bad=true;
                    }
                }
            }
            // Existing order inputs accept multiple distinct specIds. Positive/negative
            // subset bounds catch definite unsafe combinations without guessing signature syntax.
            var positive=BigInteger.ZERO;var negative=BigInteger.ZERO;
            for(var spec:options)if(eq(spec,"status",1)&&num(spec,"price_delta")!=null){
                var delta=BigInteger.valueOf(num(spec,"price_delta"));
                if(delta.signum()>0)positive=positive.add(delta);else negative=negative.add(delta);
            }
            var deltas=new ArrayList<Long>();deltas.add(0L); // skuId=null is supported by current order input.
            for(var sku:variants)if(eq(sku,"status",1)&&num(sku,"price_delta")!=null)deltas.add(num(sku,"price_delta"));
            if(num(d,"price")!=null)for(long delta:deltas){
                var base=BigInteger.valueOf(num(d,"price")).add(BigInteger.valueOf(delta));
                if(base.add(positive).compareTo(BigInteger.valueOf(SAFE))>0||base.add(negative).signum()<0)bad=true;
            }
            if(hasSpec){unknown=true;reasons.add("SPEC_SKU_MAPPING_UNVERIFIED");}
            int valid=0,enabled=0;var signatures=new HashSet<String>();
            for(var sku:variants){
                if(!Set.of(0L,1L).contains(num(sku,"status"))){bad=true;continue;}
                if(!eq(sku,"status",1))continue;enabled++;
                String signature=str(sku,"spec_signature");
                if(signature==null||!signatures.add(signature)||!sum(num(d,"price"),num(sku,"price_delta"))){bad=true;continue;}
                if(!signature.isEmpty()){unknown=true;reasons.add("SPEC_SKU_MAPPING_UNVERIFIED");}
                else if(hasSpec){unknown=true;}
                else valid++;
            }
            if(!variants.isEmpty()&&enabled==0){bad=true;reasons.add("MENU_NO_ENABLED_SKU");}
            if(eq(d,"type",2)){
                var children=byCombo.getOrDefault(id,List.of());if(num(d,"vip_price")!=null||children.isEmpty())bad=true;
                for(var child:children)if(num(child,"child_exists")==null||!eq(child,"child_shop",shop)||!eq(child,"child_type",1)||num(child,"qty")==null||num(child,"qty")<=0||!Set.of(0L,1L).contains(num(child,"replaceable")))bad=true;
            } else if(!byCombo.getOrDefault(id,List.of()).isEmpty())bad=true;
            if(bad)invalid++;else if(!unknown)eligible+=valid;
        }
        if(invalid>0)reasons.add("MENU_INVALID_CONFIGURATION");if(candidates==0)reasons.add("MENU_EMPTY");
        String result=invalid>0||candidates==0?"FAIL":!reasons.isEmpty()?"UNKNOWN":eligible>0?"PASS":"FAIL";
        return new Result(result,invalid>0?"INVALID_CONFIGURATION":candidates==0?"MISSING_CONFIGURATION":"UNKNOWN".equals(result)?"WRITER_UNCOVERED":"AVAILABLE",List.copyOf(reasons),List.of(fact("eligibleSkuCount",eligible),fact("invalidConfigurationCount",invalid),fact("availabilityScope","CONFIG_ONLY")),null);
    }
    Result staff(long tenant,long shop){
        String scope="u.merchant_id=? AND u.status=1 AND (BINARY u.scope_mode='ALL' OR (BINARY u.scope_mode='SET' AND EXISTS (SELECT 1 FROM admin_user_shop us JOIN shop s ON s.id=us.shop_id AND s.merchant_id=us.merchant_id WHERE us.merchant_id=u.merchant_id AND us.user_id=u.id AND s.id=?)))";
        var users=rows("SELECT u.id,u.is_super FROM admin_user u WHERE "+scope+" ORDER BY u.id",tenant,shop);
        var roles=rows("SELECT u.id AS user_id,ur.id AS link_id,r.id AS role_id,rp.id AS grant_id,p.perm_code FROM admin_user u LEFT JOIN admin_user_role ur ON ur.user_id=u.id AND ur.merchant_id=u.merchant_id LEFT JOIN admin_role r ON r.id=ur.role_id AND r.merchant_id=ur.merchant_id LEFT JOIN admin_role_permission rp ON rp.role_id=r.id AND rp.merchant_id=r.merchant_id LEFT JOIN admin_permission p ON p.id=rp.perm_id WHERE "+scope+" ORDER BY u.id,ur.id,rp.id",tenant,shop);
        if(users.size()>LIMIT||roles.size()>LIMIT)return result("UNKNOWN","WRITER_UNCOVERED","CONFIGURATION_READ_LIMIT",fact("activeScopedCount",0));
        var byUser=group(roles,"user_id");int count=0;boolean unknown=false;
        for(var user:users){
            if(eq(user,"is_super",1)){count++;continue;}
            if(!eq(user,"is_super",0)){unknown=true;continue;}
            boolean valid=false,bad=false;
            for(var role:byUser.getOrDefault(num(user,"id"),List.of())){
                if(num(role,"link_id")!=null&&num(role,"role_id")==null||num(role,"grant_id")!=null&&!text(str(role,"perm_code")))bad=true;
                if(num(role,"role_id")!=null&&text(str(role,"perm_code")))valid=true;
            }
            if(bad)unknown=true;else if(valid)count++;
        }
        return result(count>0?"PASS":unknown?"UNKNOWN":"FAIL",count>0?"AVAILABLE":unknown?"INVALID_CONFIGURATION":"MISSING_CONFIGURATION",count>0?null:unknown?"STAFF_AUTHORIZATION_UNVERIFIED":users.isEmpty()?"STAFF_MISSING":"STAFF_ROLE_UNCONFIGURED",fact("activeScopedCount",count));
    }
    Result tables(long tenant,long shop){
        var tables=rows("SELECT t.id,t.status,t.table_no,t.area_id,a.id AS area_exists,a.shop_id AS area_shop,a.status AS area_status,(t.qr_token IS NOT NULL AND CHAR_LENGTH(TRIM(t.qr_token))>0) AS has_entry FROM dining_table t LEFT JOIN table_area a ON a.id=t.area_id AND a.merchant_id=t.merchant_id WHERE t.merchant_id=? AND t.shop_id=? ORDER BY t.id",tenant,shop);
        if(tables.size()>LIMIT)return result("UNKNOWN","WRITER_UNCOVERED","CONFIGURATION_READ_LIMIT",fact("enabledCount",0),fact("invalidCount",0),fact("scanVerified",false));
        var counts=new HashMap<String,Integer>();for(var t:tables)counts.merge(str(t,"table_no"),1,Integer::sum);
        int enabled=0,invalid=0;for(var t:tables){if(eq(t,"status",3))continue;enabled++;
            if(!Set.of(0L,1L,2L).contains(num(t,"status"))||!text(str(t,"table_no"))||counts.get(str(t,"table_no"))>1||!yes(t,"has_entry")||num(t,"area_id")!=null&&(num(t,"area_exists")==null||!eq(t,"area_shop",shop)||!eq(t,"area_status",1)))invalid++;
        }
        return result(enabled>0&&invalid==0?"PASS":"FAIL",invalid>0?"INVALID_CONFIGURATION":enabled==0?"MISSING_CONFIGURATION":"AVAILABLE",invalid>0?"TABLE_INVALID_CONFIGURATION":enabled==0?"TABLE_MISSING":null,fact("enabledCount",enabled),fact("invalidCount",invalid),fact("scanVerified",false));
    }
    Result payment(long tenant,long at){
        var configs=rows("SELECT version,active_version,status,validation_source,verified_at,cert_expire_at,(CHAR_LENGTH(TRIM(appid))>0) AS has_appid,(CHAR_LENGTH(TRIM(mch_id))>0) AS has_mch_id,(CHAR_LENGTH(TRIM(cert_serial_no))>0) AS has_cert_serial,(api_v3_key_enc IS NOT NULL AND OCTET_LENGTH(api_v3_key_enc)>0) AS has_api_key,(private_key_enc IS NOT NULL AND OCTET_LENGTH(private_key_enc)>0) AS has_private_key FROM merchant_pay_config WHERE merchant_id=? AND channel='wechat'",tenant);
        if(configs.isEmpty())return result("UNKNOWN","MISSING_CONFIGURATION","PAYMENT_UNCONFIGURED",fact("configured",false),fact("validationSource",null),fact("activeVersion","0"),fact("localStatus","UNCONFIGURED"));
        var p=configs.get(0);Long version=num(p,"version"),active=num(p,"active_version"),status=num(p,"status");String source=str(p,"validation_source");
        boolean recognized=Set.of("STUB","WECHAT_CERTIFICATE","LEGACY_UNVERIFIED").contains(source==null?"":source);
        boolean invalid=configs.size()!=1||version==null||active==null||version<0||active<0||active>version||status==null||!Set.of(0L,1L,2L).contains(status);
        boolean complete=List.of("has_appid","has_mch_id","has_cert_serial","has_api_key","has_private_key").stream().allMatch(k->yes(p,k));
        Long expires=time(p.get("cert_expire_at")),verified=time(p.get("verified_at"));String state,reason;
        if(invalid){state="FAIL";reason="PAYMENT_METADATA_INVALID";}
        else if(status==2){state="FAIL";reason="PAYMENT_CONFIGURATION_ERROR";}
        else if(active==0||status==0){state="UNKNOWN";reason="PAYMENT_NOT_ACTIVE";}
        else if(!complete){state="FAIL";reason="PAYMENT_FIELDS_MISSING";}
        else if(!recognized||"LEGACY_UNVERIFIED".equals(source)||expires==null||expires<=at||verified==null||verified>at){state="UNKNOWN";reason="PAYMENT_VERIFICATION_REQUIRED";}
        else {state="PASS";reason=null;}
        return new Result(state,"PASS".equals(state)?"AVAILABLE":"FAIL".equals(state)?"INVALID_CONFIGURATION":"MISSING_CONFIGURATION",reason==null?List.of():List.of(reason),List.of(fact("configured",true),fact("validationSource",recognized?source:null),fact("activeVersion",active!=null&&active>=0?active.toString():null),fact("localStatus",invalid?"INVALID":status==1?"ACTIVE":status==2?"ERROR":"INACTIVE")),expires!=null&&expires>at?expires:null);
    }
    private static Long time(Object value){if(value instanceof java.sql.Timestamp t)return t.toLocalDateTime().atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();if(value instanceof LocalDateTime t)return t.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();return null;}
}
