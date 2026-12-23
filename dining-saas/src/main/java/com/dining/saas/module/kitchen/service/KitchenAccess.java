package com.dining.saas.module.kitchen.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.kitchen.entity.*;
import com.dining.saas.module.kitchen.mapper.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.Objects;

/** Employee KDS operations serialize with refund work at the original order.
 * Lock order: actor -> order -> kitchen ticket -> kitchen item. Never lock a
 * session after an order; the session read here checks attribution only. */
@Component @RequiredArgsConstructor
public class KitchenAccess {
    private final ShopScopeResolver scopes;
    private final KitchenOrderMapper tickets;
    private final OrderMapper orders;
    private final OrderItemMapper pricedItems;
    private final ShopMapper shops;
    private final DiningSessionMapper sessions;

    public ShopScope readScope() {
        var scope=scopes.resolve(UserContext.get());
        if(!UserContext.get().hasPermission("kitchen:view")) throw denied();
        return scope;
    }
    public ShopScope readScope(Long shopId) {
        ShopScope scope = readScope();
        if (shopId == null) return scope;
        scope.require(shopId);
        if (shops.selectById(shopId) == null) throw denied();
        return scope.narrow(shopId);
    }
    public KitchenOrder read(Long id,ShopScope scope) {
        KitchenOrder ticket=id==null?null:tickets.selectById(id);
        validate(ticket,ticket==null?null:orders.selectById(ticket.getOrderId()),scope);
        return ticket;
    }
    public KitchenOrder lock(Long id,ShopScope scope) {
        KitchenOrder before=id==null?null:tickets.selectById(id);
        Order observed=before==null?null:orders.selectById(before.getOrderId());
        validate(before,observed,scope);
        Order order=orders.lockByOrderNo(observed.getOrderNo());
        KitchenOrder current=tickets.selectOne(new LambdaQueryWrapper<KitchenOrder>().eq(KitchenOrder::getId,id).last("FOR UPDATE"));
        validate(current,order,scope);
        return current;
    }
    public void item(KitchenOrderItem item,KitchenOrder ticket) {
        var priced=item==null?null:pricedItems.selectById(item.getOrderItemId());
        if(item==null || !Objects.equals(item.getKitchenOrderId(),ticket.getId()) || priced==null
                || !Objects.equals(priced.getOrderId(),ticket.getOrderId())) throw denied();
    }
    private void validate(KitchenOrder ticket,Order order,ShopScope scope) {
        if(ticket==null || order==null || !Objects.equals(ticket.getOrderId(),order.getId())
                || !Objects.equals(ticket.getShopId(),order.getShopId()) || shops.selectById(order.getShopId())==null) throw denied();
        scope.require(order.getShopId());
        if(order.getSessionId()!=null) {
            var session=sessions.selectById(order.getSessionId());
            if(session==null || !Objects.equals(session.getShopId(),order.getShopId())) throw denied();
        }
    }
    public LambdaQueryWrapper<KitchenOrder> query(ShopScope scope) {
        return scope.restrict(new LambdaQueryWrapper<KitchenOrder>(),KitchenOrder::getShopId).apply(
                "EXISTS (SELECT 1 FROM `order` scope_o JOIN shop scope_s ON scope_s.id=scope_o.shop_id "
                + "AND scope_s.merchant_id=scope_o.merchant_id WHERE scope_o.id=kitchen_order.order_id "
                + "AND scope_o.merchant_id=kitchen_order.merchant_id AND scope_o.merchant_id={0} "
                + "AND scope_o.shop_id=kitchen_order.shop_id AND (scope_o.session_id IS NULL OR EXISTS ("
                + "SELECT 1 FROM dining_session scope_ds WHERE scope_ds.id=scope_o.session_id "
                + "AND scope_ds.merchant_id=scope_o.merchant_id AND scope_ds.shop_id=scope_o.shop_id)))",TenantContext.getTenantId());
    }
    public static BizException denied() {return new BizException(ResultCode.FORBIDDEN,"厨房对象不存在或不在可访问门店内");}
}
