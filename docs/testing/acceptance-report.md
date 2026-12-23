# 当前验证结果

2026-12-08 后续 `FLOW-REPAIR-20261208` 已完成修复及关联核心流程回归：商户 447、平台 111、小程序 510、后端 logic 648、实际 MySQL 7 项通过；真实本地 HTTP/Boot/MySQL、浏览器、模拟器点餐到后厨及本地签名退款通知已验证。18:29（北京时间）已部署为 `release-20261208-flow-b01aa6c9e408`，新增 61 项部署冒烟、10 项外网检查和 5 项浏览器检查通过，见[部署记录](../development/deployment-flow-20261208/README.md)。完整范围、缺陷、证据和真实微信阻塞项见[后续回归报告](flow-repair-20261208.md)。下面保留先前部署基线的验证记录，不作为后续候选的最新计数。

周期 DEV-UNIFIED-20261208，2026-12-08。统一平台入口、服务商收款与店铺装修代码已实现，限定工程验证通过。无子代理、无独立验收席；真实微信、真机、完整新功能HTTP链未执行，不出具整体业务PASS。工程阶段完成后，用户另行授权部署；联调发布、42项部署冒烟和5项外网检查见[部署记录](../development/deployment-unified-20261208/README.md)。

| 验证层 | 实际结果 | 证据（相对 `.e2e/unified-platform-20261208/`） |
|---|---|---|
| 后端已登记logic全选集 | 55个类，637通过/0失败/0跳过，含本地H2和临时HTTP/RSA；非所有历史MySQL套件 | `resume-logic-all-final-01/command.json`、`maven.log`、`surefire/` |
| 新协议/状态/入口 | 6入口＋9协议＋10状态，已包含于637；实际密码学和私有依赖边界 | 同上 UnifiedShopEntryTest / UnifiedPlatformProtocolTest / UnifiedPlatformStateTest |
| 实际MySQL | 6通过/0失败：加密草稿、FOR SHARE路由、归属竞争、迟到状态、发布回执、并发版本 | `resume-mysql-final-01/`（复测最终源码）；授权与远端是控制适配器，无HTTP鉴权声明 |
| 商户端 | 440通过/0失败/0跳过 | `resume-admin-tests-final-01.log` |
| 小程序 | Node runner 510通过/0失败/0跳过；其中入口脚本内部另执行8个断言，不与runner数相加 | `resume-mini-tests-06.log` |
| 平台端 | 97通过/0失败/0跳过 | `resume-platform-tests-01.log` |
| 三端构建 | 商户、平台、mp-weixin均退出0；最终小程序主产物380.4KB | `resume-admin-build-03.log`、`resume-platform-build-01.log`、`resume-mini-build-02.log` |
| 商户浏览器 | 模板、文案、商品、拖动、尺寸、保存/预览/发布、草稿不覆盖线上、收款资料保存；1440与390宽度人工走查 | `ui/requests.json`、`ui/design-editor.jpg`、`ui/design-preview-restored.jpg`、`ui/pay-page.jpg`；真实组件/适配器/状态库＋控制API |
| 小程序模拟器 | 直接打开显示扫码引导；console查询error无匹配 | `mini-direct-entry.jpg`、`mini-console.json`、`ide-open.json`；不是扫码支付/顾客装修真机验收 |
| 数据库升级 | 专属3472空库DDL成功；模拟旧库升级后原授权/已支付行摘要不变、旧路由列NULL | `migration-01/result.json`、`mysql-owner-migration.json`、`.e2e/fixes/unified-platform-20261208/prepare-01/` |
| 文档 | 120154原件核验0差异（沿用已完成证据）；最终当前链接/312路由见检查产物 | `archive-verify.json`、`docs-check-final.json` |

运行使用 `verify-backend.py` 固定源码快照、精确catalog、独占Maven锁和新的run-dir。每个命令保存日志/退出码；三端测试与构建从各端目录运行。独立MySQL仅写本轮生成的租户和样例schema，其他现有环境未触碰。

失败保留及修复：`resume-protocol-01`为测试JsonNode类型编译错误；小程序早期96/8/2项失败由新增入口依赖及生命周期夹具未迁移引起，最后510全过。`resume-logic-all-01`为635项中27失败：退款夹具仍模拟旧requirePayable而非原支付路由；优惠券夹具缺审计mapper及clearUnusedTerms成功返回。修正夹具并保持原断言，114项定向通过后完整重跑。随后补受限门店路由和官方EDITTING状态，最终637全过。早期日志仍在。

最终实现保护：不接受客户端merchantId选择租户；无入口/最近使用不恢复默认店；晚返回不覆盖新店；同子商户号只归一个租户；迟到审核查询不覆盖较新版本；提交不确定只查固定申请编号；签约完成不等于产品已核验；新支付撤权不更换原退款主体；装修草稿/发布/回执同事务、原请求可查、越店商品拒绝。

尚未验证：真实普通服务商适用类目、平台AppID绑定与产品权限、真实材料/进件/账户验证/签约、真实支付查单退款及公网通知；异AppID存量身份迁移；新端点完整生产Boot/HTTP/MySQL联调和顾客装修真机。本轮已依用户授权发布到 integration/stub 联调环境；不能据本报告声称真实收款已开通或直接推广至生产。具体配置见[运行说明](../engineering/runtime.md)，迁移见[v4.0.31操作说明](../db/migrations/runbook-v4.0.31-unified-platform.md)。

收尾：专属测试数据库与UI预览服务按进程身份核对后停机，数据/失败记录/成功证据保留；资源回执为 `.e2e/unified-platform-20261208/cleanup.json`。当前48篇Markdown/528链接检查通过，312条路由一致，docs/tools 13项测试通过。
