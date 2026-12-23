#!/usr/bin/env bash
# 把联调机 Nginx 的 8090/8091/8092 从公网收回本机回环，或加 Basic Auth。
# 只在目标服务器本机以 root 执行；只修改 /etc/nginx/conf.d/dining.conf 一个文件。
# 用法：
#   sudo bash lock-public-ports.sh --check
#   sudo bash lock-public-ports.sh --apply            # 监听改为 127.0.0.1:端口
#   sudo bash lock-public-ports.sh --apply --basic-auth <user>
#   sudo bash lock-public-ports.sh --rollback /etc/nginx/conf.d/dining.conf.bak.<时间戳>
set -euo pipefail

CONF="${DINING_NGINX_CONF:-/etc/nginx/conf.d/dining.conf}"
PORTS="8090 8091 8092"
MODE=""
BASIC_USER=""
ROLLBACK_FILE=""

while [ $# -gt 0 ]; do
  case "$1" in
    --check) MODE="check" ;;
    --apply) MODE="apply" ;;
    --basic-auth) BASIC_USER="${2:-}"; MODE="${MODE:-apply}"; shift ;;
    --rollback) ROLLBACK_FILE="${2:-}"; MODE="rollback"; shift ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
  shift
done
[ -n "$MODE" ] || { echo "用法: $0 --check | --apply [--basic-auth 用户名] | --rollback <备份文件>"; exit 2; }

[ "$(id -u)" -eq 0 ] || { echo "需要 root（sudo）执行" >&2; exit 1; }
[ -f "$CONF" ] || { echo "找不到 Nginx 配置: $CONF（可用 DINING_NGINX_CONF 指定）" >&2; exit 1; }
command -v nginx >/dev/null 2>&1 || { echo "找不到 nginx 命令" >&2; exit 1; }

if [ "$MODE" = "check" ]; then
  echo "== 当前监听端口（含 8090/8091/8092 的进程）"
  (ss -lntp 2>/dev/null || netstat -lntp 2>/dev/null || true) | grep -E ':(8090|8091|8092)\b' || echo "（未发现监听或无法读取）"
  echo "== 配置文件: $CONF"
  grep -nE 'listen|server_name' "$CONF" || true
  exit 0
fi

if [ "$MODE" = "rollback" ]; then
  [ -f "$ROLLBACK_FILE" ] || { echo "备份文件不存在: $ROLLBACK_FILE" >&2; exit 1; }
  cp -p "$ROLLBACK_FILE" "$CONF"
  nginx -t && (systemctl reload nginx || nginx -s reload)
  echo "已从 $ROLLBACK_FILE 恢复并重载 Nginx"
  exit 0
fi

STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP="${CONF}.bak.${STAMP}"
cp -p "$CONF" "$BACKUP"
echo "已备份原配置: $BACKUP"

if [ -n "$BASIC_USER" ]; then
  command -v htpasswd >/dev/null 2>&1 || { echo "需要 htpasswd（apache2-utils）" >&2; exit 1; }
  HTPASSWD="/etc/nginx/.dining-htpasswd"
  if [ ! -f "$HTPASSWD" ]; then
    echo "创建 Basic Auth 用户 $BASIC_USER（请按提示输入密码）"
    htpasswd -c "$HTPASSWD" "$BASIC_USER"
    chmod 640 "$HTPASSWD"
  fi
  # 每个 server 块开头插入 auth_basic（如已存在则跳过）
  python3 - "$CONF" "$HTPASSWD" <<'PY'
import re, sys
p, ht = sys.argv[1], sys.argv[2]
t = open(p, encoding='utf-8').read()
if 'auth_basic' not in t:
    t = re.sub(r'(server\s*\{)', r'\1\n    auth_basic "dining demo";\n    auth_basic_user_file ' + ht + ';', t)
    open(p, 'w', encoding='utf-8').write(t)
    print('已为各 server 块添加 Basic Auth')
else:
    print('配置中已存在 auth_basic，未修改')
PY
else
  # 将 listen 端口改为仅本机回环
  python3 - "$CONF" "$PORTS" <<'PY'
import re, sys
p, ports = sys.argv[1], sys.argv[2].split()
t = open(p, encoding='utf-8').read()
def fix(m):
    indent, port = m.group(1), m.group(2)
    if port in ports and '127.0.0.1:' not in m.group(0):
        return f"{indent}listen 127.0.0.1:{port};"
    return m.group(0)
t2 = re.sub(r'([ \t]*)listen\s+(?:0\.0\.0\.0:)?(8090|8091|8092)\s*;', fix, t)
if t2 == t:
    print('未找到需要修改的 listen 8090/8091/8092 行（可能已锁定）')
else:
    open(p, 'w', encoding='utf-8').write(t2)
    print('已把 8090/8091/8092 监听改为 127.0.0.1')
PY
fi

if nginx -t; then
  (systemctl reload nginx 2>/dev/null || nginx -s reload)
  echo "Nginx 校验通过并已重载。回退: sudo bash $0 --rollback $BACKUP"
else
  echo "nginx -t 失败，正在恢复原配置" >&2
  cp -p "$BACKUP" "$CONF"
  nginx -t || true
  exit 1
fi
