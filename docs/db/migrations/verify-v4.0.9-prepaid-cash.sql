-- 只读验数；必须通过 mysql --database=<explicit schema> 选择 QA 隔离库。
SELECT DATABASE() AS target_schema, @@port AS target_port;
SELECT table_name,column_name,column_type,is_nullable,column_default
  FROM information_schema.columns WHERE table_schema=DATABASE()
   AND table_name IN ('order','refund_order') AND column_name='cash_amount';

-- 正常应均为 0 行；旧存量异常先登记，不能自动重分类为现金。
SELECT merchant_id,order_no,pay_amount,wxpay_amount,cash_amount
  FROM `order` WHERE cash_amount < 0 OR pay_amount <>
      wxpay_amount+cash_amount+stored_principal_amount+stored_gift_amount+point_amount;
SELECT merchant_id,order_no,refund_no,refund_amount,cash_amount
  FROM refund_order WHERE cash_amount < 0 OR refund_amount <>
      wxpay_amount+cash_amount+stored_principal_amount+stored_gift_amount+point_amount;
SELECT o.merchant_id,o.order_no,o.pay_amount,IFNULL(SUM(p.amount),0) AS channels_total
  FROM `order` o LEFT JOIN order_payment p ON p.merchant_id=o.merchant_id AND p.order_id=o.id AND p.status>=1
 WHERE o.status IN (1,2,3,5,6)
 GROUP BY o.merchant_id,o.id,o.order_no,o.pay_amount HAVING o.pay_amount<>channels_total;
SELECT merchant_id,order_id,pay_channel,amount,refunded_amount FROM order_payment
 WHERE pay_channel NOT IN (1,2,3,4,5) OR amount<0 OR refunded_amount<0 OR refunded_amount>amount;
SELECT o.merchant_id,o.order_no,p.pay_channel,p.amount,
       SUM(CASE p.pay_channel WHEN 1 THEN r.wxpay_amount WHEN 2 THEN r.stored_principal_amount
           WHEN 3 THEN r.stored_gift_amount WHEN 4 THEN r.point_amount WHEN 5 THEN r.cash_amount ELSE 0 END) AS reserved_refunds
  FROM `order` o JOIN order_payment p ON p.merchant_id=o.merchant_id AND p.order_id=o.id
  JOIN refund_order r ON r.merchant_id=o.merchant_id AND r.order_no=o.order_no AND r.status IN (0,1)
 GROUP BY o.merchant_id,o.order_no,p.id,p.pay_channel,p.amount HAVING reserved_refunds>p.amount;
SELECT merchant_id,order_no,wxpay_amount,cash_amount FROM `order` WHERE wxpay_amount>0 AND cash_amount>0;
SELECT merchant_id,order_no,refund_no,cash_amount,created_at FROM refund_order WHERE status=0;

-- 现金退款的人工确认审计必须可按 refundNo 定位。
SELECT r.merchant_id,r.refund_no,r.cash_amount,r.operator_id
  FROM refund_order r LEFT JOIN admin_operation_log a
    ON a.merchant_id=r.merchant_id AND a.target_id=r.id AND a.action='cash_refund_confirmed'
 WHERE r.cash_amount>0 AND a.id IS NULL;
