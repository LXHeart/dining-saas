-- IF016 v419 additive only: no inferred calendar, schedule or financial business date.
-- Requires explicit database selection; never redirects to the running primary.
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v419_migrate//
CREATE PROCEDURE sf_v419_migrate()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop engine conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='order' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 order engine conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 merchant engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='order' AND column_name='trading_snapshot_json') AND NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='order' AND column_name='trading_snapshot_json' AND column_type='json' AND is_nullable='YES' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 order.trading_snapshot_json conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar')<>9 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='shop_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.shop_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='schema_version' AND column_type='smallint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.schema_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='zone' AND column_type='varchar(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.zone conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='version' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='calendar_hash' AND column_type='char(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.calendar_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar.updated_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar')<>2 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='shop_calendar' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar' AND index_name='uk_shop_calendar' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,shop_id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar c LEFT JOIN shop s ON s.id=c.shop_id AND s.merchant_id=c.merchant_id LEFT JOIN merchant m ON m.id=s.merchant_id WHERE s.id IS NULL OR m.id IS NULL OR c.id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar WHERE schema_version<>1 OR zone<>'Asia/Shanghai' OR version<1 OR calendar_hash NOT REGEXP '^[0-9a-f]{64}$' OR updated_at<created_at) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar value conflict'; END IF;
 END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule')<>10 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='shop_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.shop_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='calendar_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.calendar_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='kind' AND column_type='varchar(8)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.kind conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='rule_key' AND column_type='varchar(10)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.rule_key conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='mode' AND column_type='varchar(8)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.mode conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='slots_json' AND column_type='json' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.slots_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule.updated_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule')<>3 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='shop_calendar_rule' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND index_name='uk_shop_calendar_rule' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,shop_id,kind,rule_key' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_rule' AND index_name='idx_shop_calendar_parent' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,calendar_id' AND MIN(non_unique)=1 AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar_rule c LEFT JOIN shop s ON s.id=c.shop_id AND s.merchant_id=c.merchant_id LEFT JOIN merchant m ON m.id=s.merchant_id WHERE s.id IS NULL OR m.id IS NULL OR c.id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar_rule WHERE kind NOT IN ('WEEKLY','DATE') OR mode NOT IN ('CLOSED','ALL_DAY','SLOTS') OR JSON_TYPE(slots_json)<>'ARRAY' OR (mode='SLOTS' AND JSON_LENGTH(slots_json) NOT BETWEEN 1 AND 8) OR (mode<>'SLOTS' AND JSON_LENGTH(slots_json)<>0) OR (kind='WEEKLY' AND rule_key NOT REGEXP '^[1-7]$') OR (kind='DATE' AND rule_key NOT REGEXP '^[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}$') OR updated_at<created_at) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule value conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar') THEN
 IF EXISTS(SELECT 1 FROM shop_calendar_rule r LEFT JOIN shop_calendar c ON c.id=r.calendar_id AND c.merchant_id=r.merchant_id AND c.shop_id=r.shop_id WHERE c.id IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule calendar parent conflict'; END IF;
 ELSE
 IF EXISTS(SELECT 1 FROM shop_calendar_rule) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_rule missing calendar parent'; END IF;
 END IF;
 END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar_request') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request')<>13 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='actor_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.actor_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='shop_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.shop_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='request_id' AND column_type='varchar(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.request_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='payload_hash' AND column_type='char(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.payload_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='contract_version' AND column_type='smallint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.contract_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='expected_resource_version' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.expected_resource_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='expected_calendar_version' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.expected_calendar_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='input_json' AND column_type='json' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.input_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='result_json' AND column_type='json' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.result_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='result_hash' AND column_type='char(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.result_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND column_name='completed_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request.completed_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_request')<>3 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='shop_calendar_request' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND index_name='uk_shop_calendar_request' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,actor_id,request_id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_calendar_request' AND index_name='idx_shop_calendar_request_shop' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,shop_id,completed_at,id' AND MIN(non_unique)=1 AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar_request c LEFT JOIN shop s ON s.id=c.shop_id AND s.merchant_id=c.merchant_id LEFT JOIN merchant m ON m.id=s.merchant_id WHERE s.id IS NULL OR m.id IS NULL OR c.id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_calendar_request WHERE actor_id<=0 OR contract_version<>1 OR expected_resource_version<0 OR expected_calendar_version<0 OR request_id NOT REGEXP '^[A-Za-z0-9_-]{1,64}$' OR payload_hash NOT REGEXP '^[0-9a-f]{64}$' OR result_hash NOT REGEXP '^[0-9a-f]{64}$' OR JSON_TYPE(input_json)<>'OBJECT' OR JSON_TYPE(result_json)<>'OBJECT') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v419 shop_calendar_request value conflict'; END IF;
 END IF;
 CREATE TABLE IF NOT EXISTS shop_calendar (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `schema_version` SMALLINT NOT NULL DEFAULT 1,
  `zone` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `version` BIGINT NOT NULL,
  `calendar_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar (merchant_id,shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

 CREATE TABLE IF NOT EXISTS shop_calendar_rule (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `calendar_id` BIGINT NOT NULL,
  `kind` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `rule_key` VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `mode` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `slots_json` JSON NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar_rule (merchant_id,shop_id,kind,rule_key),
  KEY idx_shop_calendar_parent (merchant_id,calendar_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

 CREATE TABLE IF NOT EXISTS shop_calendar_request (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `request_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `payload_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `contract_version` SMALLINT NOT NULL DEFAULT 1,
  `expected_resource_version` BIGINT NOT NULL,
  `expected_calendar_version` BIGINT NOT NULL,
  `input_json` JSON NOT NULL,
  `result_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `completed_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar_request (merchant_id,actor_id,request_id),
  KEY idx_shop_calendar_request_shop (merchant_id,shop_id,completed_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='order' AND column_name='trading_snapshot_json') THEN ALTER TABLE `order` ADD COLUMN trading_snapshot_json JSON NULL; END IF;
END//
CALL sf_v419_migrate()//
DROP PROCEDURE sf_v419_migrate//
DELIMITER ;
