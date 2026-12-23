package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderPayment;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.OrderPaymentMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.service.StaffOrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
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

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 店员代客链路（T07 代客下单 / T08 改单 / T09 结账）—— 钉住结账的守恒与闭环：
 *
 * <ol>
 *   <li><b>渠道合计必须分毫不差等于应付</b>（T09 守恒）：差 1 分、渠道重复、未知渠道全拒绝 ——
 *       记一笔对不上的账比收不上钱更难收拾；</li>
 *   <li><b>组合支付必须复用「冻结 → confirmPaid 销账」</b>：储值冻结额结账后归零、
 *       order_payment 按渠道逐行落库（T10 退款分摊的唯一依据）；</li>
 *   <li><b>结完最后一单会话就地终结</b>：不终结的话，结完账的桌永远「有未结消费」，
 *       清台（T05）被拒，整条堂食链路断在最后一环。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("店员代客链路（代客下单 / 改单 / 结账守恒 / 会话终结）")
class StaffOrderFlowTest {

    private static final String MERCHANT_NO = "T00D7";

    private static final long SHOP = 87101L;
    private static final long AREA = 87102L;
    private static final long TABLE_A1 = 87201L;
    private static final long TABLE_A2 = 87202L;

    /** 单品：牛肉面 48 元 */
    private static final long DISH_A = 87301L;
    /** 单品：酸梅汤 20 元 */
    private static final long DISH_B = 87302L;

    private static final long MEMBER = 87401L;
    private static final long STORED_ACCOUNT_ID = 87402L;
    private static final long PAY_CONFIG_ID = 87403L;
    private static final long OPERATOR = 87501L;

    /** 储值：本金 50 元 + 赠送金 10 元 */
    private static final long PRINCIPAL = 5000L;
    private static final long GIFT = 1000L;

    /** DISH_A×1 + DISH_B×1 = 6800 分 */
    private static final long PAY_TOTAL = 6800L;

    private static final String PRIVATE_KEY_PEM;

    static {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            byte[] pkcs8 = gen.generateKeyPair().getPrivate().getEncoded();
            PRIVATE_KEY_PEM = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                    .encodeToString(pkcs8)
                    + "\n-----END PRIVATE KEY-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StaffOrderService staffOrderService;
    @Autowired
    private TableService tableService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderPaymentMapper orderPaymentMapper;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private DiningSessionMapper sessionMapper;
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
                + "VALUES ('" + MERCHANT_NO + "', '店员代客测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc,merchantId);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP, merchantId, "店员代客测试门店");
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, SHOP, merchantId + 810001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,1,1)", AREA, merchantId, SHOP, "大厅");
        insertTable(TABLE_A1, "A01", "qr-staff-a01");
        insertTable(TABLE_A2, "A02", "qr-staff-a02");

        insertDish(DISH_A, "招牌牛肉面", 4800L);
        insertDish(DISH_B, "冰镇酸梅汤", 2000L);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-staff-test", "代客结账顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance,"
                        + " gift_balance, status) VALUES (?,?,?,?,?,1)",
                STORED_ACCOUNT_ID, merchantId, MEMBER, PRINCIPAL, GIFT);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-staff", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "STAFFSERIAL001", "stafftoken0001aaaaaaaaaaaaaa");

        login(OPERATOR);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM idempotent_record WHERE biz_type LIKE 'staff:%'");
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM table_area WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== T07 + T09：主链路 ==================== */

    @Test
    @DisplayName("代客下单落 created_by 留痕；组合结账守恒、冻结销账、继续用餐、显式清台可走通")
    void staffCreateThenCompositeSettle() {
        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 3));

        StaffOrderService.CreateResult created = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1),
                                new StaffOrderService.StaffLine(DISH_B, null, 1)),
                        "顾客要求少辣"));
        assertEquals(PAY_TOTAL, created.payAmount());
        assertEquals(0, created.status(), "代客单先落待支付，钱在结账时收");

        Order order = mustFindOrder(created.orderNo());
        assertEquals(OPERATOR, order.getCreatedBy(), "代客下单必须留痕操作人（区分顾客自助下单）");
        assertEquals(session(open.sessionNo()).getId(), order.getSessionId());
        assertEquals(TABLE_A1, order.getTableId());

        // 组合支付：储值本金 3000 + 现金 3800 = 6800
        StaffOrderService.SettleResult r = staffOrderService.settle(
                new StaffOrderService.SettleRequest(created.orderNo(),
                        List.of(new StaffOrderService.SettlePayment(2, 3000L),
                                new StaffOrderService.SettlePayment(5, 3800L)),
                        MEMBER));
        assertEquals(PAY_TOTAL, r.payAmount(), "实付合计 = 渠道拆分之和");
        assertNotNull(r.paidAt());

        // 订单：已支付 + 渠道拆分齐全（T10 退款按比例分摊全靠它）
        Order paid = mustFindOrder(created.orderNo());
        assertEquals(1, paid.getStatus());
        assertEquals(MEMBER, paid.getMemberId(), "挂账会员必须回填，发积分要有对象");
        assertEquals(3000L, paid.getStoredPrincipalAmount());
        assertEquals(3800L, paid.getCashAmount());
        assertEquals(0L, paid.getWxpayAmount());

        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, paid.getId()));
        assertEquals(2, pays.size(), "现金 / 本金两行渠道明细（0 元渠道不落行）");
        for (OrderPayment p : pays) {
            assertEquals(1, p.getStatus(), "结账后渠道明细必须已支付");
            assertNotNull(p.getPaidAt(), "缺 paid_at 会让交接班 / 日结的渠道汇总永远少这一块");
        }
        long wx = pays.stream().filter(p -> p.getPayChannel() == 5)
                .mapToLong(p -> p.getAmount()).sum();
        long principal = pays.stream().filter(p -> p.getPayChannel() == 2)
                .mapToLong(p -> p.getAmount()).sum();
        assertEquals(3800L, wx);
        assertEquals(3000L, principal);
        assertEquals(PAY_TOTAL, wx + principal, "渠道拆分合计 == 订单实付（守恒）");

        // 冻结 → confirmPaid 销账：余额减了、冻结额归零（不许绕过既有路径直接扣）
        StoredAccount acc = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, MEMBER));
        assertEquals(PRINCIPAL - 3000L, acc.getBalance());
        assertEquals(0L, acc.getFrozenPrincipal(), "结账完成，冻结额必须销账归零");
        assertEquals(GIFT, acc.getGiftBalance(), "本次没用赠送金，不动它");

        // 冻结流水（SETTLE 幂等键）：一条 -3000
        Long flowCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_flow WHERE merchant_id = ? AND idempotent_key = ?",
                Long.class, merchantId, "SETTLE:1:" + created.orderNo());
        assertEquals(Long.valueOf(1L), flowCount, "结账冻结流水一条且带幂等键");

        // IF-PRE-01: 现金记账不能伪造微信支付单；结账后仍继续用餐。
        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_order WHERE merchant_id=? AND order_no=?",
                Long.class, merchantId, created.orderNo()));
        DiningSession s = session(open.sessionNo());
        assertEquals(PAY_TOTAL, s.getTotalAmount());
        assertEquals(1, s.getStatus(), "支付确认保留用餐会话，允许继续加菜");
        assertNull(s.getClosedAt());
        assertEquals(1L, jdbc.queryForObject("SELECT status FROM dining_table WHERE id=?", Long.class, TABLE_A1));
        TableService.ListView board = tableService.list(SHOP);
        TableService.TableView v = board.areas().get(0).tables().stream()
                .filter(x -> x.tableId() == TABLE_A1).findFirst().orElseThrow();
        assertEquals(1, v.status());
        assertNotNull(v.session());
        assertEquals(PAY_TOTAL, v.session().totalAmount());
        assertNull(v.session().closedAt());

        // 清台走通（结账 → 待清 → 清台闭环）
        TableService.CloseResult closed = tableService.close(
                new TableService.CloseRequest(TABLE_A1));
        assertEquals(0, closed.status());
    }

    @Test
    @DisplayName("会话不存在或非用餐中不能代客下单")
    void createRejectedForUnknownOrClosedSession() {
        BizException unknown = assertThrows(BizException.class, () -> staffOrderService.create(
                new StaffOrderService.CreateRequest("S20990101888",
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), null)));
        assertEquals(3000, unknown.getCode());

        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        jdbc.update("UPDATE dining_session SET status = 2 WHERE session_no = ?", open.sessionNo());
        BizException closed = assertThrows(BizException.class, () -> staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), null)));
        assertEquals(3000, closed.getCode(), "已结账会话不能再下单");
    }

    /* ==================== T09：守恒校验 ==================== */

    @Test
    @DisplayName("渠道合计差 1 分 / 渠道重复 / 未知渠道 / 储值不足，全部拒绝")
    void settleConservation() {
        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        StaffOrderService.CreateResult created = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1),
                                new StaffOrderService.StaffLine(DISH_B, null, 1)), null));
        String orderNo = created.orderNo();

        // 差 1 分：3000 + 3799 = 6799 ≠ 6800
        assertEquals(1000, settleReject(orderNo,
                List.of(p(2, 3000L), p(5, 3799L)), MEMBER));
        // 渠道重复
        assertEquals(1000, settleReject(orderNo,
                List.of(p(2, 3000L), p(2, 3800L)), MEMBER));
        // 未知渠道
        assertEquals(1000, settleReject(orderNo, List.of(p(99, 6800L)), null));
        // 储值不足：本金只有 5000，要扣 6000（微信段合法也整体拒绝）
        assertEquals(3006, settleReject(orderNo,
                List.of(p(2, 6000L), p(5, 800L)), MEMBER));
        // 用储值不传会员
        assertEquals(1001, settleReject(orderNo, List.of(p(2, 3000L), p(5, 3800L)), null));

        // 被拒绝的结账不能留下任何痕迹：订单仍待支付、储值分文未动
        assertEquals(0, mustFindOrder(orderNo).getStatus());
        StoredAccount acc = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, MEMBER));
        assertEquals(PRINCIPAL, acc.getBalance());
        assertEquals(0L, acc.getFrozenPrincipal(), "拒绝的结账不许留悬挂冻结");

        // 纯现金全额结账成功
        StaffOrderService.SettleResult ok = staffOrderService.settle(
                new StaffOrderService.SettleRequest(orderNo, List.of(p(5, PAY_TOTAL)), null));
        assertEquals(PAY_TOTAL, ok.payAmount());
        assertEquals(PAY_TOTAL, mustFindOrder(orderNo).getCashAmount());
        assertEquals(0L, mustFindOrder(orderNo).getWxpayAmount());

        // 已支付订单再结账拒绝（参数刻意不同，避开幂等短路）
        assertEquals(3007, settleReject(orderNo, List.of(p(5, 6000L), p(2, 800L)), MEMBER));
    }

    /* ==================== T09：多单会话的终结判定 ==================== */

    @Test
    @DisplayName("先付模式结账均保留用餐会话，显式清台在全部付清后终结")
    void sessionClosesAfterLastOrder() {
        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A2, 4));

        StaffOrderService.CreateResult first = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), null));
        StaffOrderService.CreateResult second = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_B, null, 1)), null));

        // R5 口径：两张单下完，会话累计已是两单之和（下单即计入，不等结账）
        DiningSession created = session(open.sessionNo());
        assertEquals(6800L, created.getTotalAmount(), "下单即计入：两单合计");

        // 结第一张：会话还有一张待支付，不能终结；累计不因结账再变
        staffOrderService.settle(new StaffOrderService.SettleRequest(
                first.orderNo(), List.of(p(5, 4800L)), null));
        DiningSession s = session(open.sessionNo());
        assertEquals(1, s.getStatus(), "还有未结订单，会话保持用餐中");
        assertEquals(6800L, s.getTotalAmount(), "结账只判终结，不再累计");
        assertNull(s.getClosedAt());

        // 结第二张：全部结清，会话终结
        staffOrderService.settle(new StaffOrderService.SettleRequest(
                second.orderNo(), List.of(p(5, 2000L)), null));
        DiningSession done = session(open.sessionNo());
        assertEquals(1, done.getStatus(), "先付门店结完仍用餐，显式清台才结束");
        assertEquals(6800L, done.getTotalAmount(), "累计消费 = 两单之和");
        assertNull(done.getClosedAt());
        assertEquals(0, tableService.close(new TableService.CloseRequest(TABLE_A2)).status());
        assertEquals(2, session(open.sessionNo()).getStatus());
    }

    /* ==================== T08：改单 ==================== */

    @Test
    @DisplayName("改单全量替换明细并重新计价；仅未支付订单可改；留痕操作日志")
    void updateItemsRepricesUnpaidOrder() {
        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        StaffOrderService.CreateResult created = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1),
                                new StaffOrderService.StaffLine(DISH_B, null, 1)), "少辣"));
        Order order = mustFindOrder(created.orderNo());

        // 牛肉面 1→2 份：4800→9600，加酸梅汤 2000 = 11600
        StaffOrderService.UpdateItemsResult r = staffOrderService.updateItems(order.getId(),
                new StaffOrderService.UpdateItemsRequest(
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 2),
                                new StaffOrderService.StaffLine(DISH_B, null, 1)), "加一份面"));
        assertEquals(11600L, r.payAmount(), "改单必须按新明细重新计价");
        assertEquals(2, r.items().size());

        Order after = mustFindOrder(created.orderNo());
        assertEquals(11600L, after.getOriginAmount());
        assertEquals(11600L, after.getPayAmount());
        assertEquals(0, after.getStatus(), "改单后仍是待支付");
        assertEquals("加一份面", after.getRemark());

        // 支付明细同步重写为新的微信应收
        List<OrderPayment> pays = orderPaymentMapper.selectList(
                new LambdaQueryWrapper<OrderPayment>().eq(OrderPayment::getOrderId, order.getId()));
        assertEquals(1, pays.size());
        assertEquals(1, pays.get(0).getPayChannel());
        assertEquals(11600L, pays.get(0).getAmount());

        // 留痕：改前 / 改后明细
        Long logs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id = ?"
                        + " AND module = 'order' AND action = 'staff_update_items' AND target_id = ?",
                Long.class, merchantId, order.getId());
        assertEquals(Long.valueOf(1L), logs, "改单必须写操作日志（纠纷还原全靠它）");

        // 结账后再改 → 拒绝
        staffOrderService.settle(new StaffOrderService.SettleRequest(
                created.orderNo(), List.of(p(5, 11600L)), null));
        BizException e = assertThrows(BizException.class, () -> staffOrderService.updateItems(
                order.getId(), new StaffOrderService.UpdateItemsRequest(
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), null)));
        assertEquals(3007, e.getCode(), "已支付订单只能走退款，不能回改");
    }

    /* ==================== helpers ==================== */

    private StaffOrderService.SettlePayment p(int channel, long amount) {
        return new StaffOrderService.SettlePayment(channel, amount);
    }

    @Test
    @DisplayName("会话账单：待结/已结分段正确，cooking 跟随厨房单，未开台明确拒绝")
    void sessionBillSegmentsPaidAndPending() {
        // 没开过台的桌：明确拒绝而不是返回空账单（空账单会让结账页收一笔 0 元）
        assertThrows(BizException.class, () -> staffOrderService.sessionBill(TABLE_A2));

        TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));

        // 单 A：牛肉面×1（4800 分）—— 点了还没结
        StaffOrderService.CreateResult a = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), ""));
        // 单 B：酸梅汤×2（4000 分）—— 当场现金结清（结账即推厨房 → cooking = true）
        StaffOrderService.CreateResult b = staffOrderService.create(
                new StaffOrderService.CreateRequest(open.sessionNo(),
                        List.of(new StaffOrderService.StaffLine(DISH_B, null, 2)), ""));
        staffOrderService.settle(new StaffOrderService.SettleRequest(b.orderNo(),
                List.of(new StaffOrderService.SettlePayment(5, 4000L)), null));

        StaffOrderService.SessionBillView bill = staffOrderService.sessionBill(TABLE_A1);
        assertEquals(open.sessionNo(), bill.sessionNo());
        assertEquals(2, bill.orders().size(), "两单都进账单（待支付也是台面上的消费）");
        assertEquals(8800L, bill.originAmount());
        assertEquals(0L, bill.discountAmount());
        assertEquals(4000L, bill.paidAmount(), "已结 = 已支付订单实付");
        assertEquals(4800L, bill.payableAmount(), "待结 = 待支付订单应付");

        assertEquals(2, bill.lines().size());
        StaffOrderService.SessionLineView noodle = bill.lines().stream()
                .filter(l -> l.dishName().contains("牛肉面")).findFirst().orElseThrow();
        assertEquals(a.orderNo(), noodle.orderNo());
        assertEquals(0, noodle.orderStatus());
        assertFalse(noodle.cooking(), "未支付不推厨房单，cooking=false");
        StaffOrderService.SessionLineView drink = bill.lines().stream()
                .filter(l -> l.dishName().contains("酸梅汤")).findFirst().orElseThrow();
        assertEquals(b.orderNo(), drink.orderNo());
        assertEquals(2, drink.qty());
        assertTrue(drink.cooking(), "结账即推厨房单（待制作），cooking=true");
    }

    private int settleReject(String orderNo, List<StaffOrderService.SettlePayment> payments,
                             Long memberId) {
        BizException e = assertThrows(BizException.class, () -> staffOrderService.settle(
                new StaffOrderService.SettleRequest(orderNo, payments, memberId)));
        return e.getCode();
    }

    private Order mustFindOrder(String orderNo) {
        Order o = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        assertNotNull(o);
        return o;
    }

    private DiningSession session(String sessionNo) {
        return sessionMapper.selectOne(new LambdaQueryWrapper<DiningSession>()
                .eq(DiningSession::getSessionNo, sessionNo));
    }

    private void insertTable(long id, String no, String token) {
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no,"
                        + " seats, qr_token, status) VALUES (?,?,?,?,?,4,?,0)",
                id, merchantId, SHOP, AREA, no, token);
    }

    private void insertDish(long id, String name, long price) {
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, status, sold_out)"
                        + " VALUES (?,?,?,?,1,?,1,0)",
                id, merchantId, SHOP, name, price);
    }

    private void login(long userId) {
        FixtureActors.admin(jdbc,merchantId,userId);
    }

    /* ==================== CR25-008：店员代客下单的 SKU 规格回归 ==================== */

    @Test
    @DisplayName("CR25-008：代客下单带 skuId 必须收规格加价，快照留住 skuId（不静默降级）")
    void review_staffMustRetainSkuPrice() {
        long skuId = 87399L;
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status) VALUES (?,?,?,'review-large',500,1)", skuId, merchantId, DISH_A);
        try {
            var open = tableService.open(new TableService.OpenRequest(TABLE_A1, 3));
            var created = staffOrderService.create(new StaffOrderService.CreateRequest(open.sessionNo(),
                List.of(new StaffOrderService.StaffLine(DISH_A, skuId, 1)), "review"));
            assertEquals(5300L, created.payAmount(), "48 元菜品的大份（SKU +500）必须按 53 元成交");

            Order order = mustFindOrder(created.orderNo());
            assertEquals(5300L, order.getPayAmount());
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT sku_id, unit_price, payable_amount FROM order_item"
                            + " WHERE order_id = ? AND parent_item_id IS NULL",
                    order.getId());
            assertEquals(skuId, ((Number) row.get("sku_id")).longValue(),
                    "订单快照必须留住 skuId（退款/后厨按行还原规格）");
            assertEquals(5300L, ((Number) row.get("unit_price")).longValue(), "行单价含规格加价");
            assertEquals(5300L, ((Number) row.get("payable_amount")).longValue());
        } finally {
            jdbc.update("DELETE FROM sku WHERE id=?", skuId);
        }
    }

    @Test
    @DisplayName("CR25-008：同菜多规格各自成行不合并、加价分别计价；改单保留规格并重算；结账守恒收口")
    void staffMultiSkuSameDishStaysSeparateOnCreateAndUpdate() {
        long large = 87397L;
        long small = 87398L;
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status)"
                + " VALUES (?,?,?,'cr25-large',500,1)", large, merchantId, DISH_A);
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status)"
                + " VALUES (?,?,?,'cr25-small',100,1)", small, merchantId, DISH_A);
        try {
            TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A2, 2));

            // 大份×1 + 小份×2 + 大份再×1：同规格第二行合并数量，不同规格绝不并成一行
            StaffOrderService.CreateResult created = staffOrderService.create(
                    new StaffOrderService.CreateRequest(open.sessionNo(),
                            List.of(new StaffOrderService.StaffLine(DISH_A, large, 1),
                                    new StaffOrderService.StaffLine(DISH_A, small, 2),
                                    new StaffOrderService.StaffLine(DISH_A, large, 1)), null));
            // (4800+500)×2 + (4800+100)×2 = 10600 + 9800 = 20400
            assertEquals(20400L, created.payAmount(), "两个规格各自计价：大份 5300×2 + 小份 4900×2");

            Order order = mustFindOrder(created.orderNo());
            List<Map<String, Object>> rows = parentRows(order.getId());
            assertEquals(2, rows.size(), "同菜不同规格是两行，不许按 dishId 合并");
            Map<String, Object> largeRow = rowOf(rows, large);
            Map<String, Object> smallRow = rowOf(rows, small);
            assertEquals(2, ((Number) largeRow.get("qty")).intValue(), "同规格两行合并数量");
            assertEquals(5300L, ((Number) largeRow.get("unit_price")).longValue());
            assertEquals(10600L, ((Number) largeRow.get("payable_amount")).longValue());
            assertEquals(2, ((Number) smallRow.get("qty")).intValue());
            assertEquals(4900L, ((Number) smallRow.get("unit_price")).longValue());
            assertEquals(9800L, ((Number) smallRow.get("payable_amount")).longValue());

            // 改单：大份×2、小份×1 —— 规格键保留并按含加价单价重算：5300×2 + 4900 = 15500
            StaffOrderService.UpdateItemsResult upd = staffOrderService.updateItems(order.getId(),
                    new StaffOrderService.UpdateItemsRequest(
                            List.of(new StaffOrderService.StaffLine(DISH_A, large, 2),
                                    new StaffOrderService.StaffLine(DISH_A, small, 1)), "改规格数量"));
            assertEquals(15500L, upd.payAmount(), "改单按含规格加价的单价重新计价");
            assertEquals(2, upd.items().size(), "改单后仍是两行规格");

            Order after = mustFindOrder(created.orderNo());
            assertEquals(15500L, after.getPayAmount());
            assertEquals(15500L, after.getOriginAmount());
            assertEquals(15500L, session(open.sessionNo()).getTotalAmount(),
                    "会话累计按改单差额调整（20400 → 15500，R5）");

            rows = parentRows(order.getId());
            assertEquals(2, rows.size(), "改单重建后规格行仍各自保留");
            assertEquals(2, ((Number) rowOf(rows, large).get("qty")).intValue());
            assertEquals(1, ((Number) rowOf(rows, small).get("qty")).intValue());
            assertEquals(5300L, ((Number) rowOf(rows, large).get("unit_price")).longValue(),
                    "改单后的快照仍含规格加价");

            // 结账守恒收口：按新应付 15500 全现金结清，会话保留
            StaffOrderService.SettleResult settled = staffOrderService.settle(
                    new StaffOrderService.SettleRequest(created.orderNo(),
                            List.of(p(5, 15500L)), null));
            assertEquals(15500L, settled.payAmount());
            assertEquals(1, session(open.sessionNo()).getStatus(), "先付后继续用餐，显式清台才终结");
        } finally {
            jdbc.update("DELETE FROM sku WHERE id IN (?, ?)", large, small);
        }
    }

    @Test
    @DisplayName("CR25-008：skuId 不属于该菜品 / 规格停用时明确拒绝，不按基础价静默落单")
    void staffRejectsInvalidSkuExplicitly() {
        long foreign = 87396L;   // 挂在 DISH_B 名下的规格
        jdbc.update("INSERT INTO sku (id,merchant_id,dish_id,spec_signature,price_delta,status)"
                + " VALUES (?,?,?,'cr25-foreign',500,1)", foreign, merchantId, DISH_B);
        try {
            TableService.OpenResult open = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));

            // 下单：DISH_A 点了 DISH_B 的规格 → 明确拒绝（不能按 DISH_A 基础价静默落单）
            BizException crossDish = assertThrows(BizException.class, () -> staffOrderService.create(
                    new StaffOrderService.CreateRequest(open.sessionNo(),
                            List.of(new StaffOrderService.StaffLine(DISH_A, foreign, 1)), null)));
            assertEquals(1000, crossDish.getCode());

            // 正常开一单（不带规格），改单时塞进跨菜品规格 → 同样拒绝
            StaffOrderService.CreateResult created = staffOrderService.create(
                    new StaffOrderService.CreateRequest(open.sessionNo(),
                            List.of(new StaffOrderService.StaffLine(DISH_A, null, 1)), null));
            Order order = mustFindOrder(created.orderNo());
            BizException onUpdate = assertThrows(BizException.class, () -> staffOrderService.updateItems(
                    order.getId(), new StaffOrderService.UpdateItemsRequest(
                            List.of(new StaffOrderService.StaffLine(DISH_A, foreign, 1)), null)));
            assertEquals(1000, onUpdate.getCode(), "改单路径同样拒绝跨菜品规格");

            // 停用规格（下单路径）→ 拒绝
            jdbc.update("UPDATE sku SET status = 0 WHERE id = ?", foreign);
            BizException disabled = assertThrows(BizException.class, () -> staffOrderService.create(
                    new StaffOrderService.CreateRequest(open.sessionNo(),
                            List.of(new StaffOrderService.StaffLine(DISH_B, foreign, 1)), null)));
            assertEquals(1000, disabled.getCode());

            // 被拒的改单不留痕迹：订单仍是一行基础价牛肉面 4800
            assertEquals(4800L, mustFindOrder(created.orderNo()).getPayAmount());
            assertEquals(1, parentRows(order.getId()).size());
        } finally {
            jdbc.update("DELETE FROM sku WHERE id = ?", foreign);
        }
    }

    private List<Map<String, Object>> parentRows(Long orderId) {
        return jdbc.queryForList(
                "SELECT sku_id, qty, unit_price, payable_amount FROM order_item"
                        + " WHERE order_id = ? AND parent_item_id IS NULL ORDER BY sort",
                orderId);
    }

    private Map<String, Object> rowOf(List<Map<String, Object>> rows, long skuId) {
        return rows.stream()
                .filter(r -> ((Number) r.get("sku_id")).longValue() == skuId)
                .findFirst().orElseThrow();
    }
}
