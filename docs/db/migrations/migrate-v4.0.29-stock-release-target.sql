-- CR02 v4.0.29. Run on the explicitly selected, backed-up schema after stopping ALL old writers/jobs.
-- Requires v4.0.8 occupation and v4.0.7 receipts, and current application schemas through v4.0.28.
-- NULL is an intermediate migration marker only: it permits safe forward continuation after ADD COLUMN.
-- Rerunning never overwrites a non-NULL target (including pending releases from the new application).
-- No USE/CREATE DATABASE. MySQL DDL implicitly commits; keep writers stopped until all checks pass.
DELIMITER $$
DROP PROCEDURE IF EXISTS cr02_migrate_stock_release_target$$
CREATE PROCEDURE cr02_migrate_stock_release_target()
BEGIN
    DECLARE present_col INT DEFAULT 0;
    IF EXISTS (SELECT 1 FROM order_sku_occupation WHERE qty < 0 OR refunded_qty < 0 OR refunded_qty > qty) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='CR02: inconsistent original occupation; stop and reconcile evidence';
    END IF;
    SELECT COUNT(*) INTO present_col FROM information_schema.columns
      WHERE table_schema=DATABASE() AND table_name='order_sku_occupation' AND column_name='release_target_qty';
    IF present_col=0 THEN
        ALTER TABLE order_sku_occupation ADD COLUMN release_target_qty INT NULL DEFAULT NULL
            COMMENT '业务要求释放累计量；与refunded_qty差额为待同步量';
    ELSEIF EXISTS (SELECT 1 FROM information_schema.columns
      WHERE table_schema=DATABASE() AND table_name='order_sku_occupation' AND column_name='release_target_qty'
        AND data_type <> 'int') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='CR02: existing target column has unexpected type';
    END IF;
    UPDATE order_sku_occupation SET release_target_qty=refunded_qty WHERE release_target_qty IS NULL;
    IF EXISTS (SELECT 1 FROM order_sku_occupation WHERE release_target_qty < 0 OR release_target_qty > qty) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='CR02: invalid release target; do not enable writers';
    END IF;
    ALTER TABLE order_sku_occupation MODIFY COLUMN release_target_qty INT NOT NULL DEFAULT 0
        COMMENT '业务要求释放累计量；与refunded_qty差额为待同步量',
        MODIFY COLUMN refunded_qty INT NOT NULL DEFAULT 0 COMMENT '实际库存已回补累计量，含取消';
    IF NOT EXISTS (SELECT 1 FROM information_schema.table_constraints
      WHERE constraint_schema=DATABASE() AND table_name='order_sku_occupation' AND constraint_name='ck_occupation_release') THEN
        ALTER TABLE order_sku_occupation ADD CONSTRAINT ck_occupation_release CHECK
          (qty >= 0 AND refunded_qty >= 0 AND refunded_qty <= qty AND release_target_qty >= 0 AND release_target_qty <= qty);
    END IF;
END$$
CALL cr02_migrate_stock_release_target()$$
DROP PROCEDURE cr02_migrate_stock_release_target$$
DELIMITER ;

-- New connection: retain output alongside original table/rows/hash. Empty invalid_rows is required.
SELECT DATABASE() AS target_schema;
SHOW CREATE TABLE order_sku_occupation;
SELECT id,merchant_id,order_id,sku_id,stock_date,qty,refunded_qty,release_target_qty
 FROM order_sku_occupation
 WHERE qty < 0 OR refunded_qty < 0 OR refunded_qty > qty OR release_target_qty < 0 OR release_target_qty > qty;
SELECT merchant_id,COUNT(*) AS occupations,SUM(qty) AS occupied,SUM(refunded_qty) AS restored,
       SUM(release_target_qty) AS requested,SUM(release_target_qty-refunded_qty) AS pending
 FROM order_sku_occupation GROUP BY merchant_id;
