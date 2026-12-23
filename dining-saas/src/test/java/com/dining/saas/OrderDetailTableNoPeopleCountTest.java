package com.dining.saas;

import com.dining.saas.module.order.service.OrderService;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * T-FIX-BE-03 定向验证（E2E-BUG-MINI-04）：M19 OrderDetail 补 tableNo / peopleCount。
 *
 * <p>口径：tableNo 按 order.table_id 点查 dining_table.table_no（空或桌已删 → null）；
 * peopleCount 按 order.session_id 点查 dining_session.people_count 当前值（会话不存在 → null）。
 * 桌号是订单事实属性，由响应承载——不采纳前端按当前绑桌缓存映射（待支付单跨桌续付会显示错桌号）。
 */
@SpringBootTest
@DisplayName("T-FIX-BE-03：M19 订单详情 tableNo/peopleCount")
class OrderDetailTableNoPeopleCountTest {

    private static final String MERCHANT_NO = "TFIXBE03";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;

    private Long merchantId;
    private Long shopId;
    private Long tableId;
    private Long sessionId;
    private Long memberId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '订单详情桌号测试商户', 1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no = ?", Long.class, MERCHANT_NO);
        shopId = 74002L;
        tableId = 74003L;
        sessionId = 74004L;
        memberId = 74005L;
        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)", memberId, merchantId, "o-detail-" + memberId);
        jdbc.update("INSERT INTO shop (id, merchant_id, name, status, business_status) VALUES (?,?,?,1,1)", shopId, merchantId, "详情测试门店");
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status) VALUES (?,?,?,?,4,?,0)",
                tableId, merchantId, shopId, "E2E-A1", "table_detail_" + tableId);
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, people_count, status, total_amount)"
                + " VALUES (?,?,?,?,?,?,1,0)", sessionId, merchantId, shopId, tableId, "SESS-DETAIL-1", 3);
        TenantContext.setTenantId(merchantId);
        CurrentUser cu = new CurrentUser();
        cu.setUserId(memberId);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        UserContext.set(cu);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    private void order(long id, String orderNo, Long tableIdValue, Long sessionIdValue) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, table_id, session_id, member_id, order_no,"
                        + " status, origin_amount, pay_amount, cash_amount, created_at) VALUES (?,?,?,?,?,?,?,?,?,100,100,NOW(3))",
                id, merchantId, shopId, tableIdValue, sessionIdValue, memberId, orderNo, 2, 100L);
    }

    @Test
    @DisplayName("绑桌单：tableNo 落真实桌号、peopleCount 取会话当前值")
    void boundOrderCarriesTableNoAndPeopleCount() {
        order(74011L, "O-DETAIL-BOUND", tableId, sessionId);

        OrderService.OrderDetail d = orderService.detail("O-DETAIL-BOUND", memberId);
        assertEquals("E2E-A1", d.tableNo(), "桌号必须来自 dining_table.table_no");
        assertEquals(3, d.peopleCount(), "人数取会话当前值");
        assertEquals(tableId, d.tableId());
        assertEquals(sessionId, d.sessionId());
    }

    @Test
    @DisplayName("非绑桌单（tableId/sessionId 空）：两字段 null 且接口正常")
    void unboundOrderYieldsNulls() {
        order(74012L, "O-DETAIL-FREE", null, null);

        OrderService.OrderDetail d = orderService.detail("O-DETAIL-FREE", memberId);
        assertNull(d.tableNo());
        assertNull(d.peopleCount());
        assertEquals("O-DETAIL-FREE", d.orderNo());
    }

    @Test
    @DisplayName("桌已删/会话已删：对应字段回 null，互不影响、不抛错")
    void deletedTableOrSessionYieldsNull() {
        order(74013L, "O-DETAIL-GONE", 74999L, 74998L);

        OrderService.OrderDetail d = orderService.detail("O-DETAIL-GONE", memberId);
        assertNull(d.tableNo(), "tableId 指向已删桌 → null");
        assertNull(d.peopleCount(), "sessionId 指向已删会话 → null");
    }
}
