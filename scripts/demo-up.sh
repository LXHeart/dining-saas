#!/usr/bin/env bash
# 一键启动本地演示栈：MySQL 8（DDL + A 档 seed）→ 后端（stub 网关）→ 演示账号。
# 注意：本脚本不会替你启动 Docker Desktop；若 Docker 未运行会直接报错退出。
# 任何支付都是本地 stub 替身，不产生真实资金流；端口只绑定 127.0.0.1。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
RESET=0
case "${1:-}" in
  --reset) RESET=1 ;;
  "") ;;
  *) echo "用法: $0 [--reset]" >&2; exit 2 ;;
esac

command -v docker >/dev/null 2>&1 || { echo "未找到 docker：请安装 Docker Desktop 或 Docker Engine。" >&2; exit 1; }
docker info >/dev/null 2>&1 || { echo "Docker daemon 未运行：请先手动启动 Docker Desktop / Docker 服务，再重试（本脚本不会自动启动它）。" >&2; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "需要 python3 生成演示账号哈希。" >&2; exit 1; }

ENV_FILE="$ROOT/.env.demo"
if [ ! -f "$ENV_FILE" ]; then
  cp "$ROOT/.env.demo.example" "$ENV_FILE"
  chmod 600 "$ENV_FILE"
  echo "已从 .env.demo.example 创建 $ENV_FILE（权限 600，已 gitignore）"
fi

python3 - "$ENV_FILE" <<'PY'
import base64, secrets, string, sys
p = sys.argv[1]
lines = open(p, encoding='utf-8').read().splitlines()
def pw(n=24):
    alphabet = string.ascii_letters + string.digits
    return ''.join(secrets.choice(alphabet) for _ in range(n))
defaults = {
    'DEMO_DB_PASSWORD': lambda: secrets.token_hex(16),
    'DEMO_ADMIN_PASSWORD': pw,
    'DEMO_PLATFORM_PASSWORD': pw,
    'DEMO_JWT_SECRET': lambda: secrets.token_hex(32),
    'DEMO_MASTER_KEY': lambda: base64.b64encode(secrets.token_bytes(32)).decode(),
    'DEMO_QUOTE_SIGNING_KEY': lambda: base64.b64encode(secrets.token_bytes(48)).decode(),
}
out, changed = [], False
for line in lines:
    stripped = line.lstrip()
    if '=' in line and not stripped.startswith('#'):
        key, val = line.split('=', 1)
        key = key.strip()
        if key in defaults and not val.strip():
            line = key + '=' + defaults[key]()
            changed = True
    out.append(line)
open(p, 'w', encoding='utf-8').write('\n'.join(out) + '\n')
print('已补全 .env.demo 中的空密钥/口令' if changed else '.env.demo 已完整')
PY

set -a
# shellcheck disable=SC1090
. "$ENV_FILE"
set +a

COMPOSE=(docker compose --env-file "$ENV_FILE")
if [ "$RESET" = "1" ]; then
  echo "== 清空演示数据卷并重建"
  "${COMPOSE[@]}" down -v --remove-orphans || true
fi

echo "== 启动 MySQL 8 与后端（首次会构建后端镜像，需拉取 Maven 依赖，可能较慢）"
"${COMPOSE[@]}" up -d --build mysql backend

mysql_health() {
  local cid
  cid="$("${COMPOSE[@]}" ps -q mysql 2>/dev/null | head -1 || true)"
  [ -n "$cid" ] || { echo "starting"; return; }
  docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo "starting"
}

echo "== 等待 MySQL 就绪..."
status="starting"
for _ in $(seq 1 90); do
  status="$(mysql_health)"
  [ "$status" = "healthy" ] && break
  sleep 2
done
if [ "$status" != "healthy" ]; then
  echo "MySQL 未在预期时间内就绪（当前: $status）。最近日志：" >&2
  "${COMPOSE[@]}" logs --tail=40 mysql >&2 || true
  exit 1
fi

mysql_exec() {
  "${COMPOSE[@]}" exec -T -e MYSQL_PWD="$DEMO_DB_PASSWORD" mysql \
    mysql -uroot --default-character-set=utf8mb4 dining_saas "$@"
}

accounts="$(mysql_exec -N -B -e "SELECT (SELECT COUNT(*) FROM admin_user) + (SELECT COUNT(*) FROM platform_user);" | tr -d '[:space:]')"
if [ "$accounts" = "0" ]; then
  if [ "${#DEMO_ADMIN_PASSWORD}" -lt 12 ] || [ "${#DEMO_PLATFORM_PASSWORD}" -lt 12 ]; then
    echo "DEMO_ADMIN_PASSWORD / DEMO_PLATFORM_PASSWORD 至少 12 位；请修改 .env.demo 后重试。" >&2
    exit 1
  fi
  gen_hash() {
    local pw="$1"
    if command -v htpasswd >/dev/null 2>&1; then
      printf '%s' "$pw" | htpasswd -niBC 10 demo 2>/dev/null | cut -d: -f2
    else
      python3 - "$pw" <<'PY'
import sys
try:
    import crypt
    print(crypt.crypt(sys.argv[1], crypt.mksalt(crypt.METHOD_BLOWFISH)))
except Exception as exc:
    sys.exit('无法生成 bcrypt 哈希（缺少 htpasswd 且 Python crypt 不可用）: %s' % exc)
PY
    fi
  }
  hex() { printf '%s' "$1" | od -An -tx1 | tr -d ' \n'; }
  AH="$(gen_hash "$DEMO_ADMIN_PASSWORD")"
  PH="$(gen_hash "$DEMO_PLATFORM_PASSWORD")"
  case "$AH" in \$2a\$*|\$2b\$*|\$2y\$*) ;; *) echo "生成的密码哈希格式异常: $AH" >&2; exit 1 ;; esac
  case "$PH" in \$2a\$*|\$2b\$*|\$2y\$*) ;; *) echo "生成的密码哈希格式异常: $PH" >&2; exit 1 ;; esac
  mysql_exec <<SQL
START TRANSACTION;
INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode)
VALUES(990600000000000001,1,CONVERT(X'$(hex "$DEMO_ADMIN_USERNAME")' USING utf8mb4),CONVERT(X'$(hex "$AH")' USING utf8mb4),CONVERT(X'$(hex "演示商户管理员")' USING utf8mb4),1,1,'ALL');
INSERT INTO admin_user_role(id,merchant_id,user_id,role_id)
VALUES(990600000000000002,1,990600000000000001,1);
INSERT INTO platform_user(id,username,password_hash,real_name,status)
VALUES(990600000000000003,CONVERT(X'$(hex "$DEMO_PLATFORM_USERNAME")' USING utf8mb4),CONVERT(X'$(hex "$PH")' USING utf8mb4),CONVERT(X'$(hex "演示平台管理员")' USING utf8mb4),1);
INSERT INTO platform_user_role(id,user_id,role_id)
VALUES(990600000000000004,990600000000000003,1);
COMMIT;
SQL
  echo "已创建演示账号（仅写入本次演示库）"
else
  echo "检测到已有账号（$accounts 个），跳过创建；如需重置请运行 make demo-reset"
fi

API_PORT="${DEMO_API_PORT:-8080}"
echo "== 等待后端就绪 http://127.0.0.1:$API_PORT ..."
ready=0
for _ in $(seq 1 150); do
  code="$(curl -s -o /dev/null -w '%{http_code}' -m 2 "http://127.0.0.1:$API_PORT/admin/login" 2>/dev/null || true)"
  if [ -n "$code" ] && [ "$code" != "000" ]; then ready=1; break; fi
  sleep 2
done
if [ "$ready" != "1" ]; then
  echo "后端未在预期时间内就绪。最近日志：" >&2
  "${COMPOSE[@]}" logs --tail=60 backend >&2 || true
  exit 1
fi

cat <<EOF

======================================================================
本地演示栈已启动（stub 网关；无真实支付/扣款）

商户后台  http://127.0.0.1:5173   （make demo-web）
  商户号  M00000001
  账号    $DEMO_ADMIN_USERNAME
  密码    $DEMO_ADMIN_PASSWORD
平台后台  http://127.0.0.1:5174
  账号    $DEMO_PLATFORM_USERNAME
  密码    $DEMO_PLATFORM_PASSWORD
后端 API  http://127.0.0.1:$API_PORT
MySQL     127.0.0.1:${DEMO_MYSQL_PORT:-13306} (dining_saas)

演示门店 990200000000000301 · 桌台 A01 · 桌码 A-TIER-A01-8F3K2M
（以上口令也在 .env.demo 中，权限 600，已 gitignore；不要写进 README/PPT）
停止：make demo-down    重置：make demo-reset
演示步骤见 docs/showcase/DEMO.md
======================================================================
EOF
