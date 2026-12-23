package com.dining.saas.module.platform.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.security.MerchantAccess;

/** The original onboarding state machine, shared by services and transaction participants. */
public final class OnboardingStepRules {
    private OnboardingStepRules() {}
    public static int current(Integer status,boolean pay,boolean auth,boolean initialized,boolean deployed){
        return MerchantAccess.permitsOrdinaryIdentity(status)?6:!pay?2:!auth?3:!initialized?4:!deployed?5:6;
    }
    public static void requireDraft(Integer status){
        switch(status==null?-1:status){
            case 0->throw new BizException(ResultCode.BIZ_ERROR,"商户已停用（可能被驳回），请先启用再推进开通流程");
            case 1->throw new BizException(ResultCode.BIZ_ERROR,"商户已是正常营业状态，无需推进开通流程");
            case 3->throw new BizException(ResultCode.BIZ_ERROR,"商户已完成开通，服务以当前合同为准");
            case 2->{}
            default->throw new BizException(ResultCode.BIZ_ERROR,"商户状态异常，无法操作开通流程");
        }
    }
}
