package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.service.PaymentService;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 取消订单护栏（R01）—— 修的是「会员取消接口没验归属 + 已付单可被取消」两个洞：
 *
 * <ol>
 *   <li><b>越权取消</b>：会员 B 拿着 A 的 orderNo 调取消，必须 403 级拒绝，
 *       订单原样不动；</li>
 *   <li><b>冻结资产回退</b>：下单时冻结的储值（本金 + 赠送金）在取消后全额回到余额，
 *       冻结归零，且留有负向流水；</li>
 *   <li><b>已支付不可取消</b>：进入支付态的单子只能走退款，CAS 门（0→4）必须拦住；</li>
 *   <li><b>店员系统取消</b>：保留原 cancel 通道，行为与会员取消一致。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("取消订单护栏（越权 / 冻结回退 / 已付拦截）")
class OrderCancelGuardTest {

    private static final String MERCHANT_NO = "T9002";
    private static final long TABLE_ID = 91201L;
    private static final long SESSION_ID = 91202L;
    private static final long SHOP = 79401L;
    private static final long DISH_A = 79411L;
    private static final long MEMBER = 79421L;
    private static final long OTHER_MEMBER = 79422L;
    private static final long ACCOUNT_ID = 79431L;
    private static final long PAY_CONFIG_ID = 79441L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private PaymentService paymentService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private com.dining.saas.module.pay.crypto.SecretCipher secretCipher;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '取消护栏测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "会话夹具门店91201", 1);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, SHOP, merchantId + 840001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T91201", "qrtk91201");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, "SN91201");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "取消测试菜", 5000L, null);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-cancel-a", "取消顾客A");
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", OTHER_MEMBER, merchantId, "o-cancel-b", "取消顾客B");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER, 2000L, 300L);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-cancel", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "CANCELSERIAL01", "canceltoken01aaaaaaaaaaaaaaaa");

        CurrentUser op = new CurrentUser();
        op.setUserId(79499L);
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
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    @Test
    @DisplayName("会员 B 取消 A 的订单：越权拒绝，订单原样不动")
    void memberCannotCancelOthersOrder() {
        Order order = pendingOrder(MEMBER);

        assertThrows(BizException.class,
                () -> orderService.cancelByMember(order.getOrderNo(), OTHER_MEMBER));

        assertEquals(0, status(order), "订单仍是待支付，谁也动不了它");
    }

    @Test
    @DisplayName("本人取消待支付单：冻结储值全额回退（本金+赠送金），冻结归零")
    void cancelReturnsFrozenStoredValue() {
        Order order = pendingOrder(MEMBER);
        StoredAccount frozen = account();
        assertTrue(frozen.getBalance() < 2000L || frozen.getGiftBalance() < 300L,
                "下单时应冻结了部分储值");

        orderService.cancelByMember(order.getOrderNo(), MEMBER);

        assertEquals(4, status(order), "取消后状态 4");
        StoredAccount after = account();
        assertEquals(2000L, after.getBalance(), "本金回到初始值");
        assertEquals(300L, after.getGiftBalance(), "赠送金回到初始值");
        assertEquals(0L, nvl(after.getFrozenPrincipal()) + nvl(after.getFrozenGift()),
                "冻结（本金+赠送金）必须清零");
    }

    @Test
    @DisplayName("已支付订单不能走取消：CAS 门（0→4）拦住，只能走退款")
    void paidOrderCannotBeCancelled() {
        Order order = pendingOrder(MEMBER);
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        orderService.confirmPaid(order.getOrderNo(), "420000-cancel-test");

        assertThrows(BizException.class,
                () -> orderService.cancelByMember(order.getOrderNo(), MEMBER));
        assertEquals(1, status(order), "已支付状态不受影响");
    }

    @Test
    @DisplayName("重复取消：第二笔必须失败，不能把回退做两遍")
    void doubleCancelRejected() {
        Order order = pendingOrder(MEMBER);
        orderService.cancelByMember(order.getOrderNo(), MEMBER);

        assertThrows(BizException.class,
                () -> orderService.cancelByMember(order.getOrderNo(), MEMBER));

        StoredAccount after = account();
        assertEquals(2000L, after.getBalance(), "回退只做一次");
        assertEquals(0L, nvl(after.getFrozenPrincipal()) + nvl(after.getFrozenGift()));
    }

    /* ==================== 夹具 ==================== */

    /** 30 元的菜 × 1，储值可用（余额 20 + 赠 3 = 23，不足全额，混合支付） */
    private Order pendingOrder(Long memberId) {
        return orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE_ID, SESSION_ID, memberId,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, true, null));
    }

    private StoredAccount account() {
        return storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, MEMBER));
    }

    private static long nvl(Long v) {
        return v == null ? 0L : v;
    }

    private int status(Order order) {
        return jdbc.queryForObject("SELECT status FROM `order` WHERE id = ?",
                Integer.class, order.getId());
    }
}
