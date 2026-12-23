-- IF015: dictionary only. Do not grant existing roles any new action.
USE dining_saas;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v415_permissions//
CREATE PROCEDURE sf_v415_permissions()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_permission' AND engine='InnoDB') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v415 permission table must be transactional';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=15 AND perm_code<>'member:asset:view') OR (perm_code='member:asset:view' AND (id<>15 OR module<>'member' OR is_danger<>1)) OR (id=16 AND perm_code<>'audit:tenant:view') OR (perm_code='audit:tenant:view' AND (id<>16 OR module<>'audit' OR is_danger<>1))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v415 permission identity conflict';
 END IF;
 START TRANSACTION;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 15,'member:asset:view','共享会员资产查看','member',1,15 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='member:asset:view');
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 16,'audit:tenant:view','全商户操作记录','audit',1,16 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='audit:tenant:view');
 COMMIT;
END//
CALL sf_v415_permissions()//
DROP PROCEDURE sf_v415_permissions//
DELIMITER ;
