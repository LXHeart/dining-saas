"""Verify that local acceptance operations address the registered live session."""

import fcntl
import hashlib
import json
import os
import re
import signal
import stat
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path

CYCLE = 'ENV-ACC-20261119-01'
CONTROL = Path('/Users/LXH/.codex/y2-local-control')
LANE = Path('/Users/LXH/.codex/y2-acceptance-lane')
DB = 'dining_saas_acceptance901'
APPROVAL_PATH = 'approvals/acceptance-owned901.json'
LAUNCHER_PATH = 'bin/opening-local-launcher.py'
PROBE_PATH = 'bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
PROBE_HASH = '6ed8bf289ee5780792e61331633137bb30d5b4b5b8befb49c8bdef61e0681fef'
JAVA = '/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java'
PYTHON = '/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14'
ACTUAL_PYTHON = '/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python'
MYSQL = '/opt/homebrew/bin/mysql'
APP_PORT = 19608
DB_PORT = 3418
APP_ACCOUNT = 'opening_acceptance901@127.0.0.1'
JDBC_URL = ('jdbc:mysql://127.0.0.1:3418/dining_saas_acceptance901?useUnicode=true&characterEncoding=UTF-8'
            '&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true')
UUID = re.compile(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}')
SHA = re.compile(r'[0-9a-f]{64}')
PID = re.compile(r'[1-9][0-9]*')
SAFE_ENV = {'PATH': '/usr/bin:/bin:/usr/sbin', 'LANG': 'en_US.UTF-8', 'TZ': 'Asia/Shanghai'}


class Untrusted(RuntimeError):
    pass


def require(condition, reason):
    if not condition:
        raise Untrusted(reason)


def matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def launcher_pin(repo):
    identity = repo / 'dining-saas/src/main/java/com/dining/saas/module/merchant/service/OpeningLocalLauncherIdentity.java'
    issue = repo / 'dining-saas/scripts/opening-acceptance-issue.sh'
    java_pins = re.findall(r'\bISSUER_HASH\s*=\s*"([0-9a-f]{64})"\s*;', identity.read_text())
    shell_pins = re.findall(r'^LAUNCHER_HASH_EXPECTED=([0-9a-f]{64})$', issue.read_text(), re.M)
    require(len(java_pins) == 1 and java_pins == shell_pins, 'LAUNCHER_PINS_MISMATCH')
    return java_pins[0]


def canonical(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'), allow_nan=False).encode()


def now_ms():
    return time.time_ns() // 1_000_000


def secure(path, mode, *, private=False):
    info = path.lstat()
    require(path.resolve(strict=True) == path and info.st_uid == os.getuid() and mode(info.st_mode),
            'UNSAFE_PATH ' + path.name)
    permissions = 0 if mode is stat.S_ISSOCK else (0o077 if private else 0o022)
    require(not info.st_mode & permissions, 'UNSAFE_PATH_PERMISSIONS ' + path.name)
    return info


@contextmanager
def open_control(control, relative):
    parts = relative.split('/')
    require(all(part not in ('', '.', '..') and '\\' not in part and '\x00' not in part for part in parts), 'BAD_ARTIFACT_PATH')
    secure(control, stat.S_ISDIR, private=True)
    parent = control
    for part in parts[:-1]:
        parent /= part
        secure(parent, stat.S_ISDIR, private=True)
    path = parent / parts[-1]
    expected = secure(path, stat.S_ISREG)
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), 'rb') as handle:
        actual = os.fstat(handle.fileno())
        require((actual.st_dev, actual.st_ino) == (expected.st_dev, expected.st_ino), 'ARTIFACT_REPLACED ' + path.name)
        yield handle


def control_bytes(control, relative, limit=524288):
    with open_control(control, relative) as handle:
        raw = handle.read(limit + 1)
    require(0 < len(raw) <= limit, 'ARTIFACT_SIZE ' + Path(relative).name)
    return raw


def object_from(raw):
    def unique(items):
        result = {}
        for key, value in items:
            require(key not in result, 'DUPLICATE_EVIDENCE_FIELD')
            result[key] = value
        return result
    value = json.loads(raw, object_pairs_hook=unique)
    require(isinstance(value, dict) and canonical(value) == raw, 'NON_CANONICAL_EVIDENCE')
    return value


def read_object(control, relative):
    raw = control_bytes(control, relative)
    return object_from(raw), raw


def run_command(argv, **kwargs):
    return subprocess.run(argv, capture_output=True, timeout=kwargs.pop('timeout', 12), env=SAFE_ENV, **kwargs)


def listeners(port):
    # Read every listener and its bound address. Empty status 1 is lsof's no-match result.
    result = run_command(['/usr/sbin/lsof', '-nP', '-iTCP:' + str(port), '-sTCP:LISTEN', '-Fpn'], text=True)
    require(result.returncode in (0, 1) and not result.stderr, 'LISTENER_INVENTORY ' + str(port))
    if result.returncode == 1:
        require(not result.stdout, 'PARTIAL_LISTENER_INVENTORY ' + str(port))
        return set()
    result_set = set()
    pid = None
    for line in result.stdout.splitlines():
        require(line, 'INVALID_LISTENER_INVENTORY ' + str(port))
        field, value = line[0], line[1:]
        if field == 'p':
            require(matches(PID, value), 'INVALID_LISTENER_PID')
            pid = value
        elif field == 'n':
            require(pid is not None and value.endswith(':' + str(port)), 'INVALID_LISTENER_ADDRESS')
            result_set.add((pid, value))
        else:
            require(field == 'f', 'INVALID_LISTENER_FIELD')
    require(result_set, 'MISSING_LISTENER_ADDRESS ' + str(port))
    return result_set


def process_identity(control, pid):
    require(matches(PID, pid), 'INVALID_PROCESS_PID')
    require(sha(control_bytes(control, PROBE_PATH)) == PROBE_HASH, 'PROCESS_PROBE_HASH')
    result = run_command([JAVA, '-XX:+DisableAttachMechanism', '--source', '17', str(control / PROBE_PATH), pid])
    require(result.returncode == 0, 'PROCESS_IDENTITY_UNAVAILABLE pid=' + pid)
    identity = object_from(result.stdout)
    require(identity.get('pid') == pid and type(identity.get('startedAt')) is int and
            identity['startedAt'] > 0 and isinstance(identity.get('executable'), str), 'PROCESS_IDENTITY pid=' + pid)
    return identity


def process_arguments(pid):
    result = run_command(['/bin/ps', '-ww', '-p', pid, '-o', 'command='], text=True)
    require(result.returncode == 0 and len(result.stdout.splitlines()) == 1 and not result.stderr,
            'PROCESS_COMMAND_UNAVAILABLE pid=' + pid)
    return result.stdout.split()


def sql_text(value):
    return 'NULL' if value is None else "CONVERT(UNHEX('" + str(value).encode().hex() + "') USING utf8mb4)"


def db_sql(lane, query, *, instance=None, on_acknowledged=None):
    command = [MYSQL, '--no-defaults', '--no-login-paths', '--protocol=SOCKET', '--skip-reconnect',
               '--socket=' + str(lane / 'mysql.sock'), '-uroot', '-N', '-B', '--raw', '--binary-mode',
               '--default-character-set=utf8mb4', '--database=' + DB]
    if instance is not None:
        # Abort this socket session before a mutation if it no longer points to the checked DB.
        # The batch client exits on a failed PREPARE, and reconnect is disabled.
        identity = ' AND '.join(f'BINARY {field} = BINARY {sql_text(instance[key])}' for field, key in (
            ('@@server_uuid', 'serverUuid'), ('@@socket', 'socket'), ('@@datadir', 'dataDirectory'), ('DATABASE()', 'database')))
        query = (f"SET @verify_target=IF({identity} AND @@port={DB_PORT} AND CURRENT_USER()='root@localhost',"
                 "'SELECT 1','invalid acceptance instance'); PREPARE verify_target FROM @verify_target; "
                 'DEALLOCATE PREPARE verify_target;\n' + query)
    result = run_command(command, input=query.encode(), timeout=30)
    require(result.returncode == 0, 'DB_COMMAND_FAILED')
    if on_acknowledged is not None:
        on_acknowledged()
    return result.stdout.decode().rstrip('\n')


def database_identity(control, lane, target, host):
    secure(lane, stat.S_ISDIR)
    secure(lane / 'mysql.sock', stat.S_ISSOCK)
    raw = db_sql(lane, 'SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER(),@@pid_file')
    expected = [target['serverUuid'], str(DB_PORT), str(lane / 'mysql.sock'), target['dataDirectory'],
                DB, 'root@localhost', str(lane / 'mysql.pid')]
    require(raw.split('\t') == expected, 'DB_TARGET_IDENTITY')
    pid_file = lane / 'mysql.pid'
    secure(pid_file, stat.S_ISREG)
    server_pid = host['serverPid']
    require(pid_file.read_text().strip() == server_pid, 'DB_PID_FILE')
    server = process_identity(control, server_pid)
    require(server['startedAt'] == host['serverStartedAt'] and Path(server['executable']).name == 'mysqld',
            'DB_PROCESS_IDENTITY')
    require(listeners(DB_PORT) == {(server_pid, '127.0.0.1:' + str(DB_PORT))}, 'DB_LISTENER_BINDING')


def read_registry(control):
    try:
        raw = control_bytes(control, 'launches/index.jsonl', limit=8 * 1024 * 1024)
    except FileNotFoundError:
        return []
    rows = [object_from(line) for line in raw.splitlines() if line]
    ids = [row.get('launchId') for row in rows]
    require(all(row.get('event') == 'ISSUE' for row in rows) and all(matches(UUID, value) for value in ids)
            and len(set(ids)) == len(ids), 'INVALID_ISSUE_REGISTRY')
    return rows


def load_live(control, lane, launcher_hash, bound_listener, variant=None):
    require(len(bound_listener) == 1, 'LIVE_LISTENER_BINDING')
    listener_pid, address = next(iter(bound_listener))
    require(address == '127.0.0.1:' + str(APP_PORT), 'LIVE_LISTENER_ADDRESS')
    approval, approval_raw = read_object(control, APPROVAL_PATH)
    approval_hash = sha(approval_raw)
    now = now_ms()
    require((approval.get('version'), approval.get('evidenceType'), approval.get('cycleId'), approval.get('decisionId')) ==
            (1, 'ACCEPTANCE_ROOT_APPROVAL_V1', CYCLE, 'D-ENV-ACC-01'), 'APPROVAL_SCOPE')
    approved_at, expires_at = approval.get('approvedAt'), approval.get('expiresAt')
    require(type(approved_at) is int and type(expires_at) is int and approved_at <= now < expires_at
            and expires_at - approved_at <= 3600000, 'APPROVAL_WINDOW')
    target, host = approval['target'], approval['localHost']
    require(matches(UUID, target.get('serverUuid')) and target.get('port') == DB_PORT
            and target.get('socket') == str(lane / 'mysql.sock')
            and target.get('dataDirectory') in (str(lane / 'mysql-data'), str(lane / 'mysql-data') + '/')
            and target.get('account') == APP_ACCOUNT and target.get('database') == DB, 'APPROVAL_TARGET')
    require(approval.get('ownerUid') == host.get('ownerUid') == str(os.getuid()) and host.get('cycleRoot') == str(lane)
            and matches(UUID, host.get('hostRecordId')) and matches(PID, host.get('serverPid'))
            and type(host.get('serverStartedAt')) is int, 'APPROVAL_HOST')
    require(matches(SHA, launcher_hash) and approval.get('launcherHash') == launcher_hash
            and sha(control_bytes(control, LAUNCHER_PATH)) == launcher_hash, 'LAUNCHER_HASH')
    records = [record for record in read_registry(control) if record.get('approvalSha256') == approval_hash]
    require(len(records) == 1, 'APPROVAL_NOT_UNIQUELY_REGISTERED')
    issue = records[0]
    launch = issue['launchId']
    issued_at = issue.get('issuedAt')
    require(type(issued_at) is int and approved_at <= issued_at <= now and issue.get('expiresAt') == expires_at
            and issue.get('targetIdentityHash') == sha(canonical(target)), 'ISSUE_BINDING')
    require(issue.get('variant') in ('FULL', 'LEGACY') and (variant is None or issue['variant'] == variant.upper()),
            'ISSUE_VARIANT')
    prepared = 'prepared/' + launch + '/'
    plan, plan_raw = read_object(control, prepared + 'plan.json')
    require(plan.get('version') == 1 and plan.get('cycleId') == CYCLE and plan.get('launchId') == launch
            and matches(UUID, plan.get('writeRecordId')) and matches(UUID, plan.get('historyRecordId')), 'PLAN_BINDING')
    application_args = plan.get('applicationArguments')
    require(isinstance(application_args, list) and all(isinstance(arg, str) and re.fullmatch(r'--[^=\s]+=[^\s]+', arg)
            for arg in application_args), 'INVALID_PLAN_ARGUMENTS')
    args = dict(arg[2:].split('=', 1) for arg in application_args)
    require(len(args) == len(application_args) and args.get('server.port') == str(APP_PORT)
            and args.get('server.address') == '127.0.0.1' and args.get('spring.datasource.url') == JDBC_URL
            and args.get('spring.datasource.username') == APP_ACCOUNT.split('@', 1)[0], 'PLAN_TARGET_BINDING')
    manifest, manifest_raw = read_object(control, prepared + 'runtime-manifest.json')
    config, config_raw = read_object(control, prepared + 'resolved-config.json')
    require(sha(manifest_raw) == approval['runtimeManifest']['sha256'] and sha(config_raw) == approval['resolvedConfig']['sha256']
            and config.get('checkMaterialEnabled') is (issue['variant'] == 'FULL'), 'PLAN_CONFIGURATION_HASH')
    jar_hash = manifest.get('buildHash')
    require(matches(SHA, jar_hash), 'PLAN_BUILD_HASH')
    jar_relative = 'packages/' + jar_hash + '.jar'
    with open_control(control, jar_relative) as jar:
        require(0 < os.fstat(jar.fileno()).st_size <= 128 * 1024 * 1024, 'JAR_SIZE')
        require(hashlib.file_digest(jar, 'sha256').hexdigest() == jar_hash, 'JAR_HASH')
    for name, purpose in (('write', 'LOCAL_LEGACY_WRITE'), ('history', 'LOCAL_HISTORY_READ')):
        permit, permit_raw = read_object(control, prepared + name + '-permit.json')
        require(sha(permit_raw) == issue.get(name + 'PermitSha256'), 'REGISTERED_PERMIT_HASH ' + name)
        require(permit.get('cycleId') == CYCLE and permit.get('launchId') == launch and permit.get('purpose') == purpose
                and permit.get('issuedAt') == issued_at and permit.get('expiresAt') == expires_at
                and permit.get('target') == target and permit.get('localHost') == host
                and permit.get('issuerArtifactHash') == launcher_hash and permit.get('executable', {}).get('sha256') == jar_hash
                and permit.get('runtimeManifestHash') == sha(manifest_raw) and permit.get('configHash') == sha(config_raw),
                'PERMIT_BINDING ' + name)
    launch_prefix = 'launches/' + launch + '/'
    consumed, consumed_raw = read_object(control, launch_prefix + 'consumed.json')
    issuance, issuance_raw = read_object(control, launch_prefix + 'issuance.json')
    app_pid, launcher_pid = consumed.get('applicationPid'), consumed.get('launcherPid')
    app_started, launcher_started, consumed_at = (consumed.get(key) for key in ('applicationStartedAt', 'launcherStartedAt', 'consumedAt'))
    require(consumed.get('version') == 1 and consumed.get('state') == 'CONSUMED' and consumed.get('launchId') == launch
            and matches(PID, app_pid) and matches(PID, launcher_pid) and app_pid != launcher_pid and app_pid == listener_pid
            and launcher_pid == issue.get('coordinatorPid') and all(type(v) is int for v in (app_started, launcher_started, consumed_at))
            and launcher_started <= issued_at <= app_started <= consumed_at <= now < expires_at, 'CONSUMED_PROCESS_BINDING')
    for record, state in ((issuance, 'ISSUED'), (consumed, 'CONSUMED')):
        require(record.get('version') == 1 and record.get('state') == state and record.get('launchId') == launch
                and record.get('launcherPid') == launcher_pid and record.get('launcherStartedAt') == launcher_started
                and record.get('writePermitHash') == issue['writePermitSha256']
                and record.get('historyPermitHash') == issue['historyPermitSha256'], 'LAUNCH_PERMIT_BINDING ' + state)
    require(type(issuance.get('issuedAt')) is int and issued_at <= issuance['issuedAt'] <= app_started,
            'ISSUANCE_TIME_BINDING')
    app = process_identity(control, app_pid)
    launcher = process_identity(control, launcher_pid)
    require(app['executable'] == JAVA and app['startedAt'] == app_started and app.get('parentPid') == launcher_pid,
            'LIVE_APPLICATION_BINDING')
    require(launcher['executable'] == ACTUAL_PYTHON and launcher['startedAt'] == launcher_started, 'LIVE_LAUNCHER_BINDING')
    launcher_args = process_arguments(launcher_pid)
    require(launcher_args and launcher_args[0] in (PYTHON, ACTUAL_PYTHON) and
            launcher_args[1:] == ['-I', '-B', str(control / LAUNCHER_PATH), '--launch-id', launch], 'LIVE_LAUNCHER_COMMAND')
    incoming = dict(version=1, cycleId=CYCLE, launchId=launch, controlRoot=str(control), jarRelativePath=jar_relative,
                    writeRecordId=plan['writeRecordId'], historyRecordId=plan['historyRecordId'],
                    writePermitHash=issue['writePermitSha256'], historyPermitHash=issue['historyPermitSha256'],
                    runtimeManifestHash=sha(manifest_raw), issuanceHash=sha(issuance_raw))
    require(process_arguments(app_pid) == [JAVA, '-XX:+DisableAttachMechanism', '-Duser.timezone=Asia/Shanghai',
            '-Dopening.local.launch=' + launch, '-Dopening.local.input-sha256=' + sha(canonical(incoming)),
            '-jar', str(control / jar_relative), *application_args], 'LIVE_APPLICATION_COMMAND')
    database_identity(control, lane, target, host)
    return {'launch': launch, 'approval': approval, 'approvalHash': approval_hash, 'listeners': bound_listener,
            'app': app, 'launcher': launcher, 'consumedHash': sha(consumed_raw), 'planHash': sha(plan_raw),
            'launcherHash': launcher_hash}


def recheck_live(control, evidence, *, check_processes=True):
    require(now_ms() < evidence['approval']['expiresAt'] and
            sha(control_bytes(control, APPROVAL_PATH)) == evidence['approvalHash'], 'APPROVAL_CHANGED')
    require(listeners(APP_PORT) == evidence['listeners'], 'LIVE_LISTENER_CHANGED')
    launch = evidence['launch']
    require(sha(control_bytes(control, 'launches/' + launch + '/consumed.json')) == evidence['consumedHash']
            and sha(control_bytes(control, 'prepared/' + launch + '/plan.json')) == evidence['planHash']
            and sha(control_bytes(control, LAUNCHER_PATH)) == evidence['launcherHash'], 'LAUNCH_EVIDENCE_CHANGED')
    if check_processes:
        for key in ('app', 'launcher'):
            require(process_identity(control, evidence[key]['pid']) == evidence[key], 'LIVE_PROCESS_CHANGED ' + key)


@contextmanager
def launch_operation(control, evidence):
    # Serialize verify and stop without creating or changing a control-root file.
    relative = 'launches/' + evidence['launch'] + '/consumed.json'
    with open_control(control, relative) as record:
        fcntl.flock(record, fcntl.LOCK_EX | fcntl.LOCK_NB)
        require(sha(record.read(524289)) == evidence['consumedHash'], 'CONSUMED_CHANGED_BEFORE_LOCK')
        yield


@contextmanager
def verified_target(control, lane, launcher_hash, variant=None):
    evidence = load_live(control, lane, launcher_hash, listeners(APP_PORT), variant)
    with launch_operation(control, evidence):
        recheck_live(control, evidence)
        yield evidence


def quiet_without_listener(control):
    records = {row['launchId'] for row in read_registry(control)}
    application_markers = {'-Dopening.local.launch=' + launch for launch in records}
    lock = 'locks/' + DB + '.lock'
    if os.path.lexists(control / lock):
        with open_control(control, lock) as handle:
            require(os.fstat(handle.fileno()).st_size == 0, 'UNEXPECTED_ACCEPTANCE_LOCK_CONTENT')
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)

    result = run_command(['/bin/ps', '-wwaxo', 'pid=,command='], text=True)
    require(result.returncode == 0 and not result.stderr and result.stdout.strip(), 'PROCESS_INVENTORY')
    coordinators = {str(control / 'bin' / name) for name in (
        'opening-acceptance-coordinator.py', 'opening-acceptance-reissue-collector.py')}
    for line in result.stdout.splitlines():
        pid, *argv = line.split()
        require(matches(PID, pid) and argv, 'INVALID_PROCESS_INVENTORY')
        if application_markers.intersection(argv[1:]):
            raise Untrusted('REGISTERED_APPLICATION_WITHOUT_LISTENER pid=' + pid)
        if '--spring.datasource.url=' + JDBC_URL in argv[1:] or coordinators.intersection(argv[1:]):
            raise Untrusted('ACCEPTANCE_PROCESS_WITHOUT_LISTENER pid=' + pid)
        if str(control / LAUNCHER_PATH) not in argv[1:]:
            continue
        require(len(argv) == 6 and argv[0] in (PYTHON, ACTUAL_PYTHON) and argv[1:4] ==
                ['-I', '-B', str(control / LAUNCHER_PATH)] and argv[4] == '--launch-id'
                and matches(UUID, argv[5]), 'UNRECOGNIZED_LAUNCHER_WITHOUT_LISTENER pid=' + pid)
        launch = argv[5]
        require(launch not in records, 'REGISTERED_LAUNCHER_WITHOUT_LISTENER pid=' + pid)
        plan, _ = read_object(control, 'prepared/' + launch + '/plan.json')
        require(plan.get('launchId') == launch and plan.get('cycleId') == 'DEV-SAAS-20261108-01',
                'UNRECOGNIZED_LAUNCHER_WITHOUT_LISTENER pid=' + pid)
    require(not listeners(APP_PORT), 'LISTENER_APPEARED_DURING_STOP')


def live_pid(pid):
    result = run_command(['/bin/ps', '-p', pid, '-o', 'stat='], text=True)
    require(result.returncode in (0, 1) and not result.stderr, 'PROCESS_INVENTORY pid=' + pid)
    if result.returncode == 1:
        require(not result.stdout.strip(), 'PARTIAL_PROCESS_INVENTORY pid=' + pid)
        return False
    status = result.stdout.strip()
    require(status and not any(c.isspace() for c in status), 'INVALID_PROCESS_STATE pid=' + pid)
    return not status.startswith('Z')


def stop_launch(control, lane, launcher_hash):
    current = listeners(APP_PORT)
    if not current:
        quiet_without_listener(control)
        print('19608 has no listener or active acceptance launcher; no process signalled')
        return
    evidence = load_live(control, lane, launcher_hash, current)
    with launch_operation(control, evidence):
        approval = evidence['approval']
        database_identity(control, lane, approval['target'], approval['localHost'])
        recheck_live(control, evidence)
        app_pid, launcher_pid = (evidence[key]['pid'] for key in ('app', 'launcher'))
        # The Java process handles TERM. Its Python parent reaps the child and releases the lock.
        print('stopping trusted acceptance application: launchId=' + evidence['launch'] + ' pid=' + app_pid, flush=True)
        os.kill(int(app_pid), signal.SIGTERM)
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            remaining = listeners(APP_PORT)
            require(not remaining or remaining == current, 'FOREIGN_LISTENER_AFTER_STOP')
            if not remaining and not live_pid(app_pid) and not live_pid(launcher_pid):
                print('trusted acceptance launcher stopped: launchId=' + evidence['launch'])
                return
            time.sleep(0.25)
        raise Untrusted('TRUSTED_PROCESS_EXIT_NOT_CONFIRMED')


@contextmanager
def interruptible():
    def interrupted(number, _frame):
        raise Untrusted('INTERRUPTED ' + signal.Signals(number).name)
    previous = {kind: signal.signal(kind, interrupted) for kind in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)}
    try:
        yield
    finally:
        for kind, handler in previous.items():
            signal.signal(kind, handler)


def verify_canaries(control, lane, evidence, variant):
    import http.client
    import secrets

    merchant, seed_shop, admin, platform = 899850900, 899850901, 899850902, 899850903
    role, permission_link, user_link = 999901002, 999901003, 999901004
    package, subscription, opening = 990200000000000101, 990200000000000001, 999903001001
    password = secrets.token_urlsafe(24)
    tag = secrets.token_hex(8)
    role_code = 'verify_' + tag
    no_login = 'launch-only-no-password'
    cleanup = []
    pending_http = None
    pending_sql = None
    marker = 'acceptance-canary-' + tag
    approval = evidence['approval']
    print('canary run=' + tag, flush=True)

    def sql(query):
        return db_sql(lane, query)

    def live_write(*, check_processes=False):
        # Repeat the target check after the preflight and before crossing either write boundary.
        recheck_live(control, evidence, check_processes=check_processes)
        database_identity(control, lane, approval['target'], approval['localHost'])

    def mutate(query, *, on_acknowledged=None):
        return db_sql(lane, query, instance=approval['target'], on_acknowledged=on_acknowledged)

    def write(query, *, stage, objects, defer):
        nonlocal pending_sql

        def acknowledge():
            nonlocal pending_sql
            pending_sql = None

        require(pending_sql is None, 'SQL_WRITE_STILL_PENDING')
        live_write()
        # Client failure or disconnect alone cannot establish what MySQL did with the write.
        pending_sql = {'stage': stage, 'objects': objects, 'defer': (defer,)}
        return mutate(query, on_acknowledged=acknowledge)

    def transaction(statements):
        return 'START TRANSACTION;\n' + ';\n'.join(statements) + ';\nCOMMIT;'

    def count(table, where):
        return sql(f'SELECT COUNT(*) FROM {table} WHERE {where}')

    def absent(table, where):
        require(count(table, where) == '0', 'OCCUPIED_FIXTURE ' + table)

    def owned_id(table, where, *, required):
        value = sql(f'SELECT id FROM {table} WHERE {where}')
        if value or required:
            require(matches(PID, value), 'FIXTURE_ROW ' + table)
        return value

    def delete_owned(table, where):
        row_id = owned_id(table, where, required=False)
        if row_id:
            mutate(f'DELETE FROM {table} WHERE id={row_id} AND ({where})')
        require(count(table, where) == '0', 'FIXTURE_REMAINS ' + table)

    def call(operation, method, route, body=None, token=None, *, row_id=None, defer=(), seed_user=None):
        nonlocal pending_http
        require(pending_http is None, 'HTTP_WRITE_STILL_PENDING')
        live_write()
        path = route if row_id is None else route.format(id=row_id)
        data = None if body is None else json.dumps(body).encode()
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        # Direct loopback HTTP. This client does not follow redirects or use proxy settings.
        conn = http.client.HTTPConnection('127.0.0.1', APP_PORT, timeout=30)
        try:
            if method != 'GET':
                # A failure while sending can still leave a request running on the server.
                pending_http = {'operation': operation, 'stage': 'send', 'method': method, 'path': route,
                                'requestId': body['requestId'] if route == '/admin/shop' else None,
                                'rowId': row_id, 'defer': defer, 'seedUser': seed_user}
            conn.request(method, path, data, headers)
            if pending_http is not None:
                pending_http['stage'] = 'response'
            with conn.getresponse() as response:
                require(response.status == 200, f'UNEXPECTED_HTTP_STATUS {route} status={response.status}')
                limit = 1048576
                require(response.chunked or response.length is not None, 'UNFRAMED_HTTP_RESPONSE ' + route)
                raw = response.read(limit + 1)
                require(len(raw) <= limit and response.isclosed() and response.length in (None, 0),
                        'INCOMPLETE_HTTP_RESPONSE ' + route)
            payload = json.loads(raw)
            require(isinstance(payload, dict) and type(payload.get('code')) is int and isinstance(payload.get('msg'), str),
                    'INVALID_HTTP_ENVELOPE ' + route)
            code = payload['code']
            if pending_http is not None:
                # A generic system error or duplicate does not give this write's result.
                require(code == 0 or (1000 <= code < 5000 and code != 4002),
                        f'UNCONFIRMED_HTTP_RESULT {route} code={code}')
                pending_http = None
            return payload
        finally:
            conn.close()

    def expect(label, payload, *codes):
        code = payload['code']
        require(code in codes, f'{label} code={code}')
        print(f'canary {label} code={code}', flush=True)
        return payload.get('data')

    credentials = [
        ('admin_user', {'id': admin, 'merchant_id': merchant},
         f"id={admin} AND merchant_id={merchant} AND username='acceptance-local'", ('last_login_at', 'updated_at')),
        ('platform_user', {'id': platform},
         f"id={platform} AND username='acceptance-platform'", ('last_login_at', 'last_login_ip', 'updated_at')),
    ]
    credential_snapshots = []
    for table, key, owner, fields in credentials:
        columns = ','.join(('password_hash', *fields))
        raw = sql(f'SELECT JSON_ARRAY({columns}) FROM {table} WHERE {owner}')
        old = json.loads(raw)
        require(isinstance(old, list) and len(old) == len(fields) + 1 and old[0] == no_login, 'SEED_CREDENTIAL_DRIFT ' + table)
        credential_snapshots.append((table, key, owner, fields, columns, old))
    shop_owner = f'id={seed_shop} AND merchant_id={merchant}'
    shop_raw = sql("SELECT JSON_ARRAY(UNIX_TIMESTAMP(created_at),name,updated_at,opened_at,opened_source,opened_reference,resource_version) "
                   f'FROM shop WHERE {shop_owner} AND archived_at IS NULL')
    seed_meta = json.loads(shop_raw)
    require(isinstance(seed_meta, list) and len(seed_meta) == 7 and seed_meta[3:] == [None, None, None, 0],
            'SEED_SHOP_OPENING_DRIFT')
    require(count('merchant', f"id={merchant} AND merchant_no='OWNED_ACCEPTANCE901'") == '1', 'SEED_MERCHANT')
    table_count = sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")
    require(table_count == '97', 'DB_TABLE_COUNT ' + table_count)
    permission = owned_id('platform_permission', "perm_code='merchant:create'", required=True)

    area_name, category_name, dish_name, merchant_name, shop_name, denied_name = (
        marker + '-' + name for name in ('area', 'category', 'dish', 'merchant', 'shop', 'denied')
    )
    owners = {
        'table_area': f"merchant_id={merchant} AND shop_id={seed_shop} AND name='{area_name}'",
        'dish_category': f"merchant_id={merchant} AND shop_id={seed_shop} AND name='{category_name}'",
        'dish': f"merchant_id={merchant} AND shop_id={seed_shop} AND name='{dish_name}'",
        'merchant': f"name='{merchant_name}'",
        'shop': f"merchant_id={merchant} AND name IN ('{shop_name}','{denied_name}')",
        'resource_request': f"merchant_id={merchant} AND actor_id={admin} AND request_id IN ('{marker}-shop','{marker}-denied')",
    }
    fixed_owners = {
        'platform_role': f"id={role} OR role_code='{role_code}'",
        'platform_role_permission': f'id={permission_link} OR role_id={role}',
        'platform_user_role': f'id={user_link} OR role_id={role} OR user_id={platform}',
        'saas_package_version': f"id={package} OR (package_code='e2e_seed' AND version=1)",
        'merchant_subscription_revision': f"id={subscription} OR (merchant_id={merchant} AND subscription_no='SUB-VERIFY-001')",
        'merchant_entitlement_guard': f'merchant_id={merchant}',
        'shop_opening_evidence': f'id={opening} OR (merchant_id={merchant} AND shop_id={seed_shop})',
    }
    for table, where in (owners | fixed_owners).items():
        # A fixture present on entry is preserved even when it is residue from a prior run.
        absent(table, where)

    bcrypt = run_command(['/usr/sbin/htpasswd', '-niBC', '10', 'acceptance-probe'], input=(password + '\n').encode())
    require(bcrypt.returncode == 0, 'NO_BCRYPT_TOOL')
    new_hash = bcrypt.stdout.decode().strip().removeprefix('acceptance-probe:')
    require(re.fullmatch(r'\$2[aby]\$10\$[./A-Za-z0-9]{53}', new_hash), 'INVALID_BCRYPT_OUTPUT')

    def rotate_credentials():
        for table, key, owner, fields, columns, old in credential_snapshots:
            new_owner = owner + ' AND password_hash=' + sql_text(new_hash)
            def restore(table=table, owner=owner, fields=fields, columns=columns, old=old, new_owner=new_owner):
                # A late login or account update may still change seed metadata independently of the password.
                if pending_http is not None and pending_http['seedUser'] == table:
                    read = f'SELECT password_hash FROM {table} WHERE {owner}'
                    current = sql(read)
                    if current != old[0]:
                        require(current == new_hash, 'CREDENTIALS_NOT_OWNED ' + table)
                        mutate(f'UPDATE {table} SET password_hash={sql_text(old[0])} WHERE {new_owner}')
                        require(sql(read) == old[0], 'PASSWORD_NOT_RESTORED ' + table)
                    return
                read = f'SELECT JSON_ARRAY({columns}) FROM {table} WHERE {owner}'
                current = json.loads(sql(read))
                if current == old:
                    return
                require(isinstance(current, list) and current and current[0] == new_hash,
                        'CREDENTIALS_NOT_OWNED ' + table)
                assignments = ','.join(f'{key}={sql_text(value)}' for key, value in zip(('password_hash', *fields), old))
                mutate(f'UPDATE {table} SET {assignments} WHERE {new_owner}')
                require(json.loads(sql(read)) == old, 'CREDENTIALS_NOT_RESTORED ' + table)
            label = 'credentials ' + table
            cleanup.append((label, restore))
            require(write(f'UPDATE {table} SET password_hash={sql_text(new_hash)} '
                          f'WHERE {owner} AND password_hash={sql_text(no_login)}; SELECT ROW_COUNT();',
                          stage='credential-update', objects={table: key}, defer=label) == '1',
                    'CREDENTIAL_ROTATION ' + table)

    def login(path, username, table, **extra):
        result = expect(path + ' login', call('login', 'POST', path,
                        {'username': username, 'password': password, **extra}, seed_user=table), 0)
        require(isinstance(result, dict) and isinstance(result.get('token'), str) and result['token'], 'LOGIN_TOKEN ' + path)
        return result['token']

    def clean_merchant():
        where = owners['merchant']
        merchant_id = owned_id('merchant', where, required=False)
        if merchant_id:
            # The new tenant is identified by this run's unique marker and confirmed numeric ID.
            for table in ('admin_user_role', 'admin_role_permission', 'admin_user', 'admin_role',
                          'member_level_config', 'opening_source_revision', 'merchant_entitlement_guard'):
                mutate(f'DELETE FROM {table} WHERE merchant_id={merchant_id}')
                require(count(table, f'merchant_id={merchant_id}') == '0', 'FIXTURE_REMAINS ' + table)
            delete_owned('merchant', where)
        # Append-only platform operation logs remain as audit evidence.

    def clean_menu():
        dish_id = owned_id('dish', owners['dish'], required=False)
        if dish_id:
            for table in ('dish_spec', 'sku'):
                mutate(f'DELETE FROM {table} WHERE merchant_id={merchant} AND dish_id={dish_id}')
                require(count(table, f'merchant_id={merchant} AND dish_id={dish_id}') == '0', 'FIXTURE_REMAINS ' + table)
            delete_owned('dish', owners['dish'])

    def clean_shop(name, request_id):
        receipt = f"merchant_id={merchant} AND actor_id={admin} AND request_id='{request_id}'"
        delete_owned('resource_request', receipt + " AND actor_type='ADMIN' AND operation='CREATE'")
        require(count('resource_request', receipt) == '0', 'FIXTURE_REMAINS resource_request')
        owner = f"merchant_id={merchant} AND name='{name}'"
        shop_id = owned_id('shop', owner, required=False)
        if shop_id:
            for table in ('business_hour', 'shop_opening_evidence'):
                mutate(f'DELETE FROM {table} WHERE merchant_id={merchant} AND shop_id={shop_id}')
                require(count(table, f'merchant_id={merchant} AND shop_id={shop_id}') == '0', 'FIXTURE_REMAINS ' + table)
            delete_owned('shop', owner)

    def add_role():
        where = f"id={role} AND role_code='{role_code}'"
        def clean_role():
            if count('platform_role', where) == '1':
                for table, condition in (('platform_user_role', f'id={user_link} AND user_id={platform} AND role_id={role}'),
                    ('platform_role_permission', f'id={permission_link} AND role_id={role} AND perm_id={permission}'),
                    ('platform_role', where)):
                    delete_owned(table, condition)
        label = 'platform role'
        cleanup.append((label, clean_role))
        write(transaction([
            f"INSERT INTO platform_role (id,role_code,name,is_super) VALUES ({role},'{role_code}','Acceptance verify',0)",
            f'INSERT INTO platform_role_permission (id,role_id,perm_id) VALUES ({permission_link},{role},{permission})',
            f'INSERT INTO platform_user_role (id,user_id,role_id) VALUES ({user_link},{platform},{role})',
        ]), stage='role-insert-and-commit', objects={
            'platform_role': {'id': role, 'role_code': role_code},
            'platform_role_permission': {'id': permission_link},
            'platform_user_role': {'id': user_link},
        }, defer=label)

    def add_entitlement():
        # Keep the frozen contract content. A distinct provider reference confirms ownership before cleanup.
        owned_source = 'verify:' + tag
        owned_package = f"id={package} AND source_reference='{owned_source}'"
        owned_subscription = f"id={subscription} AND merchant_id={merchant} AND source_reference='{owned_source}'"
        opened_reference = f'shop_opening_evidence:{opening}'
        evidence_owner = f"id={opening} AND merchant_id={merchant} AND shop_id={seed_shop} AND verified_by='{owned_source}'"
        shop_update = f"{shop_owner} AND opened_reference='{opened_reference}'"
        def clean_entitlement():
            if count('shop_opening_evidence', evidence_owner) == '1':
                mutate(f'UPDATE shop SET opened_at=NULL,opened_source=NULL,opened_reference=NULL,resource_version=0,'
                       f'updated_at={sql_text(seed_meta[2])} WHERE {shop_update}')
                require(sql("SELECT JSON_ARRAY(UNIX_TIMESTAMP(created_at),name,updated_at,opened_at,opened_source,opened_reference,resource_version) "
                            f'FROM shop WHERE {shop_owner} AND archived_at IS NULL') == shop_raw, 'SEED_SHOP_NOT_RESTORED')
                delete_owned('shop_opening_evidence', evidence_owner)
            if count('merchant_subscription_revision', owned_subscription) == '1':
                mutate(f'DELETE FROM merchant_entitlement_guard WHERE merchant_id={merchant} AND current_subscription_id={subscription}')
                require(count('merchant_entitlement_guard', f'merchant_id={merchant} AND current_subscription_id={subscription}') == '0',
                        'FIXTURE_REMAINS merchant_entitlement_guard')
                delete_owned('merchant_subscription_revision', owned_subscription)
            delete_owned('saas_package_version', owned_package)
        label = 'shop entitlement'
        cleanup.append((label, clean_entitlement))
        opened_ms = int(round(float(seed_meta[0]) * 1000))
        row_hash = sha(f'{seed_shop}|{merchant}|{seed_meta[1]}|{opened_ms}'.encode())
        evidence_body = canonical({
            'schemaVersion': 1, 'merchantId': str(merchant), 'shopId': str(seed_shop), 'sourceType': 'LEGACY_OPENED',
            'evidenceClass': 'LOCAL_SYNTHETIC', 'openedAt': opened_ms, 'timeSource': 'SOURCE_CREATED_AT',
            'legacyRowHash': row_hash,
            'manifest': {'reference': 'verify:seed-lease-manifest', 'sha256': '0'*64, 'entryKey': f'tenant:{merchant}/shop:{seed_shop}'},
            'sourceArtifacts': [{'reference': 'verify:acceptance-seed.sql', 'sha256': '1'*64, 'entryKey': f'tenant:{merchant}/shop:{seed_shop}'}],
            'verification': {'verifiedBy': owned_source, 'reference': CYCLE, 'verifiedAt': opened_ms + 1000},
        }).decode()
        # Preserve the frozen quota terms and bind the per-run source in both representations.
        snapshot = json.loads(FROZEN_SNAPSHOT)
        snapshot['sourceReference'] = owned_source
        snapshot['prices']['source'] = owned_source
        contract = canonical(snapshot).decode()
        contract_hash = sha(contract.encode())
        fields = ('id,package_code,version,name,status,schema_version,billing_cycles_json,base_prices_json,'
                  'extra_shop_prices_json,feature_packages_json,capabilities_json,quotas_json,source_reference')
        caps, quotas = (sql_text(canonical(snapshot[key]).decode()) for key in ('capabilities', 'quotas'))
        statements = [
            f"INSERT INTO saas_package_version ({fields}) VALUES ({package},'e2e_seed',1,'Acceptance verify','PUBLISHED',1,'[\"YEAR\"]','{{}}','{{}}','[]',{caps},{quotas},'{owned_source}')",
            ('INSERT INTO merchant_subscription_revision (id,merchant_id,subscription_no,package_version_id,'
             'snapshot_schema_version,snapshot_json,snapshot_hash,billing_cycle,contract_kind,service_start,service_end,grace_end,time_source,'
             'status,configuration_status,entitlement_version,source_reference) '
             f"VALUES ({subscription},{merchant},'SUB-VERIFY-001',{package},1,{sql_text(contract)},'{contract_hash}',"
             "'YEAR','SUBSCRIPTION','2026-01-01 00:00:00.000','2031-01-01 00:00:00.000','2031-01-01 00:00:00.000',"
             f"'EXPLICIT_CONTRACT','ACTIVE','READY',1,'{owned_source}')"),
            f'INSERT INTO merchant_entitlement_guard (merchant_id,version,current_subscription_id) VALUES ({merchant},1,{subscription})',
            ('INSERT INTO shop_opening_evidence (id,merchant_id,shop_id,schema_version,source_type,evidence_class,opened_at,time_source,'
             'manifest_reference,manifest_sha256,legacy_row_hash,evidence_json,evidence_hash,verified_by,verification_reference,verified_at,created_at,status) '
             f"VALUES ({opening},{merchant},{seed_shop},1,'LEGACY_OPENED','LOCAL_SYNTHETIC',FROM_UNIXTIME({opened_ms/1000}),"
             f"'SOURCE_CREATED_AT','verify:seed-lease-manifest','{'0'*64}','{row_hash}',{sql_text(evidence_body)},"
             f"'{sha(evidence_body.encode())}','{owned_source}','{CYCLE}',FROM_UNIXTIME({(opened_ms+1000)/1000}),"
             f"GREATEST(NOW(3),FROM_UNIXTIME({(opened_ms+1000)/1000})),'VERIFIED')"),
            ("UPDATE shop SET opened_at=created_at,opened_source='LEGACY_OPENED',resource_version=1,"
             f"opened_reference='{opened_reference}' WHERE {shop_owner} AND opened_source IS NULL AND opened_at IS NULL "
             'AND opened_reference IS NULL AND resource_version=0'),
            'SELECT ROW_COUNT()',
        ]
        objects = {
            'saas_package_version': {'id': package, 'source_reference': owned_source},
            'merchant_subscription_revision': {'id': subscription, 'merchant_id': merchant, 'source_reference': owned_source},
            'merchant_entitlement_guard': {'merchant_id': merchant, 'current_subscription_id': subscription},
            'shop_opening_evidence': {'id': opening, 'merchant_id': merchant, 'shop_id': seed_shop, 'verified_by': owned_source},
            'shop': {'id': seed_shop, 'merchant_id': merchant, 'opened_reference': opened_reference},
        }
        require(write(transaction(statements), stage='entitlement-insert-and-commit', objects=objects, defer=label) == '1',
                'SEED_SHOP_OPENING_FIXTURE')

    def create_shop(operation, name, request_id, admin_token):
        scope = 'shop and request receipt ' + request_id
        cleanup.append((scope, lambda: clean_shop(name, request_id)))
        return call(operation, 'POST', '/admin/shop', {
            'requestId': request_id, 'contractVersion': 2, 'name': name, 'type': 1,
            'contactPhone': '+86 13800000000', 'address': 'Acceptance verify', 'reason': 'Acceptance verify',
            'businessHours': [{'dayType': 8, 'openTime': '09:00', 'closeTime': '22:00'}],
        }, admin_token, defer=(scope, 'shop entitlement'))

    try:
        live_write(check_processes=True)
        rotate_credentials()
        platform_token = login('/platform/login', 'acceptance-platform', 'platform_user')
        admin_token = login('/admin/login', 'acceptance-local', 'admin_user', merchantNo='OWNED_ACCEPTANCE901')
        merchant_payload = {'name': merchant_name, 'shortName': 'Acceptance verify', 'contactName': 'Acceptance verify',
                            'adminUsername': marker, 'adminPassword': secrets.token_urlsafe(24), 'contractMode': 'DRAFT_ONLY'}
        cleanup.append(('platform merchant', clean_merchant))
        expect('platform-gate-denied', call('platform-gate-denied', 'POST', '/platform/merchant/onboard',
               merchant_payload, platform_token, defer=('platform merchant',)), 2003)
        absent('merchant', owners['merchant'])
        cleanup.append(('table area', lambda: delete_owned('table_area', owners['table_area'])))
        expect('table-createArea', call('table-createArea', 'POST', '/admin/table-area',
               {'shopId': seed_shop, 'name': area_name, 'sort': 1}, admin_token, defer=('table area',)), 0)
        owned_id('table_area', owners['table_area'], required=True)
        roles = call('role-list', 'GET', '/admin/role/list', token=admin_token).get('data')
        roles = roles.get('records') if isinstance(roles, dict) else roles
        role_id = roles[0]['id'] if isinstance(roles, list) and roles else 1
        expect('staff-anti-demote-denied', call('staff-anti-demote-denied', 'PUT', '/admin/account/{id}/roles',
               [role_id], admin_token, row_id=admin, seed_user='admin_user'), 2003)
        if variant == 'full':
            expect('w1a-entitlement-gate-denied', create_shop('w1a-entitlement-gate-denied', denied_name,
                   marker + '-denied', admin_token), 3013)
        cleanup.append(('menu category', lambda: delete_owned('dish_category', owners['dish_category'])))
        expect('menu-createCategory', call('menu-createCategory', 'POST', '/admin/dish/category',
               {'shopId': seed_shop, 'name': category_name, 'sort': 1, 'status': 1},
               admin_token, defer=('menu category',)), 0)
        category_id = owned_id('dish_category', owners['dish_category'], required=True)
        cleanup.append(('menu dish', clean_menu))
        expect('menu-create', call('menu-create', 'POST', '/admin/dish', {'name': dish_name, 'shopId': seed_shop,
               'categoryId': category_id, 'price': 1000, 'status': 1}, admin_token, defer=('menu dish', 'menu category')), 0)
        dish_id = owned_id('dish', owners['dish'], required=True)
        expect('menu-changePrice', call('menu-changePrice', 'PUT', '/admin/dish/{id}/price',
               {'price': 1200, 'vipPrice': 1100}, admin_token, row_id=dish_id, defer=('menu dish', 'menu category')), 0)
        require(sql("SELECT CONCAT(price,'|',vip_price) FROM dish WHERE id=" + dish_id) == '1200|1100', 'DISH_PRICE_ROW')
        if variant == 'full':
            expect('check-strict-intent-denied', call('check-strict-intent-denied', 'POST', '/admin/shop/{id}/opening/checks',
                   {}, admin_token, row_id=seed_shop), 1001)
            expect('profile-strict-intent-denied', call('profile-strict-intent-denied', 'PUT', '/admin/shop/{id}/opening/profile',
                   {}, admin_token, row_id=seed_shop), 1000, 1001)
        add_role()
        platform_token = login('/platform/login', 'acceptance-platform', 'platform_user')
        expect('platform-onboard', call('platform-onboard', 'POST', '/platform/merchant/onboard',
               merchant_payload, platform_token, defer=('platform merchant',)), 0)
        merchant_id = owned_id('merchant', owners['merchant'], required=True)
        print('platform-onboard row-readback id=' + merchant_id)
        add_entitlement()
        expect('w1a-shop-create', create_shop('w1a-shop-create', shop_name, marker + '-shop', admin_token), 0)
        shop_id = owned_id('shop', f"merchant_id={merchant} AND name='{shop_name}'", required=True)
        print('w1a-shop-create row-readback id=' + shop_id)
    finally:
        cleanup_errors = []
        deferred = set()
        pending_writes = (
            ('HTTP', pending_http, 'Confirm the server request has finished'),
            ('SQL', pending_sql, 'Confirm the original MySQL statement or transaction has ended'),
        )
        for transport, pending, recovery in pending_writes:
            if pending is None:
                continue
            deferred.update(pending['defer'])
            detail = {**pending, 'marker': marker, 'launchId': evidence['launch']}
            print(f'UNTRUSTED CLEANUP {transport}_OUTCOME_UNKNOWN ' + canonical(detail).decode(), file=sys.stderr, flush=True)
            print(recovery + ' before inspecting the marked rows and their dependencies on the verified acceptance instance.',
                  file=sys.stderr, flush=True)
        if cleanup:
            try:
                database_identity(control, lane, approval['target'], approval['localHost'])
            except Exception as error:
                cleanup_errors.append('DB identity: ' + failure_detail(error))
            else:
                for label, restore in reversed(cleanup):
                    if label in deferred:
                        continue
                    try:
                        restore()
                    except Exception as error:
                        cleanup_errors.append(label + ': ' + failure_detail(error))
        if cleanup_errors or pending_http is not None or pending_sql is not None:
            for message in cleanup_errors:
                print('UNTRUSTED CLEANUP ' + message, file=sys.stderr, flush=True)
            if sys.exc_info()[0] is None:
                raise Untrusted('CLEANUP_FAILED')
        else:
            print('cleanup ok probe rows and seed credentials restored', flush=True)
    print('db assertions ok tables=' + table_count)


def failure_detail(error):
    return str(error) if isinstance(error, Untrusted) else type(error).__name__


def main(argv=None):
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('verify', 'stop'))
    parser.add_argument('launcher_hash')
    parser.add_argument('variant', nargs='?', choices=('full', 'legacy'), default='full')
    args = parser.parse_args(argv)
    try:
        if args.mode == 'stop':
            stop_launch(CONTROL, LANE, args.launcher_hash)
        else:
            with interruptible(), verified_target(CONTROL, LANE, args.launcher_hash, args.variant) as evidence:
                launch = evidence['launch']
                print('audit-index and process-tree ok launchId=' + launch, flush=True)
                verify_canaries(CONTROL, LANE, evidence, args.variant)
                recheck_live(CONTROL, evidence)
                print('ACCEPTANCE_TRUSTED ' + launch + ' ' + evidence['approvalHash'], flush=True)
    except (Exception, KeyboardInterrupt) as error:
        prefix = 'STOP_UNTRUSTED_TARGET ' if args.mode == 'stop' else 'UNTRUSTED '
        print(prefix + failure_detail(error), file=sys.stderr, flush=True)
        return 2
    return 0


FROZEN_SNAPSHOT = '{"billingCycle":"YEAR","capabilities":[{"code":"stored_card","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"multi_shop","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"coupon_package","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"advanced_report","enabled":true,"scope":{"mode":"TENANT","shopIds":[]}},{"code":"paid_card","enabled":false,"scope":{"mode":"TENANT","shopIds":[]}}],"contractKind":"SUBSCRIPTION","explicitWindow":{"graceEnd":1924963200000,"serviceEnd":1924963200000,"serviceStart":1767196800000,"timeSource":"EXPLICIT_CONTRACT"},"package":{"code":"e2e_seed","id":"990200000000000101","version":1},"prices":{"base":null,"currency":"CNY","extraShop":null,"featurePackages":[],"source":"SEED:DEV-FIX-20261113-01/OPEN-02","unit":"FEN"},"quotas":[{"countingPolicy":"OPENED_NOT_ARCHIVED","limit":null,"mode":"UNLIMITED","resource":"SHOP"}],"schemaVersion":1,"sourceReference":"SEED:DEV-FIX-20261113-01/OPEN-02"}'


if __name__ == '__main__':
    sys.exit(main())
