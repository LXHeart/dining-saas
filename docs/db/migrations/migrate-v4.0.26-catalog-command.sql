-- v4.0.26: atomic catalog publication receipts. Apply once before the new endpoints.
-- Existing application/data are compatible; keep receipts on application rollback.
CREATE TABLE catalog_command_receipt (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  actor_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  resource_id BIGINT NOT NULL,
  contract_version SMALLINT NOT NULL DEFAULT 1,
  result_json JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id),
  UNIQUE KEY uk_catalog_command(merchant_id,actor_id,operation,request_id),
  KEY idx_catalog_resource(merchant_id,shop_id,operation,resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
