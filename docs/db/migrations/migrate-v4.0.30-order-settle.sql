-- IF-OPT-02 v1: dictionary only. Select the intended database explicitly; no USE or role-name grants.
-- Existing grants require a reviewed frozen mapping from order-settle-v430.py.
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v430_dictionary//
CREATE PROCEDURE sf_v430_dictionary()
BEGIN
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_permission' AND engine='InnoDB') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 admin_permission must be InnoDB';
 END IF;
 START TRANSACTION;
 IF (SELECT COUNT(*) FROM admin_permission WHERE id=6 AND perm_code='order:refund' AND module='order' AND is_danger=1 AND name IN ('结账 / 退款','订单退款'))<>1 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 refund dictionary conflict';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=23 OR perm_code='order:settle') AND NOT(id=23 AND perm_code='order:settle' AND name='结账' AND module='order' AND is_danger=1 AND sort=23)) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 settle dictionary conflict';
 END IF;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 23,'order:settle','结账','order',1,23 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE id=23);
 UPDATE admin_permission SET name='订单退款' WHERE id=6 AND name='结账 / 退款';
 COMMIT;
END//
CALL sf_v430_dictionary()//
DROP PROCEDURE sf_v430_dictionary//
DELIMITER ;
