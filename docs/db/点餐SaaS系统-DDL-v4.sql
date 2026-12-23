-- =============================================================================
--  餐饮点餐会员系统 · 多商家 SaaS 版  数据库 DDL
--  版本：v4.0       日期：2026-10-11
--  配套：点餐SaaS系统-设计方案.md（第 3 章 数据模型 / 第 8.4 支付 / 第 9 章 数据模型）
--  数据库：MySQL 8.0+
--  表数量：63（v4.0.4 补 stored_refund_segment：储值退款 FIFO 拆段账本）
--    v4.0.5（W-OBS-03 收尾，2026-10-23）：① kitchen_order 补 5 列 cancel_source /
--           cancel_reason / cancel_remark / cancelled_by / cancelled_at —— 人工取消票（K09）
--           与退款自动撤票落库后可区分，人工取消（source=2）永不因退款回滚被复活；
--           ② admin_permission 字典 +1 行 kitchen:cancel（module=kitchen，is_danger=0，sort=12）
--    v4.0.7（CR25-003，2026-10-25）：补 idempotent_commit（幂等提交凭证 / 执行栅栏）——
--           幂等结果与业务提交同事务落库；占位结果丢失或租约过期时接管前先核对本表，
--           已提交的业务永不重执行（见 §12 建表注释；存量库跑 migrations/migrate-3306-v4.0.7-idempotent-commit.sql）
--    v4.0.10：退款固定计划/主体绑定、可信支付异常索引。
--    v4.0.9（DEV-prepaid-20261105-01）：现金渠道5，order/refund_order新增cash_amount默认0。
--    v4.0.8（BUG-c7-04 复核驳回修复，2026-10-25）：补 order_sku_occupation（订单 SKU 日限量
--           占用快照）—— 下单占用 sku_stock 时落行；取消 / 退款按快照回补而不是 order_item
--           现值（T08 改单重写明细后回补不再与占用量脱钩：改大数量不会多补致超卖、换 SKU
--           不凭空回补）。存量库跑 migrations/migrate-3306-v4.0.8-sku-stock-occupation.sql
--    v4.0.1 补 wxpay_platform_cert：回调验签必需（用的是微信支付平台证书公钥，不是商户证书）
--    v4.0.2 三处补齐（都是落地时踩出来的）：
--           ① point_flow / growth_flow 补 operator_id：
--              人工调积分 / 调成长值（接口 MB03 / MB04，接口清单标 ★）必须能追到操作人，
--              否则商户问"谁动了我的顾客积分"时查不出来；
--           ② point_flow / growth_flow / stored_flow 补 updated_at：
--              这三张是只增不改的流水表，原本没有 updated_at，
--              但实体统一继承 BaseEntity，一用 ORM 查询就报 Unknown column。
--              "只增不改"靠 Mapper 不提供 update 方法来保证，不靠缺一列
--    v4.0.3 同 ② 之因补齐：daily_check_log / admin_operation_log / order_discount 补 updated_at
--           （同为只增不改的日志/明细表，BaseEntity 的 ORM 查询同样会带上这一列）
-- =============================================================================
--
--  【一】五条硬性约定（改表前先读，违反了就是资损或串号）
--
--   1. 金额一律 BIGINT，单位「分」。禁止 double / float / decimal 金额。
--      分是最小单位，不存在四舍五入；decimal 在 Java 侧仍可能引入精度问题。
--
--   2. 所有业务表必须带 merchant_id，NOT NULL，**不允许给 DEFAULT 值**。
--      给默认值 = 让"忘记传租户"这件事悄悄通过，是多租户串号的头号来源。
--      平台层 6 张表（platform_*）不带 merchant_id，因为它们不属于任何租户。
--
--   3. 唯一索引必须包含 merchant_id，例如 (merchant_id, order_no)。
--      否则 A 商户和 B 商户用了同一个单号就会互相撞车。
--
--   4. 对外不暴露自增 ID。业务主键一律雪花 ID（BIGINT），
--      对外标识用 *_no（order_no / merchant_no / coupon_no / session_no / kitchen_no）。
--      唯一例外：merchant.id 用自增，只为满足"自家门店 = merchant_id = 1"这个约定；
--      merchant 对外一律用 merchant_no，自增主键永不出接口。
--
--   5. 枚举一律用 TINYINT + COMMENT，不用 MySQL ENUM。
--      加一个状态值要 ALTER TABLE 是不可接受的；枚举含义以 COMMENT 为准，
--      并在 Java 侧用常量类/枚举类固化。
--
--  【二】本 DDL 豁免 merchant_id 的表（白名单，新增豁免必须写理由）
--
--   platform_user / platform_role / platform_permission /
--   platform_role_permission / platform_user_role / platform_operation_log
--       → 平台层账号体系（文档 9.10），天然跨租户。
--         注意 platform_operation_log.merchant_id 是"操作对象"，
--         不是租户隔离字段，本表不在租户拦截器管辖范围内。
--   admin_permission / platform_permission / saas_package
--       → 系统级只读字典，全平台共享，不参与租户隔离。
--   merchant
--       → 本表自身就是租户根，id 即 merchant_id，天然不需要该字段。
--
--  【二·补】全库唯一允许 merchant_id 为 NULL 的表，只有一张
--
--   wxpay_notify_log
--       → 回调解密失败时恰恰不知道是哪个商户（文档 8.4.3 的死锁），
--         此时 merchant_id 只能留空，靠 notify_token 反查。这是唯一合法例外。
--
--  【二·再补】平台级消息/幂等记录：merchant_id 填 0，不允许 NULL
--
--   idempotent_record / local_message
--       → 平台级（跨商户）任务用 merchant_id = 0 表示"不属于任何租户"，
--         不用 NULL —— NULL 会让租户拦截器静默失效，是串号温床。
--       → MQ 消费端必须显式设置租户上下文（文档 3.2 第 2 条，最经典事故）。
--       → 幂等键建议格式：{merchantId}:{bizType}:{bizKey}，天然跨租户不撞。
--
--  【三】对设计文档 9.3 的两处修正（更正确，已在文档同步标注）
--
--   修正 A：成长值不再冗余在 member 表。
--           权威账户是 member_growth（带 version 做并发控制），
--           member 表只存等级快照用于列表展示。
--           冗余存储 = 双写 = 迟早不一致，而日校验只能事后发现。
--
--   修正 B：储值冻结拆成 frozen_principal / frozen_gift。
--           组合支付冻结时必须区分本金与赠送金，
--           否则退款时无法按比例分别退回（赠送金不退本金可退）。
--
--  【四】关于逻辑删除
--       本 DDL 不建 deleted 字段，采用物理删除 + 归档表策略。
--       理由：逻辑删除会让唯一索引失效（删了再建同单号会撞 UK）。
--       如必须用 MyBatis-Plus 逻辑删除，请把 deleted 纳入每一个唯一键，
--       或用 deleted_at DATETIME NULL 并把 deleted_at 纳入唯一键。
--
-- =============================================================================


-- =============================================================================
--  建库
-- =============================================================================

CREATE DATABASE IF NOT EXISTS `dining_saas`
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE `dining_saas`;


-- =============================================================================
--  0. 平台层账号体系（文档 9.10）—— 不属于任何商户，与商户账号完全隔离
-- =============================================================================

-- 平台账号。与 merchant.admin_user 是两套表、两套登录入口、两套 JWT，互不通用。
CREATE TABLE platform_user (
  id             BIGINT       NOT NULL                   COMMENT '雪花ID',
  username       VARCHAR(64)  NOT NULL                   COMMENT '登录名',
  password_hash  VARCHAR(128) NOT NULL                   COMMENT 'bcrypt / argon2，永不明文',
  real_name      VARCHAR(64)           DEFAULT NULL      COMMENT '姓名',
  phone_enc      VARBINARY(64)         DEFAULT NULL      COMMENT '手机号（AES-GCM 加密）',
  status         TINYINT      NOT NULL DEFAULT 1         COMMENT '1启用 0禁用',
  token_version  INT          NOT NULL DEFAULT 0         COMMENT '令牌版本：改密/停用/降权/退出时 +1，旧 JWT 立即失效',
  last_login_at  DATETIME(3)           DEFAULT NULL,
  last_login_ip  VARCHAR(64)           DEFAULT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB COMMENT='平台层账号（不属于任何商户）';

CREATE TABLE platform_role (
  id         BIGINT      NOT NULL                   COMMENT '雪花ID',
  role_code  VARCHAR(64) NOT NULL                   COMMENT '角色编码',
  name       VARCHAR(64) NOT NULL                   COMMENT '角色名',
  is_super   TINYINT     NOT NULL DEFAULT 0         COMMENT '1超级管理员（不可删不可降级，应用层硬保护）',
  remark     VARCHAR(255)         DEFAULT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_role_code (role_code)
) ENGINE=InnoDB COMMENT='平台角色';

-- 平台权限字典（系统级只读，不带 merchant_id）
CREATE TABLE platform_permission (
  id          BIGINT      NOT NULL                   COMMENT '雪花ID',
  perm_code   VARCHAR(64) NOT NULL                   COMMENT '权限点编码，如 merchant:disable',
  name        VARCHAR(64) NOT NULL                   COMMENT '权限名',
  module      VARCHAR(32) NOT NULL                   COMMENT '模块：merchant/onboard/plan/bill/log',
  is_danger   TINYINT     NOT NULL DEFAULT 0         COMMENT '1高危权限（如 merchant:impersonate，需单独授权+强制留痕）',
  sort        INT         NOT NULL DEFAULT 0,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_perm_code (perm_code)
) ENGINE=InnoDB COMMENT='平台权限点字典（系统级只读）';

CREATE TABLE platform_role_permission (
  id         BIGINT NOT NULL COMMENT '雪花ID',
  role_id    BIGINT NOT NULL,
  perm_id    BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_role_perm (role_id, perm_id),
  KEY idx_perm (perm_id)
) ENGINE=InnoDB COMMENT='平台角色-权限';

CREATE TABLE platform_user_role (
  id         BIGINT NOT NULL COMMENT '雪花ID',
  user_id    BIGINT NOT NULL,
  role_id    BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_role (user_id, role_id),
  KEY idx_role (role_id)
) ENGINE=InnoDB COMMENT='平台账号-角色';

-- 平台操作日志。merchant_id 是"被操作的商户"，不是租户隔离字段。
-- 本表只能由 platform 包写入，查询统一走 @SkipTenant。
CREATE TABLE platform_operation_log (
  id            BIGINT       NOT NULL COMMENT '雪花ID',
  user_id       BIGINT       NOT NULL COMMENT '操作人（platform_user.id）',
  module        VARCHAR(32)  NOT NULL COMMENT 'merchant/onboard/plan/bill',
  action        VARCHAR(64)  NOT NULL COMMENT 'create/disable/impersonate/config_pay ...',
  target_type   VARCHAR(32)           DEFAULT NULL,
  target_id     BIGINT                DEFAULT NULL,
  merchant_id   BIGINT                DEFAULT NULL COMMENT '被操作的商户（impersonate 时必填）',
  impersonate   TINYINT      NOT NULL DEFAULT 0    COMMENT '1=以商户身份操作（高危，强制留痕）',
  before_json   JSON                  DEFAULT NULL,
  after_json    JSON                  DEFAULT NULL,
  ip            VARCHAR(64)           DEFAULT NULL,
  ua            VARCHAR(255)          DEFAULT NULL,
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_user_time (user_id, created_at),
  KEY idx_merchant_time (merchant_id, created_at),
  KEY idx_created (created_at)
) ENGINE=InnoDB COMMENT='平台操作日志（只增不改，保留 180 天）';


-- =============================================================================
--  1. 租户根与配置
-- =============================================================================

-- 商户（租户）。自家门店 = id 1，与其他租户完全同构，没有任何单店特例代码。
CREATE TABLE merchant (
  id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增（仅此表）；自家门店=1',
  merchant_no     VARCHAR(32)  NOT NULL                COMMENT '对外标识，接口一律用它',
  name            VARCHAR(128) NOT NULL                COMMENT '商户名称（营业执照主体名）',
  short_name      VARCHAR(64)           DEFAULT NULL   COMMENT '门店简称，小程序展示用',
  contact_name    VARCHAR(64)           DEFAULT NULL,
  contact_phone_enc VARBINARY(64)       DEFAULT NULL   COMMENT '联系人手机号（加密）',
  province        VARCHAR(32)           DEFAULT NULL,
  city            VARCHAR(32)           DEFAULT NULL,
  address         VARCHAR(255)          DEFAULT NULL,
  plan_code       VARCHAR(32)           DEFAULT NULL   COMMENT '当前套餐编码（saas_package.package_code）',
  expire_at       DATETIME(3)           DEFAULT NULL   COMMENT '套餐到期时间',
  status          TINYINT      NOT NULL DEFAULT 1      COMMENT '1正常 0停用 2待开通 3欠费停用',
  remark          VARCHAR(500)          DEFAULT NULL,
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_no (merchant_no),
  KEY idx_status (status),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='商户（租户根表）';

-- 支付配置（路径 A · 商户自持商户号，文档 8.4.1）
-- 平台托管 N 个商户的密钥和证书：加密入库、永不回显、按商户隔离、改前二次验证。
CREATE TABLE merchant_pay_config (
  id               BIGINT          NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT          NOT NULL COMMENT '租户',
  channel          VARCHAR(16)     NOT NULL DEFAULT 'wechat' COMMENT '支付渠道',
  appid            VARCHAR(64)     NOT NULL COMMENT '商户自己的小程序 appid',
  mch_id           VARCHAR(32)     NOT NULL COMMENT '商户自己的商户号',
  api_v3_key_enc   VARBINARY(255)  NOT NULL COMMENT 'APIv3 密钥（AES-GCM 加密，主密钥在 KMS/环境变量）',
  private_key_enc  VARBINARY(4096) NOT NULL COMMENT '商户 API 证书私钥（加密，绝不落盘明文）',
  cert_serial_no   VARCHAR(64)     NOT NULL COMMENT '证书序列号',
  cert_expire_at   DATETIME(3)              DEFAULT NULL COMMENT '证书到期时间（默认5年，提前30天告警，见8.4.5）',
  notify_token     VARCHAR(32)     NOT NULL COMMENT '回调路径随机串，见 8.4.3；禁止用自增 merchant_id',
  status           TINYINT         NOT NULL DEFAULT 0 COMMENT '0未验证 1已验证 2异常',
  verified_at      DATETIME(3)              DEFAULT NULL COMMENT '最后一次验证通过时间',
  fail_reason      VARCHAR(255)             DEFAULT NULL COMMENT '验证失败原因（如 APPID_MCHID_NOT_MATCH）',
  created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_channel (merchant_id, channel),
  UNIQUE KEY uk_notify_token (notify_token),
  KEY idx_merchant (merchant_id),
  KEY idx_cert_expire (cert_expire_at)
) ENGINE=InnoDB COMMENT='商户支付配置（路径A：钱直接进商户自己的商户号）';

-- 微信支付「平台证书」（不是商户证书）—— 回调验签要用它的公钥。
-- 每个商户都要用自己的商户私钥去下载，且会轮换，所以必须按商户存、定期刷新。
CREATE TABLE wxpay_platform_cert (
  id            BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id   BIGINT      NOT NULL COMMENT '租户',
  serial_no     VARCHAR(64) NOT NULL COMMENT '平台证书序列号（回调头 Wechatpay-Serial 用它匹配）',
  cert_pem      TEXT        NOT NULL COMMENT '平台证书 PEM（公钥，非敏感，但不可篡改）',
  effective_at  DATETIME(3)          DEFAULT NULL,
  expire_at     DATETIME(3)          DEFAULT NULL COMMENT '到期前 30 天告警，需重新下载',
  status        TINYINT     NOT NULL DEFAULT 1 COMMENT '1启用 0已轮换',
  created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_serial (merchant_id, serial_no),
  KEY idx_merchant (merchant_id),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='微信支付平台证书（回调验签用，需定期轮换）';

-- 功能开关：按版本控制，不按版本编译两套代码
CREATE TABLE merchant_feature (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  feature_code VARCHAR(64) NOT NULL COMMENT 'stored_card/paid_card/multi_shop/advanced_report',
  enabled      TINYINT     NOT NULL DEFAULT 0 COMMENT '1开启 0关闭',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_feature (merchant_id, feature_code),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='租户功能开关（售卖型 SaaS 必须全部可配）';

-- 商户级配置覆盖（文档 5.1）：全局默认值 + 按商户覆盖
CREATE TABLE merchant_config (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  config_key   VARCHAR(64) NOT NULL COMMENT '如 point.enabled / order.auto_confirm_minutes',
  config_value VARCHAR(2000)        DEFAULT NULL COMMENT '字符串或 JSON',
  updated_by   BIGINT               DEFAULT NULL COMMENT 'admin_user.id',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_key (merchant_id, config_key),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户配置（按商户覆盖全局默认）';

-- 小程序授权（微信开放平台第三方平台，文档 3.3）
CREATE TABLE merchant_miniapp (
  id                     BIGINT          NOT NULL COMMENT '雪花ID',
  merchant_id            BIGINT          NOT NULL COMMENT '租户',
  appid                  VARCHAR(64)     NOT NULL COMMENT '商户小程序 appid',
  app_secret_enc         VARBINARY(512)           DEFAULT NULL COMMENT '小程序 appSecret（AES-GCM 加密）；直连模式登录网关用，第三方平台模式可空',
  refresh_token_enc      VARBINARY(512)  NOT NULL COMMENT 'authorizer_refresh_token（加密）— 只给一次，丢了只能重新授权',
  auth_status            TINYINT         NOT NULL DEFAULT 0 COMMENT '0未授权 1已授权 2授权失效',
  authed_at              DATETIME(3)              DEFAULT NULL,
  template_id            VARCHAR(64)              DEFAULT NULL COMMENT '小程序模板ID',
  deployed_version       VARCHAR(64)              DEFAULT NULL COMMENT '已部署的模板版本号',
  created_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_appid (merchant_id, appid),
  UNIQUE KEY uk_appid (appid),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户小程序授权（第三方平台代开发）';

-- 套餐字典（系统级只读）
CREATE TABLE saas_package (
  id            BIGINT      NOT NULL COMMENT '雪花ID',
  package_code  VARCHAR(32) NOT NULL COMMENT 'basic/pro/flagship',
  name          VARCHAR(64) NOT NULL,
  price_amount  BIGINT      NOT NULL DEFAULT 0 COMMENT '年费（分）',
  period_month  INT         NOT NULL DEFAULT 12,
  max_shop      INT         NOT NULL DEFAULT 1  COMMENT '最多门店数',
  max_staff     INT         NOT NULL DEFAULT 5  COMMENT '最多子账号数',
  features_json JSON                 DEFAULT NULL COMMENT '默认开启的功能开关列表',
  sort          INT         NOT NULL DEFAULT 0,
  status        TINYINT     NOT NULL DEFAULT 1  COMMENT '1在售 0下架',
  created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_code (package_code)
) ENGINE=InnoDB COMMENT='SaaS 套餐字典（系统级只读）';

CREATE TABLE merchant_subscription (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  package_code VARCHAR(32) NOT NULL,
  start_at     DATETIME(3) NOT NULL,
  end_at       DATETIME(3) NOT NULL COMMENT '到期时间',
  status       TINYINT     NOT NULL DEFAULT 1 COMMENT '1生效 0失效 2欠费停用',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_package (merchant_id, package_code),
  KEY idx_merchant (merchant_id),
  KEY idx_end (end_at)
) ENGINE=InnoDB COMMENT='商户订阅（计费模块可延后，表先建）';

-- 平台账单（PB01–PB03，D11 补全）。
-- 路径 A 的计费是 B2B 年费/月费，平台不经手交易资金：
--   账单只是「应收」记录，线下对公收款后由平台标记已收款（PB03）。
-- merchant_id 是「被账单的商户」（操作对象），不是租户隔离字段，
--   与 platform_operation_log 同语义；平台层查询统一走 @SkipTenant。
-- uk_merchant_month 是 PB02「按月生成」幂等的最后一道防线：
--   应用层判重可能漏，数据库不会。
CREATE TABLE platform_bill (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  bill_no      VARCHAR(32) NOT NULL COMMENT '对外标识，接口一律用它',
  merchant_id  BIGINT      NOT NULL COMMENT '被账单的商户',
  bill_month   CHAR(7)     NOT NULL COMMENT '账期，格式 YYYY-MM',
  package_code VARCHAR(32) NOT NULL COMMENT '出账时商户所在套餐',
  amount       BIGINT      NOT NULL COMMENT '应收金额（分）',
  status       TINYINT     NOT NULL DEFAULT 0 COMMENT '0待收款 1已收款 2已取消',
  paid_at      DATETIME(3)          DEFAULT NULL COMMENT '收款时间',
  paid_by      BIGINT               DEFAULT NULL COMMENT '收款操作人 platform_user.id',
  remark       VARCHAR(500)         DEFAULT NULL,
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_bill_no (bill_no),
  UNIQUE KEY uk_merchant_month (merchant_id, bill_month),
  KEY idx_month (bill_month),
  KEY idx_status (status)
) ENGINE=InnoDB COMMENT='平台账单（B2B 服务费应收，线下收款后标记）';


-- =============================================================================
--  2. 商户级账号与权限（RBAC，文档 9.8）—— 全部带 merchant_id
-- =============================================================================

CREATE TABLE admin_user (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT       NOT NULL COMMENT '租户（账号属于某个商户）',
  shop_id        BIGINT                DEFAULT NULL COMMENT '限定门店；NULL=全店可见',
  username       VARCHAR(64)  NOT NULL,
  password_hash  VARCHAR(128) NOT NULL,
  real_name      VARCHAR(64)           DEFAULT NULL,
  phone_enc      VARBINARY(64)         DEFAULT NULL,
  is_super       TINYINT      NOT NULL DEFAULT 0 COMMENT '1=商户级 admin 超管（不可删、不可降级，应用层硬保护）',
  status         TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0禁用',
  token_version  INT          NOT NULL DEFAULT 0 COMMENT '令牌版本：改密/停用/降权/退出时 +1，旧 JWT 立即失效',
  last_login_at  DATETIME(3)           DEFAULT NULL,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_username (merchant_id, username),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户级后台账号（与 platform_user 完全隔离）';

CREATE TABLE admin_role (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  role_code   VARCHAR(64) NOT NULL COMMENT 'owner/manager/cashier/waiter/kitchen',
  name        VARCHAR(64) NOT NULL,
  is_super    TINYINT     NOT NULL DEFAULT 0,
  remark      VARCHAR(255)         DEFAULT NULL,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_role (merchant_id, role_code),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户级角色';

-- 商户权限字典（系统级只读）
CREATE TABLE admin_permission (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  perm_code   VARCHAR(64) NOT NULL COMMENT '如 dish:price:edit / order:refund',
  name        VARCHAR(64) NOT NULL,
  module      VARCHAR(32) NOT NULL COMMENT 'overview/dish/home/table/order/member/report/account',
  is_danger   TINYINT     NOT NULL DEFAULT 0 COMMENT '1敏感权限（改价/退款/储值退款/账号管理），单独授予',
  sort        INT         NOT NULL DEFAULT 0,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_perm_code (perm_code)
) ENGINE=InnoDB COMMENT='商户权限点字典（系统级只读）';

CREATE TABLE admin_role_permission (
  id          BIGINT NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT NOT NULL COMMENT '租户',
  role_id     BIGINT NOT NULL,
  perm_id     BIGINT NOT NULL,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_role_perm (role_id, perm_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户角色-权限';

CREATE TABLE admin_user_role (
  id          BIGINT NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT NOT NULL COMMENT '租户',
  user_id     BIGINT NOT NULL,
  role_id     BIGINT NOT NULL,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_role (user_id, role_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='商户账号-角色';

CREATE TABLE admin_operation_log (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  user_id     BIGINT      NOT NULL,
  module      VARCHAR(32) NOT NULL,
  action      VARCHAR(64) NOT NULL,
  target_type VARCHAR(32)          DEFAULT NULL,
  target_id   BIGINT               DEFAULT NULL,
  before_json JSON                 DEFAULT NULL COMMENT '改前值（例：price 18000）',
  after_json  JSON                 DEFAULT NULL COMMENT '改后值（例：price 1800）',
  ip          VARCHAR(64)          DEFAULT NULL,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant_time (merchant_id, created_at),
  KEY idx_target (target_type, target_id)
) ENGINE=InnoDB COMMENT='商户级操作日志（只增不改，保留 180 天）';


-- =============================================================================
--  3. 门店与桌台
-- =============================================================================

CREATE TABLE shop (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT       NOT NULL COMMENT '租户',
  name           VARCHAR(128) NOT NULL COMMENT '门店名',
  type           TINYINT      NOT NULL DEFAULT 1 COMMENT '1直营 2加盟',
  contact_phone_enc VARBINARY(64)       DEFAULT NULL,
  province       VARCHAR(32)           DEFAULT NULL,
  city           VARCHAR(32)           DEFAULT NULL,
  address        VARCHAR(255)          DEFAULT NULL,
  business_status TINYINT     NOT NULL DEFAULT 1 COMMENT '1营业中 0打烊',
  status         TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  opened_at DATETIME(3) NULL,
  opened_source VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
  opened_reference VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
  archived_at DATETIME(3) NULL,
  archive_reason VARCHAR(500) NULL,
  archived_by BIGINT NULL,
  archived_reference VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
  resource_version BIGINT NOT NULL DEFAULT 0,
  KEY idx_shop_quota (merchant_id,archived_at,opened_at),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_merchant_status (merchant_id, status)
) ENGINE=InnoDB COMMENT='门店（一个商户可有多家）';

CREATE TABLE table_area (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  shop_id     BIGINT      NOT NULL,
  name        VARCHAR(64) NOT NULL COMMENT '如：大厅 / 包间 / 二楼',
  sort        INT         NOT NULL DEFAULT 0,
  status      TINYINT     NOT NULL DEFAULT 1,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_shop (shop_id, sort)
) ENGINE=InnoDB COMMENT='桌台区域';

CREATE TABLE dining_table (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  shop_id     BIGINT      NOT NULL,
  area_id     BIGINT               DEFAULT NULL,
  table_no    VARCHAR(32) NOT NULL COMMENT '桌号（如 A01）',
  seats       INT         NOT NULL DEFAULT 4 COMMENT '座位数',
  qr_token    VARCHAR(64) NOT NULL COMMENT '桌码随机串（对外只用这个，不暴露 id）',
  status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0空闲 1用餐中 2待清理 3停用',
  session_id  BIGINT               DEFAULT NULL COMMENT '当前占用会话 dining_session.id',
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_shop_table (merchant_id, shop_id, table_no),
  UNIQUE KEY uk_qr_token (qr_token),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_status (shop_id, status)
) ENGINE=InnoDB COMMENT='桌台';

CREATE TABLE business_hour (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  shop_id     BIGINT      NOT NULL,
  day_type    TINYINT     NOT NULL COMMENT '1-7 周一至周日；8 工作日；9 周末',
  open_time   CHAR(5)     NOT NULL COMMENT 'HH:mm',
  close_time  CHAR(5)     NOT NULL COMMENT 'HH:mm（跨夜时 < open_time，代码需判断）',
  status      TINYINT     NOT NULL DEFAULT 1,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_shop (shop_id)
) ENGINE=InnoDB COMMENT='营业时间';


-- =============================================================================
--  4. 菜品、规格与套餐
-- =============================================================================

CREATE TABLE dish_category (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  shop_id     BIGINT      NOT NULL,
  name        VARCHAR(64) NOT NULL,
  sort        INT         NOT NULL DEFAULT 0,
  status      TINYINT     NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_sort (shop_id, sort)
) ENGINE=InnoDB COMMENT='菜品分类';

-- 菜单是门店级（价格与售罄按门店），会员池是商户级
CREATE TABLE dish (
  id              BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id     BIGINT       NOT NULL COMMENT '租户',
  shop_id         BIGINT       NOT NULL COMMENT '门店（价格与售罄是门店级）',
  category_id     BIGINT                DEFAULT NULL,
  name            VARCHAR(128) NOT NULL,
  type            TINYINT      NOT NULL DEFAULT 1 COMMENT '1单品 2套餐',
  description     VARCHAR(500)          DEFAULT NULL,
  image_url       VARCHAR(500)          DEFAULT NULL,
  price           BIGINT       NOT NULL DEFAULT 0 COMMENT '售价（分）',
  vip_price       BIGINT                DEFAULT NULL COMMENT '会员价（分）；套餐必须为空（套餐不叠加会员价）',
  origin_price    BIGINT                DEFAULT NULL COMMENT '划线原价（分）',
  unit            VARCHAR(16)           DEFAULT '份',
  sort            INT          NOT NULL DEFAULT 0,
  status          TINYINT      NOT NULL DEFAULT 1 COMMENT '1上架 0下架',
  sold_out        TINYINT      NOT NULL DEFAULT 0 COMMENT '1售罄（每天高频操作，需同步 KDS 与 C 端置灰）',
  sold_out_at     DATETIME(3)           DEFAULT NULL,
  monthly_sales   INT          NOT NULL DEFAULT 0 COMMENT '月售（冗余，用于排序展示）',
  created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_category (shop_id, category_id, sort),
  KEY idx_shop_soldout (shop_id, status, sold_out)
) ENGINE=InnoDB COMMENT='菜品 / 套餐（type 区分）';

-- 规格：扁平化为「组 + 值 + 加价」，够用且好渲染
CREATE TABLE dish_spec (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  dish_id     BIGINT      NOT NULL,
  spec_group  VARCHAR(32) NOT NULL COMMENT '规格组，如：辣度 / 份量 / 加料',
  spec_value  VARCHAR(64) NOT NULL COMMENT '规格值，如：微辣 / 大份 / 加宽粉',
  price_delta BIGINT      NOT NULL DEFAULT 0 COMMENT '加价（分），可为 0',
  sort        INT         NOT NULL DEFAULT 0,
  status      TINYINT     NOT NULL DEFAULT 1,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_dish (dish_id, spec_group, sort)
) ENGINE=InnoDB COMMENT='菜品规格（组+值+加价）';

-- SKU：菜品的可售最小单位（无规格菜品也有且仅有一条 sku）
CREATE TABLE sku (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT       NOT NULL COMMENT '租户',
  dish_id        BIGINT       NOT NULL,
  spec_signature VARCHAR(255) NOT NULL DEFAULT '' COMMENT '规格组合指纹（规格值排序后拼接），无规格时为空串',
  sku_code       VARCHAR(64)           DEFAULT NULL COMMENT '内部编码 / 条码',
  price_delta    BIGINT       NOT NULL DEFAULT 0 COMMENT '相对 dish.price 的加价（分）',
  status         TINYINT      NOT NULL DEFAULT 1,
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_dish_signature (dish_id, spec_signature),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='SKU（菜品可售最小单位）';

-- 限量库存（按天）。全店估清用 dish.sold_out，精确限量用本表。
CREATE TABLE sku_stock (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  sku_id      BIGINT      NOT NULL,
  stock_date  DATE        NOT NULL COMMENT '库存归属日期',
  total_qty   INT         NOT NULL DEFAULT 0 COMMENT '当日总量',
  sold_qty    INT         NOT NULL DEFAULT 0 COMMENT '已售',
  version     INT         NOT NULL DEFAULT 0 COMMENT '乐观锁：UPDATE ... WHERE qty<sold AND version=?',
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_sku_date (sku_id, stock_date),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='SKU 日限量库存（乐观锁）';

-- 订单 SKU 日限量占用快照（v4.0.8，BUG-c7-04）：建单占用 sku_stock 时同步落行。
--   取消 / 退款的回补依据是这张快照而不是 order_item 现值 —— T08 改单（updateItems）
--   整删整插明细（可改数量、可换 SKU）而不动库存，按现值回补会与实际占用量脱钩
--   （改大数量 → 取消多补 → 当日超卖；换 SKU → 原 SKU 占用泄漏、新 SKU 凭空回补）。
--   v4.0.29：取消/可信退款累计登记 release_target_qty；独立恢复成功才推进 refunded_qty。
--   完成行保留；target-actual 是持久待回补量，始终恢复到原 stock_date。
CREATE TABLE order_sku_occupation (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  order_id     BIGINT      NOT NULL COMMENT '订单',
  sku_id       BIGINT      NOT NULL,
  stock_date   DATE        NOT NULL COMMENT '占用发生的库存归属日（下单日）',
  qty          INT         NOT NULL COMMENT '建单占用的份数',
  refunded_qty INT         NOT NULL DEFAULT 0 COMMENT '实际库存已回补累计量，含取消',
  release_target_qty INT   NOT NULL DEFAULT 0 COMMENT '业务要求释放累计量；与refunded_qty差额为待同步量',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  CONSTRAINT ck_occupation_release CHECK (qty >= 0 AND refunded_qty >= 0 AND refunded_qty <= qty AND release_target_qty >= 0 AND release_target_qty <= qty),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_order_sku (merchant_id, order_id, sku_id),
  KEY idx_sku_date (sku_id, stock_date)
) ENGINE=InnoDB COMMENT='订单 SKU 日限量占用快照（取消/退款回补依据，BUG-c7-04）';

-- 套餐构成：下单后必须按本表展开为子菜品推 KDS（只显示"双人套餐x1"厨师没法干活）
CREATE TABLE combo_item (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  combo_id    BIGINT      NOT NULL COMMENT '指向 dish.id（type=2）',
  dish_id     BIGINT      NOT NULL COMMENT '子菜品 dish.id',
  qty         INT         NOT NULL DEFAULT 1,
  replaceable TINYINT     NOT NULL DEFAULT 0 COMMENT '1可换同类',
  sort        INT         NOT NULL DEFAULT 0,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_combo_dish (combo_id, dish_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='套餐子菜品';


-- =============================================================================
--  5. 首页区块化（文档 9.5）—— 改推荐位不用发版
-- =============================================================================

CREATE TABLE home_block (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  shop_id     BIGINT      NOT NULL,
  type        TINYINT     NOT NULL COMMENT '1banner 2套餐轮播 3菜品推荐 4领券 5储值入口',
  title       VARCHAR(64)          DEFAULT NULL,
  sort        INT         NOT NULL DEFAULT 0,
  status      TINYINT     NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  start_at    DATETIME(3)          DEFAULT NULL COMMENT '定时上线（如午餐时段）',
  end_at      DATETIME(3)          DEFAULT NULL COMMENT '定时下线',
  config_json JSON                 DEFAULT NULL COMMENT '扩展配置，如轮播间隔秒数',
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_sort (shop_id, sort),
  KEY idx_online (shop_id, status, start_at, end_at)
) ENGINE=InnoDB COMMENT='首页区块（支持定时上下线）';

-- merchant_id 为冗余字段：租户拦截器统一注入，避免按 block_id 查询时漏租户条件
CREATE TABLE home_block_item (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户（冗余，供拦截器注入）',
  block_id    BIGINT      NOT NULL,
  ref_type    TINYINT     NOT NULL COMMENT '1菜品 2套餐 3券模板',
  ref_id      BIGINT      NOT NULL,
  sort        INT         NOT NULL DEFAULT 0,
  status      TINYINT     NOT NULL DEFAULT 1,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_block_sort (block_id, sort),
  KEY idx_ref (ref_type, ref_id)
) ENGINE=InnoDB COMMENT='首页区块内容项';


-- =============================================================================
--  6. 订单（核心）
-- =============================================================================

-- 开台会话（一桌一次用餐）
CREATE TABLE dining_session (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  shop_id      BIGINT      NOT NULL,
  table_id     BIGINT      NOT NULL,
  session_no   VARCHAR(32) NOT NULL COMMENT '会话号（对外）',
  people_count INT                  DEFAULT NULL COMMENT '人数',
  status       TINYINT     NOT NULL DEFAULT 1 COMMENT '1用餐中 2已结账 3已取消 4已并台',
  merged_to    BIGINT               DEFAULT NULL COMMENT '并台目标 session_id',
  total_amount BIGINT      NOT NULL DEFAULT 0 COMMENT '累计消费（分）',
  opened_by    BIGINT               DEFAULT NULL COMMENT 'admin_user.id',
  opened_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  closed_at    DATETIME(3)          DEFAULT NULL,
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_session_no (merchant_id, session_no),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_status (shop_id, status),
  KEY idx_table (table_id)
) ENGINE=InnoDB COMMENT='开台会话';

-- 订单。金额拆分必须齐全，否则组合支付退款做不到按比例分摊。
--   origin_amount     原价合计
--   discount_amount   优惠合计（会员价 + 券 + 付费卡 + 人工改价）
--   point_amount      积分抵现（≤20%，见第 6 章）
--   stored_principal  储值本金抵扣
--   stored_gift       储值赠送金抵扣
--   wxpay_amount      微信支付
--   pay_amount        顾客实付 = point + stored_principal + stored_gift + wxpay
CREATE TABLE `order` (
  id                     BIGINT       NOT NULL COMMENT '雪花ID（表名是保留字，所有 SQL 必须加反引号）',
  merchant_id            BIGINT       NOT NULL COMMENT '租户',
  shop_id                BIGINT       NOT NULL,
  session_id             BIGINT                DEFAULT NULL,
  table_id               BIGINT                DEFAULT NULL,
  member_id              BIGINT                DEFAULT NULL COMMENT '会员；NULL=非会员买单',
  order_no               VARCHAR(32)  NOT NULL COMMENT '订单号（对外唯一标识，禁止暴露自增 id）',
  status                 TINYINT      NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2制作中 3已完成 4已取消 5退款中 6已退款',
  origin_amount          BIGINT       NOT NULL DEFAULT 0 COMMENT '原价合计（分）',
  discount_amount        BIGINT       NOT NULL DEFAULT 0 COMMENT '优惠合计（分）',
  point_amount           BIGINT       NOT NULL DEFAULT 0 COMMENT '积分抵现（分）',
  stored_principal_amount BIGINT      NOT NULL DEFAULT 0 COMMENT '储值本金抵扣（分）',
  stored_gift_amount     BIGINT       NOT NULL DEFAULT 0 COMMENT '储值赠送金抵扣（分）',
  wxpay_amount           BIGINT       NOT NULL DEFAULT 0 COMMENT '微信支付（分）',
  cash_amount            BIGINT       NOT NULL DEFAULT 0 COMMENT '现金实收（分）' CHECK (cash_amount >= 0),
  pay_amount             BIGINT       NOT NULL DEFAULT 0 COMMENT '实付合计（分）= point + stored_p + stored_g + wxpay',
  coupon_no              VARCHAR(32)           DEFAULT NULL COMMENT '本单占用的券号（下单核销、取消释放、全额退款收回的依据，R08）',
  remark                 VARCHAR(500)          DEFAULT NULL,
  created_by             BIGINT                DEFAULT NULL COMMENT 'admin_user.id；NULL=顾客自助下单',
  created_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  paid_at                DATETIME(3)           DEFAULT NULL,
  completed_at           DATETIME(3)           DEFAULT NULL,
  canceled_at            DATETIME(3)           DEFAULT NULL,
  updated_at             DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  trading_snapshot_json JSON NULL,
  reward_snapshot_json JSON NULL COMMENT '原获赠积分规则与结果快照，历史NULL不回填猜测',
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_order_no (merchant_id, order_no),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_created (shop_id, created_at),
  KEY idx_member (merchant_id, member_id, created_at),
  KEY idx_session (session_id)
) ENGINE=InnoDB COMMENT='订单';

-- 订单明细。套餐：父行 is_combo=1，子行 parent_item_id 指向父行（用于 KDS 展开与退菜）
CREATE TABLE order_item (
  id                 BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id        BIGINT       NOT NULL COMMENT '租户',
  order_id           BIGINT       NOT NULL,
  parent_item_id     BIGINT                DEFAULT NULL COMMENT '套餐父行；NULL=普通行或套餐父行本身',
  dish_id            BIGINT       NOT NULL,
  sku_id             BIGINT                DEFAULT NULL,
  is_combo           TINYINT      NOT NULL DEFAULT 0 COMMENT '1套餐父行',
  dish_name_snapshot VARCHAR(128) NOT NULL COMMENT '菜品名快照（改名不影响历史单）',
  spec_snapshot_json JSON                  DEFAULT NULL COMMENT '规格快照',
  unit_price         BIGINT       NOT NULL DEFAULT 0 COMMENT '单价（分，含规格加价）',
  qty                INT          NOT NULL DEFAULT 1,
  origin_amount      BIGINT       NOT NULL DEFAULT 0 COMMENT '原价小计（分）',
  discount_amount    BIGINT       NOT NULL DEFAULT 0 COMMENT '优惠小计（分）',
  payable_amount     BIGINT       NOT NULL DEFAULT 0 COMMENT '应付小计（分）',
  refund_qty         INT          NOT NULL DEFAULT 0 COMMENT '已退数量',
  refunded_amount    BIGINT       NOT NULL DEFAULT 0 COMMENT '已退金额（分，累计份额法：最后一笔自动补齐尾差）',
  status             TINYINT      NOT NULL DEFAULT 1 COMMENT '1有效 2已全部退款',
  sort               INT          NOT NULL DEFAULT 0,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_order (order_id, sort),
  KEY idx_parent (parent_item_id)
) ENGINE=InnoDB COMMENT='订单明细（套餐拆行）';

-- 优惠明细：逐项记录来源 —— 这是退款能算对的唯一依据
CREATE TABLE order_discount (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  order_id       BIGINT      NOT NULL,
  order_item_id  BIGINT               DEFAULT NULL COMMENT 'NULL=整单级优惠',
  source_type    TINYINT     NOT NULL COMMENT '1会员价 2优惠券 3付费卡权益 4人工改价',
  source_id      BIGINT               DEFAULT NULL COMMENT '券实例ID / 卡ID / 规则ID',
  source_name    VARCHAR(128)         DEFAULT NULL COMMENT '来源名称快照',
  discount_amount BIGINT     NOT NULL DEFAULT 0 COMMENT '优惠金额（分）',
  created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_order (order_id),
  KEY idx_item (order_item_id)
) ENGINE=InnoDB COMMENT='订单优惠明细（退款按比例分摊的依据）';

-- 支付明细：按渠道拆分 —— 组合支付退款只能靠这张表算比例
CREATE TABLE order_payment (
  id               BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT      NOT NULL COMMENT '租户',
  order_id         BIGINT      NOT NULL,
  pay_channel      TINYINT     NOT NULL COMMENT '1微信支付 2储值本金 3储值赠送金 4积分 5现金',
  amount           BIGINT      NOT NULL DEFAULT 0 COMMENT '本渠道金额（分）',
  refunded_amount  BIGINT      NOT NULL DEFAULT 0 COMMENT '本渠道已退（分）',
  status           TINYINT     NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2部分退款 3已退款',
  trade_no         VARCHAR(64)          DEFAULT NULL COMMENT '渠道交易号（微信 transaction_id）',
  paid_at          DATETIME(3)          DEFAULT NULL,
  created_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_channel (order_id, pay_channel),
  KEY idx_merchant (merchant_id),
  KEY idx_trade (trade_no)
) ENGINE=InnoDB COMMENT='订单支付明细（按渠道拆分）';


-- =============================================================================
--  7. 支付（文档 8.4：多商户号，钱直接进商户自己的商户号）
-- =============================================================================

CREATE TABLE payment_order (
  id               BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT      NOT NULL COMMENT '租户',
  order_no         VARCHAR(32) NOT NULL COMMENT '业务订单号 order.order_no',
  payment_no       VARCHAR(32) NOT NULL COMMENT '我方支付单号（对外）',
  mch_id           VARCHAR(32) NOT NULL COMMENT '冗余：实际收款的商户号（溯源）',
  appid            VARCHAR(64) NOT NULL COMMENT '冗余：发起支付的小程序 appid',
  wx_transaction_id VARCHAR(64)         DEFAULT NULL COMMENT '微信支付订单号',
  amount           BIGINT      NOT NULL DEFAULT 0 COMMENT '应付（分）',
  status           TINYINT     NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2已关闭 3退款中 4已退款',
  pay_type         TINYINT     NOT NULL DEFAULT 1 COMMENT '1JSAPI',
  expire_at        DATETIME(3)          DEFAULT NULL COMMENT '支付超时（组合支付冻结 15 分钟，见 5.3.3）',
  notify_at        DATETIME(3)          DEFAULT NULL,
  created_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_order (merchant_id, order_no),
  UNIQUE KEY uk_payment_no (payment_no),
  KEY idx_merchant (merchant_id),
  KEY idx_transaction (wx_transaction_id)
) ENGINE=InnoDB COMMENT='支付单（按商户自己的商户号发起）';

-- 退款：钱从商户自己的商户号出，平台不垫资
CREATE TABLE refund_order (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  order_no       VARCHAR(32) NOT NULL,
  refund_no      VARCHAR(32) NOT NULL COMMENT '我方退款单号（对外）',
  payment_no     VARCHAR(32) NOT NULL,
  wx_refund_id   VARCHAR(64)          DEFAULT NULL,
  channel_status VARCHAR(24) NULL,
  channel_result_json JSON NULL,
  channel_confirmed_at DATETIME(3) NULL,
  refund_amount  BIGINT      NOT NULL DEFAULT 0 COMMENT '退款总额（分）',
  wxpay_amount   BIGINT      NOT NULL DEFAULT 0 COMMENT '其中退到微信（分）',
  cash_amount    BIGINT      NOT NULL DEFAULT 0 COMMENT '其中人工确认退现金（分）' CHECK (cash_amount >= 0),
  stored_principal_amount BIGINT NOT NULL DEFAULT 0 COMMENT '其中退到储值本金（分）',
  stored_gift_amount      BIGINT NOT NULL DEFAULT 0 COMMENT '其中退到赠送金（分，通常=0）',
  point_amount   BIGINT      NOT NULL DEFAULT 0 COMMENT '其中退积分',
  point_back     BIGINT      NOT NULL DEFAULT 0 COMMENT '实际回补积分数（累计差额法防取整残留）',
  point_earn_back BIGINT     NOT NULL DEFAULT 0 COMMENT '实际收回的消费获得积分（REC-01：按赚取基数退款比例+累计差额法；余额不足按余额封顶记短收）',
  point_earn_due BIGINT NULL COMMENT '本次应收，含已结算短收；未知/历史豁免为NULL',
  point_recovery_state VARCHAR(24) NULL,
  point_recovery_json JSON NULL COMMENT '原奖励证据或豁免决定，不含密钥',
  growth_back    INT         NOT NULL DEFAULT 0 COMMENT '实际冲回成长值（累计差额法防取整残留）',
  reason         VARCHAR(255)         DEFAULT NULL,
  status         TINYINT     NOT NULL DEFAULT 0 COMMENT '0处理中 1成功 2失败',
  operator_id    BIGINT               DEFAULT NULL COMMENT 'admin_user.id',
  fail_reason    VARCHAR(255)         DEFAULT NULL,
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  refunded_at    DATETIME(3)          DEFAULT NULL,
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  operation_namespace VARCHAR(64) NULL,
  idempotency_key_hash CHAR(64) NULL,
  actor_type VARCHAR(32) NULL,
  actor_id BIGINT NULL,
  request_hash CHAR(64) NULL,
  request_snapshot JSON NULL,
  plan_version INT NOT NULL DEFAULT 1,
  execution_phase VARCHAR(32) NOT NULL DEFAULT 'LEGACY',
  started_at DATETIME(3) NULL,
  confirmed_cash_amount BIGINT NULL,
  confirmed_by BIGINT NULL,
  confirmed_at DATETIME(3) NULL,
  completion_result JSON NULL,
  source_kitchen_item_id BIGINT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_refund_no (merchant_id, refund_no),
  UNIQUE KEY uk_refund_binding (merchant_id,operation_namespace,idempotency_key_hash),
  KEY idx_refund_actor_phase (merchant_id,actor_type,actor_id,status,execution_phase,created_at,id),
  KEY idx_refund_order_phase (merchant_id,order_no,status,execution_phase),
  KEY idx_merchant (merchant_id),
  KEY idx_order (merchant_id, order_no),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB COMMENT='退款单（组合支付按比例分摊）';

-- 退款行快照：失败冲正按它精确恢复 order_item 的已退数量/金额（R13）。
-- 没有它，冲正只能整单盲回滚，行状态对不上账。
CREATE TABLE refund_order_item (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  refund_no      VARCHAR(32) NOT NULL,
  order_item_id  BIGINT      NOT NULL,
  qty            INT         NOT NULL DEFAULT 0 COMMENT '本笔退的份数',
  amount         BIGINT      NOT NULL DEFAULT 0 COMMENT '本笔退的金额（分）',
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_refund_item (merchant_id, refund_no, order_item_id),
  KEY idx_order_item (order_item_id)
) ENGINE=InnoDB COMMENT='退款行快照（冲正依据）';

-- 回调日志：解密失败时 merchant_id 可能为 NULL，这是唯一的排查线索
CREATE TABLE wxpay_notify_log (
  id               BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT                DEFAULT NULL COMMENT '解密成功回填；失败时为空',
  notify_token     VARCHAR(64)           DEFAULT NULL COMMENT '回调路由令牌，兼容直连与服务商通道',
  notify_type      TINYINT      NOT NULL COMMENT '1支付回调 2退款回调',
  event_type       VARCHAR(64)           DEFAULT NULL COMMENT 'TRANSACTION.SUCCESS 等',
  resource_id      VARCHAR(64)           DEFAULT NULL,
  raw_body         JSON         NOT NULL COMMENT '原始报文（幂等与排查用）',
  decrypt_status   TINYINT      NOT NULL DEFAULT 0 COMMENT '1解密成功 0解密失败',
  process_status   TINYINT      NOT NULL DEFAULT 0 COMMENT '0未处理 1已处理 2处理失败 3重复忽略',
  error_msg        VARCHAR(500)          DEFAULT NULL,
  received_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  biz_order_no VARCHAR(64) NULL,
  payment_no VARCHAR(64) NULL,
  wx_transaction_id VARCHAR(64) NULL,
  verified_amount BIGINT NULL,
  exception_code VARCHAR(64) NULL,
  PRIMARY KEY (id),
  KEY idx_notify_biz_exception (merchant_id,biz_order_no,exception_code,received_at,id),
  KEY idx_token (notify_token),
  KEY idx_merchant_time (merchant_id, received_at),
  KEY idx_status (process_status, received_at)
) ENGINE=InnoDB COMMENT='微信支付回调日志（解密失败时靠它排查）';


-- =============================================================================
--  8. 会员与成长值
-- =============================================================================

-- 会员池是商户级，不带 shop_id；register_shop_id 只记来源，不用于隔离。
CREATE TABLE member (
  id              BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id     BIGINT      NOT NULL COMMENT '租户（会员池是商户级）',
  openid          VARCHAR(64) NOT NULL COMMENT '商户小程序下的 openid',
  unionid         VARCHAR(64)          DEFAULT NULL COMMENT '需绑定开放平台才有，多商家下几乎用不上',
  phone_enc       VARBINARY(64)        DEFAULT NULL COMMENT '手机号（加密）',
  nickname        VARCHAR(128)         DEFAULT NULL,
  avatar_url      VARCHAR(500)         DEFAULT NULL,
  birthday        DATE                 DEFAULT NULL,
  level           TINYINT     NOT NULL DEFAULT 1 COMMENT '等级快照（展示用；权威在 member_growth）',
  register_shop_id BIGINT              DEFAULT NULL COMMENT '注册来源门店（不用于隔离）',
  level_expire_at DATETIME(3)          DEFAULT NULL COMMENT '等级有效期（可做年度降级）',
  status          TINYINT     NOT NULL DEFAULT 1 COMMENT '1正常 0冻结',
  token_version   INT         NOT NULL DEFAULT 0 COMMENT '令牌版本：冻结/退出时 +1，旧 JWT 立即失效',
  created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_openid (merchant_id, openid),
  KEY idx_merchant (merchant_id),
  KEY idx_merchant_level (merchant_id, level)
) ENGINE=InnoDB COMMENT='会员（商户级会员池，跨店通用）';

CREATE TABLE member_level_config (
  id               BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT      NOT NULL COMMENT '租户',
  level            TINYINT     NOT NULL COMMENT '等级 1..N',
  name             VARCHAR(64) NOT NULL COMMENT '如：普通 / 银卡 / 金卡',
  growth_threshold INT         NOT NULL DEFAULT 0 COMMENT '升级所需累计成长值',
  discount_percent INT         NOT NULL DEFAULT 100 COMMENT '整单折扣 100=不打折 95=95折；优先用菜品会员价',
  point_rate       INT         NOT NULL DEFAULT 100 COMMENT '积分倍率 100=1倍 150=1.5倍',
  icon_url         VARCHAR(500)         DEFAULT NULL,
  description      VARCHAR(255)         DEFAULT NULL,
  status           TINYINT     NOT NULL DEFAULT 1,
  created_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_level (merchant_id, level),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='会员等级配置（可配）';

-- 成长值权威账户（修正 A：不冗余在 member 表）
CREATE TABLE member_growth (
  id           BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT      NOT NULL COMMENT '租户',
  member_id    BIGINT      NOT NULL,
  growth_value INT         NOT NULL DEFAULT 0 COMMENT '当前等级内成长值',
  growth_total INT         NOT NULL DEFAULT 0 COMMENT '累计成长值（判等级用，只增不减）',
  level        TINYINT     NOT NULL DEFAULT 1,
  version      INT         NOT NULL DEFAULT 0 COMMENT '乐观锁',
  created_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_member (merchant_id, member_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='成长值账户（权威，带乐观锁）';

-- 成长值流水：等级只由它判定，永不消费、永不兑换
CREATE TABLE growth_flow (
  id            BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id   BIGINT      NOT NULL COMMENT '租户',
  member_id     BIGINT      NOT NULL,
  biz_no        VARCHAR(64) NOT NULL COMMENT '业务单号（订单号/退款号）',
  biz_type      TINYINT     NOT NULL COMMENT '1消费 2退款冲正 3人工调整 4升级清零',
  growth        INT         NOT NULL COMMENT '增减值（正/负）',
  before_value  INT         NOT NULL,
  after_value   INT         NOT NULL,
  idempotent_key VARCHAR(64) NOT NULL COMMENT '幂等键（biz_type:biz_no:seq）',
  remark        VARCHAR(255)         DEFAULT NULL,
  operator_id   BIGINT               DEFAULT NULL COMMENT 'admin_user.id（v4.0.2 补：人工调整必须能追到人）',
  created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_member_time (member_id, created_at)
) ENGINE=InnoDB COMMENT='成长值流水（只判等级，不可消费）';


-- =============================================================================
--  9. 账务：储值 与 积分（四类资产永不交叉兑换）
-- =============================================================================

-- 储值是真金白银：本金可退，赠送金不退。
-- 冻结拆成本金/赠送金两份（修正 B），否则组合支付退款无法分别退回。
CREATE TABLE stored_account (
  id               BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT      NOT NULL COMMENT '租户',
  member_id        BIGINT      NOT NULL,
  balance          BIGINT      NOT NULL DEFAULT 0 COMMENT '本金余额（分）',
  gift_balance     BIGINT      NOT NULL DEFAULT 0 COMMENT '赠送金余额（分）',
  frozen_principal BIGINT      NOT NULL DEFAULT 0 COMMENT '冻结本金（分，组合支付中）',
  frozen_gift      BIGINT      NOT NULL DEFAULT 0 COMMENT '冻结赠送金（分）',
  total_recharge   BIGINT      NOT NULL DEFAULT 0 COMMENT '累计充值本金（分）',
  version          INT         NOT NULL DEFAULT 0 COMMENT '乐观锁 + SELECT FOR UPDATE 双保险',
  status           TINYINT     NOT NULL DEFAULT 1 COMMENT '1正常 0冻结',
  created_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_member (merchant_id, member_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='储值账户（本金与赠送金分离）';

-- 日结对账铁律：SUM(amount) 按 (merchant_id, member_id, account_type) 分组必须等于余额
CREATE TABLE stored_flow (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  member_id      BIGINT      NOT NULL,
  biz_no         VARCHAR(64) NOT NULL COMMENT '业务单号',
  biz_type       TINYINT     NOT NULL COMMENT '1充值 2消费 3退款 4冻结 5解冻 6人工调整 7过期',
  account_type   TINYINT     NOT NULL COMMENT '1本金 2赠送金',
  amount         BIGINT      NOT NULL COMMENT '变动（分，正负）',
  before_balance BIGINT      NOT NULL,
  after_balance  BIGINT      NOT NULL,
  idempotent_key VARCHAR(64) NOT NULL COMMENT '幂等键，唯一索引兜底',
  operator_id    BIGINT               DEFAULT NULL COMMENT 'admin_user.id；自助充值为空',
  remark         VARCHAR(255)         DEFAULT NULL,
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_member_time (merchant_id, member_id, created_at),
  KEY idx_biz (merchant_id, biz_no)
) ENGINE=InnoDB COMMENT='储值流水（日结总分校验的基准）';

-- 积分是商家负债：可抵现（≤20%），不可换储值、不可换成长值
CREATE TABLE point_account (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  member_id   BIGINT      NOT NULL,
  balance     BIGINT      NOT NULL DEFAULT 0 COMMENT '可用积分',
  total_earn  BIGINT      NOT NULL DEFAULT 0 COMMENT '累计获得',
  total_used  BIGINT      NOT NULL DEFAULT 0 COMMENT '累计使用',
  version     INT         NOT NULL DEFAULT 0 COMMENT '乐观锁',
  status      TINYINT     NOT NULL DEFAULT 1,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_member (merchant_id, member_id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='积分账户（商家负债）';

CREATE TABLE point_flow (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  member_id      BIGINT      NOT NULL,
  biz_no         VARCHAR(64) NOT NULL,
  biz_type       TINYINT     NOT NULL COMMENT '1消费获得 2抵现使用 3退款冲正 4人工调整 5过期',
  amount         BIGINT      NOT NULL COMMENT '变动（正负）',
  before_balance BIGINT      NOT NULL,
  after_balance  BIGINT      NOT NULL,
  expire_at      DATETIME(3)          DEFAULT NULL COMMENT '本批积分过期时间（先进先出用）',
  idempotent_key VARCHAR(64) NOT NULL,
  remark         VARCHAR(255)         DEFAULT NULL,
  operator_id    BIGINT               DEFAULT NULL COMMENT 'admin_user.id（v4.0.2 补：人工调整必须能追到人）',
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_member_time (merchant_id, member_id, created_at),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='积分流水（积分是商家负债，变动必须可追溯）';


-- =============================================================================
--  10. 营销：券 / 付费卡 / 规则
-- =============================================================================

CREATE TABLE coupon_template (
  id               BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id      BIGINT       NOT NULL COMMENT '租户',
  name             VARCHAR(128) NOT NULL,
  type             TINYINT      NOT NULL COMMENT '1折扣券 2代金券 3兑换券',
  face_value       BIGINT       NOT NULL DEFAULT 0 COMMENT '面额（分）；折扣券时存折扣百分比如 85',
  threshold_amount BIGINT       NOT NULL DEFAULT 0 COMMENT '使用门槛（分），0=无门槛',
  max_discount     BIGINT                DEFAULT NULL COMMENT '折扣券封顶（分）',
  scope_type       TINYINT      NOT NULL DEFAULT 1 COMMENT '1全部 2指定菜品 3指定分类 4指定菜品除外',
  scope_ids_json   JSON                  DEFAULT NULL COMMENT '作用范围 ID 列表',
  exclude_combo    TINYINT      NOT NULL DEFAULT 1 COMMENT '1套餐不可用券（第 6 章互斥规则）',
  valid_type       TINYINT      NOT NULL DEFAULT 1 COMMENT '1固定区间 2领取后 N 天',
  valid_days       INT                   DEFAULT NULL COMMENT 'valid_type=2 时的天数',
  start_at         DATETIME(3)           DEFAULT NULL,
  end_at           DATETIME(3)           DEFAULT NULL,
  receive_limit    INT          NOT NULL DEFAULT 1 COMMENT '每人限领',
  total_quantity   INT          NOT NULL DEFAULT 0 COMMENT '发放总量，0=不限',
  issued_quantity  INT          NOT NULL DEFAULT 0 COMMENT '已发放',
  stackable        TINYINT      NOT NULL DEFAULT 0 COMMENT '1可叠加（默认不可叠加，最多用 1 张）',
  status           TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_merchant_status (merchant_id, status)
) ENGINE=InnoDB COMMENT='优惠券模板';

CREATE TABLE coupon_instance (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  template_id    BIGINT      NOT NULL,
  coupon_no      VARCHAR(32) NOT NULL COMMENT '券码（对外）',
  member_id      BIGINT      NOT NULL,
  status         TINYINT     NOT NULL DEFAULT 0 COMMENT '0未使用 1已使用 2已过期 3已作废',
  obtained_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  expire_at      DATETIME(3) NOT NULL COMMENT '过期时间（valid_type 折算后的确定值）',
  used_at        DATETIME(3)          DEFAULT NULL,
  used_order_no  VARCHAR(32)          DEFAULT NULL,
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_coupon_no (merchant_id, coupon_no),
  KEY idx_merchant (merchant_id),
  KEY idx_member_status (merchant_id, member_id, status),
  KEY idx_expire (expire_at, status)
) ENGINE=InnoDB COMMENT='券实例';

CREATE TABLE coupon_use_record (
  id              BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id     BIGINT      NOT NULL COMMENT '租户',
  coupon_no       VARCHAR(32) NOT NULL,
  order_no        VARCHAR(32) NOT NULL,
  discount_amount BIGINT      NOT NULL DEFAULT 0 COMMENT '实际抵扣（分）',
  used_at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_order (merchant_id, order_no),
  KEY idx_coupon (coupon_no)
) ENGINE=InnoDB COMMENT='券使用记录';

CREATE TABLE coupon_package (
  id           BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT       NOT NULL COMMENT '租户',
  name         VARCHAR(128) NOT NULL COMMENT '券包名称',
  items_json   JSON         NOT NULL COMMENT '[{template_id, qty}]',
  price_amount BIGINT       NOT NULL DEFAULT 0 COMMENT '券包售价（分）；0=免费领取包',
  status       TINYINT      NOT NULL DEFAULT 1,
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='券包';

CREATE TABLE paid_card_product (
  id           BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id  BIGINT       NOT NULL COMMENT '租户',
  name         VARCHAR(128) NOT NULL COMMENT '如：99 元月卡',
  price_amount BIGINT       NOT NULL DEFAULT 0 COMMENT '售价（分）',
  valid_days   INT          NOT NULL DEFAULT 30 COMMENT '有效天数',
  benefits_json JSON        NOT NULL COMMENT '权益：{discount_percent, monthly_coupons:[{template_id,qty}]}',
  status       TINYINT      NOT NULL DEFAULT 1,
  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='付费会员卡产品';

CREATE TABLE paid_card_order (
  id          BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id BIGINT      NOT NULL COMMENT '租户',
  member_id   BIGINT      NOT NULL,
  product_id  BIGINT      NOT NULL,
  order_no    VARCHAR(32) NOT NULL,
  pay_amount  BIGINT      NOT NULL DEFAULT 0 COMMENT '实付（分）',
  status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2已关闭 3已退款',
  paid_at     DATETIME(3)          DEFAULT NULL,
  created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_order_no (merchant_id, order_no),
  KEY idx_merchant (merchant_id),
  KEY idx_member (merchant_id, member_id)
) ENGINE=InnoDB COMMENT='付费卡购买订单';

CREATE TABLE member_paid_card (
  id                  BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id         BIGINT      NOT NULL COMMENT '租户',
  member_id           BIGINT      NOT NULL,
  product_id          BIGINT      NOT NULL,
  card_no             VARCHAR(32) NOT NULL COMMENT '卡号（对外）',
  start_at            DATETIME(3) NOT NULL,
  end_at              DATETIME(3) NOT NULL,
  status              TINYINT     NOT NULL DEFAULT 1 COMMENT '1有效 0已过期 2已退款作废',
  used_count          INT         NOT NULL DEFAULT 0,
  benefits_remain_json JSON                DEFAULT NULL COMMENT '剩余权益快照',
  created_at          DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_card_no (merchant_id, card_no),
  KEY idx_merchant (merchant_id),
  KEY idx_member_status (merchant_id, member_id, status),
  KEY idx_end (end_at, status)
) ENGINE=InnoDB COMMENT='会员持有的付费卡';

-- 积分规则。策略 A：储值支付部分不计积分（base_type 决定基数）
CREATE TABLE point_rule_config (
  id                 BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id        BIGINT      NOT NULL COMMENT '租户',
  base_type          TINYINT     NOT NULL DEFAULT 1 COMMENT '1按实付现金部分（排除储值） 2按订单实付总额',
  point_per_yuan     INT         NOT NULL DEFAULT 1 COMMENT '每 1 元得多少积分',
  max_deduct_percent INT         NOT NULL DEFAULT 20 COMMENT '积分抵现上限百分比（≤20）',
  point_value        INT         NOT NULL DEFAULT 1 COMMENT '1 积分抵多少分钱',
  status             TINYINT     NOT NULL DEFAULT 1,
  created_at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='积分规则（策略A：储值支付部分不计积分）';

CREATE TABLE stored_recharge_plan (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  name           VARCHAR(64) NOT NULL COMMENT '如：充 300 送 50',
  recharge_amount BIGINT     NOT NULL DEFAULT 0 COMMENT '充值本金（分）',
  gift_amount     BIGINT     NOT NULL DEFAULT 0 COMMENT '赠送金（分，不可退）',
  sort            INT        NOT NULL DEFAULT 0,
  status          TINYINT    NOT NULL DEFAULT 1,
  created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_merchant_sort (merchant_id, sort)
) ENGINE=InnoDB COMMENT='储值充值档位（赠送金规则必须明示）';

-- 充值单：本金/赠送金落快照（档位随时可改，入账只认快照）；
-- recharge_no 同时作为 payment_order.order_no（RC 前缀），微信回调靠它分发到储值入账。
-- refunded_amount 是 FIFO 退款的账本：剩余可退额 = recharge_amount - refunded_amount。
CREATE TABLE stored_recharge_order (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  recharge_no    VARCHAR(32) NOT NULL COMMENT '充值单号（对外，RC前缀，= payment_order.order_no）',
  member_id      BIGINT      NOT NULL,
  plan_id        BIGINT      NOT NULL COMMENT '档位快照来源',
  plan_name      VARCHAR(64) NOT NULL COMMENT '档位名快照（档位可被改，入账以快照为准）',
  recharge_amount BIGINT     NOT NULL DEFAULT 0 COMMENT '本金（分，即微信支付金额）',
  gift_amount    BIGINT      NOT NULL DEFAULT 0 COMMENT '赠送金（分，到账但不参与支付金额）',
  payment_no     VARCHAR(32)          DEFAULT NULL COMMENT '我方支付单号',
  wx_transaction_id VARCHAR(64)       DEFAULT NULL,
  status         TINYINT     NOT NULL DEFAULT 0 COMMENT '0待支付 1已入账 2已关闭',
  refunded_amount BIGINT     NOT NULL DEFAULT 0 COMMENT '该充值单累计已退本金（分）',
  expire_at      DATETIME(3)          DEFAULT NULL COMMENT '支付超时（复用 payment_order 15 分钟机制）',
  paid_at        DATETIME(3)          DEFAULT NULL COMMENT '入账时间（= 支付成功时间，退款时限从这起算）',
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_recharge_no (merchant_id, recharge_no),
  UNIQUE KEY uk_payment_no (payment_no),
  KEY idx_merchant (merchant_id),
  KEY idx_member_time (merchant_id, member_id, created_at)
) ENGINE=InnoDB COMMENT='储值充值单（本金/赠送金快照，回调入账依据）';

-- 储值余额退款单：全系统唯一「会员侧主动把钱付出去」的资金路径。
-- 仅本金可退；按 FIFO 对原充值单部分退款、原路退回；微信渠道时限 = 充值支付成功后 1 年。
CREATE TABLE stored_refund_order (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id    BIGINT      NOT NULL COMMENT '租户',
  refund_no      VARCHAR(32) NOT NULL COMMENT '储值退款单号（对外）',
  member_id      BIGINT      NOT NULL,
  refund_amount  BIGINT      NOT NULL DEFAULT 0 COMMENT '退款本金（分，赠送金不退）',
  reason         VARCHAR(255)         DEFAULT NULL,
  status         TINYINT     NOT NULL DEFAULT 0 COMMENT '0处理中 1成功 2失败',
  wx_refund_ids  VARCHAR(512)         DEFAULT NULL COMMENT '各充值单段退款的微信退款单号，分号分隔',
  operator_id    BIGINT               DEFAULT NULL COMMENT 'admin_user.id（商户端受理时记录，v4.0.3）',
  fail_reason    VARCHAR(255)         DEFAULT NULL,
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  refunded_at    DATETIME(3)          DEFAULT NULL,
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_refund_no (merchant_id, refund_no),
  KEY idx_merchant (merchant_id),
  KEY idx_member_time (merchant_id, member_id, created_at)
) ENGINE=InnoDB COMMENT='储值余额退款单（仅本金，FIFO 对原充值单部分退款）';

-- 储值退款 FIFO 拆段（v4.0.4）：受理时定型，每段对应一笔原充值单的原路部分退款。
-- 三段式受理（受理事务先扣本金并落段，外部微信按段受理，完成事务回写充值单账本）的
-- 重试与失败冲正都按段精确对账 —— 没有段账本，卡壳重试不知道该对哪笔充值单重发，
-- 失败冲正也无法回退该充值单的可退额（会永久低估）。
CREATE TABLE stored_refund_segment (
  id            BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id   BIGINT       NOT NULL COMMENT '租户',
  refund_no     VARCHAR(32)  NOT NULL COMMENT '所属储值退款单（stored_refund_order.refund_no）',
  member_id     BIGINT       NOT NULL COMMENT '会员（冗余，按会员查处理中预占用）',
  seq           TINYINT      NOT NULL COMMENT '段序（1 起，对应微信 out_refund_no 的 -N 后缀）',
  recharge_no   VARCHAR(32)  NOT NULL COMMENT '本段对应的原充值单号（FIFO 顺序）',
  amount        BIGINT       NOT NULL COMMENT '本段退款本金（分）',
  wx_refund_id  VARCHAR(64)           DEFAULT NULL COMMENT '微信退款单号（受理凭证；未受理为 NULL）',
  status TINYINT NULL COMMENT '0处理中 1可信成功且已入账 2关闭；NULL历史未核对',
  channel_status VARCHAR(24) NULL,
  channel_result_json JSON NULL,
  channel_confirmed_at DATETIME(3) NULL,
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_refund_seg (merchant_id, refund_no, seq),
  KEY idx_merchant (merchant_id),
  KEY idx_member_recharge (merchant_id, member_id, recharge_no)
) ENGINE=InnoDB COMMENT='储值退款 FIFO 拆段（卡壳重试与失败冲正的段级账本）';


-- =============================================================================
--  11. 后厨 KDS
-- =============================================================================

CREATE TABLE kitchen_order (
  id                BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id       BIGINT      NOT NULL COMMENT '租户',
  shop_id           BIGINT      NOT NULL,
  order_id          BIGINT      NOT NULL,
  kitchen_no        VARCHAR(32) NOT NULL COMMENT '厨房单号（对外）',
  session_id        BIGINT               DEFAULT NULL,
  table_no_snapshot VARCHAR(32)          DEFAULT NULL COMMENT '桌号快照',
  status            TINYINT     NOT NULL DEFAULT 0 COMMENT '0待接单 1制作中 2已完成 3已取消',
  cancel_source     TINYINT     NOT NULL DEFAULT 0 COMMENT '取消来源 0历史无标记 1退款自动 2人工（K09）',
  cancel_reason     TINYINT              DEFAULT NULL COMMENT '人工取消原因 1重复推票 2测试联调单 3其他',
  cancel_remark     VARCHAR(200)         DEFAULT NULL COMMENT '人工取消备注（原因=3 时必填）',
  cancelled_by      BIGINT               DEFAULT NULL COMMENT 'admin_user.id，人工取消必填',
  cancelled_at      DATETIME(3)          DEFAULT NULL,
  priority          TINYINT     NOT NULL DEFAULT 0 COMMENT '0普通 1加急',
  created_at        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  accepted_at       DATETIME(3)          DEFAULT NULL,
  finished_at       DATETIME(3)          DEFAULT NULL,
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_kitchen_no (merchant_id, kitchen_no),
  KEY idx_merchant (merchant_id),
  KEY idx_shop_status (shop_id, status, created_at),
  KEY idx_order (order_id)
) ENGINE=InnoDB COMMENT='厨房单';

-- 套餐必须在这里展开成子菜品（from_combo=1），与 order_item 通过 order_item_id 关联，
-- 退菜也按本表维度划菜。
CREATE TABLE kitchen_order_item (
  id                 BIGINT       NOT NULL COMMENT '雪花ID',
  merchant_id        BIGINT       NOT NULL COMMENT '租户',
  kitchen_order_id   BIGINT       NOT NULL,
  order_item_id      BIGINT       NOT NULL COMMENT '关联订单明细（退款划菜用）',
  dish_id            BIGINT       NOT NULL,
  dish_name          VARCHAR(128) NOT NULL COMMENT '菜名快照',
  spec_snapshot_json JSON                  DEFAULT NULL,
  qty                INT          NOT NULL DEFAULT 1,
  refunded_qty       INT          NOT NULL DEFAULT 0,
  from_combo         TINYINT      NOT NULL DEFAULT 0 COMMENT '1由套餐展开而来',
  status             TINYINT      NOT NULL DEFAULT 0 COMMENT '0待制作 1制作中 2已出品 3已退菜',
  sort               INT          NOT NULL DEFAULT 0,
  created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  finished_at        DATETIME(3)           DEFAULT NULL,
  updated_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_merchant (merchant_id),
  KEY idx_kitchen (kitchen_order_id, sort),
  KEY idx_order_item (order_item_id)
) ENGINE=InnoDB COMMENT='厨房单明细（套餐在此展开为子菜品）';


-- =============================================================================
--  12. 基础设施（幂等 / 本地消息 / 日结对账）
-- =============================================================================

-- 幂等：支付回调、发券、发积分、发成长值必须带幂等键，唯一索引是最后一道防线
CREATE TABLE idempotent_record (
  id             BIGINT      NOT NULL COMMENT '雪花ID',
  idempotent_key VARCHAR(128) NOT NULL COMMENT '幂等键，建议 {merchantId}:{bizType}:{bizKey}',
  merchant_id    BIGINT      NOT NULL COMMENT '租户；平台级（跨商户）操作填 0，不允许 NULL',
  biz_type       VARCHAR(64) NOT NULL COMMENT 'pay_notify / issue_coupon / add_point',
  result_json    JSON                 DEFAULT NULL COMMENT '首次执行结果，重复请求直接返回',
  request_hash   VARCHAR(64)          NOT NULL DEFAULT '' COMMENT '主体+参数摘要哈希：同键不同参数拒绝回放',
  expire_at      DATETIME(3)          DEFAULT NULL COMMENT '到期可清理',
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent_key (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='幂等记录';

-- 幂等提交凭证（v4.0.7，CR25-003）：与业务提交**同一事务**落库的首次结果 —— 业务提交成功 ⇔ 凭证存在。
--   idempotent_record 是「占位 / 租约」（执行前插入，失败或接管会被删）；本表是「已提交」的唯一凭证：
--   占位 result_json 丢失 / 被清空 / 租约过期，接管重执行前必须先查本表，凭证在就回放、永不重执行。
--   uk_idempotent_key 同时是执行栅栏：同键两个执行者都跑到提交点时，只有先写入凭证的那次提交生效，
--   后者整体回滚并回放先到者的结果。本表只插不改；merchant_id 口径同 idempotent_record（平台级填 0）。
CREATE TABLE idempotent_commit (
  id             BIGINT       NOT NULL COMMENT '雪花ID',
  idempotent_key VARCHAR(128) NOT NULL COMMENT '幂等键，与 idempotent_record.idempotent_key 同值',
  merchant_id    BIGINT       NOT NULL COMMENT '租户；平台级（跨商户）操作填 0，不允许 NULL',
  biz_type       VARCHAR(64)  NOT NULL COMMENT '同 idempotent_record.biz_type',
  result_json    JSON         NOT NULL COMMENT '已提交业务的首次结果，接管 / 栅栏命中时据此回放',
  request_hash   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '主体+参数摘要：占位不在时同键不同参照样拒绝',
  expire_at      DATETIME(3)           DEFAULT NULL COMMENT '到期可清理（与占位同周期）',
  created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idempotent_key (idempotent_key),
  KEY idx_merchant (merchant_id),
  KEY idx_expire (expire_at)
) ENGINE=InnoDB COMMENT='幂等提交凭证（执行栅栏）';

-- 本地消息表：发积分、发成长值、推 KDS、发券走这里，失败可重试可追溯。
-- ⚠️ 消费端必须显式设置租户上下文（多租户最经典事故，见 3.2 第 2 条）。
CREATE TABLE local_message (
  id            BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id   BIGINT      NOT NULL COMMENT '租户；MQ 消费端用它设置上下文；平台级消息填 0',
  topic         VARCHAR(64) NOT NULL COMMENT 'order.paid / order.refunded / kds.push',
  biz_key       VARCHAR(128) NOT NULL COMMENT '业务键（如 order_no）',
  payload_json  JSON        NOT NULL,
  status        TINYINT     NOT NULL DEFAULT 0 COMMENT '0待发送 1已发送 2发送失败 3已放弃',
  retry_count   INT         NOT NULL DEFAULT 0 COMMENT '重试次数，8 次转人工告警',
  max_retry     INT         NOT NULL DEFAULT 8,
  next_retry_at DATETIME(3)          DEFAULT NULL,
  error_msg     VARCHAR(500)         DEFAULT NULL,
  created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_topic_biz (topic, biz_key),
  KEY idx_status_retry (status, next_retry_at),
  KEY idx_merchant (merchant_id)
) ENGINE=InnoDB COMMENT='本地消息表（可靠异步）';

-- 日结对账：按商户分组跑，SUM(stored_flow) 必须等于 balance
CREATE TABLE daily_check_log (
  id              BIGINT      NOT NULL COMMENT '雪花ID',
  merchant_id     BIGINT      NOT NULL COMMENT '租户（定时任务必须逐商户设置上下文）',
  check_date      DATE        NOT NULL,
  check_type      TINYINT     NOT NULL COMMENT '1储值总分 2积分总分 3冻结悬挂 4通知失败观察',
  expected_amount BIGINT      NOT NULL DEFAULT 0 COMMENT '期望（分或条数）',
  actual_amount   BIGINT      NOT NULL DEFAULT 0 COMMENT '实际',
  diff_amount     BIGINT      NOT NULL DEFAULT 0 COMMENT '差异',
  status          TINYINT     NOT NULL DEFAULT 1 COMMENT '1平 0不平（不平必须告警到人）',
  detail_json     JSON                 DEFAULT NULL COMMENT '差异明细（如 member_id 列表）',
  checked_at      DATETIME(3)          DEFAULT NULL COMMENT '本次观察时间；旧行不回填',
  window_from     DATETIME(3)          DEFAULT NULL COMMENT '通知观察半开窗口开始；实时资产为NULL',
  window_to       DATETIME(3)          DEFAULT NULL COMMENT '通知观察半开窗口结束；实时资产为NULL',
  created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_date_type (merchant_id, check_date, check_type),
  KEY idx_merchant (merchant_id),
  KEY idx_status (status, check_date)
) ENGINE=InnoDB COMMENT='日结对账日志';


CREATE TABLE daily_check_notify_cursor (
  merchant_id BIGINT NOT NULL,
  first_date DATE NOT NULL,
  next_date DATE NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  last_attempt_at DATETIME(3) NULL,
  last_success_at DATETIME(3) NULL,
  last_error VARCHAR(500) NULL COMMENT '固定脱敏错误码，不含通知原文',
  unresolved_after_time DATETIME(3) NULL,
  unresolved_after_id BIGINT NULL,
  unresolved_pass_to DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (merchant_id),
  KEY idx_attempt_merchant (last_attempt_at, merchant_id),
  CONSTRAINT ck_notify_cursor_version CHECK (version >= 0),
  CONSTRAINT ck_notify_cursor_dates CHECK (next_date >= first_date)
) ENGINE=InnoDB COMMENT='逐商户通知覆盖与未决扫描游标';

-- =============================================================================
--  13. 初始化数据
-- =============================================================================

-- 13.1 套餐字典（价格仅为占位，定价未定，见文档 2.3）
INSERT INTO saas_package (id, package_code, name, price_amount, period_month, max_shop, max_staff, features_json, sort, status)
VALUES
  (1, 'basic',     '基础版', 198000, 12,  1,  5,  '[]', 1, 1),
  (2, 'pro',       '专业版', 398000, 12,  3, 20,  '["stored_card","coupon_package"]', 2, 1),
  (3, 'flagship',  '旗舰版', 798000, 12, 99, 99, '["stored_card","paid_card","multi_shop","advanced_report"]', 3, 1);

-- 13.2 平台权限点字典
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
  (11, 'platform:log:view',   '查看操作日志', 'log',      0, 11);

-- 13.3 平台超级管理员角色（拥有全部权限，is_super=1 应用层短路放行）
INSERT INTO platform_role (id, role_code, name, is_super, remark)
VALUES (1, 'platform_admin', '平台超级管理员', 1, '不可删除、不可降级');

INSERT INTO platform_role_permission (id, role_id, perm_id)
SELECT 1000 + p.id, 1, p.id FROM platform_permission p;

-- 13.4 商户权限点字典
INSERT INTO admin_permission (id, perm_code, name, module, is_danger, sort) VALUES
  (1,  'overview:view',     '经营概览',     'overview', 0, 1),
  (2,  'dish:view',         '菜品查看',     'dish',     0, 2),
  (3,  'dish:price:edit',   '改价 / 售罄',  'dish',     1, 3),
  (4,  'home:config',       '首页配置',     'home',     0, 4),
  (5,  'table:operate',     '开台 / 点单',  'table',    0, 5),
  (6,  'order:refund',      '订单退款',  'order',    1, 6),
  (7,  'kitchen:view',      '后厨 KDS',     'kitchen',  0, 7),
  (8,  'member:view',       '会员数据',     'member',   0, 8),
  (9,  'stored:refund',     '储值退款',     'member',   1, 9),
  (10, 'report:view',       '对账报表',     'report',   0, 10),
  (11, 'account:manage',    '账号与权限',   'account',  1, 11),
  (12, 'kitchen:cancel',    '取消厨房票',   'kitchen',  0, 12),
  (13, 'report:export',     '导出报表',     'report',   1, 13),
  (23, 'order:settle',      '结账',         'order',    1, 23);

-- 13.5 自家门店（merchant_id = 1）
-- ⚠️ password_hash 是占位值，部署第一步必须改掉；生产环境禁止保留。
INSERT INTO merchant (id, merchant_no, name, short_name, status)
VALUES (1, 'M00000001', '（占位）自家门店', '自家门店', 1);

INSERT INTO merchant_feature (id, merchant_id, feature_code, enabled) VALUES
  (1, 1, 'stored_card',      1),
  (2, 1, 'paid_card',        1),
  (3, 1, 'multi_shop',       1),
  (4, 1, 'advanced_report',  1);

-- 13.6 商户内置角色（按 merchant_id=1 初始化；仅此新安装示例；开通流程创建空的manager/cashier角色，不复制此处授权）
INSERT INTO admin_role (id, merchant_id, role_code, name, is_super, remark) VALUES
  (1, 1, 'owner',   '超级管理员', 1, '不可删除、不可降级'),
  (2, 1, 'manager', '店长',       0, NULL),
  (3, 1, 'cashier', '收银员',     0, NULL),
  (4, 1, 'waiter',  '服务员',     0, NULL),
  (5, 1, 'kitchen', '后厨',       0, NULL);

-- 店长：概览/菜品/改价/首页/桌台/结账/退款/会员/报表（两项资金权独立列出）
INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id) VALUES
  (1, 1, 2, 1), (2, 1, 2, 2), (3, 1, 2, 3), (4, 1, 2, 4),
  (5, 1, 2, 5), (6, 1, 2, 6), (7, 1, 2, 8), (8, 1, 2, 10), (9, 1, 2, 23);
-- 收银员：菜品查看 / 桌台 / 结账 / 会员；退款必须独立授予
INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id) VALUES
  (11, 1, 3, 2), (12, 1, 3, 5), (13, 1, 3, 23), (14, 1, 3, 8);
-- 服务员：菜品查看 / 桌台
INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id) VALUES
  (21, 1, 4, 2), (22, 1, 4, 5);
-- 后厨：仅 KDS
INSERT INTO admin_role_permission (id, merchant_id, role_id, perm_id) VALUES
  (31, 1, 5, 7);

-- =============================================================================
--  附：上线前必做的四项 DB 配置
--
--   1. 主密钥（AES-GCM，用于 api_v3_key_enc / private_key_enc / phone_enc）
--      放环境变量或 KMS，**绝不入库、绝不进 git、绝不写日志**。
--   2. 定时任务遍历商户时，逐商户设置 TenantContext（见 daily_check_log.merchant_id）。
--   3. 开通 daily_check_log 的日跑任务，status=0 必须告警到人（文档 10）。
--   4. merchant_pay_config.cert_expire_at 提前 30 天告警（文档 8.4.5）。
-- =============================================================================


-- v4.0.11 S4-A: additive customer identity and dining-session ownership.
-- Stop old/new writers before applying; preserve a full backup. No inferred ownership backfill.
USE dining_saas;
CREATE TABLE IF NOT EXISTS merchant_membership_policy (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 consent_version VARCHAR(64) NOT NULL, consent_text TEXT NOT NULL, enabled TINYINT NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_membership_policy (merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS member_join_request (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, customer_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL, request_hash CHAR(64) NOT NULL, consent_version VARCHAR(64) NOT NULL,
 consent_text_hash CHAR(64) NULL,
 status VARCHAR(32) NOT NULL, reason VARCHAR(64) NULL, phone_enc VARBINARY(512) NULL, member_id BIGINT NULL, lease_until DATETIME(3) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_member_join_request (merchant_id,customer_id,request_id),
 KEY idx_member_join_active (merchant_id,customer_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS customer_identity (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 appid VARCHAR(64) NOT NULL, openid VARCHAR(128) NOT NULL, unionid VARCHAR(128) NULL,
 member_id BIGINT NULL, status TINYINT NOT NULL DEFAULT 1, token_version INT NOT NULL DEFAULT 0,
 consent_version VARCHAR(64) NULL, joined_at DATETIME(3) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_customer_identity (merchant_id,appid,openid),
 UNIQUE KEY uk_customer_member (merchant_id,member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS dining_session_participant (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, session_id BIGINT NOT NULL,
 principal_type VARCHAR(32) NOT NULL, principal_id BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_session_principal (merchant_id,session_id,principal_type,principal_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS dining_session_people_request (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, session_id BIGINT NOT NULL,
 principal_type VARCHAR(32) NOT NULL, principal_id BIGINT NOT NULL,
 request_id VARCHAR(64) NOT NULL, people_count INT NOT NULL, expected_version BIGINT NOT NULL,
 result_version BIGINT NOT NULL, result_at DATETIME(3) NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_people_request (merchant_id,principal_type,principal_id,request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v411_column//
CREATE PROCEDURE sf_v411_column(IN t VARCHAR(64), IN c VARCHAR(64), IN defn VARCHAR(255), IN typ VARCHAR(64), IN nullable VARCHAR(3))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c) THEN
  SET @sf_sql=CONCAT('ALTER TABLE `',t,'` ADD COLUMN `',c,'` ',defn);
  PREPARE sf_stmt FROM @sf_sql; EXECUTE sf_stmt; DEALLOCATE PREPARE sf_stmt;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c AND column_type=typ AND is_nullable=nullable) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.11 conflicting column definition: stop and inspect';
 END IF;
END//
CALL sf_v411_column('member','identity_appid','VARCHAR(64) NULL','varchar(64)','YES')//
CALL sf_v411_column('member_join_request','consent_text_hash','CHAR(64) NULL','char(64)','YES')//
CALL sf_v411_column('member_join_request','reason','VARCHAR(64) NULL','varchar(64)','YES')//
CALL sf_v411_column('order','customer_id','BIGINT NULL','bigint','YES')//
CALL sf_v411_column('dining_session','people_version','BIGINT NOT NULL DEFAULT 0','bigint','NO')//
CALL sf_v411_column('dining_session','people_updated_by_type','VARCHAR(32) NULL','varchar(32)','YES')//
CALL sf_v411_column('dining_session','people_updated_by','BIGINT NULL','bigint','YES')//
CALL sf_v411_column('dining_session','people_updated_at','DATETIME(3) NULL','datetime(3)','YES')//
DROP PROCEDURE sf_v411_column//

-- Verify existing tables as well as newly created ones. Refuse silent schema drift.
DROP PROCEDURE IF EXISTS sf_v411_table//
CREATE PROCEDURE sf_v411_table(IN t VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=t AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.11 table engine/collation conflict';
 END IF;
END//
DROP PROCEDURE IF EXISTS sf_v411_assert_column//
CREATE PROCEDURE sf_v411_assert_column(IN t VARCHAR(64),IN c VARCHAR(64),IN typ VARCHAR(64),IN nullable VARCHAR(3),IN defval VARCHAR(64))
BEGIN
 DECLARE problem VARCHAR(128);
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=t AND column_name=c AND column_type=typ AND is_nullable=nullable AND LOWER(COALESCE(column_default,'<null>'))=defval AND (character_set_name IS NULL OR collation_name='utf8mb4_bin')) THEN
  SET problem=CONCAT('v4.0.11 column conflict: ',t,'.',c);
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=problem;
 END IF;
END//
DROP PROCEDURE IF EXISTS sf_v411_index//
CREATE PROCEDURE sf_v411_index(IN t VARCHAR(64),IN idx VARCHAR(64),IN cols VARCHAR(255),IN nonunique INT,IN create_missing BOOLEAN)
BEGIN
 DECLARE found_cols VARCHAR(255);DECLARE found_nonunique INT;DECLARE problem VARCHAR(128);
 SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ','),MAX(non_unique) INTO found_cols,found_nonunique
 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=t AND index_name=idx;
 IF found_cols IS NULL AND create_missing THEN
  SET @sf_sql=CONCAT('ALTER TABLE `',t,'` ADD INDEX `',idx,'` (',cols,')');
  PREPARE sf_stmt FROM @sf_sql;EXECUTE sf_stmt;DEALLOCATE PREPARE sf_stmt;
 ELSEIF found_cols IS NULL OR found_cols<>cols OR found_nonunique<>nonunique THEN
  SET problem=CONCAT('v4.0.11 index conflict: ',t,'.',idx);
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT=problem;
 END IF;
END//
CALL sf_v411_table('merchant_membership_policy')//
CALL sf_v411_assert_column('merchant_membership_policy','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','consent_version','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','consent_text','text','NO','<null>')//
CALL sf_v411_assert_column('merchant_membership_policy','enabled','tinyint','NO','0')//
CALL sf_v411_assert_column('merchant_membership_policy','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('merchant_membership_policy','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('merchant_membership_policy','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('merchant_membership_policy','uk_membership_policy','merchant_id',0,FALSE)//
CALL sf_v411_table('member_join_request')//
CALL sf_v411_assert_column('member_join_request','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','customer_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','request_id','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','request_hash','char(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','consent_version','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','consent_text_hash','char(64)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','status','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','reason','varchar(64)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','phone_enc','varbinary(512)','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','member_id','bigint','YES','<null>')//
CALL sf_v411_assert_column('member_join_request','lease_until','datetime(3)','NO','<null>')//
CALL sf_v411_assert_column('member_join_request','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('member_join_request','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('member_join_request','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('member_join_request','uk_member_join_request','merchant_id,customer_id,request_id',0,FALSE)//
CALL sf_v411_index('member_join_request','idx_member_join_active','merchant_id,customer_id,status',1,FALSE)//
CALL sf_v411_table('customer_identity')//
CALL sf_v411_assert_column('customer_identity','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','appid','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','openid','varchar(128)','NO','<null>')//
CALL sf_v411_assert_column('customer_identity','unionid','varchar(128)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','member_id','bigint','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','status','tinyint','NO','1')//
CALL sf_v411_assert_column('customer_identity','token_version','int','NO','0')//
CALL sf_v411_assert_column('customer_identity','consent_version','varchar(64)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','joined_at','datetime(3)','YES','<null>')//
CALL sf_v411_assert_column('customer_identity','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('customer_identity','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('customer_identity','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('customer_identity','uk_customer_identity','merchant_id,appid,openid',0,FALSE)//
CALL sf_v411_index('customer_identity','uk_customer_member','merchant_id,member_id',0,FALSE)//
CALL sf_v411_table('dining_session_participant')//
CALL sf_v411_assert_column('dining_session_participant','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','session_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','principal_type','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','principal_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_participant','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('dining_session_participant','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('dining_session_participant','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('dining_session_participant','uk_session_principal','merchant_id,session_id,principal_type,principal_id',0,FALSE)//
CALL sf_v411_table('dining_session_people_request')//
CALL sf_v411_assert_column('dining_session_people_request','id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','merchant_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','session_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','principal_type','varchar(32)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','principal_id','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','request_id','varchar(64)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','people_count','int','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','expected_version','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','result_version','bigint','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','result_at','datetime(3)','NO','<null>')//
CALL sf_v411_assert_column('dining_session_people_request','created_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_assert_column('dining_session_people_request','updated_at','datetime(3)','NO','current_timestamp(3)')//
CALL sf_v411_index('dining_session_people_request','PRIMARY','id',0,FALSE)//
CALL sf_v411_index('dining_session_people_request','uk_people_request','merchant_id,principal_type,principal_id,request_id',0,FALSE)//
CALL sf_v411_assert_column('dining_session','people_version','bigint','NO','0')//
CALL sf_v411_index('order','idx_order_customer','merchant_id,customer_id,created_at,id',1,TRUE)//
DROP PROCEDURE sf_v411_table//
DROP PROCEDURE sf_v411_assert_column//
DROP PROCEDURE sf_v411_index//
DELIMITER ;


-- v4.0.12 explicit employee shop scopes. Stop authorization writers and back up first.
-- NULL is used only during initial migration. Existing explicit NONE/SET/ALL are never inferred again.
USE dining_saas;
CREATE TABLE IF NOT EXISTS admin_user_shop (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL, user_id BIGINT NOT NULL, shop_id BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_admin_user_shop(merchant_id,user_id,shop_id), KEY idx_admin_shop_user(merchant_id,shop_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v412_prepare//
CREATE PROCEDURE sf_v412_prepare()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='scope_mode') THEN
  ALTER TABLE admin_user ADD COLUMN scope_mode VARCHAR(8) COLLATE utf8mb4_bin NULL DEFAULT NULL;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='scope_mode' AND column_type='varchar(8)' AND collation_name='utf8mb4_bin' AND ((is_nullable='YES' AND column_default IS NULL) OR (is_nullable='NO' AND column_default='NONE'))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope_mode column conflict';
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='authorization_version') THEN
  ALTER TABLE admin_user ADD COLUMN authorization_version BIGINT NOT NULL DEFAULT 0;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user' AND column_name='authorization_version' AND column_type='bigint' AND is_nullable='NO' AND column_default='0') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 authorization_version column conflict';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_user WHERE scope_mode IS NOT NULL AND scope_mode NOT IN ('ALL','SET','NONE')) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 invalid existing scope mode';
 END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND engine='InnoDB' AND table_collation='utf8mb4_bin') THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation table conflict';
 END IF;
END//
CALL sf_v412_prepare()//
DROP PROCEDURE sf_v412_prepare//
DROP PROCEDURE IF EXISTS sf_v412_column//
CREATE PROCEDURE sf_v412_column(IN c VARCHAR(64),IN typ VARCHAR(64),IN defval VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND column_name=c AND column_type=typ AND is_nullable='NO' AND LOWER(COALESCE(column_default,'<null>'))=defval) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation column conflict';
 END IF;
END//
CALL sf_v412_column('id','bigint','<null>')//
CALL sf_v412_column('merchant_id','bigint','<null>')//
CALL sf_v412_column('user_id','bigint','<null>')//
CALL sf_v412_column('shop_id','bigint','<null>')//
CALL sf_v412_column('created_at','datetime(3)','current_timestamp(3)')//
CALL sf_v412_column('updated_at','datetime(3)','current_timestamp(3)')//
DROP PROCEDURE sf_v412_column//
DROP PROCEDURE IF EXISTS sf_v412_index//
CREATE PROCEDURE sf_v412_index(IN idx VARCHAR(64),IN cols VARCHAR(255),IN nonunique INT)
BEGIN
 DECLARE found_cols VARCHAR(255); DECLARE found_nonunique INT;
 SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ','),MAX(non_unique) INTO found_cols,found_nonunique FROM information_schema.statistics
 WHERE table_schema=DATABASE() AND table_name='admin_user_shop' AND index_name=idx;
 IF found_cols IS NULL OR found_cols<>cols OR found_nonunique<>nonunique THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 scope relation index conflict';
 END IF;
END//
CALL sf_v412_index('PRIMARY','id',0)//
CALL sf_v412_index('uk_admin_user_shop','merchant_id,user_id,shop_id',0)//
CALL sf_v412_index('idx_admin_shop_user','merchant_id,shop_id,user_id',1)//
DROP PROCEDURE sf_v412_index//
DROP PROCEDURE IF EXISTS sf_v412_data_guard//
CREATE PROCEDURE sf_v412_data_guard()
BEGIN
 IF EXISTS(SELECT 1 FROM admin_user_shop x LEFT JOIN admin_user a ON a.id=x.user_id AND a.merchant_id=x.merchant_id
   LEFT JOIN shop s ON s.id=x.shop_id AND s.merchant_id=x.merchant_id
   WHERE a.id IS NULL OR s.id IS NULL) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 orphan or cross-tenant scope relation';
 END IF;
 IF EXISTS(SELECT 1 FROM admin_user_shop x JOIN admin_user a ON a.id=x.user_id AND a.merchant_id=x.merchant_id
   WHERE a.scope_mode IS NULL AND (COALESCE(a.is_super,0)=1 OR a.shop_id IS NULL OR x.shop_id<>a.shop_id)) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v4.0.12 uninitialized scope has inconsistent draft links';
 END IF;
END//
CALL sf_v412_data_guard()//
DROP PROCEDURE sf_v412_data_guard//
DELIMITER ;
START TRANSACTION;
INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id)
 SELECT a.id,a.merchant_id,a.id,a.shop_id FROM admin_user a JOIN shop s ON s.id=a.shop_id AND s.merchant_id=a.merchant_id
 WHERE a.scope_mode IS NULL AND COALESCE(a.is_super,0)<>1
 AND NOT EXISTS(SELECT 1 FROM admin_user_shop x WHERE x.merchant_id=a.merchant_id AND x.user_id=a.id AND x.shop_id=a.shop_id);
UPDATE admin_user a LEFT JOIN shop s ON s.id=a.shop_id AND s.merchant_id=a.merchant_id
 SET a.scope_mode=CASE WHEN a.is_super=1 THEN 'ALL' WHEN s.id IS NOT NULL THEN 'SET' ELSE 'NONE' END
 WHERE a.scope_mode IS NULL;
COMMIT;
ALTER TABLE admin_user MODIFY COLUMN scope_mode VARCHAR(8) COLLATE utf8mb4_bin NOT NULL DEFAULT 'NONE';
-- Retain this result as the operator's pending-configuration list. Do not auto-expand it.
SELECT id,merchant_id,username,shop_id,scope_mode FROM admin_user WHERE scope_mode='NONE' ORDER BY merchant_id,id;

-- v4.0.14 IF014: independent action, versioned candidate, durable request receipt.
USE dining_saas;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v414_column//
CREATE PROCEDURE sf_v414_column(IN col_name VARCHAR(64), IN definition TEXT, IN expected_type VARCHAR(64), IN expected_null VARCHAR(3), IN expected_default VARCHAR(64))
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config' AND column_name=col_name) THEN
  SET @sf414ddl=CONCAT('ALTER TABLE merchant_pay_config ADD COLUMN ',col_name,' ',definition);
  PREPARE sf414stmt FROM @sf414ddl; EXECUTE sf414stmt; DEALLOCATE PREPARE sf414stmt;
 ELSEIF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config' AND column_name=col_name AND column_type=expected_type AND is_nullable=expected_null AND COALESCE(column_default,'<null>')=expected_default) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 configuration column conflict';
 END IF;
END//
CALL sf_v414_column('version','BIGINT NOT NULL DEFAULT 0','bigint','NO','0')//
CALL sf_v414_column('active_version','BIGINT NOT NULL DEFAULT 0','bigint','NO','0')//
CALL sf_v414_column('latest_request_id','BIGINT NULL','bigint','YES','<null>')//
CALL sf_v414_column('validation_source',"VARCHAR(32) NOT NULL DEFAULT 'LEGACY_UNVERIFIED'",'varchar(32)','NO','LEGACY_UNVERIFIED')//
DROP PROCEDURE sf_v414_column//
DROP PROCEDURE IF EXISTS sf_v414_permission//
CREATE PROCEDURE sf_v414_permission()
BEGIN
 IF EXISTS(SELECT 1 FROM admin_permission WHERE (id=14 AND perm_code<>'pay:config') OR (perm_code='pay:config' AND (id<>14 OR module<>'pay' OR is_danger<>1))) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 payment permission conflict';
 END IF;
 INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort)
 SELECT 14,'pay:config','支付配置','pay',1,14 WHERE NOT EXISTS(SELECT 1 FROM admin_permission WHERE perm_code='pay:config');
END//
CALL sf_v414_permission()//
DROP PROCEDURE sf_v414_permission//
DELIMITER ;
CREATE TABLE IF NOT EXISTS merchant_pay_config_request (
 id BIGINT NOT NULL,
 merchant_id BIGINT NOT NULL,
 config_id BIGINT NOT NULL,
 channel VARCHAR(16) NOT NULL,
 actor_id BIGINT NOT NULL,
 operation VARCHAR(16) NOT NULL,
 request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 expected_version BIGINT NOT NULL,
 target_version BIGINT NOT NULL,
 payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 candidate_appid VARCHAR(64) NULL,
 candidate_mch_id VARCHAR(32) NULL,
 candidate_cert_serial_no VARCHAR(64) NULL,
 candidate_api_v3_key_enc VARBINARY(255) NULL,
 candidate_private_key_enc VARBINARY(4096) NULL,
 state VARCHAR(16) NOT NULL,
 validation_source VARCHAR(32) NOT NULL,
 attempt INT NOT NULL DEFAULT 1,
 owner_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 started_at DATETIME(3) NULL,
 lease_until DATETIME(3) NULL,
 completed_at DATETIME(3) NULL,
 reason_code VARCHAR(64) NULL,
 reason_text VARCHAR(255) NULL,
 result_json JSON NULL,
 previous_active_version BIGINT NULL,
 previous_appid VARCHAR(64) NULL,
 previous_mch_id VARCHAR(32) NULL,
 previous_api_v3_key_enc VARBINARY(255) NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 PRIMARY KEY(id),
 UNIQUE KEY uk_pay_config_request(merchant_id,actor_id,operation,request_id),
 UNIQUE KEY uk_pay_config_version(merchant_id,config_id,target_version),
 KEY idx_pay_config_state(merchant_id,config_id,state),
 KEY idx_pay_config_lease(state,lease_until),
 KEY idx_pay_config_previous(merchant_id,config_id,previous_active_version)
) ENGINE=InnoDB;
DELIMITER //
DROP PROCEDURE IF EXISTS sf_v414_check//
CREATE PROCEDURE sf_v414_check()
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request engine conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND sub_part IS NOT NULL) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request prefix index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='merchant_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request merchant_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='config_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request config_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='actor_id' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request actor_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='expected_version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request expected_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='target_version' AND column_type='bigint' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request target_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='attempt' AND column_type='int' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='1') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request attempt conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='channel' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request channel conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='operation' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request operation conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='request_id' AND column_type='varchar(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request request_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='state' AND column_type='varchar(16)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request state conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='validation_source' AND column_type='varchar(32)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request validation_source conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='payload_hash' AND column_type='char(64)' AND is_nullable='NO' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request payload_hash conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_appid' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_appid conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_mch_id' AND column_type='varchar(32)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_mch_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_cert_serial_no' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_cert_serial_no conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_api_v3_key_enc' AND column_type='varbinary(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_api_v3_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='candidate_private_key_enc' AND column_type='varbinary(4096)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request candidate_private_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='owner_token' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request owner_token conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='started_at' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request started_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='lease_until' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request lease_until conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='completed_at' AND column_type='datetime(3)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request completed_at conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='reason_code' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request reason_code conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='reason_text' AND column_type='varchar(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request reason_text conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='result_json' AND column_type='json' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request result_json conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_active_version' AND column_type='bigint' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_active_version conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_appid' AND column_type='varchar(64)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_appid conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_mch_id' AND column_type='varchar(32)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_mch_id conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name='previous_api_v3_key_enc' AND column_type='varbinary(255)' AND is_nullable='YES' AND COALESCE(column_default,'<null>')='<null>') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request previous_api_v3_key_enc conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='PRIMARY' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='uk_pay_config_request' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,actor_id,operation,request_id' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='uk_pay_config_version' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,target_version' AND MAX(non_unique)=0) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_state' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,state' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_lease' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='state,lease_until' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND index_name='idx_pay_config_previous' GROUP BY index_name HAVING GROUP_CONCAT(column_name ORDER BY seq_in_index)='merchant_id,config_id,previous_active_version' AND MAX(non_unique)=1) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request index conflict'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='merchant_pay_config_request' AND column_name IN ('request_id','payload_hash','owner_token') AND collation_name<>'ascii_bin') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 request collation conflict'; END IF;
 UPDATE merchant_pay_config SET version=1,active_version=IF(status=1,1,0) WHERE version=0 AND latest_request_id IS NULL;
 IF EXISTS(SELECT 1 FROM merchant_pay_config WHERE active_version>version OR (status=1 AND active_version=0)) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v414 configuration version invariant'; END IF;
END//
CALL sf_v414_check()//
DROP PROCEDURE sf_v414_check//
DELIMITER ;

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
-- BE003-A v4.0.16 immutable entitlement facts
CREATE TABLE saas_package_version (
  id BIGINT NOT NULL,
  package_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version INT NOT NULL,
  name VARCHAR(128) NOT NULL,
  status VARCHAR(16) NOT NULL,
  schema_version INT NOT NULL DEFAULT 1,
  billing_cycles_json JSON NOT NULL,
  base_prices_json JSON NOT NULL,
  extra_shop_prices_json JSON NOT NULL,
  feature_packages_json JSON NOT NULL,
  capabilities_json JSON NOT NULL,
  quotas_json JSON NOT NULL,
  source_reference VARCHAR(255) NOT NULL,
  created_by BIGINT NULL,
  published_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_package_version (package_code,version),
  KEY idx_package_version_status (status,package_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE merchant_subscription_revision (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  subscription_no VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  package_version_id BIGINT NULL,
  snapshot_schema_version INT NOT NULL DEFAULT 1,
  snapshot_json LONGTEXT NOT NULL,
  snapshot_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  billing_cycle VARCHAR(16) NOT NULL,
  contract_kind VARCHAR(16) NOT NULL,
  service_start DATETIME(3) NULL,
  service_end DATETIME(3) NULL,
  grace_end DATETIME(3) NULL,
  trial_days INT NULL,
  grace_days INT NULL,
  time_source VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  configuration_status VARCHAR(16) NOT NULL,
  entitlement_version BIGINT NOT NULL,
  source_reference VARCHAR(255) NOT NULL,
  created_by BIGINT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_subscription_no (merchant_id,subscription_no),
  UNIQUE KEY uk_subscription_tenant_id (merchant_id,id),
  KEY idx_subscription_window (merchant_id,status,service_start,service_end)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE merchant_entitlement_grant (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  subscription_id BIGINT NOT NULL,
  source_type VARCHAR(32) NOT NULL,
  source_reference VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
  capability_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  scope_mode VARCHAR(16) NOT NULL,
  shop_ids_json JSON NOT NULL,
  value_json JSON NOT NULL,
  valid_from DATETIME(3) NULL,
  valid_to DATETIME(3) NULL,
  status VARCHAR(16) NOT NULL,
  version BIGINT NOT NULL,
  created_by BIGINT NULL,
  reason VARCHAR(500) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_entitlement_source (merchant_id,source_type,source_reference,capability_code,version),
  KEY idx_entitlement_active (merchant_id,subscription_id,capability_code,status,valid_from,valid_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE merchant_entitlement_guard (
  merchant_id BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  current_subscription_id BIGINT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (merchant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO admin_permission(id,perm_code,name,module,is_danger,sort) VALUES (17,'service:view','套餐与服务查看','service',0,17);
INSERT INTO merchant_entitlement_guard(merchant_id,version) SELECT id,0 FROM merchant;


-- BE003-B v4.0.17 admission and recharge request facts
CREATE TABLE payment_admission_attempt (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  payment_order_id BIGINT NOT NULL,
  attempt_no BIGINT NOT NULL,
  action VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  principal_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  principal_id BIGINT NOT NULL,
  member_id BIGINT NULL,
  entitlement_version BIGINT NOT NULL,
  subscription_revision_id BIGINT NOT NULL,
  snapshot_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evaluated_at DATETIME(3) NOT NULL,
  admission_valid_to DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_payment_admission_attempt (merchant_id,payment_order_id,attempt_no),
  KEY idx_payment_admission_time (merchant_id,payment_order_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE stored_recharge_request (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  member_id BIGINT NOT NULL,
  customer_id BIGINT NULL,
  request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  contract_version INT NOT NULL,
  request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  recharge_order_id BIGINT NOT NULL,
  payment_order_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  updated_at DATETIME(3) NOT NULL,
  preparation_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  attempt BIGINT NOT NULL,
  owner_token CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  lease_until DATETIME(3) NULL,
  latest_admission_attempt_id BIGINT NOT NULL,
  last_reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_recharge_request (merchant_id,request_id),
  UNIQUE KEY uk_recharge_binding (merchant_id,recharge_order_id),
  UNIQUE KEY uk_recharge_payment (merchant_id,payment_order_id),
  KEY idx_recharge_member_time (merchant_id,member_id,created_at),
  KEY idx_recharge_lease (preparation_state,lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- BE004-C1 v4.0.18 shop source evidence and resource receipts
CREATE TABLE shop_opening_evidence (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  schema_version INT NOT NULL,
  source_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evidence_class VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  opened_at DATETIME(3) NOT NULL,
  time_source VARCHAR(32) NOT NULL,
  manifest_reference VARCHAR(255) NOT NULL,
  manifest_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  legacy_row_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  evidence_json LONGTEXT NOT NULL,
  evidence_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  verified_by VARCHAR(128) NOT NULL,
  verification_reference VARCHAR(255) NOT NULL,
  verified_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_opening_evidence (merchant_id,shop_id,evidence_hash),
  KEY idx_shop_opening_status (merchant_id,shop_id,status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE resource_request (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  actor_id BIGINT NOT NULL,
  actor_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  contract_version INT NOT NULL,
  payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  resource_id BIGINT NOT NULL,
  status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  result_json LONGTEXT NOT NULL,
  result_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL,
  completed_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_resource_request (merchant_id,actor_type,actor_id,operation,request_id),
  KEY idx_resource_request_shop (merchant_id,resource_id,operation,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


-- NEXT004-A v4.0.19 shop calendar and immutable request receipts
CREATE TABLE shop_calendar (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `schema_version` SMALLINT NOT NULL DEFAULT 1,
  `zone` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `version` BIGINT NOT NULL,
  `calendar_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar (merchant_id,shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE shop_calendar_rule (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `calendar_id` BIGINT NOT NULL,
  `kind` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `rule_key` VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `mode` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `slots_json` JSON NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar_rule (merchant_id,shop_id,kind,rule_key),
  KEY idx_shop_calendar_parent (merchant_id,calendar_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE shop_calendar_request (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `request_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `payload_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `contract_version` SMALLINT NOT NULL DEFAULT 1,
  `expected_resource_version` BIGINT NOT NULL,
  `expected_calendar_version` BIGINT NOT NULL,
  `input_json` JSON NOT NULL,
  `result_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `completed_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_calendar_request (merchant_id,actor_id,request_id),
  KEY idx_shop_calendar_request_shop (merchant_id,shop_id,completed_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- NEXT004-B1a v4.0.20 opening profile and immutable request receipts
CREATE TABLE shop_opening_profile (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `version` BIGINT NOT NULL,
  `opening_owner_id` BIGINT NULL,
  `fulfillment_mode` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
  `updated_by` BIGINT NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_shop_opening_profile (merchant_id,shop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE opening_source_revision (
  `merchant_id` BIGINT NOT NULL,
  `scope_type` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `scope_id` BIGINT NOT NULL,
  `domain` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `revision` BIGINT NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (merchant_id,scope_type,scope_id,domain)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE opening_request (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `actor_type` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `operation` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `payload_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `contract_version` INT NOT NULL,
  `input_json` JSON NOT NULL,
  `resource_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `resource_version` BIGINT NOT NULL,
  `result_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `completed_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_opening_request (merchant_id,actor_type,actor_id,operation,request_id),
  KEY idx_opening_request_shop (merchant_id,shop_id,completed_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- NEXT004-B1b v4.0.21 immutable check runs and pending materials
CREATE TABLE shop_opening_check_run (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `checked_at` DATETIME(3) NOT NULL,
  `checker_version` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `profile_version` BIGINT NOT NULL,
  `source_versions_json` JSON NOT NULL,
  `results_json` JSON NOT NULL,
  `input_hashes_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (id),
  KEY idx_opening_check_shop (merchant_id,shop_id,checked_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE shop_opening_material (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `check_code` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reference_text` VARCHAR(1000) NOT NULL,
  `note` VARCHAR(1000) NULL,
  `status` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `source_versions_json` JSON NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_opening_material_shop (merchant_id,shop_id,created_at,id),
  KEY idx_opening_material_code (merchant_id,shop_id,check_code,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
-- NEXT004-C0 v4.0.22 isolated simulation history
CREATE TABLE shop_rehearsal (
  `id` BIGINT NOT NULL,
  `trial_no` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `contract_version` INT NOT NULL,
  `version` BIGINT NOT NULL,
  `stage` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `scenario` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `simulation_only` TINYINT NOT NULL,
  `check_run_id` BIGINT NOT NULL,
  `checker_version` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `profile_version` BIGINT NOT NULL,
  `source_versions_json` JSON NOT NULL,
  `item_snapshot_json` JSON NOT NULL,
  `table_snapshot_json` JSON NOT NULL,
  `fulfillment_mode` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `simulated_paid` TINYINT NOT NULL,
  `simulated_refunded` TINYINT NOT NULL,
  `created_by` BIGINT NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  `definition_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `state_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rehearsal_no (trial_no),
  KEY idx_rehearsal_shop (merchant_id,shop_id,created_at,id),
  KEY idx_rehearsal_stage (merchant_id,shop_id,stage,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE shop_rehearsal_event (
  `id` BIGINT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `shop_id` BIGINT NOT NULL,
  `rehearsal_id` BIGINT NOT NULL,
  `seq` BIGINT NOT NULL,
  `contract_version` INT NOT NULL,
  `action` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `from_stage` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
  `to_stage` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `actor_id` BIGINT NOT NULL,
  `outcome` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `input_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `result_json` JSON NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_rehearsal_seq (merchant_id,rehearsal_id,seq),
  KEY idx_rehearsal_event_shop (merchant_id,shop_id,rehearsal_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- NEXT004-COV02-A v4.0.23 coverage diagnostic storage
CREATE TABLE opening_coverage_environment (
  `singleton_id` TINYINT NOT NULL,
  `environment_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `lineage_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `environment_epoch` BIGINT NOT NULL,
  `registration_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `registered_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (singleton_id),
  UNIQUE KEY uk_opening_coverage_environment (environment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE opening_source_coverage (
  `merchant_id` BIGINT NOT NULL,
  `scope_type` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `scope_id` BIGINT NOT NULL,
  `domain` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `policy_version` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `state` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `generation` BIGINT NOT NULL,
  `environment_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `protocol_fingerprint` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `proof_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `activation_revision` BIGINT NULL,
  `source_floor` BIGINT NOT NULL,
  `last_command_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (merchant_id,scope_type,scope_id,domain),
  KEY idx_opening_coverage_state (state,merchant_id,scope_type,scope_id,domain)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE opening_coverage_change (
  `environment_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `command_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `batch_id` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `batch_index` INT NOT NULL,
  `merchant_id` BIGINT NOT NULL,
  `operation` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `mode` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `policy_version` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `protocol_fingerprint` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `proof_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `plan_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `input_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `input_json` LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `result_json` LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `result_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `operator_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `authorization_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `prepared_at` DATETIME(3) NOT NULL,
  `completed_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (environment_id,command_id),
  UNIQUE KEY uk_opening_coverage_batch (environment_id,batch_id,batch_index),
  KEY idx_opening_coverage_tenant (merchant_id,completed_at,command_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- v4.0.26 catalog command receipts
-- v4.0.26: atomic catalog publication receipts. Apply once before the new endpoints.
-- Existing application/data are compatible; keep receipts on application rollback.
CREATE TABLE catalog_command_receipt (
  id BIGINT NOT NULL,
  merchant_id BIGINT NOT NULL,
  actor_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  resource_id BIGINT NOT NULL,
  contract_version SMALLINT NOT NULL DEFAULT 1,
  result_json JSON NOT NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY(id),
  UNIQUE KEY uk_catalog_command(merchant_id,actor_id,operation,request_id),
  KEY idx_catalog_resource(merchant_id,shop_id,operation,resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- v4.0.27 additive member asset workflows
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

-- v4.0.28 IF14/15 exception workbench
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

-- Unified platform v4.0.31 (2026-12-08)
-- Additive migration: preserves merchant_miniapp and all historical identity/payment rows.
CREATE TABLE IF NOT EXISTS shop_entry (
  merchant_id BIGINT NOT NULL,
  shop_id BIGINT NOT NULL,
  entry_token VARCHAR(34) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (merchant_id, shop_id),
  UNIQUE KEY uk_entry_token (entry_token)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS partner_pay_owner (
 sp_mchid VARCHAR(32) NOT NULL, sub_mchid VARCHAR(32) NOT NULL, merchant_id BIGINT NOT NULL,
 PRIMARY KEY(sp_mchid,sub_mchid)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS partner_pay_route (
 id BIGINT NOT NULL PRIMARY KEY, merchant_id BIGINT NOT NULL,
 sp_mchid VARCHAR(32) NOT NULL, sub_mchid VARCHAR(32) NOT NULL, appid VARCHAR(32) NOT NULL,
 api_v3_key_enc VARBINARY(512) NOT NULL, private_key_enc VARBINARY(8192) NOT NULL,
 cert_serial VARCHAR(128) NOT NULL, wechat_serial VARCHAR(128) NOT NULL, wechat_public_key TEXT NOT NULL,
 notify_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at DATETIME NOT NULL, UNIQUE KEY uk_notify_token(notify_token), KEY ix_route_merchant(merchant_id,id)
) ENGINE=InnoDB;
ALTER TABLE payment_order ADD COLUMN payment_mode VARCHAR(16) NULL,
 ADD COLUMN provider_route_id BIGINT NULL, ADD COLUMN sp_mch_id VARCHAR(32) NULL;

CREATE TABLE IF NOT EXISTS merchant_pay_onboarding (
 merchant_id BIGINT NOT NULL PRIMARY KEY, business_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version BIGINT NOT NULL DEFAULT 0, form_enc MEDIUMBLOB NOT NULL,
 applyment_state VARCHAR(64) NOT NULL DEFAULT 'DRAFT', applyment_id VARCHAR(64) NULL,
 sub_mchid VARCHAR(32) NULL, sign_url TEXT NULL, feedback_json TEXT NULL,
 product_ready TINYINT NOT NULL DEFAULT 0, active_route_id BIGINT NULL,
 credential_enc MEDIUMBLOB NULL, last_error VARCHAR(128) NULL, updated_at DATETIME NOT NULL,
 UNIQUE KEY uk_business_code(business_code)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS merchant_pay_media (
 merchant_id BIGINT NOT NULL, media_id VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 sha256 VARCHAR(64) NOT NULL, created_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,media_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS shop_design (
 merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL, version BIGINT NOT NULL,
 draft_json MEDIUMTEXT NOT NULL, published_version BIGINT NOT NULL DEFAULT 0,
 published_json MEDIUMTEXT NULL, published_at DATETIME NULL, updated_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,shop_id)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS shop_design_revision (
 merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL, version BIGINT NOT NULL,
 design_json MEDIUMTEXT NOT NULL, actor_id BIGINT NOT NULL, published_at DATETIME NOT NULL,
 PRIMARY KEY(merchant_id,shop_id,version)
) ENGINE=InnoDB;
