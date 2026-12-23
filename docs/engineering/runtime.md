# 当前运行与部署说明

2026-12-08 18:29（北京时间），后续修复已部署为 `release-20261208-flow-b01aa6c9e408`：平台登录分流、平台代备审核截图、统一顾客事务校验与服务商回调修复已生效，[v4.0.32扩列](../db/migrations/runbook-v4.0.32-partner-notify-token.md)已执行。当前服务正常，61 项部署冒烟、10 项外网检查及 5 项浏览器检查通过，见[最新部署记录](../development/deployment-flow-20261208/README.md)。工作区修复已于 2026-12-23 提交并推送（当前演示版本见根 README 与 tag `v1.0-interview-demo`）；早先发布 `release-20261208-flow-b01aa6c9e408` 仍对应当时快照。

平台后台 `:8092`，商户后台 `:8091`，API `:8090`（公网主机地址已从仓库移除）；后端回环 `127.0.0.1:18090`。使用 integration 和显式微信/支付 stub；真实服务商未配置，环境文件保持不变。原发布 `release-20261208-unified-1236809` 已保留，先前验证与 v4.0.31 迁移见[历史部署记录](../development/deployment-unified-20261208/README.md)。

本地前端按各端 package.json 运行。商户/平台代理由 shell 的 DINING_DEV_PROXY 设置；小程序真实模式指定 VITE_API_BASE_URL 和平台 VITE_APP_ID。VITE_* 会进入客户端，只能存公开值。

后端由受控环境提供数据库身份、JWT/主密钥与平台微信/服务商凭据。真实模式不得使用 stub 或假审核成功。生产升级前核目标身份、当前发布、备份和迁移后置；旧支付/退款和在途交易保留原模式恢复。部署脚本见[部署目录](../../deploy/server-integration/README.md)，使用前按本次候选核验，不能重放旧脚本冒充新发布。

2026-12-08统一入口、服务商进件与装修已发布到联调服务器。工程结果见[验证报告](../testing/acceptance-report.md)，本轮仅有限 HTTP 冒烟通过，不能视为真实微信或整体业务验收。

本联调库已完成 v4.0.31 和 v4.0.32 增量；其他目标升级时先核执行状态，按[v4.0.31迁移](../db/migrations/runbook-v4.0.31-unified-platform.md)和[v4.0.32迁移](../db/migrations/runbook-v4.0.32-partner-notify-token.md)，再按 `dining-saas/.env.example` 配置。Spring不自动读取.env，运行器必须注入环境变量或外置配置。统一应用：DINING_PLATFORM_APPID、DINING_PLATFORM_APP_SECRET、DINING_PLATFORM_PUBLISHED_VERSION（仅填写实际已发布版本）。服务商：DINING_PAY_PARTNER_ENABLED、MCH_ID、APPID、API_V3_KEY、PRIVATE_KEY、CERTIFICATE_SERIAL、WECHAT_PUBLIC_KEY、WECHAT_SERIAL、SETTLEMENT_ID、QUALIFICATION_TYPE，后缀均带DINING_PAY_PARTNER_前缀。公开回调前缀使用DINING_PUBLIC_BASE_URL；签名/验签材料保存于受保护服务端配置。

`dining.pay.partner.product-authorizations` 使用外置YAML映射，键为真实sub_mchid，值为实际产品开通与本平台AppID绑定的核验证据引用；配置只表示平台已核查，不能伪造微信授权。示例不含真实值：

```yaml
dining:
  pay:
    partner:
      product-authorizations:
        "SUB_MCHID": "approved-evidence-reference"
```

VITE_APP_ID、manifest.json的mp-weixin.appid、服务端平台AppID和服务商appid必须一致；现有manifest保留原开发AppID，发布前必须核为平台账号，不自动创建账号或更换账号。`VITE_USE_MOCK=true`仅本地；VITE_DEFAULT_SHOP_ID已去掉。新后台的“店铺入口”给小程序页面路径，需通过平台小程序消息分享/桌码进入，不把页面路径当普通HTTPS链接。

审核页面截图由平台在“商户详情 → 收款审核截图”准备，商户可补充。双方共用申请版本锁，平台修改后商户重新读取；不会覆盖未保存修改或正在审核的材料。平台入口只显示截图标识/数量，不暴露身份或银行表单；截图原图仍由准备人员留存，当前不提供云端原图预览。

默认要求本商户的页面截图或设计稿，最多 5 张。仅当运营已核验该商户在当前平台 AppID 内有完整上线经营页面时，可用服务端外置配置登记 `dining.pay.partner.mini-program-live-evidence`：键必须同时包含 AppID 与商户 ID，值为实际证据引用。配置示例：

```yaml
dining:
  pay:
    partner:
      mini-program-live-evidence:
        "[wx0123456789abcdef:12345]": "store-scene-review-reference"
```

Spring Map 特殊字符键使用方括号保留冒号。无证据、空证据、更换 AppID 或商户均恢复截图要求；不能仅凭平台已发布版本跳过材料。产品支付授权与页面上线证据分别核验，不互相替代。

进件入口目前支持企业/个体工商户、法人管理员和身份证、最多4名受益所有人，企业需对公账户；行业资质、结算规则、类目和产品授权由平台按实际账号核验。EDITTING/REJECTED可修改原申请，SUBMITTING/QUERY_REQUIRED查询原编号，CANCELED暂需联系平台处置。服务商尚未配置时允许保存草稿，禁止提交及材料上传。

独立测试实例为本轮3472/audit_unified_20261208，升级演练另用同实例audit_unified_20261208_upgrade；只包含合成数据。退出时停机保留数据及证据，不恢复为生产使用。运行元数据在 `.e2e/fixes/unified-platform-20261208/mysql-environment.json`，凭据保留私有临时目录，不在仓库。
