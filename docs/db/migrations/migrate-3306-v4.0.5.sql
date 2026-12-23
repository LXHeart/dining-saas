-- migrate-3306-v4.0.5.sql — 开发库 dining_saas 增量迁移：v4.0.4 → v4.0.5
-- 背景：KDS 显式取消票（W-OBS-03 收尾，PRD docs/requirements/kds-cancel-ticket/prd.md §3.6）。
--       kitchen_order 需区分「退款自动撤票」与「人工取消票」，人工取消必落原因/操作人/时间；
--       权限字典新增 kitchen:cancel（系统级只读，仅 DDL 可变更）。
-- 性质：kitchen_order 纯加 5 列（不动既有列与数据，历史已取消票 cancel_source=0）+ 字典插 1 行；
--       id=12 用显式主键，与字典既有 1–11 连续；可重复执行（列存在时报错即止，先跑核对）。
-- 前置：v4.0.4（stored_refund_segment）已迁移；未迁移先跑 migrate-3306-v4.0.4.sql。
-- 执行（口令自行替换；先看下面的「执行前核对」）：
--   mysql -h 127.0.0.1 -P 3306 -u root -p < doc/migrations/migrate-3306-v4.0.5.sql
--
-- 执行前核对（列已存在说明迁移过，无需再跑）：
--   mysql ... -N -e "SELECT COUNT(*) FROM information_schema.columns
--                     WHERE table_schema='dining_saas' AND table_name='kitchen_order'
--                       AND column_name IN ('cancel_source','cancel_reason','cancel_remark',
--                                           'cancelled_by','cancelled_at');"
--   -- 期望 0；5 则已迁移
--
-- 执行后核对：
--   mysql ... -N -e "SELECT perm_code FROM dining_saas.admin_permission WHERE id=12;"
--   -- 期望 kitchen:cancel
--   mysql ... -e "SHOW CREATE TABLE dining_saas.kitchen_order\G" | grep cancel
--   -- 期望 5 列齐全，cancel_source 默认 0

USE `dining_saas`;

-- 1. kitchen_order 补 5 列（PRD §3.6 DDL 变更单原文）
ALTER TABLE kitchen_order
  ADD COLUMN cancel_source TINYINT NOT NULL DEFAULT 0
    COMMENT '取消来源 0历史无标记 1退款自动 2人工' AFTER status,
  ADD COLUMN cancel_reason TINYINT NULL
    COMMENT '人工取消原因 1重复推票 2测试联调单 3其他' AFTER cancel_source,
  ADD COLUMN cancel_remark VARCHAR(200) NULL AFTER cancel_reason,
  ADD COLUMN cancelled_by BIGINT NULL COMMENT 'admin_user.id，人工取消必填' AFTER cancel_remark,
  ADD COLUMN cancelled_at DATETIME(3) NULL AFTER cancelled_by;

-- 2. 权限字典 +1 行（字典仅 DDL 可变更）
INSERT INTO admin_permission (id, perm_code, name, module, is_danger, sort)
VALUES (12, 'kitchen:cancel', '取消厨房票', 'kitchen', 0, 12);

-- 3. 可选数据修复（不强制，PRD §3.4「历史已取消票」）：按 refund_order 关联把
--    「全额退款后撤的票」回填 source=1。历史无退款关联的保持 0（无法区分是合理的）。
--    UPDATE kitchen_order ko
--      JOIN `order` o ON o.id = ko.order_id
--      JOIN refund_order r ON r.order_no = o.order_no AND r.status = 1
--     SET ko.cancel_source = 1
--     WHERE ko.status = 3 AND ko.cancel_source = 0;
