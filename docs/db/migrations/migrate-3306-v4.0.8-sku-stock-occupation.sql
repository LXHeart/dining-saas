-- migrate-3306-v4.0.8-sku-stock-occupation.sql — 存量库 dining_saas 增量迁移：v4.0.7 → v4.0.8
-- 背景：BUG-c7-04（2026-10-25 全量审查，复核驳回修复）——下单占用 sku_stock 后，取消/退款
--       回补原先按 order_item 现值执行；T08 改单（updateItems）整删整插明细（可改数量、
--       可换 SKU）而不动库存，按现值回补会与实际占用量脱钩：改大数量后取消 → 当日超卖；
--       换 SKU 后取消 → 原 SKU 占用永久泄漏、新 SKU 凭空回补。修复后建单占用时同步落
--       本表快照，取消/退款一律按快照回补，与 order_item 现值解耦；退款按 refunded_qty
--       条件累计防重复补，跨日退款按快照的 stock_date 补对天。
-- 性质：纯新建一张表，不动任何既有表与数据；可重复执行（表存在时报错即止，先跑核对）。
-- ⚠️ 后端 v4.0.8 起下单/取消/退款完成都会读写本表。存量库（开发库 3306、E2E 栈 3407 的
--       dining_saas / dining_saas_t 若未重灌 DDL）必须先跑本脚本，否则上述入口报
--       Table 'order_sku_occupation' doesn't exist。全新库直接灌 点餐SaaS系统-DDL-v4.sql 即含本表。
-- 前置：v4.0.7 及之前已迁移（本表与前序迁移无依赖，可独立执行）。
-- 执行（口令自行替换；先看下面的「执行前核对」）：
--   mysql -h 127.0.0.1 -P 3306 -u root -p < doc/migrations/migrate-3306-v4.0.8-sku-stock-occupation.sql
--
-- 执行前核对（表已存在说明迁移过，无需再跑）：
--   mysql ... -N -e "SELECT COUNT(*) FROM information_schema.tables
--                     WHERE table_schema='dining_saas' AND table_name='order_sku_occupation';"
--   -- 期望 0；1 则已迁移
--
-- 执行后核对：
--   mysql ... -e "SHOW CREATE TABLE dining_saas.order_sku_occupation\G" | grep -E "uk_merchant_order_sku|refunded_qty"
--   -- 期望：UNIQUE KEY uk_merchant_order_sku (merchant_id, order_id, sku_id)，refunded_qty INT NOT NULL DEFAULT 0

USE `dining_saas`;

-- 与 点餐SaaS系统-DDL-v4.sql §5 建表语句逐字一致
CREATE TABLE order_sku_occupation (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  order_id     BIGINT      NOT NULL COMMENT '订单',
  sku_id       BIGINT      NOT NULL,
  stock_date   DATE        NOT NULL COMMENT '占用发生的库存归属日（下单日）',
  qty          INT         NOT NULL COMMENT '建单占用的份数',
  refunded_qty INT         NOT NULL DEFAULT 0 COMMENT '退款已累计回补的份数（≤ qty；取消回补不经过此列而是整行删除）',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_order_sku (merchant_id, order_id, sku_id),
  KEY idx_sku_date (sku_id, stock_date)
) ENGINE=InnoDB COMMENT='订单 SKU 日限量占用快照（取消/退款回补依据，BUG-c7-04）';
