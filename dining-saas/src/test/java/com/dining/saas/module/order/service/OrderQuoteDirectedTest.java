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
class OrderQuoteDirectedTest {
    // Deterministic public test fixture, never a deployed signing key.
    static final String TEST_KEY = Base64.getEncoder().encodeToString("quote-test-only-0123456789-abcdefg".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    final Map<Class<?>, Object> dependencies = new HashMap<>();
    OrderService service;
    OrderQuoteProof proofs;
    Dish dish;
    CurrentUser actor;
    PointRuleConfig rule;
    final String key = "cart-key-1";

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) { return (T) dependencies.computeIfAbsent(type, OrderQuoteDirectedTest::mockType); }
    static Object mockType(Class<?> type) { return mock(type); }
    @BeforeEach void setup() throws Exception {
        TenantContext.setTenantId(1L);
        actor = new CurrentUser(); actor.setUserId(101L); actor.setMerchantId(1L); actor.setTokenType(TokenType.CUSTOMER);
        actor.setAppid("wx-test"); UserContext.set(actor);
        proofs = new OrderQuoteProof(TEST_KEY, dep(MemberMapper.class), dep(MiniAppIdResolver.class));
        dependencies.put(OrderQuoteProof.class, proofs);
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
        dish = new Dish();dish.setId(10L);dish.setShopId(4L);dish.setStatus(1);dish.setSoldOut(0);
        dish.setType(1);dish.setName("饭");dish.setPrice(1000L);dish.setVipPrice(800L);
        when(dep(DishMapper.class).selectById(10L)).thenReturn(dish);
        rule = new PointRuleConfig();rule.setPointValue(2);rule.setMaxDeductPercent(20);
        when(dep(PointService.class).rule()).thenReturn(rule);
        when(dep(com.dining.saas.id.IdGenerator.class).nextId()).thenReturn(600L,601L,602L,603L);
    }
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

    @Test void guestAndMemberUnchangedUseDisplayedSnapshotAndSinglePointRuleRead() {
        var guestPreview=service.preview(req(0,false,null,null),key);
        var guest=assertInstanceOf(Order.class,service.createMini(req(0,false,null,guestPreview.quote().proof()),key));
        assertEquals(guestPreview.payAmount(),guest.getPayAmount());assertNull(guestPreview.quote().items().get(0).unitMemberAmount());
        member();
        var r=req(40,false,null,null);var preview=service.preview(r,key);
        clearInvocations(dep(PointService.class));
        var order=assertInstanceOf(Order.class,service.createMini(req(40,false,null,preview.quote().proof()),key));
        assertEquals(preview.originAmount(),order.getOriginAmount());assertEquals(preview.discountAmount(),order.getDiscountAmount());
        assertEquals(preview.pointAmount(),order.getPointAmount());assertEquals(preview.wxpayAmount(),order.getWxpayAmount());
        verify(dep(PointService.class),times(1)).rule();verify(dep(PointService.class)).useForOrder(eq(201L),anyString(),eq(preview.pointUsed()));
        assertEquals(800L,preview.quote().items().get(0).unitMemberAmount());assertEquals("少辣",order.getRemark());
    }
    @Test void memberApplicablePriceChangesIncludingAfterSecondPreviewReject() {
        member();var first=signed(req(0,false,null,null));dish.setVipPrice(850L);
        reject(service.createMini(first,key),"QUOTE_CHANGED");
        var refreshed=signed(req(0,false,null,null));dish.setVipPrice(900L);
        reject(service.createMini(refreshed,key),"QUOTE_CHANGED");
    }
    @Test void equalTotalButOffsettingLinePricesReject() {
        Dish other=new Dish();other.setId(20L);other.setShopId(4L);other.setName("汤");other.setPrice(500L);other.setStatus(1);
        when(dep(DishMapper.class).selectById(20L)).thenReturn(other);
        var input=new OrderService.CreateRequest("S1",null,null,null,null,List.of(new OrderService.Line(10L,1),new OrderService.Line(20L,1)),0,false,null,null);
        var original=signed(input);dish.setPrice(1100L);other.setPrice(400L);
        reject(service.createMini(original,key),"QUOTE_CHANGED");
    }
    @Test void pointConversionAndStoredSplitChangesRejectEvenWithSameTotal() {
        member();var original=signed(req(100,false,null,null));rule.setPointValue(4);
        reject(service.createMini(original,key),"QUOTE_CHANGED");
        rule.setPointValue(2);
        var account=new StoredAccount();account.setBalance(100L);account.setGiftBalance(100L);
        when(dep(StoredAccountMapper.class).selectOne(any())).thenReturn(account);
        original=signed(req(0,true,null,null));account.setBalance(150L);account.setGiftBalance(50L);
        reject(service.createMini(original,key),"QUOTE_CHANGED");
    }
    @Test void acceptedPointDebitCannotReadChangedRuleAgain() {
        member();var original=signed(req(40,false,null,null));
        var later=new PointRuleConfig();later.setPointValue(20);later.setMaxDeductPercent(20);
        when(dep(PointService.class).rule()).thenReturn(rule,later);clearInvocations(dep(PointService.class));
        assertInstanceOf(Order.class,service.createMini(original,key));
        verify(dep(PointService.class),times(1)).rule();verify(dep(PointService.class)).useForOrder(eq(201L),anyString(),eq(40L));
    }
    @Test void sameCustomerJoiningRequiresReconfirmButGuestAssetsRemain3016() {
        var guest=signed(req(0,false,null,null));member();
        var changed=new OrderService.CreateRequest("S1",null,null,null,201L,guest.items(),0,false,null,guest.remark(),guest.quoteProof());
        reject(service.createMini(changed,key),"QUOTE_CONTEXT_CHANGED");
        var withAssets=signed(req(10,false,null,null));actor.setMemberId(null);
        var guestAssets=new OrderService.CreateRequest("S1",null,null,null,null,withAssets.items(),10,false,null,withAssets.remark(),withAssets.quoteProof());
        assertEquals(3016,assertThrows(BizException.class,()->service.createMini(guestAssets,key)).getCode());noWrites();
    }
    @Test void missingProofIsTerminalButEmptyTamperedKeyAndSelectionAreNot() {
        reject(service.createMini(req(0,false,null,null),key),"QUOTE_REQUIRED");
        assertEquals(ResultCode.PARAM_ERROR.getCode(),assertThrows(BizException.class,()->service.createMini(req(0,false,null,""),key)).getCode());
        var original=signed(req(0,false,null,null));
        assertThrows(BizException.class,()->service.createMini(original,"other-key"));
        var changed=new OrderService.CreateRequest("S1",null,null,null,null,List.of(new OrderService.Line(10L,2)),0,false,null,null,original.quoteProof());
        assertThrows(BizException.class,()->service.createMini(changed,key));
        assertThrows(BizException.class,()->service.createMini(req(0,false,null,original.quoteProof()+"a"),key));
        assertThrows(BizException.class,()->service.createMini(original,null));noWrites();
    }
    @Test void changedDishStateIsExplicitPreflightButCrossShopIsNotTerminal() {
        var original=signed(req(0,false,null,null));dish.setStatus(0);
        var outcome=service.createMini(original,key);reject(outcome,"QUOTE_UNAVAILABLE");
        assertEquals(List.of(new OrderQuoteProof.Affected("DISH","10")),((OrderQuoteProof.Rejected)outcome).affected());
        dish.setShopId(99L);assertThrows(BizException.class,()->service.createMini(original,key));noWrites();
    }
    @Test void couponOwnershipAndAssetWriteErrorsAreNeverWrappedAsTerminal() {
        member();var coupons=dep(CouponService.class);
        when(coupons.evaluate(eq(201L),eq("C1"),anyList())).thenReturn(new CouponService.CouponEval(true,100L,""));
        var original=signed(req(0,false,"C1",null));
        when(coupons.evaluate(eq(201L),eq("C1"),anyList())).thenReturn(new CouponService.CouponEval(false,0,"券已过期"));
        reject(service.createMini(original,key),"QUOTE_UNAVAILABLE");
        when(coupons.evaluate(eq(201L),eq("C1"),anyList())).thenReturn(new CouponService.CouponEval(false,0,"券不属于当前会员"));
        assertThrows(BizException.class,()->service.createMini(original,key));
        when(coupons.evaluate(eq(201L),eq("C1"),anyList())).thenReturn(new CouponService.CouponEval(true,100L,""));
        doThrow(new BizException(ResultCode.COUPON_UNAVAILABLE)).when(coupons).markUsed(eq("C1"),anyString(),eq(100L));
        assertThrows(BizException.class,()->service.createMini(original,key));
        verify(dep(OrderMapper.class),never()).insert(any(Order.class));
    }
    OrderService.CreateRequest skuRequest() {
        var sku=new Sku();sku.setId(30L);sku.setDishId(10L);sku.setStatus(1);sku.setPriceDelta(50L);
        when(dep(SkuMapper.class).selectById(30L)).thenReturn(sku);
        var spec=new DishSpec();spec.setId(40L);spec.setDishId(10L);spec.setStatus(1);spec.setPriceDelta(20L);
        spec.setSpecGroup("口味");spec.setSpecValue("微辣");
        when(dep(DishSpecMapper.class).selectById(40L)).thenReturn(spec);
        return new OrderService.CreateRequest("S1",null,null,null,actor.getMemberId(),
                List.of(new OrderService.Line(10L,30L,List.of(40L),1)),0,false,null,"少辣");
    }
    @Test void skuSpecAndStockUnavailableAreExplicitPreflightWithNoWrites() {
        var original=signed(skuRequest());
        var sku=dep(SkuMapper.class).selectById(30L);sku.setStatus(0);
        reject(service.createMini(original,key),"QUOTE_UNAVAILABLE");sku.setStatus(1);
        var spec=dep(DishSpecMapper.class).selectById(40L);spec.setStatus(0);
        reject(service.createMini(original,key),"QUOTE_UNAVAILABLE");spec.setStatus(1);
        var stock=new SkuStock();stock.setTotalQty(1);stock.setSoldQty(1);
        when(dep(SkuStockMapper.class).selectOne(any())).thenReturn(stock);
        reject(service.createMini(original,key),"QUOTE_UNAVAILABLE");
        sku.setDishId(999L);assertThrows(BizException.class,()->service.createMini(original,key));noWrites();
    }
    @Test void lateStockRaceIsOrdinaryFailureAndSpecTextEscapesWithoutChangingPrice() {
        var input=skuRequest();var spec=dep(DishSpecMapper.class).selectById(40L);spec.setSpecValue("微\"辣\\口味");
        var preview=service.preview(input,key);assertEquals("微\"辣\\口味",preview.quote().items().get(0).specText());
        assertEquals(1070,preview.originAmount());
        var original=new OrderService.CreateRequest("S1",null,null,null,null,input.items(),0,false,null,"少辣",preview.quote().proof());
        doThrow(new BizException(ResultCode.DISH_SOLD_OUT)).when(dep(SkuStockOccupationService.class))
                .occupy(anyLong(),anyLong(),eq(30L),any(),eq(1),anyString());
        assertEquals(ResultCode.DISH_SOLD_OUT.getCode(),assertThrows(BizException.class,()->service.createMini(original,key)).getCode());
        verify(dep(OrderMapper.class),never()).insert(any(Order.class));
    }

    @Test void normalizationMergesOrdersLexicallyAndRejectsOverflowAndInvalidIds() {
        var normalized=OrderQuoteProof.normalize(List.of(new OrderService.Line(2L,null,List.of(2L,10L,2L),1),
                new OrderService.Line(2L,null,List.of(10L,2L),2),new OrderService.Line(10L,1)));
        assertEquals(10L,normalized.get(0).dishId());assertEquals(List.of(10L,2L),normalized.get(1).specIds());assertEquals(3,normalized.get(1).qty());
        assertThrows(BizException.class,()->OrderQuoteProof.normalize(List.of(new OrderService.Line(1L,Integer.MAX_VALUE),new OrderService.Line(1L,1))));
        assertThrows(BizException.class,()->OrderQuoteProof.normalize(List.of(new OrderService.Line(-1L,1))));
        assertThrows(BizException.class,()->service.preview(req(-1,false,null,null),key));
    }
    @Test void noHeaderPreviewIsReadOnlyAndDoesNotNeedSigningConfiguration() {
        ReflectionTestUtils.setField(service,"quoteProof",new OrderQuoteProof("",dep(MemberMapper.class),dep(MiniAppIdResolver.class)));
        assertNull(service.preview(req(0,false,null,null)).quote());noWrites();
        assertEquals(3013,assertThrows(BizException.class,()->service.preview(req(0,false,null,null),key)).getCode());
        assertEquals(3013,assertThrows(BizException.class,()->service.createMini(req(0,false,null,null),key)).getCode());
    }
    @Test void proofBindsAllIdentityContextFieldsAndHasNoExpiry() {
        var context=proofs.context(req(0,false,null,null),3L,4L,5L);
        String selection="a".repeat(64), quote="b".repeat(64);String proof=proofs.sign(context,key,selection,quote);
        assertEquals(quote,proofs.verify(proof,context,key,selection).quoteHash());
        List<OrderQuoteProof.Context> wrong=List.of(
                new OrderQuoteProof.Context("2","wx-test","CUSTOMER","101",null,"S1","3","4","5"),
                new OrderQuoteProof.Context("1","wx-other","CUSTOMER","101",null,"S1","3","4","5"),
                new OrderQuoteProof.Context("1","wx-test","MEMBER","101",null,"S1","3","4","5"),
                new OrderQuoteProof.Context("1","wx-test","CUSTOMER","102",null,"S1","3","4","5"),
                new OrderQuoteProof.Context("1","wx-test","CUSTOMER","101",null,"S2","3","4","5"),
                new OrderQuoteProof.Context("1","wx-test","CUSTOMER","101",null,"S1","6","4","5"),
                new OrderQuoteProof.Context("1","wx-test","CUSTOMER","101",null,"S1","3","6","5"),
                new OrderQuoteProof.Context("1","wx-test","CUSTOMER","101",null,"S1","3","4","6"));
        for(var other:wrong)assertThrows(BizException.class,()->proofs.verify(proof,other,key,selection));
        for(String bad:List.of("q2"+proof.substring(2),proof.substring(0,proof.length()-2)+"AA","x".repeat(4097),"q1.!.!"))
            assertThrows(BizException.class,()->proofs.verify(bad,context,key,selection));
    }
}
