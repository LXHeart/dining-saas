package com.dining.saas;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.kitchen.entity.KitchenOrder;
import com.dining.saas.module.kitchen.entity.KitchenOrderItem;
import com.dining.saas.module.kitchen.mapper.KitchenOrderItemMapper;
import com.dining.saas.module.kitchen.mapper.KitchenOrderMapper;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.OrderItem;
import com.dining.saas.module.order.mapper.OrderItemMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PayConfirmTxService;
import com.dining.saas.security.CurrentUser;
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
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 后厨 KDS —— 验证三件最容易做错的事：
 *
 * <ol>
 *   <li><b>套餐必须展开成子菜品推给后厨</b>，父行不进厨房；</li>
 *   <li><b>退菜按「计价行」算钱、按「厨房行」划菜</b>，套餐子菜要顺着父行退钱、
 *       同组其他子菜一起划掉；</li>
 *   <li><b>只有付了钱的订单才推单</b>，未支付推单 = 顾客跑单了后厨已经做上了。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("后厨 KDS（推单 / 套餐展开 / 退菜划菜 / 断线补偿）")
class KitchenFlowTest {

    private static final String MERCHANT_NO = "T0010";
    private static final long TABLE_ID = 90701L;
    private static final long SESSION_ID = 90702L;

    /** 单品：50 元，会员价 40 元 */
    private static final long DISH_A = 79001L;
    /** 单品：30 元，无会员价 */
    private static final long DISH_B = 79002L;
    /** 套餐：88 元（含 A ×1、B ×2） */
    private static final long COMBO_C = 79003L;

    private static final long MEMBER = 79501L;
    private static final long ACCOUNT_ID = 79601L;
    private static final long PAY_CONFIG_ID = 79651L;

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
    private OrderService orderService;
    @Autowired
    private com.dining.saas.module.order.service.RefundService refundService;
    @Autowired
    private PaymentService paymentService;
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private KitchenService kitchenService;
    @Autowired
    private KitchenOrderMapper kitchenOrderMapper;
    @Autowired
    private KitchenOrderItemMapper kitchenOrderItemMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private DishMapper dishMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private com.dining.saas.module.kitchen.controller.AdminKitchenController kitchenController;

    private Long merchantId;
    @Autowired private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;
    @Autowired private com.dining.saas.module.merchant.service.OpeningCoverageEntryGate deploymentGate;
    private com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch menuLaunch;

    @BeforeEach
    void attachMenuLaunch(){menuLaunch=com.dining.saas.module.merchant.service.OpeningMenuSyntheticLaunch.attach(deploymentGate,jdbc);}

    @AfterEach
    void detachMenuLaunch(){if(menuLaunch!=null){menuLaunch.close();menuLaunch=null;}}

    @BeforeEach
    void setUp() {
        TenantContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', 'KDS测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90701", 1);
        FixtureEntitlements.active(jdbc,merchantId);
        FixtureShopOpening.opened(jdbc,fixtureTransactions,merchantId,70001L,70051L);
        FixtureShopCalendar.set(jdbc,fixtureTransactions,merchantId,70001L,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90701", "qrtk90701");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90701");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "招牌牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_B, merchantId, 70001L, "凉拌黄瓜", 3000L, null);
        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,2,?,?,1,0)", COMBO_C, merchantId, 70001L, "双人套餐", 8800L, null);
        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 79701L, merchantId, COMBO_C, DISH_A, 1, 0);
        jdbc.update("INSERT INTO combo_item (id, merchant_id, combo_id, dish_id, qty, sort)"
                + " VALUES (?,?,?,?,?,?)", 79702L, merchantId, COMBO_C, DISH_B, 2, 1);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-kds-test", "KDS测试顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER, 3000L, 500L);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                PAY_CONFIG_ID, merchantId, "wxappid-kds", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "KDSSERIAL000001", "kdtoken0001aaaaaaaaaaaaaaaaaaa");

        TenantContext.setTenantId(merchantId);
        FixtureActors.admin(jdbc,merchantId,K09_OPERATOR);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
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
        jdbc.update("DELETE FROM combo_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_admission_attempt WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 1. 推单时机 ==================== */

    @Test
    @DisplayName("未支付不推单 —— 付了钱才推给后厨")
    void pushOnlyAfterPaid() {
        Order order = orderService.create(req(List.of(line(DISH_A, 3)), true));

        assertNull(kitchenOrderMapper.findByOrderId(order.getId()),
                "还没付钱就推单，顾客跑单了后厨已经做上了");

        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-kds-test");

        assertNotNull(kitchenOrderMapper.findByOrderId(order.getId()));
    }

    @Test
    @DisplayName("重复推单只产生一张厨房单（回调重推 / 人工补推）")
    void pushIsIdempotent() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder first = kitchenOrderMapper.findByOrderId(order.getId());

        kitchenService.push(order.getId());
        kitchenService.push(order.getId());

        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM kitchen_order WHERE order_id = ?", Long.class, order.getId()));
        assertEquals(first.getKitchenNo(), kitchenOrderMapper.findByOrderId(order.getId()).getKitchenNo());
    }

    @Test
    @DisplayName("推单要落本地消息 —— 进程崩了还能补推")
    void pushWritesLocalMessage() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM local_message WHERE topic = 'kds.push' AND biz_key = ?",
                Long.class, ko.getKitchenNo());
        assertEquals(1L, n);
        assertEquals(merchantId, jdbc.queryForObject(
                "SELECT merchant_id FROM local_message WHERE biz_key = ?", Long.class, ko.getKitchenNo()),
                "消费端要靠这一列设置租户上下文");
    }

    @Test
    @DisplayName("推单落桌号快照 —— 后厨认桌靠它（W-OBS-N1）")
    void pushSnapshotsTableNo() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        assertEquals("T90701", ko.getTableNoSnapshot(),
                "桌台已接入，厨房单不该再留空桌号");
    }

    @Test
    @DisplayName("KDS 列表回填用餐人数（W-OBS-N1）")
    void pendingListFillsPax() {
        jdbc.update("UPDATE dining_session SET people_count = 3 WHERE id = ?", SESSION_ID);
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        KitchenOrder listed = kitchenService.pendingList().stream()
                .filter(k -> k.getId().equals(ko.getId())).findFirst().orElseThrow();
        assertEquals(3, listed.getPax(), "KDS 卡片的「N 人」应来自会话 people_count");
    }

    /* ==================== 2. 套餐展开 ==================== */

    @Test
    @DisplayName("套餐必须展开成子菜品推厨房，父行不进厨房")
    void comboExpandsToChildDishes() {
        Order order = paid(List.of(line(COMBO_C, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        List<KitchenOrderItem> items = kitchenService.items(ko.getId());

        assertEquals(2, items.size(), "套餐应展开为 牛肉面×1 + 黄瓜×2，父行不进厨房");
        assertTrue(items.stream().noneMatch(i -> "双人套餐".equals(i.getDishName())),
                "厨师看到「双人套餐×1」没法干活");
        assertEquals("招牌牛肉面", items.get(0).getDishName());
        assertEquals(1, items.get(0).getQty());
        assertEquals("凉拌黄瓜", items.get(1).getDishName());
        assertEquals(2, items.get(1).getQty());
        assertTrue(items.stream().allMatch(i -> Integer.valueOf(1).equals(i.getFromCombo())));

        // order_item_id 必须指回「计价行」（套餐父行）—— 子菜品行金额是 0，退钱要靠父行
        OrderItem parent = parentItems(order.getId()).get(0);
        assertTrue(items.stream().allMatch(i -> parent.getId().equals(i.getOrderItemId())));
    }

    @Test
    @DisplayName("普通菜品一行一厨房行，from_combo = 0")
    void normalDishPushesOneRow() {
        Order order = paid(List.of(line(DISH_A, 2)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        List<KitchenOrderItem> items = kitchenService.items(ko.getId());

        assertEquals(1, items.size());
        assertEquals(2, items.get(0).getQty());
        assertEquals(0, items.get(0).getFromCombo());
        assertEquals(parentItems(order.getId()).get(0).getId(), items.get(0).getOrderItemId());
    }

    /* ==================== 3. 退菜：钱按计价行，菜按厨房行 ==================== */

    @Test
    @DisplayName("退菜按行的应付金额算钱 —— 不是按原价")
    void refundItemUsesPayableAmount() {
        Order order = paid(List.of(line(DISH_A, 3)), true);
        KitchenOrderItem ki = kitchenService.items(
                kitchenOrderMapper.findByOrderId(order.getId()).getId()).get(0);

        KitchenService.RefundItemResult r = FixtureActors.refundKitchen(jdbc, kitchenService, refundService, ki.getId(), 1, "后厨估清");

        assertEquals(4000L, r.refundAmount(), "按原价退是 5000，按会员价应付退才是 4000");

        KitchenOrderItem after = kitchenOrderItemMapper.selectById(ki.getId());
        assertEquals(1, after.getRefundedQty());
        assertNotEquals(3, after.getStatus(), "退 1 份还剩 2 份，不能标记整行退完");
        assertEquals(ki.getStatus(), after.getStatus(), "部分退菜不该改变原本的制作状态");
    }

    @Test
    @DisplayName("退套餐里的一道子菜：按整份套餐退钱，同组其他子菜一起划掉")
    void refundComboChildRefundsWholeSetAndClearsSiblings() {
        Order order = paid(List.of(line(COMBO_C, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        List<KitchenOrderItem> items = kitchenService.items(ko.getId());

        KitchenService.RefundItemResult r = FixtureActors.refundKitchen(jdbc, kitchenService, refundService, items.get(0).getId(), 1, "牛肉面没有了");

        assertEquals(8800L, r.refundAmount(), "退的是一整份套餐，按套餐价退");
        assertEquals(2, r.touchedItemIds().size(), "同套餐的黄瓜也必须一起划掉，否则后厨屏幕残留");

        for (KitchenOrderItem row : kitchenService.items(ko.getId())) {
            assertEquals(row.getQty(), row.getRefundedQty());
            assertEquals(3, row.getStatus(), "已退菜");
        }
    }

    @Test
    @DisplayName("套餐内的菜必须按整份退 —— 不能退半份套餐里的菜")
    void comboChildMustRefundByWholeSet() {
        // 套餐 ×2：厨房里是 牛肉面×2（每份含 1）、黄瓜×4（每份含 2）
        Order order = paid(List.of(line(COMBO_C, 2)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        List<KitchenOrderItem> items = kitchenService.items(ko.getId());
        KitchenOrderItem cucumber = items.stream()
                .filter(i -> "凉拌黄瓜".equals(i.getDishName())).findFirst().orElseThrow();

        BizException e = assertThrows(BizException.class,
                () -> FixtureActors.refundKitchen(jdbc, kitchenService, refundService, cucumber.getId(), 1, "退一份黄瓜"));
        assertEquals(1000, e.getCode());
        assertTrue(e.getMessage().contains("整份"), "提示要说明每份含几份");

        // 退 2 份黄瓜 = 退 1 份套餐，这才合法
        KitchenService.RefundItemResult r = FixtureActors.refundKitchen(jdbc, kitchenService, refundService, cucumber.getId(), 2, "退一份套餐");
        assertEquals(8800L, r.refundAmount());
    }

    @Test
    @DisplayName("退菜数量超出剩余必须拒绝")
    void refundQtyBeyondRemainRejected() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrderItem ki = kitchenService.items(
                kitchenOrderMapper.findByOrderId(order.getId()).getId()).get(0);

        BizException e = assertThrows(BizException.class,
                () -> FixtureActors.refundKitchen(jdbc, kitchenService, refundService, ki.getId(), 2, "多退"));
        assertEquals(3008, e.getCode());
    }

    @Test
    @DisplayName("订单侧退款完成同步划厨房菜（W-OBS-N2：退款页/回调路径不走 KDS）")
    void orderRefundMarksKitchenRows() {
        Order order = paid(List.of(line(DISH_A, 2)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        OrderItem priced = parentItems(order.getId()).get(0);

        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                order.getOrderNo(),
                List.of(new com.dining.saas.module.order.service.RefundService.RefundLine(priced.getId(), 1)),
                "退款页部分退", null));

        KitchenOrderItem after = kitchenService.items(ko.getId()).get(0);
        assertEquals(1, after.getRefundedQty(), "订单侧退款也要把厨房行划掉 1 份，否则后厨白做");
        assertNotEquals(3, after.getStatus(), "还剩 1 份，不能整行标退完");
        assertEquals(1, jdbc.queryForObject(
                "SELECT refund_qty FROM order_item WHERE id = ?", Integer.class, priced.getId()));
    }

    @Test
    @DisplayName("取消作废厨房单时 refunded_qty 对齐全部份数（口径一致）")
    void cancelFillsRefundedQty() {
        Order order = paid(List.of(line(DISH_A, 2)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        kitchenService.cancelByOrder(order.getId());

        for (KitchenOrderItem row : kitchenService.items(ko.getId())) {
            assertEquals(row.getQty(), row.getRefundedQty(), "整单作废 = 全部份数划掉");
            assertEquals(3, row.getStatus());
        }
    }

    /* ==================== 4. 接单 / 划菜 / 完成 ==================== */

    @Test
    @DisplayName("接单把明细推进制作中，重复接单不回退")
    void acceptAdvancesItems() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        kitchenService.accept(ko.getId());
        assertEquals(1, kitchenOrderMapper.selectById(ko.getId()).getStatus());
        assertEquals(1, kitchenService.items(ko.getId()).get(0).getStatus());

        kitchenService.accept(ko.getId());
        assertEquals(1, kitchenOrderMapper.selectById(ko.getId()).getStatus(), "重复接单不能把状态倒退");
    }

    @Test
    @DisplayName("人工取消后的票迟到接单必须被 CAS 挡下 —— 不能复活成「全部明细已退的制作中票」")
    void acceptAfterManualCancelKeepsCancelled() {
        Order order = paid(List.of(line(DISH_A, 2)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        loginAsK09Operator();
        kitchenService.cancelManually(ko.getId(), 1, null);

        // 取消在先：accept 必须静默返回，不报错、不改数据
        kitchenService.accept(ko.getId());

        KitchenOrder after = kitchenOrderMapper.selectById(ko.getId());
        assertEquals(3, after.getStatus(), "已取消的票不能被迟到的接单覆盖回制作中");
        assertEquals(2, after.getCancelSource(), "人工取消标记不被覆写");
        assertNull(after.getAcceptedAt(), "迟到接单不落接单时间");
        for (KitchenOrderItem row : kitchenService.items(ko.getId())) {
            assertEquals(row.getQty(), row.getRefundedQty(), "明细仍全部划退");
            assertEquals(3, row.getStatus(), "已退明细不能被推回制作中");
        }

        // 并发交错的 SQL 层回归：读到 0 之后票被取消、CAS 才到 —— 必须抢不到行
        assertEquals(0, kitchenOrderMapper.acceptFromPending(ko.getId(), LocalDateTime.now()),
                "status=0 的 CAS 门在已取消的票上必须空手而归");
        assertEquals(3, kitchenOrderMapper.selectById(ko.getId()).getStatus());
    }

    @Test
    @DisplayName("还有菜没出品就不能整单完成 —— 防漏单")
    void cannotFinishWithUnfinishedItems() {
        Order order = paid(List.of(line(COMBO_C, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        BizException e = assertThrows(BizException.class, () -> kitchenService.finishOrder(ko.getId()));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("未出品"));

        for (KitchenOrderItem i : kitchenService.items(ko.getId())) {
            kitchenService.finishItem(i.getId());
        }
        kitchenService.finishOrder(ko.getId());
        assertEquals(2, kitchenOrderMapper.selectById(ko.getId()).getStatus());
    }

    @Test
    @DisplayName("全额退款必须同步作废厨房单（R01 后：已支付单只能走退款，不能取消）")
    void fullRefundCancelsKitchenOrder() {
        // 30 元刚好用满储值本金 → 全额储值订单，下单即已支付并推单
        Order order = orderService.create(req(List.of(line(DISH_B, 1)), true));
        assertEquals(Integer.valueOf(1), order.getStatus());
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        assertNotNull(ko, "全额储值订单下单即推单");

        // 已支付单直接取消必须被拒（CAS 门 0→4 只放行待支付）
        assertThrows(com.dining.saas.common.BizException.class,
                () -> orderService.cancel(order.getOrderNo()));

        // 整单退款后厨房单作废
        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                order.getOrderNo(), null, "整单退", null));
        assertEquals(3, kitchenOrderMapper.selectById(ko.getId()).getStatus(), "已取消");
    }

    /* ==================== 5. 断线补偿与估清 ==================== */

    @Test
    @DisplayName("K06 断线补偿：按更新时间拉增量")
    void compensatePullsIncremental() {
        Order order = paid(List.of(line(DISH_A, 1)), true);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());

        List<KitchenOrder> got = kitchenService.compensate(LocalDateTime.now().minusHours(1));
        assertTrue(got.stream().anyMatch(k -> k.getId().equals(ko.getId())),
                "断线期间的厨房单必须能被补拉回来");

        assertTrue(kitchenService.compensate(LocalDateTime.now().plusHours(1)).isEmpty());
    }

    @Test
    @DisplayName("K07 一键估清：同步 C 端置灰")
    void soldOutToggle() {
        kitchenService.setSoldOut(DISH_A, true);
        assertEquals(1, dishMapper.selectById(DISH_A).getSoldOut());
        assertNotNull(dishMapper.selectById(DISH_A).getSoldOutAt());

        kitchenService.setSoldOut(DISH_A, false);
        assertEquals(0, dishMapper.selectById(DISH_A).getSoldOut());

        // 估清的菜不能下单
        kitchenService.setSoldOut(DISH_B, true);
        BizException e = assertThrows(BizException.class,
                () -> orderService.create(req(List.of(line(DISH_B, 1)), false)));
        assertEquals(3002, e.getCode(), "售罄要返回 3xxx 业务码，msg 直接给顾客看");
    }

    /* ==================== 6. 人工取消票（K09，W-OBS-03 收尾） ==================== */

    /** K09 测试操作人（真实DB授权主体，保留既有取消审计id） */
    private static final long K09_OPERATOR = 79699L;

    private void loginAsK09Operator() {
        FixtureActors.admin(jdbc,merchantId,K09_OPERATOR);
    }

    private int kitchenCancelLogCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id = ? "
                        + "AND module = 'kitchen' AND action = 'cancel'",
                Integer.class, merchantId);
    }

    @Test
    @DisplayName("AC2/AC5/AC7：待接单票人工取消——置 3 落审计、看板消失、补偿可拉、钱务零变化")
    void manualCancelPendingTicket() {
        Order order = paid(List.of(line(DISH_A, 2)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        Long beforePay = order.getPayAmount();
        loginAsK09Operator();
        LocalDateTime since = LocalDateTime.now().minusSeconds(1);

        kitchenService.cancelManually(ko.getId(), 1, null);

        KitchenOrder after = kitchenOrderMapper.selectById(ko.getId());
        assertEquals(3, after.getStatus());
        assertEquals(2, after.getCancelSource(), "人工取消必须带 source=2 与退款撤票区分");
        assertEquals(1, after.getCancelReason());
        assertEquals(K09_OPERATOR, after.getCancelledBy());
        assertNotNull(after.getCancelledAt());

        for (KitchenOrderItem row : kitchenService.items(ko.getId())) {
            assertEquals(row.getQty(), row.getRefundedQty(), "明细与 cancelByOrder 同构：全部份数划退");
            assertEquals(3, row.getStatus());
        }

        // K01 不再出现；K06 以取消前时间点能补拉到终态（updated_at 天然覆盖）
        assertTrue(kitchenService.pendingList().stream().noneMatch(k -> k.getId().equals(ko.getId())));
        assertTrue(kitchenService.compensate(since).stream().anyMatch(
                k -> k.getId().equals(ko.getId()) && k.getStatus() == 3));

        // AC7：操作日志一条，before/after 完整（before/after_json 是 MySQL JSON 列，
        // 存储时会重排 key 序并规范化空格，断言走 JSON_EXTRACT 而不是字符串 contains）
        assertEquals(1, kitchenCancelLogCount());
        assertEquals(K09_OPERATOR, jdbc.queryForObject(
                "SELECT user_id FROM admin_operation_log WHERE merchant_id = ? "
                        + "AND module = 'kitchen' AND action = 'cancel'",
                Long.class, merchantId));
        assertEquals(ko.getId(), jdbc.queryForObject(
                "SELECT target_id FROM admin_operation_log WHERE merchant_id = ? "
                        + "AND module = 'kitchen' AND action = 'cancel'",
                Long.class, merchantId));
        assertEquals(0, jdbc.queryForObject(
                "SELECT JSON_EXTRACT(before_json, '$.status') FROM admin_operation_log "
                        + "WHERE merchant_id = ? AND module = 'kitchen' AND action = 'cancel'",
                Integer.class, merchantId));
        assertEquals(3, jdbc.queryForObject(
                "SELECT JSON_EXTRACT(after_json, '$.status') FROM admin_operation_log "
                        + "WHERE merchant_id = ? AND module = 'kitchen' AND action = 'cancel'",
                Integer.class, merchantId));
        assertEquals(2, jdbc.queryForObject(
                "SELECT JSON_EXTRACT(after_json, '$.cancelSource') FROM admin_operation_log "
                        + "WHERE merchant_id = ? AND module = 'kitchen' AND action = 'cancel'",
                Integer.class, merchantId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT JSON_EXTRACT(after_json, '$.cancelReason') FROM admin_operation_log "
                        + "WHERE merchant_id = ? AND module = 'kitchen' AND action = 'cancel'",
                Integer.class, merchantId));
        assertEquals(K09_OPERATOR, jdbc.queryForObject(
                "SELECT JSON_EXTRACT(after_json, '$.cancelledBy') FROM admin_operation_log "
                        + "WHERE merchant_id = ? AND module = 'kitchen' AND action = 'cancel'",
                Long.class, merchantId));

        // AC5：无退款单、无流水，订单状态与金额零变化
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM refund_order WHERE merchant_id = ?", Integer.class, merchantId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM `order` WHERE id = ?", Integer.class, order.getId()),
                "订单状态不能被票取消波及");
        assertEquals(beforePay, jdbc.queryForObject(
                "SELECT pay_amount FROM `order` WHERE id = ?", Long.class, order.getId()));
    }

    @Test
    @DisplayName("AC3：制作中 / 已完成 / 已被退款撤掉的票一律拒绝，数据零变化")
    void manualCancelRejectsNonPending() {
        // 制作中
        Order cooking = paid(List.of(line(DISH_A, 1)), false);
        KitchenOrder koCooking = kitchenOrderMapper.findByOrderId(cooking.getId());
        kitchenService.accept(koCooking.getId());
        loginAsK09Operator();
        BizException e1 = assertThrows(BizException.class,
                () -> kitchenService.cancelManually(koCooking.getId(), 1, null));
        assertEquals(3007, e1.getCode());
        assertEquals(1, kitchenOrderMapper.selectById(koCooking.getId()).getStatus(), "拒绝后数据零变化");

        // 已完成
        Order done = paid(List.of(line(DISH_B, 1)), false);
        KitchenOrder koDone = kitchenOrderMapper.findByOrderId(done.getId());
        for (KitchenOrderItem i : kitchenService.items(koDone.getId())) {
            kitchenService.finishItem(i.getId());
        }
        kitchenService.finishOrder(koDone.getId());
        BizException e2 = assertThrows(BizException.class,
                () -> kitchenService.cancelManually(koDone.getId(), 2, null));
        assertEquals(3007, e2.getCode());
        assertEquals(2, kitchenOrderMapper.selectById(koDone.getId()).getStatus());

        // 已被退款撤票（source=1）：前置条件拒绝，不能把退款撤的票改写成人工取消
        Order refunded = orderService.create(req(List.of(line(DISH_B, 1)), true));
        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                refunded.getOrderNo(), null, "整单退", null));
        KitchenOrder koRefunded = kitchenOrderMapper.findByOrderId(refunded.getId());
        assertEquals(3, koRefunded.getStatus());
        BizException e3 = assertThrows(BizException.class,
                () -> kitchenService.cancelManually(koRefunded.getId(), 1, null));
        assertEquals(3007, e3.getCode());
        KitchenOrder still = kitchenOrderMapper.selectById(koRefunded.getId());
        assertEquals(1, still.getCancelSource(), "退款撤票标记不被人工取消路径覆写");
        assertNull(still.getCancelledBy());

        assertEquals(0, kitchenCancelLogCount(), "全部拒绝，一条日志都不该有");
    }

    @Test
    @DisplayName("AC4：原因必选且在枚举内；选「其他」备注必填 ≤200 字，1/2 可空")
    void manualCancelValidatesReasonAndRemark() {
        Order order = paid(List.of(line(DISH_A, 1)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        loginAsK09Operator();

        assertEquals(1001, assertThrows(BizException.class,
                () -> kitchenService.cancelManually(ko.getId(), null, null)).getCode(), "原因必选");
        assertEquals(1000, assertThrows(BizException.class,
                () -> kitchenService.cancelManually(ko.getId(), 4, null)).getCode(), "枚举外原因");
        assertEquals(0, kitchenOrderMapper.selectById(ko.getId()).getCancelSource(),
                "参数错不落库（历史无标记仍是 0）");

        // 原因=3 备注必填、≤200 字
        assertEquals(1000, assertThrows(BizException.class,
                () -> kitchenService.cancelManually(ko.getId(), 3, "   ")).getCode());
        assertEquals(1000, assertThrows(BizException.class,
                () -> kitchenService.cancelManually(ko.getId(), 3, "长".repeat(201))).getCode());

        // 原因=3 带备注通过
        kitchenService.cancelManually(ko.getId(), 3, "联调环境错推的单");
        assertEquals(3, kitchenOrderMapper.selectById(ko.getId()).getCancelReason());

        // 原因=1/2 备注可空
        Order order2 = paid(List.of(line(DISH_B, 1)), false);
        kitchenService.cancelManually(kitchenOrderMapper.findByOrderId(order2.getId()).getId(), 2, null);
        assertNull(kitchenOrderMapper.selectById(
                kitchenOrderMapper.findByOrderId(order2.getId()).getId()).getCancelRemark());
    }

    @Test
    @DisplayName("AC6：同票重复取消幂等返回终态，仅一条日志")
    void manualCancelIdempotent() {
        Order order = paid(List.of(line(DISH_A, 1)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        loginAsK09Operator();

        kitchenService.cancelManually(ko.getId(), 1, null);
        kitchenService.cancelManually(ko.getId(), 1, null);

        KitchenOrder after = kitchenOrderMapper.selectById(ko.getId());
        assertEquals(3, after.getStatus());
        assertEquals(1, kitchenCancelLogCount(), "幂等重放不重复记日志");
    }

    @Test
    @DisplayName("AC8：整单退款撤票 source=1；退款失败复活只作用于 source=1，人工取消永不复活")
    void refundCancelMarkedSource1AndReviveGated() {
        // 全额储值订单 → 整单退款 → source=1
        Order order = orderService.create(req(List.of(line(DISH_B, 1)), true));
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                order.getOrderNo(), null, "整单退", null));
        KitchenOrder cancelled = kitchenOrderMapper.selectById(ko.getId());
        assertEquals(3, cancelled.getStatus());
        assertEquals(1, cancelled.getCancelSource(), "退款自动撤票必须记 source=1");
        assertNull(cancelled.getCancelledBy());

        // 退款失败冲正：source=1 复活，取消字段清空
        kitchenService.reviveCancelledByOrder(order.getId());
        KitchenOrder revived = kitchenOrderMapper.selectById(ko.getId());
        assertEquals(1, revived.getStatus());
        assertEquals(0, revived.getCancelSource());
        assertNull(revived.getCancelledBy());
        assertNull(revived.getCancelledAt());
        assertEquals(0, kitchenService.items(ko.getId()).get(0).getRefundedQty(), "划菜随复活复位");

        // 人工取消的票：退款回滚不能复活它
        Order order2 = paid(List.of(line(DISH_A, 1)), false);
        KitchenOrder ko2 = kitchenOrderMapper.findByOrderId(order2.getId());
        loginAsK09Operator();
        kitchenService.cancelManually(ko2.getId(), 1, null);
        kitchenService.reviveCancelledByOrder(order2.getId());
        KitchenOrder still = kitchenOrderMapper.selectById(ko2.getId());
        assertEquals(3, still.getStatus(), "人工取消不可逆——退款回滚不得复活");
        assertEquals(2, still.getCancelSource());
    }

    @Test
    @DisplayName("AC1：无 kitchen:cancel 权限调用 K09 端点被切面拒绝，授权账号成功")
    void cancelPermissionEnforced() {
        Order order = paid(List.of(line(DISH_A, 1)), false);
        KitchenOrder ko = kitchenOrderMapper.findByOrderId(order.getId());
        var body = new com.dining.saas.module.kitchen.controller.AdminKitchenController.CancelBody(1, null);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(K09_OPERATOR);
        cu.setTokenType(com.dining.saas.security.TokenType.ADMIN);
        cu.setMerchantId(merchantId);
        cu.setPermissions(java.util.Set.of("kitchen:view"));
        UserContext.set(cu);
        BizException denied = assertThrows(BizException.class,
                () -> kitchenController.cancel(ko.getId(), body));
        assertEquals(2003, denied.getCode(), "权限拒绝走 FORBIDDEN");
        assertTrue(denied.getMessage().contains("kitchen:cancel"));
        assertEquals(0, kitchenOrderMapper.selectById(ko.getId()).getStatus(), "拒绝后票不动");

        loginAsK09Operator();
        kitchenController.cancel(ko.getId(), body);
        assertEquals(3, kitchenOrderMapper.selectById(ko.getId()).getStatus());
    }

    /* ==================== helpers ==================== */

    private Order paid(List<OrderService.Line> lines, boolean useStored) {
        Order order = orderService.create(req(lines, useStored));
        if (Integer.valueOf(0).equals(order.getStatus())) {
            FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
            paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-kds-test");
        }
        return order;
    }

    private OrderService.CreateRequest req(List<OrderService.Line> lines, boolean useStored) {
        return new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, MEMBER, lines, 0L, useStored, null);
    }

    private OrderService.Line line(Long dishId, int qty) {
        return new OrderService.Line(dishId, qty);
    }

    private List<OrderItem> parentItems(Long orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId)
                .isNull(OrderItem::getParentItemId)
                .orderByAsc(OrderItem::getSort));
    }
}
