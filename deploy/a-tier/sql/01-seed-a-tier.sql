-- A 档播种数据（dining_saas）
-- 生成器：deploy/a-tier/tools/ASeedGenerator.java（哈希全部由生产类计算并离线复算自检）
-- 目标：让「只测试」的 A 档能真实走通登录 → 绑桌 → 报价 → 下单 → 支付确认
-- 依赖：先执行 docs/db/点餐SaaS系统-DDL-v4.sql（空库直接跑，不重放 migrations）
-- 幂等：重复执行安全（先删后插；guard 行用 ON DUPLICATE KEY UPDATE）
--
-- @a-tier qr_token=A-TIER-A01-8F3K2M
-- @a-tier dish_id=990200000000000801
-- @a-tier shop_id=990200000000000301
-- @a-tier appid=wxf4ae013f03f2847c
-- @a-tier table_no=A01
-- @a-tier subscription_no=SUB-A-TIER-0001

USE dining_saas;
SET NAMES utf8mb4;
START TRANSACTION;
-- 1) 小程序授权行：登录前 X-AppId → merchant_miniapp → merchant_id 的唯一入口
DELETE FROM merchant_miniapp WHERE appid = 'wxf4ae013f03f2847c';
INSERT INTO merchant_miniapp (id, merchant_id, appid, app_secret_enc, refresh_token_enc, auth_status, authed_at)
VALUES (990200000000001001, 1, 'wxf4ae013f03f2847c', NULL, X'00', 1, '2020-01-01 00:00:00.000');
-- 2) 套餐版本：权益快照里 package.id / code / version 必须与本行逐字相等
DELETE FROM saas_package_version WHERE id = 990200000000000101;
INSERT INTO saas_package_version (id, package_code, version, name, status, schema_version,
    billing_cycles_json, base_prices_json, extra_shop_prices_json, feature_packages_json,
    capabilities_json, quotas_json, source_reference, created_by, published_at)
VALUES (990200000000000101, 'a_tier', 1, 'A档测试套餐', 'PUBLISHED', 1,
    '["YEAR"]', '{}', '{}', '[]',
    '[{"code":"stored_card","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"multi_shop","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"coupon_package","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"advanced_report","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"paid_card","enabled":false,"scope":{"mode":"TENANT","shopIds":[]}}]',
    '[{"resource":"SHOP","mode":"UNLIMITED","limit":null,"countingPolicy":"OPENED_NOT_ARCHORED"}]',
    'A-TIER-SEED:2026-12-04/OPENING-01', NULL, '2020-01-01 00:00:00.000');
-- 3) 合同（订阅修订）：explicitWindow 的毫秒值与下面三个 DATETIME(3) 严格相等
DELETE FROM merchant_subscription_revision WHERE id = 990200000000000201;
INSERT INTO merchant_subscription_revision (id, merchant_id, subscription_no, package_version_id,
    snapshot_schema_version, snapshot_json, snapshot_hash, billing_cycle, contract_kind,
    service_start, service_end, grace_end, trial_days, grace_days, time_source, status,
    configuration_status, entitlement_version, source_reference, created_by)
VALUES (990200000000000201, 1, 'SUB-A-TIER-0001', 990200000000000101, 1,
    '{"billingCycle":"YEAR","capabilities":[{"code":"stored_card","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"multi_shop","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"coupon_package","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"advanced_report","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"paid_card","enabled":false,"scope":{"mode":"TENANT","shopIds":[]}}],"contractKind":"SUBSCRIPTION","explicitWindow":{"graceEnd":2051193600000,"serviceEnd":2051193600000,"serviceStart":1577808000000,"timeSource":"EXPLICIT_CONTRACT"},"package":{"code":"a_tier","id":"990200000000000101","version":1},"prices":{"base":null,"currency":"CNY","extraShop":null,"featurePackages":[],"source":"A-TIER-SEED:2026-12-04/OPENING-01","unit":"FEN"},"quotas":[{"countingPolicy":"OPENED_NOT_ARCHORED","limit":null,"mode":"UNLIMITED","resource":"SHOP"}],"schemaVersion":1,"sourceReference":"A-TIER-SEED:2026-12-04/OPENING-01"}',
    '18e266de5bf1df53bf664ea9b40efd4c1ae80a4b092aa55fc7951a002dbd9814',
    'YEAR', 'SUBSCRIPTION',
    '2020-01-01 00:00:00.000', '2035-01-01 00:00:00.000', '2035-01-01 00:00:00.000',
    NULL, NULL, 'EXPLICIT_CONTRACT', 'ACTIVE', 'READY', 1, 'A-TIER-SEED:2026-12-04/OPENING-01', NULL);
-- 4) 权益闸门：指向当前合同；版本必须 >= 合同 entitlement_version
INSERT INTO merchant_entitlement_guard (merchant_id, version, current_subscription_id)
VALUES (1, 1, 990200000000000201)
ON DUPLICATE KEY UPDATE version = 1, current_subscription_id = 990200000000000201;
-- 5) 门店：created_at 必须显式写入且与 opened_at 完全相同（ShopQuotaReader 的三等式）
DELETE FROM shop WHERE id = 990200000000000301;
INSERT INTO shop (id, merchant_id, name, type, business_status, status, created_at, updated_at,
    opened_at, opened_source, opened_reference, resource_version,
    archived_at, archive_reason, archived_by, archived_reference)
VALUES (990200000000000301, 1, 'A档测试门店', 1, 1, 1, '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000',
    '2020-01-01 00:00:00.000', 'LEGACY_OPENED', 'shop_opening_evidence:990200000000000401', 1,
    NULL, NULL, NULL, NULL);
-- 6) 开业证据：evidence_hash = sha256(evidence_json 原文)，键集恰为生产代码要求的 11 个
DELETE FROM shop_opening_evidence WHERE id = 990200000000000401;
INSERT INTO shop_opening_evidence (id, merchant_id, shop_id, schema_version, source_type,
    evidence_class, opened_at, time_source, manifest_reference, manifest_sha256, legacy_row_hash,
    evidence_json, evidence_hash, verified_by, verification_reference, verified_at, created_at, status)
VALUES (990200000000000401, 1, 990200000000000301, 1, 'LEGACY_OPENED', 'LOCAL_SYNTHETIC',
    '2020-01-01 00:00:00.000', 'SOURCE_CREATED_AT', 'a-tier/opening-manifest.json',
    '53376530d1866e75585be59db0ae086e94d8a18bf10704f317726a66cb5371d6', '46dfab4d8f0b6bfa6a3aa0f6de88918462370651416b8b0af400715510ead0ad',
    '{"schemaVersion":1,"merchantId":"1","shopId":"990200000000000301","sourceType":"LEGACY_OPENED","evidenceClass":"LOCAL_SYNTHETIC","openedAt":1577808000000,"timeSource":"SOURCE_CREATED_AT","legacyRowHash":"46dfab4d8f0b6bfa6a3aa0f6de88918462370651416b8b0af400715510ead0ad","manifest":{"reference":"a-tier/opening-manifest.json","sha256":"53376530d1866e75585be59db0ae086e94d8a18bf10704f317726a66cb5371d6","entryKey":"tenant:1/shop:990200000000000301"},"sourceArtifacts":[{"reference":"a-tier/opening-evidence-source.json","sha256":"ae0004291d290d8707aa0e2014024a58100ed0ddf2d29a7cd04c2b257f2f049b","entryKey":"tenant:1/shop:990200000000000301"}],"verification":{"verifiedBy":"a-tier-seed","reference":"a-tier/opening-verification.json","verifiedAt":1577808001000}}',
    '3f06b703661ed6ec2effe30570d1662b9acb0868422b24235ecb7a414abb77c6', 'a-tier-seed', 'a-tier/opening-verification.json',
    '2020-01-01 00:00:01.000', '2020-01-01 00:00:02.000', 'VERIFIED');
-- 7) 营业日历：7 条 ALL_DAY（任意时刻可下单），calendar_hash 由生产类算
DELETE FROM shop_calendar_rule WHERE calendar_id = 990200000000000501;
DELETE FROM shop_calendar WHERE id = 990200000000000501;
INSERT INTO shop_calendar (id, merchant_id, shop_id, schema_version, zone, version, calendar_hash, created_at, updated_at)
VALUES (990200000000000501, 1, 990200000000000301, 1, 'Asia/Shanghai', 1, '382c2db07f022911f2ae0682be006b0f15c9b5527bc9f122d12891a78cf3b039',
    '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000502, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '1', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000503, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '2', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000504, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '3', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000505, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '4', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000506, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '5', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000507, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '6', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');
INSERT INTO shop_calendar_rule (id, merchant_id, shop_id, calendar_id, kind, rule_key, mode, slots_json, created_at, updated_at)
VALUES (990200000000000508, 1, 990200000000000301, 990200000000000501, 'WEEKLY', '7', 'ALL_DAY', '[]', '2020-01-01 00:00:00.000', '2020-01-01 00:00:00.000');

-- 8) 桌台：status=0 空闲；qr_token 供真机「输入桌码」使用
DELETE FROM dining_table WHERE id = 990200000000000601;
INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no, seats, qr_token, status, session_id)
VALUES (990200000000000601, 1, 990200000000000301, NULL, 'A01', 4, 'A-TIER-A01-8F3K2M', 0, NULL);
-- 9) 菜品与 SKU：每个菜品恰有 1 条启用 SKU（normalizeSkus 要求数量恰为 1）
DELETE FROM dish_category WHERE id = 990200000000000701;
INSERT INTO dish_category (id, merchant_id, shop_id, name, sort, status)
VALUES (990200000000000701, 1, 990200000000000301, '热销', 1, 1);
DELETE FROM dish WHERE id = 990200000000000801;
INSERT INTO dish (id, merchant_id, shop_id, category_id, name, type, description, price, unit, sort, status, sold_out, monthly_sales)
VALUES (990200000000000801, 1, 990200000000000301, 990200000000000701, '招牌牛肉饭', 1, 'A档验收用菜品', 1800, '份', 1, 1, 0, 0);
DELETE FROM sku WHERE id = 990200000000000901;
INSERT INTO sku (id, merchant_id, dish_id, spec_signature, sku_code, price_delta, status)
VALUES (990200000000000901, 1, 990200000000000801, '', 'A-TIER-DISH-001', 0, 1);
COMMIT;

-- 自检 SQL（部署后执行，应全部返回 1）
SELECT 'guard-bound' AS chk, COUNT(*) = 1 AS ok FROM merchant_entitlement_guard
 WHERE merchant_id = 1 AND current_subscription_id = 990200000000000201
UNION ALL SELECT 'calendar-rules', COUNT(*) = 7 FROM shop_calendar_rule WHERE calendar_id = 990200000000000501
UNION ALL SELECT 'sku-per-dish', COUNT(*) = 1 FROM sku WHERE dish_id = 990200000000000801 AND status = 1
UNION ALL SELECT 'miniapp-authorized', COUNT(*) = 1 FROM merchant_miniapp WHERE appid = 'wxf4ae013f03f2847c' AND auth_status = 1;
