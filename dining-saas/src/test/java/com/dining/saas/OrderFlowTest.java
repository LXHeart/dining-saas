package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.security.UserContext;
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
 * 下单链路 —— 验证方案第 6 章最容易出错的两件事：
 *
 * <ol>
 *   <li><b>预览与下单必须同一个数</b>（前端 ¥88 实际 ¥92 是这类系统的经典事故）；</li>
 *   <li><b>组合支付必须先冻结再收款</b>（先收款再扣储值 = 重复让利）。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("下单链路（结算 / 组合支付 / 套餐拆行）")
class OrderFlowTest {

    private static final String MERCHANT_NO = "T0002";
    private static final long TABLE_ID = 90801L;
    private static final long SESSION_ID = 90802L;

    /** 单品：原价 50 元，会员价 40 元 */
    private static final long DISH_A = 71001L;
    /** 单品：30 元，无会员价 */
    private static final long DISH_B = 71002L;
    /** 套餐：88 元，会员价必须为空 */
    private static final long COMBO_C = 71003L;

    private static final long MEMBER = 72001L;
    /** 储值：本金 30 元 + 赠送金 5 元 */
    private static final long PRINCIPAL = 3000L;
    private static final long GIFT = 500L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private StoredFlowMapper storedFlowMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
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
                + "VALUES ('" + MERCHANT_NO + "', '下单测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90801", 1);
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, 70001L, merchantId + 850001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, 70001L, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90801", "qrtk90801");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90801");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "招牌牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_B, merchantId, 70001L, "凉拌黄瓜", 3000L, null);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,2,?,?,1,0)", COMBO_C, merchantId, 70001L, "双人套餐", 8800L, null);

        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 74001L, merchantId, COMBO_C, DISH_A, 1, 0);
        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 74002L, merchantId, COMBO_C, DISH_B, 2, 1);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-order-test", "测试顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", 73001L, merchantId, MEMBER, PRINCIPAL, GIFT);

        // 已验证通过的支付配置 —— 需要微信收款的订单必须要有它，否则"能下单但收不到款"
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                73501L, merchantId, "wxappid-flow", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString("dummy-private-key-for-flow-test"),
                "FLOWSERIAL0001", "flowtoken0001aaaaaaaaaaaaaaaaaa");

        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM combo_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. 预览与下单必须同一个数 ==================== */

    @Test
    @DisplayName("预览算出来的每一分钱，下单时必须一模一样")
    void previewAndCreateMustBeIdentical() {
        OrderService.CreateRequest req = req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 2), new OrderService.Line(COMBO_C, 1)),
                500L, false);

        OrderService.PreviewResult p = orderService.preview(req);
        Order order = orderService.create(req);

        assertEquals(p.originAmount(), order.getOriginAmount(), "原价不一致");
        assertEquals(p.discountAmount(), order.getDiscountAmount(), "优惠不一致");
        assertEquals(p.pointAmount(), order.getPointAmount(), "积分抵现不一致");
        assertEquals(p.storedPrincipalAmount(), order.getStoredPrincipalAmount(), "储值本金不一致");
        assertEquals(p.storedGiftAmount(), order.getStoredGiftAmount(), "储值赠送金不一致");
        assertEquals(p.wxpayAmount(), order.getWxpayAmount(), "微信支付金额不一致");
        assertEquals(p.payAmount(), order.getPayAmount(), "实付不一致");

        // 会员价只降单品，套餐不叠加：(50-40)*2 = 20 元
        assertEquals(18800L, p.originAmount());
        assertEquals(2000L, p.discountAmount());
        assertEquals(Integer.valueOf(0), order.getStatus(), "还有微信支付要付，订单应是待支付");
    }

    @Test
    @DisplayName("金额守恒：原价 - 优惠 == 积分 + 储值本金 + 储值赠送金 + 微信")
    void amountsMustBeConserved() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));

        assertEquals(order.getOriginAmount() - order.getDiscountAmount(),
                order.getPointAmount() + order.getStoredPrincipalAmount()
                        + order.getStoredGiftAmount() + order.getWxpayAmount(),
                "七段金额对不上，退款一定算错");
        assertEquals(order.getPayAmount(),
                order.getPointAmount() + order.getStoredPrincipalAmount()
                        + order.getStoredGiftAmount() + order.getWxpayAmount());
    }

    /* ==================== 2. 组合支付：先冻结，再收款 ==================== */

    @Test
    @DisplayName("下单只冻结储值，不正式扣 —— 微信支付还没成功")
    void createFreezesButNotDeducts() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));

        // 15000 - 3000(会员价) = 12000，储值 3000+500 用满，剩 8500 走微信
        assertEquals(15000L, order.getOriginAmount());
        assertEquals(3000L, order.getDiscountAmount());
        assertEquals(PRINCIPAL, order.getStoredPrincipalAmount());
        assertEquals(GIFT, order.getStoredGiftAmount());
        assertEquals(8500L, order.getWxpayAmount());
        assertEquals(Integer.valueOf(0), order.getStatus(), "待支付");

        StoredAccount acc = account();
        assertEquals(0L, acc.getBalance(), "本金应已全额转出余额");
        assertEquals(PRINCIPAL, acc.getFrozenPrincipal(), "本金应在冻结额里，还没正式扣");
        assertEquals(0L, acc.getGiftBalance());
        assertEquals(GIFT, acc.getFrozenGift());
    }

    @Test
    @DisplayName("支付成功后，冻结额销账，余额不再变化")
    void confirmPaidClearsFrozen() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));

        orderService.confirmPaid(order.getOrderNo());

        StoredAccount acc = account();
        assertEquals(0L, acc.getFrozenPrincipal(), "确认后冻结额必须清零");
        assertEquals(0L, acc.getFrozenGift());
        assertEquals(0L, acc.getBalance(), "钱在冻结时就已扣出，确认不该再动余额");

        Integer status = jdbc.queryForObject(
                "SELECT status FROM `order` WHERE order_no = ?", Integer.class, order.getOrderNo());
        assertEquals(1, status, "订单应变为已支付");
    }

    @Test
    @DisplayName("取消订单必须把储值解冻回去")
    void cancelUnfreezesStoredValue() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));

        orderService.cancel(order.getOrderNo());

        StoredAccount acc = account();
        assertEquals(PRINCIPAL, acc.getBalance(), "本金必须原样退回");
        assertEquals(GIFT, acc.getGiftBalance(), "赠送金必须原样退回");
        assertEquals(0L, acc.getFrozenPrincipal());
        assertEquals(0L, acc.getFrozenGift());
    }

    @Test
    @DisplayName("日结对账：流水合计必须等于余额（冻结-解冻后仍成立）")
    void storedFlowMustMatchBalance() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));

        // 对账恒等式：期初余额 + 流水合计 == 当前余额
        assertEquals(PRINCIPAL, storedFlowMapper.sumAmount(merchantId, MEMBER, 1) * -1,
                "冻结时应记一条负流水");
        assertEquals(PRINCIPAL + storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                account().getBalance().longValue(), "本金对账不平");

        orderService.cancel(order.getOrderNo());

        assertEquals(0L, storedFlowMapper.sumAmount(merchantId, MEMBER, 1),
                "解冻后本金流水净变动应为 0");
        assertEquals(0L, storedFlowMapper.sumAmount(merchantId, MEMBER, 2),
                "解冻后赠送金流水净变动应为 0");
        assertEquals(PRINCIPAL, account().getBalance().longValue(), "本金应已退回");
        assertEquals(GIFT, account().getGiftBalance().longValue(), "赠送金应已退回");
    }

    @Test
    @DisplayName("全额储值时直接已支付，不需要等微信回调")
    void fullStoredOrderIsPaidImmediately() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_B, 1)), 0L, true));

        assertEquals(0L, order.getWxpayAmount());
        assertEquals(3000L, order.getPayAmount());
        assertEquals(Integer.valueOf(1), order.getStatus(), "全额储值应直接已支付");
        assertNotNull(order.getPaidAt());

        StoredAccount acc = account();
        assertEquals(0L, acc.getBalance());
        assertEquals(0L, acc.getFrozenPrincipal(), "全额储值：冻结随即销账，不应留冻结额");
    }

    @Test
    @DisplayName("优惠必须归属到产生它的行 —— 无会员价的菜不能替别人背优惠")
    void discountBelongsToTheLineThatEarnedIt() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 1), new OrderService.Line(DISH_B, 1)),
                0L, false));

        List<OrderItem> items = parentItems(order.getId());

        // A：50 → 40，会员价省 10 元；B：30 元无会员价，一分优惠都不该摊到它头上
        assertEquals(1000L, items.get(0).getDiscountAmount());
        assertEquals(4000L, items.get(0).getPayableAmount());
        assertEquals(0L, items.get(1).getDiscountAmount(),
                "摊到 B 上，退这道菜时就只能退 26.25 元 —— 顾客必然投诉");
        assertEquals(3000L, items.get(1).getPayableAmount());
        assertEquals(order.getPayAmount(),
                items.get(0).getPayableAmount() + items.get(1).getPayableAmount(),
                "各行应付之和必须等于整单实付");
    }

    @Test
    @DisplayName("套餐行不背会员价之外的优惠 —— 套餐已经是特价")
    void comboLineCarriesNoDiscount() {
        // 套餐 88 + 单品 50（会员价 40）：整单优惠只有会员价那 10 元，全部落在单品行上
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(COMBO_C, 1), new OrderService.Line(DISH_A, 1)),
                0L, false));

        List<OrderItem> items = parentItems(order.getId());
        OrderItem combo = items.get(0);
        OrderItem single = items.get(1);

        assertEquals(0L, combo.getDiscountAmount(), "套餐不享会员价，也不该背别人的优惠");
        assertEquals(8800L, combo.getPayableAmount());
        assertEquals(1000L, single.getDiscountAmount());
        assertEquals(4000L, single.getPayableAmount());
        assertEquals(order.getPayAmount(),
                combo.getPayableAmount() + single.getPayableAmount());
    }

    /* ==================== 3. 套餐 ==================== */

    @Test
    @DisplayName("套餐必须拆成子菜品推给后厨，且子行不单独计价")
    void comboMustExpandToChildItems() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(COMBO_C, 1)), 0L, false));

        List<OrderItem> items = orderItemMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())
                        .orderByAsc(OrderItem::getSort));

        assertEquals(3, items.size(), "1 个套餐父行 + 2 个子菜品行");

        OrderItem parent = items.get(0);
        assertEquals(1, parent.getIsCombo());
        assertNull(parent.getParentItemId());
        assertEquals(8800L, parent.getOriginAmount(), "套餐按自己的价格计价");

        List<OrderItem> children = items.subList(1, 3);
        for (OrderItem c : children) {
            assertEquals(parent.getId(), c.getParentItemId(), "子行必须指回父行，否则退菜找不到");
            assertEquals(0, c.getIsCombo());
            assertEquals(0L, c.getUnitPrice(), "子菜品不单独计价");
            assertEquals(0L, c.getPayableAmount());
        }
        assertEquals(1, children.get(0).getQty(), "子菜品数量按套餐配置");
        assertEquals(2, children.get(1).getQty());
    }

    @Test
    @DisplayName("套餐不叠加会员价 —— 套餐本身已是特价")
    void comboDoesNotStackVipPrice() {
        OrderService.PreviewResult p = orderService.preview(req(MEMBER,
                List.of(new OrderService.Line(COMBO_C, 1)), 0L, false));

        assertEquals(0L, p.discountAmount(), "套餐不应产生会员价优惠");
        assertEquals(8800L, p.payAmount());
    }

    /* ==================== 4. 边界与拒绝 ==================== */

    @Test
    @DisplayName("非会员不享会员价，也不能用储值")
    void nonMemberGetsNoDiscount() {
        assertEquals(3016,assertThrows(BizException.class,()->orderService.preview(req(null,
                List.of(new OrderService.Line(DISH_A,2)),0L,true))).getCode(),"游客要求使用会员资产须明确拒绝");
        OrderService.PreviewResult p = orderService.preview(req(null,
                List.of(new OrderService.Line(DISH_A, 2)), 0L, false));

        assertEquals(10000L, p.originAmount());
        assertEquals(0L, p.discountAmount(), "非会员不应享会员价");
        assertEquals(0L, p.storedPrincipalAmount(), "非会员不应能用储值");
        assertEquals(10000L, p.wxpayAmount());
    }

    @Test
    @DisplayName("积分抵现不得超过应付金额的 20%")
    void pointDeductionCappedAt20Percent() {
        // 积分余额只认 point_account，不信前端传的 usePoint
        jdbc.update("INSERT INTO point_account (id, merchant_id, member_id, balance, status)"
                + " VALUES (?,?,?,?,1)", 73601L, merchantId, MEMBER, 999999L);

        OrderService.PreviewResult p = orderService.preview(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 2)), 999999L, false));

        // (10000 - 2000) * 20% = 1600 分
        assertEquals(1600L, p.pointAmount(), "抵现必须封顶在 20%");
        assertTrue(p.notes().stream().anyMatch(n -> n.contains("20%")), "前端要能看到封顶说明");
    }

    @Test
    @DisplayName("积分余额不足时按实际余额抵现 —— 不信任前端传的 usePoint")
    void pointDeductionRespectsRealBalance() {
        jdbc.update("INSERT INTO point_account (id, merchant_id, member_id, balance, status)"
                + " VALUES (?,?,?,?,1)", 73601L, merchantId, MEMBER, 500L);

        OrderService.PreviewResult p = orderService.preview(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 2)), 999999L, false));

        assertEquals(500L, p.pointAmount(), "账户只有 500 积分，最多只能抵 500");
    }

    @Test
    @DisplayName("售罄 / 下架的菜品不能下单")
    void soldOutOrOffShelfDishRejected() {
        jdbc.update("UPDATE dish SET sold_out = 1 WHERE id = ?", DISH_B);
        BizException e1 = assertThrows(BizException.class,
                () -> orderService.create(req(MEMBER, List.of(new OrderService.Line(DISH_B, 1)), 0L, false)));
        assertEquals(3002, e1.getCode(), "售罄要返回 3xxx 业务码，msg 直接给顾客看");

        jdbc.update("UPDATE dish SET sold_out = 0, status = 0 WHERE id = ?", DISH_B);
        BizException e2 = assertThrows(BizException.class,
                () -> orderService.create(req(MEMBER, List.of(new OrderService.Line(DISH_B, 1)), 0L, false)));
        assertEquals(3003, e2.getCode());
    }

    @Test
    @DisplayName("余额不足时冻结返回 0 行 —— 由数据库兜底，不靠先查后写")
    void freezeRejectedWhenBalanceInsufficient() {
        assertEquals(0, storedAccountMapper.freeze(merchantId, MEMBER, PRINCIPAL + 1, 0),
                "超出本金的冻结必须失败，绝不能把余额冻成负数");
        assertEquals(0, storedAccountMapper.freeze(merchantId, MEMBER, 0, GIFT + 1));

        assertEquals(1, storedAccountMapper.freeze(merchantId, MEMBER, PRINCIPAL, GIFT),
                "刚好等于余额时应当成功");
        assertEquals(1, storedAccountMapper.confirm(merchantId, MEMBER, PRINCIPAL, GIFT));
        assertEquals(0, storedAccountMapper.confirm(merchantId, MEMBER, 1, 0),
                "重复 confirm 必须失败，否则会扣出负数冻结额");
    }

    /* ==================== helpers ==================== */

    private OrderService.CreateRequest req(Long memberId, List<OrderService.Line> items,
                                           long usePoint, boolean useStored) {
        return new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, memberId,
                items, usePoint, useStored, null);
    }

    private StoredAccount account() {
        return storedAccountMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, MEMBER));
    }

    private List<OrderItem> parentItems(Long orderId) {
        return orderItemMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, orderId)
                        .isNull(OrderItem::getParentItemId)
                        .orderByAsc(OrderItem::getSort));
    }
}
