-- DEV-AUDIT-20261201-01 / IF-A12-14,15. Additive migration; no old fact updates or role grants.
CREATE TABLE exception_case (
 id BIGINT NOT NULL, merchant_id BIGINT NOT NULL, case_no VARCHAR(64) NOT NULL,
 source_type VARCHAR(24) NOT NULL, source_key VARCHAR(128) NOT NULL, source_id BIGINT NOT NULL, source_version VARCHAR(128) NOT NULL,
 shop_id BIGINT NULL, type VARCHAR(32) NOT NULL, severity VARCHAR(16) NOT NULL, status VARCHAR(24) NOT NULL,
 episode INT NOT NULL DEFAULT 1, owner_actor_type VARCHAR(16) NULL, owner_actor_id BIGINT NULL, version BIGINT NOT NULL DEFAULT 0,
 first_seen_at DATETIME(3) NOT NULL, last_seen_at DATETIME(3) NOT NULL, claimed_at DATETIME(3) NULL, resolved_at DATETIME(3) NULL,
 facts_json JSON NOT NULL, evidence_json JSON NULL, resolved_source_version VARCHAR(128) NULL, last_observed_source_id BIGINT NOT NULL,
 PRIMARY KEY(id), UNIQUE KEY uk_case_no(merchant_id,case_no), UNIQUE KEY uk_source(merchant_id,source_type,source_key),
 KEY idx_case_scope(merchant_id,shop_id,status,last_seen_at,id), KEY idx_case_escalate(status,severity,last_seen_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE exception_case_event (
 id BIGINT NOT NULL, merchant_id BIGINT NOT NULL, case_id BIGINT NOT NULL, episode INT NOT NULL,
 actor_type VARCHAR(16) NOT NULL, actor_id BIGINT NOT NULL, action VARCHAR(24) NOT NULL,
 dedupe_key VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, payload_hash CHAR(64) NOT NULL,
 source_type VARCHAR(24) NULL, source_id BIGINT NULL, source_version VARCHAR(128) NULL,
 before_version BIGINT NULL, after_version BIGINT NOT NULL, content_json JSON NOT NULL, result_json JSON NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY(id),
 UNIQUE KEY uk_case_event(merchant_id,case_id,dedupe_key), KEY idx_source_observed(merchant_id,source_type,source_id,source_version),
 KEY idx_case_timeline(merchant_id,case_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE exception_notice (
 id BIGINT NOT NULL, notice_no VARCHAR(64) NOT NULL, merchant_id BIGINT NOT NULL, case_id BIGINT NOT NULL,
 episode INT NOT NULL, level INT NOT NULL, recipient_actor_type VARCHAR(16) NOT NULL, recipient_actor_id BIGINT NOT NULL,
 channel VARCHAR(16) NOT NULL, delivery_state VARCHAR(24) NOT NULL, read_at DATETIME(3) NULL,
 provider_request_id VARCHAR(128) NOT NULL, provider_receipt_id VARCHAR(128) NULL,
 attempt_count INT NOT NULL DEFAULT 0, next_attempt_at DATETIME(3) NULL, last_error_code VARCHAR(64) NULL,
 accepted_at DATETIME(3) NULL, delivered_at DATETIME(3) NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), version BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(id), UNIQUE KEY uk_notice_no(notice_no), UNIQUE KEY uk_case_recipient(case_id,episode,level,recipient_actor_type,recipient_actor_id,channel),
 KEY idx_inbox(recipient_actor_type,recipient_actor_id,created_at,id), KEY idx_notice_pending(delivery_state,next_attempt_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE platform_exception_policy (
 type VARCHAR(32) NOT NULL, revision BIGINT NOT NULL, policy_json JSON NOT NULL, updated_by BIGINT NOT NULL,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), PRIMARY KEY(type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort) VALUES
 (20,'exception:view','异常诊断查看','exception',0,20),
 (21,'exception:handle','异常认领处理','exception',1,21),
 (22,'exception:assign','异常重新分配','exception',1,22);
INSERT INTO platform_permission(id,perm_code,name,module,is_danger,sort) VALUES
 (92001,'platform:exception:view','交易异常诊断查看','exception',0,201),
 (92002,'platform:exception:handle','交易异常认领处理','exception',1,202),
 (92003,'platform:exception:config','异常主备配置与分配','exception',1,203);
