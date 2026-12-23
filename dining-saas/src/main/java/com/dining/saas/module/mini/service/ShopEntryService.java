package com.dining.saas.module.mini.service;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.security.SecureRandom;
import java.util.HexFormat;

/** Public lookup is limited to an exact, random capability; no client merchant/shop IDs are accepted. */
@Service @RequiredArgsConstructor
public class ShopEntryService {
    private final JdbcTemplate jdbc;
    private final ShopScopeResolver scopes;
    private final PlatformMiniapp platform;
    public record Entry(long merchantId, String shopId, String kind, String token) {}
    public record Material(String appid, String shopId, String entryToken, String path) {}
    public Entry resolve(String token) {
        if (token == null || !token.matches("(?:s_[0-9a-f]{30}|[a-z0-9]{16})")) throw invalid();
        boolean shop = token.startsWith("s_");
        String source = shop
            ? "SELECT e.merchant_id,e.shop_id,m.status merchant_status,s.status shop_status,0 table_status FROM shop_entry e JOIN shop s ON s.id=e.shop_id AND s.merchant_id=e.merchant_id JOIN merchant m ON m.id=e.merchant_id WHERE s.archived_at IS NULL AND e.entry_token=?"
            : "SELECT t.merchant_id,t.shop_id,m.status merchant_status,s.status shop_status,t.status table_status FROM dining_table t JOIN shop s ON s.id=t.shop_id AND s.merchant_id=t.merchant_id JOIN merchant m ON m.id=t.merchant_id WHERE s.archived_at IS NULL AND t.qr_token=?";
        var rows = jdbc.query(source, (rs,n) -> {
            if (!MerchantAccess.permitsOrdinaryIdentity(rs.getObject("merchant_status",Integer.class))
                    || !Integer.valueOf(1).equals(rs.getObject("shop_status",Integer.class))
                    || Integer.valueOf(3).equals(rs.getObject("table_status",Integer.class))) throw invalid();
            return new Entry(rs.getLong("merchant_id"),rs.getString("shop_id"),shop?"SHOP":"TABLE",token);
        }, token);
        if (rows.size()!=1) throw invalid();
        return rows.get(0);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Material issue(long shopId, boolean rotate) {
        scopes.requireWrite("home:config").require(shopId);
        long tenant=TenantContext.getTenantId();
        var app=platform.application(tenant);
        var shop=jdbc.queryForList("SELECT id FROM shop WHERE merchant_id=? AND id=? FOR UPDATE",tenant,shopId);
        if(shop.size()!=1)throw new BizException(ResultCode.FORBIDDEN);
        var existing=jdbc.queryForList("SELECT entry_token FROM shop_entry WHERE merchant_id=? AND shop_id=?",String.class,tenant,shopId);
        String token;
        if(existing.isEmpty() || rotate){
            byte[] bytes=new byte[15];new SecureRandom().nextBytes(bytes);token="s_"+HexFormat.of().formatHex(bytes);
            jdbc.update("INSERT INTO shop_entry(merchant_id,shop_id,entry_token) VALUES(?,?,?) ON DUPLICATE KEY UPDATE entry_token=VALUES(entry_token)",tenant,shopId,token);
        }else token=existing.get(0);
        return new Material(app.getAppid(),Long.toString(shopId),token,"pages/home/index?entryToken="+token);
    }
    private static BizException invalid(){return new BizException(ResultCode.FORBIDDEN,"店铺入口无效或已停用，请重新扫码");}
}
