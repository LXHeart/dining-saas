package com.dining.saas.module.platform.service;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.mapper.PlatformOperationLogMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 平台操作留痕。
 *
 * <p>方案 9.10 铁律 3：<b>平台层每次调用都要留痕</b>。
 * 原因是平台账号能看到所有商户的数据，一旦有人误操作或恶意操作，
 * 没有日志就完全无法追责 —— 商户会问"为什么我的店被停了"，你得答得上来。
 *
 * <p>{@code platform_operation_log} 在租户白名单里（它不属于任何租户），
 * 所以这里不需要 {@code @SkipTenant}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformLogService {

    private final PlatformOperationLogMapper logMapper;
    private final IdGenerator idGenerator;
    private final com.dining.saas.module.merchant.service.OpeningServiceParticipant serviceWriter;
    private final com.dining.saas.module.merchant.service.OpeningOnboardingTx onboardingWriter;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    public String json(Object value){try{return objectMapper.writeValueAsString(value);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Cannot serialize platform audit",e);}}

    public void record(Long operatorId, String module, String action,
                       String targetType, Long targetId, Long merchantId,
                       boolean impersonate, String beforeJson, String afterJson,
                       String ip, String ua) {
        Long userId = operatorId;
        if (userId == null) {
            CurrentUser cu = UserContext.get();
            userId = cu == null ? null : cu.getUserId();
        }
        if (userId == null) {
            // 宁可记一条 userId 为 0 的日志，也不要因为拿不到操作人就不记
            log.warn("platform operation without operator: module={}, action={}", module, action);
            userId = 0L;
        }

        PlatformOperationLog rec = new PlatformOperationLog();
        rec.setId(idGenerator.nextId());
        rec.setUserId(userId);
        rec.setModule(module);
        rec.setAction(action);
        rec.setTargetType(targetType);
        rec.setTargetId(targetId);
        rec.setMerchantId(merchantId);
        rec.setImpersonate(impersonate ? 1 : 0);
        rec.setBeforeJson(beforeJson);
        rec.setAfterJson(afterJson);
        rec.setIp(ip);
        rec.setUa(ua);
        rec.setCreatedAt(LocalDateTime.now());
        serviceWriter.registerAudit(rec);
        onboardingWriter.registerAdvanceAudit(rec);
        if (logMapper.insert(rec) != 1) {
            throw new IllegalStateException("Mandatory platform audit was not inserted");
        }

        if (impersonate) {
            log.warn("★ impersonate operation: userId={}, merchantId={}, action={}",
                    userId, merchantId, action);
        }
    }
}
