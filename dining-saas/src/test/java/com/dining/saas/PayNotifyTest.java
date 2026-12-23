package com.dining.saas;

import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.crypto.WxPayV3Crypto;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.entity.WxpayNotifyLog;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.mapper.WxpayNotifyLogMapper;
import com.dining.saas.module.pay.service.WxpayNotifyService;
import com.dining.saas.tenant.TenantContext;
import com.dining.saas.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 微信支付回调 —— 验证方案 8.4 的两个核心：
 *
 * <ol>
 *   <li><b>回调路由死锁的解法</b>：靠 URL 里的随机 token 在解密之前认出商户；</li>
 *   <li><b>mchid 交叉校验</b>：验签通过 ≠ 这笔钱是发给你的，必须再比对一次商户号。</li>
 * </ol>
 *
 * <p>本类用真实 RSA 密钥对与真实 AES-GCM 报文走完整链路，
 * 用假签名或假证书测出来的"通过"没有意义。
 */
@SpringBootTest
@DisplayName("微信支付回调（路由 / 验签 / mchid 交叉校验 / 幂等）")
class PayNotifyTest {

    private static final String MERCHANT_NO = "T0003";
    private static final long TABLE_ID = 90201L;
    private static final long SESSION_ID = 90202L;
    private static final String MCH_ID = "1900000109";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";   // 32 字节
    private static final String SERIAL = "TESTSERIAL0001";
    private static final String NOTIFY_TOKEN = "nt" + "a1b2c3d4e5f6g7h8";
    private static final String NONCE = "abcdefghijkl";

    private static final long DISH_A = 75001L;
    private static final long MEMBER = 76001L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired private com.dining.saas.module.pay.service.MerchantPayConfigService payConfig;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SecretCipher secretCipher;
    @Autowired
    private WxpayNotifyService notifyService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private StoredAccountMapper storedAccountMapper;
    @Autowired
    private PaymentOrderMapper paymentOrderMapper;
    @Autowired
    private WxpayNotifyLogMapper notifyLogMapper;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;
    private KeyPair keyPair;
    private Order order;

    @BeforeEach
    void setUp() throws Exception {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '回调测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", 70001L, merchantId, "会话夹具门店90201", 1);
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, 70001L, "T90201", "qrtk90201");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, 70001L, TABLE_ID, "SN90201");
        // 11-09/10 门禁收紧：门店必须有受信开业证据链 + 营业日历（同 MiniOrderFlowTest 夹具口径）
        FixtureEntitlements.active(jdbc, merchantId);
        FixtureShopOpening.opened(jdbc, fixtureTransactions, merchantId, 70001L, merchantId + 830001);
        FixtureShopCalendar.set(jdbc, fixtureTransactions, merchantId, 70001L, FixtureShopCalendar.allDay());
        TenantContext.setTenantId(merchantId);

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, vip_price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,?,1,0)", DISH_A, merchantId, 70001L, "牛肉面", 5000L, 4000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)",
                MEMBER, merchantId, "o-pay-test");
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance, status)"
                + " VALUES (?,?,?,?,?,1)", 77001L, merchantId, MEMBER, 3000L, 500L);

        // 平台证书（用真实 RSA 公钥，不造假）
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        keyPair = gen.generateKeyPair();
        String pubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(keyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";

        jdbc.update("INSERT INTO wxpay_platform_cert (id, merchant_id, serial_no, cert_pem,effective_at,expire_at,status)"
                + " VALUES(?,?,?,?,UTC_TIMESTAMP()+INTERVAL 8 HOUR-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 8 HOUR+INTERVAL 30 DAY,1)", 78001L, merchantId, SERIAL, pubPem);

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                79001L, merchantId, "wxappid0001", MCH_ID,
                secretCipher.encryptString(API_V3_KEY),
                secretCipher.encryptString("dummy-private-key"),
                SERIAL, NOTIFY_TOKEN);

        // 下一单：储值 3000+500 用满，剩 8500 走微信（15000-3000会员价-3500储值）
        order = orderService.create(new OrderService.CreateRequest(70001L, TABLE_ID, SESSION_ID, MEMBER,
                List.of(new OrderService.Line(DISH_A, 3)), 0L, true, null));
        assertEquals(8500L, order.getWxpayAmount());

        PaymentOrder po = new PaymentOrder();
        po.setId(79501L);
        po.setMerchantId(merchantId);
        po.setOrderNo(order.getOrderNo());
        po.setPaymentNo("P" + order.getOrderNo());
        po.setMchId(MCH_ID);
        po.setAppid("wxappid0001");
        po.setAmount(order.getWxpayAmount());
        po.setStatus(0);
        po.setPayType(1);
        paymentOrderMapper.insert(po);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM merchant_pay_config_request WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id=?",merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM wxpay_notify_log WHERE notify_token IN (?, 'unknownToken12345678')",
                NOTIFY_TOKEN);
        jdbc.update("DELETE FROM wxpay_platform_cert WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== 正常链路 ==================== */

    @Test
    @DisplayName("验签通过 + mchid 匹配 + 金额一致 → 订单支付成功，储值冻结销账")
    void successNotifyConfirmsOrder() throws Exception {
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN,
                headers(body(8500L, MCH_ID), SERIAL), body(8500L, MCH_ID));

        assertEquals(200, ack.httpStatus(), ack.message());
        assertEquals("SUCCESS", ack.code());

        Order after = reload();
        assertEquals(1, after.getStatus(), "订单应变为已支付");
        assertNotNull(after.getPaidAt());

        StoredAccount acc = account();
        assertEquals(0L, acc.getFrozenPrincipal(), "支付成功后冻结额必须清零");
        assertEquals(0L, acc.getFrozenGift());

        PaymentOrder po = paymentOrder();
        assertEquals(1, po.getStatus());
        assertNotNull(po.getWxTransactionId(), "微信订单号要回填，退款要用");
    }

    @Test
    void originalPaymentAfterTwoCredentialRotationsStillSettlesOnlyOnce() throws Exception {
        FixtureActors.rotatePaymentConfigTwice(jdbc,payConfig,"wxappid0001",MCH_ID);
        successNotifyConfirmsOrder();
        var again=notifyService.handle(NOTIFY_TOKEN,headers(body(8500L,MCH_ID),SERIAL),body(8500L,MCH_ID));
        assertEquals(200,again.httpStatus());assertEquals(1,paymentOrder().getStatus());assertEquals(0L,account().getFrozenPrincipal());
        assertEquals(8500L,jdbc.queryForObject("SELECT SUM(amount) FROM order_payment WHERE merchant_id=? AND pay_channel=1",Long.class,merchantId));
    }

    /* ==================== 安全防线 ==================== */

    @Test
    @DisplayName("验签失败必须拒绝 —— 没有登录态的接口，验签是唯一凭证")
    void badSignatureRejected() throws Exception {
        String raw = body(8500L, MCH_ID);
        WxpayNotifyService.NotifyHeaders h = new WxpayNotifyService.NotifyHeaders(
                SERIAL, "这不是一个合法的签名", String.valueOf(System.currentTimeMillis() / 1000), NONCE);

        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN, h, raw);

        assertEquals(401, ack.httpStatus(), "验签不过必须返回非 2xx，让微信重推而不是当作成功");
        assertEquals(0, reload().getStatus(), "订单不能变成已支付");
        assertEquals(3000L, account().getFrozenPrincipal(), "储值不能销账");
    }

    @Test
    @DisplayName("★ mchid 不匹配必须拒绝 —— 验签通过不代表这笔钱是发给你的")
    void mchidMismatchRejected() throws Exception {
        // 验签是用「我们配置的商户」的证书验的，但明文里的 mchid 是别家的
        String raw = body(8500L, "1900000999");
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        assertEquals(403, ack.httpStatus(), "mchid 对不上必须拦下");
        assertEquals(0, reload().getStatus(), "绝不能确认收款");
        assertEquals(3000L, account().getFrozenPrincipal(), "绝不能销账 —— 钱根本没进这个商户号");

        assertTrue(logOf(raw).getErrorMsg().contains("mchid 不匹配"));
    }

    @Test
    @DisplayName("金额与支付单不符必须拒绝 —— 报文被改过的信号")
    void amountMismatchRejected() throws Exception {
        String raw = body(8501L, MCH_ID);
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        assertEquals(200, ack.httpStatus(), "金额对不上不再让微信重推（重推也没用），但要标记处理失败");
        assertEquals(0, reload().getStatus(), "绝不能确认收款");

        WxpayNotifyLog log = logOf(raw);
        assertEquals(2, log.getProcessStatus(), "必须标记处理失败，等人工介入");
        assertTrue(log.getErrorMsg().contains("金额不符"));
    }

    /* ==================== 幂等与路由 ==================== */

    @Test
    @DisplayName("微信重推同一条通知，不能重复销账")
    void duplicateNotifyIgnored() throws Exception {
        String raw = body(8500L, MCH_ID);
        notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);
        WxpayNotifyService.Ack second = notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        assertEquals(200, second.httpStatus());
        assertEquals(1, reload().getStatus());
        assertEquals(0L, account().getFrozenPrincipal(), "重复通知不能把冻结额扣成负数");

        int dup = jdbc.queryForObject("SELECT COUNT(*) FROM wxpay_notify_log"
                + " WHERE merchant_id = ? AND process_status = 3", Integer.class, merchantId);
        assertEquals(1, dup, "第二次应被标记为重复忽略");
    }

    @Test
    @DisplayName("token 不存在要拒绝，且原始报文仍要落库（此时 merchant_id 只能是 NULL）")
    void unknownTokenStillLogged() throws Exception {
        String raw = body(8500L, MCH_ID);
        WxpayNotifyService.Ack ack = notifyService.handle("unknownToken12345678",
                headers(raw, SERIAL), raw);

        assertEquals(404, ack.httpStatus());

        // 这条日志是全库唯一 merchant_id 为 NULL 的记录 —— 正是 DDL 为它开的口子
        WxpayNotifyLog log = jdbc.queryForObject(
                "SELECT id, merchant_id, notify_token, raw_body, decrypt_status, process_status"
                        + " FROM wxpay_notify_log WHERE notify_token = 'unknownToken12345678'",
                (rs, i) -> {
                    WxpayNotifyLog l = new WxpayNotifyLog();
                    l.setId(rs.getLong("id"));
                    l.setMerchantId((Long) rs.getObject("merchant_id"));
                    l.setNotifyToken(rs.getString("notify_token"));
                    l.setRawBody(rs.getString("raw_body"));
                    l.setDecryptStatus(rs.getInt("decrypt_status"));
                    l.setProcessStatus(rs.getInt("process_status"));
                    return l;
                });
        assertNull(log.getMerchantId(), "解密失败时 merchant_id 只能为空");
        assertEquals(0, log.getDecryptStatus());
        assertEquals(2, log.getProcessStatus());
        assertNotNull(log.getRawBody(), "原始报文必须留住，否则无从排查");
    }

    @Test
    @DisplayName("解密失败时不能崩，原始报文必须留住")
    void decryptFailureKeepsRawBody() throws Exception {
        // 换一个错误的 APIv3 密钥：验签仍然通过，但解不开
        jdbc.update("UPDATE merchant_pay_config SET api_v3_key_enc = ? WHERE merchant_id = ?",
                secretCipher.encryptString("wrong-key-0123456789abcdef0123"), merchantId);

        String raw = body(8500L, MCH_ID);
        WxpayNotifyService.Ack ack = notifyService.handle(NOTIFY_TOKEN, headers(raw, SERIAL), raw);

        assertEquals(500, ack.httpStatus(), "解密失败要让微信重推");
        WxpayNotifyLog log = logOf(raw);
        assertEquals(0, log.getDecryptStatus());
        assertNotNull(log.getRawBody());
        assertEquals(merchantId, log.getMerchantId(), "解密失败也应回填商户，便于定位是哪一家");
    }

    /* ==================== helpers ==================== */

    /**
     * 回调处理完会把租户上下文清掉（防止线程复用串号），
     * 所以测试里每次查库都要显式带上租户 —— 这跟定时任务/MQ 消费端要做的事是一样的。
     */
    private Order reload() {
        return TenantContext.supplyWithTenant(merchantId, () -> orderMapper.selectById(order.getId()));
    }

    private StoredAccount account() {
        return TenantContext.supplyWithTenant(merchantId, () -> storedAccountMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<StoredAccount>()
                        .eq(StoredAccount::getMemberId, MEMBER)));
    }

    private PaymentOrder paymentOrder() {
        return TenantContext.supplyWithTenant(merchantId,
                () -> paymentOrderMapper.findByOrderNo(order.getOrderNo()));
    }

    /**
     * 取本次用例最后一条回调日志。
     *
     * <p>用 {@code JdbcTemplate} 而不是 Mapper：这条记录的 {@code merchant_id} 可能是 NULL，
     * 而租户拦截器一遇到没有租户上下文的查询就会直接抛异常（这正是它该做的）。
     */
    private WxpayNotifyLog logOf(String ignoredRawBody) {
        return jdbc.queryForObject(
                "SELECT id, merchant_id, notify_token, raw_body, decrypt_status, process_status, error_msg"
                        + " FROM wxpay_notify_log ORDER BY id DESC LIMIT 1",
                (rs, i) -> {
                    WxpayNotifyLog l = new WxpayNotifyLog();
                    l.setId(rs.getLong("id"));
                    l.setMerchantId((Long) rs.getObject("merchant_id"));
                    l.setNotifyToken(rs.getString("notify_token"));
                    l.setRawBody(rs.getString("raw_body"));
                    l.setDecryptStatus(rs.getInt("decrypt_status"));
                    l.setProcessStatus(rs.getInt("process_status"));
                    l.setErrorMsg(rs.getString("error_msg"));
                    return l;
                });
    }

    /** 构造一条完整的支付成功回调报文（AES-GCM 真实加密） */
    private String body(long total, String mchid) throws Exception {
        ObjectNode plain = objectMapper.createObjectNode();
        plain.put("appid", "wxappid0001");
        plain.put("mchid", mchid);
        plain.put("out_trade_no", order.getOrderNo());
        plain.put("transaction_id", "4200000000000000001");
        plain.put("trade_type", "JSAPI");
        plain.put("trade_state", "SUCCESS");
        plain.put("trade_state_desc", "支付成功");
        plain.putObject("amount").put("total", total).put("currency", "CNY");
        plain.put("success_time", "2026-10-11T12:00:00+08:00");

        String ciphertext = WxPayV3Crypto.encryptAesGcm(
                API_V3_KEY, "transaction", NONCE, objectMapper.writeValueAsString(plain));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("id", "EV-20261011120000001");
        root.put("create_time", "2026-10-11T12:00:01+08:00");
        root.put("event_type", "TRANSACTION.SUCCESS");
        root.put("resource_type", "encrypt-resource");
        ObjectNode res = root.putObject("resource");
        res.put("algorithm", "AEAD_AES_256_GCM");
        res.put("ciphertext", ciphertext);
        res.put("associated_data", "transaction");
        res.put("nonce", NONCE);
        root.put("summary", "支付成功");
        return objectMapper.writeValueAsString(root);
    }

    /** 用「平台证书对应的私钥」对报文签名，模拟微信侧 */
    private WxpayNotifyService.NotifyHeaders headers(String rawBody, String serial) throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = NONCE;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(keyPair.getPrivate());
        sig.update((timestamp + "\n" + nonce + "\n" + rawBody + "\n").getBytes(StandardCharsets.UTF_8));
        return new WxpayNotifyService.NotifyHeaders(serial,
                Base64.getEncoder().encodeToString(sig.sign()), timestamp, nonce);
    }
}
