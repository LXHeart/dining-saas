package com.dining.saas;

import com.dining.saas.module.member.entity.PointFlow;
import com.dining.saas.module.member.mapper.PointAccountMapper;
import com.dining.saas.module.member.mapper.PointFlowMapper;
import com.dining.saas.module.member.service.GrowthService;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.PayConfirmTxService;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * 积分与成长值 —— 验证四条最容易出错的：
 *
 * <ol>
 *   <li><b>积分抵现是「下单即扣」，三条冲正路径必须全覆盖</b>：取消 / 超时 / 退款。
 *       漏一条就是吞顾客积分，而且顾客一定会发现（积分就挂在首页）；</li>
 *   <li><b>策略 A：储值支付部分不计积分</b> —— 用了储值还按全额送，等于对同一笔钱让利两次；</li>
 *   <li><b>发积分在支付成功之后</b> —— 未支付就发，顾客跑单了积分已经送出去了；</li>
 *   <li><b>退款必须冲正成长值</b> —— 不冲正的话下单再退款就能白嫖成长值刷等级。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("积分与成长值（抵现扣减 / 冲正 / 策略A / 成长值等级）")
class MemberAssetFlowTest {

    private static final String MERCHANT_NO = "T0030";
    private static final long TABLE_ID = 90501L;
    private static final long SESSION_ID = 90502L;

    /** 单品：50 元，会员价 40 元 */
    private static final long DISH_A = 85001L;
    private static final long MEMBER = 85501L;
    private static final long ACCOUNT_ID = 85601L;
    private static final long POINT_ACCOUNT_ID = 85651L;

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
    private PaymentService paymentService;
    @Autowired private PayConfirmTxService paymentConfirmTxService;
    @Autowired private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private PointService pointService;
    @Autowired
    private GrowthService growthService;
    @Autowired
    private com.dining.saas.module.order.service.RefundService refundService;
    @Autowired
    private PointAccountMapper pointAccountMapper;
    @Autowired
    private PointFlowMapper pointFlowMapper;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '积分测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // merchant 每轮重建（自增 id 变化），上轮异常退出遗留的等级配置会成孤儿行，
        // 固定 PK 85801/85802 二次插入必撞唯一键 —— 先按"商户已不存在"清扫
        jdbc.update("DELETE FROM member_level_config"
                + " WHERE merchant_id NOT IN (SELECT id FROM merchant)");
        // 同理：积分规则行（85811）与预置成长值账户（85901）也用固定 PK
        jdbc.update("DELETE FROM point_rule_config"
                + " WHERE merchant_id NOT IN (SELECT id FROM merchant)");
        jdbc.update("DELETE FROM member_growth"
                + " WHERE merchant_id NOT IN (SELECT id FROM merchant)");

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90501", 1);
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90501", "qrtk90501");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90501");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "招牌牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-point-test", "积分测试顾客");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", ACCOUNT_ID, merchantId, MEMBER, 3000L, 500L);
        jdbc.update("INSERT INTO point_account (id, merchant_id, member_id, balance, total_earn,"
                + " total_used, status) VALUES (?,?,?,?,0,0,1)",
                POINT_ACCOUNT_ID, merchantId, MEMBER, 5000L);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                85701L, merchantId, "wxappid-point", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(PRIVATE_KEY_PEM),
                "POINTSERIAL00001", "pointtoken0001aaaaaaaaaaaaaaaaa");

        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_rule_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_level_config WHERE merchant_id = ?", merchantId);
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

    /* ==================== 1. 抵现：下单即扣 ==================== */

    @Test
    @DisplayName("下单用积分抵现，账户必须立刻扣掉")
    void pointDeductionHappensAtOrderCreation() {
        assertEquals(5000L, pointService.balance(MEMBER));

        // DISH_A ×2：原价 100，会员价省 20 → 应付 80；20% 封顶 = 16 元 = 1600 积分
        Order order = orderService.create(req(1600L, false));

        assertEquals(1600L, order.getPointAmount());
        assertEquals(3400L, pointService.balance(MEMBER), "下单即扣，不能等到支付成功才扣");
        assertEquals(-1600L, pointFlowMapper.usedPointsOf(order.getOrderNo()),
                "抵现流水记的是积分数量（负）");
    }

    @Test
    @DisplayName("积分余额不足时按余额抵 —— 不抵出负数，也不报错")
    void insufficientPointIsClamped() {
        jdbc.update("UPDATE point_account SET balance = 100 WHERE member_id = ?", MEMBER);

        Order order = orderService.create(req(1600L, false));

        // 结算引擎会先把抵现额压到余额以内，而不是抛异常让下单失败
        assertEquals(100L, order.getPointAmount());
        assertEquals(0L, pointService.balance(MEMBER), "不能抵出负余额");
    }

    /* ==================== 2. 三条冲正路径 ==================== */

    @Test
    @DisplayName("取消订单必须把抵现的积分退回去")
    void cancelRefundsPoints() {
        Order order = orderService.create(req(1600L, false));
        assertEquals(3400L, pointService.balance(MEMBER));

        orderService.cancel(order.getOrderNo());

        assertEquals(5000L, pointService.balance(MEMBER), "取消订单不退积分 = 吞顾客积分");
    }

    @Test
    @DisplayName("重复取消：第二次被 CAS 门拒绝，积分不会被退两次")
    void repeatedCancelDoesNotDoubleRefund() {
        Order order = orderService.create(req(1600L, false));
        orderService.cancel(order.getOrderNo());
        // 第二次取消：订单已是取消态 —— 显式拒绝（不是静默成功），
        // 冲正只发生在 0→4 那一次
        assertThrows(com.dining.saas.common.BizException.class,
                () -> orderService.cancel(order.getOrderNo()));

        assertEquals(5000L, pointService.balance(MEMBER));
    }

    /* ==================== 3. 策略 A：储值部分不计积分 ==================== */

    @Test
    @DisplayName("未支付不发积分 —— 顾客跑单了积分不能已经送出去")
    void noPointsBeforePaid() {
        Order order = orderService.create(req(0L, true));

        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM point_flow WHERE biz_type = 1 AND biz_no = ?",
                Long.class, order.getOrderNo()), "支付成功前不应有获得积分的流水");
    }

    @Test
    @DisplayName("策略 A：只按实付现金发积分，储值部分不计")
    void strategyAIgnoresStoredValue() {
        // DISH_A ×2：应付 80，储值 35（本金 30 + 赠送金 5），微信 45
        Order order = orderService.create(req(0L, true));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        orderService.confirmPaid(order.getOrderNo(), "420000-point-test");

        assertEquals(4500L, order.getWxpayAmount());
        // 45 元 × 1 积分/元 = 45 分积分；若按实付 80 元发就是 80 —— 等于对同一笔钱让利两次
        assertEquals(45L, jdbc.queryForObject(
                "SELECT IFNULL(SUM(amount),0) FROM point_flow WHERE biz_type = 1 AND biz_no = ?",
                Long.class, order.getOrderNo()));
        assertEquals(5000L + 45L, pointService.balance(MEMBER));
    }

    @Test
    @DisplayName("回调重推不会重复发积分")
    void duplicateConfirmDoesNotDoubleGrant() {
        Order order = orderService.create(req(0L, true));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        orderService.confirmPaid(order.getOrderNo(), "420000-point-test");
        orderService.confirmPaid(order.getOrderNo(), "420000-point-test");

        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM point_flow WHERE biz_type = 1 AND biz_no = ?",
                Long.class, order.getOrderNo()), "回调重推不能重复发");
        assertEquals(5045L, pointService.balance(MEMBER));
    }

    /* ==================== 4. 成长值 ==================== */

    @Test
    @DisplayName("支付成功累计成长值，达到阈值自动升级")
    void growthAccumulatesAndLevelsUp() {
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                + " discount_percent, point_rate, status) VALUES (?,?,1,'普通',0,100,100,1)",
                85801L, merchantId);
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                + " discount_percent, point_rate, status) VALUES (?,?,2,'银卡',50,100,100,1)",
                85802L, merchantId);

        // 微信支付 45 元 → 45 成长值（未到 50，仍是 1 级）
        paidOrder();
        assertEquals(45, growthService.account(MEMBER).getGrowthTotal());
        assertEquals(1, growthService.account(MEMBER).getLevel());

        // 充值回储值再下一单，保证第二单也是"储值 35 + 微信 45"的构成
        resetStored();
        paidOrder();
        assertEquals(90, growthService.account(MEMBER).getGrowthTotal());
        assertEquals(2, growthService.account(MEMBER).getLevel(), "达到阈值必须自动升级");
    }

    @Test
    @DisplayName("退款必须冲正成长值 —— 否则下单再退款就能白嫖等级")
    void refundReversesGrowth() {
        Order order = paidOrder();
        int before = growthService.account(MEMBER).getGrowthTotal();
        assertTrue(before > 0);

        // 整单退：成长值应被冲正回去
        FixtureActors.apply(jdbc, refundService, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                order.getOrderNo(), null, "整单退", null));

        assertEquals(before - 45, growthService.account(MEMBER).getGrowthTotal(),
                "退款不冲正成长值 = 顾客可以刷等级");
    }

    /* ==================== 5. 人工调整留痕 ==================== */

    @Test
    @DisplayName("人工调积分旧入口关闭，必须等待双人复核机制")
    void manualAdjustRecordsOperator() {
        com.dining.saas.security.CurrentUser op = new com.dining.saas.security.CurrentUser();
        op.setUserId(85999L);
        op.setTokenType(com.dining.saas.security.TokenType.ADMIN);
        op.setMerchantId(merchantId);
        com.dining.saas.security.UserContext.set(op);

        long before=pointService.balance(MEMBER);
        long count=jdbc.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=?",Long.class,merchantId);
        assertEquals(2003,assertThrows(com.dining.saas.common.BizException.class,()->pointService.adjust(MEMBER,100L,"客服补偿")).getCode());
        assertEquals(before,pointService.balance(MEMBER));
        assertEquals(count,jdbc.queryForObject("SELECT COUNT(*) FROM point_flow WHERE merchant_id=?",Long.class,merchantId));
        com.dining.saas.security.UserContext.clear();
    }

    /* ==================== 6. CR25-007：全储值单的消费奖励不能被绕过 ==================== */

    @Test
    @DisplayName("★ CR25-007：baseType=2 时全额储值支付必须按实付总额发积分（审查复现用例移植）")
    void review_storedOnlyMustEarnConfiguredPayAmountPoints() {
        // 夹具没有 point_rule_config 行：先落一行默认规则，再按补丁原样切到 base_type=2
        //（补丁里的 UPDATE 在无行时影响 0 行，策略仍是 A，断言 80 分就不成立）
        configurePointRule(1, 1, 20, 1);
        jdbc.update("UPDATE point_rule_config SET base_type=2 WHERE merchant_id=?", merchantId);
        jdbc.update("UPDATE stored_account SET balance=10000, gift_balance=0"
                + " WHERE merchant_id=? AND member_id=?", merchantId, MEMBER);
        Order o = orderService.create(req(0L, true));
        assertEquals(0L, o.getWxpayAmount());
        assertEquals(1, o.getStatus());
        // 80 元实付 × 1 积分/元 = 80：建单即支付完成，奖励必须与微信回调同一路径入账
        assertEquals(80L, pointService.earnedOf(o.getOrderNo()));
        assertEquals(5000L + 80L, pointService.balance(MEMBER));
    }

    @Test
    @DisplayName("CR25-007：全额储值支付的成长值同样走支付完成路径入账")
    void storedOnlyOrderEarnsGrowthOnSamePath() {
        usePayAmountBase();
        fullStoredBalance();

        Order o = orderService.create(req(0L, true));

        assertEquals(1, o.getStatus());
        // 实付 80 元 → 80 成长值（与微信 / 混合支付同一换算：奖励基数的元数）
        assertEquals(80, growthService.earnedOf(o.getOrderNo()), "全储值单的成长值不能被跳过");
        assertEquals(80, growthService.account(MEMBER).getGrowthTotal());
    }

    @Test
    @DisplayName("CR25-007：全储值单建单即完成支付，之后的回调/轮询 confirmPaid 不得二次发奖")
    void storedOnlyOrderIsIdempotentAgainstLateConfirm() {
        usePayAmountBase();
        fullStoredBalance();

        Order o = orderService.create(req(0L, true));
        // 迟到回调 / M22 轮询补偿：订单已是已支付，必须被幂等忽略
        orderService.confirmPaid(o.getOrderNo(), "420000-late-confirm");
        orderService.confirmPaid(o.getOrderNo());

        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM point_flow WHERE biz_type = 1 AND biz_no = ?",
                Long.class, o.getOrderNo()), "消费获得积分只能发一次");
        assertEquals(80L, pointService.earnedOf(o.getOrderNo()));
        assertEquals(5000L + 80L, pointService.balance(MEMBER));
        assertEquals(80, growthService.account(MEMBER).getGrowthTotal(), "成长值只能记一次");

        // 冻结已销账：100 − 80 = 20 元留在余额，冻结额为 0，不能因重复确认再扣一次
        var acc = jdbc.queryForMap(
                "SELECT balance, frozen_principal FROM stored_account WHERE member_id = ?", MEMBER);
        assertEquals(2000L, ((Number) acc.get("balance")).longValue());
        assertEquals(0L, ((Number) acc.get("frozen_principal")).longValue());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM kitchen_order WHERE order_id = ?", Long.class, o.getId()),
                "后厨单只推一次");
    }

    @Test
    @DisplayName("策略 A（baseType=1）下全额储值支付仍不发积分 —— 修复不能变成无差别送分")
    void strategyAStoredOnlyStillEarnsNothing() {
        fullStoredBalance();                     // 夹具无规则行 → 默认 base_type=1

        Order o = orderService.create(req(0L, true));

        assertEquals(0L, o.getWxpayAmount());
        assertEquals(1, o.getStatus());
        assertEquals(0L, pointService.earnedOf(o.getOrderNo()), "储值部分不计积分（同一笔钱不让利两次）");
        assertEquals(5000L, pointService.balance(MEMBER));
        assertEquals(0, growthService.earnedOf(o.getOrderNo()));
    }

    /* ==================== 7. BUG-c7-03：发积分必须乘会员等级倍率 ==================== */

    @Test
    @DisplayName("★ BUG-c7-03：120% 等级按 30 元基数应得 36 积分 —— 倍率不能写死 1 倍")
    void pointRateFollowsMemberLevel() {
        insertLevels(100, 120, 1);               // L1 100%，L2（门槛 50）120%
        // 等级权威是 member_growth：会员已是 2 级
        jdbc.update("INSERT INTO member_growth (id, merchant_id, member_id, growth_value,"
                + " growth_total, level, version) VALUES (?,?,?,?,?,2,0)",
                85901L, merchantId, MEMBER, 60, 60);
        // 应付 80 元：储值 45 + 5 = 50 元，微信 30 元 → 策略 A 基数 30 元
        jdbc.update("UPDATE stored_account SET balance = 4500, gift_balance = 500"
                + " WHERE member_id = ?", MEMBER);

        Order o = paidOrder();

        assertEquals(3000L, o.getWxpayAmount());
        assertEquals(36L, pointService.earnedOf(o.getOrderNo()), "30 元 × 1 分/元 × 120% = 36");
        assertEquals(5000L + 36L, pointService.balance(MEMBER));
    }

    @Test
    @DisplayName("BUG-c7-03：升级当单按旧等级倍率发放，新倍率从下一单生效")
    void levelUpOrderUsesPreUpgradeRate() {
        insertLevels(100, 120, 1);               // L2 门槛 50 成长值

        // 第 1 单：微信 45 元 → 45 成长值（<50，1 级），1 级 100% → 45 积分
        Order o1 = paidOrder();
        assertEquals(1, growthService.account(MEMBER).getLevel());
        assertEquals(45L, pointService.earnedOf(o1.getOrderNo()));

        // 第 2 单：成长值 90 ≥ 50 升到 2 级 —— 本单仍按升级前的 1 级倍率发 45
        resetStored();
        Order o2 = paidOrder();
        assertEquals(2, growthService.account(MEMBER).getLevel(), "本单成长值入账后升级");
        assertEquals(45L, pointService.earnedOf(o2.getOrderNo()), "升级当单按旧等级倍率");

        // 第 3 单：已是 2 级 → 45 × 120% = 54
        resetStored();
        Order o3 = paidOrder();
        assertEquals(54L, pointService.earnedOf(o3.getOrderNo()), "新倍率从下一单生效");
        assertEquals(5000L + 45L + 45L + 54L, pointService.balance(MEMBER));
    }

    @Test
    @DisplayName("BUG-c7-03：会员所处等级已停用时回落 1 倍，不放大商户负债")
    void disabledLevelFallsBackToBaseRate() {
        insertLevels(100, 150, 0);               // L2 150% 但已停用
        jdbc.update("INSERT INTO member_growth (id, merchant_id, member_id, growth_value,"
                + " growth_total, level, version) VALUES (?,?,?,?,?,2,0)",
                85901L, merchantId, MEMBER, 60, 60);

        Order o = paidOrder();                   // 微信 45 元

        assertEquals(45L, pointService.earnedOf(o.getOrderNo()), "停用等级不享倍率");
    }

    /* ==================== 8. BUG-c7-10：预览必须给出实际使用积分数 ==================== */

    @Test
    @DisplayName("★ BUG-c7-10：预览 pointUsed 是积分个数而不是分币金额，且等于下单实际扣减数")
    void previewPointUsedIsRealPointCount() {
        configurePointRule(1, 1, 20, 2);         // 1 积分抵 2 分钱
        // 应付 80 元，20% 封顶 = 1600 分钱 = 800 积分；想用 1000 积分被封顶
        OrderService.PreviewResult p = orderService.preview(req(1000L, false));

        assertEquals(1600L, p.pointAmount(), "抵现金额（分）");
        assertEquals(800L, p.pointUsed(), "实际使用积分数 = 金额 / point_value");
        assertNotEquals(p.pointAmount(), p.pointUsed(), "point_value≠1 时金额与积分数必须区分");

        Order o = orderService.create(req(1000L, false));
        assertEquals(p.pointAmount(), o.getPointAmount());
        assertEquals(p.pointUsed(), pointService.usedPointsOf(o.getOrderNo()),
                "预览展示的积分数就是下单真正扣掉的积分数");
        assertEquals(5000L - 800L, pointService.balance(MEMBER));
    }

    @Test
    @DisplayName("BUG-c7-10：默认 point_value=1 时 pointUsed 与 pointAmount 数值相同")
    void previewPointUsedEqualsAmountWhenPointValueIsOne() {
        OrderService.PreviewResult p = orderService.preview(req(1600L, false));

        assertEquals(1600L, p.pointAmount());
        assertEquals(1600L, p.pointUsed());
        Order o = orderService.create(req(1600L, false));
        assertEquals(1600L, pointService.usedPointsOf(o.getOrderNo()));
    }

    /* ==================== helpers ==================== */

    /** 写入商户积分规则（夹具默认无配置行 → rule() 回落默认值，这里显式落一行） */
    private void configurePointRule(int baseType, int pointPerYuan, int maxDeductPercent,
                                    int pointValue) {
        jdbc.update("DELETE FROM point_rule_config WHERE merchant_id = ?", merchantId);
        jdbc.update("INSERT INTO point_rule_config (id, merchant_id, base_type, point_per_yuan,"
                + " max_deduct_percent, point_value, status) VALUES (?,?,?,?,?,?,1)",
                85811L, merchantId, baseType, pointPerYuan, maxDeductPercent, pointValue);
    }

    /** 策略 B：按订单实付总额计奖励（base_type=2） */
    private void usePayAmountBase() {
        configurePointRule(2, 1, 20, 1);
    }

    /** 储值本金 100 元、赠送金 0：DISH_A×2 应付 80 元可全额储值支付 */
    private void fullStoredBalance() {
        jdbc.update("UPDATE stored_account SET balance = 10000, gift_balance = 0"
                + " WHERE merchant_id = ? AND member_id = ?", merchantId, MEMBER);
    }

    /** 两级配置：L1 门槛 0，L2 门槛 50；倍率与 L2 启用状态由参数指定 */
    private void insertLevels(int rate1, int rate2, int status2) {
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                + " discount_percent, point_rate, status) VALUES (?,?,1,'普通',0,100,?,1)",
                85801L, merchantId, rate1);
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                + " discount_percent, point_rate, status) VALUES (?,?,2,'银卡',50,100,?,?)",
                85802L, merchantId, rate2, status2);
    }

    /** 把储值本金/赠送金恢复到期初值，让连续两单的支付构成一致 */
    private void resetStored() {
        jdbc.update("UPDATE stored_account SET balance = 3000, gift_balance = 500,"
                + " frozen_principal = 0, frozen_gift = 0 WHERE member_id = ?", MEMBER);
    }

    private Order paidOrder() {
        Order order = orderService.create(req(0L, true));
        FixtureActors.prepay(jdbc, paymentService, order.getOrderNo());
        paymentConfirmTxService.confirmPaidInTx(paymentOrderMapper.findByOrderNo(order.getOrderNo()), "420000-point-test");
        return order;
    }

    private OrderService.CreateRequest req(long usePoint, boolean useStored) {
        return new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 2)), usePoint, useStored, null);
    }
}
