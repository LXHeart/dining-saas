#!/usr/bin/env bash
# Activate an already uploaded, checksum-verified release. No schema/seed writes.
set -euo pipefail
release="${1:?Usage: activate.sh /opt/dining/releases/<release-id>}"
case "$release" in /opt/dining/releases/*) ;; *) echo 'Unexpected release path' >&2; exit 2;; esac
test "$(realpath "$release")" = "$release"
test -f "$release/backend/dining-saas.jar"
test -f "$release/admin/index.html"
test -f "$release/platform/index.html"
test -f /etc/dining/dining.env
# Serialize deployment changes without affecting unrelated services.
exec 9>/run/lock/dining-activate.lock
flock -n 9 || { echo 'Another dining activation is running' >&2; exit 1; }
cd "$release"
sha256sum -c SHA256SUMS > /dev/null
nginx -t
/opt/dining/bin/backup.sh
previous="$(readlink -f /opt/dining/current 2>/dev/null || true)"
rollback() {
  trap - ERR
  if [ -n "$previous" ] && [ "$previous" != "$release" ]; then
    ln -s "$previous" /opt/dining/current.rollback
    mv -Tf /opt/dining/current.rollback /opt/dining/current
    systemctl restart dining-saas || true
    systemctl reload nginx || true
  fi
  echo 'Activation failed; previous release restored when available. Verify service status; database unchanged.' >&2
  exit 1
}
ln -s "$release" /opt/dining/current.next
mv -Tf /opt/dining/current.next /opt/dining/current
trap rollback ERR
systemctl restart dining-saas
ready=false
for i in $(seq 1 120); do
  if curl -sS --max-time 2 http://127.0.0.1:18090/admin/me 2>/dev/null | python3 -c 'import json,sys; assert json.load(sys.stdin)["code"]==2001' 2>/dev/null; then ready=true; break; fi
  sleep 1
done
if [ "$ready" != true ]; then
  rollback
fi
mysqladmin --protocol=socket ping --silent
test "$(redis-cli ping)" = PONG
systemctl reload nginx
trap - ERR
printf 'Activated: %s\nPrevious: %s\n' "$release" "$previous"
