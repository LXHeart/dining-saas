package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.store.service.ShopCalendarRules;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;

/** Read inside an already-authorized snapshot; feature-off never touches the additive tables. */
@Component
public class OpeningProfileStore {
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final OpeningSourceTx sources;
    public OpeningProfileStore(JdbcTemplate jdbc,OpeningSourceTx sources,@Value("${dining.opening.profile-enabled:false}") boolean enabled){this.jdbc=jdbc;this.sources=sources;this.enabled=enabled;}
    public boolean enabled(){return enabled;}
    record Row(long id,long version,Long owner,String mode,Long updatedAt) {}
    static final String DISPLAY="COALESCE(NULLIF(TRIM(u.real_name),''),CONCAT('员工 #',u.id))";
    static final String ELIGIBLE="u.merchant_id=? AND u.status=1 AND (u.scope_mode='ALL' OR (u.scope_mode='SET' AND EXISTS(SELECT 1 FROM admin_user_shop l WHERE l.merchant_id=u.merchant_id AND l.user_id=u.id AND l.shop_id=?)))";
    Row row(long tenant,long shop,boolean lock){
        var rows=jdbc.query("SELECT id,version,opening_owner_id,fulfillment_mode,updated_at FROM shop_opening_profile WHERE merchant_id=? AND shop_id=?"+(lock?" FOR UPDATE":""),(r,n)->new Row(r.getLong(1),r.getLong(2),r.getObject(3,Long.class),r.getString(4),epoch(r.getObject(5,LocalDateTime.class))),tenant,shop);
        if(rows.isEmpty())return null;Row row=rows.get(0);
        if(row.id<=0||row.version<1||row.version>=Long.MAX_VALUE||row.owner!=null&&row.owner<=0||row.mode!=null&&!Set.of("KDS","PRINT").contains(row.mode)||row.updatedAt==null)throw corrupt();return row;
    }
    public ShopOpeningService.Profile read(long tenant,long shop){
        if(!enabled)return empty();Row r=row(tenant,shop,false);if(r==null)return empty();
        var name=r.owner==null?List.<String>of():jdbc.query("SELECT "+DISPLAY+" FROM admin_user u WHERE "+ELIGIBLE+" AND u.id=?",(v,n)->v.getString(1),tenant,shop,r.owner);
        return new ShopOpeningService.Profile(Long.toString(r.version),r.owner==null?null:r.owner.toString(),name.isEmpty()?null:name.get(0),r.owner==null?"UNASSIGNED":name.isEmpty()?"INVALID":"ACTIVE",r.mode,r.updatedAt);
    }
    public List<ShopOpeningService.SourceVersion> sources(long tenant,long shop,List<String> domains){
        return sources.read(tenant,shop,domains,enabled);
    }

    static ShopOpeningService.Profile empty(){return new ShopOpeningService.Profile("0",null,null,"UNASSIGNED",null,null);}
    static Long epoch(LocalDateTime t){return t==null?null:t.atZone(ShopCalendarRules.ZONE).toInstant().toEpochMilli();}
    static LocalDateTime date(long time){return Instant.ofEpochMilli(time).atZone(ShopCalendarRules.ZONE).toLocalDateTime();}
    static BizException corrupt(){return new BizException(3013,"开业资料或原申请需要核对，请保留原记录");}
}
