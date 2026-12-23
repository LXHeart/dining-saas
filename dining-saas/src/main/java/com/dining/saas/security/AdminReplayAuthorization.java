package com.dining.saas.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** An idempotent receipt is evidence of execution, not continuing authorization.
 * Check every replay without changing its key or rerunning its business action. */
@Component @RequiredArgsConstructor
public class AdminReplayAuthorization {
    private final ShopScopeResolver scopes;
    private final OrderMapper orders;
    private final RefundOrderMapper refunds;
    private final DiningSessionMapper sessions;
    private final ShopMapper shops;
    private final ObjectMapper json;
    private final com.dining.saas.module.stored.service.AdminStoredRefundResults storedRefunds;

    public void requireEnabled(String business) {
        if ("coupon:template:create".equals(business) || "coupon:issue".equals(business)) {
            CurrentUser user = UserContext.get();
            ShopScope scope = scopes.resolve(user);
            if (user.getTokenType() != TokenType.ADMIN
                    || scope.mode() != ShopScope.Mode.ALL
                    || !user.hasPermission("account:manage")) {
                throw denied();
            }
        }
        if("shift:handover".equals(business)) throw com.dining.saas.module.report.service.ShiftService.closed();
        if("shop:create".equals(business))throw new BizException(3013,"旧门店写入方式已停用，请先核对原申请");
        if("stored:adjust".equals(business)) throw MemberAssetAccess.manualClosed();
        if("stored:recharge".equals(business))throw new BizException(3013,"旧充值方式已停用，请按原充值单核对；新充值使用v2原请求恢复");
        if("paidcard:buy".equals(business))throw new BizException(ResultCode.ORDER_STATUS_INVALID,"付费卡暂未开放购买");
    }
    public String authorizedResult(String business,String result) {
        requireEnabled(business);
        if("stored:refund".equals(business)) {
            try {
                var tree=json.readTree(result);
                String no=tree.path("refundNo").asText(null);
                if(no==null)throw denied();
                return json.writeValueAsString(storedRefunds.byNo(no));
            } catch(BizException e){throw e;}
            catch(Exception e){throw denied();}
        }
        requireVisible(business,result);return result;
    }

    public void requireVisible(String business, String result) {
        requireEnabled(business);
        if ("coupon:template:create".equals(business) || "coupon:issue".equals(business)) return;
        if("stored:refund".equals(business)){authorizedResult(business,result);return;}
        if ("coupon:verify".equals(business)) {
            ShopScope scope = scopes.resolve(UserContext.get());
            if (scope.mode() != ShopScope.Mode.ALL || !UserContext.get().hasPermission("table:operate")) {
                throw denied();
            }
            return; // Coupon receipts have no required orderNo; replay the original result without new writes.
        }
        if (!scopes.isAdmin(UserContext.get())) return;
        ShopScope scope = scopes.resolve(UserContext.get());
        String action = switch (business) {
            case "staff:order:create", "table:open" -> "table:operate";
            case "staff:order:settle" -> "order:settle";
            case "refund:apply" -> "order:refund";
            case "shop:create" -> "account:manage";
            default -> null;
        };
        if (action == null) {
            if (scope.mode() != ShopScope.Mode.ALL) throw denied();
            return; // Unmigrated admin routes remain gated by ScopedAdminRoutes.
        }
        if (!UserContext.get().hasPermission(action)) throw denied();
        Long shopId;
        try {
            var data = json.readTree(result).path("data");
            switch (business) {
                case "table:open" -> {
                    String no = data.path("sessionNo").asText("");
                    if (no.isBlank()) throw denied();
                    DiningSession session = sessions.selectOne(new LambdaQueryWrapper<DiningSession>().eq(DiningSession::getSessionNo, no));
                    if (session == null) throw denied();
                    shopId = session.getShopId();
                }
                case "shop:create" -> shopId = data.asLong(0);
                default -> {
                    String no = data.path("orderNo").asText("");
                    if ("refund:apply".equals(business)) {
                        String refundNo = data.path("refundNo").asText("");
                        var receipt = refundNo.isBlank() ? null : refunds.findByRefundNo(refundNo);
                        if (receipt == null) throw denied();
                        no = receipt.getOrderNo();
                    }
                    if (no.isBlank()) throw denied();
                    Order order = orders.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, no));
                    if (order == null) throw denied();
                    shopId = order.getShopId();
                }
            }
        } catch (BizException e) { throw e; }
        catch (Exception e) { throw new BizException(ResultCode.FORBIDDEN, "历史结果无法核验，请按原业务号核对"); }
        scope.require(shopId);
        if (shops.selectById(shopId) == null) throw denied();
    }
    private BizException denied() { return new BizException(ResultCode.FORBIDDEN, "历史结果不在当前授权范围内"); }
}
