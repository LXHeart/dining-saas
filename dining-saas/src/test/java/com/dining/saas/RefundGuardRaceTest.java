package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.entity.RefundOrderItem;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderItemMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 退款护栏（R03 / R05 / R13）—— 本轮整改新增的有区分度的并发与边界用例：
 *
 * <ol>
 *   <li><b>并发手工退款不超退（R03）</b>：两笔同时退 8000，总额只有 12000 ——
 *       靠行锁 + 「含处理中的已退累计」约束，必须恰好一笔成功；</li>
 *   <li><b>并发按行退数量竞态（R05）</b>：3 份菜两笔各退 2 份 ——
 *       靠处理中预占（refund_order_item status IN (0,1)）约束，必须只成一笔；</li>
 *   <li><b>跨订单行混入（R05）</b>：退 A 单时塞 B 单的行 ID 必须被拒；</li>
 *   <li><b>累计份额尾差（R13）</b>：3 份应付 100 元逐份退 —— 33.33 + 33.33 + 33.34，
 *       最后一笔吸收尾差，行累计恰好等于应付，不留分币缺口。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("退款护栏（并发不超退 / 跨单行 / 累计份额尾差）")
class RefundGuardRaceTest {

    private static final String MERCHANT_NO = "T9001";
    private static final long TABLE_ID = 91101L;
    private static final long SESSION_ID = 91102L;
    private static final long SHOP = 79001L;
    private static final long DISH_A = 79101L;
    private static final long MEMBER = 79201L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentService paymentService;
    // Fixture enters the same payment-confirm transaction as a verified notification.
    // No external payment/signature is simulated here; PayNotifyTest covers that boundary.
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private RefundService refundService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private RefundOrderMapper refundOrderMapper;
    @Autowired
    private RefundOrderItemMapper refundOrderItemMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '退款护栏测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "会话夹具门店91101", 1);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, SHOP, merchantId + 825001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T91101", "qrtk91101");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, "SN91101");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "并发退款测试菜", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-refund-race", "并发退款顾客");

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                79301L, merchantId, "wxappid-race", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "RACESERIAL001", "racetoken0001aaaaaaaaaaaaaaa");

        CurrentUser op = new CurrentUser();
        op.setUserId(79299L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. 并发手工退款不超退（R03） ==================== */

    @Test
    @DisplayName("两笔并发各退 8000（总额 12000）：恰好一笔成功，累计不超实付")
    void concurrentManualRefundCannotExceedPaid() throws Exception {
        Order order = paidWxOnlyOrder(3);

        AtomicInteger okCount = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                    pool.submit(() -> tryRefund(order, 8000L, okCount, failure, ready)),
                    pool.submit(() -> tryRefund(order, 8000L, okCount, failure, ready)));
            futures.get(0).get(30, TimeUnit.SECONDS);
            futures.get(1).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, okCount.get(), "必须恰好一笔成功，另一笔被累计约束拒绝");
        assertNull(failure.get(), "失败的那笔必须是业务拒绝 BizException，不能是其他异常: " + failure.get());

        long refunded = refundOrderMapper.sumRefundedIncludingPending(order.getOrderNo());
        assertEquals(8000L, refunded, "成功那笔 8000 已入账；另一笔绝不能部分挤进来");
    }

    private void tryRefund(Order order, long amount, AtomicInteger ok, AtomicReference<Throwable> unexpected,
                           CountDownLatch ready) {
        TenantContext.setTenantId(merchantId);
        CurrentUser op = new CurrentUser();
        op.setUserId(79299L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        try {
            ready.countDown();
            ready.await();
            FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(
                    order.getOrderNo(), null, "并发退", amount));
            ok.incrementAndGet();
        } catch (BizException e) {
            // 业务拒绝（超退/状态不符）是预期的失败方式，不算异常
        } catch (Throwable t) {
            unexpected.compareAndSet(null, t);
        } finally {
            UserContext.clear();
            TenantContext.clear();
        }
    }

    /* ==================== 2. 并发按行退数量竞态（R05） ==================== */

    @Test
    @DisplayName("3 份的行两笔并发各退 2 份：处理中预占生效，只成一笔")
    void concurrentLineRefundQtyRace() throws Exception {
        Order order = paidWxOnlyOrder(3);
        OrderItem item = parentItem(order.getId());

        AtomicInteger okCount = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                    pool.submit(() -> tryLineRefund(item, 2, okCount, failure, ready)),
                    pool.submit(() -> tryLineRefund(item, 2, okCount, failure, ready)));
            futures.get(0).get(30, TimeUnit.SECONDS);
            futures.get(1).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, okCount.get(), "3 份退两笔各 2 份，第二笔必须被预占挡下");
        assertNull(failure.get());

        OrderItem after = orderItemMapper.selectById(item.getId());
        assertEquals(2, after.getRefundQty(), "只成功一笔：退 2 份");
        assertEquals(8000L, after.getRefundedAmount(), "2/3 × 12000，行累计退额");
    }

    private void tryLineRefund(OrderItem item, int qty, AtomicInteger ok,
                               AtomicReference<Throwable> unexpected, CountDownLatch ready) {
        TenantContext.setTenantId(merchantId);
        CurrentUser op = new CurrentUser();
        op.setUserId(79299L);
        op.setTokenType(TokenType.ADMIN);
        op.setMerchantId(merchantId);
        UserContext.set(op);
        try {
            Order owner = orderMapper.selectById(item.getOrderId());
            ready.countDown();
            ready.await();
            FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(owner.getOrderNo(),
                    List.of(new RefundService.RefundLine(item.getId(), qty)),
                    "并发退菜", null));
            ok.incrementAndGet();
        } catch (BizException e) {
            // 预期的业务拒绝
        } catch (Throwable t) {
            unexpected.compareAndSet(null, t);
        } finally {
            UserContext.clear();
            TenantContext.clear();
        }
    }

    /* ==================== 3. 跨订单行混入（R05） ==================== */

    @Test
    @DisplayName("退 A 单时塞进 B 单的行 ID：必须拒绝，不能拿来改别人家的退菜数量")
    void crossOrderLineRejected() {
        Order orderA = paidWxOnlyOrder(3);
        Order orderB = paidWxOnlyOrder(3);
        OrderItem itemOfB = parentItem(orderB.getId());

        BizException e = assertThrows(BizException.class, () -> FixtureActors.apply(jdbc, refundService, 
                new RefundService.RefundRequest(orderA.getOrderNo(),
                        List.of(new RefundService.RefundLine(itemOfB.getId(), 1)),
                        "混入别单的行", null)));
        assertEquals(ResultCode.OVER_PERMISSION.getCode(), e.getCode(), "越权拒绝而不是金额错误");

        OrderItem after = orderItemMapper.selectById(itemOfB.getId());
        assertEquals(0, after.getRefundQty(), "B 单的行不能被 A 单的退款动到");
    }

    /* ==================== 4. 累计份额尾差（R13） ==================== */

    @Test
    @DisplayName("3 份应付 100 元逐份退：33.33 + 33.33 + 33.34，最后一笔吸收尾差")
    void cumulativeShareResidueAbsorbedByLastRefund() {
        Order order = paidWxOnlyOrder(3);
        OrderItem item = parentItem(order.getId());
        // 直接把行应付改成 100 元（3 份），模拟会员价/优惠摊不整的场景
        jdbc.update("UPDATE order_item SET payable_amount = 10000, origin_amount = 10000 "
                + "WHERE id = ?", item.getId());

        long first = refundOneShare(order, item);
        long second = refundOneShare(order, item);
        long third = refundOneShare(order, item);

        assertEquals(3333L, first, "10000 × 1/3 向下取整");
        assertEquals(3333L, second, "累计口径：10000×2/3 - 3333 = 3333");
        assertEquals(3334L, third, "最后一笔吸收尾差：10000 - 6666");

        OrderItem after = orderItemMapper.selectById(item.getId());
        assertEquals(3, after.getRefundQty());
        assertEquals(10000L, after.getRefundedAmount(), "行累计恰好等于应付，无分币缺口");

        // 三笔逐份退款 → 三张退款单；快照行按订单聚合验证
        List<RefundOrder> ros = refundOrderMapper.selectList(
                new LambdaQueryWrapper<RefundOrder>().eq(RefundOrder::getOrderNo, order.getOrderNo()));
        assertEquals(3, ros.size(), "逐份退了三次，三张退款单");
        int snapQty = 0;
        for (RefundOrder ro : ros) {
            snapQty += refundOrderItemMapper.listOf(merchantId, ro.getRefundNo()).size();
        }
        assertEquals(3, snapQty, "每笔退款都有行快照，冲正按快照回滚");
    }

    private long refundOneShare(Order order, OrderItem item) {
        RefundService.RefundResult r = FixtureActors.apply(jdbc, refundService, new RefundService.RefundRequest(
                order.getOrderNo(), List.of(new RefundService.RefundLine(item.getId(), 1)),
                "逐份退", null));
        return r.refundAmount();
    }

    /* ==================== 夹具 ==================== */

    /** 会员价 40 × qty，全微信支付（无储值/积分参与，聚焦退款本身） */
    private Order paidWxOnlyOrder(int qty) {
        Order order = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, qty)), 0L, false, null));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-race-test");
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, order.getOrderNo()));
    }

    private OrderItem parentItem(Long orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .isNull(OrderItem::getParentItemId))
                .get(0);
    }
}

/** 测试用 RSA 私钥（退款回调验签用，一次性生成） */
final class RsaKeyForTest {
    static final String PRIVATE_KEY_PEM;

    static {
        try {
            java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            byte[] pkcs8 = gen.generateKeyPair().getPrivate().getEncoded();
            PRIVATE_KEY_PEM = "-----BEGIN PRIVATE KEY-----\n"
                    + java.util.Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .encodeToString(pkcs8)
                    + "\n-----END PRIVATE KEY-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private RsaKeyForTest() {
    }
}
