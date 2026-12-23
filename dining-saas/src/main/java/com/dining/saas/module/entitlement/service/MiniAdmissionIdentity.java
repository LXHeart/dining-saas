package com.dining.saas.module.entitlement.service;

import com.dining.saas.security.MerchantAccess;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.Objects;

/** Caller holds merchant S/X. Identity mutation uses merchant X, without adding financial lock edges. */
@Component @RequiredArgsConstructor
class MiniAdmissionIdentity {
    private final JdbcTemplate jdbc;
    private final com.dining.saas.module.mini.service.PlatformMiniapp platform;
    private record Member(int status,Integer version) {}
    private record Customer(String appid,int status,Integer version,Long member) {}
    void verify(){
        CurrentUser u=UserContext.get();
        if(u==null || (u.getTokenType()!=TokenType.MEMBER && u.getTokenType()!=TokenType.CUSTOMER))return;
        long tenant=TenantContext.getTenantId();
        if(u.getUserId()==null || !Objects.equals(u.getMerchantId(),tenant))throw invalid();
        // HTTP authentication may have preceded a wait for the guard. Aftercare still needs safety identity.
        // Commercial labels do not replace live safety checks after lock acquisition.
        var safety=jdbc.query("SELECT status FROM merchant WHERE id=?",(r,n)->r.getObject(1,Integer.class),tenant);
        if(safety.size()!=1 || !MerchantAccess.permitsOrdinaryIdentity(safety.get(0)))throw invalid();
        if(u.getTokenType()==TokenType.MEMBER){
            var m=member(tenant,u.getUserId());if(m.status()!=1 || !Objects.equals(m.version(),u.getTokenVersion()))throw invalid();
            return;
        }
        var rows=jdbc.query("SELECT appid,status,token_version,member_id FROM customer_identity WHERE merchant_id=? AND id=?",
                (r,n)->new Customer(r.getString(1),r.getInt(2),r.getObject(3,Integer.class),r.getObject(4,Long.class)),tenant,u.getUserId());
        if(rows.size()!=1)throw invalid();var c=rows.get(0);
        if(c.status()!=1 || u.getAppid()==null || !u.getAppid().equals(c.appid()) || !Objects.equals(c.version(),u.getTokenVersion())
                || !Objects.equals(c.member(),u.getMemberId()))throw invalid();
        if(c.member()!=null && member(tenant,c.member()).status()!=1)throw invalid();
        // Recheck the same platform application authority used at login, after acquiring the guard.
        // A tenant-specific legacy application row is no longer the source of application identity.
        platform.require(u.getAppid(),tenant);
    }
    private Member member(long tenant,long id){
        var rows=jdbc.query("SELECT status,token_version FROM member WHERE merchant_id=? AND id=?",(r,n)->new Member(r.getInt(1),r.getObject(2,Integer.class)),tenant,id);
        if(rows.size()!=1)throw invalid();return rows.get(0);
    }
    private BizException invalid(){return new BizException(ResultCode.UNAUTHORIZED,"身份已变化或失效，请重新进入小程序核对原请求");}
}
