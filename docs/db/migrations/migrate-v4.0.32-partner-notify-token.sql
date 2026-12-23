-- v4.0.32: issued partner callback tokens are "sp_" plus 48 hex characters.
-- Widen the shared callback journal before deploying the callback-controller fix.
-- Existing token values and indexes are preserved. Repeat execution is harmless.
ALTER TABLE wxpay_notify_log MODIFY COLUMN notify_token VARCHAR(64) DEFAULT NULL COMMENT '回调路由令牌，兼容直连与服务商通道';
