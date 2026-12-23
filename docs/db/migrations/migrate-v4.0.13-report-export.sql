-- v4.0.13 adds a sensitive action only; no role inherits it from report:view.
USE dining_saas;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v413_export//
CREATE PROCEDURE sf_v413_export()
BEGIN
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=13 AND perm_code<>'report:export')
   OR (perm_code='report:export' AND (id<>13 OR module<>'report' OR is_danger<>1))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.13 report export permission conflict';
 END IF;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 13,'report:export','导出报表','report',1,13
 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='report:export');
END//
CALL sf_v413_export()//
DROP PROCEDURE sf_v413_export//
DELIMITER ;
SELECT id,perm_code,name,module,is_danger,sort FROM admin_permission WHERE perm_code='report:export';
