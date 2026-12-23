# 本地演示手册（DEMO）

> 目标：换一台机器只用 Docker + Node 22（+ JDK 17 用于手动回退）就能起演示栈。**任何支付都是本地 stub / 本地签名替身，不产生真实资金流。**
>
> 当前状态（2026-12-23）：一键演示脚本已随仓库提供，但**尚未在 Docker 环境实测**（提交前为避免擅自启动本机 Docker 未运行）。若 `make demo-up` 失败，请按文末「手动步骤」回退，并把失败信息记录下来。

## 0. 前置条件

- Docker Desktop（含 `docker compose`）或 Linux Docker Engine
- Node 22（`.nvmrc`）用于起两个前端；JDK 17 仅手动回退时需要
- 微信开发者工具（导入小程序产物时）

## 1. 一键启动（推荐）

```bash
cp .env.demo.example .env.demo     # 首次；可留空，脚本会自动生成随机密钥写入 .env.demo（已 gitignore）
make demo-up                       # 起 MySQL 8（自动导入 DDL + A 档 seed）→ 构建并起后端 → 创建演示账号
make demo-web                      # 另开终端：商户后台 http://127.0.0.1:5173，平台后台 http://127.0.0.1:5174
```

`make demo-up` 完成后会打印本次生成的演示账号（密码来自 `.env.demo`，**不入库**）：

- 商户后台：商户号 `M00000001`，账号 `DEMO_ADMIN_USERNAME`（默认 `demo_admin`）/ 密码 `DEMO_ADMIN_PASSWORD`
- 平台后台：账号 `DEMO_PLATFORM_USERNAME`（默认 `demo_platform`）/ 密码 `DEMO_PLATFORM_PASSWORD`
- 演示门店：`990200000000000301`（A 档测试门店）；桌台 `A01`，桌码 token `A-TIER-A01-8F3K2M`；招牌商品「招牌牛肉饭」1800 分
- 小程序 AppID：`wxf4ae013f03f2847c`（与 `dining-miniapp/src/manifest.json` 一致）

结束后：

```bash
make demo-down        # 停止容器，保留 MySQL 数据卷
make demo-reset       # 清空数据卷并重建（会重新导入 DDL + seed 并重生成账号）
```

> 安全提醒：演示栈的 `DINING_MINI_GATEWAY=stub` 会对任意非空 code 生成身份，**只能绑定 127.0.0.1 使用，禁止直接映射公网**。`docker-compose.yml` 只把 MySQL 与后端端口映射到 `127.0.0.1`。

## 2. 小程序端演示

```bash
cd dining-miniapp
npm ci
VITE_USE_MOCK=false VITE_API_BASE_URL=http://127.0.0.1:8080 VITE_APP_ID=wxf4ae013f03f2847c npm run build:mp-weixin
```

用微信开发者工具导入 `dining-miniapp/dist/build/mp-weixin`，并在「详情 → 本地设置」勾选「不校验合法域名、web-view（业务域名）、TLS 版本以及 HTTPS 证书」（仅本地演示）。

演示入口两种：

1. 商户后台 → 店铺装修 → 「店铺入口」/桌台桌码：拿到页面路径或入口 token，粘贴/扫码进入；
2. 直接打开（无入口）：应显示「扫码进入店铺」引导页，不自动进入上次店铺。

> `VITE_USE_MOCK=true` 是离线兜底（不连后端），只有后端不可用且必须演示界面时使用，并主动说明是 mock 数据。

## 3. 演示路径（8~12 分钟）

| 步骤 | 在哪端 | 操作 | 要说明的点 |
|---|---|---|---|
| 1 | 商户后台 `:5173` | 登录 → 经营概览 | JWT 含权限点与令牌版本；后端每请求回查账号/商户状态，停用或改密旧 token 立即失效 |
| 2 | 商户后台 | 菜品/SKU/改价售罄/库存 | 菜品、规格、库存、可售性四层由服务端校验 |
| 3 | 商户后台 | 桌台 → 桌码 → 店铺入口 | 桌码是随机 token，不暴露自增 ID；无入口只提示扫码 |
| 4 | 商户后台 | 店铺装修：模板 → 拖拽 → 改主题/商品 → 预览 → 保存草稿 → 发布 | 草稿与线上版本分离；发布带版本并发检查与幂等回执；越店商品被拒 |
| 5 | 小程序 | 扫码/入口 → 选人数 → 菜单加购 → 购物车 → 确认订单 | 报价由服务端生成并签名，下单带 Idempotency-Key；结算顺序固定 |
| 6 | 小程序 | 确认支付（stub 模拟成功） | 主动说明是本地替身；真实回调验签/解密在 `WxpayNotifyService` |
| 7 | 商户后台 → 后厨 KDS | KDS 实时看到新票 → 接单 → 制作 → 完成 | 握手独立校验 JWT、权限点与令牌版本 |
| 8 | 商户后台 → 收银/退款 | 发起退款（申请与审批不同账号）→ 确认退款 | 退款沿原通道与固定计划；未知结果只查原单 |
| 9 | 平台后台 `:5174` | 商户列表 → 详情 → 收款审核截图 → 操作日志 | 平台不直接改商户数据；代操作有专门权限与审计；截图用版本锁防覆盖 |
| 10 | 收尾 | 打开代码：`MybatisPlusConfig` / `WxpayNotifyService` / `PayConfirmTxService` / `IdempotentAspect` | 留时间给追问 |

> 不要点击平台商户详情里的「套餐变更/自动出账」——写入入口关闭（3013），页面已改为只读提示。

## 4. 手动步骤（一键脚本失败时回退）

```bash
# 4.1 起 MySQL 8（示例；端口避开本机 3306）
docker run -d --name y2-demo-mysql -p 127.0.0.1:13306:3306 \
  -e MYSQL_ROOT_PASSWORD=demo_root_pw -e MYSQL_DATABASE=dining_saas mysql:8.0

# 4.2 等健康后导入 DDL + seed（DDL 自带 CREATE DATABASE/USE dining_saas；空库直接跑，不重放 migrations）
docker exec -i y2-demo-mysql mysql -uroot -pdemo_root_pw < "docs/db/点餐SaaS系统-DDL-v4.sql"
docker exec -i y2-demo-mysql mysql -uroot -pdemo_root_pw < deploy/a-tier/sql/01-seed-a-tier.sql

# 4.3 生成演示账号（bcrypt 哈希；不写死密码）
#     可用 htpasswd -bnBC 10 "" "$PASSWORD" | tr -d ':\n' 生成 $2y$ 哈希（Spring BCryptPasswordEncoder 接受）
#     SQL 模板见 deploy/demo/create-demo-accounts.sql

# 4.4 起后端（JDK 17）
cd dining-saas
SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:13306/dining_saas?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true' \
DB_USERNAME=root DB_PASSWORD=demo_root_pw \
JWT_SECRET='<32 字节以上随机串>' DINING_MASTER_KEY='<openssl rand -base64 32>' \
DINING_MINI_GATEWAY=stub DINING_PAY_GATEWAY=stub DINING_PAY_REQUIRE_CONFIG_ON_ORDER=false \
DINING_PUBLIC_BASE_URL=http://127.0.0.1:8080 DINING_PLATFORM_APPID=wxf4ae013f03f2847c \
mvn -q spring-boot:run

# 4.5 起两个前端（另开终端）
DINING_DEV_PROXY=http://127.0.0.1:8080 npm --prefix dining-admin run dev
DINING_DEV_PROXY=http://127.0.0.1:8080 npm --prefix dining-platform run dev
```

## 5. 常见问题

- **登录 401/403**：检查 `manifest.json` 的 appid、`VITE_APP_ID`、`DINING_PLATFORM_APPID` 与数据库 `merchant_miniapp.appid` 是否一致（当前均为 `wxf4ae013f03f2847c`）。
- **下单报 3013 或权益错误**：seed 未成功导入（缺少 A 档合同/权益闸门）；重跑 `deploy/a-tier/sql/01-seed-a-tier.sql`。
- **端口冲突**：演示脚本默认后端 `127.0.0.1:8080`、MySQL `127.0.0.1:13306`、前端 5173/5174；可在 `.env.demo` 改 `DEMO_API_PORT`/`DEMO_MYSQL_PORT`（注意同步 `VITE_API_BASE_URL` / `DINING_DEV_PROXY`）。
- **小程序路径含中文/空格导致测试失败**：请用纯 ASCII 路径克隆/运行（测试脚本已尽量改用 `fileURLToPath`，但历史脚本仍有残留）。
- **不想用 Docker**：按「手动步骤」；或只跑自动化测试（见根 README「方式 B」）。
