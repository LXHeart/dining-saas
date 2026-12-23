#!/usr/bin/env python3
"""Q-22 repeatable HTTP/DB probe. Only the trusted local acceptance lane is allowed.

Run after issuing a live ACC-FULL session. Uses the shared read-only target gate,
then exercises the local stub with a pair of temporary database fixtures.
"""
import argparse
import base64
import fcntl
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import stat
import struct
import sys
import subprocess
import time
import urllib.parse
import xml.etree.ElementTree as ET

import opening_acceptance_target as target

REPO = Path(__file__).resolve().parents[2]
CONTROL = target.CONTROL
LANE = target.LANE
MERCHANT_ID = 899850960
MINIAPP_ID = 999904002001
MERCHANT_NO = 'Q22_CALLBACK_LOCAL'
APPID = 'wx-stub-authorizer'
TICKET_PATH = '/wx/component/notify'
TICKET_OBSERVATION = re.compile(
    rb'^\S.*\bOpeningAcceptanceTicketObserver\s*:\s*Q22_TICKET_STATE_V1 '
    rb'launch=([0-9a-f-]{36}) probe=([0-9a-f]{32}) state=(EMPTY|MATCH|MISMATCH)$')


require = target.require


def run(command, data=None):
    result = subprocess.run(command, input=data, capture_output=True, timeout=90, env=target.SAFE_ENV)
    require(result.returncode == 0, 'COMMAND_FAILED ' + Path(command[0]).name)
    return result.stdout


def fixtures():
    source = (REPO / 'dining-saas/src/main/java/com/dining/saas/module/merchant/service/OpeningLocalProfileIssuer.java').read_text()
    blocks = re.findall(r'ACCEPTANCE_COMPONENT_ARGUMENTS\s*=\s*List\.of\((.*?)\);', source, re.S)
    require(len(blocks) == 1, 'COMPONENT_FIXTURE_DECLARATION')
    args = re.findall(r'"--([^"\n]+)"', blocks[0])
    values = dict(argument.split('=', 1) for argument in args)
    fields = {'dining.wx.component-' + key for key in ('gateway', 'app-id', 'token', 'aes-key')}
    require(len(args) == len(fields) and values.keys() == fields, 'COMPONENT_FIXTURE_SET')
    require(values['dining.wx.component-gateway'] == 'stub' and
            values['dining.wx.component-app-id'] == 'wx-q22-local-component' and
            values['dining.wx.component-token'], 'COMPONENT_FIXTURE_SCOPE')
    key = values['dining.wx.component-aes-key']
    require(len(key) == 43 and len(base64.b64decode(key + '=', validate=True)) == 32, 'COMPONENT_FIXTURE_AES_KEY')
    return values


def http_request(path, body=None, *, method=None, strict_plain=False, on_response_complete=None):
    # Direct loopback connection with no proxy or redirects.
    connection = http.client.HTTPConnection('127.0.0.1', target.APP_PORT, timeout=20)
    try:
        connection.request(method or ('GET' if body is None else 'POST'), path, body,
                           {'Content-Type': 'application/xml'})
        response = connection.getresponse()
        if strict_plain:
            media_type = response.getheader('Content-Type', '').split(';', 1)[0].lower()
            require(media_type == 'text/plain', 'TICKET_HTTP_CONTENT_TYPE')
        raw = response.read(1048577)
        require(len(raw) <= 1048576, 'CALLBACK_HTTP_RESPONSE_TOO_LARGE')
        # A bounded HTTPResponse.read may return a short body with declared bytes still missing.
        # Chunked reads must consume their terminal frame; close-delimited bodies need an EOF probe.
        if response.length is not None:
            require(response.length == 0, 'CALLBACK_HTTP_RESPONSE_INCOMPLETE')
        elif not response.chunked and not response.isclosed():
            require(response.read(1) == b'', 'CALLBACK_HTTP_RESPONSE_INCOMPLETE')
        require(response.isclosed(), 'CALLBACK_HTTP_RESPONSE_INCOMPLETE')
        if on_response_complete is not None:
            on_response_complete(response.status)
        return response.status, raw.decode()
    finally:
        connection.close()


def encrypt(plain, aes_key, receive_id):
    key = base64.b64decode(aes_key + '=')
    msg = plain.encode()
    data = os.urandom(16) + struct.pack('!I', len(msg)) + msg + receive_id.encode()
    pad = 32 - len(data) % 32
    data += bytes([pad]) * pad
    encrypted = run(['/usr/bin/openssl', 'enc', '-aes-256-cbc', '-K', key.hex(), '-iv', key[:16].hex(), '-nopad'], data)
    return base64.b64encode(encrypted).decode()


def push(config, request, event, *, bad_signature=False, receive_id=None, aes_key=None, path='/wx/auth/callback', omit_parameter=None):
    component = config['dining.wx.component-app-id']
    plain = '<xml><AppId>' + component + '</AppId>' + event + '</xml>'
    encrypted = encrypt(plain, aes_key or config['dining.wx.component-aes-key'], receive_id or component)
    timestamp, nonce = str(int(time.time())), 'q22-local-probe'
    signature = hashlib.sha1(''.join(sorted([config['dining.wx.component-token'], timestamp, nonce, encrypted])).encode()).hexdigest()
    if bad_signature:
        signature = '0' * 40
    parameters = {'msg_signature': signature, 'timestamp': timestamp, 'nonce': nonce}
    if omit_parameter:
        del parameters[omit_parameter]
    query = urllib.parse.urlencode(parameters)
    body = ('<xml><Encrypt><![CDATA[' + encrypted + ']]></Encrypt></xml>').encode()
    path += '?' + query
    if isinstance(request, CallbackRequests):
        return request.encrypted_event(path, body, plain)
    return request(path, body)


class CallbackRequests:
    """Track the callback's database effect independently of fixture INSERT/COMMIT."""
    def __init__(self, report, before_send):
        self.requests = report.setdefault('callbackRequests', [])
        self.before_send = before_send

    def encrypted_event(self, path, body, plain):
        try:
            event_type = ET.fromstring(plain).findtext('InfoType')
        except ET.ParseError:
            event_type = None
        # Both public callback paths dispatch the same event handler. Unknown forms stay conservative.
        db_write = event_type not in ('component_verify_ticket', 'q22_acceptance_ticket_observe')
        return self._send(path, body, method='POST', db_write=db_write)

    def __call__(self, path, body=None, *, method=None):
        method = method or ('GET' if body is None else 'POST')
        parsed = urllib.parse.urlsplit(path)
        # N04 is a semantic write even though its transport is GET.
        db_write = parsed.path in ('/wx/auth/callback', '/wx/component/notify')
        if method == 'GET' and parsed.path == '/wx/auth/callback':
            db_write = bool(urllib.parse.parse_qs(parsed.query).get('auth_code', [''])[0].strip())
        return self._send(path, body, method=method, db_write=db_write)

    def _send(self, path, body, *, method, db_write):
        record = {'requestId': secrets.token_hex(16), 'method': method,
                  'path': urllib.parse.urlsplit(path).path, 'databaseWritePossible': db_write,
                  'state': 'not-sent'}
        self.requests.append(record)
        self.before_send()
        record.update(state='response-unknown', sendStartedAt=target.now_ms())

        def response_complete(status):
            record.update(state='response-complete', responseCompletedAt=target.now_ms(), http=status)

        try:
            result = http_request(path, body, method=method, on_response_complete=response_complete)
            response_complete(result[0])
            return result
        except (Exception, KeyboardInterrupt) as error:
            # No query/body/auth code or exception message enters a recovery record.
            record['error'] = type(error).__name__
            raise

    def unknown_writes(self):
        return [dict(item) for item in self.requests
                if item['databaseWritePossible'] and item['state'] == 'response-unknown']


def fixture_predicates(marker):
    require(isinstance(marker, str) and re.fullmatch(r'Q22 callback local fixture [0-9a-f]{24}', marker),
            'CALLBACK_FIXTURE_MARKER')
    owner = f"id={MERCHANT_ID} AND merchant_no='{MERCHANT_NO}' AND name='{marker}'"
    miniapp_owner = f"id={MINIAPP_ID} AND merchant_id={MERCHANT_ID} AND appid='{APPID}'"
    return owner, miniapp_owner


def fixture_delete(owner, miniapp_owner):
    return ('START TRANSACTION; '
            f'DELETE FROM merchant_miniapp WHERE {miniapp_owner} AND EXISTS (SELECT 1 FROM merchant WHERE {owner}); '
            f'DELETE FROM merchant WHERE {owner}; COMMIT;')


def pending_cleanup(report, setup, evidence, requests, output, reason):
    pending = report['callbackPending'] = {
        'version': 1, 'state': 'pending', 'reason': reason,
        'fixtureMarker': report['fixtureMarker'], 'fixtureSetupState': setup['state'],
        'merchantId': MERCHANT_ID, 'miniappId': MINIAPP_ID, 'merchantNo': MERCHANT_NO, 'appid': APPID,
        'unknownRequests': requests.unknown_writes(),
        'completionRequired': 'Stop the original trusted application and launcher; confirm no target DB sessions or transactions.',
        'recoveryCommand': [sys.executable, '-B', str(Path(__file__).resolve()),
                            '--recover-callback', str(output / 'callback-results.json') if output else '<callback-results.json>',
                            '--evidence-dir', '<new-recovery-evidence-dir>']}
    report['callbackRuntime'] = {
        'launchId': evidence['launch'], 'approvalHash': evidence['approvalHash'],
        'consumedHash': evidence['consumedHash'], 'planHash': evidence['planHash'],
        'launcherHash': evidence['launcherHash'],
        'applicationPid': evidence['app']['pid'], 'applicationStartedAt': evidence['app']['startedAt'],
        'launcherPid': evidence['launcher']['pid'], 'launcherStartedAt': evidence['launcher']['startedAt']}
    detail = {key: value for key, value in pending.items() if key not in ('recoveryCommand',)}
    detail['launchId'] = evidence['launch']
    print('UNTRUSTED CLEANUP ' + reason + ' ' + target.canonical(detail).decode(), file=sys.stderr, flush=True)
    return {'name': 'temporary merchant and miniapp removed', 'pass': False, 'error': reason, 'cleanup': 'pending',
            'recovery': pending['completionRequired'] + ' Reuse the original report with --recover-callback; do not resend callbacks.'}


def read_pending_report(path):
    path = Path(os.path.abspath(path))
    require(path.name == 'callback-results.json', 'CALLBACK_RECOVERY_REPORT_NAME')
    expected = target.secure(path, stat.S_ISREG, private=True)
    require(expected.st_size <= 262144, 'CALLBACK_RECOVERY_REPORT_SIZE')
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), 'rb') as handle:
        actual = os.fstat(handle.fileno())
        require((expected.st_dev, expected.st_ino) == (actual.st_dev, actual.st_ino), 'CALLBACK_RECOVERY_REPORT_REPLACED')
        raw = handle.read(262145)
    require(len(raw) <= 262144, 'CALLBACK_RECOVERY_REPORT_SIZE')
    def unique(items):
        value = {}
        for key, item in items:
            require(key not in value, 'CALLBACK_RECOVERY_DUPLICATE_FIELD')
            value[key] = item
        return value
    report = json.loads(raw, object_pairs_hook=unique)
    require(isinstance(report, dict), 'CALLBACK_RECOVERY_REPORT')
    pending, runtime, setup = (report.get(key) for key in ('callbackPending', 'callbackRuntime', 'fixtureSetup'))
    require(all(isinstance(item, dict) for item in (pending, runtime, setup)), 'CALLBACK_RECOVERY_PENDING')
    require(pending.get('version') == 1 and pending.get('state') == 'pending'
            and pending.get('reason') in ('CALLBACK_FIXTURE_COMMIT_UNKNOWN', 'CALLBACK_HTTP_WRITE_UNKNOWN'),
            'CALLBACK_RECOVERY_PENDING')
    require(pending.get('fixtureMarker') == report.get('fixtureMarker'), 'CALLBACK_RECOVERY_MARKER_BINDING')
    fixture_predicates(pending['fixtureMarker'])
    for item in (pending, setup):
        require(all(item.get(key) == value for key, value in (
            ('merchantId', MERCHANT_ID), ('miniappId', MINIAPP_ID), ('merchantNo', MERCHANT_NO), ('appid', APPID))),
            'CALLBACK_RECOVERY_FIXED_OBJECTS')
    require(setup.get('state') == pending.get('fixtureSetupState')
            and setup['state'] in ('commit-confirmed', 'commit-unknown'), 'CALLBACK_RECOVERY_SETUP_STATE')
    require(target.matches(target.UUID, runtime.get('launchId'))
            and all(target.matches(target.SHA, runtime.get(key)) for key in ('approvalHash', 'consumedHash', 'planHash', 'launcherHash'))
            and all(target.matches(target.PID, runtime.get(key)) for key in ('applicationPid', 'launcherPid'))
            and all(type(runtime.get(key)) is int and runtime[key] > 0 for key in ('applicationStartedAt', 'launcherStartedAt')),
            'CALLBACK_RECOVERY_RUNTIME')
    requests = pending.get('unknownRequests')
    require(isinstance(requests, list) and (requests or pending['reason'] == 'CALLBACK_FIXTURE_COMMIT_UNKNOWN'),
            'CALLBACK_RECOVERY_UNKNOWN_REQUESTS')
    for request in requests:
        require(isinstance(request, dict) and re.fullmatch('[0-9a-f]{32}', request.get('requestId', ''))
                and request.get('databaseWritePossible') is True and request.get('state') == 'response-unknown'
                and request.get('path') in ('/wx/auth/callback', '/wx/component/notify')
                and request.get('method') in ('GET', 'POST'), 'CALLBACK_RECOVERY_UNKNOWN_REQUEST')
    return report, target.sha(raw)


def recover_callback(source, report):
    """Only recover this script's fixed fixture after its original writers have terminated."""
    original, source_hash = read_pending_report(source)
    runtime, pending = original['callbackRuntime'], original['callbackPending']
    launch = runtime['launchId']
    # This preflight does not signal a process. It also rejects unregistered acceptance processes.
    target.quiet_without_listener(CONTROL)
    with target.open_control(CONTROL, 'locks/' + target.DB + '.lock') as lock:
        require(os.fstat(lock.fileno()).st_size == 0, 'CALLBACK_RECOVERY_LOCK_CONTENT')
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        approval, approval_raw = target.read_object(CONTROL, target.APPROVAL_PATH)
        require(target.sha(approval_raw) == runtime['approvalHash'], 'CALLBACK_RECOVERY_APPROVAL_CHANGED')
        require((approval.get('version'), approval.get('evidenceType'), approval.get('cycleId'), approval.get('decisionId')) ==
                (1, 'ACCEPTANCE_ROOT_APPROVAL_V1', target.CYCLE, 'D-ENV-ACC-01'), 'CALLBACK_RECOVERY_APPROVAL_SCOPE')
        instance, host = approval['target'], approval['localHost']
        require(instance.get('port') == target.DB_PORT and instance.get('database') == target.DB
                and instance.get('socket') == str(LANE / 'mysql.sock')
                and instance.get('dataDirectory') in (str(LANE / 'mysql-data'), str(LANE / 'mysql-data') + '/')
                and instance.get('account') == target.APP_ACCOUNT and target.matches(target.UUID, instance.get('serverUuid'))
                and approval.get('ownerUid') == host.get('ownerUid') == str(os.getuid()) and host.get('cycleRoot') == str(LANE),
                'CALLBACK_RECOVERY_TARGET')
        registry = target.read_registry(CONTROL)
        require(registry and registry[-1]['launchId'] == launch and registry[-1].get('approvalSha256') == runtime['approvalHash']
                and registry[-1].get('variant') == 'FULL'
                and registry[-1].get('targetIdentityHash') == target.sha(target.canonical(instance)), 'CALLBACK_RECOVERY_NEW_LAUNCH')
        prefix = 'launches/' + launch + '/'
        consumed, consumed_raw = target.read_object(CONTROL, prefix + 'consumed.json')
        require(target.sha(consumed_raw) == runtime['consumedHash'] and consumed.get('launchId') == launch
                and consumed.get('state') == 'CONSUMED'
                and all(consumed.get(key) == runtime[key] for key in (
                    'applicationPid', 'applicationStartedAt', 'launcherPid', 'launcherStartedAt')),
                'CALLBACK_RECOVERY_CONSUMED_BINDING')
        plan, plan_raw = target.read_object(CONTROL, 'prepared/' + launch + '/plan.json')
        require(target.sha(plan_raw) == runtime['planHash'] and plan.get('launchId') == launch,
                'CALLBACK_RECOVERY_PLAN_CHANGED')
        require(approval.get('launcherHash') == runtime['launcherHash']
                and target.sha(target.control_bytes(CONTROL, target.LAUNCHER_PATH)) == runtime['launcherHash'],
                'CALLBACK_RECOVERY_LAUNCHER_CHANGED')
        for name in ('write', 'history'):
            permit, permit_raw = target.read_object(CONTROL, 'prepared/' + launch + '/' + name + '-permit.json')
            require(target.sha(permit_raw) == registry[-1].get(name + 'PermitSha256')
                    and consumed.get(name + 'PermitHash') == registry[-1].get(name + 'PermitSha256')
                    and permit.get('launchId') == launch and permit.get('target') == instance and permit.get('localHost') == host,
                    'CALLBACK_RECOVERY_PERMIT_BINDING')

        def quiescent():
            require(not target.listeners(target.APP_PORT)
                    and not target.live_pid(runtime['applicationPid']) and not target.live_pid(runtime['launcherPid']),
                    'CALLBACK_RECOVERY_ORIGINAL_PROCESS_ACTIVE')
            target.database_identity(CONTROL, LANE, instance, host)
            # Also covers the original root INSERT/COMMIT client in a setup-unknown recovery.
            count = target.db_sql(LANE,
                "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE ID<>CONNECTION_ID() AND "
                "(USER='opening_acceptance901' OR DB='dining_saas_acceptance901')")
            transactions = target.db_sql(LANE,
                "SELECT COUNT(*) FROM information_schema.INNODB_TRX t JOIN information_schema.PROCESSLIST p "
                "ON p.ID=t.trx_mysql_thread_id WHERE p.ID<>CONNECTION_ID() AND "
                "(p.USER='opening_acceptance901' OR p.DB='dining_saas_acceptance901')")
            require(count == transactions == '0', 'CALLBACK_RECOVERY_DB_WRITER_ACTIVE')

        quiescent()
        owner, miniapp_owner = fixture_predicates(pending['fixtureMarker'])
        merchant_count = target.db_sql(LANE, f'SELECT COUNT(*) FROM merchant WHERE {owner}')
        miniapp_count = target.db_sql(LANE, f'SELECT COUNT(*) FROM merchant_miniapp WHERE {miniapp_owner}')
        require(target.db_sql(LANE, f"SELECT COUNT(*) FROM merchant WHERE id={MERCHANT_ID} OR merchant_no='{MERCHANT_NO}'") == merchant_count
                and target.db_sql(LANE, f"SELECT COUNT(*) FROM merchant_miniapp WHERE id={MINIAPP_ID} OR appid='{APPID}'") == miniapp_count
                and (merchant_count, miniapp_count) in (('0', '0'), ('1', '1')), 'CALLBACK_RECOVERY_OWNERSHIP')
        if merchant_count == '1':
            report['freshReadBeforeCleanup'] = target.db_sql(LANE,
                f'SELECT auth_status,OCTET_LENGTH(refresh_token_enc),authed_at,updated_at FROM merchant_miniapp WHERE {miniapp_owner}')
            quiescent()
            report['cleanupWrite'] = 'commit-unknown'
            target.db_sql(LANE, fixture_delete(owner, miniapp_owner), instance=instance)
            report['cleanupWrite'] = 'commit-confirmed'
        require(target.db_sql(LANE, f'SELECT COUNT(*) FROM merchant WHERE {owner}') == '0'
                and target.db_sql(LANE, f'SELECT COUNT(*) FROM merchant_miniapp WHERE {miniapp_owner}') == '0',
                'CALLBACK_RECOVERY_FIXTURE_REMAINS')
        quiescent()
        report.update(launchId=launch, recoverySourceHash=source_hash, fixtureMarker=pending['fixtureMarker'],
                      recoveredSetupState=pending['fixtureSetupState'], recoveredUnknownRequests=pending['unknownRequests'])
        report['checks'].append({'name': 'original writers terminated; same-instance exact fixture recovery', 'pass': True})


def row(sql):
    # Hash/length only: do not export encrypted tokens or real credentials into probe output.
    return sql(f'SELECT CONCAT(auth_status,"|",OCTET_LENGTH(refresh_token_enc),"|",SHA2(refresh_token_enc,256)) FROM merchant_miniapp WHERE id={MINIAPP_ID}')


def exercise(config, request, sql, check):
    initial = row(sql)
    ticket = '<InfoType>component_verify_ticket</InfoType><ComponentVerifyTicket>q22-local-ticket</ComponentVerifyTicket>'
    status, body = push(config, request, ticket, path='/wx/component/notify')
    check('N03 valid signed/encrypted ticket returns success without changing merchant auth', status == 200 and body == 'success' and row(sql) == initial, http=status)
    authorized = '<InfoType>authorized</InfoType><AuthorizerAppid>' + APPID + '</AuthorizerAppid><AuthorizationCode>q22-authorized-A</AuthorizationCode>'
    status, body = push(config, request, authorized, bad_signature=True)
    check('forged signature is rejected with zero auth/token changes', status == 401 and row(sql) == initial, http=status)
    status, body = push(config, request, authorized)
    first = row(sql)
    check('N05 authorized changes auth_status to 1 and persists encrypted token', status == 200 and body == 'success' and first.startswith('1|') and int(first.split('|')[1]) > 16 and first != initial, http=status)
    status, body = push(config, request, authorized.replace('authorized</InfoType>', 'updateauthorization</InfoType>').replace('q22-authorized-A', 'q22-updated-B'))
    updated = row(sql)
    check('N05 updateauthorization refreshes the encrypted token', status == 200 and body == 'success' and updated.startswith('1|') and updated != first, http=status)
    status, body = push(config, request, authorized, receive_id='wx-foreign-component')
    check('valid signature with foreign receiveid is rejected without DB changes', status == 500 and row(sql) == updated, http=status)
    wrong_key = base64.b64encode(bytes(reversed(range(32)))).decode().rstrip('=')
    status, body = push(config, request, authorized, aes_key=wrong_key)
    check('wrong AES key is rejected without DB changes', status == 500 and row(sql) == updated, http=status)
    unauthorized = '<InfoType>unauthorized</InfoType><AuthorizerAppid>' + APPID + '</AuthorizerAppid>'
    status, body = push(config, request, unauthorized)
    revoked = row(sql)
    check('N05 unauthorized changes auth_status to 2 and retains the original token', status == 200 and body == 'success' and revoked == '2|' + updated.split('|', 1)[1], http=status)
    status, body = push(config, request, unauthorized)
    check('repeated unauthorized event is idempotent', status == 200 and body == 'success' and row(sql) == revoked, http=status)
    status, body = request('/wx/auth/callback?' + urllib.parse.urlencode({'auth_code': 'q22-callback-C', 'expires_in': '600'}))
    check('N04 auth callback exchanges token through stub and persists authorization', status == 200 and body == 'success' and row(sql).startswith('1|') and row(sql) != revoked, http=status)
    before = row(sql)
    for path in ['/wx/component/notify', '/wx/auth/callback']:
        for parameter in ['msg_signature', 'timestamp', 'nonce']:
            status, body = push(config, request, authorized, path=path, omit_parameter=parameter)
            check(path + ' missing ' + parameter + ' returns plain 401 and zero DB changes',
                  status == 401 and body.startswith('fail:') and row(sql) == before, http=status)
        query = '?msg_signature=unused&timestamp=1&nonce=empty-body'
        status, body = request(path + query, b'<xml/>')
        check(path + ' missing Encrypt returns plain 400 and zero DB changes',
              status == 400 and body.startswith('fail:') and row(sql) == before, http=status)
        status, body = request(path + query, method='POST')
        check(path + ' missing body returns plain 400 and zero DB changes',
              status == 400 and body.startswith('fail:') and row(sql) == before, http=status)
    status, body = request('/wx/auth/callback')
    check('missing authorization code returns 400 and zero DB changes', status == 400 and row(sql) == before, http=status)


def record_target(output, report, evidence, config):
    launch = evidence['launch']
    report.update(launchId=launch, approvalHash=evidence['approvalHash'])
    plan, plan_raw = target.read_object(CONTROL, 'prepared/' + launch + '/plan.json')
    require(target.sha(plan_raw) == evidence['planHash'], 'CALLBACK_PLAN_CHANGED')
    component = [arg for arg in plan['applicationArguments'] if arg.startswith('--dining.wx.component-')]
    require(sorted(component) == sorted('--' + key + '=' + value for key, value in config.items()),
            'CALLBACK_COMPONENT_ARGUMENTS')
    with (output / 'acceptance-verify.txt').open('x', encoding='utf-8') as record:
        record.write('ACCEPTANCE_TARGET ' + launch + ' ' + evidence['approvalHash'] + '\n')


def matching_observation(audit, offset, launch, probe, forbidden):
    """Find one exact, newly appended marker. A positive marker also drains all earlier log lines."""
    deadline = time.monotonic() + 4
    while time.monotonic() < deadline:
        audit.seek(offset)
        raw = audit.read(262145)
        require(len(raw) <= 262144, 'TICKET_AUDIT_WINDOW_TOO_LARGE')
        hits = []
        for line in raw.split(b'\n')[:-1]:
            found = TICKET_OBSERVATION.fullmatch(line)
            if found:
                observed_launch, observed_probe, state = (item.decode('ascii') for item in found.groups())
                require(observed_launch == launch, 'TICKET_AUDIT_LAUNCH_MISMATCH')
                require(observed_probe not in forbidden, 'TICKET_AUDIT_REJECTED_PROBE_WAS_OBSERVED')
                if observed_probe == probe:
                    hits.append(state)
        if hits:
            require(len(hits) == 1, 'TICKET_AUDIT_DUPLICATE_PROBE')
            return hits[0]
        time.sleep(0.05)
    raise target.Untrusted('TICKET_AUDIT_MARKER_MISSING')


def exercise_ticket_state(config, request, audit, launch, report):
    checks = report['checks']
    ticket_a, ticket_b = ('q22-local-ticket-' + secrets.token_hex(32) for _ in range(2))
    require(ticket_a != ticket_b, 'TICKET_CHALLENGE_COLLISION')
    start = os.fstat(audit.fileno()).st_size

    def check(name, passed, **details):
        checks.append({'name': name, 'pass': bool(passed), **details})
        require(passed, name)

    def observation_event(ticket, probe):
        return ('<InfoType>q22_acceptance_ticket_observe</InfoType><ObservationId>' + probe
                + '</ObservationId><ComponentVerifyTicket>' + ticket + '</ComponentVerifyTicket>')

    def observe(name, ticket, expected=None, *, offset=None, forbidden=()):
        if offset is None:
            offset = os.fstat(audit.fileno()).st_size
        probe = secrets.token_hex(16)
        status, body = push(config, request, observation_event(ticket, probe), path=TICKET_PATH)
        state = matching_observation(audit, offset, launch, probe, forbidden)
        check(name, status == 200 and body == 'success' and (expected is None or state == expected),
              http=status, response='success' if body == 'success' else 'unexpected',
              probeId=probe, observedState=state, **({'expectedState': expected} if expected is not None else {}))
        return state

    def send_ticket(name, ticket, expected_status=200, **arguments):
        event = '<InfoType>component_verify_ticket</InfoType><ComponentVerifyTicket>' + ticket + '</ComponentVerifyTicket>'
        receipt = report['lastMemoryRequest'] = {'phase': name, 'receipt': 'unknown'}
        try:
            status, body = push(config, request, event, path=TICKET_PATH, **arguments)
        except (Exception, KeyboardInterrupt):
            # Probe the same runtime object with the same challenge before leaving an ambiguous request.
            try:
                receipt['freshRead'] = observe('read back an uncertain ticket request', ticket)
            except (Exception, KeyboardInterrupt):
                receipt['freshRead'] = 'unavailable'
            raise
        receipt.update(receipt='received', http=status)
        check(name, status == expected_status and (body == 'success' if expected_status == 200 else body.startswith('fail:')),
              http=status, response='success' if body == 'success' else 'fail' if body.startswith('fail:') else 'unexpected')

    observe('fresh launch has no current ticket', ticket_a, 'EMPTY')
    send_ticket('first correctly signed and encrypted N03 sample A', ticket_a)
    observe('separate request reads the exact saved A', ticket_a, 'MATCH')

    send_ticket('forged N03 sample B is rejected', ticket_b, 401, bad_signature=True)
    observe('A remains current after the forged sample', ticket_a, 'MATCH')
    send_ticket('signed N03 sample B with foreign receiver is rejected', ticket_b, 500, receive_id='wx-foreign-component')
    observe('A remains current after the receiveid rejection', ticket_a, 'MATCH')

    offset = os.fstat(audit.fileno()).st_size
    forbidden = [secrets.token_hex(16) for _ in range(4)]
    for probe, title, expected_status, path, flags, sample in (
        (forbidden[0], 'unsigned observation is rejected', 401, TICKET_PATH, {'bad_signature': True}, ticket_a),
        (forbidden[1], 'observation missing nonce is rejected', 401, TICKET_PATH, {'omit_parameter': 'nonce'}, ticket_a),
        (forbidden[2], 'N05 route does not emit an N03 observation', 200, '/wx/auth/callback', {}, ticket_a),
        (forbidden[3], 'non-fixture challenge does not emit an observation', 200, TICKET_PATH, {}, 'not-a-q22-fixture'),
    ):
        status, body = push(config, request, observation_event(sample, probe), path=path, **flags)
        check(title, status == expected_status and (body == 'success' if expected_status == 200 else body.startswith('fail:')),
              http=status, probeId=probe)
    observe('A remains current and the four excluded observations emitted no marker', ticket_a, 'MATCH',
            offset=offset, forbidden=forbidden)

    send_ticket('second correctly signed and encrypted N03 sample B', ticket_b)
    observe('separate request reads the exact rotated B', ticket_b, 'MATCH')
    observe('former A no longer matches the current ticket', ticket_a, 'MISMATCH')

    audit.seek(start)
    raw = audit.read(262145)
    sensitive = (ticket_a, ticket_b, config['dining.wx.component-token'], config['dining.wx.component-aes-key'])
    check('captured audit window contains no ticket samples, component token or AES fixture',
          len(raw) <= 262144 and all(item.encode() not in raw for item in sensitive))


def run_ticket_probe(output, report, expected_launch):
    config = fixtures()
    with target.verified_target(CONTROL, LANE, target.launcher_pin(REPO), 'full') as evidence:
        launch = evidence['launch']
        require(launch == expected_launch, 'TICKET_EXPECTED_LAUNCH_MISMATCH')
        record_target(output, report, evidence, config)
        report.update(applicationPid=evidence['app']['pid'], applicationStartedAt=evidence['app']['startedAt'],
                      auditFile='launches/' + launch + '/application.log', databaseWrites=False)

        def request(path, body=None, *, method=None):
            target.recheck_live(CONTROL, evidence, check_processes=False)
            return http_request(path, body, method=method, strict_plain=True)

        with target.open_control(CONTROL, report['auditFile']) as audit:
            require(stat.S_IMODE(os.fstat(audit.fileno()).st_mode) == 0o600, 'TICKET_AUDIT_NOT_PRIVATE')
            exercise_ticket_state(config, request, audit, launch, report)
        target.recheck_live(CONTROL, evidence)
        approval = evidence['approval']
        target.database_identity(CONTROL, LANE, approval['target'], approval['localHost'])


def run_probe(output, report):
    setup = report['fixtureSetup'] = {'state': 'not-sent', 'merchantId': MERCHANT_ID, 'miniappId': MINIAPP_ID,
                                      'merchantNo': MERCHANT_NO, 'appid': APPID}
    config = fixtures()
    checks = report['checks']
    pin = target.launcher_pin(REPO)
    with target.verified_target(CONTROL, LANE, pin, 'full') as evidence:
        launch = evidence['launch']
        approval = evidence['approval']
        record_target(output, report, evidence, config)

        def sql(query):
            return target.db_sql(LANE, query)

        def mutate(query):
            return target.db_sql(LANE, query, instance=approval['target'])

        require(sql(f"SELECT COUNT(*) FROM merchant WHERE id={MERCHANT_ID} OR merchant_no='{MERCHANT_NO}'") == '0',
                'CALLBACK_MERCHANT_OCCUPIED')
        require(sql(f"SELECT COUNT(*) FROM merchant_miniapp WHERE id={MINIAPP_ID} OR appid='{APPID}'") == '0',
                'CALLBACK_MINIAPP_OCCUPIED')
        marker = 'Q22 callback local fixture ' + secrets.token_hex(12)
        owner, miniapp_owner = fixture_predicates(marker)
        report['fixtureMarker'] = marker

        def live_write(*, check_processes=False):
            target.recheck_live(CONTROL, evidence, check_processes=check_processes)
            target.database_identity(CONTROL, LANE, approval['target'], approval['localHost'])

        request = CallbackRequests(report, live_write)

        def check(name, passed, **details):
            checks.append({'name': name, 'pass': bool(passed), **details})
            require(passed, name)

        check('signed acceptance launch contains all four local stub fixtures', True, launchId=launch,
              approvalHash=evidence['approvalHash'])
        insert = ('START TRANSACTION; '
                  f"INSERT INTO merchant(id,merchant_no,name,status) VALUES({MERCHANT_ID},'{MERCHANT_NO}','{marker}',1); "
                  f"INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES({MINIAPP_ID},{MERCHANT_ID},'{APPID}',X'01',0); "
                  'COMMIT;')
        live_write(check_processes=True)
        try:
            # Once the batch may have reached MySQL, only a successful client result confirms COMMIT.
            setup.update(state='commit-unknown', sqlStage='fixture-insert-and-commit')
            mutate(insert)
            setup['state'] = 'commit-confirmed'
            require(sql(f'SELECT COUNT(*) FROM merchant WHERE {owner}') == '1' and
                    sql(f'SELECT COUNT(*) FROM merchant_miniapp WHERE {miniapp_owner}') == '1', 'CALLBACK_FIXTURE_CREATION')
            exercise(config, request, sql, check)
        finally:
            result = {'name': 'temporary merchant and miniapp removed', 'pass': False}
            if setup['state'] == 'commit-unknown':
                # A read on a different connection cannot settle the original transaction.
                result = pending_cleanup(report, setup, evidence, request, output, 'CALLBACK_FIXTURE_COMMIT_UNKNOWN')
                result['recovery'] += ' Confirm the original MySQL transaction has ended before the recovery fresh read.'
            elif request.unknown_writes():
                result = pending_cleanup(report, setup, evidence, request, output, 'CALLBACK_HTTP_WRITE_UNKNOWN')
            elif setup['state'] == 'commit-confirmed':
                try:
                    target.database_identity(CONTROL, LANE, approval['target'], approval['localHost'])
                    require(sql(f'SELECT COUNT(*) FROM merchant WHERE {owner}') == '1', 'CALLBACK_CLEANUP_OWNERSHIP')
                    mutate(fixture_delete(owner, miniapp_owner))
                    require(sql(f'SELECT COUNT(*) FROM merchant_miniapp WHERE {miniapp_owner}') == '0' and
                            sql(f'SELECT COUNT(*) FROM merchant WHERE {owner}') == '0', 'CALLBACK_FIXTURE_REMAINS')
                    result['pass'] = True
                except Exception as error:
                    result['error'] = target.failure_detail(error)
            if setup['state'] != 'not-sent':
                checks.append(result)
                if not result['pass'] and sys.exc_info()[0] is None:
                    raise target.Untrusted('CALLBACK_CLEANUP_FAILED')
        target.recheck_live(CONTROL, evidence)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--evidence-dir', type=Path, required=True)
    parser.add_argument('--ticket-state-only', action='store_true', help='observe N03 memory in a fresh ACC-FULL JVM')
    parser.add_argument('--expect-launch-id', help='launch UUID recorded by verify full for the ticket-state probe')
    parser.add_argument('--recover-callback', type=Path, help='recover this fixed fixture after original writers have stopped')
    args = parser.parse_args(argv)
    if args.recover_callback is not None and (args.ticket_state_only or args.expect_launch_id is not None):
        parser.error('--recover-callback cannot be combined with the ticket state probe')
    if args.ticket_state_only != (args.expect_launch_id is not None) or (
            args.ticket_state_only and not target.matches(target.UUID, args.expect_launch_id)):
        parser.error('--ticket-state-only and a valid --expect-launch-id must be used together')
    output = args.evidence_dir.resolve()
    require(all(output != root and root not in output.parents for root in (CONTROL, LANE)), 'UNSAFE_EVIDENCE_DIRECTORY')
    output.mkdir(parents=True, mode=0o700, exist_ok=True)
    report_name = ('callback-recovery-results.json' if args.recover_callback is not None else
                   'ticket-state-results.json' if args.ticket_state_only else 'callback-results.json')
    for name in (report_name, 'acceptance-verify.txt'):
        require(not os.path.lexists(output / name), 'EVIDENCE_ALREADY_EXISTS ' + name)
    checks = []
    scope = ('fixed callback fixture recovery; original writers must be stopped' if args.recover_callback is not None else
             'N03 ticket state; local ACC-FULL' if args.ticket_state_only else
             'developer verification; local acceptance lane; no real WeChat traffic')
    report = {'scope': scope, 'checks': checks}
    error = None
    try:
        with target.interruptible():
            if args.recover_callback is not None:
                recover_callback(args.recover_callback, report)
            elif args.ticket_state_only:
                run_ticket_probe(output, report, args.expect_launch_id)
            else:
                run_probe(output, report)
    except (Exception, KeyboardInterrupt) as exc:
        error = target.failure_detail(exc)
        report['error'] = error
        if not any(not item['pass'] for item in checks):
            checks.append({'name': 'probe completed', 'pass': False, 'error': error})
    report['passed'] = sum(item['pass'] for item in checks)
    report['failed'] = len(checks) - report['passed']
    with os.fdopen(os.open(output / report_name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600),
                   'w', encoding='utf-8') as result:
        result.write(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({'passed': report['passed'], 'failed': report['failed'], 'evidence': str(output)}, ensure_ascii=False))
    if error is not None:
        print('UNTRUSTED CALLBACK ' + error, file=sys.stderr)
        return 2
    return 0


if __name__ == '__main__':
    sys.exit(main())
