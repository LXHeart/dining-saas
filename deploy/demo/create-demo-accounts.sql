-- 演示账号 SQL 模板（手动回退用；scripts/demo-up.sh 会自动执行等价语句）。
-- 使用前替换三个占位符：
--   :ADMIN_USERNAME    商户后台账号（如 demo_admin）
--   :ADMIN_PASSWORD_HASH   bcrypt 哈希，可用 htpasswd -bnBC 10 "" "$PASSWORD" | tr -d ':\n'
--   :PLATFORM_USERNAME / :PLATFORM_PASSWORD_HASH  平台后台账号与哈希
-- 前提：已导入 docs/db/点餐SaaS系统-DDL-v4.sql 与 deploy/a-tier/sql/01-seed-a-tier.sql，
-- 且 admin_user / platform_user 两表为空（DDL 自带 admin_role id=1、platform_role id=1 与 merchant id=1）。
--
-- 说明：用十六进制字面量避免 SQL 引号转义问题：
--   CONVERT(X'<utf8 十六进制>' USING utf8mb4)  例：printf '%s' 'demo_admin' | od -An -tx1 | tr -d ' \n'
START TRANSACTION;
INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode)
VALUES(990600000000000001,1,CONVERT(X'ADMIN_USERNAME_HEX' USING utf8mb4),CONVERT(X'ADMIN_PASSWORD_HASH_HEX' USING utf8mb4),CONVERT(X'DEMO_ADMIN_HEX' USING utf8mb4),1,1,'ALL');
INSERT INTO admin_user_role(id,merchant_id,user_id,role_id)
VALUES(990600000000000002,1,990600000000000001,1);
INSERT INTO platform_user(id,username,password_hash,real_name,status)
VALUES(990600000000000003,CONVERT(X'PLATFORM_USERNAME_HEX' USING utf8mb4),CONVERT(X'PLATFORM_PASSWORD_HASH_HEX' USING utf8mb4),CONVERT(X'DEMO_PLATFORM_HEX' USING utf8mb4),1);
INSERT INTO platform_user_role(id,user_id,role_id)
VALUES(990600000000000004,990600000000000003,1);
COMMIT;
