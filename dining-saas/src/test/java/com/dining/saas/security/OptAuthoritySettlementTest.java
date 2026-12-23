package com.dining.saas.security;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.pay.service.PaymentAnomalyService;
import com.dining.saas.module.pay.mapper.*;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.mapper.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real authorization resolver and settlement planning, mocked persistence; no HTTP, MySQL or channels. */
class OptAuthoritySettlementTest {
    final Map<Class<?>,Object> deps=new HashMap<>();
    CurrentUser actor;StaffOrderService service;ShopScopeResolver scopes;PointRuleConfig rule;AdminUser account;
    @SuppressWarnings("unchecked") <T>T dep(Class<T> type){return (T)deps.computeIfAbsent(type,org.mockito.Mockito::mock);}
    @BeforeEach void setup() throws Exception {
        TenantContext.setTenantId(1L);actor=new CurrentUser();actor.setUserId(7L);actor.setMerchantId(1L);
        actor.setTokenType(TokenType.ADMIN);actor.setTokenVersion(0);actor.setPermissions(Set.of("order:settle"));UserContext.set(actor);
        account=new AdminUser();account.setId(7L);account.setMerchantId(1L);account.setStatus(1);account.setTokenVersion(0);account.setIsSuper(0);account.setScopeMode("ALL");
        when(dep(AdminUserMapper.class).selectOne(any())).thenReturn(account);
        live("order:settle");
        scopes=new ShopScopeResolver(dep(AdminUserMapper.class),dep(AdminUserShopMapper.class),dep(ShopMapper.class),dep(AdminPermissionService.class));deps.put(ShopScopeResolver.class,scopes);
        var ctor=StaffOrderService.class.getConstructors()[0];service=(StaffOrderService)ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray());
        var shop=new Shop();shop.setId(4L);when(dep(ShopMapper.class).selectById(4L)).thenReturn(shop);
        var table=new DiningTable();table.setId(5L);table.setShopId(4L);table.setSessionId(3L);when(dep(DiningTableMapper.class).selectById(5L)).thenReturn(table);
        var session=new DiningSession();session.setId(3L);session.setTableId(5L);session.setShopId(4L);session.setStatus(1);when(dep(DiningSessionMapper.class).selectById(3L)).thenReturn(session);
        var order=new Order();order.setId(9L);order.setMerchantId(1L);order.setShopId(4L);order.setTableId(5L);order.setSessionId(3L);order.setOrderNo("O9");order.setStatus(0);order.setCreatedBy(7L);order.setPayAmount(1000L);
        when(dep(OrderMapper.class).selectList(any())).thenReturn(List.of(order));when(dep(OrderMapper.class).selectOne(any())).thenReturn(order);
        rule=new PointRuleConfig();rule.setPointValue(1);rule.setMaxDeductPercent(20);when(dep(PointService.class).rule()).thenReturn(rule);
    }
    void live(String... grants){when(dep(AdminPermissionService.class).loadPermissionCodes(eq(7L),eq(1L),eq(false),anyBoolean())).thenReturn(Set.of(grants));}
    StaffOrderService.SettlePlanResult plan(){return service.settlePlan(new StaffOrderService.SettlePlanRequest(5L,List.of("O9"),null,List.of()));}
    @AfterEach void clear(){UserContext.clear();TenantContext.clear();}
    @Test void cashierCanPlanFullCashWithoutRefund(){assertEquals(1000L,plan().totalCashAmount());assertFalse(actor.hasPermission("order:refund"));}
    @Test void refundOnlyCannotPlanSettlement(){actor.setPermissions(Set.of("order:refund"));live("order:refund");assertEquals(2003,assertThrows(BizException.class,this::plan).getCode());}
    @Test void waiterCannotPlanSettlement(){actor.setPermissions(Set.of("table:operate"));live("table:operate");assertEquals(2003,assertThrows(BizException.class,this::plan).getCode());}
    @Test void cachedScopeDoesNotBypassRevokedPermission(){plan();live();assertEquals(2003,assertThrows(BizException.class,this::plan).getCode());}
    @Test void addedSettlementGrantDoesNotUpgradeOldRefundToken(){actor.setPermissions(Set.of("order:refund"));live("order:refund","order:settle");assertEquals(2003,assertThrows(BizException.class,this::plan).getCode());}
    @Test void disabledOrVersionChangedAccountCannotPlan(){account.setStatus(0);assertEquals(2001,assertThrows(BizException.class,this::plan).getCode());account.setStatus(1);account.setTokenVersion(1);assertEquals(2001,assertThrows(BizException.class,this::plan).getCode());}
    @Test void pointCapClampsToTwentyButPreservesZeroAndLowerConfiguredLimits(){
        for(Integer configured:Arrays.asList(null,-1,0,10,20,50)){
            rule.setMaxDeductPercent(configured);var result=plan();int expected=configured==null||configured<0?20:Math.min(configured,20);
            assertEquals(expected,result.maxDeductPercent());assertEquals(expected*10L,result.orders().get(0).pointCapAmount());
        }
    }
    @Test void diagnosticAllowsEitherMoneyPermissionButNotWaiterOrRevokedAccount(){
        var diagnostic=new PaymentAnomalyService(dep(OrderMapper.class),scopes,dep(PaymentOrderMapper.class),dep(WxpayNotifyLogMapper.class));
        for(String permission:List.of("order:settle","order:refund")){
            actor.setPermissions(Set.of(permission));live(permission);assertEquals("O9",diagnostic.list("O9").orderNo());
        }
        actor.setPermissions(Set.of("table:operate"));live("table:operate");assertEquals(2003,assertThrows(BizException.class,()->diagnostic.list("O9")).getCode());
        account.setStatus(0);assertEquals(2001,assertThrows(BizException.class,()->diagnostic.list("O9")).getCode());
    }
    @Test void settleHttpMethodsDemandIndependentPermission() throws Exception {
        var controller=com.dining.saas.module.order.controller.AdminOrderController.class;
        assertEquals("order:settle",controller.getMethod("settle",StaffOrderService.SettleRequest.class).getAnnotation(RequirePermission.class).value());
        assertEquals("order:settle",controller.getMethod("settlePlan",StaffOrderService.SettlePlanRequest.class).getAnnotation(RequirePermission.class).value());
    }
}
