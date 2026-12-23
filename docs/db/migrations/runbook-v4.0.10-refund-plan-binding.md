# v4.0.10 退款计划迁移与恢复

适用 DEV-prepaid-20261105-01，契约/模型 v1.3；依赖 v4.0.9。后端只交付脚本，实际执行与演练由 QA 负责；本回执不声明已执行。

1. QA 确认仅使用隔离 MySQL 3417、当前 schema；停止旧 API/退款补偿/回调消费者和测试流量。禁止连接 3306/33060。记录服务版本、数据库版本、现有行数和旧列 checksum。
2. 使用隔离配置执行 `mysqldump --no-defaults --socket=<qa-socket> --single-transaction --routines <qa-schema> > <qa-backup.sql>`；保存备份 SHA-256 与安全路径。DDL 非事务，必须先具备可恢复完整备份。
3. `mysql --no-defaults --socket=<qa-socket> --database=<qa-schema>`，执行 `SET @prepaid_target_schema=DATABASE(); SOURCE docs/db/migrations/migrate-3306-v4.0.10-refund-plan-binding.sql;`。脚本核端口3417和schema匹配，缺 v4.0.9 则终止。新增列/索引按存在性检测；半程失败保留已有DDL，修因后原脚本重跑。既有同名异定义字段应先按模型核对，不可盲目接受。
4. 执行 `verify-v4.0.10-refund-plan-binding.sql`，核字段/默认值、索引、旧行旧列checksum、绑定唯一和阶段，旧现金status0只标LEGACY_REVIEW、旧终态不改。以两条不同actor同key校验唯一键不含actor。
5. 一次升级所有后端退款消费者/重试任务/回调/预支付入口，检查健康 `GET /actuator/health` 和应用日志；QA验证未确认计划不能被任务/回调完成、可信旧微信补偿仍可运行，再启动新前端并开放prepare/start。旧代码与新计划禁止混跑，新增记录后不得降级旧应用营业。
6. 检查订单/退款五渠道与行数量守恒；PREPARED、HANDOVER_PENDING不执行，CONFIRMED失败保留确认，异常查询租户隔离。测试日志和数据清理由 QA 登记负责人。

停止条件：备份不可读、旧任务在线、字段异定义、绑定缺失、金额/数量超占、未确认可完成或可信异常跨租户。立即停相关写入，保留原记录/现金确认/异常，前向修复后重验。不得删除新增字段或计划来回滚；物理现金无法数据库回滚。

测试恢复演练：QA停流量，清理/重建仅本周期隔离schema后 `mysql --no-defaults --socket=<qa-socket> --database=<qa-schema> < <qa-backup.sql>`，核旧checksum与健康，再重跑迁移并记录前向修复结果。恢复将丢弃备份后的测试交易，禁止用于生产。启动/停止命令和日志引用沿QA已登记实例，不由后端接管其进程。
