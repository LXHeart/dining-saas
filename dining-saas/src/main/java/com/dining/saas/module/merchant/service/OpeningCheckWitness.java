package com.dining.saas.module.merchant.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Package-private safe configuration witness. No secrets, operating stock, or table occupancy. */
final class OpeningCheckWitness {
    private final JdbcTemplate jdbc;
    OpeningCheckWitness(JdbcTemplate jdbc){this.jdbc=jdbc;}
    Map<String,List<Map<String,Object>>> capture(long tenant,long shop){
        var out=new TreeMap<String,List<Map<String,Object>>>();
        out.put("owner",rows("SELECT u.id,u.merchant_id,u.status,u.scope_mode FROM admin_user u JOIN shop_opening_profile p ON p.opening_owner_id=u.id AND p.merchant_id=u.merchant_id WHERE p.merchant_id=? AND p.shop_id=? ORDER BY u.id",tenant,shop));
        out.put("owner-scope",rows("SELECT l.id,l.merchant_id,l.user_id,l.shop_id,l.created_at,l.updated_at FROM admin_user_shop l JOIN shop_opening_profile p ON p.opening_owner_id=l.user_id AND p.merchant_id=l.merchant_id WHERE p.merchant_id=? AND p.shop_id=? ORDER BY l.id",tenant,shop));
        out.put("owner-parents",rows("SELECT s.id,s.merchant_id FROM shop s WHERE s.id IN (SELECT l.shop_id FROM admin_user_shop l JOIN shop_opening_profile p ON p.opening_owner_id=l.user_id AND p.merchant_id=l.merchant_id WHERE p.merchant_id=? AND p.shop_id=?) ORDER BY s.id",tenant,shop));
        out.put("shop",rows("SELECT id,merchant_id,status,business_status,(CHAR_LENGTH(TRIM(name))>0) AS has_name,(CHAR_LENGTH(TRIM(address))>0) AS has_address,(contact_phone_enc IS NOT NULL AND OCTET_LENGTH(contact_phone_enc)>0) AS has_phone FROM shop WHERE merchant_id=? AND id=?",tenant,shop));
        out.put("shop-quota",rows("SELECT id,merchant_id,opened_at,opened_source,opened_reference,archived_at,archive_reason,archived_by,archived_reference,resource_version,created_at FROM shop WHERE merchant_id=? ORDER BY id",tenant));
        out.put("evidence",rows("SELECT e.id,e.merchant_id,e.shop_id,e.schema_version,e.source_type,e.evidence_class,e.opened_at,e.time_source,e.manifest_reference,e.manifest_sha256,e.legacy_row_hash,e.evidence_json,e.evidence_hash,e.verified_by,e.verification_reference,e.verified_at,e.created_at,e.status FROM shop_opening_evidence e JOIN shop s ON s.merchant_id=e.merchant_id AND s.id=e.shop_id AND BINARY s.opened_reference=BINARY CONCAT('shop_opening_evidence:',e.id) WHERE e.merchant_id=? ORDER BY e.id",tenant));
        out.put("resource-receipts",rows("SELECT DISTINCT r.id,r.merchant_id,r.actor_id,r.actor_type,r.operation,r.request_id,r.contract_version,r.payload_hash,r.resource_id,r.status,r.result_json,r.result_hash,r.created_at,r.completed_at FROM resource_request r JOIN shop s ON s.merchant_id=r.merchant_id AND s.id=r.resource_id AND (BINARY s.opened_reference=BINARY CONCAT('resource_request:',r.id) OR BINARY s.archived_reference=BINARY CONCAT('resource_request:',r.id)) WHERE r.merchant_id=? ORDER BY r.id",tenant));
        out.put("guard",rows("SELECT merchant_id,version,current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?",tenant));
        out.put("subscription",rows("SELECT id,merchant_id,subscription_no,package_version_id,snapshot_schema_version,snapshot_json,snapshot_hash,billing_cycle,contract_kind,service_start,service_end,grace_end,trial_days,grace_days,time_source,status,configuration_status,entitlement_version,source_reference FROM merchant_subscription_revision WHERE merchant_id=? AND id IN (SELECT current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?) ORDER BY id",tenant,tenant));
        out.put("package",rows("SELECT id,package_code,version,schema_version,status FROM saas_package_version WHERE id IN (SELECT r.package_version_id FROM merchant_subscription_revision r JOIN merchant_entitlement_guard g ON g.current_subscription_id=r.id AND g.merchant_id=r.merchant_id WHERE g.merchant_id=?) ORDER BY id",tenant));
        out.put("grants",rows("SELECT id,merchant_id,subscription_id,source_type,source_reference,capability_code,scope_mode,shop_ids_json,value_json,valid_from,valid_to,status,version FROM merchant_entitlement_grant WHERE merchant_id=? AND subscription_id IN (SELECT current_subscription_id FROM merchant_entitlement_guard WHERE merchant_id=?) ORDER BY id",tenant,tenant));
        out.put("calendar",rows("SELECT id,merchant_id,shop_id,schema_version,zone,version,calendar_hash FROM shop_calendar WHERE merchant_id=? AND shop_id=? ORDER BY id",tenant,shop));
        out.put("calendar-rules",rows("SELECT id,merchant_id,shop_id,calendar_id,kind,rule_key,mode,slots_json FROM shop_calendar_rule WHERE (merchant_id=? AND shop_id=?) OR calendar_id IN (SELECT id FROM shop_calendar WHERE merchant_id=? AND shop_id=?) ORDER BY id",tenant,shop,tenant,shop));
        out.put("dishes",rows("SELECT id,merchant_id,shop_id,name,type,price,vip_price,status,sold_out,category_id FROM dish WHERE merchant_id=? AND shop_id=? ORDER BY id",tenant,shop));
        out.put("categories",rows("SELECT id,merchant_id,shop_id FROM dish_category WHERE id IN (SELECT category_id FROM dish WHERE merchant_id=? AND shop_id=?) ORDER BY id",tenant,shop));
        out.put("skus",rows("SELECT k.id,k.merchant_id,k.dish_id,k.spec_signature,k.price_delta,k.status FROM sku k JOIN dish d ON d.id=k.dish_id AND d.merchant_id=k.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY k.id",tenant,shop));
        out.put("specs",rows("SELECT k.id,k.merchant_id,k.dish_id,k.spec_group,k.spec_value,k.price_delta,k.status FROM dish_spec k JOIN dish d ON d.id=k.dish_id AND d.merchant_id=k.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY k.id",tenant,shop));
        out.put("combos",rows("SELECT k.id,k.merchant_id,k.combo_id,k.dish_id,k.qty,k.replaceable FROM combo_item k JOIN dish d ON d.id=k.combo_id AND d.merchant_id=k.merchant_id WHERE d.merchant_id=? AND d.shop_id=? ORDER BY k.id",tenant,shop));
        out.put("combo-children",rows("SELECT id,merchant_id,shop_id,type FROM dish WHERE id IN (SELECT k.dish_id FROM combo_item k JOIN dish d ON d.id=k.combo_id AND d.merchant_id=k.merchant_id WHERE d.merchant_id=? AND d.shop_id=?) ORDER BY id",tenant,shop));
        out.put("staff",rows("SELECT id,merchant_id,status,is_super,scope_mode FROM admin_user WHERE merchant_id=? ORDER BY id",tenant));
        out.put("staff-scope",rows("SELECT id,merchant_id,user_id,shop_id,created_at,updated_at FROM admin_user_shop WHERE merchant_id=? ORDER BY id",tenant));
        out.put("staff-parents",rows("SELECT id,merchant_id FROM shop WHERE id IN (SELECT shop_id FROM admin_user_shop WHERE merchant_id=?) ORDER BY id",tenant));
        out.put("staff-links",rows("SELECT id,merchant_id,user_id,role_id FROM admin_user_role WHERE merchant_id=? ORDER BY id",tenant));
        out.put("staff-roles",rows("SELECT id,merchant_id FROM admin_role WHERE id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=?) ORDER BY id",tenant));
        out.put("staff-grants",rows("SELECT id,merchant_id,role_id,perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=?) ORDER BY id",tenant,tenant));
        out.put("staff-permissions",rows("SELECT id,perm_code FROM admin_permission WHERE id IN (SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=?)) ORDER BY id",tenant,tenant));
        out.put("tables",rows("SELECT id,merchant_id,shop_id,table_no,area_id,CASE WHEN status IN (0,1,2) THEN 0 ELSE status END AS config_status,(qr_token IS NOT NULL AND CHAR_LENGTH(TRIM(qr_token))>0) AS has_entry FROM dining_table WHERE merchant_id=? AND shop_id=? ORDER BY id",tenant,shop));
        out.put("areas",rows("SELECT id,merchant_id,shop_id,status FROM table_area WHERE id IN (SELECT area_id FROM dining_table WHERE merchant_id=? AND shop_id=?) ORDER BY id",tenant,shop));
        out.put("payment",rows("SELECT id,merchant_id,channel,version,active_version,status,validation_source,verified_at,cert_expire_at,(CHAR_LENGTH(TRIM(appid))>0) AS has_appid,(CHAR_LENGTH(TRIM(mch_id))>0) AS has_mch_id,(CHAR_LENGTH(TRIM(cert_serial_no))>0) AS has_cert_serial,(api_v3_key_enc IS NOT NULL AND OCTET_LENGTH(api_v3_key_enc)>0) AS has_api_key,(private_key_enc IS NOT NULL AND OCTET_LENGTH(private_key_enc)>0) AS has_private_key FROM merchant_pay_config WHERE merchant_id=? AND channel='wechat' ORDER BY id",tenant));
        return out;
    }
    private List<Map<String,Object>> rows(String sql,Object...args){
        var out=new ArrayList<Map<String,Object>>();for(var raw:jdbc.queryForList(sql,args)){
            var row=new TreeMap<String,Object>();raw.forEach((k,v)->row.put(k,v instanceof Number n?n.longValue():v instanceof java.sql.Timestamp t?t.toLocalDateTime():v));out.add(row);
        }return out;
    }
}
