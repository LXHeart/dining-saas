package com.dining.saas.module.member.service;

import com.dining.saas.common.MoneyMath;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;

/** The rule actually used at payment; never reconstructed from the current rule. */
public record OrderRewardSnapshot(int version, String source, Long ruleId, String ruleHash,
        int baseType, long baseAmount, int pointPerYuan, int pointRate, long awardedPoints,
        Long earnedFlowId, LocalDateTime recordedAt) {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    public String toJson() {
        try { return JSON.writeValueAsString(this); } catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static OrderRewardSnapshot read(String json) {
        if (json == null) return null;
        try {
            var s = JSON.readValue(json, OrderRewardSnapshot.class);
            if (s.version != 1 || !("ORIGINAL".equals(s.source) || "LEGACY_VERIFIED".equals(s.source))
                    || (s.baseType != 1 && s.baseType != 2) || s.baseAmount < 0 || s.awardedPoints < 0
                    || s.recordedAt == null || s.ruleHash == null || s.pointPerYuan < 1 || s.pointRate < 100
                    || (s.awardedPoints > 0 && s.earnedFlowId == null)) throw new IllegalArgumentException();
            return s;
        } catch (Exception e) { throw new IllegalArgumentException("原奖励快照不可核验", e); }
    }
    public long cumulativeDue(long externalRefunded, long totalRefunded) {
        if (awardedPoints == 0) return 0;
        if (baseAmount == 0) throw new IllegalArgumentException("原奖励基数异常");
        long base = baseType == 2 ? totalRefunded : externalRefunded;
        return Math.min(awardedPoints, MoneyMath.floorRatio(awardedPoints, Math.min(base, baseAmount), baseAmount));
    }
}
