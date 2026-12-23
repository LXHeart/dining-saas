package com.dining.saas;

import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 桌码物料两端点 HTTP 定向测试（api-contract 1.30.0 IF-SF-018-A/B）：
 * 鉴权/权限点（account:manage）、scoped 路由登记、以及批量端点的
 * Content-Type 两态分支（成功 application/zip 二进制 vs 拒绝 Result 信封 JSON）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("桌码物料两端点 HTTP：权限、路由登记、Content-Type 分支")
class TableQrMaterialHttpTest {

    static final long M = 998997200L, A = M + 1, S = M + 2, AREA = M + 3,
            T = M + 70, T2 = M + 71, MINIAPP = M + 90;
    static final String TOKEN_T = "qrmat-http-0000001";
    static final String TOKEN_T2 = "qrmat-http-0000002";

    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwt;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager manager;

    @BeforeEach
    void setup() {
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant WHERE id=? OR merchant_no='TQR_HTTP_TEST'",
                Integer.class, M));
        jdbc.update("INSERT INTO merchant(id,merchant_no,name,status) VALUES(?,'TQR_HTTP_TEST','桌码物料HTTP测试',1)", M);
        FixtureEntitlements.active(jdbc, M);
        FixtureActors.admin(jdbc, M, A);
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,'桌码物料HTTP门店',1,1)", S, M);
        FixtureShopOpening.opened(jdbc, manager, M, S, M + 800);
        FixtureShopCalendar.set(jdbc, manager, M, S, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,?,1,1)", AREA, M, S, "大厅");
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,4,?,0)",
                T, M, S, AREA, "H01", TOKEN_T);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,4,?,3)",
                T2, M, S, AREA, "H02", TOKEN_T2);
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,app_secret_enc,refresh_token_enc,auth_status,authed_at)"
                + " VALUES(?,?,?,?,?,?,NOW(3))", MINIAPP, M, "wx-qr-mat-http", "stub-secret".getBytes(),
                "stub-refresh".getBytes(), 1);
        com.dining.saas.security.UserContext.clear();
        com.dining.saas.tenant.TenantContext.clear();
    }

    @AfterEach
    void cleanup() {
        com.dining.saas.security.UserContext.clear();
        com.dining.saas.tenant.TenantContext.clear();
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM table_area WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM resource_request WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?", M);
        FixtureShopCalendar.cleanup(jdbc, M);
        FixtureEntitlements.cleanup(jdbc, M);
        jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM admin_user_role WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM admin_role WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM shop WHERE merchant_id=?", M);
        jdbc.update("DELETE FROM merchant WHERE id=?", M);
    }

    /* ==================== helpers ==================== */

    String superToken() {
        return jwt.generate(A, TokenType.ADMIN, M, true, Set.of(), false, 0, tokenVersion(A));
    }

    /** scoped（SET 门店范围）非超管账号；perms 决定 JWT 声明与角色权限（两边都要有） */
    String scopedToken(long id, List<String> perms) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode)"
                + " VALUES(?,?,?,'unused',0,1,'SET')", id, M, "staff_" + id);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)", id + 100, M, id, S);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'staff')", id + 1000, M, "staff_" + id);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)", id + 2000, M, id, id + 1000);
        for (int i = 0; i < perms.size(); i++) {
            jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id)"
                    + " SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?", id + 3000 + i, M, id + 1000, perms.get(i));
        }
        return jwt.generate(id, TokenType.ADMIN, M, false, new HashSet<>(perms), false, 0, tokenVersion(id));
    }

    private int tokenVersion(long userId) {
        return jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?", Integer.class, userId);
    }

    ResponseEntity<byte[]> get(String path, String token) {
        HttpHeaders h = new HttpHeaders();
        if (token != null) {
            h.setBearerAuth(token);
        }
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(h), byte[].class);
    }

    JsonNode jsonBody(byte[] body) throws Exception {
        return json.readTree(new String(body, StandardCharsets.UTF_8));
    }

    Map<String, byte[]> unzip(byte[] zip) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                entries.put(e.getName(), zis.readAllBytes());
            }
        }
        return entries;
    }

    /* ==================== IF-SF-018-A 单桌 ==================== */

    @Test
    @DisplayName("单桌物料 HTTP：超管 200 信封 code=0，qrToken 回显 + source=STUB + data URL")
    void singleViaHttpReturnsEnvelope() throws Exception {
        ResponseEntity<byte[]> resp = get("/admin/table/" + T + "/qrcode/material", superToken());
        assertEquals(200, resp.getStatusCode().value());
        MediaType ct = resp.getHeaders().getContentType();
        assertTrue(ct != null && ct.includes(MediaType.APPLICATION_JSON), "信封走 JSON: " + ct);
        JsonNode body = jsonBody(resp.getBody());
        assertEquals(0, body.path("code").asInt(), body.toString());
        assertEquals(String.valueOf(T), body.path("data").path("tableId").asText());
        assertEquals("H01", body.path("data").path("tableNo").asText());
        assertEquals(TOKEN_T, body.path("data").path("qrToken").asText(), "当前生效 token 只读回显");
        assertEquals("STUB", body.path("data").path("source").asText());
        assertTrue(body.path("data").path("imageBase64").asText().startsWith("data:image/png;base64,"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE target_id=?", Long.class, T),
                "GET 只读幂等：不写操作日志");
    }

    @Test
    @DisplayName("单桌物料：未登录 → HTTP 401（拦截器口径，不是 200+2001）")
    void singleWithoutTokenIs401() {
        ResponseEntity<byte[]> resp = get("/admin/table/" + T + "/qrcode/material", null);
        assertEquals(401, resp.getStatusCode().value());
    }

    @Test
    @DisplayName("scoped 账号有 account:manage：两条新路由已登记，单桌/批量均可访问")
    void scopedAccountWithManagePermissionPassesRegisteredRoutes() throws Exception {
        String token = scopedToken(M + 201, List.of("account:manage"));
        ResponseEntity<byte[]> single = get("/admin/table/" + T + "/qrcode/material", token);
        JsonNode body = jsonBody(single.getBody());
        assertEquals(0, body.path("code").asInt(), "SET 范围账号 + account:manage → 放行（路由已登记）: " + body);

        ResponseEntity<byte[]> batch = get("/admin/table/qrcode/batch?shopId=" + S, token);
        assertEquals(200, batch.getStatusCode().value());
        assertTrue(String.valueOf(batch.getHeaders().getContentType()).contains("application/zip"),
                "批量端点对 scoped 账号同样放行");
        assertTrue(batch.getBody().length > 0 && batch.getBody()[0] == 'P' && batch.getBody()[1] == 'K');
    }

    @Test
    @DisplayName("scoped 账号缺 account:manage：路由已登记但权限点拒绝 → 2003（fail 点在权限不在路由）")
    void scopedAccountWithoutManagePermissionGets2003() throws Exception {
        String token = scopedToken(M + 202, List.of("table:operate"));
        ResponseEntity<byte[]> single = get("/admin/table/" + T + "/qrcode/material", token);
        JsonNode body = jsonBody(single.getBody());
        assertEquals(2003, body.path("code").asInt(), body.toString());
        assertTrue(body.path("msg").asText().contains("account:manage"));

        ResponseEntity<byte[]> batch = get("/admin/table/qrcode/batch?shopId=" + S, token);
        JsonNode batchBody = jsonBody(batch.getBody());
        assertEquals(2003, batchBody.path("code").asInt(), batchBody.toString());
        assertTrue(batchBody.path("msg").asText().contains("account:manage"));
    }

    /* ==================== IF-SF-018-B 批量 ==================== */

    @Test
    @DisplayName("批量打包 HTTP：成功 = application/zip 二进制（PK 头 + manifest.json + png 条目）")
    void batchViaHttpReturnsZipBinary() throws Exception {
        ResponseEntity<byte[]> resp = get("/admin/table/qrcode/batch?shopId=" + S, superToken());
        assertEquals(200, resp.getStatusCode().value());
        MediaType ct = resp.getHeaders().getContentType();
        assertNotNull(ct);
        assertEquals(MediaType.valueOf("application/zip"), ct, "成功不走 Result 信封");
        byte[] zipBytes = resp.getBody();
        assertTrue(zipBytes.length > 2 && zipBytes[0] == 'P' && zipBytes[1] == 'K', "zip 魔数");

        Map<String, byte[]> entries = unzip(zipBytes);
        assertTrue(entries.containsKey("桌码-H01.png"));
        assertFalse(entries.containsKey("桌码-H02.png"), "停用桌不产图");
        JsonNode manifest = json.readTree(new String(entries.get("manifest.json"), StandardCharsets.UTF_8));
        assertEquals(String.valueOf(S), manifest.path("shopId").asText());
        assertEquals("STUB", manifest.path("source").asText());
        assertEquals(1, manifest.path("okCount").asInt());
        assertEquals(1, manifest.path("skipCount").asInt());
    }

    @Test
    @DisplayName("批量拒绝走 JSON 信封（Content-Type 分支的另一态）：未知区域 → 200 + code=1000")
    void batchRejectionKeepsJsonEnvelope() throws Exception {
        // zones 原文中文字符串交由 TestRestTemplate 模板处理器做单次 URL 编码（契约：URL 编码逗号分隔）
        ResponseEntity<byte[]> resp = get(
                "/admin/table/qrcode/batch?shopId=" + S + "&zones=不存在区域",
                superToken());
        assertEquals(200, resp.getStatusCode().value());
        MediaType ct = resp.getHeaders().getContentType();
        assertTrue(ct != null && ct.includes(MediaType.APPLICATION_JSON), "拒绝走信封 JSON: " + ct);
        JsonNode body = jsonBody(resp.getBody());
        assertEquals(1000, body.path("code").asInt(), body.toString());
        assertTrue(body.path("msg").asText().contains("区域不存在"));
    }

    /* ==================== AD-01 越权防线（🔴 放行门槛）HTTP 层两例 ==================== */

    /** scoped（SET）账号，显式指定授权门店集合（scopedToken 固定只链 S，本helper支持范围外门店对照） */
    String scopedTokenForShop(long id, long shopId, List<String> perms) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode)"
                + " VALUES(?,?,?,'unused',0,1,'SET')", id, M, "staff_" + id);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",
                id + 100, M, id, shopId);
        jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'staff')", id + 1000, M, "staff_" + id);
        jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)", id + 2000, M, id, id + 1000);
        for (int i = 0; i < perms.size(); i++) {
            jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id)"
                    + " SELECT ?,?,?,id FROM admin_permission WHERE perm_code=?", id + 3000 + i, M, id + 1000, perms.get(i));
        }
        return jwt.generate(id, TokenType.ADMIN, M, false, new HashSet<>(perms), false, 0, tokenVersion(id));
    }

    @Test
    @DisplayName("AD-01 HTTP：SET 账号请求范围外真实门店的桌台物料 → 2003「无权访问此门店」")
    void singleMaterialOutOfScopeShopGets2003() throws Exception {
        long id = M + 203;
        // 范围外第二家真实门店 + 真实启用桌（触达「存在但范围外」分支，非 3000 不存在、非权限点 2003）
        long s2 = M + 4, area2 = M + 5, t3 = M + 72;
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)", s2, M, "范围外第二门店");
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,?,1,1)", area2, M, s2, "外场");
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status) VALUES(?,?,?,?,?,4,?,0)",
                t3, M, s2, area2, "W01", "qrmat-http-0000003"); // uk_qr_token 全局唯一，不可复用 T2 的串

        String token = scopedTokenForShop(id, S, List.of("account:manage"));
        ResponseEntity<byte[]> resp = get("/admin/table/" + t3 + "/qrcode/material", token);
        assertEquals(200, resp.getStatusCode().value());
        JsonNode body = jsonBody(resp.getBody());
        assertEquals(2003, body.path("code").asInt(), body.toString());
        assertEquals("无权访问此门店", body.path("msg").asText(),
                "scope.require 文案 —— 与权限点拒绝（含 account:manage）按文案可区分");

        // 对照：同账号请求授权范围内桌台 → 放行（正控制，证明拒绝来自范围排除）
        ResponseEntity<byte[]> inScope = get("/admin/table/" + T + "/qrcode/material", token);
        assertEquals(0, jsonBody(inScope.getBody()).path("code").asInt(), inScope.getBody().toString());
    }

    @Test
    @DisplayName("AD-01 HTTP：SET 账号批量显式 shopId=范围外真实门店 → 2003（requested→narrow→require 路径）")
    void batchExplicitShopOutsideScopeGets2003() throws Exception {
        long id = M + 204;
        long s2 = M + 6;
        jdbc.update("INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(?,?,?,1,1)", s2, M, "范围外第三门店");

        String token = scopedTokenForShop(id, S, List.of("account:manage"));
        ResponseEntity<byte[]> resp = get("/admin/table/qrcode/batch?shopId=" + s2, token);
        assertEquals(200, resp.getStatusCode().value());
        JsonNode body = jsonBody(resp.getBody());
        assertEquals(2003, body.path("code").asInt(), body.toString());
        assertEquals("无权访问此门店", body.path("msg").asText(),
                "narrow→require 文案 —— 与 ALL 超管陌生 shopId 的存在性防御「门店不存在或不可访问」可区分");

        // 对照：显式 shopId=授权内门店 → zip（正控制）
        ResponseEntity<byte[]> inScope = get("/admin/table/qrcode/batch?shopId=" + S, token);
        assertTrue(String.valueOf(inScope.getHeaders().getContentType()).contains("application/zip"),
                "范围内显式 shopId 正常打包");
    }
}
