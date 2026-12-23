"""SYNTHETIC_TEST_ONLY: temporary custody and real inherited flock; no MySQL or issuer is executed."""
from pathlib import Path
import importlib.util
import fcntl
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SOURCE = Path(__file__).resolve().parents[3] / 'scripts/opening-profile-coordinator.py'
spec = importlib.util.spec_from_file_location('coordinator_under_test', SOURCE)
c = importlib.util.module_from_spec(spec)
spec.loader.exec_module(c)


class CoordinatorBoundaries(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.root.chmod(0o700)
        for name, value in [('CONTROL', self.root), ('MROOT', self.root / 'custody'), ('FROZEN', {})]:
            p = patch.object(c, name, value)
            p.start()
            self.addCleanup(p.stop)
        c.MROOT.mkdir(mode=0o700)
        self.addCleanup(self.close)

    def close(self):
        try:
            os.close(c.LOCK_FD)
        except OSError:
            pass

    def blocked(self):
        fd = os.open(self.root / 'locks' / (c.DATABASE + '.lock'), os.O_RDWR)
        try:
            with self.assertRaises(BlockingIOError):
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        finally:
            os.close(fd)

    def test_acquired_description_remains_exclusive(self):
        c.acquire()
        self.assertTrue(os.get_inheritable(c.LOCK_FD))
        self.blocked()
        c.held()
        self.blocked()

    def test_existing_attempt_is_never_reopened(self):
        c.acquire()
        self.close()
        with self.assertRaises(FileExistsError):
            c.acquire()

    def test_replaced_lock_path_rejects_before_sql(self):
        c.acquire()
        path = self.root / 'locks' / (c.DATABASE + '.lock')
        path.unlink()
        path.write_bytes(b'')
        path.chmod(0o600)
        with patch.object(c.subprocess, 'run') as sql:
            with self.assertRaises(AssertionError):
                c.msql('SELECT 1', 'bad', 'bad.json')
            sql.assert_not_called()

    def test_changed_frozen_program_revokes_custody(self):
        c.acquire()
        program = self.root / 'program.py'
        program.write_bytes(b'one')
        program.chmod(0o600)
        c.FROZEN[program] = c.digest(b'one')
        c.held()
        program.write_bytes(b'two')
        with self.assertRaises(AssertionError):
            c.held()

    def test_failed_issuer_never_execs_launcher(self):
        c.acquire()
        result = subprocess.CompletedProcess([], 2, b'', b'REJECTED')
        with patch.object(c.subprocess, 'run', return_value=result), patch.object(c.os, 'execve') as execute:
            with self.assertRaises(AssertionError):
                c.issue_and_exec(self.root / 'package.jar', 'private')
            execute.assert_not_called()
        self.blocked()

    def test_exec_boundary_still_owns_exact_lock(self):
        c.acquire()
        launch = '12345678-1234-1234-1234-123456789abc'
        result = subprocess.CompletedProcess([], 0, json.dumps({'status': 'PROFILE_PREPARED', 'launchId': launch}).encode(), b'')

        class StopAtExec(Exception):
            pass

        def execute(program, args, env):
            self.blocked()
            self.assertTrue(os.get_inheritable(c.LOCK_FD))
            self.assertEqual(args[-2:], ['--launch-id', launch])
            self.assertEqual(env['SPRING_DATASOURCE_PASSWORD'], 'private')
            raise StopAtExec()

        with patch.object(c.subprocess, 'run', return_value=result), patch.object(c.os, 'execve', side_effect=execute):
            with self.assertRaises(StopAtExec):
                c.issue_and_exec(self.root / 'package.jar', 'private')

    def test_account_password_is_stdin_only_and_hash_matches_actual_input(self):
        c.acquire()
        calls = []

        def run(args, **kw):
            calls.append((args, kw['input']))
            return subprocess.CompletedProcess(args, 0, b'', b'')

        with patch.object(c, 'account_inventory', return_value={'synthetic': True}), patch.object(c.subprocess, 'run', side_effect=run):
            ref, password = c.prepare_account()
        self.assertEqual(len(calls), 1)
        args, raw = calls[0]
        self.assertNotIn(password, ' '.join(args))
        self.assertEqual(raw, c.ACCOUNT_TEMPLATE.replace('<private-generated-password>', "'" + password + "'").encode())
        summary = json.loads((self.root / ref['relativePath']).read_bytes())
        self.assertEqual(summary['actualInputHash'], c.digest(raw))
        execution = json.loads((self.root / summary['execution']['relativePath']).read_bytes())
        self.assertEqual(execution['credentialHash'], c.digest(password.encode()))
        for file in c.MROOT.rglob('*.json'):
            self.assertNotIn(password, file.read_text())

    def test_process_collection_preserves_full_os_inventory_without_arguments(self):
        own = {'pid': '456', 'parentPid': '1', 'startedAt': 10, 'executable': '/fixed/Python'}
        server = {'pid': '123', 'parentPid': '1', 'startedAt': 1, 'executable': '/fixed/mysqld'}
        other = {'pid': '789', 'parentPid': '1', 'startedAt': 1, 'executable': '/resolved/java'}
        captured = b'456 1 /fixed/Python\n123 1 /fixed/mysqld\n789 1 java\n'
        with patch.object(c, 'msql', return_value=({'synthetic': True}, '')), patch.object(c, 'process_identity', side_effect=[own, server, other]), patch.object(c.subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, captured, b'')) as ps:
            ref = c.process_inventory(own, server)
        ps.assert_called_once_with(['/bin/ps', '-wwaxo', 'pid=,ppid=,comm='], capture_output=True, timeout=10)
        body = json.loads((self.root / ref['relativePath']).read_bytes())
        os_body = json.loads((self.root / body['operatingSystem']['relativePath']).read_bytes())
        self.assertEqual(os_body['stdout'], captured.decode())
        self.assertIn('789 1 java', os_body['stdout'])
        self.assertEqual(body['otherProcesses'], [other])

    def test_process_collection_rejects_parent_change_and_pid_reuse(self):
        own = {'pid': '456', 'parentPid': '1', 'startedAt': 10, 'executable': '/fixed/Python'}
        server = {'pid': '123', 'parentPid': '1', 'startedAt': 1, 'executable': '/fixed/mysqld'}
        captured = b'456 1 /fixed/Python\n123 1 /fixed/mysqld\n789 1 java\n'
        for fault, parent, started in [('parent', '2', 10), ('reused-pid', '1', 1001)]:
            with self.subTest(fault=fault):
                target = self.root / fault
                target.mkdir(mode=0o700)
                other = {'pid': '789', 'parentPid': parent, 'startedAt': started, 'executable': '/resolved/java'}
                with patch.object(c, 'MROOT', target), patch.object(c, 'now', return_value=1000), patch.object(c, 'msql', return_value=({'synthetic': True}, '')), patch.object(c, 'process_identity', side_effect=[own, server, other]), patch.object(c.subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, captured, b'')):
                    with self.assertRaises(AssertionError):
                        c.process_inventory(own, server)
                self.assertFalse((target / 'processes.json').exists())

    def test_missing_process_identity_cannot_be_silently_omitted(self):
        own = {'pid': '456', 'parentPid': '1', 'startedAt': 10, 'executable': '/fixed/Python'}
        server = {'pid': '123', 'parentPid': '1', 'startedAt': 1, 'executable': '/fixed/mysqld'}
        captured = b'456 1 /fixed/Python\n123 1 /fixed/mysqld\n789 1 java\n'
        with patch.object(c, 'msql', return_value=({'synthetic': True}, '')), patch.object(c, 'process_identity', side_effect=[own, server, RuntimeError('process exited')]), patch.object(c.subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, captured, b'')):
            with self.assertRaises(RuntimeError):
                c.process_inventory(own, server)
        self.assertFalse((c.MROOT / 'processes.json').exists())

    def test_real_exec_preserves_pid_and_exclusion(self):
        child_root = self.root / 'child'
        child_root.mkdir(mode=0o700)
        child = self.root / 'child.py'
        child.write_text("""import os,sys,fcntl
from pathlib import Path
assert str(os.getpid())==sys.argv[2]
fd=os.open(Path(sys.argv[1])/'locks/dining_saas_opening_owned005.lock',os.O_RDWR)
try:
 fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
 raise AssertionError('lock lost across exec')
except BlockingIOError:pass
assert os.fstat(198).st_ino==os.stat(Path(sys.argv[1])/'locks/dining_saas_opening_owned005.lock').st_ino
print('EXEC_CONTINUITY_OBSERVED',flush=True)
""")
        code = """import importlib.util,os,sys
from pathlib import Path
s=importlib.util.spec_from_file_location('c',sys.argv[1]);c=importlib.util.module_from_spec(s);s.loader.exec_module(c)
c.CONTROL=Path(sys.argv[2]);c.FROZEN={};c.acquire();c.held()
os.execv(sys.executable,[sys.executable,'-I','-B',sys.argv[3],sys.argv[2],str(os.getpid())])
"""
        done = subprocess.run([sys.executable, '-I', '-B', '-c', code, str(SOURCE), str(child_root), str(child)], capture_output=True, timeout=10)
        self.assertEqual(done.returncode, 0, done.stderr.decode())
        self.assertEqual(done.stdout.strip(), b'EXEC_CONTINUITY_OBSERVED')


if __name__ == '__main__':
    unittest.main()
