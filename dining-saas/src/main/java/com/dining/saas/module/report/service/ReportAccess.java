package com.dining.saas.module.report.service;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.Objects;

@Component @RequiredArgsConstructor
public class ReportAccess {
    private final ShopScopeResolver scopes;

    public ReportScope read(String action, Long shopId) {
        scopes.resolve(UserContext.get());
        requireAction(action);
        return snapshot(scopes.requested(shopId));
    }
    public ReportScope all(String action) {
        ReportScope result = read(action, null);
        if (!result.isAll()) throw new BizException(ResultCode.FORBIDDEN, "此指标需要全部门店范围");
        return result;
    }
    public ReportScope allWrite(String action, Long shopId) {
        ShopScope scope = scopes.requireWrite(action);
        if (scope.mode() != ShopScope.Mode.ALL) throw new BizException(ResultCode.FORBIDDEN, "此操作需要全部门店范围");
        return snapshot(scopes.requested(shopId));
    }
    public ReportScope export(Long shopId) {
        ReportScope result = read("report:view", shopId);
        requireAction("report:export");
        return result;
    }
    /** Re-read DB authorization after generation, before setting attachment headers/first byte. */
    public void verifyExport(ReportScope original) {
        ReportScope current = export(null);
        if (!Objects.equals(current.merchantId(), original.merchantId())
                || !Objects.equals(current.actorId(), original.actorId())
                || current.tokenVersion() != original.tokenVersion()
                || current.tokenType() != original.tokenType()
                || current.shops().authorizationVersion() != original.shops().authorizationVersion()
                || !current.shops().covers(original.shops()))
            throw new BizException(ResultCode.FORBIDDEN, "导出期间授权发生变化，请刷新后重新导出");
    }
    private ReportScope snapshot(ShopScope scope) {
        CurrentUser u=UserContext.get();
        return new ReportScope(TenantContext.getTenantId(),scope,u.getUserId(),u.getTokenVersion(),u.getTokenType());
    }
    private void requireAction(String action) {
        if (!UserContext.get().hasPermission(action)) throw new BizException(ResultCode.FORBIDDEN,"没有该操作权限："+action);
    }
}
