# v4.0.9 现金迁移与恢复

周期 DEV-prepaid-20261105-01；契约/模型 v1.2。后端交付脚本，QA 独占执行和证据；本席尚未运行数据库或迁移。当前授权仅 `/tmp/y2-DEV-prepaid-20261105-01` 的 MySQL 3417 专属 socket；现有 3306 禁止访问。没有生产发布授权。

1. QA 停止隔离测试写入，核对 `@@port=3417`、`@@datadir` 属于周期目录，保存原 v4.0.8 schema、所有表及例程的逻辑快照到周期私有目录。备份命令沿用 QA 的 socket/账号引用：`mysqldump --no-defaults --socket=<cycle socket> --single-transaction --routines --triggers --databases dining_saas_migration > <pre-migration.sql>`。记录实际文件 SHA-256 与业务行数/旧列校验和，不将连接密钥写日志。
2. 用明确的 `--database=dining_saas_migration` 连接隔离库，先 `SET @prepaid_target_schema='dining_saas_migration';`，再执行 `migrate-v4.0.9-prepaid-cash.sql`。应用测试库 `dining_saas` 同理先显式声明对应名称。脚本检查名称匹配且端口不是 3306；生产用户未来需重新评估并提供独立获批迁移，不能直接解除本周期保护后执行。
3. 脚本只新增 order/refund_order 的 cash_amount 默认 0、非负约束，以及渠道注释 5。已有字段若类型/默认值不兼容则停止。DDL 隐式提交，不宣称整份事务可回滚；中断后检查已成功列/约束，修复错误后重跑同一脚本，存在的列/命名约束跳过，不改既有金额或旧渠道。
4. QA 重跑迁移，验证幂等；运行 `verify-v4.0.9-prepaid-cash.sql`，确认旧字段校验和不变、旧行 cash_amount=0、原索引保留。退款预占沿用现有 `refund_order.idx_order(merchant_id,order_no)`，本批无额外索引。保存实际 EXPLAIN 与迁移日志。
5. QA 在新 schema 启动新代码、执行现金/组合退款/隔日统计/幂等并发。日志及健康检查沿用本周期 `tests/.../scripts/maven-cycle.sh` 和 QA 环境记录；本席不启动服务。完整初始化使用同步更新后的 `点餐SaaS系统-DDL-v4.sql`，无需在其上再运行旧全量 DDL。

兼容窗口：新 schema 且尚无现金写入时，可暂停新功能后使用原代码。**首次写入 channel=5/cash_amount 后，禁止旧应用继续营业**，它无法完整退款和统计。不能通过删列/删除现金行恢复兼容；停止写入、保留新账本、前向修复。

测试恢复触发条件：迁移报错、定义不符、渠道守恒失败或混用旧代码。QA 停止测试应用、保存失败后的完整快照与日志。只有隔离库可明确丢弃本次测试交易后，使用预迁移快照恢复同名测试库；重放备份前检查其 CREATE/USE 目标只指获准测试 schema。恢复后核验旧行数/校验和、原 schema 和健康检查，再重新迁移。该步骤会丢弃快照之后的测试交易，不能用于真实现金业务的一键回滚。

完成状态：迁移/重复执行/故障恢复实际证据待 QA；当前 NOT-RUN，不能因脚本存在写 PASS。QA 继续维护独立 MySQL 与测试数据并负责清理，主理人汇总最终版本/资源交接。
