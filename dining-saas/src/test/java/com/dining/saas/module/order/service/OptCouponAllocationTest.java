package com.dining.saas.module.order.service;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.entitlement.service.EntitlementAdmission;
import com.dining.saas.module.marketing.entity.*;
import com.dining.saas.module.marketing.mapper.*;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.module.order.entity.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.engine.DiscountAllocator;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Actual coupon evaluation -> signed create -> detached mapper snapshots -> refund calculation.
 * Mapper/admission boundaries are mocked; this is not SQL, transaction or HTTP acceptance. */
class OptCouponAllocationTest {
    private final Map<Class<?>, Object> dependencies = new HashMap<>();
    private final Map<Long, OrderItem> storedItems = new LinkedHashMap<>();
    private OrderService orders;
    private CouponService coupons;
    private RefundService refunds;
    private CouponTemplate template;
    private Dish a;
    private Dish b;
    private final String requestId = "opt-coupon-intent";

    @SuppressWarnings("unchecked") private <T> T dep(Class<T> type) {
        return (T) dependencies.computeIfAbsent(type, t -> mock(t));
    }
    private <T> T construct(Class<T> type) throws Exception {
        var ctor = type.getConstructors()[0];
        return type.cast(ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray()));
    }
    @BeforeEach void setup() throws Exception {
        TenantContext.setTenantId(1L);
        var actor = new CurrentUser(); actor.setUserId(101L); actor.setMemberId(201L);
        actor.setMerchantId(1L); actor.setTokenType(TokenType.CUSTOMER); actor.setAppid("wx-opt-test");
        UserContext.set(actor);
        dependencies.put(ObjectMapper.class, new ObjectMapper());
        dependencies.put(Clock.class, Clock.fixed(Instant.parse("2026-12-03T02:00:00Z"), ZoneId.of("Asia/Shanghai")));
        String signingKey = Base64.getEncoder().encodeToString("opt-test-only-0123456789-abcdefghi".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        dependencies.put(OrderQuoteProof.class, new OrderQuoteProof(signingKey, dep(MemberMapper.class), dep(MiniAppIdResolver.class)));
        coupons = construct(CouponService.class);
        dependencies.put(CouponService.class, coupons);
        orders = construct(OrderService.class);
        refunds = construct(RefundService.class);
        ReflectionTestUtils.setField(orders, "requireConfigOnOrder", false);
        var permit = mock(EntitlementAdmission.Permit.class);
        when(dep(EntitlementAdmission.class).begin()).thenReturn(permit);
        when(permit.tradingSnapshot(anyLong())).thenReturn("{}");
        var session = new DiningSession(); session.setId(3L); session.setShopId(4L); session.setTableId(5L); session.setStatus(1);
        when(dep(DiningSessionMapper.class).lockBySessionNo("S1")).thenReturn(session);
        var shop = new Shop(); shop.setId(4L); shop.setStatus(1); shop.setBusinessStatus(1);
        when(dep(ShopMapper.class).selectById(4L)).thenReturn(shop);
        var app = new MerchantMiniapp(); app.setAppid("wx-opt-test"); app.setMerchantId(1L); app.setAuthStatus(1);
        when(dep(MiniAppIdResolver.class).requireAuthorizedByAppid("wx-opt-test")).thenReturn(app);
        var member = new Member(); member.setId(201L); member.setStatus(1); member.setIdentityAppid("wx-opt-test");
        when(dep(MemberMapper.class).selectById(201L)).thenReturn(member);
        var rule = new PointRuleConfig(); rule.setPointValue(1); rule.setMaxDeductPercent(20);
        when(dep(PointService.class).rule()).thenReturn(rule);
        var ids = new AtomicLong(600);
        when(dep(IdGenerator.class).nextId()).thenAnswer(inv -> ids.incrementAndGet());
        a = dish(10L, 100L, 5000L); b = dish(20L, 200L, 5000L);
        template = new CouponTemplate(); template.setId(30L); template.setStatus(1); template.setType(2);
        template.setFaceValue(1000L); template.setScopeType(2); template.setScopeIdsJson("[10]"); template.setExcludeCombo(1);
        var instance = new CouponInstance(); instance.setTemplateId(30L); instance.setMemberId(201L); instance.setStatus(0);
        when(dep(CouponInstanceMapper.class).findByCouponNo("C1")).thenReturn(instance);
        when(dep(CouponTemplateMapper.class).selectById(30L)).thenReturn(template);
        when(dep(CouponInstanceMapper.class).markUsed(eq("C1"), anyString(), any())).thenReturn(1);
        when(dep(OrderItemMapper.class).insert(any(OrderItem.class))).thenAnswer(inv -> {
            OrderItem item = inv.getArgument(0); storedItems.put(item.getId(), copy(item)); return 1;
        });
        when(dep(OrderItemMapper.class).updateById(any(OrderItem.class))).thenAnswer(inv -> {
            OrderItem update = inv.getArgument(0); OrderItem item = storedItems.get(update.getId());
            item.setDiscountAmount(update.getDiscountAmount()); item.setPayableAmount(update.getPayableAmount()); return 1;
        });
        when(dep(OrderItemMapper.class).selectById(anyLong())).thenAnswer(inv -> copy(storedItems.get(inv.getArgument(0))));
        when(dep(RefundOrderItemMapper.class).pendingQtyOf(anyString())).thenReturn(List.of());
    }
    @AfterEach void clear() { UserContext.clear(); TenantContext.clear(); }
    private Dish dish(long id, long category, long price) {
        var dish = new Dish(); dish.setId(id); dish.setMerchantId(1L); dish.setShopId(4L); dish.setCategoryId(category);
        dish.setType(1); dish.setStatus(1); dish.setSoldOut(0); dish.setName("菜" + id); dish.setPrice(price);
        when(dep(DishMapper.class).selectById(id)).thenReturn(dish);
        var sku = new Sku(); sku.setId(id + 1000); sku.setMerchantId(1L); sku.setDishId(id); sku.setStatus(1); sku.setPriceDelta(0L);
        when(dep(SkuMapper.class).selectById(sku.getId())).thenReturn(sku);
        return dish;
    }
    private static OrderItem copy(OrderItem item) {
        if (item == null) return null;
        var result = new OrderItem(); BeanUtils.copyProperties(item, result); return result;
    }
    private OrderService.CreateRequest request(List<OrderService.Line> lines, String proof) {
        return new OrderService.CreateRequest("S1", null, null, null, 201L, lines, 0, false, "C1", null, proof);
    }
    private List<OrderService.Line> twoLines() {
        return List.of(new OrderService.Line(10L, 1010L, List.of(), 1), new OrderService.Line(20L, 1020L, List.of(), 1));
    }
    private Order create(List<OrderService.Line> lines) {
        var preview = orders.preview(request(lines, null), requestId);
        var order = assertInstanceOf(Order.class, orders.createMini(request(lines, preview.quote().proof()), requestId));
        assertEquals(preview.discountAmount(), order.getDiscountAmount());
        assertEquals(preview.payAmount(), order.getPayAmount());
        long discounts = 0, payable = 0;
        for (var item : storedItems.values()) {
            long discount = item.getDiscountAmount() == null ? 0 : item.getDiscountAmount();
            assertTrue(discount >= 0 && discount <= item.getOriginAmount());
            assertTrue(item.getPayableAmount() >= 0);
            assertEquals(item.getOriginAmount(), discount + item.getPayableAmount());
            discounts += discount; payable += item.getPayableAmount();
        }
        assertEquals(order.getDiscountAmount(), discounts);
        assertEquals(order.getPayAmount(), payable);
        return order;
    }
    private OrderItem item(long dishId) {
        return storedItems.values().stream().filter(i -> i.getParentItemId() == null && i.getDishId() == dishId)
                .findFirst().map(OptCouponAllocationTest::copy).orElseThrow();
    }
    private long refundAmount(Order order, OrderItem item, int qty) {
        List<RefundOrderItem> result = ReflectionTestUtils.invokeMethod(refunds, "calcAndValidateLines", order.getId(),
                List.of(new RefundService.RefundLine(item.getId(), qty)), List.of(), order);
        return result.get(0).getAmount();
    }
    @Test void specifiedDishCouponKeepsOtherDishFullyRefundable() {
        var order = create(twoLines());
        assertEquals(9000, order.getPayAmount());
        assertEquals(5000, refundAmount(order, item(20), 1), "B 不适用券，应全退 5000 分");
        assertEquals(1000, item(10).getDiscountAmount());
        assertEquals(0, item(20).getDiscountAmount());
        assertEquals(4000, refundAmount(order, item(10), 1));
    }

    @ParameterizedTest @CsvSource({"3,[100]", "4,[20]"})
    void categoryAndExcludedDishScopesReachSnapshots(int scope, String ids) {
        template.setScopeType(scope); template.setScopeIdsJson(ids);
        var order = create(twoLines());
        assertEquals(1000, item(10).getDiscountAmount());
        assertEquals(0, item(20).getDiscountAmount());
        assertEquals(5000, refundAmount(order, item(20), 1));
    }

    @Test void memberPriceStaysOnItsLineAndCouponUsesRemainingEligibleBase() {
        a.setVipPrice(4000L); template.setScopeType(1);
        var order = create(twoLines());
        assertEquals(1444, item(10).getDiscountAmount());
        assertEquals(556, item(20).getDiscountAmount());
        assertEquals(3556, refundAmount(order, item(10), 1));
        assertEquals(4444, refundAmount(order, item(20), 1));
    }

    @Test void scopedMemberPriceAndFaceValueCapCannotSpillToOtherDish() {
        a.setVipPrice(4000L); template.setFaceValue(10000L);
        var order = create(twoLines());
        assertEquals(5000, order.getDiscountAmount());
        assertEquals(0, item(10).getPayableAmount());
        assertEquals(5000, refundAmount(order, item(20), 1));
    }

    @Test void percentCouponCapUsesOnlyScopedMemberPrice() {
        a.setVipPrice(4000L); template.setType(1); template.setFaceValue(80L); template.setMaxDiscount(500L);
        var order = create(twoLines());
        assertEquals(1500, item(10).getDiscountAmount());
        assertEquals(0, item(20).getDiscountAmount());
        assertEquals(3500, refundAmount(order, item(10), 1));
    }

    private void makeCombo() {
        a.setType(2); a.setVipPrice(1000L);
        var child = new ComboItem(); child.setComboId(10L); child.setDishId(20L); child.setQty(1);
        when(dep(ComboItemMapper.class).selectList(any())).thenReturn(List.of(child));
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void explicitlyAllowedComboParticipatesIncludingAllComboOrder(boolean allCombo) {
        makeCombo(); template.setExcludeCombo(0); template.setScopeType(1);
        var lines = allCombo ? List.of(twoLines().get(0)) : twoLines();
        var order = create(lines);
        assertEquals(allCombo ? 1000 : 500, item(10).getDiscountAmount());
        assertEquals(allCombo ? 4000 : 4500, refundAmount(order, item(10), 1));
        storedItems.values().stream().filter(i -> i.getParentItemId() != null)
                .forEach(i -> assertEquals(0, i.getPayableAmount()));
    }

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void defaultOrExplicitComboExclusionKeepsComboAtFullPrice(int mode) {
        makeCombo(); template.setScopeType(1); template.setExcludeCombo(mode == 0 ? null : 1);
        var order = create(twoLines());
        assertEquals(0, item(10).getDiscountAmount());
        assertEquals(1000, item(20).getDiscountAmount());
        assertEquals(5000, refundAmount(order, item(10), 1));
    }

    @Test void equalTotalButChangedScopeRequiresNewQuoteBeforeAnyWrite() {
        var lines = twoLines();
        var preview = orders.preview(request(lines, null), requestId);
        template.setScopeIdsJson("[20]");
        var outcome = orders.createMini(request(lines, preview.quote().proof()), requestId);
        var rejected = assertInstanceOf(OrderQuoteProof.Rejected.class, outcome);
        assertEquals("QUOTE_CHANGED", rejected.reason());
        assertTrue(storedItems.isEmpty());
        verify(dep(CouponInstanceMapper.class), never()).markUsed(anyString(), anyString(), any());
        verify(dep(OrderMapper.class), never()).insert(any(Order.class));
        var order = create(lines);
        assertEquals(9000, order.getPayAmount());
        assertEquals(0, item(10).getDiscountAmount());
        assertEquals(1000, item(20).getDiscountAmount());
    }

    @Test void sameDishWithDifferentSkusRetainsEachNormalizedLine() {
        var sku = new Sku(); sku.setId(1011L); sku.setMerchantId(1L); sku.setDishId(10L);
        sku.setStatus(1); sku.setPriceDelta(1000L);
        when(dep(SkuMapper.class).selectById(1011L)).thenReturn(sku);
        var order = create(List.of(twoLines().get(1), new OrderService.Line(10L, 1011L, List.of(), 1), twoLines().get(0)));
        var first = storedItems.values().stream().filter(i -> Long.valueOf(1010).equals(i.getSkuId())).findFirst().orElseThrow();
        var second = storedItems.values().stream().filter(i -> Long.valueOf(1011).equals(i.getSkuId())).findFirst().orElseThrow();
        assertEquals(454, first.getDiscountAmount());
        assertEquals(546, second.getDiscountAmount());
        assertEquals(5000, refundAmount(order, item(20), 1));
    }

    @Test void equalTotalButChangedComboRuleRequiresNewQuote() {
        makeCombo(); template.setScopeType(1);
        var lines = twoLines();
        var preview = orders.preview(request(lines, null), requestId);
        template.setExcludeCombo(0);
        var rejected = assertInstanceOf(OrderQuoteProof.Rejected.class,
                orders.createMini(request(lines, preview.quote().proof()), requestId));
        assertEquals("QUOTE_CHANGED", rejected.reason());
        assertTrue(storedItems.isEmpty());
        verify(dep(CouponInstanceMapper.class), never()).markUsed(anyString(), anyString(), any());
        var order = create(lines);
        assertEquals(9000, order.getPayAmount());
        assertEquals(500, item(10).getDiscountAmount());
        assertEquals(500, item(20).getDiscountAmount());
    }

    @Test void historicalRefundUsesOriginalSnapshotsAfterTemplateAndPriceChange() {
        var order = create(twoLines());
        template.setScopeIdsJson("[20]"); template.setFaceValue(3000L); template.setStatus(0);
        a.setPrice(100L); b.setPrice(100L);
        clearInvocations(dep(CouponTemplateMapper.class), dep(CouponInstanceMapper.class), dep(DishMapper.class));
        assertEquals(4000, refundAmount(order, item(10), 1));
        assertEquals(5000, refundAmount(order, item(20), 1));
        verifyNoInteractions(dep(CouponTemplateMapper.class), dep(CouponInstanceMapper.class), dep(DishMapper.class));
    }

    @Test void successiveQuantityRefundsConsumeTheStoredAmountIncludingLastCent() {
        a.setPrice(1000L);
        var order = create(List.of(new OrderService.Line(10L, 1010L, List.of(), 3), twoLines().get(1)));
        var saved = storedItems.get(item(10).getId());
        assertEquals(2000, saved.getPayableAmount());
        assertEquals(666, refundAmount(order, saved, 1));
        saved.setRefundQty(1); saved.setRefundedAmount(666L);
        assertEquals(667, refundAmount(order, saved, 1));
        saved.setRefundQty(2); saved.setRefundedAmount(1333L);
        assertEquals(667, refundAmount(order, saved, 1));
        assertEquals(5000, refundAmount(order, item(20), 1));
    }

    @Test void eligibilityIsImmutableAndStaysAlignedWithZeroAndMissingCategoryLines() {
        template.setScopeType(3); template.setScopeIdsJson("[100]");
        var evaluated = coupons.evaluate(201L, "C1", List.of(
                new CouponService.CouponLine(10L, 100L, 0, null, 1, false),
                new CouponService.CouponLine(20L, null, 5000, null, 1, false),
                new CouponService.CouponLine(10L, 100L, 5000, null, 1, false)));
        assertTrue(evaluated.usable()); assertEquals(1000, evaluated.discountAmount());
        assertEquals(List.of(true, false, true), evaluated.eligibleLines());
        assertThrows(UnsupportedOperationException.class, () -> evaluated.eligibleLines().set(0, false));
        assertArrayEquals(new long[]{0, 0, 1000}, DiscountAllocator.allocateCoupon(List.of(
                new DiscountAllocator.Line(0, 0), new DiscountAllocator.Line(5000, 0),
                new DiscountAllocator.Line(5000, 0)), evaluated.eligibleLines(), evaluated.discountAmount()));
    }

    @Test void roundingUsesOnlyEligibleCapacityAndRejectsInconsistentInputs() {
        var lines = List.of(new DiscountAllocator.Line(1, 0), new DiscountAllocator.Line(1, 0),
                new DiscountAllocator.Line(1, 0), new DiscountAllocator.Line(999, 0));
        var eligible = List.of(true, true, true, false);
        assertArrayEquals(new long[]{0, 1, 1, 0}, DiscountAllocator.allocateCoupon(lines, eligible, 2));
        assertThrows(IllegalArgumentException.class, () -> DiscountAllocator.allocateCoupon(lines, eligible, 4));
        assertThrows(IllegalArgumentException.class, () -> DiscountAllocator.allocateCoupon(lines, List.of(), 2));
        assertThrows(IllegalArgumentException.class, () -> DiscountAllocator.allocateCoupon(lines, eligible, -1));
        assertArrayEquals(new long[]{1000, 0}, DiscountAllocator.allocateCoupon(List.of(
                new DiscountAllocator.Line(5000, 1000), new DiscountAllocator.Line(5000, 0)), List.of(false, false), 0));
    }
}
