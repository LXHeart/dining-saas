-- Additive migration: preserves merchant_miniapp and all historical identity/payment rows.
CREATE TABLE IF NOT EXISTS shop_entry (
  merchant_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  entry_token VARCHAR(34) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (merchant_id, shop_id),
  UNIQUE KEY uk_entry_token (entry_token)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS partner_pay_owner (
 sp_mchid VARCHAR(32) NOT NULL, sub_mchid VARCHAR(32) NOT NULL, merchant_id BIGINT NOT NULL,
 PRIMARY KEY(sp_mchid,sub_mchid)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS partner_pay_route (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 sp_mchid VARCHAR(32) NOT NULL, sub_mchid VARCHAR(32) NOT NULL, appid VARCHAR(32) NOT NULL,
 api_v3_key_enc VARBINARY(512) NOT NULL, private_key_enc VARBINARY(8192) NOT NULL,
 cert_serial VARCHAR(128) NOT NULL, wechat_serial VARCHAR(128) NOT NULL, wechat_public_key TEXT NOT NULL,
 notify_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL, UNIQUE KEY uk_notify_token(notify_token), KEY ix_route_merchant(merchant_id,id)
) ENGINE=InnoDB;
ALTER TABLE payment_order ADD COLUMN payment_mode VARCHAR(16) NULL,
 ADD COLUMN provider_route_id BIGINT NULL, ADD COLUMN sp_mch_id VARCHAR(32) NULL;

CREATE TABLE IF NOT EXISTS merchant_pay_onboarding (
 merchant_id BIGINT NOT NULL PRIMARY KEY, business_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version BIGINT NOT NULL DEFAULT 0, form_enc MEDIUMBLOB NOT NULL,
 applyment_state VARCHAR(64) NOT NULL DEFAULT 'DRAFT', applyment_id VARCHAR(64) NULL,
 sub_mchid VARCHAR(32) NULL, sign_url TEXT NULL, feedback_json TEXT NULL,
 product_ready TINYINT NOT NULL DEFAULT 0, active_route_id BIGINT NULL,
 credential_enc MEDIUMBLOB NULL, last_error VARCHAR(128) NULL, updated_at DATETIME NOT NULL,
 UNIQUE KEY uk_business_code(business_code)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS merchant_pay_media (
 merchant_id BIGINT NOT NULL, media_id VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 sha256 VARCHAR(64) NOT NULL, created_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,media_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS shop_design (
 merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL, version BIGINT NOT NULL,
 draft_json MEDIUMTEXT NOT NULL, published_version BIGINT NOT NULL DEFAULT 0,
 published_json MEDIUMTEXT NULL, published_at DATETIME NULL, updated_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,shop_id)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS shop_design_revision (
 merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL, version BIGINT NOT NULL,
 design_json MEDIUMTEXT NOT NULL, actor_id BIGINT NOT NULL, published_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,shop_id,version)
) ENGINE=InnoDB;
