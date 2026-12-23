package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.store.service.TableSessionService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 桌台会话（M12 扫码开台 / M13 会话查询）—— 验证四件最容易做错的事：
 *
 * <ol>
 *   <li><b>并发开台只出一个会话</b>：同桌两人同时扫空桌码，必须复用同一会话；</li>
 *   <li><b>重复扫码幂等</b>：同桌加菜回来拿到的是同一个 sessionNo，不重复开台；</li>
 *   <li><b>停用/待清理/别家桌码一律拒绝</b>（租户条件 + 状态机）；</li>
 *   <li><b>M13 已消费口径</b>：用餐中按订单实时汇总（含未支付、剔除已取消），
 *       已结账返回定格值。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("桌台会话（扫码开台 / 并发防护 / 会话汇总）")
class TableSessionFlowTest {

    private static final String MERCHANT_NO = "T0060";
    /** 别家商户：号段避开其他测试（MiniAuthFlowTest 占了 T0061） */
    private static final String OTHER_MERCHANT_NO = "T0D21";

    private static final long SHOP = 86001L;
    private static final long AREA = 86011L;
    private static final long TABLE_OK = 86101L;       // A01 空闲
    private static final long TABLE_DISABLED = 86102L; // B02 停用
    private static final long TABLE_CLEANING = 86103L; // C03 待清理
    private static final long TABLE_OTHER = 86104L;    // 别家商户的桌
    private static final long TABLE_CONCURRENT = 86105L;

    private static final long SESSION_CLOSED = 86201L; // 预置的已结账会话
    private static final long ORDER_1 = 86301L;
    private static final long ORDER_2 = 86302L;
    private static final long ORDER_3 = 86303L;
    private static final long ITEM_1 = 86401L;
    private static final long ITEM_2 = 86402L;
    private static final long ITEM_3 = 86403L;
    private static final long ITEM_4 = 86404L;

    /** 会话号：S + yyyyMMdd + 3 位及以上数字 */
    private static final Pattern SESSION_NO = Pattern.compile("^S\\d{11,}$");

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TableSessionService tableSessionService;
    @Autowired
    private DiningTableMapper tableMapper;
    @Autowired
    private DiningSessionMapper sessionMapper;

    private Long merchantId;
    private Long otherMerchantId;

    private void setMemberPrincipal() {
        var u=new com.dining.saas.security.CurrentUser();u.setUserId(86999L);
        u.setMerchantId(merchantId);u.setTokenType(com.dining.saas.security.TokenType.MEMBER);u.setTokenVersion(0);
        com.dining.saas.security.UserContext.set(u);
    }

    @Autowired org.springframework.transaction.PlatformTransactionManager lifecycleTxManager;
    @BeforeEach
    void setUp() {
        com.dining.saas.security.UserContext.clear();
        TenantContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no IN ('" + MERCHANT_NO + "', '" + OTHER_MERCHANT_NO + "')");
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '桌台测试商户', 1)", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '桌台测试商户乙', 1)", OTHER_MERCHANT_NO);
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc,merchantId);
        jdbc.update("INSERT INTO member(id,merchant_id,openid,nickname,status) VALUES(86999,?,'table-session-fixture','Member',1)",merchantId);
        otherMerchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + OTHER_MERCHANT_NO + "'", Long.class);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, status) VALUES (?,?,?,1)", SHOP, merchantId, "桌台测试店");

        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status) VALUES (?,?,?,?,0,1)",
                AREA, merchantId, SHOP, "大厅");

        insertTable(TABLE_OK, merchantId, "A01", "qt-bind-a01", 0);
        insertTable(TABLE_DISABLED, merchantId, "B02", "qt-bind-b02", 3);
        insertTable(TABLE_CLEANING, merchantId, "C03", "qt-bind-c03", 2);
        insertTable(TABLE_OTHER, otherMerchantId, "X01", "qt-bind-other", 0);
        insertTable(TABLE_CONCURRENT, merchantId, "D04", "qt-bind-d04", 0);

        // 预置一个已结账会话（M13 定格口径）+ 三张订单：已支付 / 未支付 / 已取消
        // total_amount 定格 7777：与订单实时汇总（8300）刻意不同，用于断言「已结账看定格值」
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, people_count,"
                        + " status, total_amount, opened_at, closed_at) VALUES (?,?,?,?,?,2,2,7777,?,?)",
                SESSION_CLOSED, merchantId, SHOP, TABLE_CLEANING, "S20990101999",
                LocalDateTime.now().minusHours(3), LocalDateTime.now().minusMinutes(30));

        insertOrder(ORDER_1, 1, 6700L, LocalDateTime.now().minusMinutes(40));  // 已支付
        insertOrder(ORDER_2, 0, 1600L, LocalDateTime.now().minusMinutes(20));  // 未支付（仍计入已消费）
        insertOrder(ORDER_3, 4, 900L, LocalDateTime.now().minusMinutes(10));   // 已取消（不计入）

        insertItem(ITEM_1, ORDER_1, "招牌红烧肉", 1, 4800L, 4500L, 0);
        insertItem(ITEM_2, ORDER_1, "双人套餐", 1, 8800L, 8800L, 1);   // 套餐父行
        insertItem(ITEM_3, ORDER_1, "白米饭", 2, 0L, 0L, 2);           // 套餐子行
        insertItem(ITEM_4, ORDER_2, "酸梅汤", 2, 800L, 1600L, 0);

        jdbc.update("UPDATE `order` SET member_id=86999 WHERE merchant_id=?",merchantId);
        jdbc.update("INSERT INTO dining_session_participant (id,merchant_id,session_id,principal_type,principal_id) VALUES (86998,?,?,'MEMBER',86999)",merchantId,SESSION_CLOSED);
        FixtureShopOpening.opened(jdbc,lifecycleTxManager,merchantId,SHOP,86980L);
        FixtureShopCalendar.set(jdbc,lifecycleTxManager,merchantId,SHOP,FixtureShopCalendar.allDay());
        TenantContext.setTenantId(merchantId);
        setMemberPrincipal();
    }

    @AfterEach
    void tearDown() {
        FixtureShopCalendar.cleanup(jdbc,merchantId);FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM member WHERE id=86999 AND merchant_id=?",merchantId);
        com.dining.saas.security.UserContext.clear();
        TenantContext.clear();
        Long[] merchants = {merchantId, otherMerchantId};
        for (Long m : merchants) {
            if (m == null) {
                continue;
            }
            jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM dining_session_participant WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM table_area WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM shop WHERE merchant_id = ?", m);
        }
        jdbc.execute("DELETE FROM merchant WHERE merchant_no IN ('" + MERCHANT_NO + "', '" + OTHER_MERCHANT_NO + "')");
        com.dining.saas.security.UserContext.clear();
        TenantContext.clear();
    }

    /* ==================== M12 开台 ==================== */

    @Test
    @DisplayName("首次扫码开台：建会话、占用桌台、peopleCount 为空")
    void firstBindOpensSession() {
        TableSessionService.BindVO vo = tableSessionService.bind("qt-bind-a01");

        assertTrue(vo.isNew());
        assertTrue(SESSION_NO.matcher(vo.sessionNo()).matches(),
                "会话号应为 S+日期+序号，实际=" + vo.sessionNo());
        assertEquals("A01", vo.tableNo());
        assertEquals("大厅", vo.areaName());
        assertEquals(4, vo.seats());
        assertNull(vo.peopleCount(), "扫码开台未填人数，应为 null");
        assertEquals(0L, vo.totalAmount());
        assertEquals(1, vo.status());
        assertTrue(vo.openedAt() > 0, "openedAt 应为毫秒时间戳");

        DiningTable t = tableMapper.selectById(TABLE_OK);
        assertEquals(1, t.getStatus(), "桌台应置「用餐中」");
        assertNotNull(t.getSessionId());
        DiningSession s = sessionMapper.selectById(t.getSessionId());
        assertEquals(vo.sessionNo(), s.getSessionNo());
        assertEquals(SHOP, s.getShopId());
    }

    @Test
    @DisplayName("同桌重复扫码：返回同一会话，不重复开台（加菜场景）")
    void rebindReusesSession() {
        TableSessionService.BindVO first = tableSessionService.bind("qt-bind-a01");
        TableSessionService.BindVO second = tableSessionService.bind("qt-bind-a01");

        assertEquals(first.sessionNo(), second.sessionNo());
        assertFalse(second.isNew());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM dining_session WHERE table_id = ?", Long.class, TABLE_OK));
    }

    @Test
    @DisplayName("无效桌码 / 停用 / 待清理 / 别家商户的桌码，一律 3000")
    void invalidTokensRejected() {
        assertEquals(3000, bindReject("qt-not-exist").getCode());
        assertEquals(3000, bindReject("qt-bind-b02").getCode());
        assertEquals(3000, bindReject("qt-bind-c03").getCode());
        // 别家商户的桌码：租户拦截器过滤后等同不存在
        assertEquals(3000, bindReject("qt-bind-other").getCode());

        BizException e = assertThrows(BizException.class,
                () -> tableSessionService.bind(null));
        assertEquals(1001, e.getCode(), "缺少 qrToken 返回 1001");
    }

    @Test
    @DisplayName("并发开台：同桌两人同时扫码只出一个会话，另一方复用")
    void concurrentBindOpensSingleSession() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            CompletableFuture<TableSessionService.BindVO> a = CompletableFuture.supplyAsync(
                    () -> bindInThread("qt-bind-d04", start), pool);
            CompletableFuture<TableSessionService.BindVO> b = CompletableFuture.supplyAsync(
                    () -> bindInThread("qt-bind-d04", start), pool);

            start.countDown();
            TableSessionService.BindVO va = a.join();
            TableSessionService.BindVO vb = b.join();

            assertEquals(va.sessionNo(), vb.sessionNo(), "两人必须拿到同一个会话");
            assertTrue(va.isNew() ^ vb.isNew(), "恰好一人开台（isNew=true），另一人复用（isNew=false）");
            assertEquals(1L, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM dining_session WHERE table_id = ?", Long.class, TABLE_CONCURRENT),
                    "并发开台绝不允许出现两个会话");
        } finally {
            pool.shutdownNow();
        }
    }

    /* ==================== M13 会话查询 ==================== */

    @Test
    @DisplayName("会话查询：订单按时间升序、明细齐全、已消费含未支付剔除已取消")
    void sessionSummary() {
        TableSessionService.SessionVO vo = tableSessionService.session("S20990101999");

        assertEquals("S20990101999", vo.sessionNo());
        assertEquals("C03", vo.tableNo());
        assertEquals(2, vo.peopleCount());
        assertEquals(2, vo.status());
        assertEquals(8300L, vo.totalAmount(), "关闭会话也只能返回本人订单合计，不能泄露全桌定格额");
        assertNotNull(vo.closedAt());

        assertEquals(3, vo.orders().size());
        assertEquals("O86301", vo.orders().get(0).orderNo(), "按下单时间升序");
        assertEquals("O86302", vo.orders().get(1).orderNo());
        assertEquals("O86303", vo.orders().get(2).orderNo());

        // 明细：套餐父行 + 子行都按 order_item 口径透出
        assertEquals(3, vo.orders().get(0).items().size());
        assertEquals("招牌红烧肉", vo.orders().get(0).items().get(0).dishName());
        assertEquals(4500L, vo.orders().get(0).items().get(0).payableAmount());
        assertEquals("双人套餐", vo.orders().get(0).items().get(1).dishName());
        assertEquals("白米饭", vo.orders().get(0).items().get(2).dishName());
    }

    @Test
    @DisplayName("用餐中会话的已消费按订单实时汇总（含未支付、剔除已取消）")
    void openSessionConsumedFromOrders() {
        TableSessionService.BindVO opened = tableSessionService.bind("qt-bind-a01");
        DiningSession s = sessionMapper.selectById(
                tableMapper.selectById(TABLE_OK).getSessionId());

        // 把预置订单挂到新开的会话上（6700 已支付 + 1600 未支付 - 900 已取消）
        jdbc.update("UPDATE `order` SET session_id = ?, table_id = ? WHERE merchant_id = ?",
                s.getId(), TABLE_OK, merchantId);

        TableSessionService.SessionVO vo = tableSessionService.session(opened.sessionNo());
        assertEquals(8300L, vo.totalAmount(), "6700 + 1600，已取消的 900 不计入");
        assertEquals(3, vo.orders().size());
        assertNull(vo.closedAt());
    }

    @Test
    @DisplayName("查不到的会话号（含别家商户的）返回 3000")
    void unknownSessionRejected() {
        BizException e = assertThrows(BizException.class,
                () -> tableSessionService.session("S20990101888"));
        assertEquals(3000, e.getCode());
    }

    /* ==================== helpers ==================== */

    private void insertTable(Long id, Long merchant, String tableNo, String qrToken, int status) {
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no, seats,"
                        + " qr_token, status) VALUES (?,?,?,?,?,4,?,?)",
                id, merchant, SHOP, AREA, tableNo, qrToken, status);
    }

    private void insertOrder(Long id, int status, long payAmount, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, session_id, table_id, order_no,"
                        + " status, pay_amount, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                id, merchantId, SHOP, SESSION_CLOSED, TABLE_CLEANING, "O" + id,
                status, payAmount, createdAt);
    }

    private void insertItem(Long id, Long orderId, String name, int qty, long unitPrice,
                            long payable, int sort) {
        jdbc.update("INSERT INTO order_item (id, merchant_id, order_id, dish_id, dish_name_snapshot,"
                        + " qty, unit_price, payable_amount, sort) VALUES (?,?,?,?,?,?,?,?,?)",
                id, merchantId, orderId, 86021L, name, qty, unitPrice, payable, sort);
    }

    private BizException bindReject(String qrToken) {
        return assertThrows(BizException.class, () -> tableSessionService.bind(qrToken));
    }

    /** 工作线程里必须自己设置租户上下文（ThreadLocal 不跨线程） */
    private TableSessionService.BindVO bindInThread(String qrToken, CountDownLatch start) {
        TenantContext.setTenantId(merchantId);
        setMemberPrincipal();
        try {
            start.await();
            return tableSessionService.bind(qrToken);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        } finally {
            com.dining.saas.security.UserContext.clear();
        TenantContext.clear();
        }
    }
}
