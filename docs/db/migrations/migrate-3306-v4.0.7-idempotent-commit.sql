-- migrate-3306-v4.0.7-idempotent-commit.sql — 存量库 dining_saas 增量迁移：v4.0.6 → v4.0.7
-- 背景：CR25-003（2026-10-25 全量审查）——幂等切面把 result_json 写在业务事务提交之后：
--       事务已提交而结果丢失（进程中断 / 写入失败 / 结果被清空）时，占位超时被当成「未执行」
--       删除重建，同一幂等键重复建单。修复后，幂等结果与业务提交在同一事务内写入本表
--       （业务提交成功 ⇔ 凭证存在），接管重执行前先核对本表，已提交的业务永不重执行；
--       uk_idempotent_key 同时是执行栅栏（同键只有一个执行者能提交）。
-- 性质：纯新建一张表，不动任何既有表与数据；可重复执行（表存在时报错即止，先跑核对）。
-- ⚠️ 后端 v4.0.7 起启动即依赖本表：所有 @Idempotent 入口都会查它。存量库（开发库 3306、
--       E2E 栈 3407 的 dining_saas / dining_saas_t 若未重灌 DDL）必须先跑本脚本，否则幂等入口
--       全部报 Table 'idempotent_commit' doesn't exist。全新库直接灌 点餐SaaS系统-DDL-v4.sql 即含本表。
-- 前置：v4.0.6 及之前已迁移（本表与前序迁移无依赖，可独立执行）。
-- 执行（口令自行替换；先看下面的「执行前核对」）：
--   mysql -h 127.0.0.1 -P 3306 -u root -p < doc/migrations/migrate-3306-v4.0.7-idempotent-commit.sql
--
-- 执行前核对（表已存在说明迁移过，无需再跑）：
--   mysql ... -N -e "SELECT COUNT(*) FROM information_schema.tables
--                     WHERE table_schema='dining_saas' AND table_name='idempotent_commit';"
--   -- 期望 0；1 则已迁移
--
-- 执行后核对：
--   mysql ... -e "SHOW CREATE TABLE dining_saas.idempotent_commit\G" | grep -E "uk_idempotent_key|result_json"
--   -- 期望：UNIQUE KEY uk_idempotent_key (idempotent_key)，result_json JSON NOT NULL

USE `dining_saas`;

-- 与 点餐SaaS系统-DDL-v4.sql §12 建表语句逐字一致
CREATE TABLE idempotent_commit (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  idempotent_key VARCHAR(128) NOT NULL COMMENT '幂等键，与 idempotent_record.idempotent_key 同值',
  merchant_id    BIGINT       NOT NULL COMMENT '租户；平台级（跨商户）操作填 0，不允许 NULL',
  biz_type       VARCHAR(64)  NOT NULL COMMENT '同 idempotent_record.biz_type',
  result_json    JSON         NOT NULL COMMENT '已提交业务的首次结果，接管 / 栅栏命中时据此回放',
  request_hash   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '主体+参数摘要：占位不在时同键不同参照样拒绝',
  expire_at      DATETIME(3)           DEFAULT NULL COMMENT '到期可清理（与占位同周期）',
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent_key (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='幂等提交凭证（执行栅栏）';
