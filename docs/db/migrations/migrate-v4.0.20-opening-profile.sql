-- IF017 B1a v420: empty additive tables; no inferred profile, source coverage or check PASS.
-- Explicit selected database only. Retain nonempty tables and receipts on app rollback.
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v420_migrate//
CREATE PROCEDURE sf_v420_migrate()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 merchant engine conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop engine conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_user' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 admin_user engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_opening_profile') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile')<>9 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='shop_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.shop_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='version' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='opening_owner_id' AND column_type='bigint' AND is_nullable='YES' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.opening_owner_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='fulfillment_mode' AND column_type='varchar(8)' AND is_nullable='YES' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.fulfillment_mode conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='updated_by' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.updated_by conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile.updated_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_opening_profile')<>2 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='shop_opening_profile' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='shop_opening_profile' AND index_name='uk_shop_opening_profile' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,shop_id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_opening_profile c LEFT JOIN shop s ON s.id=c.shop_id AND s.merchant_id=c.merchant_id LEFT JOIN merchant m ON m.id=s.merchant_id WHERE s.id IS NULL OR m.id IS NULL OR c.id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM shop_opening_profile WHERE version<1 OR version>=9223372036854775807 OR opening_owner_id<=0 OR fulfillment_mode NOT IN ('KDS','PRINT') OR updated_by<=0 OR updated_at<created_at) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 shop_opening_profile value conflict'; END IF;
 END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_source_revision') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision')<>6 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='scope_type' AND column_type='varchar(8)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.scope_type conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='scope_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.scope_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='domain' AND column_type='varchar(16)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.domain conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='revision' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.revision conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision.updated_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_source_revision')<>1 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='opening_source_revision' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_source_revision' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,scope_type,scope_id,domain' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM opening_source_revision c LEFT JOIN merchant m ON m.id=c.merchant_id LEFT JOIN shop s ON s.id=c.scope_id AND s.merchant_id=c.merchant_id WHERE m.id IS NULL OR (c.scope_type='TENANT' AND c.scope_id<>c.merchant_id) OR (c.scope_type='SHOP' AND s.id IS NULL)) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM opening_source_revision WHERE scope_type NOT IN ('TENANT','SHOP') OR domain NOT IN ('SERVICE','STAFF','PAYMENT','APP','SHOP','CALENDAR','MENU','TABLE','OWNER','FULFILLMENT','MATERIAL') OR (scope_type='TENANT' AND domain NOT IN ('SERVICE','STAFF','PAYMENT','APP')) OR (scope_type='SHOP' AND domain NOT IN ('SHOP','CALENDAR','MENU','TABLE','OWNER','FULFILLMENT','MATERIAL')) OR revision<1 OR revision>=9223372036854775807 OR scope_id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_source_revision value conflict'; END IF;
 END IF;
 IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_request') THEN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_request' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request engine/collation conflict'; END IF;
 IF (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request')<>15 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request column count conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='actor_type' AND column_type='varchar(16)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.actor_type conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='actor_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.actor_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='shop_id' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.shop_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='operation' AND column_type='varchar(32)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.operation conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='request_id' AND column_type='varchar(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.request_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='payload_hash' AND column_type='char(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.payload_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='contract_version' AND column_type='int' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.contract_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='input_json' AND column_type='json' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.input_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='resource_id' AND column_type='varchar(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.resource_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='resource_version' AND column_type='bigint' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.resource_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='result_json' AND column_type='json' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.result_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='result_hash' AND column_type='char(64)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.result_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='opening_request' AND column_name='completed_at' AND column_type='datetime(3)' AND is_nullable='NO' AND extra='' AND generation_expression='' AND column_default IS NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request.completed_at conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_request' AND (sub_part IS NOT NULL OR is_visible<>'YES' OR index_type<>'BTREE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request index prefix/type/visibility conflict'; END IF;
 IF (SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_request')<>3 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request index count conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name='opening_request' AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request unexpected constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_request' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_request' AND index_name='uk_opening_request' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,actor_type,actor_id,operation,request_id' AND MIN(non_unique)=0 AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='opening_request' AND index_name='idx_opening_request_shop' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,shop_id,completed_at,id' AND MIN(non_unique)=1 AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM opening_request c LEFT JOIN shop s ON s.id=c.shop_id AND s.merchant_id=c.merchant_id LEFT JOIN merchant m ON m.id=s.merchant_id WHERE s.id IS NULL OR m.id IS NULL OR c.id<=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request parent conflict'; END IF;
 IF EXISTS(SELECT 1 FROM opening_request WHERE actor_type<>'ADMIN' OR actor_id<=0 OR operation<>'PROFILE_SAVE' OR request_id NOT REGEXP '^[A-Za-z0-9_-]{1,64}$' OR payload_hash NOT REGEXP '^[0-9a-f]{64}$' OR result_hash NOT REGEXP '^[0-9a-f]{64}$' OR contract_version<>1 OR resource_id NOT REGEXP '^[1-9][0-9]{0,18}$' OR (CHAR_LENGTH(resource_id)=19 AND BINARY resource_id>BINARY '9223372036854775807') OR resource_version<1 OR resource_version>=9223372036854775807 OR JSON_TYPE(input_json)<>'OBJECT' OR JSON_TYPE(result_json)<>'OBJECT') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v420 opening_request value conflict'; END IF;
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='shop_opening_profile') THEN
CREATE TABLE shop_opening_profile (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `version` BIGINT NOT NULL,
  `opening_owner_id` BIGINT NULL,
  `fulfillment_mode` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
  `updated_by` BIGINT NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_opening_profile (merchant_id,shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_source_revision') THEN
CREATE TABLE opening_source_revision (
  `merchant_id` BIGINT NOT NULL,
  `scope_type` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `scope_id` BIGINT NOT NULL,
  `domain` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `revision` BIGINT NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (merchant_id,scope_type,scope_id,domain)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='opening_request') THEN
CREATE TABLE opening_request (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `actor_type` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `operation` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `payload_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `contract_version` INT NOT NULL,
  `input_json` JSON NOT NULL,
  `resource_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `resource_version` BIGINT NOT NULL,
  `result_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `completed_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_opening_request (merchant_id,actor_type,actor_id,operation,request_id),
  KEY idx_opening_request_shop (merchant_id,shop_id,completed_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
 END IF;
END//
CALL sf_v420_migrate()//
DROP PROCEDURE sf_v420_migrate//
DELIMITER ;
