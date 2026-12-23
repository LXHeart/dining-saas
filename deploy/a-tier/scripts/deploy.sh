#!/usr/bin/env bash
# A 档部署脚本（服务器端执行：建库 → 播种 → 生成 env → 启动 → 健康检查）
#
# 用法：
#   ./scripts/deploy.sh start     # 首次部署 / 幂等重跑
#   ./scripts/deploy.sh stop      # 停后端（测完请关掉 8090 敞口）
#   ./scripts/deploy.sh restart
#   ./scripts/deploy.sh status
#
# 前置：java >= 17、mysql 客户端；redis 有则起、无则跳过（当前代码未硬依赖）。
# 包内文件：app/dining-saas.jar、sql/01-schema.sql、sql/02-seed-a-tier.sql、env/a-tier.env.example
set -euo pipefail

BASE_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_DIR="$BASE_DIR/app"
SQL_DIR="$BASE_DIR/sql"
ENV_DIR="$BASE_DIR/env"
LOG_DIR="$BASE_DIR/logs"
ENV_FILE="$ENV_DIR/a-tier.env"
APP_JAR="${APP_JAR:-$APP_DIR/dining-saas.jar}"
# ⚠️ 默认端口 8090，不是 8080：境内云服务商会按端口做备案拦截（未备案 IP 访问 8080 会被
#    合规网关返回「未备案 IP/端口被限制」的 HTML 页），8090 这类非拦截端口才穿透。
SERVER_PORT="${SERVER_PORT:-8090}"
BASE_URL="${BASE_URL:-http://127.0.0.1:${SERVER_PORT}}"
JAVA_OPTS="${JAVA_OPTS:--Xms256m -Xmx512m}"

log()  { printf '[a-tier] %s\n' "$*"; }
fail() { printf '[a-tier][错误] %s\n' "$*" >&2; exit 1; }
need_cmd() { command -v "$1" >/dev/null 2>&1 || fail "缺少命令：$1"; }

load_env() {
  [ -f "$ENV_FILE" ] || return 0
  set -a
  # shellcheck disable=SC1090
  . "$ENV_FILE"
  set +a
}

# 只在值为空时写入，避免覆盖人工改过的值
env_set_if_empty() {
  local key="$1" value="$2" cur
  cur="$(grep -E "^${key}=" "$ENV_FILE" 2>/dev/null | head -1 | cut -d= -f2- || true)"
  if [ -z "$cur" ]; then
    awk -v k="$key" -v v="$value" 'BEGIN{FS=OFS="="} $1==k{$0=k"="v} {print}' "$ENV_FILE" > "$ENV_FILE.tmp"
    mv "$ENV_FILE.tmp" "$ENV_FILE"
    log "已生成 $key"
  fi
}

ensure_env() {
  mkdir -p "$ENV_DIR"
  if [ ! -f "$ENV_FILE" ]; then
    cp "$ENV_DIR/a-tier.env.example" "$ENV_FILE"
    chmod 600 "$ENV_FILE"
    log "已从模板生成 env：$ENV_FILE"
  fi
  need_cmd openssl
  env_set_if_empty JWT_SECRET "$(openssl rand -base64 48 | tr -d '\n')"
  env_set_if_empty DINING_ORDER_QUOTE_SIGNING_KEY "$(openssl rand -base64 48 | tr -d '\n')"
  env_set_if_empty DINING_MASTER_KEY "$(openssl rand -base64 32 | tr -d '\n')"
  # 数据库口令只留字母数字，避免 SQL 字面量转义问题
  env_set_if_empty DB_PASSWORD "$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | cut -c1-24)"
}

ensure_redis() {
  if redis-cli ping 2>/dev/null | grep -q PONG; then log "Redis 已在运行"; return 0; fi
  if command -v systemctl >/dev/null 2>&1 && systemctl start redis >/dev/null 2>&1; then
    log "Redis 已通过 systemctl 启动"
  elif command -v redis-server >/dev/null 2>&1; then
    redis-server --daemonize yes --port "${REDIS_PORT:-6379}" --save '' --appendonly no
    log "Redis 已启动（daemonize）"
  else
    log "提示：未安装 Redis（当前代码未硬依赖 Redis，跳过）"
  fi
}

db() { MYSQL_PWD="$DB_PASSWORD" mysql -u "$DB_USERNAME" --default-character-set=utf8mb4 "$@"; }

# 建库/播种要 CREATE DATABASE 权限，只能走 root 的 socket 认证（MySQL 8 的 root 是 auth_socket）。
mysql_root() { mysql --protocol=socket -u root --default-character-set=utf8mb4 "$@"; }

# 应用专用账号：应用是 TCP 连 127.0.0.1，root 的 auth_socket 对它无效，必须建带密码的账号。
ensure_db_user() {
  log "确保 MySQL 账号 ${DB_USERNAME} 存在…"
  mysql_root -e "CREATE USER IF NOT EXISTS '${DB_USERNAME}'@'127.0.0.1' IDENTIFIED BY '${DB_PASSWORD}';
    CREATE USER IF NOT EXISTS '${DB_USERNAME}'@'localhost' IDENTIFIED BY '${DB_PASSWORD}';
    GRANT ALL PRIVILEGES ON dining_saas.* TO '${DB_USERNAME}'@'127.0.0.1';
    GRANT ALL PRIVILEGES ON dining_saas.* TO '${DB_USERNAME}'@'localhost';
    FLUSH PRIVILEGES;" || fail "建 MySQL 账号失败（需要 root 的 socket 认证权限）"
  log "账号 ${DB_USERNAME} 就绪"
}

ensure_schema() {
  local logf="$LOG_DIR/schema.log"
  mkdir -p "$LOG_DIR"
  # 用哨兵表判定「库已存在」，不要用表数阈值（DDL 表数量会变，数表数必然漂移）。
  if mysql_root -N -B -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='dining_saas' AND table_name IN ('merchant_entitlement_guard','saas_package_version','shop_calendar_rule','dining_session','order','sku')" 2>/dev/null | grep -qx 6; then
    log "库 dining_saas 已存在（哨兵表齐全），跳过建库"
    return 0
  fi
  log "执行建库脚本（DDL v4，自带 CREATE DATABASE IF NOT EXISTS）…"
  mysql_root --force < "$SQL_DIR/01-schema.sql" > "$logf" 2>&1 || true
  # 重跑时 DDL 自带的种子 INSERT 会报 Duplicate entry，属预期，忽略；其它 ERROR 必须失败。
  if grep -i 'ERROR' "$logf" | grep -viE 'already exists|duplicate entry' | grep -q .; then
    log "建库失败，错误如下："; cat "$logf"; exit 1
  fi
  log "建库完成"
}

seed() {
  log "执行 A 档播种（先删后插，可重复执行）…"
  mysql_root < "$SQL_DIR/02-seed-a-tier.sql"
  log "播种完成（上面输出是 SQL 自带的四项自检）"
}

start_app() {
  mkdir -p "$LOG_DIR"
  [ -f "$APP_JAR" ] || fail "找不到 jar：$APP_JAR"
  load_env
  log "启动后端（用默认 profile，不启用 prod 守卫）…"
  cd "$APP_DIR"
  nohup java $JAVA_OPTS -jar "$APP_JAR" --server.port="$SERVER_PORT" > "$LOG_DIR/app.log" 2>&1 &
  echo $! > "$LOG_DIR/app.pid"
  log "PID=$(cat "$LOG_DIR/app.pid")  日志：$LOG_DIR/app.log"
}

wait_healthy() {
  local i code
  for i in $(seq 1 120); do
    code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 -X POST "$BASE_URL/admin/login" -H 'Content-Type: application/json' -d '{}' 2>/dev/null || true)"
    if [ -n "$code" ] && [ "$code" != "000" ]; then
      log "健康检查通过（HTTP ${code}，端口 ${SERVER_PORT} 已在监听）"
      return 0
    fi
    sleep 1
  done
  log "健康检查失败，日志末尾 60 行："
  tail -60 "$LOG_DIR/app.log" || true
  return 1
}

stop_app() {
  local pid
  pid="$(cat "$LOG_DIR/app.pid" 2>/dev/null || true)"
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    sleep 3
    if kill -0 "$pid" 2>/dev/null; then kill -9 "$pid" 2>/dev/null || true; fi
    log "已停止 PID=$pid"
  else
    log "没有运行中的后端进程"
  fi
  rm -f "$LOG_DIR/app.pid"
}

show_status() {
  local pid code
  pid="$(cat "$LOG_DIR/app.pid" 2>/dev/null || true)"
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then log "进程运行中 PID=$pid"; else log "进程未运行"; fi
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 -X POST "$BASE_URL/admin/login" -H 'Content-Type: application/json' -d '{}' 2>/dev/null || true)"
  log "端口探测 HTTP=${code}（000 表示没监听）"
}

do_start() {
  need_cmd java
  need_cmd mysql
  ensure_env
  load_env
  ensure_redis
  ensure_schema
  ensure_db_user
  seed
  start_app
  wait_healthy || exit 1
  log "部署完成。下一步跑验收：./scripts/verify.sh"
}

case "${1:-start}" in
  start)   do_start ;;
  stop)    stop_app ;;
  restart) stop_app; sleep 1; do_start ;;
  status)  show_status ;;
  *) fail "未知命令：$1（start|stop|restart|status）" ;;
esac
