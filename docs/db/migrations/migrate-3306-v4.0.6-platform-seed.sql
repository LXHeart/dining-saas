-- migrate-3306-v4.0.6-platform-seed.sql — 开发库 dining_saas 平台账号种子：v4.0.5 → v4.0.6
-- 背景：平台运营后台一期 PRD D2 决策——平台账号管理一期不做界面，首个账号以种子创建、
--       人员变动改库（docs/requirements/platform-admin/prd.md §8 D2 / §9 开工前置）。
--       DDL v4 只播种了权限字典与 super 角色（点餐SaaS系统-DDL-v4.sql §13.2/13.3），
--       platform_user 无任何种子，本脚本补齐。
-- 内容：① super 账号 ops（绑定 platform_role#1 platform_admin，is_super=1 登录短路放行
--          全部 11 个权限点，doc/09 §1 权限约定）；② 演示角色「只读运营/客服」「财务」
--          （PRD §1 三类角色中的两类只读/账务组合，暂不绑定账号，需要时参照 ops 的插法改库）；
--       ③ 权限字典与 super 角色幂等兜底（DDL §13.2/13.3 已含，已存在则零插入、不改既有行）。
-- 初始密码：ops / Platform#2026（与 doc/09 PL01 请求示例一致；password_hash 为 BCrypt cost=10，
--       与后端 BCryptPasswordEncoder 匹配口径同 .e2e/stack/seed-platform.sql 的 $2y$10$ 实测先例）。
--       ⚠️ 仅为开发库初始口令，首次登录后立即修改；平台侧暂无改密接口（PL01–03 仅登录/me/日志），
--       改密 = 改库 platform_user.password_hash 并 token_version+1（旧 JWT 立即失效）。
--       重跑本脚本不会重置已修改过的密码（重复键时为空操作，见「性质」）。
-- 性质：纯插入、可重复执行（ON DUPLICATE KEY UPDATE 列自赋值=空操作 / WHERE NOT EXISTS，
--       幂等；不 UPDATE 既有行、不重置密码）。不自动执行：构建与工作流均不会跑它，
--       由人按下面口令手动执行。
-- 前置：v4.0.5 已迁移（migrate-3306-v4.0.5.sql）；platform_* 六表已建（DDL §0）。
-- 执行（口令自行替换；先看下面的「执行前核对」）：
--   mysql -h 127.0.0.1 -P 3306 -u root -p < doc/migrations/migrate-3306-v4.0.6-platform-seed.sql
--
-- 执行前核对（应返回 0；为 1 说明 ops 已建——重跑无害，且不会覆盖已改密码）：
--   mysql ... -N -e "SELECT COUNT(*) FROM dining_saas.platform_user WHERE username='ops';"
--
-- 执行后核对：
--   mysql ... -e "SELECT u.id,u.username,r.role_code,r.is_super
--                 FROM dining_saas.platform_user u
--                 JOIN dining_saas.platform_user_role ur ON ur.user_id=u.id
--                 JOIN dining_saas.platform_role r ON r.id=ur.role_id
--                 WHERE u.username='ops';"
--   -- 期望 1 行：88001 / ops / platform_admin / 1
--   mysql ... -N -e "SELECT r.role_code, GROUP_CONCAT(p.perm_code ORDER BY p.perm_code)
--                     FROM dining_saas.platform_role r
--                     JOIN dining_saas.platform_role_permission rp ON rp.role_id=r.id
--                     JOIN dining_saas.platform_permission p ON p.id=rp.perm_id
--                     WHERE r.role_code IN ('platform_ops_readonly','platform_finance')
--                     GROUP BY r.role_code;"
--   -- 期望 2 行：platform_finance = bill:view,bill:operate,merchant:view
--   --           platform_ops_readonly = merchant:view,onboard:view,platform:log:view
--   登录冒烟（PL01，成功应答 superAdmin=true、merchantId=null）：
--   curl -s -X POST http://localhost:8080/platform/login -H 'Content-Type: application/json' \
--        -d '{"username":"ops","password":"Platform#2026"}'

USE `dining_saas`;

-- 1. 权限字典 / super 角色兜底（DDL §13.2/13.3 原样；已存在则不插入、不覆盖）
--    字典为系统级只读，仅 DDL 可变更（口径同 v4.0.5 的 admin_permission）。
INSERT INTO platform_permission (id, perm_code, name, module, is_danger, sort) VALUES
  (1,  'merchant:view',       '查看商户',     'merchant', 0, 1),
  (2,  'merchant:create',     '创建商户',     'merchant', 0, 2),
  (3,  'merchant:edit',       '编辑商户',     'merchant', 0, 3),
  (4,  'merchant:disable',    '停用商户',     'merchant', 1, 4),
  (5,  'merchant:impersonate','以商户身份查看','merchant', 1, 5),
  (6,  'onboard:view',        '查看开通流程', 'onboard',  0, 6),
  (7,  'onboard:operate',     '处理开通审批', 'onboard',  0, 7),
  (8,  'plan:edit',           '编辑套餐',     'plan',     0, 8),
  (9,  'bill:view',           '查看账单',     'bill',     0, 9),
  (10, 'bill:operate',        '账单收款/停用','bill',     1, 10),
  (11, 'platform:log:view',   '查看操作日志', 'log',      0, 11)
ON DUPLICATE KEY UPDATE id = id;

-- super 角色（DDL §13.3；已存在则不动，绝不降级既有行）
INSERT INTO platform_role (id, role_code, name, is_super, remark)
VALUES (1, 'platform_admin', '平台超级管理员', 1, '不可删除、不可降级')
ON DUPLICATE KEY UPDATE id = id;

-- super 角色全量权限绑定（DDL §13.3 的 1001..1011；缺哪条补哪条，id 随 DDL 的 1000+perm_id）
INSERT INTO platform_role_permission (id, role_id, perm_id)
SELECT 1000 + p.id, 1, p.id
FROM platform_permission p
WHERE NOT EXISTS (SELECT 1 FROM platform_role_permission x
                  WHERE x.role_id = 1 AND x.perm_id = p.id)
  AND NOT EXISTS (SELECT 1 FROM platform_role_permission y
                  WHERE y.id = 1000 + p.id);

-- 2. super 账号 ops（D2：首个平台账号靠种子；口令见文件头，首次登录后必须改）
--    id=88001 沿用 doc/09 §1 示例平台账号号段；重复执行不重置已改密码。
INSERT INTO platform_user (id, username, password_hash, real_name, status, token_version)
VALUES (88001, 'ops',
        '$2y$10$goQHgvJ7z86KEtEJVMKik.MUE65JM7c.2fg5YutYbW4Nnh0JixbPm',
        '平台超级管理员', 1, 0)
ON DUPLICATE KEY UPDATE id = id;

-- 绑定 super 角色（登录即短路放行全部权限点，platform_role.is_super=1）
INSERT INTO platform_user_role (id, user_id, role_id)
SELECT 9001, u.id, r.id
FROM platform_user u
JOIN platform_role r ON r.role_code = 'platform_admin'
WHERE u.username = 'ops'
  AND NOT EXISTS (SELECT 1 FROM platform_user_role x
                  WHERE x.user_id = u.id AND x.role_id = r.id)
  AND NOT EXISTS (SELECT 1 FROM platform_user_role y WHERE y.id = 9001);

-- 3. 演示角色（PRD §1 三类角色中的两类；「运营全权限」由 super 账号 ops 承担，不单设）
--    暂不绑定账号（D2：人员变动改库，需要时参照第 2 步给 platform_user 插行 + platform_user_role 绑定）。
INSERT INTO platform_role (id, role_code, name, is_super, remark) VALUES
  (2, 'platform_ops_readonly', '只读运营/客服（演示）', 0, 'PRD §1：merchant:view/onboard:view/platform:log:view'),
  (3, 'platform_finance',      '财务（演示）',          0, 'PRD §1：merchant:view/bill:view/bill:operate（含高危 bill:operate）')
ON DUPLICATE KEY UPDATE id = id;

-- 只读运营/客服：merchant:view(#1) + onboard:view(#6) + platform:log:view(#11)，全部只读
INSERT INTO platform_role_permission (id, role_id, perm_id)
SELECT 2000 + p.id, r.id, p.id
FROM platform_role r
JOIN platform_permission p
  ON p.perm_code IN ('merchant:view', 'onboard:view', 'platform:log:view')
WHERE r.role_code = 'platform_ops_readonly'
  AND NOT EXISTS (SELECT 1 FROM platform_role_permission x
                  WHERE x.role_id = r.id AND x.perm_id = p.id)
  AND NOT EXISTS (SELECT 1 FROM platform_role_permission y
                  WHERE y.id = 2000 + p.id);

-- 财务：merchant:view(#1) + bill:view(#9) + bill:operate(#10，高危：出账/收款/停账单)
INSERT INTO platform_role_permission (id, role_id, perm_id)
SELECT 3000 + p.id, r.id, p.id
FROM platform_role r
JOIN platform_permission p
  ON p.perm_code IN ('merchant:view', 'bill:view', 'bill:operate')
WHERE r.role_code = 'platform_finance'
  AND NOT EXISTS (SELECT 1 FROM platform_role_permission x
                  WHERE x.role_id = r.id AND x.perm_id = p.id)
  AND NOT EXISTS (SELECT 1 FROM platform_role_permission y
                  WHERE y.id = 3000 + p.id);
