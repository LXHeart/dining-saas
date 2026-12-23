#!/usr/bin/env python3
"""Create initial integration accounts only when both account tables are empty.

Run on Ubuntu 24.04 with Python 3.12 as root. Credentials stay in an owner-only
JSON file outside the repository. Existing accounts are never reset.
"""
import crypt
import json
import os
from pathlib import Path
import stat
import subprocess
import sys

path = Path(sys.argv[1])
assert not path.is_symlink() and stat.S_IMODE(path.stat().st_mode) == 0o600
assert path.stat().st_uid == os.getuid()
credentials = json.loads(path.read_text())

def query(sql):
    return subprocess.run(['mysql', '--batch', '--skip-column-names',
                           '--default-character-set=utf8mb4', 'dining_saas'],
                          input=sql, text=True, capture_output=True, check=True).stdout.strip()

assert query('SELECT COUNT(*) FROM admin_user;') == '0', 'Existing admin accounts: bootstrap refused'
assert query('SELECT COUNT(*) FROM platform_user;') == '0', 'Existing platform accounts: bootstrap refused'
assert query('SELECT COUNT(*) FROM merchant WHERE id=1 AND merchant_no=\'M00000001\';') == '1'
assert query('SELECT COUNT(*) FROM platform_role WHERE id=1 AND is_super=1;') == '1'

def literal(value):
    # Use hex literals: no user/password interpolation into SQL quoting.
    return "CONVERT(X'" + value.encode().hex() + "' USING utf8mb4)"

def hashed(password):
    assert len(password) >= 20
    result = crypt.crypt(password, crypt.mksalt(crypt.METHOD_BLOWFISH))
    assert result.startswith(('$2b$', '$2a$'))
    return literal(result)

a, p = credentials['admin'], credentials['platform']
query(f'''START TRANSACTION;
INSERT INTO admin_user(id,merchant_id,username,password_hash,real_name,is_super,status,scope_mode)
VALUES(990600000000000001,1,{literal(a['username'])},{hashed(a['password'])},'联调管理员',1,1,'ALL');
INSERT INTO admin_user_role(id,merchant_id,user_id,role_id)
VALUES(990600000000000002,1,990600000000000001,1);
INSERT INTO platform_user(id,username,password_hash,real_name,status)
VALUES(990600000000000003,{literal(p['username'])},{hashed(p['password'])},'联调平台管理员',1);
INSERT INTO platform_user_role(id,user_id,role_id)
VALUES(990600000000000004,990600000000000003,1);
COMMIT;''')
print('Created one merchant administrator and one platform administrator; existing business rows retained.')
