-- v416 BE003-A: additive facts. Preserve legacy merchant_subscription and all old financial rows.
USE dining_saas;
CREATE TABLE IF NOT EXISTS saas_package_version (
  id BIGINT NOT NULL,
  package_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version INT NOT NULL,
  name VARCHAR(128) NOT NULL,
  status VARCHAR(16) NOT NULL,
  schema_version INT NOT NULL DEFAULT 1,
  billing_cycles_json JSON NOT NULL,
  base_prices_json JSON NOT NULL,
  extra_shop_prices_json JSON NOT NULL,
  feature_packages_json JSON NOT NULL,
  capabilities_json JSON NOT NULL,
  quotas_json JSON NOT NULL,
  source_reference VARCHAR(255) NOT NULL,
  created_by BIGINT NULL,
  published_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_version (package_code,version),
  KEY idx_package_version_status (status,package_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS merchant_subscription_revision (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  subscription_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  package_version_id BIGINT NULL,
  snapshot_schema_version INT NOT NULL DEFAULT 1,
  snapshot_json LONGTEXT NOT NULL,
  snapshot_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  billing_cycle VARCHAR(16) NOT NULL,
  contract_kind VARCHAR(16) NOT NULL,
  service_start DATETIME(3) NULL,
  service_end DATETIME(3) NULL,
  grace_end DATETIME(3) NULL,
  trial_days INT NULL,
  grace_days INT NULL,
  time_source VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  configuration_status VARCHAR(16) NOT NULL,
  entitlement_version BIGINT NOT NULL,
  source_reference VARCHAR(255) NOT NULL,
  created_by BIGINT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_subscription_no (merchant_id,subscription_no),
  UNIQUE KEY uk_subscription_tenant_id (merchant_id,id),
  KEY idx_subscription_window (merchant_id,status,service_start,service_end)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS merchant_entitlement_grant (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  subscription_id BIGINT NOT NULL,
  source_type VARCHAR(32) NOT NULL,
  source_reference VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
  capability_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  scope_mode VARCHAR(16) NOT NULL,
  shop_ids_json JSON NOT NULL,
  value_json JSON NOT NULL,
  valid_from DATETIME(3) NULL,
  valid_to DATETIME(3) NULL,
  status VARCHAR(16) NOT NULL,
  version BIGINT NOT NULL,
  created_by BIGINT NULL,
  reason VARCHAR(500) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_entitlement_source (merchant_id,source_type,source_reference,capability_code,version),
  KEY idx_entitlement_active (merchant_id,subscription_id,capability_code,status,valid_from,valid_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS merchant_entitlement_guard (
  merchant_id BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  current_subscription_id BIGINT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v416_check//
CREATE PROCEDURE sf_v416_check()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_permission' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 permission engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=17 AND perm_code<>'service:view') OR (perm_code='service:view' AND (id<>17 OR module<>'service' OR is_danger<>0))) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 permission identity conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND (sub_part IS NOT NULL OR is_visible<>'YES')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 prefix or hidden index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND non_unique=0 AND index_name NOT IN ('PRIMARY','uk_package_version')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 unexpected unique constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='package_code' AND column_type='varchar(32)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.package_code conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='version' AND column_type='int' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='name' AND column_type='varchar(128)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.name conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='status' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.status conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='schema_version' AND column_type='int' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.schema_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='billing_cycles_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.billing_cycles_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='base_prices_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.base_prices_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='extra_shop_prices_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.extra_shop_prices_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='feature_packages_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.feature_packages_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='capabilities_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.capabilities_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='quotas_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.quotas_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='source_reference' AND column_type='varchar(255)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.source_reference conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='created_by' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.created_by conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='published_at' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.published_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)' AND extra LIKE '%on update CURRENT_TIMESTAMP(3)%') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version.updated_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND index_name='uk_package_version' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='package_code,version' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='saas_package_version' AND index_name='idx_package_version_status' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='status,package_code' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 saas_package_version index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND (sub_part IS NOT NULL OR is_visible<>'YES')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 prefix or hidden index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND non_unique=0 AND index_name NOT IN ('PRIMARY','uk_subscription_no','uk_subscription_tenant_id')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 unexpected unique constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='subscription_no' AND column_type='varchar(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.subscription_no conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='package_version_id' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.package_version_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='snapshot_schema_version' AND column_type='int' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.snapshot_schema_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='snapshot_json' AND column_type='longtext' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.snapshot_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='snapshot_hash' AND column_type='char(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.snapshot_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='billing_cycle' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.billing_cycle conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='contract_kind' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.contract_kind conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='service_start' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.service_start conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='service_end' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.service_end conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='grace_end' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.grace_end conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='trial_days' AND column_type='int' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.trial_days conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='grace_days' AND column_type='int' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.grace_days conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='time_source' AND column_type='varchar(32)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.time_source conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='status' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.status conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='configuration_status' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.configuration_status conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='entitlement_version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.entitlement_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='source_reference' AND column_type='varchar(255)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.source_reference conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='created_by' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.created_by conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)' AND extra LIKE '%on update CURRENT_TIMESTAMP(3)%') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision.updated_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND index_name='uk_subscription_no' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,subscription_no' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND index_name='uk_subscription_tenant_id' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_subscription_revision' AND index_name='idx_subscription_window' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,status,service_start,service_end' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_subscription_revision index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND (sub_part IS NOT NULL OR is_visible<>'YES')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 prefix or hidden index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND non_unique=0 AND index_name NOT IN ('PRIMARY','uk_entitlement_source')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 unexpected unique constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='subscription_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.subscription_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='source_type' AND column_type='varchar(32)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.source_type conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='source_reference' AND column_type='varchar(255)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4' AND collation_name='utf8mb4_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.source_reference conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='capability_code' AND column_type='varchar(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='ascii' AND collation_name='ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.capability_code conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='scope_mode' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.scope_mode conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='shop_ids_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.shop_ids_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='value_json' AND column_type='json' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.value_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='valid_from' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.valid_from conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='valid_to' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.valid_to conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='status' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.status conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='created_by' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.created_by conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='reason' AND column_type='varchar(500)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>' AND character_set_name='utf8mb4') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.reason conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='created_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.created_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)' AND extra LIKE '%on update CURRENT_TIMESTAMP(3)%') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant.updated_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND index_name='uk_entitlement_source' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,source_type,source_reference,capability_code,version' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_grant' AND index_name='idx_entitlement_active' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,subscription_id,capability_code,status,valid_from,valid_to' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_grant index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND (sub_part IS NOT NULL OR is_visible<>'YES')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 prefix or hidden index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND non_unique=0 AND index_name NOT IN ('PRIMARY')) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 unexpected unique constraint'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard.merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND column_name='version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='0') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard.version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND column_name='current_subscription_id' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard.current_subscription_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND column_name='updated_at' AND column_type='datetime(3)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='CURRENT_TIMESTAMP(3)' AND extra LIKE '%on update CURRENT_TIMESTAMP(3)%') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard.updated_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_entitlement_guard' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v416 merchant_entitlement_guard index conflict'; END IF;
 START TRANSACTION;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 17,'service:view','套餐与服务查看','service',0,17 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='service:view');
 INSERT INTO merchant_entitlement_guard(merchant_id,version,current_subscription_id)
 SELECT m.id,0,NULL FROM merchant m LEFT JOIN merchant_entitlement_guard g ON g.merchant_id=m.id WHERE g.merchant_id IS NULL;
 COMMIT;
END//
CALL sf_v416_check()//
DROP PROCEDURE sf_v416_check//
DELIMITER ;
