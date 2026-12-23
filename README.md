# 点餐 SaaS

平台提供一个微信小程序；商户在自己的后台管理店铺、装修和收款开通；顾客通过店铺链接或扫码进入。

- [当前文档](docs/README.md) · [当前需求](docs/requirements/saas-overview/prd.md)
- [实际实现与验证状态](docs/PROJECT-STATUS.md) · [本次开发](docs/development/unified-platform-20261208/README.md)
- [架构与接口](docs/engineering/architecture.md) · [构建验证](docs/testing/backend-verification.md)
- [数据库升级](docs/db/migrations/README.md) · [部署现场](docs/engineering/runtime.md)
- [历史归档](docs/history/README.md)

<!-- docs:active docs/development/unified-platform-20261208/README.md -->

代码分为 `dining-saas`（Java后端）、`dining-platform`（平台Web）、`dining-admin`（商户Web）、`dining-miniapp`（uni-app）。需求、已实现能力、测试与真实渠道结果分别记录，不能将需求列表或旧 PASS 视作新版已完成。

本地工具：Node 22、npm锁文件、JDK17+、Maven3.9、Python3.10+。按各项目 `package.json` 和后端分层验证入口运行；敏感配置由环境提供，不把 API 私钥放入前端。开发、测试与部署的准确命令见[验证说明](docs/testing/backend-verification.md)。
