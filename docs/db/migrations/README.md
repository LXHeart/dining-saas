# 数据库安装与增量迁移

后续候选新增 [v4.0.32 服务商回调令牌扩列](migrate-v4.0.32-partner-notify-token.sql)，须在部署相应后端前执行，详见[操作说明](runbook-v4.0.32-partner-notify-token.md)。本次只在私有测试库 3473 执行，联调服务器未升级。

[完整 DDL](../点餐SaaS系统-DDL-v4.sql)用于新空库；存量升级必须先识别当前结构和已执行迁移，再按编号增量执行。现有 SQL 脚本是仍供安装/升级使用的不可随意重写资源，因此保留原路径；历史操作报告已归档。

本轮新增[v4.0.31迁移](migrate-v4.0.31-unified-platform.sql)，安装及恢复步骤见[操作说明](runbook-v4.0.31-unified-platform.md)，已完成独立MySQL样例升级。DDL 文件存在不代表联调或生产库已迁移。

执行前备份结构、目标业务行及版本，停止冲突写者；每条 DDL 独立留检查点。中断后先读实际后置，仅补未完成项；禁止重放整库 seed、覆盖资产或删除原交易。新增列默认保持旧模式，旧支付/退款/凭据按原记录恢复。

现有迁移脚本：
- `migrate-3306-v4.0.10-refund-plan-binding.sql`
- `migrate-3306-v4.0.4.sql`
- `migrate-3306-v4.0.5.sql`
- `migrate-3306-v4.0.6-platform-seed.sql`
- `migrate-3306-v4.0.7-idempotent-commit.sql`
- `migrate-3306-v4.0.8-sku-stock-occupation.sql`
- `migrate-v4.0.11-customer-session.sql`
- `migrate-v4.0.12-shop-scope.sql`
- `migrate-v4.0.13-report-export.sql`
- `migrate-v4.0.14-pay-config-requests.sql`
- `migrate-v4.0.15-member-assets-actions.sql`
- `migrate-v4.0.16-entitlements.sql`
- `migrate-v4.0.17-entitlement-admission.sql`
- `migrate-v4.0.18-shop-quota.sql`
- `migrate-v4.0.19-shop-calendar.sql`
- `migrate-v4.0.20-opening-profile.sql`
- `migrate-v4.0.21-opening-check-material.sql`
- `migrate-v4.0.22-opening-rehearsal.sql`
- `migrate-v4.0.23-opening-coverage.sql`
- `migrate-v4.0.25-notify-coverage.sql`
- `migrate-v4.0.26-catalog-command.sql`
- `migrate-v4.0.27-member-assets.sql`
- `migrate-v4.0.28-exception-workbench.sql`
- `migrate-v4.0.29-stock-release-target.sql`
- `migrate-v4.0.30-order-settle.sql`
- `migrate-v4.0.9-prepaid-cash.sql`
- `v4.0.24-audit-refund-reward.sql`
- `verify-v4.0.10-refund-plan-binding.sql`
- `verify-v4.0.9-prepaid-cash.sql`

具体4.0.30权限字典和映射工具仍见[操作说明](runbook-v4.0.30-order-settle.md)。所有原验证结论以[归档](../../history/README.md)记录的版本和范围为限。
