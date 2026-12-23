package com.dining.saas;
import com.dining.saas.common.BizException;
import com.dining.saas.security.*;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

/** Route coverage only; current JWT, live permission and object ownership stay independent HTTP/SQL QA. */
class FinanceRefreshRouteR1Test {
    @Test void setScopeCanReachOnlyTheCoveredRefundActions() {
        var user=new CurrentUser();user.setTokenType(TokenType.ADMIN);user.setShopScope(new ShopScope(ShopScope.Mode.SET,Set.of(7L),1));
        assertDoesNotThrow(()->ScopedAdminRoutes.requireCovered(user,"/admin/refund/R123_4-5/refresh"));
        for(String suffix:new String[]{"refresh/all","refresh-other","reapply","force-success"})
            assertThrows(BizException.class,()->ScopedAdminRoutes.requireCovered(user,"/admin/refund/R1/"+suffix));
        assertDoesNotThrow(()->ScopedAdminRoutes.requireCovered(user,"/admin/refund/R1"));
        assertDoesNotThrow(()->ScopedAdminRoutes.requireCovered(user,"/admin/refund/R1/confirm"));
    }
}
