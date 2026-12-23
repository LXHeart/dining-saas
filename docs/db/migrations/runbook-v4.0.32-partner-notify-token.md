# v4.0.32 服务商回调日志兼容

服务商路由生成 `sp_` 加 48 位十六进制令牌，共 51 个字符。旧回调日志列仅 32 位，合法通知会在验签前因日志插入失败返回 500。本次入口校验兼容精确的服务商格式，日志列扩为 64 位。保留原直连格式、NULL、索引及所有历史值。

执行记录：2026-12-08 先在私有 `3473/audit_flow_20261208` 验证，后于 18:29（北京时间）按用户授权完成联调库 dining_saas 升级，112 张表迁移前后摘要一致，见[部署证据](../../development/deployment-flow-20261208/README.md)。其他目标不可据此假定已执行。

1. 核对目标主机、实例 UUID、schema 与授权，备份结构及 `wxpay_notify_log`。
2. 查询 `information_schema.columns`，确认当前 `wxpay_notify_log.notify_token` 类型、可空性、长度。执行 [增量脚本](migrate-v4.0.32-partner-notify-token.sql)，不要重装全量 DDL。此扩列可重复执行；预留元数据锁窗口。
3. 核对列为 `VARCHAR(64)`、可空，行数与已有令牌逐值不变、`idx_token` 索引保留。再启动本次后端候选。
4. 验证服务商支付和退款通知通过格式校验后仍执行验签、解密、商户与原支付绑定校验。重复通知不重复销账、建后厨票或退款。错误长度/前缀/字符仍返回 400。

回滚不缩列，不改写已生成的令牌或原支付路由。旧版入口仍会拒绝服务商令牌，不能将回滚旧应用视为新模式交易的可用恢复方案。

本地证据：`.e2e/flow-repair-20261208/rounds/round-1/migration-32.json`、`payment-callback-after-migration.json`、`refund-callback.json`，以及真实 MySQL 列宽回归。通知由私有临时密钥生成，未发生真实资金流动。
