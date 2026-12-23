package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.mini.gateway.StubWxQrCodeGateway;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.mini.gateway.WxQrCodeGateway;
import com.dining.saas.module.mini.mapper.MerchantMiniappMapper;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.module.table.service.TableQrMaterialService;
import com.dining.saas.security.ShopScopeResolver;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 桌码物料两端点定向测试（api-contract 1.30.0 IF-SF-018-A/B；缺陷 E2E-BUG-QRCODE-01；
 * manifest 计数桶口径=1.30.1 增量节 Q-RC-1 定案 a，DEV-FIX-20261116-02）。
 *
 * <p>stub 态（dining.qrcode.gateway 缺省 stub）主路径 + 契约校验序：
 * 单桌 3000/2003→3020→超长防御→3018 通道降级；批量 zip 结构/manifest 部分失败
 * 不整批作废/ zones 与 200 桌上限/显式 shopId 语义。开业证据链走
 * FixtureShopOpening.opened（DEV-FIX-20261115-01 backend-cu1-receipt 先例）。
 */
@SpringBootTest
@DisplayName("桌码物料代生成（T14 单桌 / T15 批量打包，stub 态）")
class TableQrMaterialTest {

    private static final String MERCHANT_NO = "T0007QR";

    private static final long SHOP = 76001L;
    private static final long SHOP2 = 76002L;
    private static final long AREA_HALL = 76101L;
    private static final long AREA_ROOM = 76102L;
    private static final long TABLE_A1 = 76201L;
    private static final long TABLE_A2 = 76202L;
    private static final long TABLE_B1 = 76203L;
    private static final long OPERATOR = 76301L;
    private static final long MINIAPP = 76901L;

    private static final String TOKEN_A1 = "qrmat-a01-0000001";
    private static final String TOKEN_A2 = "qrmat-a02-0000002";
    private static final String TOKEN_B1 = "qrmat-b01-0000003";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private TableQrMaterialService service;
    @Autowired
    private DiningTableMapper tableMapper;
    @Autowired
    private TableAreaMapper areaMapper;
    @Autowired
    private ShopMapper shopMapper;
    @Autowired
    private ShopScopeResolver scopes;
    @Autowired
    private MerchantMiniappMapper miniappMapper;
    @Autowired
    private ObjectMapper json;

    private Long merchantId;
    private final List<Long> extraTables = new ArrayList<>();

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '桌码物料测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc, merchantId);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP, merchantId, "桌码物料测试门店");
        FixtureShopOpening.opened(jdbc, transactionManager, merchantId, SHOP, merchantId + 770000);
        FixtureShopCalendar.set(jdbc, transactionManager, merchantId, SHOP,
                FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,1,1)", AREA_HALL, merchantId, SHOP, "大厅");
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,2,1)", AREA_ROOM, merchantId, SHOP, "包间");

        insertTable(TABLE_A1, AREA_HALL, "A01", 4, TOKEN_A1, 0);
        insertTable(TABLE_A2, AREA_HALL, "A02", 4, TOKEN_A2, 3); // 停用桌
        insertTable(TABLE_B1, AREA_ROOM, "B01", 8, TOKEN_B1, 0);

        authorizeMiniapp(MINIAPP, "wx-qr-mat-stub-1", 1);

        FixtureActors.admin(jdbc, merchantId, OPERATOR);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        FixtureShopCalendar.cleanup(jdbc, merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?", merchantId);
        FixtureEntitlements.cleanup(jdbc, merchantId);
        FixtureActors.cleanup(jdbc, merchantId);
        // AD-01 scoped 账号夹具（qa-scoped-% 前缀，FixtureActors.cleanup 只清 qa-service-%）
        jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_user WHERE merchant_id = ? AND username LIKE 'qa-scoped-%'", merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM table_area WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== helpers ==================== */

    private void insertTable(long id, long areaId, String no, int seats, String token, int status) {
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no,"
                        + " seats, qr_token, status) VALUES (?,?,?,?,?,?,?,?)",
                id, merchantId, SHOP, areaId, no, seats, token, status);
    }

    private void authorizeMiniapp(long id, String appid, int authStatus) {
        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, app_secret_enc,"
                        + " refresh_token_enc, auth_status, authed_at)"
                        + " VALUES (?,?,?,?,?,?,NOW(3))",
                id, merchantId, appid, "stub-secret".getBytes(), "stub-refresh".getBytes(), authStatus);
    }

    /**
     * AD-01 夹具：非 super 的 SET/NONE 范围账号（对照 FixtureActors.admin 的 ALL 超管）。
     * 先例 OpeningCheckFlowTest#limitActors/ownerScope（UPDATE admin_user SET scope_mode=...）。
     * service 层直接走 ShopScopeResolver.resolve —— 权限点门禁在 HTTP 层（PermissionAspect），
     * 这里只核 scope 维度（require/requested）。注意 ShopScopeResolver 会把 scope 缓存在
     * CurrentUser 上：切换授权后必须 actAs() 重建 CurrentUser 才会重读库。
     */
    private void insertScopedAdmin(long id, String scopeMode, Long linkedShop) {
        jdbc.update("INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode)"
                        + " VALUES(?,?,?,'unused',0,1,?)",
                id, merchantId, "qa-scoped-" + id, scopeMode);
        if (linkedShop != null) {
            jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(?,?,?,?)",
                    id + 1, merchantId, id, linkedShop);
        }
    }

    private void actAsScopedAdmin(long id) {
        com.dining.saas.security.CurrentUser u = new com.dining.saas.security.CurrentUser();
        u.setUserId(id);
        u.setMerchantId(merchantId);
        u.setTokenType(com.dining.saas.security.TokenType.ADMIN);
        u.setSuperAdmin(false);
        u.setTokenVersion(jdbc.queryForObject(
                "SELECT token_version FROM admin_user WHERE id = ?", Integer.class, id));
        TenantContext.setTenantId(merchantId);
        UserContext.set(u);
    }

    /** 手工装配：注入指定网关，测通道失败（3018）与部分失败不整批作废（不依赖 Bean 切换） */
    private TableQrMaterialService withGateway(WxQrCodeGateway gateway) {
        return new TableQrMaterialService(tableMapper, areaMapper, shopMapper, scopes,
                miniappMapper, gateway, json);
    }

    private Map<String, byte[]> unzip(byte[] zip) throws Exception {
        Map<String, byte[]> entries = new java.util.LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                entries.put(e.getName(), zis.readAllBytes());
            }
        }
        return entries;
    }

    private JsonNode manifest(Map<String, byte[]> entries) throws Exception {
        byte[] raw = entries.get("manifest.json");
        assertNotNull(raw, "zip 必须带 manifest.json");
        return json.readTree(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
    }

    /* ==================== T14 单桌物料 ==================== */

    @Test
    @DisplayName("单桌物料：原始占位码 data URL + 当前 qrToken 只读回显 + source=STUB，只读无副作用")
    void singleMaterialReturnsRawStubImageWithCurrentToken() throws Exception {
        TableQrMaterialService.MaterialView v = service.material(TABLE_A1);

        assertEquals(Long.valueOf(TABLE_A1), v.tableId());
        assertEquals("A01", v.tableNo());
        assertEquals(TOKEN_A1, v.qrToken(), "qrToken 必须回显当前生效值");
        assertEquals("STUB", v.source(), "缺省 dining.qrcode.gateway=stub → source=STUB");
        assertTrue(v.imageBase64().startsWith("data:image/png;base64,"),
                "必须是完整 data URL：" + v.imageBase64().substring(0, 40));
        byte[] png = java.util.Base64.getDecoder().decode(
                v.imageBase64().substring("data:image/png;base64,".length()));
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(img, "占位码必须是可解析 PNG");
        assertEquals(StubWxQrCodeGateway.STUB_SIZE, img.getWidth());
        // 占位图自带「非生产物料」标注：靠渲染文字无法直读 PNG，但 stub 网关契约由
        // StubWxQrCodeGateway 渲染保证（同模块测试锚点）；这里钉住数据 URL 完整可解

        // 只读：token 不变、无操作日志（GET 天然幂等，不写 admin_operation_log）
        assertEquals(TOKEN_A1, tableMapper.selectById(TABLE_A1).getQrToken());
        assertEquals(Long.valueOf(0L), jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE target_id = ?", Long.class, TABLE_A1));
    }

    @Test
    @DisplayName("单桌校验序：不存在 3000 / 停用 3000 / 超长防御 3000（3020/3018 另测）")
    void singleMaterialValidationOrder() {
        BizException missing = assertThrows(BizException.class, () -> service.material(987654321L));
        assertEquals(3000, missing.getCode());
        assertEquals("桌台不存在", missing.getMessage());

        BizException disabled = assertThrows(BizException.class, () -> service.material(TABLE_A2));
        assertEquals(3000, disabled.getCode());
        assertTrue(disabled.getMessage().contains("桌台已停用"),
                "停用桌拒绝文案（F-05 规则 4）：" + disabled.getMessage());

        // scene 超长防御：现生成规则 16 位不触发，这里显式造 33+ 串
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?",
                "x".repeat(33), TABLE_A1);
        BizException tooLong = assertThrows(BizException.class, () -> service.material(TABLE_A1));
        assertEquals(3000, tooLong.getCode());
        assertTrue(tooLong.getMessage().contains("超长"),
                "scene>32 防御文案：" + tooLong.getMessage());
    }

    @Test
    @DisplayName("3020 兼授权探针：merchant_miniapp 无 auth_status=1 记录 → 3020 授权引导文案")
    void singleMaterialRequiresMerchantAuthorization() {
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        BizException e = assertThrows(BizException.class, () -> service.material(TABLE_A1));
        assertEquals(3020, e.getCode(), "新预留码 3020");
        assertTrue(e.getMessage().contains("请先完成小程序授权"),
                "msg 即授权引导文案，可直接展示：" + e.getMessage());

        // auth_status=2（授权失效）同样 3020：只认 auth_status=1
        authorizeMiniapp(MINIAPP + 1, "wx-qr-mat-stub-2", 2);
        BizException e2 = assertThrows(BizException.class, () -> service.material(TABLE_A1));
        assertEquals(3020, e2.getCode());
    }

    @Test
    @DisplayName("3018 通道失败（仅网关错误；stub 态正常路径不产生此类错误）")
    void singleMaterialMapsChannelFailureTo3018() {
        TableQrMaterialService failing = withGateway((app, scene, page) -> {
            throw new WxQrCodeGateway.WxQrCodeException("45009", "rate limited");
        });
        BizException e = assertThrows(BizException.class, () -> failing.material(TABLE_A1));
        assertEquals(3018, e.getCode(), "微信侧失败统一 3018，不泄漏 errcode");
        assertTrue(e.getMessage().contains("小程序码生成暂不可用"));
    }

    /* ==================== T15 批量打包 ==================== */

    @Test
    @DisplayName("批量全店：zip 含启用桌 png + manifest.json；停用桌 SKIPPED_DISABLED 只入清单")
    void batchZipHappyPathWithDisabledSkipped() throws Exception {
        ResponseEntity<byte[]> resp = service.batch(null, null);

        assertEquals(200, resp.getStatusCode().value());
        assertEquals("application/zip", String.valueOf(resp.getHeaders().getContentType()),
                "成功不走 Result 信封：application/zip");
        Map<String, byte[]> entries = unzip(resp.getBody());
        assertTrue(entries.containsKey("桌码-A01.png"), "zip 条目名与前端单桌下载一致");
        assertTrue(entries.containsKey("桌码-B01.png"));
        assertFalse(entries.containsKey("桌码-A02.png"), "停用桌不产图");

        BufferedImage material = ImageIO.read(new ByteArrayInputStream(entries.get("桌码-A01.png")));
        assertNotNull(material);
        assertEquals(640, material.getWidth());
        assertEquals(700, material.getHeight(), "物料图 640×700（码图 440 居中上距 40）");

        JsonNode m = manifest(entries);
        assertEquals("STUB", m.path("source").asText());
        assertEquals(String.valueOf(SHOP), m.path("shopId").asText(), "shopId 字符串口径");
        assertEquals("桌码物料测试门店", m.path("shopName").asText());
        // ISO-8601 无时区偏移、截断到秒；秒=0 时 LocalDateTime.toString()（ISO_LOCAL_DATE_TIME）
        // 按标准省略 ":00"（实测 2026-11-16T14:00）—— 两种合法形态均接受（原单形态正则
        // 是 ~1/60 概率偶发红 flakes，DEV-FIX-20261116-02 回执登记，main 生成逻辑未动）
        assertTrue(Pattern.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?",
                m.path("generatedAt").asText()), "ISO-8601 无时区偏移，截断到秒");
        assertEquals(2, m.path("okCount").asInt());
        assertEquals(0, m.path("failCount").asInt());
        assertEquals(1, m.path("skipCount").asInt());
        List<String> zoneNames = new ArrayList<>();
        m.path("zones").forEach(z -> zoneNames.add(z.asText()));
        assertEquals(List.of("大厅", "包间"), zoneNames, "缺省=全店：manifest 记全部启用区域");

        JsonNode a01 = null;
        JsonNode a02 = null;
        for (JsonNode t : m.path("tables")) {
            if ("A01".equals(t.path("tableNo").asText())) a01 = t;
            if ("A02".equals(t.path("tableNo").asText())) a02 = t;
        }
        assertNotNull(a01);
        assertEquals("OK", a01.path("status").asText());
        assertTrue(a01.path("reason").isMissingNode(), "OK 行不带 reason");
        assertNotNull(a02);
        assertEquals("SKIPPED_DISABLED", a02.path("status").asText(), "停用桌只入 manifest");
    }

    @Test
    @DisplayName("批量 zones：勾选过滤 + 未知区域 1000 + 超 20 个 1000")
    void batchZoneFilterAndValidation() throws Exception {
        ResponseEntity<byte[]> hall = service.batch(null, "大厅");
        JsonNode m = manifest(unzip(hall.getBody()));
        assertEquals(1, m.path("okCount").asInt(), "勾选大厅：只打 A01");
        assertEquals(1, m.path("skipCount").asInt(), "A02 同区停用桌仍入 manifest");
        assertEquals("大厅", m.path("zones").get(0).asText());

        BizException unknown = assertThrows(BizException.class,
                () -> service.batch(null, "江景位"));
        assertEquals(1000, unknown.getCode());
        assertTrue(unknown.getMessage().contains("区域不存在"));

        String many = "z1,z2,z3,z4,z5,z6,z7,z8,z9,z10,z11,z12,z13,z14,z15,z16,z17,z18,z19,z20,z21";
        BizException limit = assertThrows(BizException.class, () -> service.batch(null, many));
        assertEquals(1000, limit.getCode());
        assertTrue(limit.getMessage().contains("20"));
    }

    @Test
    @DisplayName("批量门店解析：缺省多店 1000 要求显式；显式在范围内成功；陌生 shopId 2003")
    void batchShopResolutionSemantics() throws Exception {
        // 同商户第二家店 → 授权范围（ALL）门店不唯一 → 1000 要求显式
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP2, merchantId, "第二家门店");
        try {
            BizException ambiguous = assertThrows(BizException.class,
                    () -> service.batch(null, null));
            assertEquals(1000, ambiguous.getCode());
            assertTrue(ambiguous.getMessage().contains("shopId"),
                    "要求显式 shopId：" + ambiguous.getMessage());

            ResponseEntity<byte[]> explicit = service.batch(String.valueOf(SHOP), null);
            assertEquals("application/zip", String.valueOf(explicit.getHeaders().getContentType()));
            assertEquals(String.valueOf(SHOP), manifest(unzip(explicit.getBody()))
                    .path("shopId").asText());

            BizException stranger = assertThrows(BizException.class,
                    () -> service.batch("999999999", null));
            assertEquals(2003, stranger.getCode(), "显式 shopId 越界/陌生 → 2003");
        } finally {
            jdbc.update("DELETE FROM shop WHERE id = ?", SHOP2);
        }
    }

    @Test
    @DisplayName("批量上限：拟生成桌数 >200 → 1000 要求分区域分批")
    void batchRejectsMoreThan200Tables() {
        try {
            for (int i = 1; i <= 201; i++) {
                long id = 77100L + i;
                insertTable(id, AREA_HALL, "X" + i, 2, "qrmat-x" + i + "-0000001", 0);
                extraTables.add(id);
            }
            BizException e = assertThrows(BizException.class, () -> service.batch(null, null));
            assertEquals(1000, e.getCode());
            assertTrue(e.getMessage().contains("上限 200 桌"));
        } finally {
            for (Long id : extraTables) {
                jdbc.update("DELETE FROM dining_table WHERE id = ?", id);
            }
            extraTables.clear();
        }
    }

    @Test
    @DisplayName("批量部分失败不整批作废：FAILED reason 短码按 errcode 归类，好桌照常打包")
    void batchPartialFailureKeepsGoodTables() throws Exception {
        StubWxQrCodeGateway stub = new StubWxQrCodeGateway();
        TableQrMaterialService flaky = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new WxQrCodeGateway.WxQrCodeException("45009", "reach max api daily quota");
            }
            return stub.getUnlimited(app, scene, page);
        });

        ResponseEntity<byte[]> resp = flaky.batch(null, null);
        assertEquals("application/zip", String.valueOf(resp.getHeaders().getContentType()),
                "ok>=1：部分失败仍返回 zip，不整批作废");
        Map<String, byte[]> entries = unzip(resp.getBody());
        assertTrue(entries.containsKey("桌码-A01.png"));
        assertFalse(entries.containsKey("桌码-B01.png"), "FAILED 桌不产图");

        JsonNode m = manifest(entries);
        assertEquals(1, m.path("okCount").asInt());
        assertEquals(1, m.path("failCount").asInt());
        JsonNode b01 = null;
        for (JsonNode t : m.path("tables")) {
            if ("B01".equals(t.path("tableNo").asText())) b01 = t;
        }
        assertNotNull(b01);
        assertEquals("FAILED", b01.path("status").asText());
        assertEquals("WXACODE_RATE_LIMITED", b01.path("reason").asText(),
                "45009 → WXACODE_RATE_LIMITED 短码");

        // 非 45009 微信错误 → WXACODE_ERROR；网关外异常 → INTERNAL
        TableQrMaterialService wxErr = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new WxQrCodeGateway.WxQrCodeException("41030", "invalid page");
            }
            return stub.getUnlimited(app, scene, page);
        });
        JsonNode wxM = manifest(unzip(wxErr.batch(null, null).getBody()));
        for (JsonNode t : wxM.path("tables")) {
            if ("B01".equals(t.path("tableNo").asText())) {
                assertEquals("WXACODE_ERROR", t.path("reason").asText());
            }
        }
        TableQrMaterialService internal = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new IllegalStateException("unexpected internal breakage");
            }
            return stub.getUnlimited(app, scene, page);
        });
        JsonNode inM = manifest(unzip(internal.batch(null, null).getBody()));
        for (JsonNode t : inM.path("tables")) {
            if ("B01".equals(t.path("tableNo").asText())) {
                assertEquals("INTERNAL", t.path("reason").asText());
            }
        }
    }

    @Test
    @DisplayName("批量超长桌码跳过不产图；全部失败（ok=0 且有启用桌）→ 整批 3018 不返回空 zip")
    void batchSceneSkipAndAllFailedEnvelope() throws Exception {
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?",
                "y".repeat(40), TABLE_B1);
        ResponseEntity<byte[]> resp = service.batch(null, null);
        JsonNode m = manifest(unzip(resp.getBody()));
        assertEquals(1, m.path("okCount").asInt());
        // 1.30.1 计数桶勘误（Q-RC-1 定案 a）：tables=[A01 OK, B01 SKIPPED_SCENE_TOO_LONG,
        // A02 SKIPPED_DISABLED] → 1/0/2（SKIPPED_ 前缀族全入 skip；旧实现 1/1/1 已勘误）
        assertEquals(0, m.path("failCount").asInt(), "SKIPPED_SCENE_TOO_LONG 不入 fail 桶");
        assertEquals(2, m.path("skipCount").asInt());
        assertTrue(entriesContainStatus(m, "B01", "SKIPPED_SCENE_TOO_LONG"),
                "scene 超长防御：跳过该桌，其余照常");
        assertFalse(unzip(resp.getBody()).containsKey("桌码-B01.png"));

        // 全部启用桌生成失败 → 3018 信封（不返回空 zip）
        TableQrMaterialService failing = withGateway((app, scene, page) -> {
            throw new WxQrCodeGateway.WxQrCodeException("45009", "rate limited");
        });
        BizException e = assertThrows(BizException.class, () -> failing.batch(null, null));
        assertEquals(3018, e.getCode(), "ok=0 且有启用桌 → 3018");
        assertTrue(e.getMessage().contains("小程序码生成暂不可用"));
    }

    @Test
    @DisplayName("批量 3020：商户未授权时不返回 zip，走信封")
    void batchRequiresMerchantAuthorization() {
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        BizException e = assertThrows(BizException.class, () -> service.batch(null, null));
        assertEquals(3020, e.getCode());
    }

    @Test
    @DisplayName("批量 zip 条目名消毒（AD-04）：危险桌号（路径分隔符/控制字符）归一 '_'，manifest 保持原值")
    void batchZipSanitizesDangerousTableNo() throws Exception {
        // 建桌入口仅校验非空（VARCHAR(32) 可容任意字符），恶意桌号可入库 —— 消毒面在 buildZip；
        // 正常名行为不变由 batchZipHappyPathWithDisabledSkipped 的「桌码-A01.png 原样」钉住
        insertTable(76204L, AREA_HALL, "../pwn\nA2", 2, "qrmat-z04-0000001", 0);

        ResponseEntity<byte[]> resp = service.batch(null, null);
        Map<String, byte[]> entries = unzip(resp.getBody());

        assertTrue(entries.containsKey("桌码-.._pwn_A2.png"),
                "'/' 与控制字符归一为 '_'：" + entries.keySet());
        for (String name : entries.keySet()) {
            assertFalse(name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                            || name.chars().anyMatch(c -> c < 0x20 || c == 0x7F),
                    "zip 条目名不得含路径分隔符/控制字符（Zip Slip 判据）：" + name);
        }
        // manifest 的 tableNo 保持原值：消毒只作用于文件名面，JSON 转义面无需改写
        assertTrue(entriesContainStatus(manifest(entries), "../pwn\nA2", "OK"));
    }

    private boolean entriesContainStatus(JsonNode manifest, String tableNo, String status) {
        for (JsonNode t : manifest.path("tables")) {
            if (tableNo.equals(t.path("tableNo").asText())
                    && status.equals(t.path("status").asText())) {
                return true;
            }
        }
        return false;
    }

    /* ==================== manifest 计数桶（契约 1.30.1 增量节，Q-RC-1 定案 a） ==================== */

    @Test
    @DisplayName("计数桶 z3-1 形态回归：tables=[OK, SKIPPED_DISABLED] → 1/0/1（现值即此，防退化）")
    void countBucketZ31DisabledFormRegression() throws Exception {
        ResponseEntity<byte[]> resp = service.batch(null, "大厅");
        JsonNode m = manifest(unzip(resp.getBody()));

        assertEquals(2, m.path("tables").size(), "z3-1 形态 = 恰两行 [OK, SKIPPED_DISABLED]");
        assertEquals(1, m.path("okCount").asInt());
        assertEquals(0, m.path("failCount").asInt());
        assertEquals(1, m.path("skipCount").asInt());
        assertInvariant(m);
        assertFalse(unzip(resp.getBody()).containsKey("桌码-A02.png"), "SKIPPED 桌不产图（不变面）");
    }

    @Test
    @DisplayName("计数桶 z3-2 形态修正：tables=[OK, SKIPPED_SCENE_TOO_LONG] → 1/0/1（旧实现误记 1/1/0）")
    void countBucketZ32SceneLongFormCorrected() throws Exception {
        // ③ F2 同款形态：启用桌 qr_token 37 字符（>32 防御分支）→ SKIPPED_SCENE_TOO_LONG
        jdbc.update("UPDATE dining_table SET status = 0, qr_token = ? WHERE id = ?",
                "y".repeat(37), TABLE_A2);
        ResponseEntity<byte[]> resp = service.batch(null, "大厅");
        JsonNode m = manifest(unzip(resp.getBody()));

        assertEquals(2, m.path("tables").size(),
                "z3-2 形态 = 恰两行 [OK, SKIPPED_SCENE_TOO_LONG]");
        assertEquals(1, m.path("okCount").asInt());
        assertEquals(0, m.path("failCount").asInt(),
                "定案 a 核心修正：scene 超长是数据防御拦截（重试无解），不入 fail 桶");
        assertEquals(1, m.path("skipCount").asInt(), "SKIPPED_ 前缀即桶声明");
        assertTrue(entriesContainStatus(m, "A02", "SKIPPED_SCENE_TOO_LONG"));
        assertInvariant(m);
        assertFalse(unzip(resp.getBody()).containsKey("桌码-A02.png"), "超长跳过桌不产图（不变面）");
    }

    @Test
    @DisplayName("计数桶 FAILED 腿：tables=[OK, FAILED] → 1/1/0（通道失败与 SKIPPED_ 分桶互斥）")
    void countBucketFailedLeg() throws Exception {
        insertTable(76207L, AREA_ROOM, "C01", 4, "qrmat-c01-0000004", 0);
        StubWxQrCodeGateway stub = new StubWxQrCodeGateway();
        TableQrMaterialService flaky = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new WxQrCodeGateway.WxQrCodeException("45009", "reach max api daily quota");
            }
            return stub.getUnlimited(app, scene, page);
        });
        ResponseEntity<byte[]> resp = flaky.batch(null, "包间");
        Map<String, byte[]> entries = unzip(resp.getBody());
        JsonNode m = manifest(entries);

        assertEquals(2, m.path("tables").size(), "FAILED 腿形态 = 恰两行 [OK, FAILED]");
        assertEquals(1, m.path("okCount").asInt());
        assertEquals(1, m.path("failCount").asInt());
        assertEquals(0, m.path("skipCount").asInt());
        // AD-02（R-T4，worklist-round-1）行级闭环：计数对之外钉住行 status/reason/产图，
        // 消除「计数对但行 status/reason 异常」残余组合（同一用例内闭环，不新增用例）
        assertTrue(entriesContainStatus(m, "B01", "FAILED"),
                "failCount=1 由 B01 行承载（行级）");
        assertTrue(entriesContainStatus(m, "C01", "OK"),
                "okCount=1 由 C01 行承载（行级）");
        JsonNode b01 = null;
        for (JsonNode t : m.path("tables")) {
            if ("B01".equals(t.path("tableNo").asText())) b01 = t;
        }
        assertNotNull(b01);
        assertEquals("WXACODE_RATE_LIMITED", b01.path("reason").asText(),
                "45009 → WXACODE_RATE_LIMITED 短码（口径=batchPartialFailureKeepsGoodTables 现例）");
        assertFalse(entries.containsKey("桌码-B01.png"), "FAILED 桌不产图（不变面）");
        assertInvariant(m);
    }

    @Test
    @DisplayName("计数桶混合腿：[OK, FAILED, SKIPPED_DISABLED, SKIPPED_SCENE_TOO_LONG] → 1/1/2 且逐行桶位一一对应")
    void countBucketMixedForm() throws Exception {
        insertTable(76207L, AREA_HALL, "C01", 4, "y".repeat(37), 0); // 启用 + 超长 → SKIPPED_SCENE_TOO_LONG
        StubWxQrCodeGateway stub = new StubWxQrCodeGateway();
        TableQrMaterialService flaky = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new WxQrCodeGateway.WxQrCodeException("45009", "reach max api daily quota");
            }
            return stub.getUnlimited(app, scene, page);
        });
        JsonNode m = manifest(unzip(flaky.batch(null, null).getBody()));

        assertEquals(4, m.path("tables").size());
        assertEquals(1, m.path("okCount").asInt());
        assertEquals(1, m.path("failCount").asInt());
        assertEquals(2, m.path("skipCount").asInt());
        // 逐行桶位一一对应（契约定义即逐行分桶，消费端按同规则可自校验）
        int ok = 0;
        int fail = 0;
        int skip = 0;
        for (JsonNode t : m.path("tables")) {
            String st = t.path("status").asText();
            if (st.startsWith("SKIPPED_")) {
                skip++;
            } else if ("OK".equals(st)) {
                ok++;
            } else if ("FAILED".equals(st)) {
                fail++;
            }
        }
        assertEquals(1, ok, "逐行对账 OK 桶");
        assertEquals(1, fail, "逐行对账 FAILED 桶");
        assertEquals(2, skip, "逐行对账 SKIPPED_ 桶");
        assertInvariant(m);
    }

    @Test
    @DisplayName("计数桶不变式：z3-1/z3-2/三行/混合四形态下 ok+fail+skip == tables.length")
    void countBucketInvariantSumEqualsTablesLength() throws Exception {
        // 形态 a（z3-1）：[OK, SKIPPED_DISABLED]
        assertInvariant(manifest(unzip(service.batch(null, "大厅").getBody())));
        // 形态 b（z3-2）：[OK, SKIPPED_SCENE_TOO_LONG]
        jdbc.update("UPDATE dining_table SET status = 0, qr_token = ? WHERE id = ?",
                "y".repeat(37), TABLE_A2);
        assertInvariant(manifest(unzip(service.batch(null, "大厅").getBody())));
        // 形态 c（三行 1/0/2）：[OK, SKIPPED_DISABLED, SKIPPED_SCENE_TOO_LONG]
        jdbc.update("UPDATE dining_table SET status = 3 WHERE id = ?", TABLE_A2);
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?", "y".repeat(40), TABLE_B1);
        assertInvariant(manifest(unzip(service.batch(null, null).getBody())));
        // 形态 d（混合四行 1/1/2）：[OK, FAILED, SKIPPED_DISABLED, SKIPPED_SCENE_TOO_LONG]
        // （C01 用 z 串：uk_qr_token 唯一，与 A2 的 y 串区分）
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?", TOKEN_B1, TABLE_B1);
        insertTable(76207L, AREA_ROOM, "C01", 4, "z".repeat(37), 0);
        StubWxQrCodeGateway stub = new StubWxQrCodeGateway();
        TableQrMaterialService flaky = withGateway((app, scene, page) -> {
            if (TOKEN_B1.equals(scene)) {
                throw new WxQrCodeGateway.WxQrCodeException("45009", "reach max api daily quota");
            }
            return stub.getUnlimited(app, scene, page);
        });
        assertInvariant(manifest(unzip(flaky.batch(null, null).getBody())));
    }

    /**
     * 契约 1.30.1 不变式：三计数和恒等于 tables.length。服务端 batch() 内有同款断言
     * （不变式破坏即 IllegalStateException，宁失败不记糊涂账）——每次成功 batch 调用
     * 都已在该断言路径上放行，本套件全绿即断言路径被执行且未触发。
     */
    private void assertInvariant(JsonNode m) {
        int sum = m.path("okCount").asInt() + m.path("failCount").asInt()
                + m.path("skipCount").asInt();
        assertEquals(m.path("tables").size(), sum,
                "okCount+failCount+skipCount 必须恒等于 tables.length");
    }

    @Test
    @DisplayName("计数桶 skip-only 3018 闸门：两启用桌均超长 → ok=0 且无 FAILED 行 → 3018 信封（判据=okCount=0）")
    void countBucketSkipOnly3018GatePinnedToOkZero() {
        // AD-03（R-T5，worklist-round-1）：scene 行迁出 fail 桶后的闸门纯度可红回归锚。
        // 构造：A01/B01 两个启用桌 qr_token 均 37+ 字符（数据防御 → SKIPPED_SCENE_TOO_LONG，
        // y/z 串区分避开 uk_qr_token 唯一键），停用桌 A02 token 清空；网关=缺省 stub 不注入
        // 任何通道失败 → 形态=[SKIPPED_SCENE_TOO_LONG×2, SKIPPED_DISABLED]，okCount=0 且
        // failCount=0、不可能出现 FAILED 行（stub 网关无错误路径，跳过唯一来源=token 防御）。
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?", "y".repeat(37), TABLE_A1);
        jdbc.update("UPDATE dining_table SET qr_token = ? WHERE id = ?", "z".repeat(37), TABLE_B1);
        jdbc.update("UPDATE dining_table SET qr_token = '' WHERE id = ?", TABLE_A2);

        // 1.30.1 冻结不变面：3018 闸门判据=okCount=0（服务 batch 计数后闸门，本批未动）。
        // 若闸门被改成依赖 failCount>0，本例纯 skip 形态将不再 3018 而误返回空 ok zip → 红。
        BizException e = assertThrows(BizException.class, () -> service.batch(null, null));
        assertEquals(3018, e.getCode(), "ok=0 且无 FAILED 行（纯 skip）→ 3018 信封，不返回 zip");
        assertTrue(e.getMessage().contains("小程序码生成暂不可用"),
                "3018 信封文案（契约 T15 错误码表，与通道失败同族）");
    }

    /* ==================== AD-01 越权防线（🔴 放行门槛） ==================== */

    @Test
    @DisplayName("AD-01 service 层：SET 范围不含目标店 → 单桌物料 2003（存在性先过、范围后核）+ 范围内正控制")
    void singleMaterialRejectsSetScopeOutsideShop() {
        long scopedId = 76302L;
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP2, merchantId, "范围外第二家门店");
        try {
            // 正控制：同账号授权范围内可正常出码 —— 证明 2003 来自范围排除而非账号本身不可用
            insertScopedAdmin(scopedId, "SET", SHOP);
            actAsScopedAdmin(scopedId);
            TableQrMaterialService.MaterialView own = service.material(TABLE_A1);
            assertEquals("STUB", own.source(), "范围内正控制：SET={本店} 可出码");

            // 负向：切到 SET={另一家真实门店}（重建授权行 + 重建 CurrentUser 触发重解析），
            // 对真实存在且启用、但范围外的桌出码 → 2003
            jdbc.update("UPDATE admin_user_shop SET shop_id = ? WHERE user_id = ?", SHOP2, scopedId);
            UserContext.clear();
            actAsScopedAdmin(scopedId);
            BizException e = assertThrows(BizException.class, () -> service.material(TABLE_A1));
            assertEquals(2003, e.getCode(), "门店范围拒绝 = FORBIDDEN 2003");
            assertEquals("无权访问此门店", e.getMessage(),
                    "与「桌台不存在」(3000) 及权限点拒绝(account:manage) 按文案可区分");
            // 目标桌必须真实存在：这里 TABLE_A1 在 setUp 已插入且启用（触达「存在但范围外」分支）
        } finally {
            jdbc.update("DELETE FROM shop WHERE id = ?", SHOP2);
        }
    }

    @Test
    @DisplayName("AD-01 service 层：scope_mode=NONE → 单桌物料 2003（OpeningCheckFlowTest.java:162 先例同款）")
    void singleMaterialRejectsNoneScope() {
        insertScopedAdmin(76303L, "NONE", null);
        actAsScopedAdmin(76303L);
        BizException e = assertThrows(BizException.class, () -> service.material(TABLE_A1));
        assertEquals(2003, e.getCode());
        assertEquals("无权访问此门店", e.getMessage());
    }

    @Test
    @DisplayName("AD-01 service 层：批量显式 shopId 越界（SET narrow→require）→ 2003，非陌生 id 存在性防御")
    void batchRejectsExplicitShopOutsideSetScope() {
        long scopedId = 76304L;
        // SHOP2 真实存在（同商户第二家店）——触达 requested → narrow → require 拒绝路径，
        // 区别于 ALL 超管下陌生 shopId 的 selectById==null 存在性防御（batchShopResolutionSemantics 已钉）
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP2, merchantId, "范围外第二家门店");
        try {
            insertScopedAdmin(scopedId, "SET", SHOP);
            actAsScopedAdmin(scopedId);
            BizException e = assertThrows(BizException.class,
                    () -> service.batch(String.valueOf(SHOP2), null));
            assertEquals(2003, e.getCode());
            assertEquals("无权访问此门店", e.getMessage(),
                    "narrow→require 文案，与「门店不存在或不可访问」(存在性防御) 可区分");
        } finally {
            jdbc.update("DELETE FROM shop WHERE id = ?", SHOP2);
        }
    }

    /* ==================== AD-05 可生成桌=0 → 1000 分支 ==================== */

    @Test
    @DisplayName("AD-05：勾选区域无可生成启用桌 → 1000「所选区域没有可生成的启用桌台」（非 3018 通道故障）")
    void batchRejects1000WhenSelectedZoneHasNoEnabledTables() {
        // 专设一个仅含停用桌的启用区域：zones 校验通过（区域真实存在），
        // 但 enabled=0 → 走 1000 分支；对照「ok=0 且有启用桌 → 3018」（既有用例已钉）
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,3,1)", 76103L, merchantId, SHOP, "仅停用区");
        insertTable(76205L, 76103L, "Z01", 2, "qrmat-z05-0000001", 3); // 停用桌
        insertTable(76206L, 76103L, "Z02", 2, "qrmat-z06-0000001", 3); // 停用桌

        BizException e = assertThrows(BizException.class, () -> service.batch(null, "仅停用区"));
        assertEquals(1000, e.getCode(), "可生成桌=0 是参数/选择错误（1000），不是通道故障（3018）");
        assertTrue(e.getMessage().contains("所选区域没有可生成的启用桌台"),
                "契约 T15 错误码表 1000 行第 5 场景文案：" + e.getMessage());
    }

    /* ==================== AD-06 凭证取最新授权行 ==================== */

    @Test
    @DisplayName("AD-06：多授权行取 id 最大且 auth_status=1（findLatestAuthorized）——误换 findAnyAuthorized 必红")
    void singleMaterialUsesLatestAuthorizedMiniapp() {
        authorizeMiniapp(MINIAPP + 1, "wx-qr-mat-old", 1);      // id 最小的有效授权（旧 appid）
        authorizeMiniapp(MINIAPP + 3, "wx-qr-mat-invalid", 2);  // id 最大但已失效 → 不参与
        authorizeMiniapp(MINIAPP + 2, "wx-qr-mat-new", 1);      // 最新有效授权（id 次大）

        // 录制网关：捕获出码实际使用的 appid（凭证选择的可观察结果）
        AtomicReference<String> usedAppid = new AtomicReference<>();
        TableQrMaterialService recording = withGateway((app, scene, page) -> {
            usedAppid.set(app.appid());
            return new StubWxQrCodeGateway().getUnlimited(app, scene, page);
        });
        recording.material(TABLE_A1);

        assertEquals("wx-qr-mat-new", usedAppid.get(),
                "凭证必须取 ORDER BY id DESC 的最新 auth_status=1 行（契约凭据口径）；"
                        + "若实现误换 findAnyAuthorized（ORDER BY id ASC）会取到 " + usedAppid.get()
                        + "（旧 appid 参与出码）");
    }

    /* ==================== AD-08 批量物料图内容断言 ==================== */

    @Test
    @DisplayName("AD-08：批量物料图内容——非全白、码区暗模块、桌号/店名文字带、STUB 红字标注、同场景字节级确定性")
    void batchMaterialImageContainsWatermarkContent() throws Exception {
        ResponseEntity<byte[]> resp = service.batch(null, null);
        Map<String, byte[]> entries = unzip(resp.getBody());
        byte[] pngBytes = entries.get("桌码-A01.png");
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(pngBytes));
        assertNotNull(img, "物料图必须可解析 PNG");

        // 契约冻结数字（IF-SF-018-B zip 内容第 1 条 / correct-05 锚）：640×700、码 440×440、居中、上距 40
        assertEquals(640, img.getWidth());
        assertEquals(700, img.getHeight());
        // 码区 = 水平居中 x∈[100,540)、上距 40 → y∈[40,480)（契约冻结推导，非实现常量）
        int qrBandL = (640 - 440) / 2, qrBandT = 40, qrBandB = 40 + 440;

        int nonWhite = 0, qrDark = 0, tableNoDark = 0, shopGray = 0, redLabel = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                if (r <= 240 || g <= 240 || b <= 240) {
                    nonWhite++;
                }
                if (x >= qrBandL && x < qrBandL + 440 && y >= qrBandT && y < qrBandB
                        && r < 128 && g < 128 && b < 128) {
                    qrDark++;
                }
                // 桌号大字带 / 店名小字带：位置为布局锚点的宽容带（correct-05 裁定字号/坐标
                // 偏差不判缺陷），断言只钉「该带存在深色文字像素」，不钉精确坐标
                if (y >= 500 && y < 600 && r < 100 && g < 100 && b < 100) {
                    tableNoDark++;
                }
                if (y >= 600 && y < 645 && r > 60 && r < 170
                        && Math.abs(r - g) < 30 && Math.abs(g - b) < 30) {
                    shopGray++;
                }
                // STUB 标注红字（stub「不得伪装生产物料」硬要求）：红色 (0xC0,0x39,0x2B) 族
                if (r > 140 && g < 110 && b < 110) {
                    redLabel++;
                }
            }
        }
        assertTrue(nonWhite > 1000, "非全白（640×700 纯白可过旧断言的缺陷面，AD-08）：nonWhite=" + nonWhite);
        assertTrue(qrDark > 300, "码区必须含伪码点阵暗模块：qrDark=" + qrDark);
        assertTrue(tableNoDark > 30, "桌号大字带必须有文字像素：tableNoDark=" + tableNoDark);
        assertTrue(shopGray > 20, "店名小字带必须有文字像素：shopGray=" + shopGray);
        assertTrue(redLabel > 30, "STUB 态必须有红色「非生产物料」标注行：redLabel=" + redLabel);

        // 同 (appid, scene) stub 确定性（StubWxQrCodeGateway 契约注释：sha256 派生，同一场景永远同一张图）
        ResponseEntity<byte[]> resp2 = service.batch(null, null);
        assertArrayEquals(pngBytes, unzip(resp2.getBody()).get("桌码-A01.png"),
                "同场景两次批量出码物料图字节级一致（stub 确定性设计，测试稳定复现锚点）");
    }
}
