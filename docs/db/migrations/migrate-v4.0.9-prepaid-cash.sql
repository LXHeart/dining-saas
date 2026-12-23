-- DEV-prepaid-20261105-01 / api-contract v1.2 / data-model v1.2
-- 本周期仅允许 QA 隔离实例；禁止 3306。调用方必须显式选择 schema 并声明同名变量：
-- mysql --no-defaults --socket=<cycle socket> --database=dining_saas_migration ...
-- SET @prepaid_target_schema='dining_saas_migration'; SOURCE <this-file>;
-- 不含 USE、不改历史渠道、不删数据。中断后保留已完成 DDL，修复原因后原脚本重跑。

DELIMITER $$
DROP PROCEDURE IF EXISTS migrate_prepaid_cash_v409$$
CREATE PROCEDURE migrate_prepaid_cash_v409()
BEGIN
    IF DATABASE() IS NULL OR @prepaid_target_schema IS NULL
       OR BINARY DATABASE() <> BINARY @prepaid_target_schema OR @@port = 3306
       OR DATABASE() IN ('mysql','sys','information_schema','performance_schema') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Explicit matching test schema required; port 3306 forbidden';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name IN ('order','refund_order') AND column_name='cash_amount'
          AND (data_type<>'bigint' OR is_nullable<>'NO' OR column_default IS NULL OR column_default<>'0')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Existing cash_amount definition incompatible; inspect before retry';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='order' AND column_name='cash_amount') THEN
        ALTER TABLE `order` ADD COLUMN cash_amount BIGINT NOT NULL DEFAULT 0 COMMENT '现金实收（分）' AFTER wxpay_amount;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='cash_amount') THEN
        ALTER TABLE refund_order ADD COLUMN cash_amount BIGINT NOT NULL DEFAULT 0 COMMENT '其中人工确认退现金（分）' AFTER wxpay_amount;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
        WHERE constraint_schema=DATABASE() AND table_name='order' AND constraint_name='ck_order_cash_nonnegative') THEN
        ALTER TABLE `order` ADD CONSTRAINT ck_order_cash_nonnegative CHECK (cash_amount >= 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
        WHERE constraint_schema=DATABASE() AND table_name='refund_order' AND constraint_name='ck_refund_cash_nonnegative') THEN
        ALTER TABLE refund_order ADD CONSTRAINT ck_refund_cash_nonnegative CHECK (cash_amount >= 0);
    END IF;
    ALTER TABLE order_payment MODIFY COLUMN pay_channel TINYINT NOT NULL
        COMMENT '1微信支付 2储值本金 3储值赠送金 4积分 5现金';
END$$
CALL migrate_prepaid_cash_v409()$$
DROP PROCEDURE migrate_prepaid_cash_v409$$
DELIMITER ;

SELECT DATABASE() AS target_schema, @@port AS target_port,
       table_name,column_name,column_type,is_nullable,column_default
  FROM information_schema.columns WHERE table_schema=DATABASE()
   AND table_name IN ('order','refund_order') AND column_name='cash_amount';
