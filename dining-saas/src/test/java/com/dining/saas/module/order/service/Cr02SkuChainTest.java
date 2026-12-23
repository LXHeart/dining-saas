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
class Cr02SkuChainTest {
    // Deterministic public test fixture, never a deployed signing key.
    static final String TEST_KEY = Base64.getEncoder().encodeToString("quote-test-only-0123456789-abcdefg".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    final Map<Class<?>, Object> dependencies = new HashMap<>();
    OrderService service;
    OrderQuoteProof proofs;
    Dish dish;
    CurrentUser actor;
    PointRuleConfig rule;
    final String key = "cart-key-1";

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) { return (T) dependencies.computeIfAbsent(type, Cr02SkuChainTest::mockType); }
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

    @Test void menuThroughSignedOrderConsumesTheLastStockWithActualSkuLine() throws Exception {
        var shopRow=new com.dining.saas.module.store.dto.ShopRow();shopRow.setId(4L);shopRow.setMerchantId(1L);shopRow.setStatus(1);
        when(dep(com.dining.saas.module.store.mapper.ShopViewMapper.class).findById(4L)).thenReturn(shopRow);
        dish.setCategoryId(20L);
        var category=new DishCategory();category.setId(20L);category.setMerchantId(1L);category.setShopId(4L);category.setName("热菜");category.setStatus(1);category.setSort(0);
        when(dep(DishCategoryMapper.class).selectList(any())).thenReturn(List.of(category));
        when(dep(DishMapper.class).selectList(any())).thenReturn(List.of(dish));
        var menuType=com.dining.saas.module.store.service.ShopViewService.class;
        var menu=(com.dining.saas.module.store.service.ShopViewService)menuType.getConstructors()[0].newInstance(Arrays.stream(menuType.getConstructors()[0].getParameterTypes()).map(this::dep).toArray());
        var response=menu.menu(4L);
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("target/cr02-fixtures"));
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/cr02-fixtures/menu.json"),new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(com.dining.saas.common.Result.ok(response)));
        var row=response.dishes().get(0);
        assertEquals(response.categories().get(0).categoryId(),row.categoryId());
        assertEquals("30",row.defaultSkuId());assertEquals("标准份",row.skus().get(0).name());
        var stock=new SkuStock();stock.setTotalQty(1);stock.setSoldQty(0);
        when(dep(SkuStockMapper.class).selectOne(any())).thenReturn(stock);
        when(dep(SkuStockMapper.class).sell(eq(30L),any(),eq(1))).thenAnswer(i -> {if(stock.getSoldQty()==1)return 0;stock.setSoldQty(1);return 1;});
        var type=SkuStockOccupationService.class;
        var occupation=(SkuStockOccupationService)type.getConstructors()[0].newInstance(Arrays.stream(type.getConstructors()[0].getParameterTypes()).map(this::dep).toArray());
        ReflectionTestUtils.setField(service,"skuStockOccupation",occupation);
        var request=new OrderService.CreateRequest("S1",null,null,null,null,List.of(new OrderService.Line(10L,Long.valueOf(row.defaultSkuId()),List.of(),1)),0,false,null,null);
        var order=assertInstanceOf(Order.class,service.createMini(signed(request),key));
        assertNotNull(order.getId());
        var line=org.mockito.ArgumentCaptor.forClass(OrderItem.class);verify(dep(OrderItemMapper.class)).insert(line.capture());assertEquals(30L,line.getValue().getSkuId());
        var occ=org.mockito.ArgumentCaptor.forClass(OrderSkuOccupation.class);verify(dep(OrderSkuOccupationMapper.class)).insert(occ.capture());assertEquals(30L,occ.getValue().getSkuId());assertEquals(1,occ.getValue().getQty());
        var second=service.createMini(signed(request),key);assertEquals("QUOTE_UNAVAILABLE",assertInstanceOf(OrderQuoteProof.Rejected.class,second).reason());
        verify(dep(OrderSkuOccupationMapper.class),times(1)).insert(any(OrderSkuOccupation.class));
    }
    @Test void legacyNullSkuAndExplicitSkuMergeBeforeQuoteAndOccupation() {
        var input=new OrderService.CreateRequest("S1",null,null,null,null,List.of(new OrderService.Line(10L,1),new OrderService.Line(10L,30L,List.of(),2)),0,false,null,null);
        var preview=service.preview(input,key);assertEquals(1,preview.quote().items().size());assertEquals(3,preview.quote().items().get(0).qty());assertEquals("30",preview.quote().items().get(0).skuId());
        service.createMini(signed(input),key);verify(dep(SkuStockOccupationService.class)).occupy(eq(1L),anyLong(),eq(30L),any(),eq(3),any());
    }
    @Test void missingAmbiguousDisabledAndForeignSkuCannotBypassAvailability() {
        when(dep(SkuMapper.class).selectList(any())).thenReturn(List.of());assertThrows(BizException.class,()->service.preview(req(0,false,null,null),key));
        when(dep(SkuMapper.class).selectList(any())).thenReturn(List.of(sku,sku));assertThrows(BizException.class,()->service.preview(req(0,false,null,null),key));
        when(dep(SkuMapper.class).selectList(any())).thenReturn(List.of(sku));sku.setStatus(0);assertThrows(BizException.class,()->service.preview(req(0,false,null,null),key));
        sku.setStatus(1);sku.setMerchantId(2L);assertThrows(BizException.class,()->service.preview(req(0,false,null,null),key));noWrites();
    }
    @Test void samePriceSkuReplacementInvalidatesOriginalQuote() {
        var original=signed(req(0,false,null,null));sku.setId(31L);when(dep(SkuMapper.class).selectById(31L)).thenReturn(sku);
        reject(service.createMini(original,key),"QUOTE_CHANGED");
    }
    @Test void summaryUsesTrustedMembershipWithSkuAndSpecSurcharges() {
        dish.setPrice(2500L);dish.setVipPrice(1800L);sku.setPriceDelta(100L);
        var spec=new DishSpec();spec.setId(40L);spec.setDishId(10L);spec.setStatus(1);spec.setPriceDelta(50L);
        when(dep(DishSpecMapper.class).selectById(40L)).thenReturn(spec);
        var input=List.of(new OrderService.Line(10L,30L,List.of(40L),1));
        var controller=new com.dining.saas.module.order.controller.MiniCartController(service);
        assertEquals(2650L,controller.summary(new com.dining.saas.module.order.controller.MiniCartController.SummaryRequest(input)).getData().payableAmount());
        member();assertEquals(1950L,controller.summary(new com.dining.saas.module.order.controller.MiniCartController.SummaryRequest(input)).getData().payableAmount());
        verify(dep(StoredAccountMapper.class),never()).selectOne(any());
    }
    @Test void mergedQuantityCannotOverflow() {
        var input=List.of(new OrderService.Line(10L,Integer.MAX_VALUE),new OrderService.Line(10L,30L,List.of(),1));
        assertThrows(BizException.class,()->service.summary(input,null));noWrites();
    }
    @Test void staffEditUsesSameSkuNormalizationBeforeRebuildingAndRejectsMissingSelection()throws Exception{
        dependencies.put(OrderService.class,service);
        var ctor=StaffOrderService.class.getConstructors()[0];var staff=(StaffOrderService)ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray());
        when(dep(ShopScopeResolver.class).requireWrite("table:operate")).thenReturn(new ShopScope(ShopScope.Mode.ALL,Set.of(),0));
        var o=new Order();o.setId(90L);o.setMerchantId(1L);o.setShopId(4L);o.setSessionId(3L);o.setTableId(5L);o.setOrderNo("O90");o.setStatus(0);o.setPayAmount(1000L);
        when(dep(OrderMapper.class).selectById(90L)).thenReturn(o);when(dep(SessionOrderLock.class).lock("O90")).thenReturn(o);when(dep(OrderMapper.class).lockByOrderNo("O90")).thenReturn(o);when(dep(OrderMapper.class).casTouchPending(90L)).thenReturn(1);
        var session=dep(DiningSessionMapper.class).lockBySessionNo("S1");when(dep(DiningSessionMapper.class).selectById(3L)).thenReturn(session);
        var table=new com.dining.saas.module.table.entity.DiningTable();table.setId(5L);table.setShopId(4L);table.setSessionId(3L);when(dep(com.dining.saas.module.table.mapper.DiningTableMapper.class).selectById(5L)).thenReturn(table);
        var written=new ArrayList<OrderItem>();when(dep(OrderItemMapper.class).insert(any(OrderItem.class))).thenAnswer(i->{written.add(i.getArgument(0));return 1;});when(dep(OrderItemMapper.class).selectList(any())).thenAnswer(i->List.copyOf(written));
        sku.setPriceDelta(50L);var input=new StaffOrderService.UpdateItemsRequest(List.of(new StaffOrderService.StaffLine(10L,null,1),new StaffOrderService.StaffLine(10L,30L,2)),null);
        var result=staff.updateItems(90L,input);assertEquals(3150L,result.payAmount());assertEquals(1,written.size());assertEquals(30L,written.get(0).getSkuId());assertEquals(3,written.get(0).getQty());verify(dep(SkuStockOccupationService.class)).replacePending(1L,90L,Map.of(30L,3));
        clearInvocations(dep(OrderItemMapper.class));when(dep(SkuMapper.class).selectList(any())).thenReturn(List.of(sku,sku));
        assertThrows(BizException.class,()->staff.updateItems(90L,input));verify(dep(OrderItemMapper.class),never()).delete(any());verify(dep(OrderItemMapper.class),never()).insert(any(OrderItem.class));
    }

}
