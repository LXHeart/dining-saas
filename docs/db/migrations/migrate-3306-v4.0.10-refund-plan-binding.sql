-- DEV-prepaid-20261105-01 / api-contract, data-model v1.3 / requires v4.0.9
-- QA isolated 3417 only. Stop ALL old refund consumers first. No USE and no destructive rollback.
-- SET @prepaid_target_schema=DATABASE(); SOURCE this-file;
DELIMITER $$
DROP PROCEDURE IF EXISTS migrate_refund_plan_v410$$
CREATE PROCEDURE migrate_refund_plan_v410()
BEGIN
    IF DATABASE() IS NULL OR @prepaid_target_schema IS NULL OR BINARY DATABASE()<>BINARY @prepaid_target_schema OR @@port<>3417
       OR DATABASE() IN ('mysql','sys','information_schema','performance_schema') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Explicit matching QA schema on port 3417 required';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='cash_amount') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.9 cash migration required';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='operation_namespace') THEN
        ALTER TABLE refund_order ADD COLUMN operation_namespace VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='idempotency_key_hash') THEN
        ALTER TABLE refund_order ADD COLUMN idempotency_key_hash CHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='actor_type') THEN
        ALTER TABLE refund_order ADD COLUMN actor_type VARCHAR(32) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='actor_id') THEN
        ALTER TABLE refund_order ADD COLUMN actor_id BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='request_hash') THEN
        ALTER TABLE refund_order ADD COLUMN request_hash CHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='request_snapshot') THEN
        ALTER TABLE refund_order ADD COLUMN request_snapshot JSON NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='plan_version') THEN
        ALTER TABLE refund_order ADD COLUMN plan_version INT NOT NULL DEFAULT 1;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='execution_phase') THEN
        ALTER TABLE refund_order ADD COLUMN execution_phase VARCHAR(32) NOT NULL DEFAULT 'LEGACY';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='started_at') THEN
        ALTER TABLE refund_order ADD COLUMN started_at DATETIME(3) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_cash_amount') THEN
        ALTER TABLE refund_order ADD COLUMN confirmed_cash_amount BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_by') THEN
        ALTER TABLE refund_order ADD COLUMN confirmed_by BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_at') THEN
        ALTER TABLE refund_order ADD COLUMN confirmed_at DATETIME(3) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='completion_result') THEN
        ALTER TABLE refund_order ADD COLUMN completion_result JSON NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='source_kitchen_item_id') THEN
        ALTER TABLE refund_order ADD COLUMN source_kitchen_item_id BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='biz_order_no') THEN
        ALTER TABLE wxpay_notify_log ADD COLUMN biz_order_no VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='payment_no') THEN
        ALTER TABLE wxpay_notify_log ADD COLUMN payment_no VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='wx_transaction_id') THEN
        ALTER TABLE wxpay_notify_log ADD COLUMN wx_transaction_id VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='verified_amount') THEN
        ALTER TABLE wxpay_notify_log ADD COLUMN verified_amount BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='exception_code') THEN
        ALTER TABLE wxpay_notify_log ADD COLUMN exception_code VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='uk_refund_binding') THEN
        ALTER TABLE refund_order ADD UNIQUE INDEX uk_refund_binding (merchant_id,operation_namespace,idempotency_key_hash);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_actor_phase') THEN
        ALTER TABLE refund_order ADD  INDEX idx_refund_actor_phase (merchant_id,actor_type,actor_id,status,execution_phase,created_at,id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_order_phase') THEN
        ALTER TABLE refund_order ADD  INDEX idx_refund_order_phase (merchant_id,order_no,status,execution_phase);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND index_name='idx_notify_biz_exception') THEN
        ALTER TABLE wxpay_notify_log ADD  INDEX idx_notify_biz_exception (merchant_id,biz_order_no,exception_code,received_at,id);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='operation_namespace' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.operation_namespace';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='idempotency_key_hash' AND (data_type<>'char' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.idempotency_key_hash';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='actor_type' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>32 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.actor_type';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='actor_id' AND (data_type<>'bigint' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.actor_id';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='request_hash' AND (data_type<>'char' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.request_hash';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='request_snapshot' AND (data_type<>'json' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.request_snapshot';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='plan_version' AND (data_type<>'int' OR is_nullable<>'NO' OR column_default IS NULL OR column_default<>'1')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.plan_version';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='execution_phase' AND (data_type<>'varchar' OR is_nullable<>'NO' OR character_maximum_length<>32 OR column_default IS NULL OR column_default<>'LEGACY')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.execution_phase';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='started_at' AND (data_type<>'datetime' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.started_at';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_cash_amount' AND (data_type<>'bigint' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.confirmed_cash_amount';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_by' AND (data_type<>'bigint' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.confirmed_by';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='confirmed_at' AND (data_type<>'datetime' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.confirmed_at';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='completion_result' AND (data_type<>'json' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.completion_result';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='refund_order' AND column_name='source_kitchen_item_id' AND (data_type<>'bigint' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: refund_order.source_kitchen_item_id';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='biz_order_no' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: wxpay_notify_log.biz_order_no';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='payment_no' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: wxpay_notify_log.payment_no';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='wx_transaction_id' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: wxpay_notify_log.wx_transaction_id';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='verified_amount' AND (data_type<>'bigint' OR is_nullable<>'YES' OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: wxpay_notify_log.verified_amount';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND column_name='exception_code' AND (data_type<>'varchar' OR is_nullable<>'YES' OR character_maximum_length<>64 OR column_default IS NOT NULL)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible definition: wxpay_notify_log.exception_code';
    END IF;
    IF (SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='uk_refund_binding') <> 'merchant_id,operation_namespace,idempotency_key_hash'
       OR EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='uk_refund_binding' AND non_unique<>0) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible index: uk_refund_binding';
    END IF;
    IF (SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_actor_phase') <> 'merchant_id,actor_type,actor_id,status,execution_phase,created_at,id'
       OR EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_actor_phase' AND non_unique<>1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible index: idx_refund_actor_phase';
    END IF;
    IF (SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_order_phase') <> 'merchant_id,order_no,status,execution_phase'
       OR EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='refund_order' AND index_name='idx_refund_order_phase' AND non_unique<>1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible index: idx_refund_order_phase';
    END IF;
    IF (SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND index_name='idx_notify_biz_exception') <> 'merchant_id,biz_order_no,exception_code,received_at,id'
       OR EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='wxpay_notify_log' AND index_name='idx_notify_biz_exception' AND non_unique<>1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Incompatible index: idx_notify_biz_exception';
    END IF;
    UPDATE refund_order SET execution_phase='LEGACY_REVIEW'
     WHERE status=0 AND cash_amount>0 AND execution_phase='LEGACY' AND operation_namespace IS NULL;
END$$
CALL migrate_refund_plan_v410()$$
DROP PROCEDURE migrate_refund_plan_v410$$
DELIMITER ;
