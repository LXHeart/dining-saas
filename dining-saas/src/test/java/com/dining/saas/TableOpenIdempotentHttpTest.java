package com.dining.saas;

import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T-FIX-BE-01 定向验证（E2E-BUG-TABLE-01）：table:open 幂等两态。
 *
 * <p>新口径：带 {@code Idempotency-Key} = 显式键幂等（同键同参回放、同键不同参 1000）；
 * 无键 = 不做参数摘要幂等（digestFallback=false），请求直通业务——防重复开台由
 * {@code TableService#open} 的桌行 FOR UPDATE + occupy 条件更新承担（桌非空闲 → 3007），
 * 清台后同参数必须能真实再次开台（复测标准①腿），不得命中 24h 参数摘要回放。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TableOpenIdempotentHttpTest {

    static final long M = 998996100, A = M + 1, S = M + 2, T = M + 70, EVIDENCE = M + 80;

    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @Autowired PlatformTransactionManager manager;

    boolean owned;

    @BeforeEach
    void setup() {
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='TABLE_IDEM_TEST'", Integer.class, M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TABLE_IDEM_TEST','开台幂等HTTP合成测试',1)", M);
        owned = true;
        FixtureEntitlements.active(jdbc, M);
        FixtureActors.admin(jdbc, M, A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'幂等测试门店',1,1)", S, M);
        FixtureShopOpening.opened(jdbc, manager, M, S, EVIDENCE);
        FixtureShopCalendar.set(jdbc, manager, M, S, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,4,?,0)",
                T, M, S, "T1", "table_idem_" + T);
        com.dining.saas.security.UserContext.clear();
        com.dining.saas.tenant.TenantContext.clear();
    }

    @AfterEach
    void cleanup() {
        com.dining.saas.security.UserContext.clear();
        com.dining.saas.tenant.TenantContext.clear();
        if (!owned) return;
        for (String table : List.of("idempotent_commit", "idempotent_record", "dining_session",
                "dining_table", "admin_operation_log", "resource_request",
                "shop_opening_evidence", "shop", "admin_user")) {
            jdbc.update("DELETE FROM " + table + " WHERE merchant_id=?", M);
        }
        FixtureShopCalendar.cleanup(jdbc, M);
        FixtureEntitlements.cleanup(jdbc, M);
        jdbc.update("DELETE FROM merchant WHERE id=?", M);
    }

    /** 携带显式 Idempotency-Key（key=null = 无键请求，走 digestFallback=false 直通） */
    JsonNode post(String path, Object body, String key) {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setBearerAuth(jwt.generate(A, TokenType.ADMIN, M, true, Set.of(), false, 0, 0));
        if (key != null) h.set("Idempotency-Key", key);
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), JsonNode.class).getBody();
    }

    Map<String, Object> open(int people) {
        return Map.of("tableId", Long.toString(T), "peopleCount", people);
    }

    JsonNode close() {
        return post("/admin/table/close", Map.of("tableId", Long.toString(T)), null);
    }

    String openOnce(int people) {
        JsonNode r = post("/admin/table/open", open(people), null);
        assertEquals(0, r.path("code").asInt(), r.toString());
        return r.path("data").path("sessionNo").asText();
    }

    long sessions() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM dining_session WHERE merchant_id=?", Long.class, M);
    }

    long records() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_record WHERE merchant_id=?", Long.class, M);
    }

    long commits() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM idempotent_commit WHERE merchant_id=?", Long.class, M);
    }

    /**
     * 复测标准①腿：无键同参两次开台（A1×2 → 清台 → A1×2），第二次必须真实新落 session，
     * 不复用旧 sessionNo；且无键路径幂等表零写入（不做参数摘要幂等的直接证据）。
     */
    @Test
    void noKeyReopenAfterCloseCreatesNewSessionWithoutDigestIdempotency() {
        String s1 = openOnce(2);
        assertFalse(s1.isBlank());
        assertEquals(0, records(), "无键直通不得写 idempotent_record（参数摘要幂等已关闭）");
        assertEquals(0, commits(), "无键直通不得写 idempotent_commit");

        assertEquals(0, close().path("code").asInt(), close().toString());

        JsonNode second = post("/admin/table/open", open(2), null);
        assertEquals(0, second.path("code").asInt(), second.toString());
        String s2 = second.path("data").path("sessionNo").asText();
        assertFalse(s2.isBlank());
        assertNotEquals(s1, s2, "清台后同参开台必须产生新会话，不得回放旧结果");
        assertEquals(2, sessions(), "两次开台各落一条 dining_session");
        assertEquals(0, records());
        assertEquals(0, commits());
    }

    /** 无键未清台重复开台：业务状态闸门 3007 明确拒绝，会话不落库、幂等表零写入。 */
    @Test
    void noKeyDuplicateOpenOnOccupiedTableIsRejectedByStateGate() {
        String s1 = openOnce(2);
        assertEquals(1, sessions());

        JsonNode again = post("/admin/table/open", open(2), null);
        assertEquals(3007, again.path("code").asInt(), again.toString());
        assertTrue(again.path("msg").asText().contains("该桌台当前不是空闲状态"),
                "拒绝语义应来自桌态闸门：" + again.toString());

        assertEquals(1, sessions(), "被拒开台事务回滚，不得新增会话");
        assertEquals(s1, jdbc.queryForObject(
                "SELECT session_no FROM dining_session WHERE merchant_id=?", String.class, M));
        assertEquals(0, records());
        assertEquals(0, commits());
    }

    /** 带键显式幂等：同键同参回放首次结果（同 sessionNo）；同键不同参 1000 拒绝。 */
    @Test
    void explicitKeyReplaysFirstResultAndRejectsDifferentParams() {
        String key = "toidem-explicit-replay";
        JsonNode first = post("/admin/table/open", open(2), key);
        assertEquals(0, first.path("code").asInt(), first.toString());
        String s1 = first.path("data").path("sessionNo").asText();

        JsonNode replay = post("/admin/table/open", open(2), key);
        assertEquals(0, replay.path("code").asInt(), replay.toString());
        assertEquals(s1, replay.path("data").path("sessionNo").asText(), "同键同参必须回放首次结果");
        assertEquals(1, sessions(), "回放不产生新会话");
        assertEquals(1, records(), "显式键幂等仍写占位记录");

        JsonNode conflict = post("/admin/table/open", open(3), key);
        assertEquals(1000, conflict.path("code").asInt(), conflict.toString());
        assertEquals(1, sessions());
    }
}
