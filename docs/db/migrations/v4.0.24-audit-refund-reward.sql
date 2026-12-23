-- DEV-AUDIT-20261129-01 / IF-AUDIT-002,003,005. Apply only to the explicitly authorized target schema.
-- Preflight: inspect DATABASE(), @@hostname, @@port and SHOW CREATE TABLE of all three tables.
-- Back up schema and affected financial tables with a consistent snapshot before application.
-- Stop old application writers/jobs during migration; old code must NOT resume after new financial facts exist.
-- MySQL 8 DDL implicitly commits: each ALTER is a forward-only checkpoint, not a transactional batch.
-- Rerun: inspect INFORMATION_SCHEMA.COLUMNS; execute only missing ALTER statements/columns, never blindly replay.
ALTER TABLE `order` ADD COLUMN reward_snapshot_json JSON NULL;
ALTER TABLE refund_order
  ADD COLUMN channel_status VARCHAR(24) NULL,
  ADD COLUMN channel_result_json JSON NULL,
  ADD COLUMN channel_confirmed_at DATETIME(3) NULL,
  ADD COLUMN point_earn_due BIGINT NULL,
  ADD COLUMN point_recovery_state VARCHAR(24) NULL,
  ADD COLUMN point_recovery_json JSON NULL;
ALTER TABLE stored_refund_segment
  ADD COLUMN status TINYINT NULL,
  ADD COLUMN channel_status VARCHAR(24) NULL,
  ADD COLUMN channel_result_json JSON NULL,
  ADD COLUMN channel_confirmed_at DATETIME(3) NULL;

-- No UPDATE/backfill: old financial success and old point policies are not new trusted evidence.
-- Verification (read-only): expected 11 columns, all nullable; all historical values remain NULL.
SELECT TABLE_NAME,COLUMN_NAME,DATA_TYPE,IS_NULLABLE
FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
AND ((TABLE_NAME='order' AND COLUMN_NAME='reward_snapshot_json')
OR (TABLE_NAME='refund_order' AND COLUMN_NAME IN ('channel_status','channel_result_json','channel_confirmed_at','point_earn_due','point_recovery_state','point_recovery_json'))
OR (TABLE_NAME='stored_refund_segment' AND COLUMN_NAME IN ('status','channel_status','channel_result_json','channel_confirmed_at')))
ORDER BY TABLE_NAME,ORDINAL_POSITION;
-- Run isolated new-code regressions: APPLY keeps local balances unchanged; QUERY/NOTIFY SUCCESS commits
-- receipt+flows+channel+items atomically; injected local failure rolls back; duplicate/late CLOSED never reverses.
-- Test segmented SUCCESS/CLOSED/ABNORMAL with independent per-segment recharge ledger and balance reads.
-- Reconcile: new due-back is shortfall; WAIVED_LEGACY has due NULL and decision evidence, no clawback.
-- Release only after health check and new-code reads/writes pass. Shared old/new writer window is unsupported.
-- Failure recovery: keep writers stopped, retain backup and DDL checkpoints, repair forward; never drop the
-- added columns after new evidence exists. Restore backup only with authorized reconciliation of all channel
-- actions since backup. Query original out_refund_no before any retry; never generate replacement identifiers.
