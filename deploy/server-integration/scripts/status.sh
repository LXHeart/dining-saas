#!/usr/bin/env bash
set -euo pipefail
systemctl --no-pager is-active dining-saas mysql redis-server nginx
systemctl --no-pager is-enabled dining-saas mysql redis-server nginx
mysqladmin --protocol=socket ping --silent
test "$(redis-cli ping)" = PONG
readlink -f /opt/dining/current
curl --fail --silent --show-error http://127.0.0.1:8090/healthz
printf '\n'
# The proxy health endpoint alone does not establish application readiness.
curl --silent --show-error http://127.0.0.1:18090/admin/me | \
  python3 -c 'import json,sys; r=json.load(sys.stdin); assert r["code"]==2001,r; print("Backend auth filter ready (unauthenticated request rejected)")'
ss -lntp | grep -E ':(3306|6379|8090|8091|8092|18090)\b'
