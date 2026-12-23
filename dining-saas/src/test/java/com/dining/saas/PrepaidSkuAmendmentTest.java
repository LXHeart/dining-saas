package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PROD-04 / TC-PREPAID-008..012. Real database and real transaction boundary.
 * Only the unrelated prepay configuration requirement is disabled; payment is not tested here.
 * All expected quantities are explicit business examples, never derived by the stock implementation.
 */
@SpringBootTest(properties = "dining.pay.require-config-on-order=false")
class PrepaidSkuAmendmentTest {
    private static final String MERCHANT_NO = "T_PREPAID_STOCK";
    private static final long SHOP = 8050001L, AREA = 8050002L, TABLE = 8050003L;
    private static final long DISH = 8050010L, SKU_A = 8050011L, SKU_B = 8050012L;
    private static final long STOCK_A = 8050021L, STOCK_B = 8050022L, OPERATOR = 8050030L;
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffOrderService staff;
    @Autowired OrderService orders;
    @Autowired TableService tables;
    private Long merchantId;
    private String sessionNo;
    private LocalDate today;

    @BeforeEach
    void prepare() {
        TenantContext.clear();
        UserContext.clear();
        today = LocalDate.now();
        jdbc.update("INSERT INTO merchant (merchant_no,name,status) VALUES (?,'先付限量回归',1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no=?", Long.class, MERCHANT_NO);
        jdbc.update("INSERT INTO shop (id,merchant_id,name,business_status,status) VALUES (?,?,'限量店',1,1)", SHOP, merchantId);
        jdbc.update("INSERT INTO table_area (id,merchant_id,shop_id,name,status) VALUES (?,?,?,'大厅',1)", AREA, merchantId, SHOP);
        jdbc.update("INSERT INTO dining_table (id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES (?,?,?,?,'QA01',4,'qa-prepaid-stock',0)", TABLE, merchantId, SHOP, AREA);
        jdbc.update("INSERT INTO dish (id,merchant_id,shop_id,name,type,price,status,sold_out) VALUES (?,?,?,'限量菜',1,2000,1,0)", DISH, merchantId, SHOP);
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES (?,?,?,'A',0,1),(?,?,?,'B',500,1)", SKU_A, merchantId, DISH, SKU_B, merchantId, DISH);
        jdbc.update("INSERT INTO sku_stock (id,merchant_id,sku_id,stock_date,total_qty,sold_qty,version) VALUES (?,?,?,?,3,0,0),(?,?,?,?,3,0,0)", STOCK_A, merchantId, SKU_A, today, STOCK_B, merchantId, SKU_B, today);
        login();
        sessionNo = tables.open(new TableService.OpenRequest(TABLE, 2)).sessionNo();
    }

    @AfterEach
    void clean() {
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        if (merchantId == null) return;
        for (String table : List.of("idempotent_record", "idempotent_commit", "local_message",
                "kitchen_order_item", "kitchen_order", "admin_operation_log", "payment_order",
                "order_sku_occupation", "order_payment", "order_discount", "order_item",
                "refund_order_item", "refund_order", "order", "dining_session", "dining_table",
                "table_area", "sku_stock", "sku", "dish", "shop")) {
            jdbc.update("DELETE FROM `" + table + "` WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }

    @Test
    @DisplayName("TC-PREPAID-008: 1→4 exceeds total 3 and leaves all persisted state unchanged")
    void overLimitChangeIsAtomic() {
        var order = create(SKU_A, 1);
        long id = orderId(order.orderNo());
        var before = orderSnapshot(id);
        assertThrows(BizException.class, () -> amend(id, SKU_A, 4));
        assertEquals(before, orderSnapshot(id));
        assertStock(SKU_A, 1);
        assertOccupation(id, SKU_A, 1);
        assertEquals(2000L, sessionTotal());
        assertEquals(0L, countKitchen(id));
    }

    @Test
    @DisplayName("TC-PREPAID-010: switching into sold-out B preserves A and its original item")
    void failedSkuSwitchRestoresEveryLedger() {
        var order = create(SKU_A, 1);
        long id = orderId(order.orderNo());
        jdbc.update("UPDATE sku_stock SET total_qty=0 WHERE id=?", STOCK_B);
        var before = orderSnapshot(id);
        assertThrows(BizException.class, () -> amend(id, SKU_B, 1));
        assertEquals(before, orderSnapshot(id));
        assertStock(SKU_A, 1);
        assertStock(SKU_B, 0);
        assertOccupation(id, SKU_A, 1);
        assertOccupation(id, SKU_B, 0);
        assertEquals(2000L, sessionTotal());
    }

    @Test
    @DisplayName("TC-PREPAID-009: 1→3→2 then cancel conserves sold stock and occupation")
    void increaseDecreaseAndCancelUseCurrentOccupation() {
        var order = create(SKU_A, 1);
        long id = orderId(order.orderNo());
        assertEquals(6000L, amend(id, SKU_A, 3).payAmount());
        assertStock(SKU_A, 3);
        assertOccupation(id, SKU_A, 3);
        assertEquals(4000L, amend(id, SKU_A, 2).payAmount());
        assertStock(SKU_A, 2);
        assertOccupation(id, SKU_A, 2);
        assertEquals(4000L, sessionTotal());
        orders.cancel(order.orderNo());
        assertStock(SKU_A, 0);
        assertOccupation(id, SKU_A, 0);
        assertEquals(0L, sessionTotal());
        assertEquals(3007, assertThrows(BizException.class, () -> orders.cancel(order.orderNo())).getCode());
        assertStock(SKU_A, 0);
    }

    @Test
    @DisplayName("TC-PREPAID-010: successful A→B moves exactly one occupation and reprices independently")
    void successfulSkuSwitchMovesStock() {
        var order = create(SKU_A, 2);
        long id = orderId(order.orderNo());
        assertEquals(2500L, amend(id, SKU_B, 1).payAmount());
        assertStock(SKU_A, 0);
        assertStock(SKU_B, 1);
        assertOccupation(id, SKU_A, 0);
        assertOccupation(id, SKU_B, 1);
        assertEquals(SKU_B, jdbc.queryForObject("SELECT sku_id FROM order_item WHERE order_id=? AND parent_item_id IS NULL", Long.class, id));
        orders.cancel(order.orderNo());
        assertStock(SKU_A, 0);
        assertStock(SKU_B, 0);
    }

    @Test
    @DisplayName("TC-PREPAID-011: two orders compete for the last portion; only one can grow")
    void concurrentAmendmentsCannotOversell() throws Exception {
        var a = create(SKU_A, 1);
        var b = create(SKU_A, 1);
        long aId = orderId(a.orderNo()), bId = orderId(b.orderNo());
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var fa = pool.submit(() -> raceAmend(aId, ready, start));
            var fb = pool.submit(() -> raceAmend(bId, ready, start));
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Both transactions must be ready before release");
            start.countDown();
            int successful = (fa.get(20, TimeUnit.SECONDS) ? 1 : 0) + (fb.get(20, TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, successful, "One remaining portion admits exactly one increment");
            assertStock(SKU_A, 3);
            assertEquals(3L, jdbc.queryForObject("SELECT SUM(qty-refunded_qty) FROM order_sku_occupation WHERE merchant_id=? AND sku_id=?", Long.class, merchantId, SKU_A));
            assertEquals(3L, jdbc.queryForObject("SELECT SUM(qty) FROM order_item WHERE merchant_id=? AND sku_id=? AND parent_item_id IS NULL", Long.class, merchantId, SKU_A));
            assertEquals(6000L, sessionTotal());
        } finally {
            start.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    @DisplayName("AC-PRE-10: identical repeated amendment does not occupy twice")
    void repeatedAmendmentDoesNotDoubleOccupy() {
        var order = create(SKU_A, 1);
        long id = orderId(order.orderNo());
        amend(id, SKU_A, 2);
        amend(id, SKU_A, 2);
        assertStock(SKU_A, 2);
        assertOccupation(id, SKU_A, 2);
        assertEquals(4000L, sessionTotal());
    }

    @Test
    @DisplayName("AC-PRE-11: retained SKU keeps yesterday while a new SKU occupies today")
    void crossDayAmendmentKeepsOccupationDates() {
        var order = create(SKU_A, 1);
        long id = orderId(order.orderNo());
        // Date fixture represents a still-unpaid order opened yesterday. No production clock is mocked.
        jdbc.update("UPDATE sku_stock SET stock_date=? WHERE id=?", today.minusDays(1), STOCK_A);
        jdbc.update("UPDATE order_sku_occupation SET stock_date=? WHERE order_id=?", today.minusDays(1), id);
        jdbc.update("INSERT INTO sku_stock (id,merchant_id,sku_id,stock_date,total_qty,sold_qty,version) VALUES (?,?,?,?,3,0,0)", 8050023L, merchantId, SKU_A, today);
        staff.updateItems(id, new StaffOrderService.UpdateItemsRequest(List.of(
                new StaffOrderService.StaffLine(DISH, SKU_A, 2),
                new StaffOrderService.StaffLine(DISH, SKU_B, 1)), "cross-day"));
        assertEquals(2, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?", Integer.class, STOCK_A));
        assertStock(SKU_A, 0);
        assertStock(SKU_B, 1);
        assertEquals(today.minusDays(1), jdbc.queryForObject("SELECT stock_date FROM order_sku_occupation WHERE order_id=? AND sku_id=?", java.sql.Date.class, id, SKU_A).toLocalDate());
        assertEquals(today, jdbc.queryForObject("SELECT stock_date FROM order_sku_occupation WHERE order_id=? AND sku_id=?", java.sql.Date.class, id, SKU_B).toLocalDate());
        orders.cancel(order.orderNo());
        assertEquals(0, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE id=?", Integer.class, STOCK_A));
        assertStock(SKU_A, 0);
        assertStock(SKU_B, 0);
    }

    private boolean raceAmend(long id, CountDownLatch ready, CountDownLatch start) throws Exception {
        login();
        try {
            ready.countDown();
            if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Race was not released");
            try { amend(id, SKU_A, 2); return true; }
            catch (BizException e) { assertEquals(3002, e.getCode(), "Only stock exhaustion is an expected race rejection"); return false; }
        } finally { TenantContext.clear(); UserContext.clear(); }
    }

    private StaffOrderService.CreateResult create(long sku, int qty) {
        return staff.create(new StaffOrderService.CreateRequest(sessionNo,
                List.of(new StaffOrderService.StaffLine(DISH, sku, qty)), "TC-PREPAID-stock"));
    }
    private StaffOrderService.UpdateItemsResult amend(long id, long sku, int qty) {
        return staff.updateItems(id, new StaffOrderService.UpdateItemsRequest(
                List.of(new StaffOrderService.StaffLine(DISH, sku, qty)), "TC-PREPAID-amend"));
    }
    private long orderId(String no) { return jdbc.queryForObject("SELECT id FROM `order` WHERE merchant_id=? AND order_no=?", Long.class, merchantId, no); }
    private List<Map<String, Object>> orderSnapshot(long id) {
        return jdbc.queryForList("SELECT o.status,o.pay_amount,o.origin_amount,i.id,i.sku_id,i.qty,i.payable_amount FROM `order` o JOIN order_item i ON i.order_id=o.id WHERE o.id=? ORDER BY i.id", id);
    }
    private void assertStock(long sku, int expected) {
        assertEquals(expected, jdbc.queryForObject("SELECT sold_qty FROM sku_stock WHERE merchant_id=? AND sku_id=? AND stock_date=?", Integer.class, merchantId, sku, today));
    }
    private void assertOccupation(long order, long sku, long expected) {
        assertEquals(expected, jdbc.queryForObject("SELECT COALESCE(SUM(qty-refunded_qty),0) FROM order_sku_occupation WHERE merchant_id=? AND order_id=? AND sku_id=?", Long.class, merchantId, order, sku));
    }
    private long sessionTotal() { return jdbc.queryForObject("SELECT total_amount FROM dining_session WHERE merchant_id=? AND session_no=?", Long.class, merchantId, sessionNo); }
    private long countKitchen(long id) { return jdbc.queryForObject("SELECT COUNT(*) FROM kitchen_order WHERE merchant_id=? AND order_id=?", Long.class, merchantId, id); }
    private void login() {
        FixtureActors.admin(jdbc,merchantId,OPERATOR);
    }
}
