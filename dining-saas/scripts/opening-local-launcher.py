"""Fixed local launch transport. Prepared evidence is verified again by the application loader.

This module does not create ownership, history authorization, or permits. An absent
prepared release is an error. Only main() is a production entry point; tests may
import helpers but cannot select another root or child command through main().
"""
from pathlib import Path
import fcntl
import hashlib
import json
import io
import math
import os
import queue
import re
import selectors
import stat
import subprocess
import sys
import threading
import time
import uuid

ROOT = Path('/Users/LXH/.codex/y2-local-control')
SCRIPT = ROOT / 'bin/opening-local-launcher.py'
PYTHON = Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14')
ACTUAL_PYTHON = Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python')
JAVA = Path('/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java')
PROBE = 'bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
PROBE_HASH = '6ed8bf289ee5780792e61331633137bb30d5b4b5b8befb49c8bdef61e0681fef'
CYCLE = 'DEV-SAAS-20261108-01'
CYCLES = frozenset(('DEV-SAAS-20261108-01', 'ENV-ACC-20261119-01'))
MAX_JSON = 524288
LOCK_FD = 198  # One inherited open description; never selected by a launch plan or argument.
PREFIX = b'OPENING-LOCAL/1 '
UUID = re.compile(r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\Z')
SHA = re.compile(r'[0-9a-f]{64}\Z')
ACCEPTANCE_COMPONENT = {
    'dining.wx.component-gateway': 'stub',
    'dining.wx.component-app-id': 'wx-q22-local-component',
    'dining.wx.component-token': 'q22-local-test-token',
    'dining.wx.component-aes-key': 'AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8',
}
OPTIONS = frozenset(('server.port', 'server.address', 'dining.job.enabled', 'dining.pay.gateway', 'spring.datasource.url', 'spring.datasource.username',
    'spring.datasource.hikari.maximum-pool-size', 'spring.datasource.hikari.minimum-idle',
    'dining.snowflake.worker-id', 'dining.opening.coverage-schema-enabled',
    'dining.opening.profile-enabled', 'dining.opening.check-material-enabled',
    'dining.opening.writer-w1a-enabled', 'dining.opening.writer-w1b-enabled',
    'dining.opening.writer-w1c-enabled', 'dining.opening.writer-w2-enabled',
    'dining.opening.writer-w3-enabled', 'dining.opening.rehearsal-schema-enabled',
    'dining.opening.rehearsal-write-enabled')) | ACCEPTANCE_COMPONENT.keys()


class Rejected(Exception):
    pass


def require(value):
    if not value:
        raise Rejected('COV_ENVIRONMENT_UNTRUSTED')


def rejection_diagnostic(error):
    """Only trusted source locations and numeric lifecycle facts, never exception text."""
    sites = []
    trace = error.__traceback__
    while trace is not None:
        code = trace.tb_frame.f_code
        if code.co_filename == __file__ and re.fullmatch(r'[A-Za-z_][A-Za-z_0-9]{0,63}', code.co_name):
            sites.append(dict(function=code.co_name, line=trace.tb_lineno))
        trace = trace.tb_next
    kind = type(error).__name__
    allowed = frozenset(('Rejected', 'FileNotFoundError', 'FileExistsError', 'BlockingIOError',
                         'Empty', 'TimeoutExpired', 'ValueError', 'KeyError', 'TypeError',
                         'OSError', 'BrokenPipeError', 'PermissionError', 'TimeoutError'))
    result = dict(type=kind if kind in allowed else 'Other', sites=sites[-8:])
    lifecycle = getattr(error, 'local_lifecycle', None)
    if lifecycle is not None:
        result['lifecycle'] = lifecycle
    phase = getattr(error, 'local_phase', None)
    if phase is not None:
        result['phase'] = phase
    return result


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'), allow_nan=False).encode('utf-8')


def decode(raw, keys=None):
    require(len(raw) <= MAX_JSON)
    def pairs(items):
        out = {}
        for key, value in items:
            require(key not in out)
            out[key] = value
        return out
    value = json.loads(raw.decode('utf-8'), object_pairs_hook=pairs,
                       parse_constant=lambda _: (_ for _ in ()).throw(Rejected()))
    require(isinstance(value, dict) and canonical(value) == raw)
    if keys is not None:
        require(list(value) == list(keys))
    return value


def secure(path, directory=False):
    s = path.lstat()
    require(s.st_uid == os.getuid() and not stat.S_ISLNK(s.st_mode))
    require(stat.S_ISDIR(s.st_mode) if directory else stat.S_ISREG(s.st_mode))
    require(not s.st_mode & (0o077 if directory else 0o022))
    require(path.resolve() == path)
    return s


def resolved(relative):
    require(isinstance(relative, str) and relative and '\x00' not in relative and '\\' not in relative)
    parts = relative.split('/')
    require(all(p and p not in ('.', '..') for p in parts) and not relative.startswith('/'))
    secure(ROOT, True)
    p = ROOT
    for i, part in enumerate(parts):
        p /= part
        secure(p, i < len(parts) - 1)
    return p


def snapshot(relative, expected=None, limit=MAX_JSON):
    p = resolved(relative)
    before = secure(p)
    require(0 <= before.st_size <= limit)
    with os.fdopen(os.open(p, os.O_RDONLY | os.O_NOFOLLOW), 'rb') as f:
        raw = f.read(limit + 1)
    after = secure(p)
    sig = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_mode, s.st_uid)
    require(sig(before) == sig(after) and len(raw) == before.st_size)
    h = digest(raw)
    require(expected is None or h == expected)
    return raw, (relative, h, sig(after), limit)


def unchanged(frozen):
    try:
        relative, expected, original, limit = frozen
        p = resolved(relative)
        before = secure(p)
        sig = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_mode, s.st_uid)
        require(0 <= before.st_size <= limit and sig(before) == original and before.st_nlink > 0)
        fd = os.open(p, os.O_RDONLY | os.O_NOFOLLOW)
        try:
            opened = os.fstat(fd)
            require(stat.S_ISREG(opened.st_mode) and opened.st_uid == os.getuid() and not opened.st_mode & 0o022)
            require(sig(opened) == original and opened.st_nlink == before.st_nlink)
            h = hashlib.sha256()
            total = 0
            while True:
                block = os.read(fd, min(65536, limit - total + 1))
                if not block:
                    break
                total += len(block)
                require(total <= limit)
                h.update(block)
            after_fd = os.fstat(fd)
            after = secure(p)
            require(sig(after_fd) == original == sig(after))
            require(after_fd.st_nlink == before.st_nlink == after.st_nlink)
            require(total == before.st_size and h.hexdigest() == expected)
            return (relative, expected, sig(after), limit) == frozen
        finally:
            os.close(fd)
    except Exception:
        return False


def durable(path, raw):
    secure(path.parent, True)
    # O_EXCL deliberately leaves a failed/partial record in place: it can never be reused.
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'wb') as f:
        f.write(raw)
        f.flush()
        os.fsync(f.fileno())
    sync_directory(path.parent)


def sync_directory(path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def frame(stream, kind, value, max_seconds=0.5):
    require(kind in ('INPUT', 'ACK', 'HEARTBEAT'))
    raw = canonical(value)
    require(0 < len(raw) <= MAX_JSON)
    data = PREFIX + kind.encode('ascii') + b' ' + str(len(raw)).encode('ascii') + b'\n' + raw + b'\n'
    if isinstance(stream, io.BytesIO):
        stream.write(data)
        return
    require(max_seconds > 0)
    deadline = time.monotonic() + max_seconds
    fd = stream.fileno()
    os.set_blocking(fd, False)
    remaining = memoryview(data)
    with selectors.DefaultSelector() as selector:
        selector.register(fd, selectors.EVENT_WRITE)
        while remaining:
            left = deadline - time.monotonic()
            require(left > 0 and selector.select(left))
            try:
                written = os.write(fd, remaining)
                require(written > 0)
                remaining = remaining[written:]
            except (BlockingIOError, InterruptedError):
                continue


class Receiver:
    """Serialize the single HELLO transition and sticky protocol failure with activation."""
    def __init__(self):
        self.events = queue.Queue(maxsize=4)
        self.lock = threading.RLock()
        self.seen = False
        self.failed = False

    def put_nowait(self, item):
        with self.lock:
            if item[0] != 'HELLO' or self.seen or self.failed:
                self.failed = True
                item = ('FAILED', None)
            else:
                self.seen = True
            try:
                self.events.put_nowait(item)
            except queue.Full:
                self.failed = True

    def get(self, timeout):
        return self.events.get(timeout=timeout)

    def healthy(self):
        require(self.seen and not self.failed)


class TargetLock:
    def __init__(self, path, fd):
        self.path, self.fd = path, fd
        parent = secure(path.parent, True)
        self.parent = (parent.st_dev, parent.st_ino)
        opened = os.fstat(fd)
        self.identity = (opened.st_dev, opened.st_ino)
        self.verify()

    def verify(self):
        parent = secure(self.path.parent, True)
        current, opened = secure(self.path), os.fstat(self.fd)
        require(self.parent == (parent.st_dev, parent.st_ino))
        require(self.identity == (current.st_dev, current.st_ino) == (opened.st_dev, opened.st_ino))
        require(stat.S_ISREG(opened.st_mode) and opened.st_uid == os.getuid() and not opened.st_mode & 0o022)


def inherited_target_lock(path):
    """Check the inherited lock now. Approved coordinator execution must separately prove continuity."""
    held = TargetLock(path, LOCK_FD)
    contender = os.open(path, os.O_RDWR | os.O_NOFOLLOW)
    try:
        try:
            fcntl.flock(contender, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            pass
        else:
            fcntl.flock(contender, fcntl.LOCK_UN)
            raise Rejected('COV_ENVIRONMENT_UNTRUSTED')
    finally:
        os.close(contender)
    # Reject a different holder that still owns the lock. This is not proof of prior custody:
    # another holder could release between the two probes. The loader must verify the
    # approved coordinator's uninterrupted acquire-to-exec chain before granting a lease.
    fcntl.flock(LOCK_FD, fcntl.LOCK_EX | fcntl.LOCK_NB)
    held.verify()
    os.set_inheritable(LOCK_FD, False)
    return held


def notices(stream, events, logs):
    """Drain bounded ordinary logs and strict HELLO frames without ever blocking on log consumers."""
    try:
        while True:
            line = stream.readline(65537)
            require(line and len(line) <= 65536 and line.endswith(b'\n'))
            if line.startswith(b'OPENING-LOCAL/'):
                require(len(line) <= 80)
                match = re.fullmatch(rb'OPENING-LOCAL/1 HELLO ([1-9][0-9]*)\n', line)
                require(match is not None)
                size = int(match.group(1))
                require(size <= MAX_JSON)
                raw = stream.read(size)
                require(len(raw) == size and stream.read(1) == b'\n')
                value = decode(raw, ('version', 'launchId', 'inputHash', 'applicationPid', 'applicationStartedAt'))
                require(type(value['version']) is int and value['version'] == 1)
                require(type(value['applicationStartedAt']) is int and value['applicationStartedAt'] >= 0)
                events.put_nowait(('HELLO', value))
            else:
                logs.write(line)
    except Exception as error:
        # This channel is the launcher's own local stderr, not application input.
        # Preserve only static source positions; no rejected bytes or error message.
        try:
            sys.stderr.buffer.write(canonical(dict(event='OUTPUT_PROTOCOL_REJECTED',
                                                   diagnostic=rejection_diagnostic(error))) + b'\n')
            sys.stderr.buffer.flush()
        except (OSError, ValueError):
            pass
        try:
            events.put_nowait(('FAILED', None))
        except queue.Full:
            pass


class LogSink:
    def __init__(self, path):
        self.file = os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), 'wb')
        self.remaining = 8 * 1024 * 1024
        self.lock = threading.Lock()

    def write(self, data):
        with self.lock:
            if self.remaining:
                piece = data[:self.remaining]
                self.file.write(piece)
                self.file.flush()
                self.remaining -= len(piece)

    def close(self):
        with self.lock:
            self.file.close()


def drain(stream, logs):
    try:
        while True:
            data = stream.read(16384)
            if not data:
                return
            logs.write(data)
    except (OSError, ValueError):
        return


def identity(pid):
    snapshot(PROBE, PROBE_HASH)
    # Same JDK ProcessHandle primitive as the application; no ps timestamp rounding.
    completed = subprocess.run([str(JAVA), '-XX:+DisableAttachMechanism', str(ROOT / PROBE), str(pid)],
                               capture_output=True, timeout=8, env=child_environment())
    require(completed.returncode == 0)
    value = decode(completed.stdout, ('pid', 'parentPid', 'startedAt', 'executable'))
    require(value['pid'] == str(pid) and type(value['startedAt']) is int and value['startedAt'] >= 0)
    return value


def child_environment():
    # Credentials are passed only through the existing datasource environment field.
    env = {'PATH': str(JAVA.parent) + ':/usr/bin:/bin', 'LANG': 'en_US.UTF-8', 'TZ': 'Asia/Shanghai'}
    password = os.environ.get('SPRING_DATASOURCE_PASSWORD')
    if password is not None:
        env['SPRING_DATASOURCE_PASSWORD'] = password
    return env


def arguments(values):
    require(isinstance(values, list))
    seen = set()
    parsed = {}
    for arg in values:
        require(isinstance(arg, str) and arg.startswith('--') and '=' in arg and not any(c in arg for c in '\r\n\x00'))
        key, value = arg[2:].split('=', 1)
        require(key in OPTIONS and value and key not in seen)
        # JDBC credentials must never enter process arguments or stable results.
        if key == 'spring.datasource.url':
            require(re.fullmatch(r'jdbc:mysql://127\.0\.0\.1:3418/[a-zA-Z0-9_]{1,64}(\?[^\s]*)?', value) is not None)
            require(not re.search(r'(?i)(password|user|autoReconnect|reconnectAtTxEnd)', value))
        seen.add(key)
        parsed[key] = value
    require({'spring.datasource.url', 'spring.datasource.username', 'server.port'}.issubset(seen))
    # Fixed local fixtures are permitted only as one complete acceptance set. No arbitrary credentials or HTTP gateway.
    acceptance = parsed['spring.datasource.url'].split('?', 1)[0].endswith('/dining_saas_acceptance901')
    component = {key: parsed[key] for key in ACCEPTANCE_COMPONENT if key in parsed}
    require(component == ACCEPTANCE_COMPONENT if acceptance else not component)
    return values


def load_prepared(launch):
    prefix = 'prepared/' + launch + '/'
    raw, plan_file = snapshot(prefix + 'plan.json')
    plan = decode(raw, ('version', 'cycleId', 'launchId', 'writeRecordId', 'historyRecordId', 'applicationArguments'))
    require(type(plan['version']) is int and plan['version'] == 1 and plan['cycleId'] in CYCLES and plan['launchId'] == launch)
    arguments(plan['applicationArguments'])
    public = [plan_file]
    content = {}
    for name in ('runtime-manifest.json', 'resolved-config.json'):
        raw, frozen = snapshot(prefix + name)
        content[name] = raw
        public.append(frozen)
    manifest = decode(content['runtime-manifest.json'])
    require(isinstance(manifest.get('buildHash'), str) and SHA.fullmatch(manifest['buildHash']))
    jar = 'packages/' + manifest['buildHash'] + '.jar'
    _, jar_file = snapshot(jar, manifest['buildHash'], 128 * 1024 * 1024)
    public.append(jar_file)
    purposes = {}
    for purpose, field, filename in (('write', 'writeRecordId', 'write-permit.json'), ('history', 'historyRecordId', 'history-permit.json')):
        record_id = plan[field]
        if record_id is None:
            require(not (ROOT / prefix / filename).exists())
            continue
        require(isinstance(record_id, str) and UUID.fullmatch(record_id))
        raw, frozen = snapshot(prefix + filename)
        content[filename] = raw
        permit = decode(raw)
        require(permit.get('launchId') == launch and permit.get('issuerArtifactHash') == digest(SCRIPT.read_bytes()))
        require(permit.get('runtimeManifestHash') == digest(content['runtime-manifest.json']) and permit.get('configHash') == digest(content['resolved-config.json']))
        require(permit.get('purpose') == ('LOCAL_LEGACY_WRITE' if purpose == 'write' else 'LOCAL_HISTORY_READ'))
        now = int(time.time() * 1000)
        issued, expires = permit.get('issuedAt'), permit.get('expiresAt')
        require(type(issued) is int and type(expires) is int and issued <= now < expires and now - issued <= 60000 and 0 < expires - issued <= 3600000)
        record_hash = permit.get('ownershipRecordHash') if purpose == 'write' else permit.get('authorizationRefHash')
        record_raw, record_file = snapshot('records/' + record_id + '.json', record_hash)
        record = decode(record_raw)
        require(record.get('recordId') == record_id)
        files = [frozen, record_file]
        for ref in record.get('artifacts', []):
            evidence_raw, evidence_file = snapshot(ref['relativePath'], ref['sha256'])
            require(len(evidence_raw) == ref['bytes'])
            files.append(evidence_file)
        purposes[purpose] = {'permit': permit, 'hash': digest(raw), 'files': files}
    require(purposes)
    first = next(iter(purposes.values()))['permit']
    for purpose in purposes.values():
        require(purpose['permit']['target'] == first['target'] and purpose['permit']['localHost'] == first['localHost'])
    # The loader validates schemas and evidence bodies. This transport cannot manufacture that result.
    return plan, jar, content, public, purposes


def run(launch):
    plan, jar, content, public, purposes = load_prepared(launch)
    public.extend((snapshot('bin/opening-local-launcher.py')[1], snapshot(PROBE, PROBE_HASH)[1]))
    secure(ROOT / 'launches', True)
    directory = ROOT / 'launches' / launch
    directory.mkdir(mode=0o700)  # No exists_ok, including interrupted launches.
    sync_directory(directory.parent)
    first = next(iter(purposes.values()))['permit']
    target = first['target']
    host = first['localHost']
    require(target['port'] == 3418 and host['ownerUid'] == str(os.getuid()))
    secure(ROOT / 'locks', True)
    require(isinstance(target['database'], str) and re.fullmatch(r'[a-zA-Z0-9_]{1,64}', target['database']))
    # Same lock as the origin/maintenance collector, irrespective of application account.
    lock_path = ROOT / 'locks' / (target['database'] + '.lock')
    # An established target must retain its origin/maintenance lock; never recreate a missing one.
    fd = LOCK_FD
    child = None
    logs = None
    phase = None
    phase_started = None
    try:
        held = inherited_target_lock(lock_path)
        parent = identity(os.getpid())
        require(parent['executable'] == str(ACTUAL_PYTHON))
        server = identity(int(host['serverPid']))
        require(server['startedAt'] == host['serverStartedAt'])
        for name, raw in content.items():
            durable(directory / name, raw)
            frozen = snapshot('launches/' + launch + '/' + name)[1]
            if name == 'write-permit.json':
                purposes['write']['files'].append(frozen)
            elif name == 'history-permit.json':
                purposes['history']['files'].append(frozen)
            else:
                public.append(frozen)
        now = int(time.time() * 1000)
        wp = purposes.get('write', {}).get('hash')
        hp = purposes.get('history', {}).get('hash')
        issued = dict(version=1, launchId=launch, state='ISSUED', launcherPid=str(os.getpid()), launcherStartedAt=parent['startedAt'], writePermitHash=wp, historyPermitHash=hp, issuedAt=now)
        durable(directory / 'issuance.json', canonical(issued))
        public.append(snapshot('launches/' + launch + '/issuance.json')[1])
        incoming = dict(version=1, cycleId=plan.get('cycleId', CYCLE), launchId=launch, controlRoot=str(ROOT), jarRelativePath=jar,
                        writeRecordId=plan['writeRecordId'], historyRecordId=plan['historyRecordId'],
                        writePermitHash=wp, historyPermitHash=hp,
                        runtimeManifestHash=digest(content['runtime-manifest.json']), issuanceHash=digest(canonical(issued)))
        input_hash = digest(canonical(incoming))
        command = [str(JAVA), '-XX:+DisableAttachMechanism', '-Duser.timezone=Asia/Shanghai',
                   '-Dopening.local.launch=' + launch, '-Dopening.local.input-sha256=' + input_hash,
                   '-jar', str(ROOT / jar), *plan['applicationArguments']]
        logs = LogSink(directory / 'application.log')
        child = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=child_environment())
        events = Receiver()
        threading.Thread(target=notices, args=(child.stdout, events, logs), daemon=True).start()
        threading.Thread(target=drain, args=(child.stderr, logs), daemon=True).start()
        remaining = min(p['permit']['issuedAt'] + 60000 for p in purposes.values()) / 1000 - time.time()
        require(remaining > 0)
        frame(child.stdin, 'INPUT', incoming, max_seconds=remaining)
        remaining = min(p['permit']['issuedAt'] + 60000 for p in purposes.values()) / 1000 - time.time()
        require(remaining > 0)
        kind, hello = events.get(timeout=remaining)
        require(kind == 'HELLO' and hello['launchId'] == launch and hello['inputHash'] == input_hash and hello['applicationPid'] == str(child.pid))
        actual = identity(child.pid)
        require(actual['parentPid'] == str(os.getpid()) and actual['executable'] == str(JAVA) and actual['startedAt'] == hello['applicationStartedAt'])
        require(child.poll() is None and all(unchanged(f) for f in public) and all(unchanged(f) for p in purposes.values() for f in p['files']))
        now = int(time.time() * 1000)
        require(all(now - p['permit']['issuedAt'] <= 60000 and now < p['permit']['expiresAt'] for p in purposes.values()))
        consumed = dict(version=1, launchId=launch, state='CONSUMED', applicationPid=str(child.pid), applicationStartedAt=actual['startedAt'],
                        launcherPid=str(os.getpid()), launcherStartedAt=parent['startedAt'], writePermitHash=wp, historyPermitHash=hp, consumedAt=now)
        consumption_hash = digest(canonical(consumed))
        allowed = {key: key in purposes for key in ('write', 'history')}
        def beat(seq):
            return dict(version=1, launchId=launch, applicationPid=str(child.pid), applicationStartedAt=actual['startedAt'], consumptionHash=consumption_hash,
                        sequence=str(seq), writeAllowed=allowed['write'], historyAllowed=allowed['history'])
        with events.lock:
            events.healthy()
            held.verify()
            durable(directory / 'consumed.json', canonical(consumed))
            public.append(snapshot('launches/' + launch + '/consumed.json')[1])
            held.verify()
            frame(child.stdin, 'ACK', dict(version=1, launchId=launch, inputHash=input_hash, consumptionHash=consumption_hash, firstHeartbeat=beat(1)))
        seq = 1
        last = time.monotonic()
        previous_work = 0.0
        while child.poll() is None:
            # Fixed phase codes: wait, initial locks, public, purpose, send locks, frame, commit.
            phase = dict(previousWorkMs=round(previous_work * 1000), requestedWaitMs=None,
                         actualWaitMs=None, initialLocksMs=None, publicMs=None, purposeMs=None,
                         sendLocksMs=None, frameMs=None, phaseCode=1, phaseElapsedMs=None)
            phase_started = time.monotonic()
            wait = min(max(0, last + 0.5 - previous_work - phase_started), 0.100)
            phase['requestedWaitMs'] = round(wait * 1000)
            # Queue wake-up detects duplicate HELLO or EOF immediately, between bounded beats.
            try:
                events.get(timeout=wait)
                raise Rejected('COV_ENVIRONMENT_UNTRUSTED')
            except queue.Empty:
                pass
            work_start = time.monotonic()
            phase['actualWaitMs'] = round((work_start - phase_started) * 1000)
            phase['phaseCode'], phase_started = 2, work_start
            held.verify()
            with events.lock:
                events.healthy()
            completed = time.monotonic()
            phase['initialLocksMs'] = round((completed - phase_started) * 1000)
            phase['phaseCode'], phase_started = 3, completed
            require(all(unchanged(f) for f in public))
            completed = time.monotonic()
            phase['publicMs'] = round((completed - phase_started) * 1000)
            phase['phaseCode'], phase_started = 4, completed
            now = int(time.time() * 1000)
            for name, purpose in purposes.items():
                allowed[name] = allowed[name] and now < purpose['permit']['expiresAt'] and all(unchanged(f) for f in purpose['files'])
            completed = time.monotonic()
            phase['purposeMs'] = round((completed - phase_started) * 1000)
            phase['phaseCode'], phase_started = 5, completed
            require(time.monotonic() - last <= 1.0)
            seq += 1
            with events.lock:
                events.healthy()
                held.verify()
                completed = time.monotonic()
                phase['sendLocksMs'] = round((completed - phase_started) * 1000)
                phase['phaseCode'], phase_started = 6, completed
                frame(child.stdin, 'HEARTBEAT', beat(seq), max_seconds=min(0.5, last + 1.0 - time.monotonic()))
            completed = time.monotonic()
            phase['frameMs'] = round((completed - phase_started) * 1000)
            phase['phaseCode'], phase_started = 7, completed
            require(any(allowed.values()))
            completed = time.monotonic()
            previous_work = completed - work_start
            last = completed
            phase = None
            phase_started = None
        require(child.returncode == 0)
        return 0
    except (Rejected, FileNotFoundError, FileExistsError, BlockingIOError, queue.Empty,
            subprocess.TimeoutExpired, ValueError, KeyError, TypeError, OSError) as error:
        # These are measurements of our transport, not payload-derived values.
        error.local_lifecycle = dict(
            heartbeatAgeMs=round((time.monotonic() - last) * 1000) if 'last' in locals() else None,
            sequence=seq if 'seq' in locals() else None,
            childExitCode=child.poll() if child is not None else None)
        if phase is not None:
            phase['phaseElapsedMs'] = round((time.monotonic() - phase_started) * 1000)
            error.local_phase = {
                key: phase[key] if type(phase[key]) in (int, float) and math.isfinite(phase[key]) and phase[key] >= 0 else None
                for key in ('previousWorkMs', 'requestedWaitMs', 'actualWaitMs', 'initialLocksMs',
                            'publicMs', 'purposeMs', 'sendLocksMs', 'frameMs', 'phaseCode', 'phaseElapsedMs')}
        raise
    finally:
        if child is not None:
            # Stop/reap before closing buffered handles; no close/flush may retain the target lock forever.
            if child.poll() is None:
                child.terminate()
                try:
                    child.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait(timeout=5)
            for stream in (child.stdin, child.stdout, child.stderr):
                if stream is not None:
                    try:
                        stream.close()
                    except OSError:
                        pass
        if logs is not None:
            logs.close()
        try:
            os.close(fd)
        except OSError:
            pass


def main():
    launch = None
    trusted_invocation = False
    try:
        require(len(sys.argv) == 3 and sys.argv[1] == '--launch-id' and UUID.fullmatch(sys.argv[2]))
        launch = sys.argv[2]
        require(Path(sys.argv[0]) == SCRIPT and SCRIPT.resolve() == SCRIPT and Path(sys.executable).resolve() == PYTHON)
        require(sys.flags.isolated == 1 and sys.flags.dont_write_bytecode == 1)
        secure(SCRIPT)
        trusted_invocation = True
        return run(launch)
    except (Rejected, FileNotFoundError, FileExistsError, BlockingIOError, queue.Empty, subprocess.TimeoutExpired, ValueError, KeyError, TypeError, OSError) as error:
        result = dict(status='REJECTED', code=3013, reason='COV_ENVIRONMENT_UNTRUSTED', launchId=launch)
        if trusted_invocation:
            result['diagnostic'] = rejection_diagnostic(error)
        # No command, JDBC URL, credentials, or exception contents are emitted.
        sys.stderr.buffer.write(canonical(result) + b'\n')
        try:
            require(trusted_invocation)
            secure(ROOT / 'rejections', True)
            durable(ROOT / 'rejections' / (str(uuid.uuid4()) + '.json'), canonical(result))
        except (OSError, Rejected):
            pass
        return 2


if __name__ == '__main__':
    sys.exit(main())
