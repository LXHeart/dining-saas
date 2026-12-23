# 01 · 项目总览

> 面向外部读者（面试官/HR）的主线文档。读完本篇约 3 分钟即可知道：它是什么、给谁用、有什么、做到什么程度。
> 相关：[根 README](../README.md) · [02 核心链路](../showcase/02-flows.md) · [03 取舍与边界](03-tradeoffs-and-limits.md)

## 一句话定位

一个面向中小餐饮商家的**多租户点餐 SaaS**：平台建一个统一 AppID 的微信小程序，商户入驻后用自己的后台管理门店/菜单/桌台/装修/收款开通；顾客扫桌码或店铺入口进入、点餐支付；平台后台负责商户开通、服务商收款进件与权益查询。

**项目性质**：求职展示用的个人作品，大量使用 AI 辅助开发。功能面宽、关键链路有自动化与本地实测，但真实微信渠道与生产验证尚未完成，属于**诚实标注边界的半成品**。

## 角色与使用路径

| 角色 | 端 | 做什么 |
|---|---|---|
| 平台运营 | `dining-platform`（Vue 3，端口 5174） | 查看商户、开通/审核、代备收款审核截图、查看权益与操作日志 |
| 商户管理员/店员/后厨 | `dining-admin`（Vue 3，端口 5173） | 菜品/SKU/库存、桌台桌码、店铺装修发布、收银/退款审批、KDS、报表、会员、收款开通 |
| 顾客 | `dining-miniapp`（uni-app → 微信小程序） | 扫码进入 → 登录 → 选人数/绑桌 → 加购 → 确认订单 → 支付 → 查看订单 |
| 服务端 | `dining-saas`（Spring Boot 3.4.5） | 四端共用一套 API；多租户、权限、交易、支付/退款、对账、装修、KDS |

## 规模与技术栈（实测口径）

| 子工程 | 技术栈 | 规模 | 当前验证状态 |
|---|---|---|---|
| `dining-saas` | Spring Boot 3.4.5 / Java 17、MyBatis-Plus 3.5.9、MySQL 8、JWT、WebSocket、AES-GCM | 主代码 494 个 Java 文件 / 约 5.0 万行；16 个业务模块、54 个 Controller、315 条路由；测试 337 个文件 / 1,863 个 `@Test` | 离线编译通过；已登记 logic 全选集 648 项 + MySQL 专项 7 项通过；本地 HTTP/Boot/MySQL 冒烟通过 |
| `dining-admin` | Vue 3.5 + Vite 5 + Pinia + Tailwind（纯 JS） | 51 个页面、42 个测试脚本 | `test:logic` 447 通过；构建成功 |
| `dining-platform` | Vue 3.5 + Vite 5 + Pinia + Tailwind（纯 JS） | 19 个页面、6 个测试脚本 | `test:logic` 111 通过；构建成功 |
| `dining-miniapp` | uni-app 3 / Vue 3 → `mp-weixin` | 15 个页面、23 个测试脚本 | `test:logic` 510 通过；构建成功（391.7 KB） |
| 数据库 | MySQL 8.0，单库 | DDL v4 共 112 张表；迁移脚本 v4.0.4 → v4.0.32 | 文档校验 315 条路由映射通过 |

> 说明：「1723 项本地自动化」= 商户 447 + 平台 111 + 小程序 510 + 后端 logic 648 + 独立 MySQL 7，数字自洽。真实微信/真机**不在这 1723 项里**。

## 截图

> 截图来自 2026-12-08 的本地隔离回归（本地 Vite + 真实 Spring Boot + MySQL，小程序在微信开发者工具内运行真实构建）；登录为 stub 网关、支付为本地签名替身，画面中的店铺与商品为合成测试数据。

| 商户后台 · 店铺装修（草稿/发布、模板与主题） | 小程序 · 无入口扫码引导 |
|---|---|
| ![商户装修](images/admin-design-published.jpg) | ![无入口](images/mini-no-entry.jpg) |

| 小程序 · 已发布装修渲染首页 | 小程序 · 购物车 |
|---|---|
| ![装修渲染](images/mini-published-design.jpg) | ![购物车](images/mini-cart.jpg) |

| 小程序 · 确认订单（服务端签名报价） | 后厨 KDS · 已完成票据 |
|---|---|
| ![确认订单](images/mini-confirm.jpg) | ![后厨KDS](images/kitchen-finished.jpg) |

| 商户后台 · 收款开通（服务商进件材料） | 平台后台 · 收款审核截图代备 |
|---|---|
| ![收款开通](images/merchant-onboarding.jpg) | ![审核截图](images/platform-materials.jpg) |

| 小程序 · 装修首页最终态 |
|---|
| ![装修首页](images/mini-design-final.jpg) |

## 技术地图（从哪读起）

| 关注点 | 代码入口 | 文档 |
|---|---|---|
| 多租户隔离 | `dining-saas/src/main/java/com/dining/saas/config/MybatisPlusConfig.java`、`security/AuthInterceptor.java`、`security/ShopScopeResolver.java` | [architecture.md](../engineering/architecture.md) |
| 支付回调与确认 | `module/pay/service/WxpayNotifyService.java`、`PayConfirmTxService.java` | [02-flows.md](02-flows.md) |
| 幂等 | `idempotent/IdempotentAspect.java`（19 处 `@Idempotent`） | [03-tradeoffs-and-limits.md](03-tradeoffs-and-limits.md) |
| 金额与结算 | `module/order/engine/SettlementEngine.java`、`MoneyMath` | [02-flows.md](02-flows.md) |
| 统一 AppID 与入口 | `module/mini/service/ShopEntryService.java`、`module/mini/gateway/StubWxLoginGateway.java` | [03-tradeoffs-and-limits.md](03-tradeoffs-and-limits.md) |
| 配置守卫 | `config/ProdConfigGuard.java` | [runtime.md](../engineering/runtime.md) |
| 数据库 | `docs/db/点餐SaaS系统-DDL-v4.sql`、`docs/db/migrations/` | [migrations/README.md](../db/migrations/README.md) |

## 真实边界（必读）

- **没有接入真实微信商户**：登录网关与支付网关在演示/联调里是 stub 或本地签名替身；真实登录、进件/签约、扣款/退款、公网回调均未执行。
- **平台订阅/合同/出账**：读取与权益校验已实现；套餐变更与自动出账写入入口**关闭（3013）**，合同按线下签约 + 种子数据配置。
- **单实例部署**：进程内状态与单机定时任务是已知限制，多实例扩展点见 [03-tradeoffs-and-limits.md](03-tradeoffs-and-limits.md)。
- 完整清单见根 README 的「已验证 / 未验证 / 明确不做」。
