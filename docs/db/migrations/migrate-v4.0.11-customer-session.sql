-- v4.0.11 S4-A: additive customer identity and dining-session ownership.
-- Stop old/new writers before applying; preserve a full backup. No inferred ownership backfill.
USE dining_saas;
CREATE TABLE IF NOT EXISTS merchant_membership_policy (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 consent_version VARCHAR(64) NOT NULL, consent_text TEXT NOT NULL, enabled TINYINT NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_membership_policy (merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS member_join_request (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, customer_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL, request_hash CHAR(64) NOT NULL, consent_version VARCHAR(64) NOT NULL,
 consent_text_hash CHAR(64) NULL,
 status VARCHAR(32) NOT NULL, reason VARCHAR(64) NULL, phone_enc VARBINARY(512) NULL, member_id BIGINT NULL, lease_until DATETIME(3) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_member_join_request (merchant_id,customer_id,request_id),
 KEY idx_member_join_active (merchant_id,customer_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS customer_identity (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 appid VARCHAR(64) NOT NULL, openid VARCHAR(128) NOT NULL, unionid VARCHAR(128) NULL,
 member_id BIGINT NULL, status TINYINT NOT NULL DEFAULT 1, token_version INT NOT NULL DEFAULT 0,
 consent_version VARCHAR(64) NULL, joined_at DATETIME(3) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_customer_identity (merchant_id,appid,openid),
 UNIQUE KEY uk_customer_member (merchant_id,member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS dining_session_participant (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, session_id BIGINT NOT NULL,
 principal_type VARCHAR(32) NOT NULL, principal_id BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_session_principal (merchant_id,session_id,principal_type,principal_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS dining_session_people_request (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, session_id BIGINT NOT NULL,
 principal_type VARCHAR(32) NOT NULL, principal_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL, people_count INT NOT NULL, expected_version BIGINT NOT NULL,
 result_version BIGINT NOT NULL, result_at DATETIME(3) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_people_request (merchant_id,principal_type,principal_id,request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v411_column//
CREATE PROCEDURE sf_v411_column(IN t VARCHAR(64), IN c VARCHAR(64), IN defn VARCHAR(255), IN typ VARCHAR(64), IN nullable VARCHAR(3))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c) THEN
  SET @sf_sql=CONCAT('ALTER TABLE `',t,'` ADD COLUMN `',c,'` ',defn);
  PREPARE sf_stmt FROM @sf_sql; EXECUTE sf_stmt; DEALLOCATE PREPARE sf_stmt;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c AND column_type=typ AND is_nullable=nullable) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.11 conflicting column definition: stop and inspect';
 END IF;
END//
CALL sf_v411_column('member','identity_appid','VARCHAR(64) NULL','varchar(64)','YES')//
CALL sf_v411_column('member_join_request','consent_text_hash','CHAR(64) NULL','char(64)','YES')//
CALL sf_v411_column('member_join_request','reason','VARCHAR(64) NULL','varchar(64)','YES')//
CALL sf_v411_column('order','customer_id','BIGINT NULL','bigint','YES')//
CALL sf_v411_column('dining_session','people_version','BIGINT NOT NULL DEFAULT 0','bigint','NO')//
CALL sf_v411_column('dining_session','people_updated_by_type','VARCHAR(32) NULL','varchar(32)','YES')//
CALL sf_v411_column('dining_session','people_updated_by','BIGINT NULL','bigint','YES')//
CALL sf_v411_column('dining_session','people_updated_at','DATETIME(3) NULL','datetime(3)','YES')//
DROP PROCEDURE sf_v411_column//

-- Verify existing tables as well as newly created ones. Refuse silent schema drift.
DROP PROCEDURE IF EXISTS sf_v411_table//
CREATE PROCEDURE sf_v411_table(IN t VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=t AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.11 table engine/collation conflict';
 END IF;
END//
DROP PROCEDURE IF EXISTS sf_v411_assert_column//
CREATE PROCEDURE sf_v411_assert_column(IN t VARCHAR(64),IN c VARCHAR(64),IN typ VARCHAR(64),IN nullable VARCHAR(3),IN defval VARCHAR(64))
BEGIN
 DECLARE problem VARCHAR(128);
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c AND column_type=typ AND is_nullable=nullable AND LOWER(COALESCE(column_default,'<null>'))=defval AND (character_set_name IS NULL OR collation_name='utf8mb4_bin')) THEN
  SET problem=CONCAT('v4.0.11 column conflict: ',t,'.',c);
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=problem;
 END IF;
END//
DROP PROCEDURE IF EXISTS sf_v411_index//
CREATE PROCEDURE sf_v411_index(IN t VARCHAR(64),IN idx VARCHAR(64),IN cols VARCHAR(255),IN nonunique INT,IN create_missing BOOLEAN)
BEGIN
 DECLARE found_cols VARCHAR(255);DECLARE found_nonunique INT;DECLARE problem VARCHAR(128);
 SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ','),MAX(non_unique) INTO found_cols,found_nonunique
 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=t AND index_name=idx;
 IF found_cols IS NULL AND create_missing THEN
  SET @sf_sql=CONCAT('ALTER TABLE `',t,'` ADD INDEX `',idx,'` (',cols,')');
  PREPARE sf_stmt FROM @sf_sql;EXECUTE sf_stmt;DEALLOCATE PREPARE sf_stmt;
 ELSEIF found_cols IS NULL OR found_cols<>cols OR found_nonunique<>nonunique THEN
  SET problem=CONCAT('v4.0.11 index conflict: ',t,'.',idx);
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=problem;
 END IF;
END//
CALL sf_v411_table('merchant_membership_policy')//
CALL sf_v411_assert_column('merchant_membership_policy','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','consent_version','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','consent_text','text','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','enabled','tinyint','NO','0')//
CALL sf_v411_assert_column('merchant_membership_policy','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('merchant_membership_policy','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('merchant_membership_policy','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('merchant_membership_policy','uk_membership_policy','merchant_id',0,FALSE)//
CALL sf_v411_table('member_join_request')//
CALL sf_v411_assert_column('member_join_request','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','customer_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','request_id','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','request_hash','char(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','consent_version','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','consent_text_hash','char(64)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','status','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','reason','varchar(64)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','phone_enc','varbinary(512)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','member_id','bigint','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','lease_until','datetime(3)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('member_join_request','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('member_join_request','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('member_join_request','uk_member_join_request','merchant_id,customer_id,request_id',0,FALSE)//
CALL sf_v411_index('member_join_request','idx_member_join_active','merchant_id,customer_id,status',1,FALSE)//
CALL sf_v411_table('customer_identity')//
CALL sf_v411_assert_column('customer_identity','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','appid','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','openid','varchar(128)','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','unionid','varchar(128)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','member_id','bigint','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','status','tinyint','NO','1')//
CALL sf_v411_assert_column('customer_identity','token_version','int','NO','0')//
CALL sf_v411_assert_column('customer_identity','consent_version','varchar(64)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','joined_at','datetime(3)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('customer_identity','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('customer_identity','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('customer_identity','uk_customer_identity','merchant_id,appid,openid',0,FALSE)//
CALL sf_v411_index('customer_identity','uk_customer_member','merchant_id,member_id',0,FALSE)//
CALL sf_v411_table('dining_session_participant')//
CALL sf_v411_assert_column('dining_session_participant','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','session_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','principal_type','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','principal_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('dining_session_participant','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('dining_session_participant','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('dining_session_participant','uk_session_principal','merchant_id,session_id,principal_type,principal_id',0,FALSE)//
CALL sf_v411_table('dining_session_people_request')//
CALL sf_v411_assert_column('dining_session_people_request','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','session_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','principal_type','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','principal_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','request_id','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','people_count','int','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','expected_version','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','result_version','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','result_at','datetime(3)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('dining_session_people_request','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('dining_session_people_request','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('dining_session_people_request','uk_people_request','merchant_id,principal_type,principal_id,request_id',0,FALSE)//
CALL sf_v411_assert_column('dining_session','people_version','bigint','NO','0')//
CALL sf_v411_index('order','idx_order_customer','merchant_id,customer_id,created_at,id',1,TRUE)//
DROP PROCEDURE sf_v411_table//
DROP PROCEDURE sf_v411_assert_column//
DROP PROCEDURE sf_v411_index//
DELIMITER ;
