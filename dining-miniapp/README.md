# dining-miniapp

uni-app 顾客端，所有商户共用平台 AppID；只从店铺链接/扫码进入，无入口提示扫码。

当前规则见[主需求](../docs/requirements/saas-overview/prd.md)，实际落地见[项目状态](../docs/PROJECT-STATUS.md)。本次实现与限定工程验证已完成；真实微信渠道与生产部署仍须按验证记录单独执行。

构建与测试遵循[统一验证入口](../docs/testing/backend-verification.md)及本项目脚本；旧说明和证据已归[history](../docs/history/README.md)。敏感凭据仅服务端环境提供，客户端公开配置按 `.env.example`。
