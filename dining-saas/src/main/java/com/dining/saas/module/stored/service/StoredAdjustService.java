package com.dining.saas.module.stored.service;

import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.security.MemberAssetAccess;
import org.springframework.stereotype.Service;

/** IF015: legacy approverId is not a separate approver's decision. Await NEXT001. */
@Service
public class StoredAdjustService {
    public record AdjustResult(Long memberId,int accountType,long beforeBalance,long afterBalance,String flowNo) {}
    public record AdjustRequest(Integer accountType,Long amount,String reason,Boolean confirm,Long approverId,String relatedBizNo) {}
    @Idempotent(value="stored:adjust",requireKey=true)
    public AdjustResult adjust(Long memberId,AdjustRequest request) {throw MemberAssetAccess.manualClosed();}
}
