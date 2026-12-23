#!/usr/bin/env bash
# 本机打包 A 档部署包（jar + 建库 DDL + 播种 SQL + env 模板 + 部署/验收脚本）
# 用法：./package.sh   → 产出 deploy/a-tier/dist/dining-a-tier.tar.gz
#      scp deploy/a-tier/dist/dining-a-tier.tar.gz root@<your-server>:/opt/
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../../.." && pwd)"
OUT="${OUT:-$REPO/deploy/a-tier/dist}"
JAR="${JAR:-$REPO/dining-saas/target/dining-saas-0.0.1-SNAPSHOT.jar}"
STAGE="$OUT/dining-a-tier"

log() { printf '[package] %s\n' "$*"; }

[ -f "$JAR" ] || { echo "[package][错误] 找不到 jar：$JAR" >&2; echo "  先构建：cd $REPO/dining-saas && mvn -DskipTests package" >&2; exit 1; }

rm -rf "$STAGE"
mkdir -p "$STAGE/app" "$STAGE/sql" "$STAGE/env" "$STAGE/scripts"

cp "$JAR" "$STAGE/app/dining-saas.jar"
cp "$REPO/docs/db/点餐SaaS系统-DDL-v4.sql" "$STAGE/sql/01-schema.sql"
cp "$REPO/deploy/a-tier/sql/01-seed-a-tier.sql" "$STAGE/sql/02-seed-a-tier.sql"
cp "$REPO/deploy/a-tier/env/a-tier.env.example" "$STAGE/env/a-tier.env.example"
cp "$REPO/deploy/a-tier/scripts/deploy.sh" "$STAGE/scripts/deploy.sh"
cp "$REPO/deploy/a-tier/scripts/verify.sh" "$STAGE/scripts/verify.sh"
cp "$REPO/deploy/a-tier/README.md" "$STAGE/README.md"
chmod +x "$STAGE/scripts/deploy.sh" "$STAGE/scripts/verify.sh"

# COPYFILE_DISABLE 阻止 macOS 把 AppleDouble 元数据（._*）打进包里，Linux 上解出来是垃圾文件
export COPYFILE_DISABLE=1
tar -czf "$OUT/dining-a-tier.tar.gz" --exclude='._*' -C "$OUT" dining-a-tier
log "已产出：$OUT/dining-a-tier.tar.gz"
log "上传：scp $OUT/dining-a-tier.tar.gz root@<your-server>:/opt/"
log "服务器上：tar -xzf /opt/dining-a-tier.tar.gz -C /opt && cd /opt/dining-a-tier && ./scripts/deploy.sh start"
