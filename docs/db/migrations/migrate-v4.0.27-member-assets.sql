-- v4.0.27 IF12/IF13, additive only. Apply once; do not drop these objects on app rollback.
-- Existing ledgers and old limit endpoints remain compatible. No role grants.
ALTER TABLE point_flow ADD KEY idx_asset_page(merchant_id,member_id,id);
ALTER TABLE growth_flow ADD KEY idx_asset_page(merchant_id,member_id,id);
ALTER TABLE stored_flow ADD KEY idx_asset_page(merchant_id,member_id,account_type,id);
CREATE TABLE member_asset_adjustment (
 id BIGINT NOT NULL,
 merchant_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 applicant_id BIGINT NOT NULL,
 application_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 kind VARCHAR(16) NOT NULL,
 delta BIGINT NOT NULL,
 related_biz_no VARCHAR(64) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 evidence_json JSON NOT NULL,
 revision INT NOT NULL DEFAULT 1,
 policy_revision BIGINT NOT NULL,
 snapshot_hash CHAR(64) NOT NULL,
 snapshot_json JSON NOT NULL,
 approved_revision INT NULL,
 reviewer_id BIGINT NULL,
 approved_at DATETIME(3) NULL,
 status VARCHAR(24) NOT NULL,
 version BIGINT NOT NULL DEFAULT 0,
 flow_id BIGINT NULL,
 before_value BIGINT NULL,
 after_value BIGINT NULL,
 error_code VARCHAR(64) NULL,
 error_message VARCHAR(500) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 executed_at DATETIME(3) NULL,
 PRIMARY KEY(id),
 UNIQUE KEY uk_application(merchant_id,application_no),
 UNIQUE KEY uk_request(merchant_id,applicant_id,request_id),
 KEY idx_source(merchant_id,member_id,kind,related_biz_no),
 KEY idx_status(merchant_id,status,id),
 KEY idx_member(merchant_id,member_id,id),
 KEY idx_resume(status,updated_at,id),
 CONSTRAINT ck_member_adjustment_kind CHECK(kind IN ('POINT','PRINCIPAL','GIFT')),
 CONSTRAINT ck_member_adjustment_delta CHECK(delta<>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE member_asset_adjustment_event (
 id BIGINT NOT NULL,
 merchant_id BIGINT NOT NULL,
 application_id BIGINT NOT NULL,
 application_revision INT NOT NULL,
 actor_id BIGINT NOT NULL,
 action VARCHAR(24) NOT NULL,
 request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 payload_hash CHAR(64) NOT NULL,
 before_status VARCHAR(24) NULL,
 after_status VARCHAR(24) NOT NULL,
 before_version BIGINT NULL,
 after_version BIGINT NOT NULL,
 content_json JSON NOT NULL,
 result_json JSON NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(id),
 UNIQUE KEY uk_action(merchant_id,application_id,actor_id,action,request_id),
 KEY idx_application(merchant_id,application_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort) VALUES
 (18,'member:asset:adjust','会员资产调整申请','member',1,18),
 (19,'member:asset:review','会员资产调整复核','member',1,19);
