#!/usr/bin/python3
"""Keep the existing acceptance issuer and its launcher in one transient launchd job.

This changes only the local process owner. The official issue/reissue/stop and full
verification protocols continue to decide whether an application is trusted.
No LaunchAgent is installed and no service is automatically restarted.
"""

import argparse
from datetime import datetime
import json
import os
from pathlib import Path
import plistlib
import re
import stat
import subprocess
import sys
import tempfile
import time

REPO = Path(__file__).resolve().parents[2]
SELF = REPO / 'dining-saas/scripts/opening-acceptance-service.py'
ISSUE = REPO / 'dining-saas/scripts/opening-acceptance-issue.sh'
LANE = Path('/Users/LXH/.codex/y2-acceptance-lane')
CONTROL = Path('/Users/LXH/.codex/y2-local-control')
LABEL = 'local.y2.acceptance.issue'
DOMAIN = 'gui/' + str(os.getuid())
JOB = DOMAIN + '/' + LABEL
PLIST = LANE / (LABEL + '.plist')
REGISTRY = CONTROL / 'launches/index.jsonl'
SAFE_ENV = {'PATH': '/opt/homebrew/opt/openjdk@25/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin',
            'JAVA_HOME': '/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home',
            'LANG': 'en_US.UTF-8', 'TZ': 'Asia/Shanghai', 'HOME': str(Path.home())}


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def safe(path, predicate=stat.S_ISREG):
    st = path.lstat()
    require(path.resolve(strict=True) == path and st.st_uid == os.getuid()
            and predicate(st.st_mode) and not st.st_mode & 0o022, 'unsafe path: ' + str(path))


def run(args, timeout=15):
    return subprocess.run(args, capture_output=True, text=True, timeout=timeout, env=SAFE_ENV)


def job():
    result = run(['/bin/launchctl', 'print', JOB])
    if result.returncode == 113 and ('Could not find service "' + LABEL + '"') in result.stderr:
        return None
    require(result.returncode == 0, 'cannot inspect managed issuer job')
    safe(PLIST)
    require(re.search(r'^\s+path = ' + re.escape(str(PLIST)) + '$', result.stdout, re.M),
            'managed issuer label belongs to another description')
    return result.stdout


def listener(port):
    result = run(['/usr/sbin/lsof', '-nP', '-iTCP:' + str(port), '-sTCP:LISTEN', '-Fpn'])
    require(result.returncode in (0, 1) and not result.stderr, 'cannot inspect listener')
    if result.returncode == 1:
        require(not result.stdout, 'partial listener result')
        return []
    return [line for line in result.stdout.splitlines() if line.startswith(('p', 'n'))]


def alive(pid):
    result = run(['/bin/ps', '-p', pid, '-o', 'pid='])
    require(result.returncode in (0, 1) and not result.stderr, 'cannot inspect process')
    return result.returncode == 0


def private_json(path, value):
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix='.state.', delete=False) as handle:
        handle.write((json.dumps(value, separators=(',', ':')) + '\n').encode())
    os.replace(handle.name, path)


def latest_launch():
    safe(REGISTRY)
    records = REGISTRY.read_text().splitlines()
    return json.loads(records[-1])['launchId'] if records else None


def worker(action, directory):
    safe(directory, stat.S_ISDIR)
    require(directory.parent == LANE / 'logs' and directory.name.startswith('managed-issue-'),
            'invalid worker log directory')
    command = ['/bin/bash', str(ISSUE)] + (['issue', '--variant', 'full'] if action == 'issue' else ['reissue'])
    before = latest_launch()
    with (directory / 'issue.log').open('xb') as output:
        result = subprocess.run(command, cwd=REPO, stdin=subprocess.DEVNULL, stdout=output,
                                stderr=subprocess.STDOUT, env=SAFE_ENV)
    state = {'exitCode': result.returncode, 'action': action, 'at': datetime.now().astimezone().isoformat()}
    if result.returncode:
        private_json(directory / 'result.json', state)
        return result.returncode
    launch = latest_launch()
    require(launch != before and re.fullmatch(r'[0-9a-f-]{36}', launch), 'no new issue registry entry')
    consumed_path = CONTROL / 'launches' / launch / 'consumed.json'
    safe(consumed_path)
    consumed = json.loads(consumed_path.read_bytes())
    app, launcher = consumed['applicationPid'], consumed['launcherPid']
    require(consumed['launchId'] == launch and consumed['state'] == 'CONSUMED'
            and re.fullmatch(r'[1-9][0-9]*', app) and re.fullmatch(r'[1-9][0-9]*', launcher),
            'invalid issue consumption record')
    require(alive(launcher) and listener(19608) == ['p' + app, 'n127.0.0.1:19608'],
            'issued application not live')
    state.update(launchId=launch, applicationPid=app, launcherPid=launcher)
    private_json(directory / 'result.json', state)
    # Keep this launchd job alive while the pinned launcher owns the application.
    # Stop and expiry remain the existing launcher's responsibility.
    while alive(launcher):
        time.sleep(1)
    private_json(directory / 'ended.json', {'launchId': launch, 'at': datetime.now().astimezone().isoformat()})
    return 0


def start(action):
    require(run(['/bin/launchctl', 'print', DOMAIN]).returncode == 0, 'GUI domain unavailable')
    require(job() is None, 'issuer job already registered; stop, inspect and release it first')
    if action == 'issue':
        require(not listener(19608), 'application listener already present')
    lane_status = run(['/bin/bash', str(REPO / 'dining-saas/scripts/opening-acceptance-lane.sh'), 'status'])
    require(lane_status.returncode == 0 and '3418 存活' in lane_status.stdout,
            'lane identity check failed')
    directory = Path(tempfile.mkdtemp(prefix='managed-issue-', dir=LANE / 'logs'))
    payload = dict(Label=LABEL, ProgramArguments=['/usr/bin/python3', '-I', '-B', str(SELF), '--worker', action, '--run-directory', str(directory)],
                   WorkingDirectory=str(REPO), RunAtLoad=True, KeepAlive=False, Umask=0o077, ProcessType='Interactive',
                   StandardOutPath=str(directory / 'worker.stdout'), StandardErrorPath=str(directory / 'worker.stderr'),
                   EnvironmentVariables=SAFE_ENV)
    with tempfile.NamedTemporaryFile(dir=LANE, prefix='.issuer-job.', delete=False) as handle:
        plistlib.dump(payload, handle)
    os.replace(handle.name, PLIST)
    registered = run(['/bin/launchctl', 'bootstrap', DOMAIN, str(PLIST)])
    require(registered.returncode == 0, 'issuer job registration failed: ' + registered.stderr.strip())
    print('MANAGED_ISSUE_JOB ' + JOB + ' logs=' + str(directory), flush=True)
    return wait_result(directory)


def wait_result(directory):
    deadline = time.monotonic() + 720
    while time.monotonic() < deadline:
        state_path = directory / 'result.json'
        if state_path.exists():
            safe(state_path)
            result = json.loads(state_path.read_bytes())
            print('MANAGED_ISSUE_RESULT ' + json.dumps(result, separators=(',', ':')), flush=True)
            require(result['exitCode'] == 0, 'official signing failed; preserve job/logs and inspect state before recovery')
            require(alive(result['launcherPid']) and listener(19608) == ['p' + result['applicationPid'], 'n127.0.0.1:19608'],
                    'completed issue is no longer live; preserve and inspect it before recovery')
            return 0
        status = job()
        require(status is not None, 'issuer job disappeared; inspect private logs before recovery')
        require(not re.search(r'^\s+(last exit code = [0-9]+|last terminating signal = .+)$', status, re.M)
                or re.search(r'^\s+pid = [1-9][0-9]*$', status, re.M),
                'issuer worker exited; inspect private logs before recovery')
        time.sleep(1)
    raise RuntimeError('signing timeout; worker may still be active, inspect job and result before any retry')


def wait_current():
    require(job() is not None, 'managed issuer job absent')
    payload = plistlib.loads(PLIST.read_bytes())
    argv = payload.get('ProgramArguments', [])
    require(len(argv) == 8 and argv[:5] == ['/usr/bin/python3', '-I', '-B', str(SELF), '--worker']
            and argv[5] in ('issue', 'reissue') and argv[6] == '--run-directory', 'unexpected managed worker')
    directory = Path(argv[7])
    safe(directory, stat.S_ISDIR)
    require(directory.parent == LANE / 'logs' and directory.name.startswith('managed-issue-'),
            'unexpected managed worker log directory')
    print('MANAGED_ISSUE_JOB ' + JOB + ' logs=' + str(directory), flush=True)
    return wait_result(directory)


def release():
    status = job()
    if status is None:
        print('MANAGED_ISSUE_ABSENT')
        return 0
    require(not listener(19608), 'application still listening; use official stop-launch first')
    require(not re.search(r'^\s+pid = [1-9][0-9]*$', status, re.M),
            'worker still active; allow official stop/expiry to finish and inspect it')
    lock = CONTROL / 'locks/dining_saas_acceptance901.lock'
    if lock.exists():
        safe(lock)
        checked = run(['/usr/sbin/lsof', '-nP', str(lock)])
        require(checked.returncode == 1 and not checked.stdout and not checked.stderr, 'issue lock still held or unreadable')
    removed = run(['/bin/launchctl', 'bootout', JOB])
    require(removed.returncode == 0 and job() is None, 'failed to unregister exact issuer job')
    print('MANAGED_ISSUE_RELEASED ' + JOB)
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['issue', 'reissue', 'wait', 'status', 'release'], nargs='?')
    parser.add_argument('--worker', choices=['issue', 'reissue'])
    parser.add_argument('--run-directory')
    args = parser.parse_args()
    os.umask(0o077)
    for path, kind in ((LANE.parent, stat.S_ISDIR), (LANE, stat.S_ISDIR),
                       (LANE / 'logs', stat.S_ISDIR), (CONTROL, stat.S_ISDIR),
                       (REPO, stat.S_ISDIR), (SELF, stat.S_ISREG), (ISSUE, stat.S_ISREG)):
        safe(path, kind)
    if args.worker:
        directory = args.run_directory
        require(directory is not None, 'worker directory missing')
        return worker(args.worker, Path(directory))
    if args.action in ('issue', 'reissue'):
        return start(args.action)
    if args.action == 'wait':
        return wait_current()
    if args.action == 'release':
        return release()
    if args.action == 'status':
        status = job()
        if status is None:
            print('MANAGED_ISSUE_ABSENT')
        else:
            print('\n'.join(line for line in status.splitlines()
                            if re.match(r'^\s+(path|state|pid|runs|last exit code) = ', line)))
        return 0
    parser.error('action required')


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Exception as error:
        print('MANAGED_ISSUE_ERROR ' + str(error), file=sys.stderr)
        sys.exit(2)
