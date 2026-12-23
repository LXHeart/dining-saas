package com.dining.saas;

import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R2 测试口子：{@code dining.pay.require-config-on-order=false} 时，
 * <b>无支付配置</b>的商户也能下微信收款单（status=0 待支付）——
 * 开发/测试环境没有真实微信商户密钥时，点餐主流程（下单→店员结账 / stub mock-notify）
 * 可以照常验证。默认 true = 文档 08「能下单但收不到款比不能下单糟得多」不变
 * （默认拦截行为由 PlatformOnboardingFlowTest / PaidCardFlowTest 覆盖）。
 */
@SpringBootTest(properties = "dining.pay.require-config-on-order=false")
@DisplayName("R2 测试口子：无支付配置允许下单（require-config-on-order=false）")
class PayOrderWithoutConfigTest {

    private static final String MERCHANT_NO = "T0021";
    private static final long SHOP = 76001L;
    private static final long TABLE = 76002L;
    private static final long SESSION = 76003L;
    private static final long DISH = 76004L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        cleanFixture();
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', 'R2口子测试商户（无支付配置）', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP, merchantId, "R2口子门店");
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, SHOP, merchantId + 845001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE, merchantId, SHOP, "T76002", "qrtk76002");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION, merchantId, SHOP, TABLE, "SN76003");
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,1,0)", DISH, merchantId, SHOP, "R2口子测试菜", 2000L);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        if (merchantId != null) {
            FixtureShopCalendar.cleanup(jdbc, merchantId);
            jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?", merchantId);
            FixtureEntitlements.cleanup(jdbc, merchantId);
        }
        cleanFixture();
    }

    /** 无外键级联，按夹具 ID 逐表清理；setUp 前置调用保证跨轮幂等（上一轮残留不炸主键）。 */
    private void cleanFixture() {
        jdbc.execute("DELETE FROM order_item WHERE order_id IN"
                + " (SELECT id FROM `order` WHERE session_id = " + SESSION + ")");
        jdbc.execute("DELETE FROM `order` WHERE session_id = " + SESSION);
        jdbc.execute("DELETE FROM dish WHERE id = " + DISH);
        jdbc.execute("DELETE FROM dining_session WHERE id = " + SESSION);
        jdbc.execute("DELETE FROM dining_table WHERE id = " + TABLE);
        jdbc.execute("DELETE FROM shop WHERE id = " + SHOP);
        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
    }

    @Test
    @DisplayName("无支付配置 + 开关口子 → 微信收款单创建成功（待支付）")
    void orderCreatedWithoutPayConfig() {
        Long cfg = jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant_pay_config WHERE merchant_id = ?", Long.class, merchantId);
        assertEquals(Long.valueOf(0L), cfg, "前置：该商户确实没有支付配置");

        Order o = orderService.create(new OrderService.CreateRequest(
                SHOP, TABLE, SESSION, null,
                List.of(new OrderService.Line(DISH, 1)), 0L, false, null));

        assertEquals(0, o.getStatus(), "开关放行：待支付单建得出来");
        assertEquals(2000L, o.getPayAmount());
    }
}
