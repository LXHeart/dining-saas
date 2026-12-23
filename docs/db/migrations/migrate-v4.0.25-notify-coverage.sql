-- DEV-AUDIT-20261201-01 / IF-A12-06 v1.0.0. Never target a schema by this filename alone.
-- Stop old/new DailyCheckJob writers. Verify DATABASE(), @@port, @@server_uuid, @@datadir, CURRENT_USER().
-- Back up daily_check_log / wxpay_notify_log and schema; retain pre-migration row identities and values.
-- DDL commits per statement: on partial failure inspect columns/table and execute only missing steps.
ALTER TABLE daily_check_log
  ADD COLUMN checked_at DATETIME(3) NULL,
  ADD COLUMN window_from DATETIME(3) NULL,
  ADD COLUMN window_to DATETIME(3) NULL;

CREATE TABLE daily_check_notify_cursor (
  merchant_id BIGINT NOT NULL,
  first_date DATE NOT NULL,
  next_date DATE NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  last_attempt_at DATETIME(3) NULL,
  last_success_at DATETIME(3) NULL,
  last_error VARCHAR(500) NULL COMMENT '固定脱敏错误码，不含通知原文',
  unresolved_after_time DATETIME(3) NULL,
  unresolved_after_id BIGINT NULL,
  unresolved_pass_to DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (merchant_id),
  KEY idx_attempt_merchant (last_attempt_at, merchant_id),
  CONSTRAINT ck_notify_cursor_version CHECK (version >= 0),
  CONSTRAINT ck_notify_cursor_dates CHECK (next_date >= first_date)
) ENGINE=InnoDB COMMENT='逐商户通知覆盖与未决扫描游标';

-- No history UPDATE/backfill; old rows have NULL observation metadata. Do not infer cursor from MAX(date).
-- Verify 3 nullable columns, PK merchant_id, fair enumeration index and nonnegative version/date checks.
SELECT TABLE_NAME,COLUMN_NAME,DATA_TYPE,IS_NULLABLE
FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
AND ((TABLE_NAME='daily_check_log' AND COLUMN_NAME IN ('checked_at','window_from','window_to'))
OR TABLE_NAME='daily_check_notify_cursor') ORDER BY TABLE_NAME,ORDINAL_POSITION;
-- Enable only the new job once schema verification succeeds. Rollback code with all jobs stopped;
-- retain the new table/columns and next_date. Forward recovery resumes durable next_date, never deletes it.
