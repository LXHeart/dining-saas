-- migrate-3306-v4.0.4.sql — 开发库 dining_saas 增量迁移：v4.0.3 → v4.0.4
-- 背景：c5-fix4 起 DDL 增 stored_refund_segment（储值退款三段式改造的段级账本，
--       源码 StoredValueService/RefundRetryJob 已依赖此表），开发库 3306 尚未迁移。
-- 性质：纯新增（CREATE TABLE IF NOT EXISTS），不动任何既有表与数据；可重复执行。
-- 执行（口令自行替换；先看下面的「执行前核对」）：
--   mysql -h 127.0.0.1 -P 3306 -u root -p < doc/migrations/migrate-3306-v4.0.4.sql
--
-- 执行前核对（应返回 0 行；有行说明已迁移过，无需再跑）：
--   mysql ... -N -e "SELECT COUNT(*) FROM information_schema.tables
--                     WHERE table_schema='dining_saas'
--                       AND table_name='stored_refund_segment';"
-- 执行后核对（应返回 1；结构抽查）：
--   mysql ... -e "SHOW CREATE TABLE dining_saas.stored_refund_segment\G"
--
-- 漂移自查（开发库若灌过更早版本，可能还缺其它表）——全量 67 表比对：
--   mysql ... -N -e "SELECT table_name FROM information_schema.tables
--                     WHERE table_schema='dining_saas' ORDER BY 1;" > /tmp/db-tables.txt
--   grep -o "CREATE TABLE[^(]*" doc/点餐SaaS系统-DDL-v4.sql | awk '{print $3}' \
--     | tr -d '\`' | sort > /tmp/ddl-tables.txt
--   comm -23 /tmp/ddl-tables.txt /tmp/db-tables.txt   # 输出=库里缺的表；空输出=无缺口

USE `dining_saas`;

CREATE TABLE IF NOT EXISTS stored_refund_segment (
  id            BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id   BIGINT       NOT NULL COMMENT '租户',
  refund_no     VARCHAR(32)  NOT NULL COMMENT '所属储值退款单（stored_refund_order.refund_no）',
  member_id     BIGINT       NOT NULL COMMENT '会员（冗余，按会员查处理中预占用）',
  seq           TINYINT      NOT NULL COMMENT '段序（1 起，对应微信 out_refund_no 的 -N 后缀）',
  recharge_no   VARCHAR(32)  NOT NULL COMMENT '本段对应的原充值单号（FIFO 顺序）',
  amount        BIGINT       NOT NULL COMMENT '本段退款本金（分）',
  wx_refund_id  VARCHAR(64)           DEFAULT NULL COMMENT '微信退款单号（受理凭证；未受理为 NULL）',
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_refund_seg (merchant_id, refund_no, seq),
  KEY idx_merchant (merchant_id),
  KEY idx_member_recharge (merchant_id, member_id, recharge_no)
) ENGINE=InnoDB COMMENT='储值退款 FIFO 拆段（卡壳重试与失败冲正的段级账本）';
