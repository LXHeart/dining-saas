package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.Objects;

/** Immutable attempt inserted while the actual payment row is locked, before leaving for the gateway. */
@Component @RequiredArgsConstructor
public class PaymentAdmissionAudit {
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    public record Attempt(long id,long number) {}
    public Attempt record(EntitlementAdmission.Permit permit,PaymentOrder payment,Long shop,String action){
        permit.require(shop,action);var view=permit.current().view();var user=UserContext.get();
        if(user==null || (user.getTokenType()!=TokenType.MEMBER && user.getTokenType()!=TokenType.CUSTOMER)
                || !Objects.equals(payment.getMerchantId(),TenantContext.getTenantId()))throw new BizException(ResultCode.FORBIDDEN);
        var bound=jdbc.query("SELECT id FROM payment_order WHERE merchant_id=? AND id=? FOR UPDATE",(r,n)->r.getLong(1),payment.getMerchantId(),payment.getId());
        if(bound.size()!=1)throw new BizException(3013,"原支付意图待核对");
        Long previous=jdbc.queryForObject("SELECT MAX(attempt_no) FROM payment_admission_attempt WHERE merchant_id=? AND payment_order_id=?",Long.class,payment.getMerchantId(),payment.getId());
        long number=previous==null?1:Math.addExact(previous,1),id=ids.nextId();
        jdbc.update("INSERT INTO payment_admission_attempt(id,merchant_id,payment_order_id,attempt_no,action,principal_type,principal_id,member_id,entitlement_version,subscription_revision_id,snapshot_hash,evaluated_at,admission_valid_to,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,payment.getMerchantId(),payment.getId(),number,action,user.getTokenType().name(),user.getUserId(),UserContext.optionalMemberId(),
                permit.facts().version(),permit.facts().contract().id(),view.snapshotHash(),date(view.evaluatedAt()),date(permit.validTo(shop,action)),date(view.evaluatedAt()));
        return new Attempt(id,number);
    }
    private static LocalDateTime date(long millis){return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis),ZoneId.of("Asia/Shanghai"));}
}
