-- Read-only checks; explicitly select the isolated QA schema before execution.
SELECT DATABASE() AS target_schema, @@port AS target_port;
SELECT table_name,column_name,column_type,is_nullable,column_default FROM information_schema.columns
 WHERE table_schema=DATABASE() AND table_name IN ('refund_order','wxpay_notify_log') ORDER BY table_name,ordinal_position;
SELECT table_name,index_name,non_unique,GROUP_CONCAT(column_name ORDER BY seq_in_index) AS fields
 FROM information_schema.statistics WHERE table_schema=DATABASE()
 AND table_name IN ('refund_order','wxpay_notify_log') GROUP BY table_name,index_name,non_unique;
SELECT refund_no FROM refund_order WHERE operation_namespace IS NOT NULL AND
 (actor_type IS NULL OR actor_id IS NULL OR request_hash IS NULL OR request_snapshot IS NULL OR idempotency_key_hash IS NULL OR plan_version<>1);
SELECT refund_no FROM refund_order WHERE cash_amount>0 AND status=0 AND execution_phase='LEGACY';
SELECT refund_no FROM refund_order WHERE execution_phase='COMPLETED' AND status<>1;
SELECT refund_no FROM refund_order WHERE execution_phase IN ('PREPARED','HANDOVER_PENDING','CONFIRMED','LEGACY_REVIEW') AND status<>0;
SELECT refund_no FROM refund_order WHERE confirmed_cash_amount IS NOT NULL AND confirmed_cash_amount<>cash_amount;
SELECT refund_no FROM refund_order WHERE refund_amount<>wxpay_amount+stored_principal_amount+stored_gift_amount+point_amount+cash_amount;
SELECT ro.order_no FROM refund_order ro JOIN `order` o ON o.merchant_id=ro.merchant_id AND o.order_no=ro.order_no
 WHERE ro.status IN (0,1) GROUP BY ro.merchant_id,ro.order_no,o.pay_amount HAVING SUM(ro.refund_amount)>o.pay_amount;
SELECT roi.order_item_id FROM refund_order_item roi JOIN refund_order ro ON ro.merchant_id=roi.merchant_id AND ro.refund_no=roi.refund_no
 JOIN order_item oi ON oi.merchant_id=roi.merchant_id AND oi.id=roi.order_item_id
 WHERE ro.status IN (0,1) GROUP BY roi.merchant_id,roi.order_item_id,oi.qty HAVING SUM(roi.qty)>oi.qty;
