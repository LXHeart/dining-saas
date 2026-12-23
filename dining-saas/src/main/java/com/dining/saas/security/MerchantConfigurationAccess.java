package com.dining.saas.security;

import com.dining.saas.common.BaseEntity;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.tenant.TenantContext;

import java.util.Objects;

/** Merchant-only marketing/recharge configuration boundary; platform and internal writers stay separate. */
public final class MerchantConfigurationAccess {
    private MerchantConfigurationAccess() {}

    /** AuthInterceptor resolves live account state, permissions and scope before HTTP reaches this boundary. */
    public static Long requireWrite(BaseEntity request) {
        CurrentUser user = UserContext.get();
        if (user == null || user.getUserId() == null || user.getMerchantId() == null
                || user.getMerchantId() <= 0 || user.getTokenType() != TokenType.ADMIN
                || !Objects.equals(user.getMerchantId(), TenantContext.peekTenantId())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "需要有效的商户员工身份");
        }
        // These tenant-wide routes currently require ALL; do not open SET/NONE or impersonation here.
        if (TenantContext.isSkip() || user.getShopScope() == null
                || user.getShopScope().mode() != ShopScope.Mode.ALL
                || !user.hasPermission("account:manage")) {
            throw new BizException(ResultCode.FORBIDDEN, "当前身份无权维护商户营销或充值配置");
        }
        if (request == null) {
            throw new BizException(ResultCode.PARAM_MISSING, "配置内容不能为空");
        }
        if (request.getMerchantId() != null && !Objects.equals(user.getMerchantId(), request.getMerchantId())) {
            throw new BizException(ResultCode.OVER_PERMISSION);
        }
        if (request.getId() != null || request.getCreatedAt() != null || request.getUpdatedAt() != null) {
            throw new BizException(ResultCode.PARAM_ERROR, "配置请求不能指定主键或系统时间");
        }
        return user.getMerchantId();
    }

    /** Defense in depth when resolving an update target; never move an existing row between tenants. */
    public static void requireOwned(BaseEntity entity, Long merchantId) {
        if (!Objects.equals(merchantId, entity.getMerchantId())) {
            throw new BizException(ResultCode.OVER_PERMISSION);
        }
    }

    public static void requireBinary(Integer value, String field) {
        if (value != null && value != 0 && value != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, field + "只能为 0 或 1");
        }
    }
}
