package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.service.PayConfirmTxService;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C 端订单补全链路（接口清单 M15 算价 / M17 加菜 / M19 详情 / M20 列表 / M22 支付轮询）。
 *
 * <p>验证这条链路上最容易出错的三件事：
 * <ol>
 *   <li><b>M15 与 M14 必须同一个数</b>（轻量版另写一套算价 = 购物车与结算页对不上）；</li>
 *   <li><b>M17 加菜不重享整单权益、且幂等</b>（重享 = 重复让利；重复提交 = 加出两份菜）；</li>
 *   <li><b>M22 轮询要能兜住"钱已收、单未确认"的窗口</b>（回调两段事务中间崩掉，
 *       不兜的话顾客付了钱、储值被解冻、菜也没做）。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("C 端订单补全（算价 / 加菜 / 详情 / 列表 / 支付轮询）")
class MiniOrderFlowTest {

    private static final String MERCHANT_NO = "T0007";
    private static final long TABLE_ID = 90601L;

    /** 单品：原价 50 元，会员价 40 元 */
    private static final long DISH_A = 71061L;
    /** 单品：30 元，无会员价 */
    private static final long DISH_B = 71062L;
    /** 套餐：88 元，会员价必须为空 */
    private static final long COMBO_C = 71063L;

    private static final long SHOP = 70061L;
    private static final long SESSION = 76001L;

    private static final long MEMBER = 72061L;
    /** 另一个会员：横向越权用 */
    private static final long MEMBER_OTHER = 72062L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OrderService orderService;
    @Autowired
    private MiniOrderController miniOrderController;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private PaymentService paymentService;
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private TableService tableService;
    @Autowired
    private com.dining.saas.module.order.service.RefundService refundService;

    private Long merchantId;

    @Autowired org.springframework.transaction.PlatformTransactionManager lifecycleTxManager;
    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', 'C端订单补全测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc,merchantId);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "会话夹具门店90601", 1);
        FixtureShopOpening.opened(jdbc,lifecycleTxManager,merchantId,SHOP,76980L);
        FixtureShopCalendar.set(jdbc,lifecycleTxManager,merchantId,SHOP,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T90601", "qrtk90601");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION, merchantId, SHOP, TABLE_ID, "SN90601");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, SHOP, "红烧肉", 5000L, 4000L);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_B, merchantId, SHOP, "招牌例汤", 3000L, null);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,2,?,?,1,0)", COMBO_C, merchantId, SHOP, "双人套餐", 8800L, null);

        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 74061L, merchantId, COMBO_C, DISH_A, 1, 0);
        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 74062L, merchantId, COMBO_C, DISH_B, 2, 1);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-mini-order-flow", "测试顾客");
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER_OTHER, merchantId, "o-mini-order-other", "隔壁顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", 73061L, merchantId, MEMBER, 3000L, 500L);

        // 已验证通过的支付配置 —— 需要微信收款的订单必须有它。
        // 私钥必须是真 RSA PEM：stub 网关与 paySign 都会解析它，假串直接失败
        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                79061L, merchantId, "wxappid-mini-flow", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(privateKeyPem()),
                "MINIFLOWSERIAL1", "miniflowtoken1aaaaaaaaaaaaaaaa");


        // 明确模拟已扫描本测试桌码；不为其他身份或会话隐式授予绑定。
        jdbc.update("INSERT INTO dining_session_participant (id,merchant_id,session_id,principal_type,principal_id) VALUES (?, ?,?,'MEMBER',?)",
                MEMBER, merchantId, SESSION, MEMBER);

        loginAs(MEMBER);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        for(String table:java.util.List.of("shop_calendar_request","shop_calendar_rule","shop_calendar"))jdbc.update("DELETE FROM "+table+" WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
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
        jdbc.update("DELETE FROM dining_session_participant WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== M15 轻量算价 ==================== */

    @Test
    @DisplayName("M15 与 M14 同一个数：origin/discount 必须一致（同源 SettlementEngine）")
    void summaryMatchesPreview() {
        List<OrderService.Line> items = List.of(
                new OrderService.Line(DISH_A, 2), new OrderService.Line(DISH_B, 1));

        OrderService.SummaryResult s = orderService.summary(items);
        OrderService.PreviewResult p = orderService.preview(req(MEMBER, items, 0L, false));

        assertEquals(p.originAmount(), s.originAmount(), "原价必须同源");
        assertEquals(p.discountAmount(), s.discountAmount(), "会员价优惠必须同源");
        // 50*2 + 30 = 130 元，会员价省 (50-40)*2 = 20 元
        assertEquals(13000L, s.originAmount());
        assertEquals(2000L, s.discountAmount());
        assertEquals(11000L, s.payableAmount());
    }

    @Test
    @DisplayName("M15 套餐不叠加会员价；售罄走与下单同一入口的 3xxx 拒绝")
    void summaryComboAndSoldOut() {
        OrderService.SummaryResult s = orderService.summary(
                List.of(new OrderService.Line(COMBO_C, 1)));
        assertEquals(8800L, s.originAmount());
        assertEquals(0L, s.discountAmount(), "套餐不享会员价");

        jdbc.update("UPDATE dish SET sold_out = 1 WHERE id = ?", DISH_B);
        BizException e = assertThrows(BizException.class,
                () -> orderService.summary(List.of(new OrderService.Line(DISH_B, 1))));
        assertEquals(3002, e.getCode(), "售罄要在购物车阶段就报给顾客，别等下单");
        assertTrue(e.getMessage().contains("已售罄"), "msg 写给人看: " + e.getMessage());
    }

    /* ==================== M17 加菜 ==================== */

    @Test
    @DisplayName("M17 加菜：同 session 生成新单独立支付，不重享整单权益，会员价照常生效")
    void addDishCreatesIndependentOrder() {
        Order src = paidSourceOrder();

        OrderService.AddDishResult r = orderService.addDish(src.getOrderNo(), MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)));

        assertNotEquals(src.getOrderNo(), r.orderNo(), "加菜是新单，不污染已结算订单的七段金额");
        assertEquals(5000L, r.originAmount());
        assertEquals(1000L, r.discountAmount(), "会员价属价格口径，加菜照常生效");
        assertEquals(0L, r.pointAmount(), "加菜不重享整单权益：不用积分");
        assertEquals(0L, r.storedPrincipalAmount(), "加菜不重享整单权益：不用储值");
        assertEquals(0L, r.storedGiftAmount());
        assertEquals(4000L, r.wxpayAmount(), "加菜部分全额走微信，走 M21 拉起");
        assertEquals(4000L, r.payAmount());
        assertEquals(0, r.status(), "新单待支付，15 分钟窗口独立计算");

        Order added = orderMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query
                .LambdaQueryWrapper<Order>().eq(Order::getOrderNo, r.orderNo()));
        assertEquals(src.getSessionId(), added.getSessionId(), "同 session：后厨按桌聚合出餐");
        assertEquals(src.getShopId(), added.getShopId());
        assertEquals(MEMBER, added.getMemberId());
        assertTrue(added.getRemark().contains(src.getOrderNo()), "remark 要能溯源到原单: "
                + added.getRemark());

        assertEquals(1, r.addedItems().size());
        assertEquals("红烧肉", r.addedItems().get(0).dishName());
        assertEquals(4000L, r.addedItems().get(0).payableAmount(), "行应付 = 5000 - 会员价 1000");
    }

    @Test
    @DisplayName("M17 未支付的订单不能加菜（3007），msg 告诉顾客先付款")
    void addDishRejectedWhenUnpaid() {
        Order unpaid = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 2)), 0L, false));   // wxpay>0 → status=0

        BizException e = assertThrows(BizException.class, () -> orderService.addDish(
                unpaid.getOrderNo(), MEMBER, List.of(new OrderService.Line(DISH_B, 1))));
        assertEquals(3007, e.getCode());
        assertTrue(e.getMessage().contains("还未支付"), "msg 写给人看: " + e.getMessage());
    }

    @Test
    @DisplayName("M17 幂等：同 orderNo 同一批菜重复提交返回首单，库里只有一张加菜单")
    void addDishIdempotent() {
        Order src = paidSourceOrder();
        MiniOrderController.AddDishRequest body = new MiniOrderController.AddDishRequest(
                List.of(new OrderService.Line(DISH_B, 1)));

        var first = miniOrderController.addDish(src.getOrderNo(), body);
        // 幂等命中按方法返回类型反序列化 —— 调用方拿到的仍是 Result，
        // 不能是 LinkedHashMap（代理边界会 ClassCast，本地调用直接炸）
        var repeated = miniOrderController.addDish(src.getOrderNo(), body);

        assertEquals(0, first.getCode());
        assertEquals(0, repeated.getCode());
        assertEquals(first.getData().orderNo(), repeated.getData().orderNo(),
                "重复提交必须返回首单，不能加出第二份菜");

        Integer addCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `order` WHERE merchant_id = ? AND remark LIKE '加菜（原单 %'",
                Integer.class, merchantId);
        assertEquals(1, addCount, "同参数重复提交只允许一张加菜单");
    }

    @Test
    @DisplayName("M17 不能给别人订单加菜（横向越权 3010）；订单不存在 3000")
    void addDishOwnership() {
        Order src = paidSourceOrder();

        BizException e = assertThrows(BizException.class, () -> orderService.addDish(
                src.getOrderNo(), MEMBER_OTHER, List.of(new OrderService.Line(DISH_B, 1))));
        assertEquals(3010, e.getCode());

        BizException e2 = assertThrows(BizException.class, () -> orderService.addDish(
                "O_NOT_EXIST_9999", MEMBER, List.of(new OrderService.Line(DISH_B, 1))));
        assertEquals(3000, e2.getCode());
    }

    /* ==================== M19 订单详情 ==================== */

    @Test
    @DisplayName("M19 详情四段齐全：明细按 sort、套餐子行带回 parentItemId、渠道名由接口下发")
    void detailHasFourSections() {
        // 套餐 88 元 + 储值 3000+500 → 微信 5300：一张单同时覆盖套餐拆行与三渠道支付
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(COMBO_C, 1)), 0L, true));
        orderService.confirmPaid(order.getOrderNo());
        OrderService.OrderDetail d = orderService.detail(order.getOrderNo(), MEMBER);

        assertEquals(order.getOrderNo(), d.orderNo());
        assertEquals(1, d.status());
        // 金额守恒：行应付合计 == 实付
        long itemsPayable = d.items().stream()
                .mapToLong(OrderService.OrderDetail.ItemLine::payableAmount).sum();
        assertEquals(d.payAmount(), itemsPayable, "行应付之和必须等于整单实付");

        // 套餐父行 + 两个子行
        assertEquals(3, d.items().size());
        OrderService.OrderDetail.ItemLine parent = d.items().get(0);
        assertEquals(1, parent.isCombo());
        assertNull(parent.parentItemId());
        for (OrderService.OrderDetail.ItemLine child : d.items().subList(1, 3)) {
            assertNotNull(child.parentItemId(), "子行必须指回父行，前端才能分组渲染套餐");
            assertEquals(0, child.isCombo());
            assertEquals(0L, child.payableAmount(), "子菜品不单独计价");
        }

        // 支付明细带渠道名；金额为 0 的渠道不落（微信/本金/赠送金各一段，无积分段）
        assertEquals(3, d.payments().size());
        for (OrderService.OrderDetail.PaymentLine p : d.payments()) {
            assertNotNull(p.channelName());
            assertTrue(p.amount() > 0);
        }
        assertTrue(d.payments().stream().anyMatch(p -> "微信支付".equals(p.channelName())));
        assertTrue(d.payments().stream().anyMatch(p -> "储值本金".equals(p.channelName())));
        assertTrue(d.payments().stream().anyMatch(p -> "储值赠送金".equals(p.channelName())));
    }

    @Test
    @DisplayName("M19 不暴露表主键；只能看自己的单（3010）；查无此单 3000")
    void detailNoPrimaryKeyLeak() {
        Order src = paidSourceOrder();

        // 对外 DTO 不带任何表主键字段（orderNo 是对外唯一标识）
        assertTrue(java.util.Arrays.stream(OrderService.OrderDetail.class.getRecordComponents())
                .noneMatch(c -> c.getName().equals("id")), "详情响应不允许出现主键 id");

        BizException e = assertThrows(BizException.class,
                () -> orderService.detail(src.getOrderNo(), MEMBER_OTHER));
        assertEquals(3010, e.getCode(), "横向越权：别人的单不能看");

        BizException e2 = assertThrows(BizException.class,
                () -> orderService.detail("O_NOT_EXIST_9999", MEMBER));
        assertEquals(3000, e2.getCode());
    }

    /* ==================== M20 我的订单列表 ==================== */

    @Test
    @DisplayName("M20 只看得到自己的单，摘要带行数与首菜名，支持状态过滤")
    void myListOnlyMine() {
        Order combo = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(COMBO_C, 1)), 0L, false));   // 待支付
        Order paid = paidSourceOrder();                                     // 已支付（全额储值）
        orderService.addDish(paid.getOrderNo(), MEMBER,
                List.of(new OrderService.Line(DISH_B, 1)));                 // 加菜单（待支付）

        PageResult<OrderService.OrderSummary> all = orderService.myList(MEMBER, 1, 20, null);
        assertEquals(3, all.getTotal());
        assertEquals(3, all.getRecords().size());
        assertTrue(all.getRecords().stream().allMatch(s -> s.firstDishName() != null));

        // 套餐单的摘要：父行计 1 行，首菜名是套餐名
        OrderService.OrderSummary comboRow = all.getRecords().stream()
                .filter(s -> s.orderNo().equals(combo.getOrderNo())).findFirst().orElseThrow();
        assertEquals(1, comboRow.itemCount(), "itemCount 计父行，套餐子行不算");
        assertEquals("双人套餐", comboRow.firstDishName());

        // 状态过滤：只有已支付那张
        PageResult<OrderService.OrderSummary> paidOnly = orderService.myList(MEMBER, 1, 20, 1);
        assertEquals(1, paidOnly.getTotal());
        assertEquals(paid.getOrderNo(), paidOnly.getRecords().get(0).orderNo());

        // 别的会员一张都看不到
        assertEquals(0, orderService.myList(MEMBER_OTHER, 1, 20, null).getTotal());
    }

    @Test
    @DisplayName("M20 分页：page/pageSize 生效；非法分页参数返回 1000")
    void myListPaging() {
        orderService.create(req(MEMBER, List.of(new OrderService.Line(DISH_A, 1)), 0L, false));
        orderService.create(req(MEMBER, List.of(new OrderService.Line(DISH_A, 2)), 0L, false));
        orderService.create(req(MEMBER, List.of(new OrderService.Line(DISH_A, 3)), 0L, false));

        PageResult<OrderService.OrderSummary> p1 = orderService.myList(MEMBER, 1, 2, null);
        assertEquals(3, p1.getTotal());
        assertEquals(2, p1.getRecords().size());
        assertEquals(1, orderService.myList(MEMBER, 2, 2, null).getRecords().size());

        BizException e1 = assertThrows(BizException.class,
                () -> orderService.myList(MEMBER, 0, 20, null));
        assertEquals(1000, e1.getCode());
        BizException e2 = assertThrows(BizException.class,
                () -> orderService.myList(MEMBER, 1, 101, null));
        assertEquals(1000, e2.getCode(), "pageSize 最大 100");
    }

    /* ==================== M22 支付结果轮询 ==================== */

    @Test
    @DisplayName("M22 待支付 → paid=false；支付确认后 → paid=true")
    void payStatusReflectsOrderState() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));   // 8500 走微信 → status=0

        OrderService.PayStatusResult before = orderService.payStatus(order.getOrderNo(), MEMBER);
        assertEquals(0, before.status());
        assertEquals("待支付", before.statusName());
        assertFalse(before.paid());

        orderService.confirmPaid(order.getOrderNo());

        OrderService.PayStatusResult after = orderService.payStatus(order.getOrderNo(), MEMBER);
        assertEquals(1, after.status());
        assertTrue(after.paid());
    }

    @Test
    @DisplayName("M22 兜底：payment_order 已收款但 confirmPaid 未跑完，轮询要把窗口补上")
    void payStatusSelfHealsCrashedCallback() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());

        // 模拟回调两段事务中间崩掉：markPaid 已提交，confirmPaid 没跑
        paymentOrderMapper.markPaid(order.getOrderNo(), "TXSELFHEAL0001");

        OrderService.PayStatusResult r = orderService.payStatus(order.getOrderNo(), MEMBER);

        assertTrue(r.paid(), "钱已收到，轮询必须报已支付");
        assertEquals(1, r.status());

        // 补偿真正生效：订单已置已支付、储值冻结已销账
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE order_no = ?",
                Integer.class, order.getOrderNo()));
        StoredAccount acc = account();
        assertEquals(0L, acc.getFrozenPrincipal(), "confirmPaid 的销账必须被补上");
        assertEquals(0L, acc.getFrozenGift());

        // 再轮询一次也稳：confirmPaid 幂等，不会重复扣
        OrderService.PayStatusResult again = orderService.payStatus(order.getOrderNo(), MEMBER);
        assertTrue(again.paid());
    }

    @Test
    @DisplayName("M22 已取消订单 paid=false；他人订单 3010")
    void payStatusEdgeCases() {
        Order order = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false));
        orderService.cancel(order.getOrderNo());

        OrderService.PayStatusResult r = orderService.payStatus(order.getOrderNo(), MEMBER);
        assertEquals(4, r.status());
        assertFalse(r.paid(), "已取消不算已支付");

        BizException e = assertThrows(BizException.class,
                () -> orderService.payStatus(order.getOrderNo(), MEMBER_OTHER));
        assertEquals(3010, e.getCode());
    }

    @Test
    @DisplayName("R5 会话累计口径：下单即计入（含未付）；取消冲正；支付不重复；退款扣减；全付后清台放行")
    void selfPaidSessionAccumulatesAndClearReleases() {
        jdbc.update("UPDATE dining_table SET session_id = ? WHERE id = ?", SESSION, TABLE_ID);

        // ① 下单即计入（M13 契约「累计消费含未支付订单」）——点单当下看板/顾客端就有数
        Order wx = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false));   // 会员价 40 → wxpay
        assertEquals(0, wx.getStatus());
        assertEquals(4000L, sessionTotal(), "未支付单也计入会话累计（R5 下单即计入）");
        assertFalse(boardTable().session().allPaid(), "有待付单 → allPaid=false");
        BizException e = assertThrows(BizException.class,
                () -> FixtureActors.withAdmin(jdbc,()->tableService.close(new TableService.CloseRequest(TABLE_ID))));
        assertTrue(e.getMessage().contains("未结账"), "msg 写给人看: " + e.getMessage());

        // ② 取消冲正：下单计入的金额退回
        orderService.cancel(wx.getOrderNo());
        assertEquals(0L, sessionTotal(), "取消后累计冲正");
        assertTrue(boardTable().session().allPaid(), "无待付单 → allPaid=true");

        // ③ 重新下单 → 支付回调不重复计入（与 R8 的「只累计一次」衔接）
        Order wx2 = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_A, 1)), 0L, false));
        assertEquals(4000L, sessionTotal());
        FixtureActors.prepay(jdbc, paymentService, wx2.getOrderNo());                          // 退款需 PaymentOrder
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(wx2.getOrderNo()), "420000-e2e-r5");
        assertEquals(4000L, sessionTotal(), "支付确认不重复累计（下单时已计入）");

        // ④ 全储值即时支付同样只计一次
        Order stored = orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_B, 1)), 0L, true));
        assertEquals(1, stored.getStatus());
        assertEquals(7000L, sessionTotal());

        // ⑤ 退款扣减：退掉 ¥40 的菜 → 会话显示净额 ¥30
        Long itemId = jdbc.queryForObject(
                "SELECT id FROM order_item WHERE order_id ="
                        + " (SELECT id FROM `order` WHERE order_no = ?) AND dish_id = ?",
                Long.class, wx2.getOrderNo(), DISH_A);
        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                wx2.getOrderNo(),
                List.of(new com.dining.saas.module.order.service.RefundService.RefundLine(itemId, 1)),
                "E2E净额口径", null));
        assertEquals(3000L, sessionTotal(), "退款完成后扣减（¥36 退 ¥32 → 显示 ¥4 同理）");

        // ⑥ 全付会话清台放行：会话就地终结、桌台释放——顾客自付桌不再永久锁死
        TableService.CloseResult r = FixtureActors.withAdmin(jdbc,()->tableService.close(new TableService.CloseRequest(TABLE_ID)));
        assertEquals(0, r.status());
        assertEquals(2, sessionStatus(), "清台时就地终结会话");
        assertNull(jdbc.queryForObject(
                "SELECT session_id FROM dining_table WHERE id = ?", Long.class, TABLE_ID),
                "桌台释放：session_id 必须清空");
    }

    /* ==================== helpers ==================== */

    /** 已支付的源订单：30 元单品全额储值 → status=1（create 内直接 confirm 并推 KDS） */
    private Order paidSourceOrder() {
        return orderService.create(req(MEMBER,
                List.of(new OrderService.Line(DISH_B, 1)), 0L, true));
    }

    private OrderService.CreateRequest req(Long memberId, List<OrderService.Line> items,
                                           long usePoint, boolean useStored) {
        return new OrderService.CreateRequest(SHOP, TABLE_ID, SESSION, memberId,
                items, usePoint, useStored, null);
    }

    private StoredAccount account() {
        return storedAccountMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, MEMBER));
    }

    private long sessionTotal() {
        return jdbc.queryForObject(
                "SELECT total_amount FROM dining_session WHERE id = ?", Long.class, SESSION);
    }

    private int sessionStatus() {
        return jdbc.queryForObject(
                "SELECT status FROM dining_session WHERE id = ?", Integer.class, SESSION);
    }

    private TableService.TableView boardTable() {
        TableService.ListView board = FixtureActors.withAdmin(jdbc,()->tableService.list(SHOP));
        return board.areas().get(0).tables().stream()
                .filter(t -> t.tableId() == TABLE_ID).findFirst().orElseThrow();
    }

    private void loginAs(Long memberId) {
        CurrentUser cu = new CurrentUser();
        cu.setUserId(memberId);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        cu.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM member WHERE id=?",Integer.class,memberId));
        UserContext.set(cu);
    }

    /** 真 RSA 私钥 PEM：stub 网关会解析它，写假串 prepay 直接失败 */
    private String privateKeyPem() {
        try {
            java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return "-----BEGIN PRIVATE KEY-----\n"
                    + java.util.Base64.getMimeEncoder(64, "\n".getBytes())
                    .encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
