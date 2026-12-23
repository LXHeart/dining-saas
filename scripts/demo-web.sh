#!/usr/bin/env bash
# 同时启动商户后台（:5173）与平台后台（:5174），反代到本地演示后端。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
command -v npm >/dev/null 2>&1 || { echo "需要 Node 22 与 npm。" >&2; exit 1; }

ENV_FILE="$ROOT/.env.demo"
API_PORT="8080"
if [ -f "$ENV_FILE" ]; then
  set -a
  # shellcheck disable=SC1090
  . "$ENV_FILE"
  set +a
  API_PORT="${DEMO_API_PORT:-8080}"
fi
export DINING_DEV_PROXY="http://127.0.0.1:$API_PORT"
export VITE_USE_MOCK=false
export VITE_API_BASE=""

for app in dining-admin dining-platform; do
  if [ ! -d "$ROOT/$app/node_modules" ]; then
    echo "== 安装 $app 依赖（npm ci）"
    (cd "$ROOT/$app" && npm ci)
  fi
done

echo "== 商户后台 http://127.0.0.1:5173  ·  平台后台 http://127.0.0.1:5174  ·  后端 $DINING_DEV_PROXY"
(cd "$ROOT/dining-admin" && npm run dev) &
P1=$!
(cd "$ROOT/dining-platform" && npm run dev) &
P2=$!
trap 'kill "$P1" "$P2" 2>/dev/null || true' EXIT INT TERM
wait "$P1" "$P2"
