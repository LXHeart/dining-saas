"""SYNTHETIC_TEST_ONLY: adversarial filesystem/pipe checks, no runtime authority."""
from pathlib import Path
import importlib.util
import fcntl
import io
import os
import queue
import selectors
import subprocess
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
from contextlib import ExitStack
import unittest
from unittest.mock import patch

SOURCE = Path(__file__).resolve().parents[3] / 'scripts/opening-local-launcher.py'
spec = importlib.util.spec_from_file_location('launcher_under_test', SOURCE)
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)


class TransportBoundaries(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name).resolve()
        self.root.chmod(0o700)
        self.root_patch = patch.object(launcher, 'ROOT', self.root)
        self.root_patch.start()

    def tearDown(self):
        self.root_patch.stop()
        self.temporary.cleanup()

    def inherit_lock(self, path, locked=True):
        with self.assertRaises(OSError):
            os.fstat(launcher.LOCK_FD)
        fd = os.open(path, os.O_RDWR | os.O_NOFOLLOW)
        try:
            if locked:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            os.dup2(fd, launcher.LOCK_FD, inheritable=True)
        finally:
            if fd != launcher.LOCK_FD:
                os.close(fd)
        def close():
            try:
                os.close(launcher.LOCK_FD)
            except OSError:
                pass
        self.addCleanup(close)

    def lock_path(self, name='target.lock'):
        locks = self.root / 'locks'
        locks.mkdir(mode=0o700, exist_ok=True)
        path = locks / name
        path.write_bytes(b'')
        path.chmod(0o600)
        return path

    def test_missing_inherited_descriptor_cannot_reopen_lock(self):
        path = self.lock_path()
        with self.assertRaises(OSError):
            launcher.inherited_target_lock(path)

    def test_unlocked_inherited_descriptor_does_not_prove_custody(self):
        path = self.lock_path()
        self.inherit_lock(path, locked=False)
        with self.assertRaises(launcher.Rejected):
            launcher.inherited_target_lock(path)

    def test_inherited_descriptor_cannot_adopt_another_holders_lock(self):
        path = self.lock_path()
        holder = os.open(path, os.O_RDWR)
        try:
            fcntl.flock(holder, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.inherit_lock(path, locked=False)
            with self.assertRaises(BlockingIOError):
                launcher.inherited_target_lock(path)
        finally:
            os.close(holder)

    def test_inherited_lock_from_another_inode_is_rejected(self):
        path = self.lock_path()
        self.inherit_lock(self.lock_path('other.lock'))
        with self.assertRaises(launcher.Rejected):
            launcher.inherited_target_lock(path)

    def test_inherited_lock_remains_exclusive_across_real_exec(self):
        path = self.lock_path()
        self.inherit_lock(path)
        program = '''import importlib.util,sys,os
from pathlib import Path
s=importlib.util.spec_from_file_location('transport',sys.argv[1]);m=importlib.util.module_from_spec(s);s.loader.exec_module(m)
m.ROOT=Path(sys.argv[2]);held=m.inherited_target_lock(Path(sys.argv[3]))
assert not os.get_inheritable(m.LOCK_FD)
print('READY',flush=True)
sys.stdin.buffer.read(1);held.verify();os.close(m.LOCK_FD)
'''
        child = subprocess.Popen([sys.executable, '-I', '-B', '-c', program, str(SOURCE), str(self.root), str(path)],
                                 pass_fds=(launcher.LOCK_FD,), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            with selectors.DefaultSelector() as selector:
                selector.register(child.stdout, selectors.EVENT_READ)
                self.assertTrue(selector.select(5), 'exec must reach the inherited lock check')
                self.assertEqual(b'READY\n', child.stdout.readline())
            os.close(launcher.LOCK_FD)
            contender = os.open(path, os.O_RDWR)
            try:
                with self.assertRaises(BlockingIOError):
                    fcntl.flock(contender, fcntl.LOCK_EX | fcntl.LOCK_NB)
            finally:
                os.close(contender)
            out, error = child.communicate(b'x', timeout=5)
            self.assertEqual(0, child.returncode, error.decode())
            contender = os.open(path, os.O_RDWR)
            try:
                fcntl.flock(contender, fcntl.LOCK_EX | fcntl.LOCK_NB)
            finally:
                os.close(contender)
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=5)
            for stream in (child.stdin, child.stdout, child.stderr):
                stream.close()

    def test_canonical_rejects_duplicate_keys_coercion_and_trailing_data(self):
        for raw in (b'{"a":1,"a":2}', b'{"a": 1}', b'{"a":1}\n', b'{"a":NaN}', b'\xef\xbb\xbf{"a":1}', b'{"a":"\xff"}'):
            with self.subTest(raw=raw), self.assertRaises((launcher.Rejected, ValueError, UnicodeError)):
                launcher.decode(raw)
        self.assertEqual({'a': '门店'}, launcher.decode('{"a":"门店"}'.encode()))

    def test_reused_durable_record_cannot_be_overwritten(self):
        path = self.root / 'consumed.json'
        launcher.durable(path, b'first-generation')
        with self.assertRaises(FileExistsError):
            launcher.durable(path, b'second-generation')
        self.assertEqual(b'first-generation', path.read_bytes())
        self.assertEqual(0o600, path.stat().st_mode & 0o777)

    def test_symlink_and_escape_are_rejected(self):
        (self.root / 'actual').write_bytes(b'abc')
        (self.root / 'alias').symlink_to(self.root / 'actual')
        for relative in ('alias', '../actual', '/actual', 'a//b', './actual', 'a/../actual', 'a\\b'):
            with self.subTest(relative=relative), self.assertRaises((launcher.Rejected, FileNotFoundError)):
                launcher.snapshot(relative)

    def test_group_visible_directory_is_rejected(self):
        directory = self.root / 'records'
        directory.mkdir()
        directory.chmod(0o750)
        self.assertEqual(0o750, directory.stat().st_mode & 0o777)
        (directory / 'value.json').write_bytes(b'{}')
        with self.assertRaises(launcher.Rejected):
            launcher.snapshot('records/value.json')

    def test_same_length_same_mtime_replacement_still_revokes(self):
        path = self.root / 'record.json'
        path.write_bytes(b'first')
        _, frozen = launcher.snapshot('record.json')
        original = path.stat()
        path.write_bytes(b'other')
        os.utime(path, ns=(original.st_atime_ns, original.st_mtime_ns))
        self.assertFalse(launcher.unchanged(frozen))

    def test_inode_replacement_with_identical_bytes_revokes(self):
        path = self.root / 'record.json'
        path.write_bytes(b'first')
        _, frozen = launcher.snapshot('record.json')
        replacement = self.root / 'replacement'
        replacement.write_bytes(b'first')
        os.replace(replacement, path)
        self.assertFalse(launcher.unchanged(frozen))

    def test_wrong_digest_or_excess_bytes_are_not_read_as_evidence(self):
        (self.root / 'record.json').write_bytes(b'abc')
        with self.assertRaises(launcher.Rejected):
            launcher.snapshot('record.json', '0' * 64)
        with self.assertRaises(launcher.Rejected):
            launcher.snapshot('record.json', limit=2)

    def test_streaming_boundaries_fresh_open_full_digest_and_real_eof(self):
        path = self.root / 'stream.bin'
        real_read, real_open = os.read, os.open
        for size in (0, 65535, 65536, 65537):
            with self.subTest(size=size):
                raw = bytes(range(251)) * (size // 251) + bytes(range(size % 251))
                path.write_bytes(raw)
                raw_before, frozen = launcher.snapshot('stream.bin', limit=size)
                self.assertEqual(raw, raw_before)
                requests, received, opens, eofs = [], [], [], []
                def opened(p, flags):
                    opens.append(flags)
                    return real_open(p, flags)
                def read(fd, count):
                    requests.append(count)
                    block = real_read(fd, count)
                    received.append(len(block))
                    if not block:
                        eofs.append(True)
                    return block
                with patch.object(launcher.os, 'open', opened), patch.object(launcher.os, 'read', read):
                    self.assertTrue(launcher.unchanged(frozen))
                    self.assertTrue(launcher.unchanged(frozen))
                self.assertEqual(2, len(opens))
                self.assertTrue(all(flags & os.O_NOFOLLOW for flags in opens))
                self.assertTrue(all(0 < count <= 65536 for count in requests))
                self.assertEqual(size * 2, sum(received))
                self.assertEqual(2, len(eofs))
                self.assertEqual(1, requests[-1], 'exact limit still probes true EOF')

    def test_streaming_legal_short_reads_continue_to_eof(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b's' * 65537)
        frozen = launcher.snapshot('stream.bin', limit=65537)[1]
        real_read, lengths = os.read, []
        def read(fd, count):
            block = real_read(fd, min(count, 513))
            lengths.append(len(block))
            return block
        with patch.object(launcher.os, 'read', read):
            self.assertTrue(launcher.unchanged(frozen))
        self.assertEqual(65537, sum(lengths))
        self.assertGreater(len(lengths), 100)
        self.assertEqual(0, lengths[-1])

    def test_streaming_same_size_same_mtime_first_boundary_tail_changes_reject(self):
        path = self.root / 'stream.bin'
        original = b'a' * (2 * 65536 + 7)
        path.write_bytes(original)
        frozen = launcher.snapshot('stream.bin', limit=len(original))[1]
        metadata = path.stat()
        for offset in (0, 65535, 65536, len(original) - 1):
            with self.subTest(offset=offset):
                changed = bytearray(original)
                changed[offset] = ord('b')
                path.write_bytes(changed)
                os.utime(path, ns=(metadata.st_atime_ns, metadata.st_mtime_ns))
                self.assertFalse(launcher.unchanged(frozen))

    def test_streaming_truncated_grown_over_limit_and_read_error_reject(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin', limit=3)[1]
        for value in (b'ab', b'abcd'):
            path.write_bytes(value)
            self.assertFalse(launcher.unchanged(frozen))
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin', limit=3)[1]
        with patch.object(launcher.os, 'read', side_effect=OSError('SECRET_READ_ERROR')):
            self.assertFalse(launcher.unchanged(frozen))
        for invalid in (('../stream.bin', *frozen[1:]), (*frozen[:3], -1), ('missing', *frozen[1:])):
            self.assertFalse(launcher.unchanged(invalid))

    def test_streaming_growth_during_read_is_bounded_by_limit_plus_one(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'a' * 65536)
        frozen = launcher.snapshot('stream.bin', limit=65536)[1]
        real_read, counts = os.read, []
        def read(fd, count):
            block = real_read(fd, count)
            counts.append((count, len(block)))
            if len(counts) == 1:
                with path.open('ab') as output:
                    output.write(b'x' * 1000)
            return block
        with patch.object(launcher.os, 'read', read):
            self.assertFalse(launcher.unchanged(frozen))
        self.assertEqual([(65536, 65536), (1, 1)], counts)

    def test_streaming_symlink_permissions_and_same_bytes_inode_reject(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin')[1]
        path.chmod(0o622)
        self.assertFalse(launcher.unchanged(frozen))
        path.chmod(0o600)
        replacement = self.root / 'replacement'
        replacement.write_bytes(b'abc')
        os.replace(replacement, path)
        self.assertFalse(launcher.unchanged(frozen))
        frozen = launcher.snapshot('stream.bin')[1]
        path.rename(replacement)
        path.symlink_to(replacement)
        self.assertFalse(launcher.unchanged(frozen))

    def test_streaming_path_replaced_after_open_rejects(self):
        path, replacement = self.root / 'stream.bin', self.root / 'replacement'
        path.write_bytes(b'abc')
        replacement.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin')[1]
        real_open = os.open
        def opened(p, flags):
            fd = real_open(p, flags)
            os.replace(replacement, path)
            return fd
        with patch.object(launcher.os, 'open', opened):
            self.assertFalse(launcher.unchanged(frozen))

    def test_streaming_each_fd_identity_and_admission_mismatch_rejects(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin')[1]
        real_fstat = os.fstat
        for witness in (1, 2):
            for attribute in ('st_dev', 'st_ino', 'st_size', 'st_mtime_ns', 'st_mode', 'st_uid'):
                with self.subTest(witness=witness, attribute=attribute):
                    calls = []
                    def fstat(fd):
                        value = real_fstat(fd)
                        calls.append(True)
                        if len(calls) != witness:
                            return value
                        copied = {name: getattr(value, name) for name in dir(value) if name.startswith('st_')}
                        copied[attribute] += 1 if attribute != 'st_mode' else 0o020
                        return SimpleNamespace(**copied)
                    with patch.object(launcher.os, 'fstat', fstat):
                        self.assertFalse(launcher.unchanged(frozen))

    def test_streaming_four_link_count_witnesses_must_match_positive_value(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin')[1]
        real_secure, real_fstat = launcher.secure, os.fstat
        for witness in ('before', 'opened', 'after-fd', 'after-path'):
            with self.subTest(witness=witness):
                path_calls, fd_calls = [], []
                def altered(value):
                    copied = {name: getattr(value, name) for name in dir(value) if name.startswith('st_')}
                    copied['st_nlink'] += 1
                    return SimpleNamespace(**copied)
                def secure(p, directory=False):
                    value = real_secure(p, directory)
                    if p == path:
                        path_calls.append(True)
                        if (witness == 'before' and len(path_calls) == 2) or (witness == 'after-path' and len(path_calls) == 3):
                            return altered(value)
                    return value
                def fstat(fd):
                    value = real_fstat(fd)
                    fd_calls.append(True)
                    if (witness == 'opened' and len(fd_calls) == 1) or (witness == 'after-fd' and len(fd_calls) == 2):
                        return altered(value)
                    return value
                with patch.object(launcher, 'secure', secure), patch.object(launcher.os, 'fstat', fstat):
                    self.assertFalse(launcher.unchanged(frozen))
        # Existing legal hardlinks remain legal; this is not a new single-link policy.
        os.link(path, self.root / 'linked')
        self.assertTrue(launcher.unchanged(frozen))
        def nonpositive(p, directory=False):
            value = real_secure(p, directory)
            if p != path:
                return value
            copied = {name: getattr(value, name) for name in dir(value) if name.startswith('st_')}
            copied['st_nlink'] = 0
            return SimpleNamespace(**copied)
        with patch.object(launcher, 'secure', nonpositive):
            self.assertFalse(launcher.unchanged(frozen))

    def test_streaming_actual_link_change_while_reading_rejects(self):
        path = self.root / 'stream.bin'
        path.write_bytes(b'abc')
        frozen = launcher.snapshot('stream.bin')[1]
        real_read, calls = os.read, []
        def read(fd, count):
            block = real_read(fd, count)
            if not calls:
                os.link(path, self.root / 'linked')
            calls.append(True)
            return block
        with patch.object(launcher.os, 'read', read):
            self.assertFalse(launcher.unchanged(frozen))

    def test_secret_or_reinterpreted_arguments_are_rejected(self):
        base = ['--server.port=19548', '--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/owned', '--spring.datasource.username=qa']
        self.assertEqual(base, launcher.arguments(base))
        for bad in ('--spring.datasource.password=synthetic', '--server.port=19549', '--debug', '--spring.main.sources=Other'):
            with self.subTest(bad=bad), self.assertRaises(launcher.Rejected):
                launcher.arguments(base + [bad])
        for suffix in ('?password=synthetic', '?user=other', '?autoReconnect=true', '?reconnectAtTxEnd=true'):
            with self.subTest(suffix=suffix), self.assertRaises(launcher.Rejected):
                launcher.arguments([base[0], base[1] + suffix, base[2]])

    def test_child_environment_drops_all_ambient_overrides(self):
        with patch.dict(os.environ, {'JAVA_TOOL_OPTIONS': '-javaagent:bad', 'SPRING_APPLICATION_JSON': '{bad}',
                         'SPRING_PROFILES_ACTIVE': 'test', 'SPRING_DATASOURCE_PASSWORD': 'synthetic-password'}, clear=True):
            env = launcher.child_environment()
        self.assertEqual({'PATH', 'LANG', 'TZ', 'SPRING_DATASOURCE_PASSWORD'}, set(env))
        self.assertEqual('synthetic-password', env['SPRING_DATASOURCE_PASSWORD'])

    def hello(self):
        return dict(version=1, launchId='11111111-1111-1111-1111-111111111111', inputHash='a' * 64,
                    applicationPid='123', applicationStartedAt=1234)

    def wire(self, raw=None):
        raw = launcher.canonical(self.hello()) if raw is None else raw
        return b'OPENING-LOCAL/1 HELLO ' + str(len(raw)).encode() + b'\n' + raw + b'\n'

    def test_real_child_pipe_drains_logs_and_preserves_hello(self):
        wire = self.wire()
        child = subprocess.Popen([sys.executable, '-I', '-B', '-c',
                                 'import sys;sys.stdout.buffer.write(b"ordinary log\\n"+bytes.fromhex(sys.argv[1]));sys.stdout.flush()', wire.hex()], stdout=subprocess.PIPE)
        events, logs = queue.Queue(maxsize=4), io.BytesIO()
        reader = threading.Thread(target=launcher.notices, args=(child.stdout, events, logs))
        reader.start()
        self.assertEqual(('HELLO', self.hello()), events.get(timeout=5))
        self.assertEqual(('FAILED', None), events.get(timeout=5))  # EOF revokes even after a valid frame.
        self.assertEqual(0, child.wait(timeout=5))
        reader.join(timeout=5)
        child.stdout.close()
        self.assertFalse(reader.is_alive())
        self.assertEqual(b'ordinary log\n', logs.getvalue())

    def test_bad_frames_never_deliver_hello(self):
        for wire in (self.wire()[:-1], b'OPENING-LOCAL/1 HELLO 524289\n', b'OPENING-LOCAL/1 ACK 2\n{}\n',
                     b'OPENING-LOCAL/2 HELLO 2\n{}\n', b'x' * 65537, self.wire(b'{"version":true}')):
            with self.subTest(wire=wire[:80]):
                events = queue.Queue(maxsize=4)
                launcher.notices(io.BytesIO(wire), events, io.BytesIO())
                self.assertEqual(('FAILED', None), events.get_nowait())
                self.assertTrue(events.empty())

    def test_duplicate_hello_remains_visible_to_single_consumer(self):
        events = queue.Queue(maxsize=4)
        launcher.notices(io.BytesIO(self.wire() + self.wire()), events, io.BytesIO())
        self.assertEqual('HELLO', events.get_nowait()[0])
        self.assertEqual('HELLO', events.get_nowait()[0])
        self.assertEqual('FAILED', events.get_nowait()[0])

    def test_frame_length_counts_utf8_bytes(self):
        out = io.BytesIO()
        launcher.frame(out, 'INPUT', {'value': '门店'})
        head, body = out.getvalue().split(b'\n', 1)
        self.assertEqual(len(body) - 1, int(head.split(b' ')[-1]))
        self.assertEqual({'value': '门店'}, launcher.decode(body[:-1]))

    def test_main_cannot_select_another_root_or_copy(self):
        result = subprocess.run([sys.executable, '-I', '-B', str(SOURCE), '--launch-id', self.hello()['launchId']], capture_output=True, timeout=10)
        self.assertEqual(2, result.returncode)
        data = launcher.decode(result.stderr.rstrip(b'\n'))
        self.assertEqual('REJECTED', data['status'])
        self.assertNotIn(b'password', result.stderr)

    def test_full_stdin_pipe_has_a_bounded_failure(self):
        read_fd, write_fd = os.pipe()
        os.set_blocking(write_fd, False)
        try:
            while True:
                os.write(write_fd, b'x' * 4096)
        except BlockingIOError:
            pass
        os.set_blocking(write_fd, True)
        stream = os.fdopen(write_fd, 'wb', buffering=0)
        finished = threading.Event()
        def write():
            try:
                launcher.frame(stream, 'HEARTBEAT', {'sequence': '2'})
            except (launcher.Rejected, OSError):
                pass
            finally:
                finished.set()
        worker = threading.Thread(target=write, daemon=True)
        worker.start()
        try:
            self.assertTrue(finished.wait(1.5), 'full pipe must fail before indefinitely retaining the target lock')
        finally:
            os.close(read_fd)
            worker.join(timeout=2)
            stream.close()

    def run_failed_handshake(self, failure):
        # Only this test replaces OS identity and child command. Production main cannot select these.
        launch = self.hello()['launchId']
        for directory in ('bin', 'locks', 'launches'):
            (self.root / directory).mkdir(mode=0o700)
        script = self.root / 'bin/opening-local-launcher.py'
        script.write_bytes(SOURCE.read_bytes())
        probe = self.root / 'bin/probe.java'
        probe.write_bytes(b'SYNTHETIC_TEST_ONLY')
        lock = self.root / 'locks/synthetic.lock'
        lock.write_bytes(b'')
        self.inherit_lock(lock)
        target = dict(serverUuid=launch, port=3418, socket='/synthetic.sock', dataDirectory='/synthetic', database='synthetic', account='synthetic@localhost')
        now = int(time.time() * 1000)
        permit = dict(target=target, localHost=dict(ownerUid=str(os.getuid()), serverPid='1', serverStartedAt=1000), issuedAt=now, expiresAt=now+60000)
        purposes = {'write': {'permit': permit, 'hash': 'a' * 64, 'files': []}}
        plan = dict(writeRecordId=launch, historyRecordId=None, applicationArguments=[])
        content = {'runtime-manifest.json': b'{}', 'resolved-config.json': b'{}', 'write-permit.json': b'{}'}
        event_count = 0
        observed_bad = threading.Event()
        OriginalQueue = queue.Queue
        class ObservedQueue(OriginalQueue):
            def put_nowait(self, item):
                nonlocal event_count
                super().put_nowait(item)
                event_count += 1
                if event_count >= 2:
                    observed_bad.set()
        original_popen = subprocess.Popen
        child_program = '''import sys,json,os,time,hashlib
line=sys.stdin.buffer.readline();n=int(line.split()[-1]);raw=sys.stdin.buffer.read(n);sys.stdin.buffer.read(1);i=json.loads(raw)
h=dict(version=1,launchId=i['launchId'],inputHash=hashlib.sha256(raw).hexdigest(),applicationPid=str(os.getpid()),applicationStartedAt=1234)
b=json.dumps(h,separators=(',',':')).encode();wire=b'OPENING-LOCAL/1 HELLO '+str(len(b)).encode()+b'\\n'+b+b'\\n'
sys.stdout.buffer.write(wire);sys.stdout.buffer.flush()
if sys.argv[1]=='duplicate':sys.stdout.buffer.write(wire);sys.stdout.buffer.flush()
if sys.argv[1]=='eof':sys.stdout.close();os.close(1)
sys.stdin.buffer.readline()
'''
        def child(_command, **kwargs):
            return original_popen([sys.executable, '-I', '-B', '-c', child_program, failure], **kwargs)
        def identity(pid):
            if pid == os.getpid():
                return dict(pid=str(pid), parentPid='1', startedAt=1000, executable=str(launcher.ACTUAL_PYTHON))
            if pid == 1:
                return dict(pid='1', parentPid=None, startedAt=1000, executable='/synthetic/mysqld')
            if failure in ('duplicate', 'eof'):
                self.assertTrue(observed_bad.wait(5), 'negative protocol event must already have reached the receiver')
            elif failure == 'lock-replacement':
                replacement = self.root / 'locks/replacement'
                replacement.write_bytes(b'')
                os.replace(replacement, lock)
            return dict(pid=str(pid), parentPid=str(os.getpid()), startedAt=1234, executable=str(launcher.JAVA))
        with ExitStack() as stack:
            for name, value in (('SCRIPT', script), ('PROBE', 'bin/probe.java'), ('PROBE_HASH', launcher.digest(probe.read_bytes()))):
                stack.enter_context(patch.object(launcher, name, value))
            stack.enter_context(patch.object(launcher, 'load_prepared', return_value=(plan, 'packages/synthetic.jar', content, [], purposes)))
            stack.enter_context(patch.object(launcher, 'identity', side_effect=identity))
            stack.enter_context(patch.object(launcher.subprocess, 'Popen', side_effect=child))
            stack.enter_context(patch.object(launcher.queue, 'Queue', ObservedQueue))
            with self.assertRaises(launcher.Rejected):
                launcher.run(launch)
        self.assertFalse((self.root / 'launches' / launch / 'consumed.json').exists(), 'known pre-activation failure must not consume or acknowledge a launch')

    def test_known_duplicate_hello_cannot_activate(self):
        self.run_failed_handshake('duplicate')

    def test_known_eof_after_hello_cannot_activate(self):
        self.run_failed_handshake('eof')

    def test_replaced_target_lock_cannot_activate(self):
        self.run_failed_handshake('lock-replacement')


if __name__ == '__main__':
    unittest.main()
