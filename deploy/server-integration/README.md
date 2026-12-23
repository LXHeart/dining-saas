# 联调环境部署模板（已脱敏）

本目录保留 systemd、Nginx、备份/切换/状态脚本、冒烟脚本和环境模板，供受控联调环境维护参考。**公网主机地址、账号凭据与真实密钥均已从仓库移除**；环境真值只存在于服务器受控文件（如 `/etc/dining/dining.env`，权限 600）。

- 当前运行信息与版本见 [运行说明](../../docs/engineering/runtime.md)；2026-12-08 部署记录见 [最新部署记录](../../docs/development/deployment-flow-20261208/README.md)。
- 历史部署与故障记录已归档，见 [history](../../docs/history/README.md)。
- 本地演示优先使用 [docs/showcase/DEMO.md](../../docs/showcase/DEMO.md) 的本地栈，不要依赖公网联调机。

## 安全现状与风险（务必读）

当前联调环境为：Nginx 三个明文 HTTP 端口（8090 API、8091 商户后台、8092 平台后台）+ `integration` profile + `DINING_MINI_GATEWAY=stub` + `DINING_PAY_GATEWAY=stub`。

- `StubWxLoginGateway` 对**任意非空 code** 都会生成 openid、任意 `pc_` 前缀手机号都会通过，等于**没有真实身份校验**；
- 明文 HTTP 会在公网传输登录密码与 JWT；
- 因此该环境**不适合作为面试演示入口**，只应用于本机/受控网络联调。

> 处置状态（2026-12-23）：仓库侧已完成脱敏（文档/配置模板中的公网 IP 改为占位、目录改名、冒烟脚本改为从环境变量读取地址）并提供了本机锁定脚本；但**从执行环境到该服务器 22/443/8090-8092 均不可达（超时），服务器端尚未操作**。请由能访问该主机的人执行 `scripts/lock-public-ports.sh`，或直接在云控制台安全组关闭 8090-8092 的公网入站；并轮换该环境的 JWT/主密钥/演示账号口令。

## scripts/lock-public-ports.sh（在服务器本机执行）

用途：把 Nginx 的 8090/8091/8092 端口收回 `127.0.0.1`（默认），或加一层 Basic Auth（可选），**只改 `/etc/nginx/conf.d/dining.conf` 这一个文件**，先备份、`nginx -t` 通过后才 reload。

```bash
sudo bash scripts/lock-public-ports.sh --check          # 只检查当前监听与配置，不改
sudo bash scripts/lock-public-ports.sh --apply          # 备份后将 listen 改为 127.0.0.1:端口 并 reload
sudo bash scripts/lock-public-ports.sh --apply --basic-auth demo   # 可选：保留公网监听但加 Basic Auth（需要 htpasswd）
sudo bash scripts/lock-public-ports.sh --rollback /etc/nginx/conf.d/dining.conf.bak.<时间戳>
```

脚本基于 Nginx 常见 Ubuntu 布局（`/etc/nginx/conf.d/`），如部署不同，请先 `--check` 核对再执行。不会触碰其他 Nginx 站点、systemd 单元或数据库。

## 其他文件

| 文件 | 说明 |
|---|---|
| `env.integration.example` | integration 环境变量模板（占位值；stub 网关仅限本机/受控联调） |
| `nginx/dining.conf` | 三端口 Nginx 模板（示例 server_name，不含真实主机地址） |
| `scripts/activate.sh` / `backup.sh` / `status.sh` | 发布切换、数据库备份与状态检查（按实际路径与受控环境使用） |
| `scripts/bootstrap-accounts.py` | 仅在 `admin_user`/`platform_user` 皆空时创建初始管理员（本地演示请用 `scripts/demo-up.sh`） |
| `scripts/smoke.py` | 外网 HTTP 冒烟；运行前必须设置 `DINING_SMOKE_ORIGIN`（如 `https://demo.example.invalid`），脚本内不再硬编码主机 |
| `systemd/dining-saas.service` | 后端 systemd 单元模板 |

## 发布注意

- 发布前校验明确候选、数据库身份、备份及迁移后置；**不能使用旧的重灌 seed 脚本更新非空库**。
- 回退需同时核对应用与环境配置的兼容，数据库不自动回滚；有在途支付/退款必须保留原模式与可查询凭据。
- 脚本语法/进程健康不替代业务链验证。
