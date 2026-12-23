package com.dining.saas.module.stored.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.stored.entity.StoredRefundOrder;
import com.dining.saas.module.stored.mapper.StoredRefundOrderMapper;
import com.dining.saas.security.MemberAssetAccess;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.util.*;

/** Current, read-only projection for staff; no gateway, initialization or mutation. */
@Service @RequiredArgsConstructor
public class AdminStoredRefundResults {
    private final MemberAssetAccess access;
    private final StoredRefundOrderMapper refunds;
    private final com.dining.saas.module.stored.mapper.StoredRefundSegmentMapper segments;
    public StoredValueService.RefundResult byNo(String no) {
        access.refundScopeRead();
        StoredRefundOrder row=no==null?null:refunds.findByRefundNo(no);
        if(row==null||!Objects.equals(row.getMerchantId(),TenantContext.getTenantId()))throw missing();
        access.refundRead(row.getMemberId());
        return projectWithSegments(row);
    }
    public Map<String,Object> query(Long memberId,String key) {
        access.refundRead(memberId);
        var row=refunds.findByRefundNo(derive(TenantContext.getTenantId(),memberId,key));
        if(row==null||!Objects.equals(row.getMemberId(),memberId))throw missing();
        var result=projectWithSegments(row);
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("requestId",key);out.put("memberId",memberId);out.put("refundNo",result.refundNo());
        out.put("refundAmount",result.refundAmount());out.put("status",result.status());out.put("state",result.state());out.put("createdAt",result.createdAt());
        out.put("channelStatus",result.channelStatus());out.put("segments",result.segments());
        return out;
    }
    private StoredValueService.RefundResult projectWithSegments(StoredRefundOrder row) {
        var base = project(row);
        var parts = segments.listByRefundNo(row.getRefundNo()).stream().map(s -> new StoredValueService.RefundSegmentView(
                s.getSeq(), s.getAmount(), s.getStatus(), s.getChannelStatus())).toList();
        String channel = parts.stream().anyMatch(s -> "ABNORMAL".equals(s.channelStatus())) ? "ABNORMAL"
                : parts.stream().anyMatch(s -> s.status() == null) ? "LEGACY_UNVERIFIED"
                : base.status() == 1 ? "SUCCESS" : base.status() == 2 ? "CLOSED" : "PROCESSING";
        return new StoredValueService.RefundResult(base.refundNo(), base.refundAmount(), base.status(), base.createdAt(), base.state(), channel, parts);
    }
    public static StoredValueService.RefundResult project(StoredRefundOrder row) {
        int state=row.getStatus()==null?-1:row.getStatus();
        if(state<0||state>2||row.getRefundAmount()==null||row.getCreatedAt()==null)
            throw new BizException(3000,"原退款记录不完整，请按原请求核对");
        return new StoredValueService.RefundResult(row.getRefundNo(),row.getRefundAmount(),state,
            row.getCreatedAt().atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli());
    }
    public static String derive(Long tenant,Long member,String key) {
        // New UI uses safe 1-64 identifiers; historical nonempty keys retain their existing digest.
        if(key==null||key.isBlank()||key.length()>255)throw new BizException(1000,"缺少或无效的原请求标识");
        try{return "SR"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((tenant+":"+member+":"+key).getBytes(StandardCharsets.UTF_8))).substring(0,20);}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private BizException missing(){return new BizException(404,"未找到可见的原退款结果，请保留原请求标识继续核对");}
}
