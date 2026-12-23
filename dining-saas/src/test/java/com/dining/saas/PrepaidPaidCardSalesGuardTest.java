package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.marketing.entity.PaidCardProduct;
import com.dining.saas.module.marketing.service.PaidCardService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** IF-PRE-05 v1.0 / AC-PRE-12..14. Actual embedded HTTP, real auth/DB, only external payment gateway is stubbed. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrepaidPaidCardSalesGuardTest {
    private static final String MERCHANT_NO = "T_PREPAID_CARD";
    private static final long MEMBER = 8060001L, PRODUCT = 8060002L, CONFIG = 8060003L, CARD = 8060004L;
    @Autowired JdbcTemplate jdbc;
    @Autowired PaidCardService cards;
    @Autowired SecretCipher cipher;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    private Long merchantId;
    private String token;

    @BeforeEach
    void prepare() throws Exception {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("INSERT INTO merchant (merchant_no,name,status) VALUES (?,'停售回归',1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no=?", Long.class, MERCHANT_NO);
        jdbc.update("INSERT INTO member (id,merchant_id,openid,status) VALUES (?,?,'prepaid-card-member',1)", MEMBER, merchantId);
        jdbc.update("INSERT INTO paid_card_product (id,merchant_id,name,price_amount,valid_days,benefits_json,status) VALUES (?,?,'历史上架卡',9900,30,'{\"discount_percent\":95}',1)", PRODUCT, merchantId);
        var gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(gen.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----";
        jdbc.update("INSERT INTO merchant_pay_config (id,merchant_id,channel,appid,mch_id,api_v3_key_enc,private_key_enc,cert_serial_no,notify_token,status) VALUES (?,?,'wechat','wxprepaidcard','1900000991',?,?, 'PREPAID-CARD-SERIAL','prepaid-card-notify-fixture',1)",
                CONFIG, merchantId, cipher.encryptString("0123456789abcdef0123456789abcdef"), cipher.encryptString(pem));
        token = jwt.generate(MEMBER, TokenType.MEMBER, merchantId, false, Set.of());
        login();
    }

    @AfterEach
    void clean() {
        TenantContext.clear();
        UserContext.clear();
        if (merchantId == null) return;
        for (String table : List.of("member_paid_card", "paid_card_order", "payment_order", "paid_card_product",
                "idempotent_record", "idempotent_commit", "merchant_pay_config", "member"))
            jdbc.update("DELETE FROM " + table + " WHERE merchant_id=?", merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM merchant WHERE id=?", merchantId);
    }

    @Test
    @DisplayName("AC-PRE-12: direct service rejects purchase despite every old purchase prerequisite being valid")
    void directServiceCannotSell() {
        BizException error = assertThrows(BizException.class, () -> cards.buy(MEMBER, PRODUCT));
        assertEquals(3007, error.getCode());
        assertEquals("付费卡暂未开放购买", error.getMessage());
        assertNoNewSale();
    }

    @Test
    @DisplayName("AC-PRE-12: authenticated HTTP purchase rejects before creating purchase/payment rows")
    void httpCannotSell() {
        var body = httpBuy("new-purchase-key");
        assertEquals(3007, ((Number) body.get("code")).intValue(), body.toString());
        assertEquals("付费卡暂未开放购买", body.get("msg"));
        assertNoNewSale();
    }

    @Test
    @DisplayName("AC-PRE-12: historical successful idempotency cache cannot replay payment instructions through HTTP")
    void httpRejectsBeforeHistoricalIdempotencyReplay() throws Exception {
        String key = "old-paidcard-key";
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("u=" + MEMBER + ";:" + MEMBER + ":" + PRODUCT).getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        String historicalResult = "{\"orderNo\":\"PC-HISTORICAL\",\"productId\":" + PRODUCT
                + ",\"payAmount\":9900,\"paymentNo\":\"P-HISTORICAL\",\"appId\":\"wxprepaidcard\","
                + "\"timeStamp\":\"1\",\"nonceStr\":\"old\",\"pkg\":\"prepay_id=old\","
                + "\"signType\":\"RSA\",\"paySign\":\"historical-signature\",\"expireAt\":\"2099-01-01T00:00:00\"}";
        jdbc.update("INSERT INTO idempotent_record (id,idempotent_key,merchant_id,biz_type,result_json,request_hash,expire_at) VALUES (?,?,?,'paidcard:buy',?,?,DATE_ADD(NOW(),INTERVAL 1 DAY))",
                8060010L, "paidcard:buy:" + merchantId + ":" + key, merchantId, historicalResult, hash);
        var body = httpBuy(key);
        assertEquals(3007, ((Number) body.get("code")).intValue(), "Must reject before old pay parameters are replayed: " + body);
        assertNull(body.get("data"), "Closed sales must never return cached prepay instructions");
        assertNoNewSale();
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE id=?", Long.class, 8060010L),
                "Sales guard does not erase historical audit evidence");
    }

    @Test
    @DisplayName("AC-PRE-12: product browsing returns empty even with a historical on-shelf product")
    void miniProductsAreEmpty() {
        assertTrue(cards.products().isEmpty());
        var response = http.exchange("/mini/paidcard/products", HttpMethod.GET, new HttpEntity<>(headers(null)), Map.class);
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        assertEquals(List.of(), response.getBody().get("data"));
    }

    @Test
    @DisplayName("AC-PRE-13: explicit on-shelf creation is rejected without adding a row")
    void cannotCreateOnShelfProduct() {
        var product = draft();
        product.setStatus(1);
        BizException error = assertThrows(BizException.class, () -> FixtureActors.withAdmin(jdbc, () -> cards.createProduct(product)));
        assertEquals(3007, error.getCode());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM paid_card_product WHERE merchant_id=?", Long.class, merchantId));
    }

    @Test
    @DisplayName("AC-PRE-13: default creation is draft, draft editing works, re-shelving fails")
    void draftsRemainUsableAndCannotBeShelved() {
        Long id = FixtureActors.withAdmin(jdbc, () -> cards.createProduct(draft()));
        assertEquals(0, jdbc.queryForObject("SELECT status FROM paid_card_product WHERE id=?", Integer.class, id));
        var edit = new PaidCardProduct();
        edit.setName("编辑后的草稿");
        FixtureActors.asAdmin(jdbc, () -> cards.updateProduct(id, edit));
        assertEquals("编辑后的草稿", jdbc.queryForObject("SELECT name FROM paid_card_product WHERE id=?", String.class, id));
        edit.setStatus(1);
        BizException error = assertThrows(BizException.class, () -> FixtureActors.asAdmin(jdbc, () -> cards.updateProduct(id, edit)));
        assertEquals(3007, error.getCode());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM paid_card_product WHERE id=?", Integer.class, id));
        var off = new PaidCardProduct();
        off.setStatus(0);
        FixtureActors.asAdmin(jdbc, () -> cards.updateProduct(PRODUCT, off));
        assertEquals(0, jdbc.queryForObject("SELECT status FROM paid_card_product WHERE id=?", Integer.class, PRODUCT));
    }

    @Test
    @DisplayName("AC-PRE-14: historical owned cards remain readable while new sales are closed")
    void mineRetainsHistoricalEntitlement() {
        jdbc.update("INSERT INTO member_paid_card (id,merchant_id,member_id,product_id,card_no,start_at,end_at,status,used_count,benefits_remain_json) VALUES (?,?,?,?,'MC-PREPAID-OLD',DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 29 DAY),1,0,'{\"discount_percent\":95}')",
                CARD, merchantId, MEMBER, PRODUCT);
        var owned = cards.mine(MEMBER);
        assertEquals(1, owned.size());
        assertEquals("MC-PREPAID-OLD", owned.get(0).cardNo());
        assertEquals(95, owned.get(0).benefitsRemain().path("discount_percent").asInt());
        var response = http.exchange("/mini/paidcard/mine", HttpMethod.GET, new HttpEntity<>(headers(null)), Map.class);
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        assertEquals(1, ((List<?>) response.getBody().get("data")).size());
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM member_paid_card WHERE merchant_id=?", Long.class, merchantId));
    }

    private Map<?, ?> httpBuy(String key) {
        var response = http.exchange("/mini/paidcard/buy", HttpMethod.POST,
                new HttpEntity<>(Map.of("productId", String.valueOf(PRODUCT)), headers(key)), Map.class);
        assertNotNull(response.getBody());
        return response.getBody();
    }
    private HttpHeaders headers(String key) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (key != null) headers.add("Idempotency-Key", key);
        return headers;
    }
    private void assertNoNewSale() {
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM paid_card_order WHERE merchant_id=?", Long.class, merchantId));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM payment_order WHERE merchant_id=?", Long.class, merchantId));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM member_paid_card WHERE merchant_id=?", Long.class, merchantId));
    }
    private PaidCardProduct draft() {
        var p = new PaidCardProduct();
        p.setName("新草稿"); p.setPriceAmount(9900L); p.setValidDays(30); p.setBenefitsJson("{\"discount_percent\":95}");
        return p;
    }
    private void login() {
        TenantContext.setTenantId(merchantId);
        var user = new CurrentUser();
        user.setUserId(MEMBER); user.setMerchantId(merchantId); user.setTokenType(TokenType.MEMBER);
        UserContext.set(user);
    }
}
