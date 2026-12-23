package com.dining.saas.security;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Explicit tenant actions have no fabricated shop ownership or implicit ALL privilege. */
@Service
@RequiredArgsConstructor
public class TenantActionAccess {
    private final ShopScopeResolver scopes;

    public void read(String permission) {
        scopes.resolve(UserContext.get());
        if (!UserContext.get().hasPermission(permission)) {
            throw new BizException(ResultCode.FORBIDDEN, "没有该操作权限：" + permission);
        }
    }

    /** Must be first in the actual short READ_COMMITTED write transaction. */
    public void write(String permission) {
        scopes.requireWrite(permission);
    }
}
