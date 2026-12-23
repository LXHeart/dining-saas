package com.dining.saas;

import com.dining.saas.module.entitlement.model.EntitlementFacts;
import com.dining.saas.module.entitlement.model.EntitlementView;
import com.dining.saas.module.entitlement.service.EntitlementEvaluator;
import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.module.merchant.model.ShopQuotaUsage;
import com.dining.saas.module.store.service.ShopCalendarRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T-FIX-BE-04 防漂移一致性测试（零库单测：只读 .e2e/stack 种子脚本 + 纯计算）。
 *
 * <p>守护三件事（任务书 §3.6）：
 * <ol>
 *   <li>seed-service-contract.sql 中的 snapshot 常量 = 正式 {@link EntitlementSnapshotCodec#encode}
 *       对本测试按规格重建的快照的 canonical 输出，且存储 hash 与之相等；</li>
 *   <li>以该快照组装 facts → {@link EntitlementEvaluator#evaluate}：serviceState=ACTIVE、
 *       configuration=READY、stored_card/multi_shop/coupon_package/advanced_report enabled、
 *       paid_card 非 enabled（OPEN-017 关闭面）、ORDER_CREATE 允许、SHOP quota UNLIMITED；</li>
 *   <li>日历常量：SQL 中 7 条 WEEKLY ALL_DAY 规则重建日历 → {@link ShopCalendarRules} validate
 *       hash 与模板常量相等。</li>
 * </ol>
 * 常量一旦固化进脚本，任何手改（快照、hash、日历规则）都会让本测试变红。
 */
class SeedServiceContractConsistencyTest {

    static final long TENANT = 990001L, SHOP = 1001L;
    static final long ID_PACKAGE = 990200000000000101L;
    static final long ID_REVISION = 990200000000000001L;
    static final String SOURCE_REF = "SEED:DEV-FIX-20261113-01/OPEN-02";
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static String sql;
    static String snapshotJson;
    static String snapshotHash;
    static String calendarHash;

    @BeforeAll
    static void loadSql() throws Exception {
        List<Path> candidates = List.of(
                Paths.get("..", ".e2e", "stack", "seed-service-contract.sql"),
                Paths.get(".e2e", "stack", "seed-service-contract.sql"));
        Path found = null;
        for (Path p : candidates) {
            if (Files.exists(p)) { found = p; break; }
        }
        assertNotNull(found, "找不到 seed-service-contract.sql（候选：" + candidates + "）");
        sql = Files.readString(found, StandardCharsets.UTF_8);

        Matcher m = Pattern.compile("SET @snapshot_json = '(.+?)';").matcher(sql);
        assertTrue(m.find(), "SQL 模板缺 snapshot_json 常量");
        snapshotJson = m.group(1);
        m = Pattern.compile("SET @snapshot_hash = '([0-9a-f]{64})';").matcher(sql);
        assertTrue(m.find(), "SQL 模板缺 snapshot_hash 常量");
        snapshotHash = m.group(1);
        m = Pattern.compile("SET @calendar_hash = '([0-9a-f]{64})';").matcher(sql);
        assertTrue(m.find(), "SQL 模板缺 calendar_hash 常量");
        calendarHash = m.group(1);
    }

    /** 按任务书 §3.5 规格重建快照（与脚本固化值必须逐字一致） */
    static ObjectNode expectedSnapshot() {
        long start = LocalDateTime.of(2026, 1, 1, 0, 0).atZone(ZONE).toInstant().toEpochMilli();
        long end = LocalDateTime.of(2031, 1, 1, 0, 0).atZone(ZONE).toInstant().toEpochMilli();
        ObjectMapper json = new ObjectMapper();
        ObjectNode root = json.createObjectNode();
        root.put("schemaVersion", 1);
        root.put("contractKind", "SUBSCRIPTION");
        root.put("billingCycle", "YEAR");
        root.put("sourceReference", SOURCE_REF);
        root.putObject("package").put("id", Long.toString(ID_PACKAGE)).put("code", "e2e_seed").put("version", 1);
        root.putObject("explicitWindow")
                .put("serviceStart", start).put("serviceEnd", end).put("graceEnd", end)
                .put("timeSource", "EXPLICIT_CONTRACT");
        var prices = root.putObject("prices");
        prices.put("currency", "CNY").put("unit", "FEN").put("source", SOURCE_REF);
        prices.putNull("base").putNull("extraShop").putArray("featurePackages");
        var caps = root.putArray("capabilities");
        for (String code : new String[]{"stored_card", "multi_shop", "coupon_package", "advanced_report"}) {
            var c = caps.addObject();
            c.put("code", code).put("enabled", true).putObject("scope").put("mode", "TENANT").putArray("shopIds");
        }
        var paid = caps.addObject();
        paid.put("code", "paid_card").put("enabled", false).putObject("scope").put("mode", "TENANT").putArray("shopIds");
        root.putArray("quotas").addObject().put("resource", "SHOP").put("mode", "UNLIMITED").putNull("limit")
                .put("countingPolicy", "OPENED_NOT_ARCHIVED");
        return root;
    }

    @Test
    @DisplayName("snapshot 常量 = 正式 codec canonical 输出且 hash 相等")
    void snapshotConstantMatchesCodecOutput() {
        EntitlementSnapshotCodec codec = new EntitlementSnapshotCodec();
        EntitlementSnapshotCodec.Encoded encoded = codec.encode(expectedSnapshot().toString());
        assertEquals(encoded.json(), snapshotJson, "snapshot_json 常量漂移（必须由 EntitlementSnapshotCodec 重新产出固化）");
        assertEquals(encoded.hash(), snapshotHash, "snapshot_hash 常量漂移");
        // verified() 是运行期读路径的入口：常量必须能通过同一校验
        JsonNode verified = codec.verified(snapshotJson, snapshotHash);
        assertEquals(1, verified.path("schemaVersion").asLong());
    }

    @Test
    @DisplayName("快照组装 facts → evaluator：ACTIVE/READY、能力集与关闭面、SHOP quota")
    void evaluatorAcceptsSeedSnapshot() {
        EntitlementEvaluator evaluator = new EntitlementEvaluator(new EntitlementSnapshotCodec());
        assertTrue(snapshotHash.matches("[0-9a-f]{64}"));

        JsonNode window = null;
        try {
            window = new EntitlementSnapshotCodec().verified(snapshotJson, snapshotHash).path("explicitWindow");
        } catch (Exception e) {
            fail("快照校验失败：" + e.getMessage());
        }
        long start = window.get("serviceStart").asLong();
        long end = window.get("serviceEnd").asLong();
        long grace = window.get("graceEnd").asLong();

        // SQL 中修订行的 DATETIME(3) 字符串必须与 explicitWindow 毫秒在 Asia/Shanghai 下互证
        Matcher m = Pattern.compile("('20\\d\\d-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3}')").matcher(sql);
        List<String> stamps = new ArrayList<>();
        while (m.find()) stamps.add(m.group(1));
        assertTrue(stamps.contains("'2026-01-01 00:00:00.000'") && stamps.contains("'2031-01-01 00:00:00.000'"),
                "模板缺服务窗口时间字符串: " + stamps);
        assertEquals(start, LocalDateTime.parse("2026-01-01T00:00:00.000").atZone(ZONE).toInstant().toEpochMilli());
        assertEquals(end, LocalDateTime.parse("2031-01-01T00:00:00.000").atZone(ZONE).toInstant().toEpochMilli());
        assertEquals(grace, end);

        EntitlementFacts facts = new EntitlementFacts(
                TENANT, 1, 1L,
                new EntitlementFacts.Contract(ID_REVISION, TENANT, "SUB-SEED-990001-001", ID_PACKAGE,
                        1, snapshotJson, snapshotHash, "YEAR", "SUBSCRIPTION",
                        start, end, grace, null, null,
                        "EXPLICIT_CONTRACT", "ACTIVE", "READY", 1L, SOURCE_REF),
                new EntitlementFacts.PackageIdentity(ID_PACKAGE, "e2e_seed", 1, 1, "PUBLISHED"),
                List.of(),
                Set.of(SHOP),
                new ShopQuotaUsage(1L, "AVAILABLE", List.of(), Map.of(SHOP, "OPENED")));
        long now = start + 86_400_000L; // 窗口内任一时点，不依赖真实时钟

        EntitlementEvaluator.Evaluation evaluation = evaluator.evaluate(facts, now);
        EntitlementView view = evaluation.view();
        assertEquals("ACTIVE", view.serviceState(), "服务窗口内须 ACTIVE");
        assertEquals("READY", view.configurationStatus(), "能力集完整须 READY");

        assertTrue(evaluation.action(SHOP, "ORDER_CREATE").allowed(), "开台/下单链须放行");
        for (String code : new String[]{"stored_card", "multi_shop", "coupon_package", "advanced_report"}) {
            assertTrue(evaluation.action(SHOP, code).allowed(), code + " 须 enabled");
        }
        EntitlementEvaluator.Decision paidCard = evaluation.action(SHOP, "paid_card");
        assertFalse(paidCard.allowed(), "paid_card 保持关闭面（OPEN-017）");
        assertEquals(3011, paidCard.errorCode());

        EntitlementView.Quota shopQuota = view.quotas().stream()
                .filter(q -> "SHOP".equals(q.resource())).findFirst().orElse(null);
        assertNotNull(shopQuota, "SHOP quota 须存在");
        assertEquals("UNLIMITED", shopQuota.mode());
        assertEquals("OPENED_NOT_ARCHIVED", shopQuota.countingPolicy());
        assertEquals("AVAILABLE", shopQuota.countingStatus());
        assertEquals("SUB-SEED-990001-001", view.subscriptionNo());
    }

    @Test
    @DisplayName("日历常量：SQL 规则重建的 7 天 ALL_DAY 日历 hash 与模板常量相等")
    void calendarConstantMatchesShopCalendarRules() {
        Matcher block = Pattern.compile("INSERT INTO shop_calendar_rule[^;]+;", Pattern.DOTALL).matcher(sql);
        assertTrue(block.find(), "SQL 模板缺 shop_calendar_rule 段");
        Matcher rows = Pattern.compile(
                "\\((\\d+),\\s*\\d+,\\s*\\d+,\\s*(\\d+),\\s*'([A-Z]+)',\\s*'([^']+)',\\s*'([A-Z_]+)',\\s*'?(\\[[^\\]]*\\])'?",
                Pattern.DOTALL).matcher(block.group());
        TreeMap<Integer, ShopCalendarRules.Rule> weekly = new TreeMap<>();
        int count = 0;
        while (rows.find()) {
            count++;
            assertEquals("990200000000000401", rows.group(2), "规则必须挂在本脚本日历 id 下");
            assertEquals("WEEKLY", rows.group(3));
            assertEquals("ALL_DAY", rows.group(5), "种子日历必须恒为 ALL_DAY");
            assertEquals("[]", rows.group(6).trim(), "ALL_DAY 规则 slots 必须为空数组");
            weekly.put(Integer.valueOf(rows.group(4)), new ShopCalendarRules.Rule("ALL_DAY", List.of()));
        }
        assertEquals(7, count, "必须恰 7 条 WEEKLY 规则（周一~周日）");
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7), weekly.keySet());

        ShopCalendarRules.Validation validation = ShopCalendarRules.validate(
                new ShopCalendarRules.Calendar(weekly, Map.of()).json());
        assertTrue(validation.valid(), "重建日历必须有效: " + validation.issues());
        assertEquals(calendarHash, validation.calendar().hash(), "calendar_hash 常量漂移");
    }
}
