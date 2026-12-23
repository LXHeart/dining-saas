#!/usr/bin/env bash
# 停止本地演示栈；--purge 同时删除 MySQL 数据卷（演示数据会重建）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
ENV_FILE="$ROOT/.env.demo"
[ -f "$ENV_FILE" ] || { echo "未找到 .env.demo：演示栈尚未创建。"; exit 0; }
command -v docker >/dev/null 2>&1 || { echo "未找到 docker"; exit 1; }
if [ "${1:-}" = "--purge" ]; then
  docker compose --env-file "$ENV_FILE" down -v --remove-orphans
else
  docker compose --env-file "$ENV_FILE" down --remove-orphans
fi
