package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.platform.service.OnboardingAdvanceCommand;
import com.dining.saas.module.platform.service.PlatformOnboardingService.AdvanceResult;
import com.dining.saas.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Only the existing onboarding owner writes this successful command receipt. No outer transaction/aspect. */
final class OpeningAdvanceReceipts {
    private static final String BIZ = "platform:onboarding:advance";
    private final JdbcTemplate jdbc;
    private final IdGenerator ids;
    private final ObjectMapper json;
    OpeningAdvanceReceipts(JdbcTemplate jdbc, IdGenerator ids, ObjectMapper json) { this.jdbc=jdbc; this.ids=ids; this.json=json; }

    AdvanceResult find(long merchantId, String requestId, OnboardingAdvanceCommand expected) {
        OnboardingAdvanceCommand.requireRequestId(requestId);
        var rows=jdbc.query("SELECT request_hash,result_json FROM idempotent_commit WHERE merchant_id=0 AND biz_type=? AND idempotent_key=?",
                (r,n)->new String[]{r.getString(1),r.getString(2)},BIZ,key(merchantId,requestId));
        if(rows.isEmpty()) return null;
        if(expected!=null&&!hash(merchantId,expected).equals(rows.get(0)[0]))throw new BizException(1000,"同一开通请求号的动作参数不一致");
        try { return json.readValue(rows.get(0)[1],AdvanceResult.class); }
        catch(Exception e) { throw new BizException(3000,"原开通回执不可读取，请核对原请求"); }
    }
    void save(long merchantId, OnboardingAdvanceCommand command, AdvanceResult result) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()||!"SUCCEEDED".equals(result.outcome()))throw new IllegalStateException("Successful opening receipt requires its owner transaction");
        String encoded;
        try { encoded=json.writeValueAsString(result); }
        catch(Exception e) { throw new IllegalStateException("Cannot encode opening receipt",e); }
        if(jdbc.update("INSERT INTO idempotent_commit(id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES(?,?,0,?,?,?,NULL)",
                ids.nextId(),key(merchantId,command.requestId()),BIZ,encoded,hash(merchantId,command))!=1)
            throw new BizException(3000,"开通回执保存失败");
    }
    private String key(long merchantId,String requestId) {return "po:advance:"+digest(List.of(UserContext.get().getUserId(),merchantId,requestId));}
    private String hash(long merchantId,OnboardingAdvanceCommand c) {return digest(List.of(1,UserContext.get().getUserId(),merchantId,c.requestId(),c.expectedStep(),c.action().name()));}
    private String digest(Object material) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(material).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e) {throw new IllegalStateException("Cannot hash opening command",e);}
    }
}
