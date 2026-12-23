#!/usr/bin/env python3
"""Public HTTP smoke; --create-order explicitly creates one integration order.

Credentials and resumable state are owner-only files outside the repository.
Evidence contains outcomes and business IDs, never passwords or JWTs.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import stat
import urllib.error
import urllib.request

p = argparse.ArgumentParser()
p.add_argument('--credentials', required=True, type=Path)
p.add_argument('--state', required=True, type=Path)
p.add_argument('--evidence', required=True, type=Path)
p.add_argument('--create-order', action='store_true')
a = p.parse_args()
assert stat.S_IMODE(a.credentials.stat().st_mode) == 0o600
credentials = json.loads(a.credentials.read_text())
state = json.loads(a.state.read_text()) if a.state.exists() else {}
results = []

def save():
    a.state.write_text(json.dumps(state, ensure_ascii=False, indent=2) + '\n')
    a.state.chmod(0o600)

def record(name, ok, **details):
    row = {'name': name, 'pass': bool(ok), **details}
    results.append(row)
    a.evidence.parent.mkdir(parents=True, exist_ok=True)
    a.evidence.write_text(json.dumps({'at': datetime.now(timezone.utc).isoformat(),
        'scope': 'public HTTP/API only; no browser or physical device claim',
        'checks': results}, ensure_ascii=False, indent=2) + '\n')
    print(name, 'PASS' if ok else 'FAIL', details, flush=True)
    assert ok, name

def http(url, body=None, token=None, headers=None):
    h = {'Content-Type': 'application/json', **(headers or {})}
    if token: h['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(), headers=h)
    try:
        with urllib.request.urlopen(req, timeout=30) as r: return r.status, r.read()
    except urllib.error.HTTPError as e: return e.code, e.read()

def api(url, body=None, token=None, headers=None):
    status, raw = http(url, body, token, headers)
    return status, json.loads(raw)

origin = os.environ.get('DINING_SMOKE_ORIGIN', '').rstrip('/')
if not origin:
    raise SystemExit('Set DINING_SMOKE_ORIGIN (e.g. https://demo.example.invalid) before running; no hardcoded host in repository.')
for name, port in [('admin', 8091), ('platform', 8092)]:
    status, html = http(f'{origin}:{port}/login')
    record(name + '-spa', status == 200 and b'<div id="app"></div>' in html, http=status)
    paths = re.findall(rb'(?:src|href)="(/assets/[^\"]+)"', html)
    record(name + '-bundle-reference', len(paths) > 0, assetCount=len(paths))
    for asset in paths:
        s, content = http(f'{origin}:{port}' + asset.decode())
        record(name + '-asset-' + asset.decode().rsplit('/', 1)[-1], s == 200 and len(content) > 100,
               http=s, bytes=len(content), sha256=hashlib.sha256(content).hexdigest())

admin = credentials['admin']; platform = credentials['platform']
s, r = api(origin + ':8091/admin/login', {k: admin[k] for k in ['merchantNo', 'username', 'password']})
record('admin-login', s == 200 and r.get('code') == 0, http=s, code=r.get('code'))
at = r['data']['token']; state['adminToken'] = at; save()
for path in ['/admin/me', '/admin/shop/options', '/admin/table/list?shopId=990200000000000301',
             '/admin/kitchen/orders?shopId=990200000000000301']:
    s, r = api(origin + ':8091' + path, token=at)
    record(path, r.get('code') == 0, http=s, code=r.get('code'))
s, r = api(origin + ':8092/platform/login', {k: platform[k] for k in ['username', 'password']})
record('platform-login', s == 200 and r.get('code') == 0, http=s, code=r.get('code'))
pt = r['data']['token']; state['platformToken'] = pt; save()
for path in ['/platform/me', '/platform/merchant/list']:
    s, r = api(origin + ':8092' + path, token=pt)
    record(path, r.get('code') == 0, http=s, code=r.get('code'))
for label, url, token in [('anonymous-admin', ':8091/admin/me', None),
                          ('platform-cannot-admin', ':8091/admin/me', pt),
                          ('admin-cannot-platform', ':8092/platform/me', at)]:
    s, r = api(origin + url, token=token)
    record(label, r.get('code') in [2001, 2002, 2003], http=s, code=r.get('code'))
s, raw = http(origin + ':8090/pay/stub/mock-notify/nonexistent-deploy-probe', {})
record('public-simulated-payment-blocked', s == 403, http=s)
for path in ['/pay/stub;probe/mock-notify/nonexistent-deploy-probe',
             '/pay;probe/stub/mock-notify/nonexistent-deploy-probe',
             '/pay/stub%3Bprobe/mock-notify/nonexistent-deploy-probe',
             '/pay/stub%253Bprobe/mock-notify/nonexistent-deploy-probe']:
    s, raw = http(origin + ':8090' + path, {})
    record('public-simulated-payment-matrix-blocked-' + path, s == 403, http=s)

if a.create_order:
    base = origin + ':8090'
    state.setdefault('loginCode', 'deployment-20261206-' + secrets.token_hex(8)); save()
    s, r = api(base + '/mini/auth/login', {'code': state['loginCode']}, headers={'X-AppId': 'wxf4ae013f03f2847c'})
    record('mini-stub-login', r.get('code') == 0, code=r.get('code'))
    token = r['data']['token']; state['miniToken'] = token; save()
    if 'sessionNo' not in state:
        s, r = api(base + '/mini/table/bind', {'qrToken': 'A-TIER-A01-8F3K2M'}, token)
        record('mini-bind-table', r.get('code') == 0, code=r.get('code'))
        state['sessionNo'] = r['data'].get('sessionNo') or r['data'].get('session'); save()
    state.setdefault('idempotencyKey', 'deployment-20261206-' + secrets.token_hex(12)); save()
    headers = {'Idempotency-Key': state['idempotencyKey']}
    body = {'sessionNo': state['sessionNo'], 'items': [{'dishId': '990200000000000801', 'qty': 1}]}
    if 'createBody' not in state:
        s, r = api(base + '/mini/order/preview', body, token, headers)
        proof = (r.get('data') or {}).get('quote', {}).get('proof')
        record('mini-preview', r.get('code') == 0 and bool(proof), code=r.get('code'))
        body['quoteProof'] = proof; state['createBody'] = body
        state['payAmount'] = r['data']['payAmount']; save()
    # The durable key/body are written before POST. Do not create a new key after an unknown response.
    s, r = api(base + '/mini/order/create', state['createBody'], token, headers)
    record('mini-create-order', r.get('code') == 0, code=r.get('code'))
    order_no = r['data']['orderNo']
    if 'orderNo' in state: assert state['orderNo'] == order_no
    state['orderNo'] = order_no; save()
    s, r = api(base + '/mini/order/create', state['createBody'], token, headers)
    record('mini-repeat-same-request', r.get('code') == 0 and r['data']['orderNo'] == order_no,
           code=r.get('code'), orderNo=order_no, amountFen=state['payAmount'])
    s, r = api(base + '/mini/order/' + order_no, token=token)
    record('mini-order-readback', r.get('code') == 0, code=r.get('code'), orderNo=order_no)

print('All', len(results), 'public HTTP checks passed; DB and simulated-payment checks are separate.')
