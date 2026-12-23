#!/usr/bin/env bash
# Run as root on the target host. No rotation or deletion of previous backups.
set -euo pipefail
umask 077
mkdir -p /opt/dining-backups
backup_dir="$(mktemp -d "/opt/dining-backups/$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")"
mysqldump --single-transaction --routines --triggers --events --set-gtid-purged=OFF \
  --databases dining_saas | gzip > "$backup_dir/dining_saas.sql.gz"
gzip -t "$backup_dir/dining_saas.sql.gz"
cp -a /etc/dining "$backup_dir/config"
readlink -f /opt/dining/current > "$backup_dir/release.txt"
sha256sum "$backup_dir/dining_saas.sql.gz" > "$backup_dir/SHA256SUMS"
printf 'Backup saved: %s\n' "$backup_dir"
