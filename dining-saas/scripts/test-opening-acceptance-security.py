#!/usr/bin/env python3
"""Offline acceptance safety checks. All process, HTTP and MySQL operations are substitutes."""
from contextlib import ExitStack, redirect_stderr, redirect_stdout
import fcntl
from http.client import HTTPResponse, RemoteDisconnected
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import signal
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import opening_acceptance_target as target

SCRIPTS = Path(__file__).resolve().parent
LAUNCH = '12345678-1111-4321-8765-0123456789ab'
NOW = 1795240000000
APP, LAUNCHER, SERVER = '39023', '39022', '39021'
PINNED_LAUNCHER = b'temporary launcher fixture\n'
PINNED_PROBE = b'temporary process identity fixture\n'
PIN = target.sha(PINNED_LAUNCHER)


def load_script(filename):
    spec = importlib.util.spec_from_file_location(filename.removesuffix('.py'), SCRIPTS / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


installer = load_script('install-local-launcher.py')
callback = load_script('verify-component-callback.py')


class CanaryModel:
    """Small state model for checking the successful verify-or-restore choreography."""

    def __init__(self):
        self.rows = {}
        self.seed_shop = [1795200000, 'Acceptance lane shop', 'seed-shop-updated', None, None, None, 0]
        self.series = iter(zip(('table_area', 'dish_category', 'dish', 'merchant', 'shop'), range(51001, 51006)))
        self.granted = False
        self.requests = []
        self.pending = []
        self.delay = lambda _method, _path, _payload: False
        self.after_delayed_send = lambda: None
        self.response_bytes_missing = lambda _method, _path: 0
        self.response_code = lambda _path, code: code
        self.response_error = TimeoutError
        self.on_login = lambda _path: None

    def http(self, method, path, body, _headers):
        payload = None if body is None else json.loads(body)
        self.requests.append((method, path))
        if path.endswith('/login'):
            self.on_login(path)
            return 0, {'token': 'offline-canary-fixture'}
        if path.endswith('/role/list'):
            return 0, [{'id': 42}]
        if path.endswith('/roles'):
            return 2003, None
        if path.endswith('/opening/checks') or path.endswith('/opening/profile'):
            return 1001, None
        if path.endswith('/price'):
            return 0, None
        if path == '/platform/merchant/onboard' and not self.granted:
            return 2003, None
        if path == '/admin/shop' and payload['requestId'].endswith('-denied'):
            return 3013, None
        table, row_id = next(self.series)
        self.rows[table] = row_id
        if table == 'shop':
            self.rows['resource_request'] = row_id + 1
        return 0, None

    def sql(self, query):
        if query.startswith('START TRANSACTION;\nINSERT INTO platform_role '):
            self.granted = True
            self.rows.update(platform_role=999901002, platform_role_permission=999901003, platform_user_role=999901004)
            return ''
        if query.startswith('START TRANSACTION;\nINSERT INTO saas_package_version '):
            revision = next(line for line in query.splitlines() if line.startswith('INSERT INTO merchant_subscription_revision '))
            body, digest, reference = re.search(
                r"UNHEX\('([0-9a-f]+)'\) USING utf8mb4\),'([0-9a-f]{64})'.*,'(verify:[0-9a-f]+)'\);$", revision).groups()
            decoded = bytes.fromhex(body)
            snapshot = json.loads(decoded)
            if target.sha(decoded) != digest or snapshot['sourceReference'] != reference:
                raise AssertionError('W1A SQL and snapshot must bind the same source and hash')
            self.rows.update(saas_package_version=990200000000000101, merchant_subscription_revision=990200000000000001,
                             merchant_entitlement_guard=899850900, shop_opening_evidence=999903001001)
            self.seed_shop[2:] = ['probe-updated', 'probe-opened', 'LEGACY_OPENED', 'shop_opening_evidence:999903001001', 1]
            return '1'
        if query.startswith("SELECT CONCAT(price,'|',vip_price)"):
            return '1200|1100'
        if query.startswith('UPDATE shop SET opened_at=NULL'):
            self.seed_shop[2:] = ['seed-shop-updated', None, None, None, 0]
            return ''
        if query.startswith('SELECT JSON_ARRAY(UNIX_TIMESTAMP'):
            return json.dumps(self.seed_shop)
        search = re.match(r'SELECT (COUNT\(\*\)|id) FROM (\w+) WHERE (.*)', query)
        if search:
            kind, table, where = search.groups()
            if table not in self.rows or 'OWNED_ACCEPTANCE901' in where:
                if kind == 'id' and table != 'platform_permission':
                    return ''
                return NotImplemented
            if table == 'resource_request' and "-denied'" in where:
                return '0' if kind == 'COUNT(*)' else ''
            if table == 'shop' and "-denied'" in where:
                return '0' if kind == 'COUNT(*)' else ''
            if table == 'shop_opening_evidence' and 'shop_id=51005' in where:
                return '0' if kind == 'COUNT(*)' else ''
            if table == 'merchant_entitlement_guard' and 'merchant_id=51004' in where:
                return '0' if kind == 'COUNT(*)' else ''
            return '1' if kind == 'COUNT(*)' else str(self.rows[table])
        delete = re.match(r'DELETE FROM (\w+) WHERE (.*)', query)
        if delete:
            table, where = delete.groups()
            other_fixture = (table == 'shop_opening_evidence' and 'shop_id=51005' in where or
                             table == 'merchant_entitlement_guard' and 'merchant_id=51004' in where)
            if table in self.rows and not other_fixture:
                self.rows.pop(table)
            return ''
        return NotImplemented

    def connect(self, *_args, **_kwargs):
        model = self
        class Connection:
            def request(self, *args):
                method, path, body, _headers = args
                if model.delay(method, path, None if body is None else json.loads(body)):
                    model.pending.append(args)
                    self.result = None
                    model.after_delayed_send()
                    return
                code, data = model.http(*args)
                payload = json.dumps({'code': model.response_code(path, code), 'msg': 'substitute', 'data': data}).encode()
                length = len(payload) + model.response_bytes_missing(method, path)
                self.result = f'HTTP/1.1 200 OK\r\nContent-Length: {length}\r\n\r\n'.encode() + payload
            def getresponse(self):
                if self.result is None:
                    raise model.response_error('substitute connection lost')
                response = HTTPResponse(SimpleNamespace(makefile=lambda *_args: io.BytesIO(self.result)))
                response.begin()
                return response
            def close(self):
                pass
        return Connection()

    def finish_pending(self):
        for args in self.pending:
            self.http(*args)
        self.pending.clear()


class SubstituteLane(unittest.TestCase):
    def setUp(self):
        effects = ExitStack()
        self.addCleanup(effects.close)
        self.workspace = Path(effects.enter_context(TemporaryDirectory(prefix='acceptance-security-'))).resolve()
        self.control = self.directory(self.workspace / 'control')
        self.lane = self.directory(self.workspace / 'lane')
        self.write(self.lane / 'mysql.sock', b'mock socket inode')
        self.write(self.lane / 'mysql.pid', SERVER.encode())
        self.out = self.workspace / 'probe-results'
        self.write(self.control / target.LAUNCHER_PATH, PINNED_LAUNCHER)
        self.write(self.control / target.PROBE_PATH, PINNED_PROBE)
        self.sql_calls, self.events, self.signals = [], [], []
        self.bound = {19608: [(APP, '127.0.0.1:19608')], 3418: [(SERVER, '127.0.0.1:3418')]}
        self.processes = {SERVER: {'pid': SERVER, 'parentPid': '1', 'startedAt': NOW - 100000,
                                   'executable': '/mock/bin/mysqld'},
                          LAUNCHER: {'pid': LAUNCHER, 'parentPid': '1', 'startedAt': NOW - 5000,
                                     'executable': target.ACTUAL_PYTHON},
                          APP: {'pid': APP, 'parentPid': LAUNCHER, 'startedAt': NOW - 1500, 'executable': target.JAVA}}
        self.db_uuid = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee'
        self.db_datadir = str(self.lane / 'mysql-data') + '/'
        self.identity = dict(serverUuid=self.db_uuid, port=3418, socket=str(self.lane / 'mysql.sock'),
                             dataDirectory=self.db_datadir, database=target.DB, account=target.APP_ACCOUNT)
        self.host = dict(hostRecordId='00000000-1111-2222-3333-444444444444', ownerUid=str(os.getuid()),
                         cycleRoot=str(self.lane), serverPid=SERVER, serverStartedAt=NOW - 100000)
        self.component = dict(callback.fixtures())
        self.fix_launch()
        self.occupied = set()
        self.seed = {'admin_user': ['launch-only-no-password', None, 'seed-admin-updated'],
                     'platform_user': ['launch-only-no-password', None, None, 'seed-platform-updated']}
        self.fixture = None
        self.pending_fixture = None
        self.delay_insert = False
        self.fail_insert = False
        self.fail_cleanup = False
        self.fail_rotate = False
        self.db_swapped_on_write = False
        self.make_http = lambda *_args, **_kwargs: self.fail('unexpected HTTP')
        self.listener_failure = False
        self.active_process = False
        self.extra_ps = ''
        self.sql_extra = None
        original_secure = target.secure

        def secure_file(path, kind, **kwargs):
            if path == self.lane / 'mysql.sock' and kind is stat.S_ISSOCK:
                kind = stat.S_ISREG
            return original_secure(path, kind, **kwargs)

        for module, values in ((target, {'CONTROL': self.control, 'LANE': self.lane, 'PROBE_HASH': target.sha(PINNED_PROBE),
                                         'now_ms': lambda: NOW, 'secure': secure_file}),
                               (callback, {'CONTROL': self.control, 'LANE': self.lane, 'encrypt': lambda *_args: 'ciphertext'})):
            effects.enter_context(patch.multiple(module, **values))
        effects.enter_context(patch.object(target, 'launcher_pin', return_value=PIN))
        effects.enter_context(patch.object(target.subprocess, 'run', side_effect=self.command))
        effects.enter_context(patch.object(target.os, 'kill', side_effect=self.kill_process))
        effects.enter_context(patch('http.client.HTTPConnection', side_effect=lambda *args, **kwargs: self.make_http(*args, **kwargs)))

    def directory(self, path):
        if not path.parent.is_dir():
            self.directory(path.parent)
        path.mkdir(mode=0o700, exist_ok=True)
        return path

    def write(self, path, data):
        self.directory(path.parent)
        path.write_bytes(data)
        path.chmod(0o600)
        return path

    def file(self, relative, body):
        raw = target.canonical(body)
        self.write(self.control / relative, raw)
        return target.sha(raw)

    def fix_launch(self, *, expires=NOW + 200000, edited_component=None, omit_issue=False):
        args = ['--server.port=19608', '--server.address=127.0.0.1', '--spring.datasource.url=' + target.JDBC_URL,
                '--spring.datasource.username=opening_acceptance901']
        components = dict(self.component)
        if edited_component:
            components.update(edited_component)
        args.extend('--' + key + '=' + value for key, value in components.items())
        approved_at, issued_at = NOW - 4500, NOW - 2500
        prefix = 'prepared/' + LAUNCH + '/'
        plan = dict(version=1, cycleId=target.CYCLE, launchId=LAUNCH, writeRecordId=LAUNCH, historyRecordId=LAUNCH,
                    applicationArguments=args)
        self.file(prefix + 'plan.json', plan)
        jar = b'temporary jar identity fixture'
        jar_hash = target.sha(jar)
        jar_path = 'packages/' + jar_hash + '.jar'
        self.write(self.control / jar_path, jar)
        manifest_hash = self.file(prefix + 'runtime-manifest.json', dict(buildHash=jar_hash))
        config_hash = self.file(prefix + 'resolved-config.json', dict(checkMaterialEnabled=True))
        self.approval = dict(version=1, evidenceType='ACCEPTANCE_ROOT_APPROVAL_V1', cycleId=target.CYCLE,
                             decisionId='D-ENV-ACC-01', ownerUid=str(os.getuid()), target=self.identity, localHost=self.host,
                             launcherHash=PIN, runtimeManifest={'sha256': manifest_hash}, resolvedConfig={'sha256': config_hash},
                             approvedAt=approved_at, expiresAt=expires)
        self.approval_hash = self.file(target.APPROVAL_PATH, self.approval)
        permits = {which: self.file(prefix + which + '-permit.json', dict(
            cycleId=target.CYCLE, launchId=LAUNCH, purpose=purpose, issuedAt=issued_at, expiresAt=expires,
            target=self.identity, localHost=self.host, issuerArtifactHash=PIN, executable={'sha256': jar_hash},
            runtimeManifestHash=manifest_hash, configHash=config_hash))
            for which, purpose in (('write', 'LOCAL_LEGACY_WRITE'), ('history', 'LOCAL_HISTORY_READ'))}
        self.issue = dict(event='ISSUE', launchId=LAUNCH, variant='FULL', approvalSha256=self.approval_hash,
                          targetIdentityHash=target.sha(target.canonical(self.identity)), issuedAt=issued_at,
                          expiresAt=expires, coordinatorPid=LAUNCHER, writePermitSha256=permits['write'],
                          historyPermitSha256=permits['history'])
        if not omit_issue:
            self.write(self.control / 'launches/index.jsonl', target.canonical(self.issue) + b'\n')
        launch_dir = 'launches/' + LAUNCH + '/'
        base = dict(version=1, launchId=LAUNCH, launcherPid=LAUNCHER, launcherStartedAt=NOW-5000,
                    writePermitHash=permits['write'], historyPermitHash=permits['history'])
        issued_hash = self.file(launch_dir + 'issuance.json', dict(base, state='ISSUED', issuedAt=issued_at + 50))
        self.file(launch_dir + 'consumed.json', dict(base, state='CONSUMED', applicationPid=APP,
                  applicationStartedAt=NOW-1500, consumedAt=NOW-1000))
        incoming = dict(version=1, cycleId=target.CYCLE, launchId=LAUNCH, controlRoot=str(self.control), jarRelativePath=jar_path,
                        writeRecordId=LAUNCH, historyRecordId=LAUNCH, writePermitHash=permits['write'], historyPermitHash=permits['history'],
                        runtimeManifestHash=manifest_hash, issuanceHash=issued_hash)
        self.argv = {LAUNCHER: [target.PYTHON, '-I', '-B', str(self.control / target.LAUNCHER_PATH), '--launch-id', LAUNCH],
                     APP: [target.JAVA, '-XX:+DisableAttachMechanism', '-Duser.timezone=Asia/Shanghai',
                           '-Dopening.local.launch=' + LAUNCH, '-Dopening.local.input-sha256=' + target.sha(target.canonical(incoming)),
                           '-jar', str(self.control / jar_path), *args]}

    def command(self, args, *, input=None, text=False, **_):
        def done(code, output='', stderr=''):
            if not text:
                output = output if isinstance(output, bytes) else output.encode()
                stderr = stderr.encode()
            return subprocess.CompletedProcess(args, code, output, stderr)

        if args[0] == '/usr/sbin/lsof':
            port = int(args[2].split(':')[1])
            self.events.append(('listen', port))
            if self.listener_failure:
                return done(1, stderr='permission denied')
            if self.bound[port]:
                return done(0, ''.join(f'p{pid}\nf16\nn{address}\n' for pid, address in self.bound[port]))
            return done(1)
        if args[0] == target.JAVA:
            process = self.processes.get(args[-1])
            if process is None:
                return done(2)
            self.events.append(('identity', args[-1]))
            return done(0, target.canonical(process))
        if args[0] == '/bin/ps':
            if '-wwaxo' in args:
                return done(0, '1 /sbin/launchd\n' + self.extra_ps + ''.join(
                    pid + ' ' + ' '.join(argv) + '\n' for pid, argv in self.argv.items() if pid in self.processes))
            pid = args[args.index('-p') + 1]
            if pid in self.processes:
                return done(0, 'S\n' if args[-1] == 'stat=' else ' '.join(self.argv[pid]) + '\n')
            return done(1)
        if args[0] == target.MYSQL:
            self.assertIn('--socket=' + str(self.lane / 'mysql.sock'), args)
            self.assertIn('--protocol=SOCKET', args)
            query = input.decode()
            self.sql_calls.append(query)
            if query.startswith('SET @verify_target=IF('):
                guard, query = query.split('\n', 1)
                self.assertIn('PREPARE verify_target FROM @verify_target;', guard)
                self.assertIn(self.db_uuid.encode().hex(), guard)
                if self.db_swapped_on_write:
                    return done(1)
            else:
                self.assertTrue(query.startswith('SELECT '), 'SQL mutation has no same-session guard')
            result = self.sql(query)
            return done(0, result) if isinstance(result, (str, bytes)) else done(1)
        if args[0] == '/usr/sbin/htpasswd':
            return done(0, 'acceptance-probe:$2y$10$' + 'x'*53 + '\n')
        if args[0] == '/usr/bin/pgrep':
            return done(0, LAUNCHER + '\n') if self.active_process else done(1)
        self.fail('real subprocess prohibited: ' + args[0])

    def sql(self, query):
        if query.startswith('SELECT @@server_uuid'):
            self.events.append(('db', self.db_uuid))
            return '\t'.join((self.db_uuid, '3418', str(self.lane / 'mysql.sock'), self.db_datadir, target.DB,
                              'root@localhost', str(self.lane / 'mysql.pid'))) + '\n'
        if self.sql_extra is not None:
            result = self.sql_extra(query)
            if result is not NotImplemented:
                return result
        if query.startswith('SELECT JSON_ARRAY(password_hash'):
            table = re.search(r'FROM (\w+)', query)[1]
            return json.dumps(self.seed[table])
        if query.startswith('SELECT password_hash FROM '):
            return self.seed[query.split()[3]][0]
        if query.startswith('SELECT JSON_ARRAY(UNIX_TIMESTAMP'):
            return json.dumps([1795200000, 'Acceptance lane shop', 'seed-shop-updated', None, None, None, 0])
        if query.startswith('SELECT COUNT(*) FROM information_schema.tables'):
            return '97'
        if query.startswith('SELECT id FROM platform_permission'):
            return '15'
        if query.startswith('SELECT COUNT(*) FROM '):
            table = re.search(r'FROM (\w+)', query)[1]
            if "merchant_no='OWNED_ACCEPTANCE901'" in query:
                return '1'
            return str(int(table in self.occupied or (self.fixture is not None and table in ('merchant', 'merchant_miniapp'))))
        if query.startswith('UPDATE '):
            table = query.split()[1]
            self.events.append(('write', table))
            value = bytes.fromhex(re.search(r"UNHEX\('([0-9a-f]+)'\)", query)[1]).decode()
            if value.startswith('$2') and table == 'platform_user' and self.fail_rotate:
                return None
            if not value.startswith('$2') and self.fail_cleanup:
                return None
            if value.startswith('$2') or self.seed[table][0].startswith('$2'):
                self.seed[table][0] = value
            return '1' if 'SELECT ROW_COUNT()' in query else ''
        if query.startswith('START TRANSACTION; INSERT INTO merchant('):
            self.events.append(('write', 'callback insert'))
            if self.fail_insert:
                return None
            marker = re.search(r"Q22 callback local fixture [0-9a-f]+", query)[0]
            if self.delay_insert:
                self.pending_fixture = marker
                raise subprocess.TimeoutExpired(target.MYSQL, 30)
            self.fixture = marker
            return ''
        if query.startswith('START TRANSACTION; DELETE FROM merchant_miniapp'):
            self.events.append(('write', 'callback cleanup'))
            self.assertIn(self.fixture, query)
            self.assertIn('AND EXISTS (SELECT 1 FROM merchant WHERE', query)
            if self.fail_cleanup:
                return None
            self.fixture = None
            return ''
        if query.startswith('SELECT CONCAT(auth_status'):
            return '0|1|initial'
        self.fail('unhandled mock SQL: ' + query.splitlines()[0][:90])

    def kill_process(self, pid, signum):
        self.signals.append((pid, signum))
        self.events.append(('signal', pid))
        self.assertEqual(pid, int(APP))
        self.assertEqual(signum, signal.SIGTERM)
        self.bound[19608].clear()
        self.processes.pop(APP)
        self.processes.pop(LAUNCHER)

    def snapshot(self):
        return {str(path.relative_to(self.control)): path.read_bytes() for path in self.control.rglob('*') if path.is_file()}

    def run_mode(self, action):
        with redirect_stdout(io.StringIO()) as stdout, redirect_stderr(io.StringIO()) as stderr:
            status = target.main([action, PIN])
        return status, stdout.getvalue(), stderr.getvalue()

    def assert_rejected(self, reason, *actions):
        before = self.snapshot()
        for action in actions or ('verify', 'stop'):
            with self.subTest(action=action):
                status, stdout, stderr = self.run_mode(action)
                self.assertNotEqual(status, 0)
                self.assertIn(reason, stderr)
                self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        self.assertEqual(self.snapshot(), before)
        self.assertEqual(self.signals, [])
        self.assertFalse(any(x[0] == 'write' for x in self.events), self.events)

    def callback_result(self):
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()) as stderr:
            code = callback.main(['--evidence-dir', str(self.out)])
        self.callback_stderr = stderr.getvalue()
        evidence = json.loads((self.out / 'callback-results.json').read_text())
        return code, evidence

    def test_expired_approval(self):
        self.fix_launch(expires=NOW - 1)
        self.assert_rejected('APPROVAL_WINDOW')

    def test_tampered_installed_launcher(self):
        self.write(self.control / target.LAUNCHER_PATH, b'replacement')
        self.assert_rejected('LAUNCHER_HASH')

    def test_tampered_registered_permit(self):
        self.file(f'prepared/{LAUNCH}/write-permit.json', {'version': 123})
        self.assert_rejected('REGISTERED_PERMIT_HASH')

    def test_wrong_database_uuid(self):
        self.db_uuid = 'aaaaaaaa-bbbb-cccc-dddd-ffffffffffff'
        self.assert_rejected('DB_TARGET_IDENTITY')

    def test_wrong_database_listener(self):
        self.bound[3418] = [('19001', '127.0.0.1:3418')]
        self.assert_rejected('DB_LISTENER_BINDING')

    def test_foreign_listener(self):
        self.bound[19608] = [('19002', '127.0.0.1:19608')]
        self.assert_rejected('CONSUMED_PROCESS_BINDING')

    def test_wrong_listener_address(self):
        self.bound[19608] = [(APP, '*:19608')]
        self.assert_rejected('LIVE_LISTENER_ADDRESS')

    def test_partial_lsof_is_not_empty(self):
        self.listener_failure = True
        self.assert_rejected('LISTENER_INVENTORY')

    def test_wrong_parent(self):
        self.processes[APP]['parentPid'] = '19003'
        self.assert_rejected('LIVE_APPLICATION_BINDING')

    def test_reused_pid(self):
        self.processes[APP]['startedAt'] += 1
        self.assert_rejected('LIVE_APPLICATION_BINDING')

    def test_changed_command(self):
        self.argv[APP].append('--server.port=12345')
        self.assert_rejected('LIVE_APPLICATION_COMMAND')

    def test_old_consumed_all_processes_gone(self):
        self.bound[19608].clear()
        self.processes.pop(APP)
        self.processes.pop(LAUNCHER)
        self.assert_rejected('LIVE_LISTENER_BINDING', 'verify')
        status, stdout, stderr = self.run_mode('stop')
        self.assertEqual(status, 0, stderr)
        self.assertIn('no process signalled', stdout)
        self.assertEqual(self.signals, [])

    def test_missing_listener_with_live_registered_process_is_ambiguous(self):
        self.bound[19608].clear()
        self.assert_rejected('WITHOUT_LISTENER', 'stop')

    def test_missing_listener_with_held_lock_is_ambiguous(self):
        self.bound[19608].clear()
        self.processes.pop(APP)
        self.processes.pop(LAUNCHER)
        lock = self.write(self.control / 'locks' / (target.DB + '.lock'), b'')
        with lock.open('rb') as owner:
            fcntl.flock(owner, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.assert_rejected('BlockingIOError', 'stop')

    def test_foreign_lock_contents_are_preserved(self):
        self.bound[19608].clear()
        self.processes.pop(APP)
        self.processes.pop(LAUNCHER)
        lock = self.write(self.control / 'locks' / (target.DB + '.lock'), b'preexisting lock evidence')
        self.assert_rejected('UNEXPECTED_ACCEPTANCE_LOCK_CONTENT', 'stop')
        self.assertEqual(lock.read_bytes(), b'preexisting lock evidence')

    def test_valid_stop_signals_registered_child_after_identity_check(self):
        before = self.snapshot()
        status, stdout, stderr = self.run_mode('stop')
        self.assertEqual(status, 0, stderr)
        self.assertIn(LAUNCH, stdout)
        self.assertEqual(self.signals, [(int(APP), signal.SIGTERM)])
        self.assertEqual(before, self.snapshot())
        signal_i = self.events.index(('signal', int(APP)))
        for event in (('db', self.db_uuid), ('identity', APP), ('identity', LAUNCHER), ('identity', SERVER)):
            self.assertIn(event, self.events[:signal_i])

    def test_verify_does_not_clear_preexisting_fixed_fixtures(self):
        self.occupied.add('merchant_entitlement_guard')
        self.assert_rejected('OCCUPIED_FIXTURE merchant_entitlement_guard', 'verify')

    def test_verify_failure_after_first_rotation_restores_credentials(self):
        before = {table: values[:] for table, values in self.seed.items()}
        self.fail_rotate = True
        status, stdout, stderr = self.run_mode('verify')
        detail, stderr = self.pending_evidence('SQL', status, stdout, stderr)
        self.assertIn('DB_COMMAND_FAILED', stderr)
        self.assertEqual(detail['objects'], {'platform_user': {'id': 899850903}})
        self.assertEqual(self.seed, before)
        write_i = self.events.index(('write', 'admin_user'))
        self.assertIn(('db', self.db_uuid), self.events[:write_i])
        self.assertIn(('identity', APP), self.events[:write_i])
        self.assertFalse(any('DELETE FROM ' in query for query in self.sql_calls))

    def test_verify_success_keeps_canaries_and_restores_fixtures(self):
        model = CanaryModel()
        self.make_http = model.connect
        self.sql_extra = model.sql
        before = {table: values[:] for table, values in self.seed.items()}
        shop_before = model.seed_shop[:]
        status, stdout, stderr = self.run_mode('verify')
        self.assertEqual(status, 0, (stdout, stderr))
        self.assertIn('ACCEPTANCE_TRUSTED ' + LAUNCH + ' ' + self.approval_hash, stdout)
        self.assertIn('cleanup ok', stdout)
        self.assertNotIn('UNTRUSTED CLEANUP', stderr)
        self.assertEqual(model.requests.count(('POST', '/platform/merchant/onboard')), 2)
        self.assertEqual(model.requests.count(('POST', '/admin/shop')), 2)
        self.assertEqual(model.rows, {})
        self.assertEqual(self.seed, before)
        self.assertEqual(model.seed_shop, shop_before)

    def verify_pending(self, model):
        self.make_http = model.connect
        self.sql_extra = model.sql
        return self.pending_evidence('HTTP', *self.run_mode('verify'))

    def pending_evidence(self, protocol, status, stdout, stderr):
        self.assertNotEqual(status, 0)
        self.assertNotIn('cleanup ok', stdout)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        prefix = 'UNTRUSTED CLEANUP ' + protocol + '_OUTCOME_UNKNOWN '
        evidence = next(line for line in stderr.splitlines() if line.startswith(prefix))
        detail = json.loads(evidence.split(' ', 3)[3])
        self.assertRegex(detail['marker'], r'^acceptance-canary-[0-9a-f]{16}$')
        self.assertEqual(detail['launchId'], LAUNCH)
        return detail, stderr

    def lose_sql_reply(self, prefix, *, model=None, after_send=None):
        inflight = []
        if model is not None:
            self.make_http = model.connect

        def send(query):
            if not query.startswith(prefix):
                return model.sql(query) if model is not None else NotImplemented
            inflight.append(query)
            if after_send is not None:
                after_send()
            raise subprocess.TimeoutExpired(target.MYSQL, 30, stderr=b'substitute driver details')

        self.sql_extra = send
        return inflight

    def query_after_send(self, sent):
        attempt = next(index for index, query in enumerate(self.sql_calls) if query.endswith('\n' + sent))
        return self.sql_calls[attempt + 1:]

    def test_verify_role_commit_can_follow_an_empty_cleanup_snapshot(self):
        model = CanaryModel()
        inflight = self.lose_sql_reply('START TRANSACTION;\nINSERT INTO platform_role ', model=model)
        before = {table: values[:] for table, values in self.seed.items()}
        detail, stderr = self.pending_evidence('SQL', *self.run_mode('verify'))
        self.assertEqual(detail['stage'], 'role-insert-and-commit')
        self.assertEqual(detail['defer'], ['platform role'])
        self.assertEqual(detail['objects'], {
            'platform_role': {'id': 999901002, 'role_code': 'verify_' + detail['marker'].removeprefix('acceptance-canary-')},
            'platform_role_permission': {'id': 999901003},
            'platform_user_role': {'id': 999901004},
        })
        self.assertIn('UNTRUSTED TimeoutExpired', stderr)
        self.assertIn('original MySQL statement or transaction has ended', stderr)
        self.assertNotIn('substitute driver details', stderr)
        self.assertNotIn('INSERT INTO', stderr)
        self.assertEqual(self.seed, before)
        self.assertEqual(model.rows, {})
        sent, = inflight
        self.assertFalse(any('platform_role' in query or 'platform_user_role' in query
                             for query in self.query_after_send(sent)))
        model.sql(sent)
        self.assertEqual(set(model.rows), {'platform_role', 'platform_role_permission', 'platform_user_role'})

    def test_verify_unacknowledged_second_rotation_restores_only_first_account(self):
        inflight = self.lose_sql_reply('UPDATE platform_user SET password_hash=')
        before = {table: values[:] for table, values in self.seed.items()}
        detail, stderr = self.pending_evidence('SQL', *self.run_mode('verify'))
        self.assertEqual(detail['stage'], 'credential-update')
        self.assertEqual(detail['defer'], ['credentials platform_user'])
        self.assertEqual(detail['objects'], {'platform_user': {'id': 899850903}})
        self.assertEqual(self.seed, before)
        self.assertEqual(self.events.count(('write', 'admin_user')), 2)
        sent, = inflight
        self.assertNotIn('platform_user', '\n'.join(self.query_after_send(sent)))
        hash_literal = re.search(r"UNHEX\('([0-9a-f]+)'\)", sent)[1]
        self.assertNotIn(hash_literal, stderr)
        self.assertNotIn(bytes.fromhex(hash_literal).decode(), stderr)
        self.sql_extra = None
        self.assertEqual(self.sql(sent), '1')
        self.assertNotEqual(self.seed['platform_user'][0], before['platform_user'][0])
        self.assertEqual(self.seed['admin_user'], before['admin_user'])

    def test_verify_interrupted_entitlement_commit_defers_entire_group(self):
        model = CanaryModel()
        inflight = self.lose_sql_reply('START TRANSACTION;\nINSERT INTO saas_package_version ', model=model,
                                       after_send=lambda: signal.raise_signal(signal.SIGINT))
        before = {table: values[:] for table, values in self.seed.items()}
        shop_before = model.seed_shop[:]
        detail, stderr = self.pending_evidence('SQL', *self.run_mode('verify'))
        self.assertIn('UNTRUSTED INTERRUPTED SIGINT', stderr)
        self.assertEqual(detail['stage'], 'entitlement-insert-and-commit')
        self.assertEqual(detail['defer'], ['shop entitlement'])
        reference = 'verify:' + detail['marker'].removeprefix('acceptance-canary-')
        self.assertEqual(detail['objects'], {
            'saas_package_version': {'id': 990200000000000101, 'source_reference': reference},
            'merchant_subscription_revision': {'id': 990200000000000001, 'merchant_id': 899850900, 'source_reference': reference},
            'merchant_entitlement_guard': {'merchant_id': 899850900, 'current_subscription_id': 990200000000000001},
            'shop_opening_evidence': {'id': 999903001001, 'merchant_id': 899850900, 'shop_id': 899850901, 'verified_by': reference},
            'shop': {'id': 899850901, 'merchant_id': 899850900, 'opened_reference': 'shop_opening_evidence:999903001001'},
        })
        self.assertEqual(self.seed, before)
        self.assertEqual(model.seed_shop, shop_before)
        self.assertEqual(model.rows, {})
        sent, = inflight
        after_send = '\n'.join(self.query_after_send(sent))
        for identifying_value in (reference, '990200000000000101', '990200000000000001',
                                  '999903001001', 'UPDATE shop SET opened_at=NULL'):
            self.assertNotIn(identifying_value, after_send)
        self.assertIn('DELETE FROM merchant WHERE', after_send)
        self.assertIn('DELETE FROM platform_role WHERE', after_send)
        model.sql(sent)
        self.assertEqual(set(model.rows), {'saas_package_version', 'merchant_subscription_revision',
                                          'merchant_entitlement_guard', 'shop_opening_evidence'})
        self.assertEqual(model.seed_shop[-3:], ['LEGACY_OPENED', 'shop_opening_evidence:999903001001', 1])

    def test_verify_acknowledged_zero_row_count_needs_no_sql_deferral(self):
        self.sql_extra = lambda query: '0' if query.startswith('UPDATE platform_user SET password_hash=') else NotImplemented
        before = {table: values[:] for table, values in self.seed.items()}
        status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED CREDENTIAL_ROTATION platform_user', stderr)
        self.assertIn('cleanup ok', stdout)
        self.assertNotIn('UNTRUSTED CLEANUP', stderr)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        self.assertEqual(self.seed, before)

    def test_verify_acknowledged_commit_cleans_up_even_if_stdout_cannot_be_decoded(self):
        model = CanaryModel()
        self.make_http = model.connect
        before = {table: values[:] for table, values in self.seed.items()}
        shop_before = model.seed_shop[:]

        def sql_reply(query):
            result = model.sql(query)
            return b'\xff' if query.startswith('START TRANSACTION;\nINSERT INTO saas_package_version ') else result

        self.sql_extra = sql_reply
        status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED UnicodeDecodeError', stderr)
        self.assertIn('cleanup ok', stdout)
        self.assertNotIn('UNTRUSTED CLEANUP', stderr)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        self.assertEqual(model.rows, {})
        self.assertEqual(self.seed, before)
        self.assertEqual(model.seed_shop, shop_before)

    def test_verify_preflight_failure_after_first_rotation_never_sends_second_write(self):
        recheck = target.recheck_live
        before = {table: values[:] for table, values in self.seed.items()}

        def reject_after_first_rotation(*args, **kwargs):
            if ('write', 'admin_user') in self.events:
                raise target.Untrusted('LIVE_LISTENER_CHANGED')
            return recheck(*args, **kwargs)

        with patch.object(target, 'recheck_live', side_effect=reject_after_first_rotation):
            status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED LIVE_LISTENER_CHANGED', stderr)
        self.assertIn('cleanup ok', stdout)
        self.assertNotIn('UNTRUSTED CLEANUP', stderr)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        self.assertEqual(self.seed, before)
        self.assertEqual([event for event in self.events if event[0] == 'write'], [('write', 'admin_user')] * 2)

    def test_verify_cleanup_write_timeout_reports_failure_and_continues(self):
        model = CanaryModel()
        inflight = self.lose_sql_reply('DELETE FROM platform_user_role ', model=model)
        before = {table: values[:] for table, values in self.seed.items()}
        status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED CLEANUP platform role: TimeoutExpired', stderr)
        self.assertIn('UNTRUSTED CLEANUP_FAILED', stderr)
        self.assertNotIn('cleanup ok', stdout)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)
        self.assertEqual(len(inflight), 1)
        self.assertEqual(set(model.rows), {'platform_role', 'platform_role_permission', 'platform_user_role'})
        self.assertEqual(self.seed, before)

    def test_verify_onboard_timeout_leaves_late_merchant_pending(self):
        model = CanaryModel()
        model.delay = lambda _method, path, _payload: path == '/platform/merchant/onboard' and model.granted
        before = {table: values[:] for table, values in self.seed.items()}
        detail, stderr = self.verify_pending(model)
        self.assertEqual((detail['operation'], detail['stage'], detail['method'], detail['path']),
                         ('platform-onboard', 'response', 'POST', '/platform/merchant/onboard'))
        self.assertIn('UNTRUSTED TimeoutError', stderr)
        self.assertEqual(self.seed, before)
        self.assertEqual(model.rows, {})
        self.assertEqual(json.loads(model.pending[0][2])['name'], detail['marker'] + '-merchant')
        model.finish_pending()
        self.assertEqual(set(model.rows), {'merchant'})

    def test_verify_truncated_success_does_not_confirm_a_write(self):
        model = CanaryModel()
        model.response_bytes_missing = lambda _method, path: 8 if path == '/admin/table-area' else 0
        detail, stderr = self.verify_pending(model)
        self.assertEqual(detail['operation'], 'table-createArea')
        self.assertIn('INCOMPLETE_HTTP_RESPONSE /admin/table-area', stderr)
        self.assertEqual(set(model.rows), {'table_area'})

    def test_verify_business_system_error_does_not_confirm_a_write(self):
        model = CanaryModel()
        model.response_code = lambda path, code: 5000 if path == '/admin/table-area' else code
        detail, stderr = self.verify_pending(model)
        self.assertEqual(detail['operation'], 'table-createArea')
        self.assertIn('UNCONFIRMED_HTTP_RESULT /admin/table-area code=5000', stderr)
        self.assertEqual(set(model.rows), {'table_area'})

    def test_verify_interrupted_send_cannot_rule_out_delivery(self):
        model = CanaryModel()
        model.delay = lambda _method, path, _payload: path == '/admin/table-area'
        model.after_delayed_send = lambda: signal.raise_signal(signal.SIGINT)
        detail, stderr = self.verify_pending(model)
        self.assertEqual((detail['stage'], detail['path']), ('send', '/admin/table-area'))
        self.assertIn('UNTRUSTED INTERRUPTED SIGINT', stderr)
        self.assertEqual(model.rows, {})
        model.finish_pending()
        self.assertEqual(set(model.rows), {'table_area'})

    def test_verify_login_timeout_restores_password_and_defers_login_metadata(self):
        model = CanaryModel()
        model.delay = lambda _method, path, _payload: path == '/platform/login'
        model.on_login = lambda _path: self.seed['platform_user'].__setitem__(1, 'late login timestamp')
        before = {table: values[:] for table, values in self.seed.items()}
        detail, stderr = self.verify_pending(model)
        self.assertEqual(detail['seedUser'], 'platform_user')
        self.assertEqual(detail['path'], '/platform/login')
        login_body = json.loads(model.pending[0][2])
        self.assertNotIn(login_body['password'], stderr)
        restore = [query for query in self.sql_calls if 'UPDATE platform_user SET password_hash' in query][-1]
        self.assertNotIn('last_login_at=', restore)
        self.assertEqual(self.seed, before)
        model.finish_pending()
        self.assertEqual(self.seed['platform_user'][0], before['platform_user'][0])
        self.assertEqual(self.seed['platform_user'][1], 'late login timestamp')

    def test_verify_disconnected_shop_keeps_request_id_and_entitlement_for_review(self):
        model = CanaryModel()
        model.delay = lambda _method, path, payload: path == '/admin/shop' and payload['requestId'].endswith('-shop')
        model.response_error = RemoteDisconnected
        detail, stderr = self.verify_pending(model)
        self.assertEqual(detail['requestId'], detail['marker'] + '-shop')
        self.assertEqual(detail['requestId'], json.loads(model.pending[0][2])['requestId'])
        self.assertIn('UNTRUSTED RemoteDisconnected', stderr)
        self.assertEqual(set(model.rows), {'saas_package_version', 'merchant_subscription_revision',
                                          'merchant_entitlement_guard', 'shop_opening_evidence'})
        model.finish_pending()
        self.assertTrue({'shop', 'resource_request'}.issubset(model.rows))

    def test_verify_read_only_timeout_does_not_defer_fixture_cleanup(self):
        model = CanaryModel()
        model.delay = lambda method, path, _payload: method == 'GET' and path == '/admin/role/list'
        self.make_http = model.connect
        self.sql_extra = model.sql
        status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED TimeoutError', stderr)
        self.assertIn('cleanup ok', stdout)
        self.assertNotIn('UNTRUSTED CLEANUP', stderr)
        self.assertEqual(model.rows, {})

    def test_verify_preserves_primary_and_cleanup_failures(self):
        self.fail_rotate = True
        self.fail_cleanup = True
        status, stdout, stderr = self.run_mode('verify')
        self.assertNotEqual(status, 0)
        self.assertIn('UNTRUSTED DB_COMMAND_FAILED', stderr)
        self.assertIn('UNTRUSTED CLEANUP credentials admin_user:', stderr)
        self.assertNotIn('ACCEPTANCE_TRUSTED', stdout)

    def test_callback_rejects_wrong_plan_before_writes(self):
        self.fix_launch(edited_component={'dining.wx.component-gateway': 'wrong'})
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'CALLBACK_COMPONENT_ARGUMENTS')
        self.assertEqual(report['fixtureSetup']['state'], 'not-sent')
        self.assertGreater(report['failed'], 0)
        self.assertFalse(any(event[0] == 'write' for event in self.events))

    def test_callback_rejects_preexisting_fixture_before_writes(self):
        self.occupied.add('merchant_miniapp')
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'CALLBACK_MINIAPP_OCCUPIED')
        self.assertFalse(any(event[0] == 'write' for event in self.events))

    def test_callback_wrong_instance_leaves_failure_evidence(self):
        self.db_uuid = 'aaaaaaaa-bbbb-cccc-dddd-ffffffffffff'
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'DB_TARGET_IDENTITY')
        self.assertFalse(any(event[0] == 'write' for event in self.events))

    def test_callback_socket_swap_between_check_and_write_aborts_in_session(self):
        self.db_swapped_on_write = True
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'DB_COMMAND_FAILED')
        self.assertFalse(any(event[0] == 'write' for event in self.events))

    def test_callback_expired_approval_records_reason_without_writes(self):
        self.fix_launch(expires=NOW - 1)
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'APPROVAL_WINDOW')
        self.assertFalse(any(event[0] == 'write' for event in self.events))

    def test_callback_failed_insert_does_not_delete_other_rows(self):
        self.fail_insert = True
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertIn('DB_COMMAND_FAILED', report['error'])
        self.assertEqual([item for item in self.events if item[0] == 'write'], [('write', 'callback insert')])

    def test_callback_lost_commit_response_never_reports_empty_snapshot_as_clean(self):
        self.delay_insert = True
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['error'], 'TimeoutExpired')
        self.assertEqual(report['fixtureMarker'], self.pending_fixture)
        setup = report['fixtureSetup']
        self.assertEqual((setup['state'], setup['sqlStage']), ('commit-unknown', 'fixture-insert-and-commit'))
        self.assertEqual((setup['merchantId'], setup['miniappId']), (callback.MERCHANT_ID, callback.MINIAPP_ID))
        cleanup = report['checks'][-1]
        self.assertFalse(cleanup['pass'])
        self.assertEqual(cleanup['error'], 'CALLBACK_FIXTURE_COMMIT_UNKNOWN')
        self.assertEqual(cleanup['cleanup'], 'pending')
        self.assertIn('original MySQL transaction has ended', cleanup['recovery'])
        self.assertIn('UNTRUSTED CLEANUP CALLBACK_FIXTURE_COMMIT_UNKNOWN', self.callback_stderr)
        self.assertIn(report['fixtureMarker'], self.callback_stderr)
        self.assertIsNone(self.fixture)
        self.assertEqual(self.sql(f'SELECT COUNT(*) FROM merchant WHERE id={callback.MERCHANT_ID}'), '0')
        self.fixture = self.pending_fixture
        self.assertEqual(self.sql(f'SELECT COUNT(*) FROM merchant WHERE id={callback.MERCHANT_ID}'), '1')
        self.assertEqual([item for item in self.events if item[0] == 'write'], [('write', 'callback insert')])

    def test_callback_confirmed_commit_allows_verified_cleanup(self):
        def fixture_readback(_config, _request, sql, check):
            check('probe fixture visible', callback.row(sql) == '0|1|initial' and self.fixture is not None)

        with patch.object(callback, 'exercise', side_effect=fixture_readback):
            code, report = self.callback_result()
        self.assertEqual(code, 0)
        self.assertEqual(report['failed'], 0)
        self.assertEqual(report['fixtureSetup']['state'], 'commit-confirmed')
        self.assertTrue(report['checks'][-1]['pass'])
        self.assertIsNone(self.fixture)
        self.assertEqual([item for item in self.events if item[0] == 'write'],
                         [('write', 'callback insert'), ('write', 'callback cleanup')])

    def early_callback_failure(self, cleanup_fails):
        self.fail_cleanup = cleanup_fails
        class FailingConnection:
            def request(self, method, path, _body, _headers):
                if method != 'POST' or not path.startswith('/wx/component/notify?'):
                    raise AssertionError('unexpected callback route')
            def getresponse(self):
                raw = b'HTTP/1.1 503 Service Unavailable\r\nContent-Length: 23\r\n\r\nsubstitute-probe-failed'
                response = HTTPResponse(SimpleNamespace(makefile=lambda *_args: io.BytesIO(raw)))
                response.begin()
                return response
            def close(self):
                pass
        self.make_http = lambda *_args, **_kwargs: FailingConnection()
        code, report = self.callback_result()
        self.assertNotEqual(code, 0)
        self.assertEqual(report['launchId'], LAUNCH)
        self.assertTrue(any('N03 valid' in item['name'] and not item['pass'] for item in report['checks']))
        self.assertEqual(report['failed'], 2 if cleanup_fails else 1)
        if cleanup_fails:
            self.assertIsNotNone(self.fixture)
        else:
            self.assertIsNone(self.fixture)
        self.assertEqual([item for item in self.events if item[0] == 'write'],
                         [('write', 'callback insert'), ('write', 'callback cleanup')])

    def test_callback_assertion_failure_cleans_only_owned_rows(self):
        self.early_callback_failure(False)

    def test_callback_dual_failure_records_cleanup_separately(self):
        self.early_callback_failure(True)

    def installer_case(self, *, source=PINNED_LAUNCHER, active=False, wrong_shell_pin=False):
        repo = self.workspace / 'repo'
        source_path = self.write(repo / 'dining-saas/scripts/opening-local-launcher.py', source)
        self.write(repo / 'dining-saas/src/main/java/com/dining/saas/module/merchant/service/OpeningLocalLauncherIdentity.java',
                   f'String ISSUER_HASH="{PIN}";\n'.encode())
        actual_pin = '0'*64 if wrong_shell_pin else PIN
        self.write(repo / 'dining-saas/scripts/opening-acceptance-issue.sh', f'LAUNCHER_HASH_EXPECTED={actual_pin}\n'.encode())
        launcher_path = self.write(self.control / target.LAUNCHER_PATH, b'previous valid bytes')
        self.bound[19608].clear()
        self.active_process = active
        return patch.multiple(installer, ROOT=self.control, REPO=repo, SOURCE=source_path, TARGET=launcher_path)

    def test_installer_rejects_wrong_source_hash_before_any_target_write(self):
        with self.installer_case(source=b'bad bytes'):
            before = self.snapshot()
            with self.assertRaisesRegex(target.Untrusted, 'trust anchor'):
                installer.main()
            self.assertEqual(before, self.snapshot())
            self.assertFalse((self.control / 'archive').exists())

    def test_installer_rejects_mismatched_pins_before_any_target_write(self):
        with self.installer_case(wrong_shell_pin=True):
            before = self.snapshot()
            with self.assertRaisesRegex(target.Untrusted, 'LAUNCHER_PINS_MISMATCH'):
                installer.main()
            self.assertEqual(before, self.snapshot())
            self.assertFalse((self.control / 'archive').exists())

    def test_installer_rejects_active_process_and_listener(self):
        with self.installer_case(active=True):
            before = self.snapshot()
            with self.assertRaisesRegex(target.Untrusted, 'active launcher'):
                installer.main()
            self.active_process = False
            self.bound[19608] = [('19003', '*:19608')]
            with self.assertRaisesRegex(target.Untrusted, '19608 is occupied'):
                installer.main()
            self.assertEqual(before, self.snapshot())
            self.assertFalse((self.control / 'archive').exists())

    def test_installer_archives_previous_bytes_before_replacing(self):
        with self.installer_case(), redirect_stdout(io.StringIO()) as stdout:
            installer.main()
            result = json.loads(stdout.getvalue())
            self.assertEqual(result['status'], 'INSTALLED')
            self.assertEqual((Path(result['archive']) / 'opening-local-launcher.py').read_bytes(), b'previous valid bytes')
            self.assertEqual((self.control / target.LAUNCHER_PATH).read_bytes(), PINNED_LAUNCHER)


if __name__ == '__main__':
    print('Substitute suite: optimize=' + str(sys.flags.optimize), flush=True)
    unittest.main(verbosity=2)
