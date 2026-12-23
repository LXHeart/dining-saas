# v4.0.31 统一平台增量升级

本轮脚本：[migrate-v4.0.31-unified-platform.sql](migrate-v4.0.31-unified-platform.sql)。2026-12-08已在本次专属MySQL实例验证空库安装和模拟存量升级，工程验证阶段未操作联调或生产库；后续同日用户授权联调部署，已在111.170.6.15执行增量且原105表摘要一致，详见[部署记录](../../development/deployment-unified-20261208/README.md)。生产环境未操作。

新增 `shop_entry`、`merchant_pay_onboarding`、`merchant_pay_media`、`partner_pay_owner`、`partner_pay_route`、`shop_design`、`shop_design_revision`；支付单增加 `payment_mode`、`provider_route_id`、`sp_mch_id`，旧行均为NULL，按DIRECT解释。`partner_pay_owner`的服务商/子商户组合主键禁止同一收款号跨经营租户；路由凭据独立保留，原交易退款不依赖当前新支付授权。

1. 固定目标主机/实例UUID/schema、当前应用版本、结构版本及业务停止窗口。备份结构、支付/退款/充值、会员资产、旧应用/凭据和在途状态；记录逐表行数与必要行摘要。
2. 检查七张新表是否存在，以及payment_order三个新增列是否存在。全缺时执行完整增量脚本；若部分存在，逐条比对类型/索引与后置，只执行缺项。`ALTER TABLE ADD COLUMN`不是可重复执行语句，禁止盲重跑。脚本不包含USE，必须显式选中获准schema。
3. 核新表主键/唯一键，旧支付的金额/主体/AppID/状态/时间不变，新列保留NULL；旧授权、凭据和会员账本不迁写。不能用完整DDL或seed升级存量库。
4. 服务端配置统一平台应用、服务商、签名/验签密钥、HTTPS回调和适用结算规则。商户进件完成后，以实际微信证据登记产品授权和AppID绑定，不能直接SQL写product_ready冒充成功。
5. 前后端使用相同平台AppID。验证两个独立商户的入口、登录、权限、装修与收款路由，再验证真实渠道及原交易恢复，完成后才允许发布。

平台应用配置和服务商配置的完整名称见[运行说明](../../engineering/runtime.md)。新收款代码装配后不再通过旧商户密钥编辑页建立新直连配置，旧凭据用于原交易恢复。

回滚以应用/配置回滚和暂时关闭新入口为主，保留新增表和路由，尤其不能删除已有PARTNER支付关联的路由、密钥或回执。恢复旧版本前需确认它能处理已发生的新模式交易，不能直接降级丢失在途状态。

异AppID的openid不能当成同一人。旧客户端、旧AppID顾客绑定及本人旧订单恢复仍须按真实存量另做迁移核验；本迁移只保留事实，不自动合并身份。

本地证据：`.e2e/unified-platform-20261208/migration-01/result.json`，对升级前旧授权和已付款记录核摘要一致，新路由列NULL；该样例不代表真实全量数据验收。首次空库安装后补加owner表的记录为 `mysql-owner-migration.json`；升级演练使用含owner表的最终完整迁移。
