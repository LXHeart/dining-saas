package com.dining.saas.module.order.service;

import com.dining.saas.common.*;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.entitlement.service.EntitlementAdmission;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Pure service tests: real quotation/settlement/controller, mocked database/admission. No server or network. */
class Cr02CancellationTest {
    // Deterministic public test fixture, never a deployed signing key.
    static final String TEST_KEY = Base64.getEncoder().encodeToString("quote-test-only-0123456789-abcdefg".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    final Map<Class<?>, Object> dependencies = new HashMap<>();
    OrderService service;
    OrderQuoteProof proofs;
    Dish dish;
    CurrentUser actor;
    PointRuleConfig rule;
    final String key = "cart-key-1";

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) { return (T) dependencies.computeIfAbsent(type, Cr02CancellationTest::mockType); }
    static Object mockType(Class<?> type) { return mock(type); }
    @BeforeEach void setup() throws Exception {
        TenantContext.setTenantId(1L);
        actor = new CurrentUser(); actor.setUserId(101L); actor.setMerchantId(1L); actor.setTokenType(TokenType.CUSTOMER);
        actor.setAppid("wx-test"); UserContext.set(actor);
        proofs = new OrderQuoteProof(TEST_KEY, dep(MemberMapper.class), dep(MiniAppIdResolver.class));
        dependencies.put(OrderQuoteProof.class, proofs);
        dependencies.put(java.time.Clock.class, java.time.Clock.system(java.time.ZoneId.of("Asia/Shanghai")));
        var constructor = OrderService.class.getConstructors()[0];
        service = (OrderService) constructor.newInstance(Arrays.stream(constructor.getParameterTypes()).map(this::dep).toArray());
        ReflectionTestUtils.setField(service, "requireConfigOnOrder", false);
        var permit = mock(EntitlementAdmission.Permit.class);
        when(dep(EntitlementAdmission.class).begin()).thenReturn(permit);
        when(permit.tradingSnapshot(anyLong())).thenReturn("{}");
        var session = new DiningSession(); session.setId(3L); session.setShopId(4L); session.setTableId(5L);session.setStatus(1);
        when(dep(DiningSessionMapper.class).lockBySessionNo("S1")).thenReturn(session);
        var shop = new Shop();shop.setId(4L);shop.setStatus(1);shop.setBusinessStatus(1);
        when(dep(ShopMapper.class).selectById(4L)).thenReturn(shop);
        var app = new MerchantMiniapp();app.setAppid("wx-test");app.setMerchantId(1L);app.setAuthStatus(1);
        when(dep(MiniAppIdResolver.class).requireAuthorizedByAppid("wx-test")).thenReturn(app);
        dish = new Dish();dish.setId(10L);dish.setMerchantId(1L);dish.setShopId(4L);dish.setStatus(1);dish.setSoldOut(0);
        dish.setType(1);dish.setName("饭");dish.setPrice(1000L);dish.setVipPrice(800L);
        when(dep(DishMapper.class).selectById(10L)).thenReturn(dish);
        rule = new PointRuleConfig();rule.setPointValue(2);rule.setMaxDeductPercent(20);
        when(dep(PointService.class).rule()).thenReturn(rule);
        when(dep(com.dining.saas.id.IdGenerator.class).nextId()).thenReturn(600L,601L,602L,603L);
    }
    @BeforeEach void skuSetup() {
        sku=new Sku();sku.setId(30L);sku.setMerchantId(1L);sku.setDishId(10L);sku.setStatus(1);sku.setPriceDelta(0L);sku.setSpecSignature("");
        when(dep(SkuMapper.class).selectById(30L)).thenReturn(sku);
        when(dep(SkuMapper.class).selectList(any())).thenReturn(List.of(sku));
    }
    Sku sku;
    @AfterEach void clear() { UserContext.clear(); TenantContext.clear(); }
    void member() {
        actor.setMemberId(201L);
        Member m = new Member();m.setId(201L);m.setStatus(1);m.setIdentityAppid("wx-test");
        when(dep(MemberMapper.class).selectById(201L)).thenReturn(m);
        when(dep(PointService.class).balance(201L)).thenReturn(1000L);
    }
    OrderService.CreateRequest req(long points, boolean stored, String coupon, String proof) {
        return new OrderService.CreateRequest("S1",null,null,null,actor.getMemberId(),List.of(new OrderService.Line(10L,1)),points,stored,coupon,"少辣",proof);
    }
    OrderService.CreateRequest signed(OrderService.CreateRequest req) {
        String proof = service.preview(req,key).quote().proof();
        return new OrderService.CreateRequest(req.sessionNo(),req.shopId(),req.tableId(),req.sessionId(),req.memberId(),req.items(),
                req.usePoint(),req.useStored(),req.couponNo(),req.remark(),proof);
    }
    void noWrites() {
        verify(dep(OrderMapper.class),never()).insert(any(Order.class));
        verify(dep(SkuStockOccupationService.class),never()).occupy(anyLong(),anyLong(),anyLong(),any(),anyInt(),any());
        verify(dep(CouponService.class),never()).markUsed(any(),any(),anyLong());
        verify(dep(StoredAccountMapper.class),never()).freeze(anyLong(),anyLong(),anyLong(),anyLong());
        verify(dep(PointService.class),never()).useForOrder(any(),any(),anyLong());
    }
    void reject(Object actual, String reason) {
        var rejected = assertInstanceOf(OrderQuoteProof.Rejected.class,actual);
        assertEquals(reason,rejected.reason());assertEquals(key,rejected.requestId());assertTrue(rejected.terminal());
        noWrites();
    }

    Order pending() {
        var o=new Order();o.setId(90L);o.setMerchantId(1L);o.setOrderNo("O90");o.setStatus(0);o.setStoredPrincipalAmount(500L);o.setStoredGiftAmount(0L);o.setMemberId(201L);o.setCreatedAt(java.time.LocalDateTime.of(2026,12,2,8,0));
        when(dep(SessionOrderLock.class).lock("O90")).thenReturn(o);when(dep(OrderMapper.class).selectOne(any())).thenReturn(o);when(dep(OrderMapper.class).casMarkCancelled(90L)).thenReturn(1);
        return o;
    }
    @Test void zeroUnfreezeNeverWritesSuccessfulFlowOrReleasesOtherAssets() {
        pending();assertEquals(3000,assertThrows(BizException.class,()->service.cancel("O90")).getCode());
        verify(dep(StoredFlowMapper.class),never()).insert(any(StoredFlow.class));verify(dep(SkuStockOccupationService.class),never()).releaseOnCancel(anyLong());
        verify(dep(OrderPaymentMapper.class),never()).resetToUnpaid(anyLong());verify(dep(CouponService.class),never()).releaseForOrder(any(),any());
    }
    @Test void sufficientFrozenBalanceRecordsExactlyOneRelease() {
        pending();when(dep(StoredAccountMapper.class).unfreeze(1L,201L,500L,0L)).thenReturn(1);
        var a=new StoredAccount();a.setBalance(500L);a.setGiftBalance(0L);when(dep(StoredAccountMapper.class).selectOne(any())).thenReturn(a);
        service.cancel("O90");verify(dep(StoredFlowMapper.class)).insert(any(StoredFlow.class));verify(dep(SkuStockOccupationService.class)).releaseOnCancel(90L);
    }
    @Test void lockedPaymentWindowWinsOverOldScanAndExactBoundaryExpires() {
        var o=pending();o.setStoredPrincipalAmount(0L);
        var now=java.time.LocalDateTime.of(2026,12,2,9,0);var clock=java.time.Clock.fixed(now.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant(),java.time.ZoneId.of("Asia/Shanghai"));ReflectionTestUtils.setField(service,"businessClock",clock);
        var pay=new com.dining.saas.module.pay.entity.PaymentOrder();pay.setExpireAt(now.plusMinutes(15));when(dep(com.dining.saas.module.pay.mapper.PaymentOrderMapper.class).findByOrderNo("O90")).thenReturn(pay);
        assertEquals(OrderService.ExpiryCancellation.NOT_EXPIRED,service.cancelIfExpired("O90"));verify(dep(OrderMapper.class),never()).casMarkCancelled(anyLong());
        pay.setExpireAt(now);assertEquals(OrderService.ExpiryCancellation.CANCELLED,service.cancelIfExpired("O90"));verify(dep(OrderMapper.class)).casMarkCancelled(90L);
        o.setStatus(1);assertEquals(OrderService.ExpiryCancellation.NOT_PENDING,service.cancelIfExpired("O90"));
    }
    @Test void jobPassesMoreThanOnePageOfBrokenRowsAndStillRecoversTerminalOrders() {
        var platform=mock(com.dining.saas.module.platform.service.PlatformMerchantService.class);when(platform.merchantIdsWithPendingSettlement()).thenReturn(List.of(1L,2L));
        var orders=dep(OrderMapper.class);when(orders.pendingHighWater()).thenReturn(102L);
        when(orders.pendingPage(anyLong(),eq(102L),eq(100))).thenAnswer(i->{long after=i.getArgument(0);var list=new ArrayList<Order>();for(long id=after+1;id<=Math.min(after+100,102);id++){var o=new Order();o.setId(id);o.setOrderNo("J"+id);list.add(o);}return list;});
        var cancelled=mock(OrderService.class);when(cancelled.cancelIfExpired(anyString())).thenAnswer(i->{String no=i.getArgument(0);if(TenantContext.getTenantId()==1L&&!no.equals("J102"))throw new BizException(3000,"controlled bad source");return OrderService.ExpiryCancellation.CANCELLED;});
        var occ=dep(OrderSkuOccupationMapper.class);when(occ.pendingHighWater()).thenReturn(300L);when(occ.pendingOrderPage(0L,300L,100)).thenReturn(List.of(300L));
        var job=new com.dining.saas.module.job.OrderTimeoutJob(platform,orders,cancelled,occ,dep(SkuStockOccupationService.class));job.run();job.run();
        verify(cancelled,times(4)).cancelIfExpired("J102");verify(orders,times(4)).pendingPage(100L,102L,100);verify(dep(SkuStockOccupationService.class),times(4)).reconcileOccupation(300L);
    }
}
