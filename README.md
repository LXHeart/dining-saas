# 点餐 SaaS · 多租户餐饮点餐系统

> 面向中小餐饮商家的多租户点餐 SaaS：一套 **Spring Boot 后端** + 一个 **平台统一 AppID 的微信小程序**（uni-app）+ **商户后台**（Vue 3）+ **平台运营后台**（Vue 3），覆盖「商户开通 → 门店/桌台/菜单 → 顾客扫码点餐 → 微信支付（直连/服务商两种模式）→ 后厨 KDS → 退款/对账/会员储值/装修发布」的完整链路。
>
> **项目性质**：这是我找工作中用于展示工程能力的个人作品，开发过程大量使用 AI 辅助编码与审阅。它是一个**功能面很宽、关键链路有自动化与本地实测、但真实微信渠道与生产验证尚未完成的半成品**——下面的「已验证 / 未验证 / 明确不做」写明了边界，不夸大成熟度。

[![Java](https://img.shields.io/badge/Java-17-important.svg?logo=openjdk)](#快速开始)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.5-6DB33F.svg)](dining-saas/pom.xml)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D.svg?logo=vuedotjs)](#仓库结构)
[![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1.svg?logo=mysql)](#仓库结构)
[![Tests](https://img.shields.io/badge/自动化-1723%20项%20(本地)-brightgreen.svg)](docs/testing/acceptance-report.md)

| 商户后台 · 店铺装修（草稿/发布） | 小程序 · 确认订单（服务端签名报价） | 后厨 KDS（WebSocket 实时票据） | 平台 · 收款审核截图 |
|---|---|---|---|
| ![店铺装修](docs/showcase/images/admin-design-published.jpg) | ![确认订单](docs/showcase/images/mini-confirm.jpg) | ![后厨KDS](docs/showcase/images/kitchen-finished.jpg) | ![收款审核截图](docs/showcase/images/platform-materials.jpg) |

更多截图（无入口扫码引导、菜单/购物车、装修渲染、商户收款开通）见 [docs/showcase](docs/showcase/01-overview.md#截图)。

---

## 业务全景

```mermaid
flowchart LR
    subgraph Clients["客户端"]
        MP["微信小程序<br/>uni-app → mp-weixin<br/>顾客点餐"]
        AD["商户后台<br/>Vue3 + Vite<br/>门店经营"]
        PL["平台后台<br/>Vue3 + Vite<br/>平台运营"]
    end

    subgraph Backend["dining-saas · Spring Boot 3.4.5"]
        AUTH["身份与权限<br/>JWT + RBAC + 门店范围"]
        BIZ["业务模块（16 个）<br/>商户/门店/菜品/桌台/装修<br/>订单/结算/支付/退款/会员资产<br/>后厨 KDS / 报表 / 异常工作台"]
        PLAT["平台模块<br/>商户开通 / 服务商进件<br/>权益合同 / 收款审核"]
        GW["网关适配<br/>微信登录 / 微信支付"]
    end

    DB[("MySQL 8.0<br/>112 张表")]
    WX["微信平台（未接入真实商户）"]

    MP --> AUTH
    AD --> AUTH
    PL --> AUTH
    AUTH --> BIZ
    AUTH --> PLAT
    BIZ --> DB
    PLAT --> DB
    BIZ --> GW
    GW -.-> WX
```

> 当前为**单实例部署**；报表防刷、定时任务、KDS 推送是有意保留的进程内实现，多实例扩展点见 [docs/showcase/03-tradeoffs-and-limits.md](docs/showcase/03-tradeoffs-and-limits.md)。

## 核心链路

### 1) 扫码点餐：入口定位 → 服务端报价 → 幂等下单

```mermaid
sequenceDiagram
    participant U as 顾客（小程序）
    participant S as dining-saas
    participant D as MySQL
    U->>S: 扫码进入（桌码 qr_token / 店铺入口 token）
    S->>D: 解析入口 → 定位商户/门店/桌台（不信任客户端传 merchantId）
    U->>S: wx.login code → 登录（平台统一 AppID）
    S->>S: 登录网关换 openid → 建/查本商户会员身份
    U->>S: 加购 → 预览/提交订单（携带 Idempotency-Key + 报价签名）
    S->>S: SettlementEngine 固定顺序：会员价→券→付费卡→积分→储值→微信补差
    S->>S: 校验 OrderQuoteProof 签名，防客户端改价
    S->>S: IdempotentAspect：占位 → 执行 → 同事务落提交凭证
    S->>D: 订单 + 明细 + 支付单（通道快照）
    S-->>U: 返回订单与支付参数
```

### 2) 支付回调：验签解密 → 交叉校验 → 单事务确认

```mermaid
sequenceDiagram
    participant W as 微信支付（本地为签名替身）
    participant N as WxpayNotifyService
    participant T as PayConfirmTxService
    participant D as MySQL
    W->>N: 回调通知（密文 + 签名头）
    N->>D: 1. 落原始报文日志
    N->>D: 2. 按高熵 notify_token 定位商户
    N->>N: 3. 验签（含 ±300s 时间戳）→ 4. AES-GCM 解密
    N->>N: 5. mchid/sub_mchid/appid 交叉校验 → 6. 金额逐分比对 → 7. 幂等
    N->>T: 8. 原子确认（支付单 0→1 + 订单/储值/开卡销账）
    T->>D: 同一事务提交；迟到支付生成补偿退款单
```

### 3) 退款：原通道原路由，三段式状态机

```mermaid
flowchart LR
    A[退款申请<br/>申请人与审批人分离] --> B[按原支付事实<br/>锁定通道与路由]
    B --> C[事务：落退款单<br/>状态 CREATED]
    C --> D[外呼微信退款<br/>不包进数据库事务]
    D -->|明确受理| E[事务：记录受理事实]
    D -->|结果未知| F[保持 SEND_UNKNOWN<br/>只查原单，不换配置重发]
    E --> G[退款回调验签 → 完成]
    F --> G
```

## 值得一说的技术点

1. **多租户隔离：不信任客户端传的 `merchantId`**  
   [MybatisPlusConfig.java](dining-saas/src/main/java/com/dining/saas/config/MybatisPlusConfig.java) 用 MyBatis-Plus 租户拦截器自动给 SQL 追加 `merchant_id`，取不到租户直接抛错；[AuthInterceptor.java](dining-saas/src/main/java/com/dining/saas/security/AuthInterceptor.java) 每个请求回查账号状态、令牌版本、商户状态并重算权限点与门店范围；[ShopScopeResolver.java](dining-saas/src/main/java/com/dining/saas/security/ShopScopeResolver.java) 约束门店集合。

2. **支付回调 8 步校验 + 单事务原子确认**  
   [WxpayNotifyService.java](dining-saas/src/main/java/com/dining/saas/module/pay/service/WxpayNotifyService.java) 依次落原始报文、`notify_token` 认商户、验签、AES-GCM 解密、主体交叉校验、金额比对、幂等、业务确认；[PayConfirmTxService.java](dining-saas/src/main/java/com/dining/saas/module/pay/service/PayConfirmTxService.java) 在同一事务里完成「支付单已付 + 订单/储值/购卡销账」，迟到支付生成补偿退款单。

3. **请求级幂等切面：占位 + 提交凭证 + 执行栅栏**  
   [IdempotentAspect.java](dining-saas/src/main/java/com/dining/saas/idempotent/IdempotentAspect.java) 用唯一键占位、结果与业务同事务落 `idempotent_commit`，租约过期也要先确认没有提交凭证才能接管，避免「超时重试重复执行」。共 19 处 `@Idempotent`（下单、加菜、结账、领券、退款等）。

4. **金额安全：统一「分」+ 纯函数结算引擎**  
   [SettlementEngine.java](dining-saas/src/main/java/com/dining/saas/module/order/engine/SettlementEngine.java) 无状态纯函数，预览与真实下单共用同一份逻辑，优惠顺序固定；金额用 `long` 分与 `Math.addExact`/`BigInteger` 防溢出，报价由服务端 HMAC 签名绑定租户/用户/门店/桌台。

5. **统一 AppID 下的多租户身份与装修发布**  
   [ShopEntryService.java](dining-saas/src/main/java/com/dining/saas/module/mini/service/ShopEntryService.java) 用服务端签发的高熵入口定位商户，无入口只提示扫码（不自动落「上次那家店」）；[ProdConfigGuard.java](dining-saas/src/main/java/com/dining/saas/config/ProdConfigGuard.java) 在 prod 启动时拒绝 stub 网关、占位域名、短密钥；装修采用草稿/发布版本模型，顾客端读取已发布版本。

## 仓库结构

```text
dining-saas/       Spring Boot 3.4.5 后端（Java 17，16 模块 / 54 Controller / 315 路由 / 112 表）
dining-admin/      商户后台（Vue 3 + Vite 5 + Pinia + Tailwind，纯 JS）
dining-platform/   平台运营后台（Vue 3 + Vite 5，独立工程）
dining-miniapp/    顾客端小程序（uni-app 3 → mp-weixin）
deploy/            部署脚本与模板（deploy/server-integration 为脱敏后的联调部署模板）
docs/              现行文档（需求/架构/接口/数据库/测试）+ docs/showcase（面向读者主线）+ docs/history（归档说明）
scripts/           本地演示栈脚本（demo-up / demo-web / demo-down）
docker-compose.yml 本地演示栈：MySQL 8 + 后端（需 Docker）
Makefile           常用入口（演示栈、测试、文档校验）
```

## 3 分钟演示

按 [docs/showcase/DEMO.md](docs/showcase/DEMO.md) 的步骤启动本地演示栈后，按下面顺序演示即可：

1. 商户后台登录 → 经营概览（JWT + 权限点 + 门店范围）
2. 菜品/SKU/库存 → 桌台与桌码 → 店铺装修（拖拽、预览、保存草稿、发布）
3. 小程序扫桌码/入口 → 选人数 → 菜单加购 → 确认订单（服务端签名报价）
4. 确认支付（stub 网关模拟）→ 后厨 KDS 实时出票 → 接单/制作/完成
5. 收银/退款（申请与审批不同账号）→ 平台后台查商户详情/收款审核截图/操作日志
6. 打开代码讲 5 个技术点（见上）

> 演示话术与口径见 [docs/showcase/03-tradeoffs-and-limits.md](docs/showcase/03-tradeoffs-and-limits.md)；面试前务必先读「已验证 / 未验证 / 明确不做」。

## 快速开始

**环境要求**（固定版本，避免踩坑）：**JDK 17**（不是「17+」：JDK 23+ 下 Mockito/ByteBuddy 可能初始化失败，项目的 CI 与演示均用 JDK 17）、Maven 3.9、Node 22（`.nvmrc`）、Python 3.10+（文档校验/后端验证脚本）。

### 方式 A：本地演示栈（一条命令，需要 Docker）

```bash
cp .env.demo.example .env.demo       # 首次：按注释填入或留空由脚本生成随机密钥
make demo-up                         # 起 MySQL 8（自动导入 DDL + seed）→ 起后端 → 生成演示账号
make demo-web                        # 另开终端：起商户后台 :5173 与平台后台 :5174
make demo-down                       # 停止（保留数据卷；make demo-reset 清库重建）
```

> 说明：演示栈脚本（`docker-compose.yml`、`scripts/demo-*.sh`、`Makefile`）已随仓库提供，但本次提交前**未在 Docker 环境实测**（为避免擅自启动本机 Docker）；首次使用如遇问题请按 [docs/showcase/DEMO.md](docs/showcase/DEMO.md) 的手动步骤回退。任何支付均为本地 stub / 本地签名替身，不产生真实资金流。

### 方式 B：只跑自动化测试与构建（当前已验证路径）

```bash
# 三端逻辑测试（Node 22；小程序测试请放在纯 ASCII 路径下）
(cd dining-admin && npm ci && npm run test:logic)       # 447 通过
(cd dining-platform && npm ci && npm run test:logic)    # 111 通过
(cd dining-miniapp && npm ci && npm run test:logic)     # 510 通过

# 三端构建
(cd dining-admin && npm run build)
(cd dining-platform && npm run build)
(cd dining-miniapp && VITE_USE_MOCK=true npm run build:mp-weixin)

# 后端（JDK 17）
(cd dining-saas && mvn -o -q -DskipTests test-compile)   # 编译
(cd dining-saas && mvn -o -q -Dtest=SettlementEngineTest,EntitlementSnapshotCodecTest,ShopCalendarRulesTest test)

# 文档与路由一致性校验
python3 docs/tools/inventory.py --check
python3 docs/tools/check_docs.py --evidence-index docs/testing/external-evidence.json
```

本次审阅/整理时实测：三端逻辑测试 447 / 111 / 510 全过，三端构建成功（小程序 mp-weixin 391.7 KB），后端编译与抽样单测通过（JDK 25 下 3 项 Mockito 用例失败，CI/JDK 17 通过），文档校验通过（315 条路由映射、活动文档链接一致）。完整记录见 [docs/testing/flow-repair-20261208.md](docs/testing/flow-repair-20261208.md) 与 [docs/PROJECT-STATUS.md](docs/PROJECT-STATUS.md)。

## 已验证 / 未验证 / 明确不做

| 维度 | 已验证（有代码与本地/集成证据） | 未验证（不要在简历/口述中宣称） |
|---|---|---|
| 后端 | 离线编译；已登记 logic 全选集 648 项 + 独立 MySQL 专项 7 项通过；本地 HTTP/Boot/MySQL 冒烟通过 | 生产环境全量回归、多实例部署、性能压测 |
| 前端三端 | 商户 447 / 平台 111 / 小程序 510 项逻辑测试通过；三端构建成功；本地 Vite + 真实 Boot + MySQL 浏览器走查 | 真机兼容性矩阵、无障碍/国际化 |
| 下单/支付/退款 | 本地用**真实 RSA/AES-GCM 签名**与**本地签名通知替身**跑通协议、验签、幂等、事务与退款状态机 | **真实微信商户号、服务商进件/签约、真实扣款/退款、公网回调**均未接入与执行，没有发生过真实资金流 |
| 小程序 | 微信开发者工具内真实构建与本地接口走查（stub 登录网关 + 模拟支付返回值） | 真实 wx.login 凭据、真机扫码、合法 HTTPS 域名下的真机体验 |
| 平台计费 | 权益合同读取/校验、套餐快照与哈希校验、账单查询 | **套餐变更/自动出账写入入口关闭（返回 3013）**，合同按线下签约由 SQL 种子配置；演示时不要点 |
| 文档 | 315 条路由由脚本从源码生成并校验；check_docs 校验活动文档链接 | —— |

**明确不做 / 主动取舍**（与「漏做」区分）：真实微信商户进件与签约、真机验收、小票打印（仅字段枚举残留）、多实例/分布式锁改造、平台合同在线写入（当前由线下合同 + 种子配置）、公网在线演示站（不安全，已从仓库移除公网地址）。

### 统一口径（面试可直接用）

> 「订单→支付→退款链路在本地用真实 RSA/AES-GCM 签名与本地签名通知跑通了协议与事务；没有真实微信商户，所以**没有发生真实资金流**。平台订阅/合同/出账的写入入口按线下签约流程保留、界面未开放。异 AppID 的存量顾客身份迁移也还没做。」

## 文档入口

- 面向读者主线（先读这三篇）：[01 项目总览](docs/showcase/01-overview.md) · [02 核心链路时序](docs/showcase/02-flows.md) · [03 取舍与边界](docs/showcase/03-tradeoffs-and-limits.md)
- 演示手册：[docs/showcase/DEMO.md](docs/showcase/DEMO.md)
- 现行文档导航：[docs/README.md](docs/README.md)
- 架构与接口：[docs/engineering/architecture.md](docs/engineering/architecture.md) · [docs/api/接口路由.generated.md](docs/api/接口路由.generated.md)
- 需求：[docs/requirements/saas-overview/prd.md](docs/requirements/saas-overview/prd.md)
- 测试与验证：[docs/testing/backend-verification.md](docs/testing/backend-verification.md) · [docs/testing/acceptance-report.md](docs/testing/acceptance-report.md)
- 运行与部署：[docs/engineering/runtime.md](docs/engineering/runtime.md) · [deploy/server-integration/README.md](deploy/server-integration/README.md)
- 历史归档说明：[docs/history/README.md](docs/history/README.md)

## 安全与边界声明

- 仓库不含任何真实凭据；`.env*` 模板均为占位值，测试里的私钥/证书为测试代码运行时动态生成。
- 演示环境使用 `DINING_MINI_GATEWAY=stub`（任意非空 code 可换身份）与 `DINING_PAY_GATEWAY=stub`，**仅供本机/受控联调，禁止直接暴露公网**；生产 profile 由 `ProdConfigGuard` 拒绝此类配置。
- 联调服务器模板与锁定脚本见 [deploy/server-integration/README.md](deploy/server-integration/README.md)。
