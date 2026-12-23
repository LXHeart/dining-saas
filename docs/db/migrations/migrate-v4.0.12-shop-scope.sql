-- v4.0.12 explicit employee shop scopes. Stop authorization writers and back up first.
-- NULL is used only during initial migration. Existing explicit NONE/SET/ALL are never inferred again.
USE dining_saas;
CREATE TABLE IF NOT EXISTS admin_user_shop (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, user_id BIGINT NOT NULL, shop_id BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_admin_user_shop(merchant_id,user_id,shop_id), KEY idx_admin_shop_user(merchant_id,shop_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v412_prepare//
CREATE PROCEDURE sf_v412_prepare()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='scope_mode') THEN
  ALTER TABLE admin_user ADD COLUMN scope_mode VARCHAR(8) COLLATE utf8mb4_bin NULL DEFAULT NULL;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='scope_mode' AND column_type='varchar(8)' AND collation_name='utf8mb4_bin' AND ((is_nullable='YES' AND column_default IS NULL) OR (is_nullable='NO' AND column_default='NONE'))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope_mode column conflict';
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='authorization_version') THEN
  ALTER TABLE admin_user ADD COLUMN authorization_version BIGINT NOT NULL DEFAULT 0;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='authorization_version' AND column_type='bigint' AND is_nullable='NO' AND column_default='0') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 authorization_version column conflict';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_user WHERE scope_mode IS NOT NULL AND scope_mode NOT IN ('ALL','SET','NONE')) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 invalid existing scope mode';
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation table conflict';
 END IF;
END//
CALL sf_v412_prepare()//
DROP PROCEDURE sf_v412_prepare//
DROP PROCEDURE IF EXISTS sf_v412_column//
CREATE PROCEDURE sf_v412_column(IN c VARCHAR(64),IN typ VARCHAR(64),IN defval VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND column_name=c AND column_type=typ AND is_nullable='NO' AND LOWER(COALESCE(column_default,'<null>'))=defval) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation column conflict';
 END IF;
END//
CALL sf_v412_column('id','bigint','<null>')//
CALL sf_v412_column('merchant_id','bigint','<null>')//
CALL sf_v412_column('user_id','bigint','<null>')//
CALL sf_v412_column('shop_id','bigint','<null>')//
CALL sf_v412_column('created_at','datetime(3)','current_timestamp(3)')//
CALL sf_v412_column('updated_at','datetime(3)','current_timestamp(3)')//
DROP PROCEDURE sf_v412_column//
DROP PROCEDURE IF EXISTS sf_v412_index//
CREATE PROCEDURE sf_v412_index(IN idx VARCHAR(64),IN cols VARCHAR(255),IN nonunique INT)
BEGIN
 DECLARE found_cols VARCHAR(255); DECLARE found_nonunique INT;
 SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ','),MAX(non_unique) INTO found_cols,found_nonunique FROM information_schema.statistics
 WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND index_name=idx;
 IF found_cols IS NULL OR found_cols<>cols OR found_nonunique<>nonunique THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation index conflict';
 END IF;
END//
CALL sf_v412_index('PRIMARY','id',0)//
CALL sf_v412_index('uk_admin_user_shop','merchant_id,user_id,shop_id',0)//
CALL sf_v412_index('idx_admin_shop_user','merchant_id,shop_id,user_id',1)//
DROP PROCEDURE sf_v412_index//
DROP PROCEDURE IF EXISTS sf_v412_data_guard//
CREATE PROCEDURE sf_v412_data_guard()
BEGIN
 IF EXISTS(SELECT 1 FROM admin_user_shop x LEFT JOIN admin_user a ON a.id=x.user_id AND a.merchant_id=x.merchant_id
   LEFT JOIN shop s ON s.id=x.shop_id AND s.merchant_id=x.merchant_id
   WHERE a.id IS NULL OR s.id IS NULL) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 orphan or cross-tenant scope relation';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_user_shop x JOIN admin_user a ON a.id=x.user_id AND a.merchant_id=x.merchant_id
   WHERE a.scope_mode IS NULL AND (COALESCE(a.is_super,0)=1 OR a.shop_id IS NULL OR x.shop_id<>a.shop_id)) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 uninitialized scope has inconsistent draft links';
 END IF;
END//
CALL sf_v412_data_guard()//
DROP PROCEDURE sf_v412_data_guard//
DELIMITER ;
START TRANSACTION;
INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id)
 SELECT a.id,a.merchant_id,a.id,a.shop_id FROM admin_user a JOIN shop s ON s.id=a.shop_id AND s.merchant_id=a.merchant_id
 WHERE a.scope_mode IS NULL AND COALESCE(a.is_super,0)<>1
 AND NOT EXISTS(SELECT 1 FROM admin_user_shop x WHERE x.merchant_id=a.merchant_id AND x.user_id=a.id AND x.shop_id=a.shop_id);
UPDATE admin_user a LEFT JOIN shop s ON s.id=a.shop_id AND s.merchant_id=a.merchant_id
 SET a.scope_mode=CASE WHEN a.is_super=1 THEN 'ALL' WHEN s.id IS NOT NULL THEN 'SET' ELSE 'NONE' END
 WHERE a.scope_mode IS NULL;
COMMIT;
ALTER TABLE admin_user MODIFY COLUMN scope_mode VARCHAR(8) COLLATE utf8mb4_bin NOT NULL DEFAULT 'NONE';
-- Retain this result as the operator's pending-configuration list. Do not auto-expand it.
SELECT id,merchant_id,username,shop_id,scope_mode FROM admin_user WHERE scope_mode='NONE' ORDER BY merchant_id,id;
