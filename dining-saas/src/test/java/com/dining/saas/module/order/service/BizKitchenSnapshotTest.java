package com.dining.saas.module.order.service;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.entitlement.service.EntitlementAdmission;
import com.dining.saas.module.kitchen.entity.*;
import com.dining.saas.module.kitchen.mapper.*;
import com.dining.saas.module.kitchen.service.*;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.mapper.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual producer and query service methods against mapper boundaries; no SQL, HTTP, AOP or payment evidence. */
class BizKitchenSnapshotTest {
    final Map<Class<?>, Object> deps = new HashMap<>();
    final ObjectMapper json = new ObjectMapper();
    final List<OrderItem> storedItems = new ArrayList<>();
    final List<KitchenOrderItem> kitchenItems = new ArrayList<>();
    OrderService orders;
    KitchenService kitchen;
    Order order;
    KitchenOrder ticket;
    ShopScope all = new ShopScope(ShopScope.Mode.ALL, Set.of(), 1);

    @SuppressWarnings("unchecked") <T> T dep(Class<T> type) {
        return (T) deps.computeIfAbsent(type, key -> mock(key));
    }
    <T> T service(Class<T> type) throws Exception {
        var ctor = type.getConstructors()[0];
        return type.cast(ctor.newInstance(Arrays.stream(ctor.getParameterTypes()).map(this::dep).toArray()));
    }
    @BeforeEach void setup() throws Exception {
        TenantContext.setTenantId(7L);
        var actor = new CurrentUser(); actor.setMerchantId(7L); actor.setUserId(9L); actor.setTokenType(TokenType.ADMIN);
        UserContext.set(actor);
        deps.put(ObjectMapper.class, json); deps.put(Clock.class, Clock.system(ZoneId.of("Asia/Shanghai")));
        AtomicLong sequence = new AtomicLong(1000);
        when(dep(IdGenerator.class).nextId()).thenAnswer(call -> sequence.incrementAndGet());
        var permit = mock(EntitlementAdmission.Permit.class);
        when(dep(EntitlementAdmission.class).begin()).thenReturn(permit);
        when(permit.tradingSnapshot(11L)).thenReturn("{}");
        var rule = new PointRuleConfig(); rule.setPointValue(1); rule.setMaxDeductPercent(0);
        when(dep(PointService.class).rule()).thenReturn(rule);
        var session = new DiningSession(); session.setId(12L); session.setMerchantId(7L); session.setShopId(11L);
        session.setTableId(13L); session.setStatus(1); session.setPeopleCount(3);
        when(dep(DiningSessionMapper.class).lockById(12L)).thenReturn(session);
        when(dep(DiningSessionMapper.class).selectById(12L)).thenReturn(session);
        when(dep(DiningSessionMapper.class).selectList(any())).thenReturn(List.of(session));
        var table = new DiningTable(); table.setId(13L); table.setMerchantId(7L); table.setShopId(11L);
        table.setSessionId(12L); table.setTableNo("A01");
        when(dep(DiningTableMapper.class).selectById(13L)).thenReturn(table);
        var shop = new Shop(); shop.setId(11L); shop.setStatus(1); shop.setBusinessStatus(1);
        when(dep(ShopMapper.class).selectById(11L)).thenReturn(shop);
        when(dep(ShopScopeResolver.class).requireWrite("table:operate")).thenReturn(all);
        when(dep(KitchenAccess.class).readScope()).thenReturn(all);
        when(dep(KitchenAccess.class).readScope(any())).thenReturn(all);
        when(dep(KitchenAccess.class).query(any())).thenAnswer(call -> new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<KitchenOrder>());
        when(dep(OrderItemMapper.class).insert(any(OrderItem.class))).thenAnswer(call -> {
            storedItems.add(call.getArgument(0)); return 1;
        });
        when(dep(OrderItemMapper.class).selectList(any())).thenAnswer(call -> List.copyOf(storedItems));
        when(dep(KitchenOrderItemMapper.class).insert(any(KitchenOrderItem.class))).thenAnswer(call -> {
            kitchenItems.add(call.getArgument(0)); return 1;
        });
        when(dep(KitchenOrderItemMapper.class).selectList(any())).thenAnswer(call -> List.copyOf(kitchenItems));
        when(dep(KitchenOrderMapper.class).insert(any(KitchenOrder.class))).thenAnswer(call -> { ticket=call.getArgument(0); return 1; });
        when(dep(KitchenOrderMapper.class).selectList(any())).thenAnswer(call -> ticket == null ? List.of() : List.of(ticket));
        when(dep(KitchenAccess.class).read(anyLong(), any())).thenAnswer(call -> ticket);
        when(dep(OrderMapper.class).insert(any(Order.class))).thenAnswer(call -> { order=call.getArgument(0); return 1; });
        when(dep(OrderMapper.class).selectById(anyLong())).thenAnswer(call -> order);
        when(dep(OrderMapper.class).selectList(any())).thenAnswer(call -> order == null ? List.of() : List.of(order));
        orders=service(OrderService.class);
        kitchen=service(KitchenService.class);
    }
    @AfterEach void clear() { TenantContext.clear(); UserContext.clear(); }

    Dish dish(long id, int type) {
        Dish d=new Dish(); d.setId(id); d.setMerchantId(7L); d.setShopId(11L); d.setName("面");
        d.setPrice(1000L); d.setType(type); d.setStatus(1); d.setSoldOut(0);
        when(dep(DishMapper.class).selectById(id)).thenReturn(d); return d;
    }
    Sku sku(long id, long dishId, String text, long delta) {
        Sku s=new Sku(); s.setId(id); s.setMerchantId(7L); s.setDishId(dishId); s.setSpecSignature(text);
        s.setPriceDelta(delta); s.setStatus(1); when(dep(SkuMapper.class).selectById(id)).thenReturn(s); return s;
    }
    OrderService.CreateRequest request(List<OrderService.Line> lines) {
        return OrderService.CreateRequest.forStaff(11L,13L,12L,null,lines,0L,false,"少辣，不要葱");
    }
    OrderItem original(long id, long dishId, Long parent, int combo, String spec) {
        OrderItem i=new OrderItem(); i.setId(id); i.setMerchantId(7L); i.setOrderId(order.getId());
        i.setDishId(dishId); i.setDishNameSnapshot("面"); i.setParentItemId(parent); i.setIsCombo(combo);
        i.setSpecSnapshotJson(spec); i.setQty(1); i.setSort(storedItems.size()); storedItems.add(i); return i;
    }
    KitchenOrderItem legacy(long id, long pricedId, long dishId, int combo, String spec) {
        KitchenOrderItem i=new KitchenOrderItem(); i.setId(id); i.setMerchantId(7L); i.setKitchenOrderId(ticket.getId());
        i.setOrderItemId(pricedId); i.setDishId(dishId); i.setFromCombo(combo); i.setSpecSnapshotJson(spec);
        kitchenItems.add(i); return i;
    }
    void existing() {
        order=new Order(); order.setId(100L); order.setMerchantId(7L); order.setShopId(11L); order.setSessionId(12L);
        order.setRemark("顾客少辣");
        ticket=new KitchenOrder(); ticket.setId(200L); ticket.setMerchantId(7L); ticket.setShopId(11L); ticket.setOrderId(100L);
        ticket.setCancelRemark("取消原因");
    }
    static String spec(String value) { return "[{\"id\":\"40\",\"group\":\"口味\",\"value\":\""+value+"\"}]"; }

    @Test void createCopiesDistinctSkuAndOptionSnapshotsIntoKitchenWithoutChangingAmounts() throws Exception {
        dish(20L,1); var large=sku(30L,20L,"大\"份",200); sku(31L,20L,"小份",0);
        var option=new DishSpec(); option.setId(40L); option.setDishId(20L); option.setStatus(1);
        option.setSpecGroup("口味"); option.setSpecValue("微辣"); option.setPriceDelta(50L);
        when(dep(DishSpecMapper.class).selectById(40L)).thenReturn(option);
        var result=orders.create(request(List.of(new OrderService.Line(20L,30L,List.of(40L),1),new OrderService.Line(20L,31L,List.of(),1))));
        assertEquals(2250L,result.getPayAmount()); assertEquals(2,storedItems.size());
        var first=json.readTree(storedItems.get(0).getSpecSnapshotJson());
        assertEquals("SKU",first.get(0).path("kind").asText()); assertEquals("30",first.get(0).path("id").asText());
        assertEquals("大\"份",first.get(0).path("value").asText()); assertEquals("微辣",first.get(1).path("value").asText());
        assertEquals("小份",json.readTree(storedItems.get(1).getSpecSnapshotJson()).get(0).path("value").asText());
        kitchen.push(result.getId()); assertEquals(2,kitchenItems.size());
        for(int i=0;i<2;i++) assertEquals(storedItems.get(i).getSpecSnapshotJson(),kitchenItems.get(i).getSpecSnapshotJson());
        large.setSpecSignature("已改名"); option.setSpecValue("已改辣度");
        assertEquals("大\"份",json.readTree(kitchen.snapshot(ticket.getId()).items().get(0).getSpecSnapshotJson()).get(0).path("value").asText());
        assertEquals("少辣，不要葱",ticket.getCustomerRemark());
    }

    @Test void standardSkuIsExplicitAtCreationButNotInventedForLegacyRows() throws Exception {
        dish(20L,1); sku(30L,20L,"",0);
        orders.create(request(List.of(new OrderService.Line(20L,30L,List.of(),1))));
        assertEquals("标准份",json.readTree(storedItems.get(0).getSpecSnapshotJson()).get(0).path("value").asText());
        existing(); storedItems.clear(); original(101L,20L,null,0,null); legacy(201L,101L,20L,0,null);
        assertNull(kitchen.items(200L).get(0).getSpecSnapshotJson());
    }

    @Test void staffReplacementSnapshotsTheSameAuthorizedSkuUsedForPricing() throws Exception {
        existing(); order.setOrderNo("O100"); order.setStatus(0); order.setPayAmount(1000L);
        dish(20L,1); sku(30L,20L,"大份",200);
        when(dep(SessionOrderLock.class).lock("O100")).thenReturn(order);
        when(dep(OrderMapper.class).lockByOrderNo("O100")).thenReturn(order);
        when(dep(OrderMapper.class).casTouchPending(100L)).thenReturn(1);
        deps.put(OrderService.class,orders);
        StaffOrderService staff=service(StaffOrderService.class);
        staff.updateItems(100L,new StaffOrderService.UpdateItemsRequest(List.of(new StaffOrderService.StaffLine(20L,30L,2)),"不要香菜"));
        assertEquals(1,storedItems.size()); assertEquals(1200L,storedItems.get(0).getUnitPrice());
        assertEquals("大份",json.readTree(storedItems.get(0).getSpecSnapshotJson()).get(0).path("value").asText());
        verify(dep(SkuMapper.class),times(1)).selectById(30L);
        var capture=ArgumentCaptor.forClass(Order.class); verify(dep(OrderMapper.class)).updateById(capture.capture());
        assertEquals("不要香菜",capture.getValue().getRemark()); assertEquals(2400L,capture.getValue().getPayAmount());
    }

    @Test void comboPushUsesPreparationChildWhileKeepingRefundPricedParent() {
        existing(); original(101L,99L,null,1,spec("父规格")); original(102L,20L,101L,0,spec("子规格"));
        kitchen.push(100L);
        assertEquals(1,kitchenItems.size()); assertEquals(101L,kitchenItems.get(0).getOrderItemId());
        assertEquals(spec("子规格"),kitchenItems.get(0).getSpecSnapshotJson());
    }

    @Test void legacyOrdinaryOnlyRestoresMatchingOriginalAndNeverOverwritesStoredSnapshot() {
        existing(); original(101L,20L,null,0,spec("旧规格"));
        var restored=legacy(201L,101L,20L,0,null); var kept=legacy(202L,101L,20L,0,spec("票已保存"));
        var wrongDish=legacy(203L,101L,21L,0,null);
        kitchen.items(200L);
        assertEquals(spec("旧规格"),restored.getSpecSnapshotJson()); assertEquals(spec("票已保存"),kept.getSpecSnapshotJson());
        assertNull(wrongDish.getSpecSnapshotJson());
        verify(dep(KitchenOrderItemMapper.class),never()).updateById(any(KitchenOrderItem.class));
        verifyNoInteractions(dep(SkuMapper.class),dep(DishMapper.class));
    }

    @Test void legacyComboRestoresOnlyUniqueChildAndNeverBorrowsParent() {
        existing(); original(101L,99L,null,1,spec("父规格")); original(102L,20L,101L,0,spec("子规格"));
        var row=legacy(201L,101L,20L,1,null); kitchen.items(200L); assertEquals(spec("子规格"),row.getSpecSnapshotJson());
        row.setSpecSnapshotJson(null); original(103L,20L,101L,0,spec("另一子规格"));
        kitchen.items(200L); assertNull(row.getSpecSnapshotJson());
        storedItems.removeIf(i->i.getParentItemId()!=null); kitchen.items(200L); assertNull(row.getSpecSnapshotJson());
    }

    @Test void pendingCompensationAndSnapshotUseSameCustomerRemarkAndNoPrivateOrderFields() {
        existing(); order.setMemberId(888L); order.setPayAmount(9900L);
        assertEquals("顾客少辣",kitchen.pendingList().get(0).getCustomerRemark()); ticket.setCustomerRemark(null);
        assertEquals("顾客少辣",kitchen.compensate(LocalDateTime.now()).get(0).getCustomerRemark()); ticket.setCustomerRemark(null);
        var snapshot=kitchen.snapshot(200L); assertEquals("顾客少辣",snapshot.ticket().getCustomerRemark());
        assertEquals("取消原因",snapshot.ticket().getCancelRemark()); assertEquals(3,snapshot.ticket().getPax());
        var view=json.valueToTree(snapshot.ticket()); assertFalse(view.has("memberId")); assertFalse(view.has("payAmount"));
    }

    @Test void wrongMerchantOrShopNeverProjectsRemarkOrForeignLegacySnapshot() {
        existing(); order.setMerchantId(8L); assertThrows(BizException.class,()->kitchen.pendingList());
        order.setMerchantId(7L); order.setShopId(22L); assertThrows(BizException.class,()->kitchen.compensate(null));
        order.setShopId(11L); var foreign=original(101L,20L,null,0,spec("外租户")); foreign.setMerchantId(8L);
        var row=legacy(201L,101L,20L,0,null); kitchen.items(200L); assertNull(row.getSpecSnapshotJson());
    }

    @Test void scopeDenialStopsBeforeItemAndOriginalReads() {
        existing(); when(dep(KitchenAccess.class).read(200L,all)).thenThrow(KitchenAccess.denied());
        assertThrows(BizException.class,()->kitchen.items(200L));
        verifyNoInteractions(dep(OrderItemMapper.class),dep(KitchenOrderItemMapper.class));
    }

    @Test void miniQuoteBindsSkuDisplayTextAndPersistsOnlyReconfirmedChoice() throws Exception {
        dish(20L,1); var selected=sku(30L,20L,"大份",200);
        var actor=UserContext.get(); actor.setTokenType(TokenType.CUSTOMER); actor.setAppid("wx-biz-test");
        var apps=dep(com.dining.saas.module.mini.service.MiniAppIdResolver.class);
        var app=new com.dining.saas.module.mini.entity.MerchantMiniapp(); app.setMerchantId(7L); app.setAppid("wx-biz-test");
        when(apps.requireAuthorizedByAppid("wx-biz-test")).thenReturn(app);
        var secret=Base64.getEncoder().encodeToString("biz-snapshot-only-0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        deps.put(OrderQuoteProof.class,new OrderQuoteProof(secret,dep(MemberMapper.class),apps));
        orders=service(OrderService.class);
        var session=dep(DiningSessionMapper.class).selectById(12L);
        when(dep(DiningSessionMapper.class).lockBySessionNo("S1")).thenReturn(session);
        var req=new OrderService.CreateRequest("S1",null,null,null,null,
                List.of(new OrderService.Line(20L,30L,List.of(),1)),0,false,null,"少辣");
        var quote=orders.preview(req,"biz-quote-1").quote();
        assertEquals("大份",quote.items().get(0).specText());
        selected.setSpecSignature("大份改名");
        var old=new OrderService.CreateRequest("S1",null,null,null,null,req.items(),0,false,null,req.remark(),quote.proof());
        assertEquals("QUOTE_CHANGED",assertInstanceOf(OrderQuoteProof.Rejected.class,orders.createMini(old,"biz-quote-1")).reason());
        assertTrue(storedItems.isEmpty());
        var latest=orders.preview(req,"biz-quote-2").quote();
        var confirmed=new OrderService.CreateRequest("S1",null,null,null,null,req.items(),0,false,null,req.remark(),latest.proof());
        assertInstanceOf(Order.class,orders.createMini(confirmed,"biz-quote-2"));
        assertEquals("大份改名",json.readTree(storedItems.get(0).getSpecSnapshotJson()).get(0).path("value").asText());
    }
}
