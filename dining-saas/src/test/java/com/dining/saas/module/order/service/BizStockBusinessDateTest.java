package com.dining.saas.module.order.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.controller.SkuController;
import com.dining.saas.module.dish.entity.SkuStock;
import com.dining.saas.module.dish.mapper.SkuStockMapper;
import com.dining.saas.module.dish.service.SkuStockService;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderSkuOccupation;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.security.TokenType;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Public production consumers under fixed/stepping clocks; mapper results are controlled, no SQL or network. */
class BizStockBusinessDateTest {
    private static final Instant FIXED = Instant.parse("2026-12-03T16:30:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);
    private final TimeZone originalZone = TimeZone.getDefault();
    private final Cr02SkuChainTest fixture = new Cr02SkuChainTest();
    private SkuStockMapper stocks;
    private OrderSkuOccupationMapper occupations;
    private SkuStockOccupationService inventory;
    private final List<LocalDate> readDays = new ArrayList<>();
    private final List<OrderSkuOccupation> inserted = new ArrayList<>();
    private final AtomicInteger successfulSells = new AtomicInteger();

    @AfterEach void cleanup() { TimeZone.setDefault(originalZone); fixture.clear(); }

    private void setup(String zone, Clock clock) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        fixture.setup();
        fixture.skuSetup();
        var builder = new MapperBuilderAssistant(new MybatisConfiguration(), "biz-stock-date");
        for (Class<?> type : List.of(SkuStock.class, OrderSkuOccupation.class)) TableInfoHelper.initTableInfo(builder, type);
        stocks = fixture.dep(SkuStockMapper.class); occupations = fixture.dep(OrderSkuOccupationMapper.class);
        inventory = new SkuStockOccupationService(stocks, occupations, fixture.dep(IdGenerator.class), fixture.dep(OrderMapper.class), clock);
        ReflectionTestUtils.setField(fixture.service, "businessClock", clock);
        ReflectionTestUtils.setField(fixture.service, "skuStockOccupation", inventory);
        when(occupations.insert(any(OrderSkuOccupation.class))).thenAnswer(call -> { inserted.add(call.getArgument(0)); return 1; });
        var session = fixture.dep(DiningSessionMapper.class).lockBySessionNo("S1");
        when(fixture.dep(DiningSessionMapper.class).lockById(3L)).thenReturn(session);
    }

    private void stockOn(LocalDate day, int total, boolean staleReads) {
        when(stocks.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<SkuStock> query = call.getArgument(0); query.getSqlSegment();
            LocalDate selected = query.getParamNameValuePairs().values().stream()
                    .filter(LocalDate.class::isInstance).map(LocalDate.class::cast).findFirst().orElseThrow();
            readDays.add(selected);
            if (!selected.equals(day)) return null; // Prior day deliberately has no limit row.
            var row = new SkuStock(); row.setStockDate(day); row.setTotalQty(total);
            row.setSoldQty(staleReads ? 0 : successfulSells.get()); return row;
        });
        when(stocks.sell(anyLong(), any(), anyInt())).thenAnswer(call -> {
            assertEquals(day, call.getArgument(1));
            int quantity = call.getArgument(2);
            if (successfulSells.get() + quantity > total) return 0;
            successfulSells.addAndGet(quantity); return 1;
        });
    }

    private void noBusinessWrites() {
        verify(fixture.dep(OrderMapper.class), never()).insert(any(Order.class));
        verify(occupations, never()).insert(any(OrderSkuOccupation.class));
        verify(fixture.dep(StoredAccountMapper.class), never()).freeze(anyLong(), anyLong(), anyLong(), anyLong());
        verify(fixture.dep(CouponService.class), never()).markUsed(any(), any(), anyLong());
        verify(fixture.dep(PointService.class), never()).useForOrder(any(), any(), anyLong());
        assertEquals(0, successfulSells.get());
    }

    private OrderService.CreateRequest skuRequest() {
        return new OrderService.CreateRequest("S1", null, null, null, null,
                List.of(new OrderService.Line(10L, 30L, List.of(), 1)), 0, false, null, "少辣");
    }

    @ParameterizedTest @ValueSource(strings = {"UTC", "Asia/Shanghai"})
    void miniPreflightRejectsShanghaiZeroWithPriorUtcDayUnconfigured(String zone) throws Exception {
        var clock = new StepClock(FIXED, FIXED);
        setup(zone, clock); stockOn(TODAY, 0, false);
        var request = fixture.signed(skuRequest());
        var rejected = assertInstanceOf(OrderQuoteProof.Rejected.class, fixture.service.createMini(request, fixture.key));
        assertEquals("QUOTE_UNAVAILABLE", rejected.reason());
        assertEquals(List.of(new OrderQuoteProof.Affected("SKU", "30")), rejected.affected());
        assertEquals(1, clock.reads.get()); assertEquals(List.of(TODAY), readDays);
        verify(stocks, never()).sell(anyLong(), any(), anyInt()); noBusinessWrites();
    }

    @ParameterizedTest @ValueSource(strings = {"UTC", "Asia/Shanghai"})
    void directAndStaffCreationRejectShanghaiZeroBeforeOrderOrAssetWrites(String zone) throws Exception {
        var clock = new StepClock(FIXED, FIXED);
        setup(zone, clock); stockOn(TODAY, 0, false);
        var input = skuRequest();
        assertEquals(ResultCode.DISH_SOLD_OUT.getCode(), assertThrows(BizException.class, () -> fixture.service.create(input)).getCode());
        fixture.actor.setTokenType(TokenType.ADMIN);
        var staff = OrderService.CreateRequest.forStaff(4L, 5L, 3L, null, input.items(), 0, false, null);
        assertEquals(ResultCode.DISH_SOLD_OUT.getCode(), assertThrows(BizException.class, () -> fixture.service.create(staff)).getCode());
        assertEquals(2, clock.reads.get()); assertEquals(List.of(TODAY, TODAY), readDays);
        verify(stocks, times(2)).sell(30L, TODAY, 1); noBusinessWrites();
    }

    @ParameterizedTest @ValueSource(strings = {"UTC", "Asia/Shanghai"})
    void finalConditionalRejectionWinsEvenWhenSecondPreflightReadIsStale(String zone) throws Exception {
        setup(zone, Clock.fixed(FIXED, ZoneOffset.UTC)); stockOn(TODAY, 1, true);
        var request = fixture.signed(skuRequest());
        assertInstanceOf(Order.class, fixture.service.createMini(request, fixture.key));
        assertEquals(ResultCode.DISH_SOLD_OUT.getCode(), assertThrows(BizException.class,
                () -> fixture.service.createMini(request, fixture.key)).getCode());
        assertEquals(1, successfulSells.get()); assertEquals(1, inserted.size());
        assertEquals(TODAY, inserted.get(0).getStockDate());
        verify(fixture.dep(OrderMapper.class), times(1)).insert(any(Order.class));
        verify(stocks, times(2)).sell(30L, TODAY, 1);
        assertEquals(List.of(TODAY, TODAY, TODAY, TODAY), readDays);
    }

    @Test void oneMiniSubmissionSamplesClockOnceAcrossShanghaiMidnight() throws Exception {
        var clock = new StepClock(Instant.parse("2026-12-03T15:59:59Z"), Instant.parse("2026-12-03T16:00:01Z"));
        setup("UTC", clock); var yesterday = LocalDate.of(2026, 12, 3); stockOn(yesterday, 1, false);
        var request = fixture.signed(skuRequest());
        assertInstanceOf(Order.class, fixture.service.createMini(request, fixture.key));
        assertEquals(1, clock.reads.get()); assertEquals(List.of(yesterday, yesterday), readDays);
        assertEquals(yesterday, inserted.get(0).getStockDate());
    }

    @Test void staffCreationSamplesOnceAndDoesNotUseHostDate() throws Exception {
        var clock = new StepClock(Instant.parse("2026-12-03T15:59:59Z"), FIXED);
        setup("UTC", clock); var yesterday = LocalDate.of(2026, 12, 3); stockOn(yesterday, 1, false);
        var input = skuRequest(); fixture.actor.setTokenType(TokenType.ADMIN);
        assertInstanceOf(Order.class, fixture.service.create(OrderService.CreateRequest.forStaff(4L, 5L, 3L, null, input.items(), 0, false, null)));
        assertEquals(1, clock.reads.get()); assertEquals(List.of(yesterday), readDays);
        assertEquals(yesterday, inserted.get(0).getStockDate());
    }

    @ParameterizedTest @ValueSource(strings = {"2026-12-03T23:59:59Z", "2026-12-04T00:00:01Z"})
    void crossingUtcMidnightKeepsSameShanghaiDay(String instant) throws Exception {
        setup("UTC", Clock.fixed(Instant.parse(instant), ZoneId.of("America/Los_Angeles")));
        stockOn(TODAY, 1, false);
        assertInstanceOf(Order.class, fixture.service.create(skuRequest()));
        assertEquals(List.of(TODAY), readDays); assertEquals(TODAY, inserted.get(0).getStockDate());
    }

    @ParameterizedTest @ValueSource(strings = {"UTC", "Asia/Shanghai"})
    void controllerDefaultsUseInjectedShanghaiDayAndExplicitDaySkipsClock(String zone) throws Exception {
        setup(zone, Clock.fixed(FIXED, ZoneOffset.UTC));
        var service = mock(SkuStockService.class); var clock = new StepClock(FIXED, FIXED);
        var controller = new SkuController(service, clock);
        controller.stock(30L, null); controller.setStock(30L, null, new SkuController.StockRequest(0, null));
        verify(service).view(30L, TODAY); verify(service).setTotal(30L, TODAY, 0, null); assertEquals(2, clock.reads.get());
        var explicit = LocalDate.of(2026, 12, 3);
        controller.stock(30L, explicit); controller.setStock(30L, explicit, new SkuController.StockRequest(1, 0));
        verify(service).view(30L, explicit); verify(service).setTotal(30L, explicit, 1, 0); assertEquals(2, clock.reads.get());
    }

    @Test void pendingEditKeepsOriginalDateAndSamplesNewSkusOnce() throws Exception {
        var clock = new StepClock(FIXED, Instant.parse("2026-12-04T16:30:00Z"));
        setup("UTC", clock); stockOn(TODAY, 5, false);
        var old = originalOccupation(); when(occupations.selectList(any())).thenReturn(List.of(old));
        when(stocks.restock(30L, LocalDate.of(2026, 12, 3), 1)).thenReturn(1);
        inventory.replacePending(1L, 601L, Map.of(30L, 1, 31L, 1, 32L, 1));
        verify(stocks).restock(30L, LocalDate.of(2026, 12, 3), 1);
        assertEquals(1, clock.reads.get()); assertEquals(List.of(TODAY, TODAY), readDays);
        assertEquals(List.of(31L, 32L), inserted.stream().map(OrderSkuOccupation::getSkuId).toList());
        assertTrue(inserted.stream().allMatch(row -> TODAY.equals(row.getStockDate())));
        assertEquals(LocalDate.of(2026, 12, 3), old.getStockDate());
    }

    @Test void cancelAndReconcileReturnToOriginalDateWithoutSamplingCurrentClock() throws Exception {
        var clock = new StepClock(FIXED, FIXED); setup("UTC", clock);
        var old = originalOccupation(); when(occupations.selectList(any())).thenReturn(List.of(old));
        when(occupations.setReleaseTarget(700L, 0, 2)).thenReturn(1);
        var order = new Order(); order.setId(601L); order.setMerchantId(1L);
        when(fixture.dep(OrderMapper.class).lockById(601L)).thenReturn(order);
        when(stocks.restock(30L, LocalDate.of(2026, 12, 3), 2)).thenReturn(1);
        when(occupations.setRestored(700L, 0, 2)).thenAnswer(call -> { old.setRefundedQty(2); return 1; });
        inventory.releaseOnCancel(601L);
        assertEquals(new SkuStockOccupationService.ReleaseResult(2, 2, 0), inventory.reconcileOccupation(601L));
        inventory.reconcileOccupation(601L);
        verify(stocks, times(1)).restock(30L, LocalDate.of(2026, 12, 3), 2);
        assertEquals(0, clock.reads.get()); assertEquals(LocalDate.of(2026, 12, 3), old.getStockDate());
    }

    private OrderSkuOccupation originalOccupation() {
        var row = new OrderSkuOccupation(); row.setId(700L); row.setOrderId(601L); row.setMerchantId(1L);
        row.setSkuId(30L); row.setStockDate(LocalDate.of(2026, 12, 3)); row.setQty(2); row.setRefundedQty(0); row.setReleaseTargetQty(0);
        return row;
    }

    private static final class StepClock extends Clock {
        final AtomicInteger reads;
        private final Instant first, next;
        private final ZoneId zone;
        StepClock(Instant first, Instant next) { this(first, next, ZoneOffset.UTC, new AtomicInteger()); }
        private StepClock(Instant first, Instant next, ZoneId zone, AtomicInteger reads) {
            this.first = first; this.next = next; this.zone = zone; this.reads = reads;
        }
        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new StepClock(first, next, zone, reads); }
        @Override public Instant instant() { return reads.getAndIncrement() == 0 ? first : next; }
    }
}
