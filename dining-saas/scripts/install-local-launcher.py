#!/usr/bin/env python3
"""Install the repository-pinned local launcher while no launch is active; archive replaced bytes."""
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

from opening_acceptance_target import launcher_pin, listeners, require

ROOT = Path('/Users/LXH/.codex/y2-local-control')
REPO = Path(__file__).resolve().parents[2]
SOURCE = REPO / 'dining-saas/scripts/opening-local-launcher.py'
TARGET = ROOT / 'bin/opening-local-launcher.py'


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def secure(path, directory, *, private=False):
    require(path.exists() and path.resolve(strict=True) == path, 'unsafe or missing control path: ' + str(path))
    info = path.stat()
    require(info.st_uid == os.getuid(), 'control installation owner mismatch: ' + str(path))
    require(not info.st_mode & 0o022, 'group/world-writable control path: ' + str(path))
    require(path.is_dir() if directory else path.is_file(), 'unexpected control path type: ' + str(path))
    if private:
        require(not info.st_mode & 0o077, 'control directory permissions are too broad: ' + str(path))
    if not directory:
        require(info.st_nlink == 1, 'launcher target must not be hard-linked')
    return info


def assert_quiescent():
    require(not listeners(19608), '19608 is occupied; refusing to replace the launcher')
    paths = [TARGET] + [TARGET.with_name(name) for name in ('opening-profile-coordinator.py',
             'opening-acceptance-coordinator.py', 'opening-acceptance-reissue-collector.py')]
    processes = subprocess.run(['/usr/bin/pgrep', '-f', '|'.join(re.escape(str(path)) for path in paths)],
                               capture_output=True, text=True, timeout=10)
    require(processes.returncode == 1 and not processes.stdout and not processes.stderr,
            'an active launcher or coordinator exists, or process enumeration failed')


def main():
    secure(ROOT, True, private=True)
    secure(ROOT / 'bin', True, private=True)
    target_before = secure(TARGET, False)
    raw = SOURCE.read_bytes()
    expected = launcher_pin(REPO)
    require(digest(raw) == expected, 'repository launcher differs from the compiled trust anchor')
    require(0 < target_before.st_size <= 8 * 1024 * 1024, 'installed launcher size out of bounds')
    old = TARGET.read_bytes()
    assert_quiescent()
    if old == raw:
        print(json.dumps({'status': 'UNCHANGED', 'sha256': expected}))
        return
    archive_root = ROOT / 'archive/launcher-upgrades'
    for directory in (archive_root.parent, archive_root):
        directory.mkdir(mode=0o700, exist_ok=True)
        secure(directory, True)
    archive = archive_root / datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')
    archive.mkdir(mode=0o700)
    record = {'oldSha256': digest(old), 'newSha256': expected, 'target': str(TARGET),
              'source': str(SOURCE), 'installedAt': datetime.datetime.now(datetime.timezone.utc).isoformat()}
    # Preserve old bytes and the change record before replacing the active installation.
    (archive / 'opening-local-launcher.py').write_bytes(old)
    (archive / 'manifest.json').write_text(json.dumps(record, indent=2) + '\n')
    for path in archive.iterdir():
        path.chmod(0o600)
    require(digest((archive / 'opening-local-launcher.py').read_bytes()) == digest(old), 'archive byte verification failed')
    require(digest((archive / 'manifest.json').read_bytes()) == digest((json.dumps(record, indent=2) + '\n').encode()),
            'archive manifest verification failed')

    # Recheck mutable inputs immediately before the atomic replacement.
    target_now = secure(TARGET, False)
    require((target_before.st_dev, target_before.st_ino, target_before.st_size, target_before.st_mtime_ns) ==
            (target_now.st_dev, target_now.st_ino, target_now.st_size, target_now.st_mtime_ns),
            'installed launcher changed during validation')
    require(digest(SOURCE.read_bytes()) == expected, 'repository launcher changed during validation')
    assert_quiescent()
    descriptor, temporary = tempfile.mkstemp(prefix='.opening-launcher-', dir=TARGET.parent)
    try:
        with os.fdopen(descriptor, 'wb') as output:
            output.write(raw)
            output.flush()
            os.fsync(output.fileno())
        os.chmod(temporary, 0o600)
        os.replace(temporary, TARGET)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    require(digest(TARGET.read_bytes()) == expected, 'installed launcher hash mismatch')
    print(json.dumps({'status': 'INSTALLED', 'sha256': expected, 'archive': str(archive)}))


if __name__ == '__main__':
    main()
