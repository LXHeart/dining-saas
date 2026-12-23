package com.dining.saas.module.platform.service;

import com.dining.saas.common.BizException;

/** Immutable user intention; it never derives an action from a later merchant state. */
public record OnboardingAdvanceCommand(String requestId, Integer expectedStep, Action action) {
    public enum Action { INITIALIZE, CONFIRM_DEPLOY, OPEN }
    public OnboardingAdvanceCommand {
        requireRequestId(requestId);
        if (expectedStep == null || action == null) throw new BizException(1001, "缺少开通动作或预期步骤");
        int mapped = switch (action) { case INITIALIZE -> 4; case CONFIRM_DEPLOY -> 5; case OPEN -> 6; };
        if (expectedStep != mapped) throw new BizException(1000, "开通动作与预期步骤不匹配");
    }
    public static void requireRequestId(String value) {
        if (value == null || value.isBlank()) throw new BizException(1001, "缺少开通请求号");
        if (!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new BizException(1000, "开通请求号必须为规范 UUID");
    }
}
