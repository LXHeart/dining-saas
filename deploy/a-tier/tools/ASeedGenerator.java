import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.store.service.ShopCalendarRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A 档播种数据生成器。
 *
 * <p>铁律：所有哈希一律由生产类计算，绝不手工复刻算法。
 * <ul>
 *   <li>权益快照哈希 → {@link EntitlementSnapshotCodec#encode(String)}（排序 + SHA-256）</li>
 *   <li>营业日历哈希 → {@link ShopCalendarRules#validate(JsonNode)} 的 {@code calendar().hash()}</li>
 *   <li>开业证据哈希 / legacy 行哈希 → {@link ShopResourceInput#sha(String)}</li>
 * </ul>
 *
 * <p>生成后逐项自检（离线，不连数据库）：重算哈希、核对 DB 时间字面量与快照毫秒值一致、
 * 核对证据 JSON 键集恰为生产代码要求的 11 个键。
 */
public final class ASeedGenerator {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DB_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final ObjectMapper JSON = new ObjectMapper();

    /* ---- 固定标识（A 档专用，与 snowflake 运行时 ID 不冲突的高位段）---- */
    private static final long MERCHANT_ID = 1L;
    private static final String APPID = "wxf4ae013f03f2847c";
    private static final long PACKAGE_ID = 990200000000000101L;
    private static final long SUBSCRIPTION_ID = 990200000000000201L;
    private static final long SHOP_ID = 990200000000000301L;
    private static final long EVIDENCE_ID = 990200000000000401L;
    private static final long CALENDAR_ID = 990200000000000501L;
    private static final long TABLE_ID = 990200000000000601L;
    private static final long CATEGORY_ID = 990200000000000701L;
    private static final long DISH_ID = 990200000000000801L;
    private static final long SKU_ID = 990200000000000901L;
    private static final long MINIAPP_ID = 990200000000001001L;

    private static final String PACKAGE_CODE = "a_tier";
    private static final String SOURCE_REFERENCE = "A-TIER-SEED:2026-12-04/OPENING-01";
    private static final String SHOP_NAME = "A档测试门店";
    private static final String QR_TOKEN = "A-TIER-A01-8F3K2M";
    private static final String VERIFIED_BY = "a-tier-seed";
    private static final String MANIFEST_REFERENCE = "a-tier/opening-manifest.json";
    private static final String ARTIFACT_REFERENCE = "a-tier/opening-evidence-source.json";
    private static final String VERIFICATION_REFERENCE = "a-tier/opening-verification.json";

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "deploy/a-tier/sql/01-seed-a-tier.sql");
        Seed seed = build();
        String sql = render(seed);
        Path parent = out.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(out, sql, StandardCharsets.UTF_8);
        System.out.println("[a-tier] 播种 SQL 已生成：" + out.toAbsolutePath());
        System.out.println("[a-tier] 自检全部通过（哈希均由生产类计算并复算一致）");
    }

    /* ==================== 数据装配 ==================== */

    private record Seed(String snapshotJson, String snapshotHash,
                        String calendarHash,
                        String evidenceJson, String evidenceHash,
                        String legacyRowHash,
                        String manifestSha256, String artifactSha256,
                        long openedMs, long verifiedMs, long createdMs,
                        long serviceStartMs, long serviceEndMs, long graceEndMs,
                        String capabilitiesJson, String quotasJson,
                        String openedTime, String verifiedTime, String createdTime,
                        String serviceStart, String serviceEnd, String graceEnd) {
    }

    private static Seed build() throws Exception {
        /* 1) 营业日历：与 ShopCalendarStore 从 DB 行重建的输入节点同形，
              哈希交给生产类 ShopCalendarRules 算。 */
        ObjectNode calendarInput = JSON.createObjectNode();
        calendarInput.put("zone", "Asia/Shanghai");
        ArrayNode weekly = calendarInput.putArray("weekly");
        for (int day = 1; day <= 7; day++) {
            ObjectNode rule = weekly.addObject();
            rule.put("dayOfWeek", day);
            rule.put("mode", "ALL_DAY");
            rule.putArray("slots");
        }
        calendarInput.putArray("exceptions");
        ShopCalendarRules.Validation validation = ShopCalendarRules.validate(calendarInput);
        if (!validation.valid()) {
            throw new IllegalStateException("营业日历不合法：" + validation.issues());
        }
        String calendarHash = validation.calendar().hash();

        /* 2) 权益快照：窗口跨当前时钟（2020 起、2035 止），毫秒值与 DB 字面量严格相等。 */
        long openedMs = millis(LocalDateTime.of(2020, 1, 1, 0, 0, 0));
        long verifiedMs = openedMs + 1000L;
        long createdMs = openedMs + 2000L;
        long serviceStartMs = millis(LocalDateTime.of(2020, 1, 1, 0, 0, 0));
        long serviceEndMs = millis(LocalDateTime.of(2035, 1, 1, 0, 0, 0));
        long graceEndMs = serviceEndMs;

        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", 1);
        root.put("contractKind", "SUBSCRIPTION");
        root.put("billingCycle", "YEAR");
        root.put("sourceReference", SOURCE_REFERENCE);
        root.putObject("package")
                .put("id", Long.toString(PACKAGE_ID))
                .put("code", PACKAGE_CODE)
                .put("version", 1);
        root.putObject("explicitWindow")
                .put("serviceStart", serviceStartMs)
                .put("serviceEnd", serviceEndMs)
                .put("graceEnd", graceEndMs)
                .put("timeSource", "EXPLICIT_CONTRACT");

        ArrayNode capabilities = root.putArray("capabilities");
        capability(capabilities, "stored_card", true);
        capability(capabilities, "multi_shop", true);
        capability(capabilities, "coupon_package", true);
        capability(capabilities, "advanced_report", true);
        capability(capabilities, "paid_card", false);

        ArrayNode quotas = root.putArray("quotas");
        quotas.addObject()
                .put("resource", "SHOP")
                .put("mode", "UNLIMITED")
                .putNull("limit")
                .put("countingPolicy", "OPENED_NOT_ARCHORED");

        root.putObject("prices")
                .putNull("base")
                .put("currency", "CNY")
                .putNull("extraShop")
                .put("source", SOURCE_REFERENCE)
                .put("unit", "FEN")
                .putArray("featurePackages");

        EntitlementSnapshotCodec codec = new EntitlementSnapshotCodec();
        EntitlementSnapshotCodec.Encoded encoded = codec.encode(root.toString());
        String snapshotJson = encoded.json();
        String snapshotHash = encoded.hash();
        String capabilitiesJson = JSON.writeValueAsString(capabilities);
        String quotasJson = JSON.writeValueAsString(quotas);

        /* 3) 门店开业证据：11 个键，legacy 行哈希用生产类的 sha。 */
        String entryKey = "tenant:" + MERCHANT_ID + "/shop:" + SHOP_ID;
        String manifestSha256 = ShopResourceInput.sha(
                MANIFEST_REFERENCE + "|shop=" + SHOP_ID + "|opened=" + openedMs);
        String artifactSha256 = ShopResourceInput.sha(
                ARTIFACT_REFERENCE + "|shop=" + SHOP_ID + "|opened=" + openedMs);
        String legacyRowHash = ShopResourceInput.sha(
                SHOP_ID + "|" + MERCHANT_ID + "|" + SHOP_NAME + "|" + openedMs);

        ObjectNode evidence = JSON.createObjectNode();
        evidence.put("schemaVersion", 1);
        evidence.put("merchantId", Long.toString(MERCHANT_ID));
        evidence.put("shopId", Long.toString(SHOP_ID));
        evidence.put("sourceType", "LEGACY_OPENED");
        evidence.put("evidenceClass", "LOCAL_SYNTHETIC");
        evidence.put("openedAt", openedMs);
        evidence.put("timeSource", "SOURCE_CREATED_AT");
        evidence.put("legacyRowHash", legacyRowHash);
        evidence.putObject("manifest")
                .put("reference", MANIFEST_REFERENCE)
                .put("sha256", manifestSha256)
                .put("entryKey", entryKey);
        evidence.putArray("sourceArtifacts").addObject()
                .put("reference", ARTIFACT_REFERENCE)
                .put("sha256", artifactSha256)
                .put("entryKey", entryKey);
        evidence.putObject("verification")
                .put("verifiedBy", VERIFIED_BY)
                .put("reference", VERIFICATION_REFERENCE)
                .put("verifiedAt", verifiedMs);
        String evidenceJson = JSON.writeValueAsString(evidence);
        String evidenceHash = ShopResourceInput.sha(evidenceJson);

        Seed seed = new Seed(snapshotJson, snapshotHash, calendarHash,
                evidenceJson, evidenceHash, legacyRowHash, manifestSha256, artifactSha256,
                openedMs, verifiedMs, createdMs,
                serviceStartMs, serviceEndMs, graceEndMs,
                capabilitiesJson, quotasJson,
                time(openedMs), time(verifiedMs), time(createdMs),
                time(serviceStartMs), time(serviceEndMs), time(graceEndMs));
        verify(seed);
        return seed;
    }

    private static void capability(ArrayNode capabilities, String code, boolean enabled) {
        capabilities.addObject()
                .put("code", code)
                .put("enabled", enabled)
                .putObject("scope")
                .put("mode", "TENANT")
                .putArray("shopIds");
    }

    /* ==================== 离线自检 ==================== */

    private static void verify(Seed seed) throws Exception {
        /* 1) 权益快照：再编一次，哈希必须一致（canonical 幂等）。 */
        EntitlementSnapshotCodec codec = new EntitlementSnapshotCodec();
        EntitlementSnapshotCodec.Encoded again = codec.encode(seed.snapshotJson());
        require(seed.snapshotHash().equals(again.hash()), "权益快照哈希复算不一致");
        require(seed.snapshotJson().equals(again.json()), "权益快照 canonical 化不幂等");

        /* 2) 快照里的合同窗口毫秒值必须与写入 DB 的 DATETIME(3) 字面量严格相等。 */
        JsonNode root = JSON.readTree(seed.snapshotJson());
        JsonNode window = root.get("explicitWindow");
        require(window.get("serviceStart").asLong() == seed.serviceStartMs(), "serviceStart 毫秒值不一致");
        require(window.get("serviceEnd").asLong() == seed.serviceEndMs(), "serviceEnd 毫秒值不一致");
        require(window.get("graceEnd").asLong() == seed.graceEndMs(), "graceEnd 毫秒值不一致");
        require("EXPLICIT_CONTRACT".equals(window.get("timeSource").asText()), "timeSource 不是 EXPLICIT_CONTRACT");
        require("SUBSCRIPTION".equals(root.get("contractKind").asText()), "contractKind 不符");
        require("YEAR".equals(root.get("billingCycle").asText()), "billingCycle 不符");
        require(SOURCE_REFERENCE.equals(root.get("sourceReference").asText()), "sourceReference 不符");
        require(Long.toString(PACKAGE_ID).equals(root.get("package").get("id").asText()), "package.id 不符");

        /* 3) 营业日历：用 DB 行重建的输入节点复算哈希。 */
        ObjectNode rebuilt = JSON.createObjectNode();
        rebuilt.put("zone", "Asia/Shanghai");
        ArrayNode weekly = rebuilt.putArray("weekly");
        for (int day = 1; day <= 7; day++) {
            ObjectNode rule = weekly.addObject();
            rule.put("dayOfWeek", day);
            rule.put("mode", "ALL_DAY");
            rule.putArray("slots");
        }
        rebuilt.putArray("exceptions");
        ShopCalendarRules.Validation validation = ShopCalendarRules.validate(rebuilt);
        require(validation.valid(), "营业日历重建后不合法");
        require(seed.calendarHash().equals(validation.calendar().hash()), "营业日历哈希复算不一致");

        /* 4) 开业证据：哈希复算 + 11 个键 + 时间毫秒一致。 */
        require(seed.evidenceHash().equals(ShopResourceInput.sha(seed.evidenceJson())), "证据哈希复算不一致");
        require(seed.legacyRowHash().equals(ShopResourceInput.sha(
                SHOP_ID + "|" + MERCHANT_ID + "|" + SHOP_NAME + "|" + seed.openedMs())), "legacy 行哈希复算不一致");
        JsonNode evidence = JSON.readTree(seed.evidenceJson());
        Set<String> expected = new LinkedHashSet<>(java.util.List.of(
                "schemaVersion", "merchantId", "shopId", "sourceType", "evidenceClass", "openedAt",
                "timeSource", "legacyRowHash", "manifest", "sourceArtifacts", "verification"));
        Set<String> actual = new LinkedHashSet<>();
        evidence.fieldNames().forEachRemaining(actual::add);
        require(expected.equals(actual), "证据 JSON 键集不是生产代码要求的 11 个键：" + actual);
        require(evidence.get("openedAt").asLong() == seed.openedMs(), "证据 openedAt 毫秒值不一致");
        require(evidence.get("verification").get("verifiedAt").asLong() == seed.verifiedMs(), "证据 verifiedAt 毫秒值不一致");
        require(seed.manifestSha256().equals(evidence.get("manifest").get("sha256").asText()), "manifest sha256 不一致");
        require(seed.artifactSha256().equals(
                evidence.get("sourceArtifacts").get(0).get("sha256").asText()), "artifact sha256 不一致");
        require(seed.legacyRowHash().equals(evidence.get("legacyRowHash").asText()), "legacyRowHash 不一致");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("自检失败：" + message);
    }

    /* ==================== SQL 渲染 ==================== */

    private static String render(Seed s) {
        StringBuilder b = new StringBuilder();
        b.append("-- A 档播种数据（dining_saas）\n");
        b.append("-- 生成器：deploy/a-tier/tools/ASeedGenerator.java（哈希全部由生产类计算并离线复算自检）\n");
        b.append("-- 目标：让「只测试」的 A 档能真实走通登录 → 绑桌 → 报价 → 下单 → 支付确认\n");
        b.append("-- 依赖：先执行 docs/db/点餐SaaS系统-DDL-v4.sql（空库直接跑，不重放 migrations）\n");
        b.append("-- 幂等：重复执行安全（先删后插；guard 行用 ON DUPLICATE KEY UPDATE）\n");
        b.append("--\n");
        b.append("-- @a-tier qr_token=").append(QR_TOKEN).append("\n");
        b.append("-- @a-tier dish_id=").append(DISH_ID).append("\n");
        b.append("-- @a-tier shop_id=").append(SHOP_ID).append("\n");
        b.append("-- @a-tier appid=").append(APPID).append("\n");
        b.append("-- @a-tier table_no=A01\n");
        b.append("-- @a-tier subscription_no=SUB-A-TIER-0001\n");
        b.append("\n");
        b.append("USE dining_saas;\n");
        b.append("SET NAMES utf8mb4;\n");
        b.append("START TRANSACTION;\n");
        b.append("-- 1) 小程序授权行：登录前 X-AppId → merchant_miniapp → merchant_id 的唯一入口\n");
        b.append("DELETE FROM merchant_miniapp WHERE appid = ").append(sql(APPID)).append(";\n");
        b.append("INSERT INTO merchant_miniapp (id, merchant_id, appid, app_secret_enc, refresh_token_enc, auth_status, authed_at)\n");
        b.append("VALUES (").append(MINIAPP_ID).append(", ").append(MERCHANT_ID).append(", ").append(sql(APPID))
                .append(", NULL, X'00', 1, '").append(s.openedTime()).append("');\n");
        b.append("-- 2) 套餐版本：权益快照里 package.id / code / version 必须与本行逐字相等\n");
        b.append("DELETE FROM saas_package_version WHERE id = ").append(PACKAGE_ID).append(";\n");
        b.append("INSERT INTO saas_package_version (id, package_code, version, name, status, schema_version,\n");
        b.append("    billing_cycles_json, base_prices_json, extra_shop_prices_json, feature_packages_json,\n");
        b.append("    capabilities_json, quotas_json, source_reference, created_by, published_at)\n");
        b.append("VALUES (").append(PACKAGE_ID).append(", ").append(sql(PACKAGE_CODE)).append(", 1, ")
                .append(sql("A档测试套餐")).append(", 'PUBLISHED', 1,\n");
        b.append("    '[\"YEAR\"]', '{}', '{}', '[]',\n");
        b.append("    ").append(sql(s.capabilitiesJson())).append(",\n");
        b.append("    ").append(sql(s.quotasJson())).append(",\n");
        b.append("    ").append(sql(SOURCE_REFERENCE)).append(", NULL, '").append(s.openedTime()).append("');\n");
        b.append("-- 3) 合同（订阅修订）：explicitWindow 的毫秒值与下面三个 DATETIME(3) 严格相等\n");
        b.append("DELETE FROM merchant_subscription_revision WHERE id = ").append(SUBSCRIPTION_ID).append(";\n");
        b.append("INSERT INTO merchant_subscription_revision (id, merchant_id, subscription_no, package_version_id,\n");
        b.append("    snapshot_schema_version, snapshot_json, snapshot_hash, billing_cycle, contract_kind,\n");
        b.append("    service_start, service_end, grace_end, trial_days, grace_days, time_source, status,\n");
        b.append("    configuration_status, entitlement_version, source_reference, created_by)\n");
        b.append("VALUES (").append(SUBSCRIPTION_ID).append(", ").append(MERCHANT_ID).append(", 'SUB-A-TIER-0001', ")
                .append(PACKAGE_ID).append(", 1,\n");
        b.append("    ").append(sql(s.snapshotJson())).append(",\n");
        b.append("    ").append(sql(s.snapshotHash())).append(",\n");
        b.append("    'YEAR', 'SUBSCRIPTION',\n");
        b.append("    '").append(s.serviceStart()).append("', '").append(s.serviceEnd()).append("', '").append(s.graceEnd()).append("',\n");
        b.append("    NULL, NULL, 'EXPLICIT_CONTRACT', 'ACTIVE', 'READY', 1, ")
                .append(sql(SOURCE_REFERENCE)).append(", NULL);\n");
        b.append("-- 4) 权益闸门：指向当前合同；版本必须 >= 合同 entitlement_version\n");
        b.append("INSERT INTO merchant_entitlement_guard (merchant_id, version, current_subscription_id)\n");
        b.append("VALUES (").append(MERCHANT_ID).append(", 1, ").append(SUBSCRIPTION_ID).append(")\n");
        b.append("ON DUPLICATE KEY UPDATE version = 1, current_subscription_id = ").append(SUBSCRIPTION_ID).append(";\n");
        b.append("-- 5) 门店：created_at 必须显式写入且与 opened_at 完全相同（ShopQuotaReader 的三等式）\n");
        b.append("DELETE FROM shop WHERE id = ").append(SHOP_ID).append(";\n");
        b.append("INSERT INTO shop (id, merchant_id, name, type, business_status, status, created_at, updated_at,\n");
        b.append("    opened_at, opened_source, opened_reference, resource_version,\n");
        b.append("    archived_at, archive_reason, archived_by, archived_reference)\n");
        b.append("VALUES (").append(SHOP_ID).append(", ").append(MERCHANT_ID).append(", ").append(sql(SHOP_NAME))
                .append(", 1, 1, 1, '").append(s.openedTime()).append("', '").append(s.openedTime()).append("',\n");
        b.append("    '").append(s.openedTime()).append("', 'LEGACY_OPENED', ")
                .append(sql("shop_opening_evidence:" + EVIDENCE_ID)).append(", 1,\n");
        b.append("    NULL, NULL, NULL, NULL);\n");
        b.append("-- 6) 开业证据：evidence_hash = sha256(evidence_json 原文)，键集恰为生产代码要求的 11 个\n");
        b.append("DELETE FROM shop_opening_evidence WHERE id = ").append(EVIDENCE_ID).append(";\n");
        b.append("INSERT INTO shop_opening_evidence (id, merchant_id, shop_id, schema_version, source_type,\n");
        b.append("    evidence_class, opened_at, time_source, manifest_reference, manifest_sha256, legacy_row_hash,\n");
        b.append("    evidence_json, evidence_hash, verified_by, verification_reference, verified_at, created_at, status)\n");
        b.append("VALUES (").append(EVIDENCE_ID).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                .append(", 1, 'LEGACY_OPENED', 'LOCAL_SYNTHETIC',\n");
        b.append("    '").append(s.openedTime()).append("', 'SOURCE_CREATED_AT', ")
                .append(sql(MANIFEST_REFERENCE)).append(",\n");
        b.append("    ").append(sql(s.manifestSha256())).append(", ").append(sql(s.legacyRowHash())).append(",\n");
        b.append("    ").append(sql(s.evidenceJson())).append(",\n");
        b.append("    ").append(sql(s.evidenceHash())).append(", ").append(sql(VERIFIED_BY)).append(", ")
                .append(sql(VERIFICATION_REFERENCE)).append(",\n");
        b.append("    '").append(s.verifiedTime()).append("', '").append(s.createdTime()).append("', 'VERIFIED');\n");
        b.append("-- 7) 营业日历：7 条 ALL_DAY（任意时刻可下单），calendar_hash 由生产类算\n");
        b.append("DELETE FROM shop_calendar_rule WHERE calendar_id = ").append(CALENDAR_ID).append(";\n");
        b.append("DELETE FROM shop_calendar WHERE id = ").append(CALENDAR_ID).append(";\n");
        b.append("INSERT INTO shop_calendar (id, merchant_id, shop_id, schema_version, zone, version, calendar_hash, created_at, updated_at)\n");
        b.append("VALUES (").append(CALENDAR_ID).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                .append(", 1, 'Asia/Shanghai', 1, ").append(sql(s.calendarHash())).append(",\n");
        b.append("    '").append(s.openedTime()).append("', '").append(s.openedTime()).append("');\n");
        for (int day = 1; day <= 7; day++) {
            b.append("INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)\n");
            b.append("VALUES (").append(CALENDAR_ID + day).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                    .append(", ").append(CALENDAR_ID).append(", 'WEEKLY', '").append(day)
                    .append("', 'ALL_DAY', '[]', '").append(s.openedTime()).append("', '").append(s.openedTime()).append("');\n");
        }
        b.append("\n");

        b.append("-- 8) 桌台：status=0 空闲；qr_token 供真机「输入桌码」使用\n");
        b.append("DELETE FROM dining_table WHERE id = ").append(TABLE_ID).append(";\n");
        b.append("INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no, seats, qr_token, status, session_id)\n");
        b.append("VALUES (").append(TABLE_ID).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                .append(", NULL, 'A01', 4, ").append(sql(QR_TOKEN)).append(", 0, NULL);\n");
        b.append("-- 9) 菜品与 SKU：每个菜品恰有 1 条启用 SKU（normalizeSkus 要求数量恰为 1）\n");
        b.append("DELETE FROM dish_category WHERE id = ").append(CATEGORY_ID).append(";\n");
        b.append("INSERT INTO dish_category (id, merchant_id, shop_id, name, sort, status)\n");
        b.append("VALUES (").append(CATEGORY_ID).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                .append(", ").append(sql("热销")).append(", 1, 1);\n");
        b.append("DELETE FROM dish WHERE id = ").append(DISH_ID).append(";\n");
        b.append("INSERT INTO dish (id, merchant_id, shop_id, category_id, name, type, description, price, unit, sort, status, sold_out, monthly_sales)\n");
        b.append("VALUES (").append(DISH_ID).append(", ").append(MERCHANT_ID).append(", ").append(SHOP_ID)
                .append(", ").append(CATEGORY_ID).append(", ").append(sql("招牌牛肉饭"))
                .append(", 1, ").append(sql("A档验收用菜品"))
                .append(", 1800, ").append(sql("份")).append(", 1, 1, 0, 0);\n");
        b.append("DELETE FROM sku WHERE id = ").append(SKU_ID).append(";\n");
        b.append("INSERT INTO sku (id, merchant_id, dish_id, spec_signature, sku_code, price_delta, status)\n");
        b.append("VALUES (").append(SKU_ID).append(", ").append(MERCHANT_ID).append(", ").append(DISH_ID)
                .append(", '', ").append(sql("A-TIER-DISH-001")).append(", 0, 1);\n");
        b.append("COMMIT;\n");
        b.append("\n");
        b.append("-- 自检 SQL（部署后执行，应全部返回 1）\n");
        b.append("SELECT 'guard-bound' AS chk, COUNT(*) = 1 AS ok FROM merchant_entitlement_guard\n");
        b.append(" WHERE merchant_id = ").append(MERCHANT_ID).append(" AND current_subscription_id = ").append(SUBSCRIPTION_ID).append("\n");
        b.append("UNION ALL SELECT 'calendar-rules', COUNT(*) = 7 FROM shop_calendar_rule WHERE calendar_id = ").append(CALENDAR_ID).append("\n");
        b.append("UNION ALL SELECT 'sku-per-dish', COUNT(*) = 1 FROM sku WHERE dish_id = ").append(DISH_ID).append(" AND status = 1\n");
        b.append("UNION ALL SELECT 'miniapp-authorized', COUNT(*) = 1 FROM merchant_miniapp WHERE appid = ")
                .append(sql(APPID)).append(" AND auth_status = 1;\n");
        return b.toString();
    }

    private static String sql(String raw) {
        return "'" + raw.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    private static long millis(LocalDateTime time) {
        return time.atZone(ZONE).toInstant().toEpochMilli();
    }

    private static String time(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZONE).format(DB_TIME);
    }
}
