#!/bin/bash
# opening-acceptance-lane.sh — env-trust-20261119 验收 lane（③自持）：起库/材料/核对/停库
#
# 依据：docs/development/env-trust-20261119/architecture.md §1/§2/§6（cycle DEV-ENV-20261119-01，
#       用户裁定 D-ENV-01 路线 A/R1/L1+B1/W-min）；脚本改动面=规格 §3⑪；硬守卫段沿
#       docs/development/fix-20261115/scripts/cu1-family2-lane.sh 先例。
# 用途：一条命令完成「起独立 3418 验收 mysqld → 验收材料准备（DDL v4 源+种子常量落控制根）→
#       核对行输出 → 精确停库」。库创建/DDL 灌入/种子执行/签发/启动由 opening-acceptance-issue.sh
#       的 coordinator（持 fd=198 锁）在 custody 窗口内完成（architecture §3⑨：种子事件必须在
#       origin 完成与 after 快照之间、锁 acquiredAt<=intent.startedAt）——本脚本绝不直接建库/改库。
#
# 红线（脚本内硬守卫）：
#   - 3306/33060 零接触，MySQL 客户端强制走本 lane 的 Unix socket；
#   - 3407 保留栈、8080 后端、5173/5174 vite 全程不动；
#   - /tmp/y2-DEV-SAAS-20261108-01 旧周期归档与 /tmp/y2-cu1-family2-3418 旧 lane datadir 只读防呆；
#   - ACCEPTANCE_ROOT=/Users/LXH/.codex/y2-acceptance-lane（持久目录，非 /tmp）；down 保留 datadir；
#   - up 在当前用户的 GUI domain 注册单次 launchd job，不安装 LaunchAgent；
#   - down 只在 19608 已释放后经 lane socket shutdown 自己的 mysqld，再注销 job。
#
# 用法：
#   opening-acceptance-lane.sh up       # 预检+初始化+启动 3418（datadir 已存在则复用，绝不自动删）
#   opening-acceptance-lane.sh ddl      # 验收材料准备：DDL v4 源文件拷入控制根 bin/（幂等，字节相同才复用）
#   opening-acceptance-lane.sh seed     # 种子常量核对行：文件 hash+行数核对（实际执行在 issue custody 窗口）
#   opening-acceptance-lane.sh status   # 存活/端口/材料状态
#   opening-acceptance-lane.sh down     # shutdown 本 lane mysqld + 提示 19608 归零核实（datadir 保留）
#
# 实例参数：--no-defaults --port=3418 --mysqlx=0 --bind-address=127.0.0.1 --skip-name-resolve
#   --innodb-buffer-pool-size=128M + 独立 socket/pid/log（architecture §2：mysqld 端口 3418 协议不变）。
set -u

ACCEPTANCE_ROOT=/Users/LXH/.codex/y2-acceptance-lane
CONTROL=/Users/LXH/.codex/y2-local-control
PORT=3418
DATADIR="${ACCEPTANCE_ROOT}/mysql-data"
SOCK="${ACCEPTANCE_ROOT}/mysql.sock"
LOG="${ACCEPTANCE_ROOT}/mysqld.err"
PIDFILE="${ACCEPTANCE_ROOT}/mysql.pid"
LOGDIR="${ACCEPTANCE_ROOT}/logs"
MYSQL_BIN=/opt/homebrew/bin
OLD_ARCHIVE=/tmp/y2-DEV-SAAS-20261108-01        # 只读防呆：绝不读写其内容
OLD_CU1_LANE=/tmp/y2-cu1-family2-3418           # 只读防呆：绝不读写其内容
TABLES_EXPECTED=97                              # DDL v4 全量 97 表（含 PROFILE NEVER 五表，architecture §2）
SEED_FILE="${CONTROL}/bin/acceptance-seed.sql"  # 种子常量传输文件；Java 常量为权威，偏差在 custody 读取处 fail-closed
ISSUE_LOCK="${CONTROL}/locks/dining_saas_acceptance901.lock"
LABEL=local.y2.acceptance.mysql-3418
DOMAIN="gui/$(/usr/bin/id -u)"
JOB="${DOMAIN}/${LABEL}"
PLIST="${ACCEPTANCE_ROOT}/${LABEL}.plist"
STDOUT_LOG="${LOGDIR}/mysql-launchd.stdout"
STDERR_LOG="${LOGDIR}/mysql-launchd.stderr"
MYSQL_ARGS=("${MYSQL_BIN}/mysqld" --no-defaults "--port=${PORT}" "--datadir=${DATADIR}"
  "--socket=${SOCK}" --mysqlx=0 "--log-error=${LOG}" "--pid-file=${PIDFILE}"
  --bind-address=127.0.0.1 --skip-name-resolve --innodb-buffer-pool-size=128M --event-scheduler=OFF)

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DDL="${REPO_ROOT}/docs/db/点餐SaaS系统-DDL-v4.sql"
BACKEND="${REPO_ROOT}/dining-saas"

log()  { printf '\033[1;34m[lane]\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m[ ok ]\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31m[fail]\033[0m %s\n' "$*" >&2; exit 1; }

mysql_cli() {
  /usr/bin/env -u MYSQL_PWD "${MYSQL_BIN}/mysql" --no-defaults --no-login-paths --protocol=SOCKET \
    --skip-reconnect --connect-timeout=2 --socket="${SOCK}" -uroot "$@"
}
mysql_alive() { mysql_cli -e 'SELECT 1' >/dev/null 2>&1; }

# An absent path is allowed for initialization. Refuse symlinks, including dangling ones.
lane_path() {
  local path="$1" type="$2" permissions
  [ ! -L "$path" ] || fail "拒绝符号链接：${path}"
  if [ -e "$path" ]; then
    [ "$type" "$path" ] && [ -O "$path" ] || fail "文件类型或属主不符：${path}"
    if [ "$type" != -S ]; then
      permissions=$(/usr/bin/stat -f '%Lp' "$path") || fail "无法核对文件权限：${path}"
      (( (8#${permissions} & 022) == 0 )) || fail "其他用户可写：${path}"
    fi
  fi
}

listeners() {
  local output rc=0
  output=$(/usr/sbin/lsof -nP "-iTCP:$1" -sTCP:LISTEN -Fpn 2>&1) || rc=$?
  case "$rc" in
    0) printf '%s\n' "$output" | awk '{ if ($0 !~ /^f/) print }' ;;
    1) [ -z "$output" ] || return 1 ;;
    *) return 1 ;;
  esac
}

read_job() {
  local output rc=0
  JOB_PID=''
  JOB_PRESENT=0
  output=$(LC_ALL=C /bin/launchctl print "${JOB}" 2>&1) || rc=$?
  if [ "$rc" = 113 ] && [[ "$output" == *"Could not find service \"${LABEL}\" in domain for user gui:"* ]]; then
    return 0
  fi
  [ "$rc" = 0 ] || fail "无法检查 launchd job：${JOB}（exit ${rc}）"
  [ "$(printf '%s\n' "$output" | awk -F ' = ' '$1 ~ /^[[:blank:]]+path$/ {print $2}')" = "$PLIST" ] \
    && [ -f "$PLIST" ] && [ ! -L "$PLIST" ] && [ -O "$PLIST" ] \
    || fail "launchd job 描述文件归属未确认：${JOB}"
  JOB_PRESENT=1
  JOB_PID=$(printf '%s\n' "$output" | awk -F ' = ' '$1 ~ /^[[:blank:]]+pid$/ {print $2}')
}

lane_identity() {
  local uuid pid identity command_line bound
  [ -S "$SOCK" ] && [ -f "$PIDFILE" ] && [ -f "${DATADIR}/auto.cnf" ] || return 1
  uuid=$(sed -n 's/^server-uuid=//p' "${DATADIR}/auto.cnf")
  [[ "$uuid" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || return 1
  pid=$(cat "$PIDFILE") || return 1
  [[ "$pid" =~ ^[1-9][0-9]*$ ]] || return 1
  if [ "$JOB_PRESENT" = 1 ]; then [ "$JOB_PID" = "$pid" ] || return 1; fi
  command_line=$(/bin/ps -ww -p "$pid" -o command=) || return 1
  [ "$command_line" = "${MYSQL_ARGS[*]}" ] || return 1
  bound=$(listeners "$PORT") || return 1
  [ "$bound" = "p${pid}"$'\n'"n127.0.0.1:${PORT}" ] || return 1
  identity=$(mysql_cli -N -B -e 'SELECT @@server_uuid,@@port,@@socket,@@datadir,@@pid_file,CURRENT_USER()') || return 1
  [ "$identity" = "${uuid}"$'\t'"${PORT}"$'\t'"${SOCK}"$'\t'"${DATADIR}/"$'\t'"${PIDFILE}"$'\t''root@localhost' ] || return 1
  LIVE_PID="$pid"
  LIVE_UUID="$uuid"
}

no_issue_owner() {
  local output rc=0
  lane_path "$ISSUE_LOCK" -f
  if [ -f "$ISSUE_LOCK" ]; then
    output=$(/usr/sbin/lsof -nP "$ISSUE_LOCK" 2>&1) || rc=$?
    [ "$rc" = 1 ] && [ -z "$output" ] || fail "签发锁占用或无法核验：${ISSUE_LOCK}"
  fi
}

preflight() {
  [ -x "${MYSQL_BIN}/mysqld" ] || fail "mysqld 不在 ${MYSQL_BIN}"
  [ -f "${DDL}" ] || fail "DDL 缺失：${DDL}"
  [ -d "${BACKEND}" ] || fail "后端目录缺失：${BACKEND}"
  [ -d "${CONTROL}" ] || fail "控制根缺失：${CONTROL}"
  lane_path "${ACCEPTANCE_ROOT%/*}" -d
  lane_path "${CONTROL}" -d
  lane_path "${ACCEPTANCE_ROOT}" -d
  lane_path "${DATADIR}" -d
  lane_path "${LOGDIR}" -d
  lane_path "${ACCEPTANCE_ROOT}/archive" -d
  lane_path "${DATADIR}/auto.cnf" -f
  lane_path "${DATADIR}/mysql" -d
  lane_path "${LOG}" -f
  lane_path "${SOCK}" -S
  lane_path "${SOCK}.lock" -f
  lane_path "${PIDFILE}" -f
  lane_path "${PLIST}" -f
  lane_path "${STDOUT_LOG}" -f
  lane_path "${STDERR_LOG}" -f
  for guard in "${OLD_ARCHIVE}" "${OLD_CU1_LANE}"; do
    if [ -e "$guard" ]; then log "既有目录 ${guard} 存在（只读防呆，零触碰）"; fi
  done
  log "预检通过：port=${PORT} root=${ACCEPTANCE_ROOT}（3306/33060/3407/8080 不在本脚本任何操作路径中）"
}

# Only archive stale endpoints once both ports, the job, and the recorded PIDs are absent.
archive_stale_endpoints() {
  local path pid archive='' instances
  for path in "${PIDFILE}" "${SOCK}.lock"; do
    [ -f "$path" ] || continue
    pid=$(cat "$path") || fail "无法读取运行记录：${path}"
    [[ "$pid" =~ ^[1-9][0-9]*$ ]] || fail "运行记录 PID 无效：${path}"
    if /bin/ps -p "$pid" -o pid= >/dev/null 2>&1; then fail "存在待核进程 PID=${pid}：${path}"; fi
  done
  instances=$(/bin/ps -axww -o comm= -o command=) || fail '无法检查本 lane 的现有 mysqld 进程'
  if printf '%s\n' "$instances" | awk -v data="$DATADIR" -v socket="$SOCK" \
    '$1 ~ /(^|\/)mysqld$/ && (index($0, "--datadir=" data) || index($0, "--socket=" socket)) { found=1 } END { exit !found }'; then
    fail '发现本 lane 的待核 mysqld 进程'
  fi
  for path in "${SOCK}" "${PIDFILE}" "${SOCK}.lock"; do
    [ -e "$path" ] || continue
    if [ -z "$archive" ]; then
      ( umask 077; mkdir -p "${ACCEPTANCE_ROOT}/archive" ) || fail '无法准备残留档案目录'
      archive=$(mktemp -d "${ACCEPTANCE_ROOT}/archive/mysql-stale.XXXXXXXX") || fail '无法准备残留档案目录'
      if [ -f "$LOG" ]; then ( umask 077; cp "$LOG" "$archive/" ) || fail '无法保留退场日志'; fi
      log "原启动残留保留于 ${archive}"
    fi
    mv "$path" "$archive/" || fail "归档失败：${path}"
  done
}

start_job() {
  /usr/bin/python3 -I -B - "$PLIST" "$LABEL" "$ACCEPTANCE_ROOT" "$STDOUT_LOG" "$STDERR_LOG" "${MYSQL_ARGS[@]}" <<'PY' || fail '无法写入 launchd 描述文件'
import os
import plistlib
import sys
import tempfile
from pathlib import Path

path, label, cwd, stdout, stderr, *args = sys.argv[1:]
job = dict(Label=label, ProgramArguments=args, WorkingDirectory=cwd,
           StandardOutPath=stdout, StandardErrorPath=stderr,
           RunAtLoad=True, KeepAlive=False, Umask=0o077)
with tempfile.NamedTemporaryFile(dir=Path(path).parent, prefix='.mysql-job.', delete=False) as handle:
    plistlib.dump(job, handle)
os.replace(handle.name, path)
PY
  /usr/bin/plutil -lint "$PLIST" >/dev/null || fail 'launchd 描述文件无效'
  /bin/launchctl bootstrap "$DOMAIN" "$PLIST" || fail "无法注册 ${JOB}"
}

cmd_up() {
  local bound backend i
  preflight
  /bin/launchctl print "$DOMAIN" >/dev/null 2>&1 || fail "GUI 用户域不可用：${DOMAIN}"
  no_issue_owner
  read_job
  bound=$(listeners "$PORT") || fail "无法核对 ${PORT} 的监听"
  if [ -n "$bound" ] || [ "$JOB_PRESENT" = 1 ]; then
    [ "$JOB_PRESENT" = 1 ] && lane_identity || fail "既有运行态未通过归属和活体核验：先检查 ${JOB} 和 ${LOG}"
    ok "3418 已存活（pid=${LIVE_PID} socket=${SOCK} server_uuid=${LIVE_UUID}），复用"
    return 0
  fi
  backend=$(listeners 19608) || fail '无法核对 19608 的监听'
  [ -z "$backend" ] || fail '19608 仍有监听，先检查后端归属'
  [ ! -S "$SOCK" ] || ! mysql_alive || fail '发现未预期的活体 socket'
  archive_stale_endpoints
  mkdir -p "${DATADIR}" "${LOGDIR}" || fail '无法准备 lane 路径'
  if [ ! -d "${DATADIR}/mysql" ]; then
    log "mysqld --initialize-insecure → ${DATADIR}（全新 datadir，不碰任何既有目录）"
    "${MYSQL_BIN}/mysqld" --no-defaults --initialize-insecure --datadir="${DATADIR}" --log-error="${LOG}" \
      || fail "initialize 失败，见 ${LOG}"
  else
    log "发现已初始化 datadir（保留既有数据按 L1+B1 复用；server_uuid 不变）"
  fi
  log "启动 mysqld :${PORT}（单次 launchd job ${JOB}）"
  start_job
  for i in $(seq 1 30); do
    read_job
    if [ "$JOB_PRESENT" = 1 ] && [ -n "$JOB_PID" ] && lane_identity; then break; fi
    sleep 1
  done
  [ "$JOB_PRESENT" = 1 ] && [ -n "$JOB_PID" ] && lane_identity \
    || fail "mysqld 未通过活体核验；保留 ${JOB}、${LOG} 和 ${STDERR_LOG}，确认归属后 down"
  local started_pid="$LIVE_PID"
  mysql_cli -e "CREATE USER IF NOT EXISTS 'root'@'127.0.0.1' IDENTIFIED BY ''; GRANT ALL PRIVILEGES ON *.* TO 'root'@'127.0.0.1' WITH GRANT OPTION; FLUSH PRIVILEGES;" \
    || fail "TCP root 账户创建失败"
  read_job
  [ "$JOB_PRESENT" = 1 ] && lane_identity && [ "$LIVE_PID" = "$started_pid" ] \
    || fail '账户准备后实例未通过同进程活体核验'
  ok "mysqld :${PORT} 就绪（pid=${LIVE_PID} socket=${SOCK} datadir=${DATADIR} server_uuid=${LIVE_UUID}）"
}

# 验收材料：DDL v4 源字节拷入控制根（origin 的 sourceDdlHash 钉此文件）。幂等：字节相同才复用。
cmd_ddl() {
  local bound
  preflight
  read_job
  bound=$(listeners "$PORT") || fail "无法核对 ${PORT} 的监听"
  [ -z "$bound" ] || lane_identity || fail '3418 未通过实例归属核验'
  if [ ! -f "${SEED_FILE}" ]; then log "提示：种子常量文件未就绪（跑 opening-acceptance-issue.sh seed-material 生成）"; fi
  if [ -f "${CONTROL}/bin/acceptance-source-ddl.sql" ]; then
    if cmp -s "${DDL}" "${CONTROL}/bin/acceptance-source-ddl.sql"; then
      ok "源 DDL 已在控制根且字节一致：$(shasum -a 256 "${CONTROL}/bin/acceptance-source-ddl.sql" | awk '{print $1}')"
    else
      fail "控制根既有 acceptance-source-ddl.sql 与仓库 DDL v4 字节不同——不自动覆盖，人工裁决后处理"
    fi
  else
    mkdir -p "${CONTROL}/bin"
    cp "${DDL}" "${CONTROL}/bin/acceptance-source-ddl.sql" || fail "拷贝失败"
    chmod 600 "${CONTROL}/bin/acceptance-source-ddl.sql"
    ok "源 DDL 已拷入控制根：$(shasum -a 256 "${CONTROL}/bin/acceptance-source-ddl.sql" | awk '{print $1}')"
  fi
  CT=$(grep -c 'CREATE TABLE' "${CONTROL}/bin/acceptance-source-ddl.sql")
  [ "${CT}" = "${TABLES_EXPECTED}" ] || fail "DDL v4 建表语句数 ${CT} ≠ ${TABLES_EXPECTED}"
  for t in shop_rehearsal shop_rehearsal_event opening_coverage_environment opening_source_coverage opening_coverage_change; do
    grep -qE "CREATE TABLE (IF NOT EXISTS )?\`${t}\` |CREATE TABLE ${t} \(" "${CONTROL}/bin/acceptance-source-ddl.sql" || fail "NEVER 表缺失：${t}"
  done
  ok "核对行：DDL v4 建表语句=${CT}（期望 ${TABLES_EXPECTED}，含 NEVER 五表）——建库与灌入由 issue coordinator 持锁执行"
}

# 种子常量核对行（§6 步骤1 口径）：SQL 路线权威=控制根种子文件；Java 常量为钉扎权威，
# 执行发生在 issue 的 custody 窗口内（事件 SQL 必须与 Java ACCEPTANCE_SEED_SQL 逐字节相等）。
cmd_seed() {
  local bound
  preflight
  read_job
  bound=$(listeners "$PORT") || fail "无法核对 ${PORT} 的监听"
  [ -z "$bound" ] || lane_identity || fail '3418 未通过实例归属核验'
  [ -f "${SEED_FILE}" ] || fail "种子常量文件缺失：${SEED_FILE}"
  chmod 600 "${SEED_FILE}" 2>/dev/null || true
  SH=$(shasum -a 256 "${SEED_FILE}" | awk '{print $1}')
  ROWS=$(grep -c "^INSERT INTO" "${SEED_FILE}")
  TABLES=$(grep -oE "^INSERT INTO [a-z_]+" "${SEED_FILE}" | awk '{print $3}' | sort -u | tr '\n' ',')
  ok "种子核对行：sha256=${SH} 插入语句=${ROWS} 目标表=${TABLES}（ Java 常量权威，执行在 issue custody 窗口）"
  if [ -n "$bound" ]; then
    E=$(mysql_cli -N -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='dining_saas_acceptance901'" 2>/dev/null || echo err)
    log "当前验收库存在性：${E}（0=待 issue 阶段建库；1=已有 origin，勿重复签发）"
  fi
}

cmd_status() {
  local bound backend
  preflight
  read_job
  bound=$(listeners "$PORT") || fail "无法核对 ${PORT} 的监听"
  backend=$(listeners 19608) || fail '无法核对 19608 的监听'
  if [ -n "$bound" ] || [ -n "$JOB_PID" ]; then
    lane_identity || fail '3418 未通过实例归属核验'
    ok "3418 存活：pid=${LIVE_PID} socket=${SOCK} uuid=${LIVE_UUID} job=${JOB_PRESENT}"
  else
    log "3418 不存活（job=${JOB_PRESENT}）"
  fi
  if [ -n "$backend" ]; then log '端口 19608：有监听'; else log '端口 19608：无监听'; fi
  [ -f "${CONTROL}/approvals/acceptance-owned901.json" ] && log "验收审批：在场" || log "验收审批：不在场（未签发或已 revoke）"
  [ -d "${DATADIR}" ] && { log "datadir 保留于 ${DATADIR}"; du -sh "${DATADIR}" 2>/dev/null | awk '{print "  " $1}'; }
}

cmd_down() {
  local bound backend i stopped_pid
  preflight
  no_issue_owner
  read_job
  backend=$(listeners 19608) || fail '无法核对 19608 的监听'
  [ -z "$backend" ] || fail '19608 尚有监听，先按已有流程停止受信后端'
  bound=$(listeners "$PORT") || fail "无法核对 ${PORT} 的监听"
  if [ -n "$bound" ] || [ -n "$JOB_PID" ]; then
    lane_identity || fail '3418 未通过实例归属核验，保留现场'
    stopped_pid="$LIVE_PID"
    log "shutdown 本 lane mysqld（socket ${SOCK}）"
    mysql_cli -e 'SHUTDOWN' || fail 'shutdown 回执失败，先核查进程及日志'
    for i in $(seq 1 30); do
      if ! /bin/ps -p "$stopped_pid" -o pid= >/dev/null 2>&1; then break; fi
      sleep 1
    done
    if /bin/ps -p "$stopped_pid" -o pid= >/dev/null 2>&1; then fail "mysqld 30s 后仍存活，检查 ${LOG}"; fi
  else
    log "本 lane mysqld 不存活（无需 shutdown）"
  fi
  read_job
  [ -z "$JOB_PID" ] || fail 'launchd job 仍有运行进程，保留现场'
  if [ "$JOB_PRESENT" = 1 ]; then
    /bin/launchctl bootout "$JOB" || fail "无法注销 ${JOB}"
    read_job
    [ "$JOB_PRESENT" = 0 ] || fail "${JOB} 尚未注销"
  fi
  local p
  for p in 3418 19608; do
    bound=$(listeners "$p") || fail "无法核对 ${p} 的监听"
    [ -z "$bound" ] || fail "端口 ${p} 仍有监听，保留现场"
    ok "端口 ${p} 归零核实"
  done
  ok "datadir 保留于 ${DATADIR}（L1 复启=重签，down 不删数据）"
}

main() {
  local action="${1:-}"
  case "${action}" in
    up)     cmd_up ;;
    ddl)    cmd_ddl ;;
    seed)   cmd_seed ;;
    status) cmd_status ;;
    down)   cmd_down ;;
    *) fail "用法：opening-acceptance-lane.sh {up|ddl|seed|status|down}" ;;
  esac
}
main "$@"
