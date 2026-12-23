-- v4.0.14 IF014: independent action, versioned candidate, durable request receipt.
USE dining_saas;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v414_column//
CREATE PROCEDURE sf_v414_column(IN col_name VARCHAR(64), IN definition TEXT, IN expected_type VARCHAR(64), IN expected_null VARCHAR(3), IN expected_default VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config' AND column_name=col_name) THEN
  SET @sf414ddl=CONCAT('ALTER TABLE merchant_pay_config ADD COLUMN ',col_name,' ',definition);
  PREPARE sf414stmt FROM @sf414ddl; EXECUTE sf414stmt; DEALLOCATE PREPARE sf414stmt;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config' AND column_name=col_name AND column_type=expected_type AND is_nullable=expected_null AND COALESCE(column_default,'<null>')=expected_default) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 configuration column conflict';
 END IF;
END//
CALL sf_v414_column('version','BIGINT NOT NULL DEFAULT 0','bigint','NO','0')//
CALL sf_v414_column('active_version','BIGINT NOT NULL DEFAULT 0','bigint','NO','0')//
CALL sf_v414_column('latest_request_id','BIGINT NULL','bigint','YES','<null>')//
CALL sf_v414_column('validation_source',"VARCHAR(32) NOT NULL DEFAULT 'LEGACY_UNVERIFIED'",'varchar(32)','NO','LEGACY_UNVERIFIED')//
DROP PROCEDURE sf_v414_column//
DROP PROCEDURE IF EXISTS sf_v414_permission//
CREATE PROCEDURE sf_v414_permission()
BEGIN
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=14 AND perm_code<>'pay:config') OR (perm_code='pay:config' AND (id<>14 OR module<>'pay' OR is_danger<>1))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 payment permission conflict';
 END IF;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 14,'pay:config','支付配置','pay',1,14 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='pay:config');
END//
CALL sf_v414_permission()//
DROP PROCEDURE sf_v414_permission//
DELIMITER ;
CREATE TABLE IF NOT EXISTS merchant_pay_config_request (
 id BIGINT NOT NULL,
 merchant_id BIGINT NOT NULL,
 config_id BIGINT NOT NULL,
 channel VARCHAR(16) NOT NULL,
 actor_id BIGINT NOT NULL,
 operation VARCHAR(16) NOT NULL,
 request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 expected_version BIGINT NOT NULL,
 target_version BIGINT NOT NULL,
 payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 candidate_appid VARCHAR(64) NULL,
 candidate_mch_id VARCHAR(32) NULL,
 candidate_cert_serial_no VARCHAR(64) NULL,
 candidate_api_v3_key_enc VARBINARY(255) NULL,
 candidate_private_key_enc VARBINARY(4096) NULL,
 state VARCHAR(16) NOT NULL,
 validation_source VARCHAR(32) NOT NULL,
 attempt INT NOT NULL DEFAULT 1,
 owner_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 started_at DATETIME(3) NULL,
 lease_until DATETIME(3) NULL,
 completed_at DATETIME(3) NULL,
 reason_code VARCHAR(64) NULL,
 reason_text VARCHAR(255) NULL,
 result_json JSON NULL,
 previous_active_version BIGINT NULL,
 previous_appid VARCHAR(64) NULL,
 previous_mch_id VARCHAR(32) NULL,
 previous_api_v3_key_enc VARBINARY(255) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 PRIMARY KEY(id),
 UNIQUE KEY uk_pay_config_request(merchant_id,actor_id,operation,request_id),
 UNIQUE KEY uk_pay_config_version(merchant_id,config_id,target_version),
 KEY idx_pay_config_state(merchant_id,config_id,state),
 KEY idx_pay_config_lease(state,lease_until),
 KEY idx_pay_config_previous(merchant_id,config_id,previous_active_version)
) ENGINE=InnoDB;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v414_check//
CREATE PROCEDURE sf_v414_check()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND sub_part IS NOT NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request prefix index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='config_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request config_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='actor_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request actor_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='expected_version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request expected_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='target_version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request target_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='attempt' AND column_type='int' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request attempt conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='channel' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request channel conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='operation' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request operation conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='request_id' AND column_type='varchar(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request request_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='state' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request state conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='validation_source' AND column_type='varchar(32)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request validation_source conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='payload_hash' AND column_type='char(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request payload_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_appid' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_appid conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_mch_id' AND column_type='varchar(32)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_mch_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_cert_serial_no' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_cert_serial_no conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_api_v3_key_enc' AND column_type='varbinary(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_api_v3_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_private_key_enc' AND column_type='varbinary(4096)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_private_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='owner_token' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request owner_token conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='started_at' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request started_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='lease_until' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request lease_until conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='completed_at' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request completed_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='reason_code' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request reason_code conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='reason_text' AND column_type='varchar(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request reason_text conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='result_json' AND column_type='json' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request result_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_active_version' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_active_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_appid' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_appid conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_mch_id' AND column_type='varchar(32)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_mch_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_api_v3_key_enc' AND column_type='varbinary(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_api_v3_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='uk_pay_config_request' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,actor_id,operation,request_id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='uk_pay_config_version' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,target_version' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_state' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,state' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_lease' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='state,lease_until' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_previous' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,previous_active_version' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name IN ('request_id','payload_hash','owner_token') AND collation_name<>'ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request collation conflict'; END IF;
 UPDATE merchant_pay_config SET version=1,active_version=IF(status=1,1,0) WHERE version=0 AND latest_request_id IS NULL;
 IF EXISTS(SELECT 1 FROM merchant_pay_config WHERE active_version>version OR (status=1 AND active_version=0)) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 configuration version invariant'; END IF;
END//
CALL sf_v414_check()//
DROP PROCEDURE sf_v414_check//
DELIMITER ;
