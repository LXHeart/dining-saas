#!/usr/bin/env python3
"""Export a read-only authority snapshot; render a reviewed exact mapping to SQL. Never applies writes.
No role-name heuristics. The SQL checks complete selected authority state before and after, or exits.
"""
import argparse
import datetime
import hashlib
import json
import pathlib
import re
import subprocess

TABLES = {
    'roles': ('admin_role', ['id', 'merchant_id', 'role_code', 'name', 'is_super', 'remark', 'created_at', 'updated_at']),
    'grants': ('admin_role_permission', ['id', 'merchant_id', 'role_id', 'perm_id', 'created_at', 'updated_at']),
    'users': ('admin_user', ['id', 'merchant_id', 'username', 'is_super', 'status', 'scope_mode', 'token_version', 'authorization_version']),
    'bindings': ('admin_user_role', ['id', 'merchant_id', 'user_id', 'role_id', 'created_at', 'updated_at']),
    'shops': ('admin_user_shop', ['id', 'merchant_id', 'user_id', 'shop_id']),
}
DICT = [{'id': 6, 'perm_code': 'order:refund', 'name': '订单退款', 'module': 'order', 'is_danger': 1, 'sort': 6},
        {'id': 23, 'perm_code': 'order:settle', 'name': '结账', 'module': 'order', 'is_danger': 1, 'sort': 23}]

def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':'))

def digest(value):
    return hashlib.sha256(canonical(value).encode()).hexdigest()

def lit(value):
    if value is None: return 'NULL'
    if type(value) is int: return str(value)
    if not isinstance(value, str): raise ValueError('Unexpected SQL value type')
    return "CONVERT(X'" + value.encode().hex() + "' USING utf8mb4)"

def role_condition(pairs):
    return '(' + ' OR '.join(f'(merchant_id={m} AND id={r})' for m, r in pairs) + ')'

def role_link_condition(pairs):
    return '(' + ' OR '.join(f'(merchant_id={m} AND role_id={r})' for m, r in pairs) + ')'

def conditions(pairs):
    role = role_condition(pairs)
    link = role_link_condition(pairs)
    users = f'id IN (SELECT user_id FROM admin_user_role WHERE {link})'
    return {'roles': role, 'grants': link, 'users': users,
            'bindings': f'user_id IN (SELECT u.id FROM admin_user u WHERE {users})',
            'shops': f'user_id IN (SELECT u.id FROM admin_user u WHERE {users})'}

def snapshot_query(pairs):
    where = conditions(pairs)
    lines = ['SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;', 'START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;']
    for key, (table, columns) in TABLES.items():
        fields = ','.join(f"'{c}',{c}" for c in columns)
        lines.append(f"SELECT JSON_OBJECT('section','{key}','row',JSON_OBJECT({fields})) FROM {table} WHERE {where[key]} ORDER BY id;")
    lines.append("SELECT JSON_OBJECT('section','dictionary','row',JSON_OBJECT('id',id,'perm_code',perm_code,'name',name,'module',module,'is_danger',is_danger,'sort',sort)) FROM admin_permission WHERE id IN (6,23) OR perm_code IN ('order:refund','order:settle') ORDER BY id;")
    lines.append("SELECT JSON_OBJECT('section','auditReferences','row',JSON_OBJECT('id',id,'merchant_id',merchant_id,'user_id',user_id,'action',action,'target_id',target_id,'created_at',created_at)) FROM admin_operation_log WHERE target_type='admin_role' AND (" + ' OR '.join(f'(merchant_id={m} AND target_id={r})' for m,r in pairs) + ') ORDER BY id;')
    lines.append('COMMIT;')
    return '\n'.join(lines)

def export(args):
    pairs = sorted({tuple(map(int, p.split(':'))) for p in args.roles.split(',')})
    if not pairs or any(len(p)!=2 or min(p)<=0 for p in pairs): raise ValueError('roles must be positive merchantId:roleId pairs')
    if not re.fullmatch(r'[A-Za-z0-9_]+', args.database): raise ValueError('Invalid database name')
    config = pathlib.Path(args.defaults_file).resolve()
    if not config.is_file() or config.stat().st_mode & 0o077: raise ValueError('MySQL defaults file must be private (0600)')
    run = subprocess.run([args.mysql, '--defaults-extra-file='+str(config), '--batch', '--raw', '--skip-column-names', '--default-character-set=utf8mb4', args.database], input=snapshot_query(pairs), text=True, capture_output=True)
    if run.returncode: raise RuntimeError('Read-only export failed: '+run.stderr)
    result = {key: [] for key in [*TABLES, 'dictionary', 'auditReferences']}
    for line in run.stdout.splitlines():
        row=json.loads(line);result[row['section']].append(row['row'])
    result.update(format='IF-OPT-02/v1', database=args.database, selectedRoles=[list(p) for p in pairs], exportedAt=datetime.datetime.now(datetime.timezone.utc).isoformat())
    if {(r['merchant_id'],r['id']) for r in result['roles']}!=set(pairs): raise ValueError('A selected role is missing; no snapshot written')
    result['sha256']=digest(result)
    pathlib.Path(args.out).write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
    print('Read-only snapshot: '+args.out+' sha256='+result['sha256'])

def prepare(snapshot, mapping):
    data=dict(snapshot);provided=data.pop('sha256',None)
    if provided!=digest(data) or mapping.get('snapshotSha256')!=provided: raise ValueError('Snapshot hash or mapping binding differs')
    if snapshot.get('format')!='IF-OPT-02/v1': raise ValueError('Unsupported snapshot format')
    if snapshot['dictionary']!=DICT: raise ValueError('Apply the dictionary migration before freezing role grants')
    if not re.fullmatch(r'[A-Za-z0-9_]+', snapshot.get('database','')): raise ValueError('Invalid snapshot database')
    pairs=[tuple(p) for p in snapshot['selectedRoles']]
    if any(len(p)!=2 or any(type(v) is not int or v<=0 for v in p) for p in pairs): raise ValueError('Invalid role identifiers')
    if len(set(pairs))!=len(pairs) or set(pairs)!={(r['merchant_id'],r['id']) for r in snapshot['roles']}: raise ValueError('Selected role mismatch')
    if not isinstance(mapping.get('reviewedBy'),str) or not mapping['reviewedBy'].strip(): raise ValueError('Named mapping reviewer required')
    decisions=mapping.get('roles',[])
    if len(decisions)!=len(pairs) or {(x['merchantId'],x['roleId']) for x in decisions}!=set(pairs): raise ValueError('Every frozen role requires exactly one decision')
    before={key:snapshot[key] for key in TABLES}
    for key,(_,cols) in TABLES.items():
        rows=before[key]
        if len({row['id'] for row in rows})!=len(rows) or any(set(row)!=set(cols) for row in rows): raise ValueError('Invalid complete '+key+' rows')
        for row in rows:
            for col,value in row.items():
                if col in ('id','merchant_id','role_id','perm_id','user_id','shop_id') and (type(value) is not int or value<=0): raise ValueError('Invalid identifier '+col)
                if col in ('token_version','authorization_version','is_super','status') and (type(value) is not int or value<0): raise ValueError('Invalid authority state '+col)
    users={u['id']:u for u in before['users']}
    if any(u['merchant_id'] not in {m for m,_ in pairs} for u in users.values()): raise ValueError('User tenant conflicts')
    if any(b['user_id'] not in users or b['merchant_id']!=users[b['user_id']]['merchant_id'] for b in before['bindings']): raise ValueError('Binding tenant conflicts')
    if any((g['merchant_id'],g['role_id']) not in set(pairs) for g in before['grants']): raise ValueError('Grant tenant conflicts')
    after=json.loads(canonical(before));new_grants=[];removed=[];changed=set();all_ids={g['id'] for g in before['grants']}
    stamp=mapping.get('grantTimestamp')
    if not isinstance(stamp,str) or not re.fullmatch(r'\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}',stamp): raise ValueError('Explicit grantTimestamp YYYY-MM-DD HH:mm:ss.SSS required')
    datetime.datetime.fromisoformat(stamp)
    for d in decisions:
        m,r=d['merchantId'],d['roleId'];mode=d.get('mode')
        if mode not in ('preserve-both','settle-only','refund-only','unchanged'): raise ValueError('Unreviewed decision for role '+str(r))
        if not isinstance(d.get('evidence'),str) or not d['evidence'].strip(): raise ValueError('Decision evidence required')
        original=[g for g in before['grants'] if g['role_id']==r]
        money={g['perm_id'] for g in original if g['perm_id'] in (6,23)}
        desired={'preserve-both':{6,23},'settle-only':{23},'refund-only':{6},'unchanged':money}[mode]
        # The tool migrates frozen old shared rights. New grants need the normal grant workflow.
        if mode!='unchanged' and (6 not in money or 23 in money): raise ValueError('Only a frozen pre-split refund holder can be mapped')
        # refund-only also removes the old shared settlement capability when the code switches.
        if mode!='unchanged': changed.add((m,r))
        for g in original:
            if g['perm_id'] in money-desired: after['grants'].remove(g);removed.append(g)
        if 23 in desired-money:
            gid=d.get('settleGrantId')
            if type(gid) is not int or gid<=0 or gid in all_ids: raise ValueError('Unique explicit settleGrantId required')
            all_ids.add(gid);g={'id':gid,'merchant_id':m,'role_id':r,'perm_id':23,'created_at':stamp,'updated_at':stamp};new_grants.append(g);after['grants'].append(g)
    changed_users={b['user_id'] for b in before['bindings'] if (b['merchant_id'],b['role_id']) in changed}
    for user in after['users']:
        if user['id'] in changed_users:
            user['token_version']+=1;user['authorization_version']+=1
            if user['token_version']>2147483647 or user['authorization_version']>9223372036854775807: raise ValueError('Authorization version overflow')
    for state in (before,after):
        for key in TABLES: state[key]=sorted(state[key],key=lambda x:x['id'])
    return before,after,new_grants,removed,changed_users

def state_sql(state,pairs):
    conditions_by_key=conditions(pairs);checks=[]
    for key,(table,_) in TABLES.items():
        rows=state[key];where=conditions_by_key[key]
        checks.append(f'(SELECT COUNT(*) FROM {table} WHERE {where})={len(rows)}')
        for row in rows:
            matches=' AND '.join(f'`{col}` <=> {lit(value)}' for col,value in row.items())
            checks.append(f'EXISTS(SELECT 1 FROM {table} WHERE {matches})')
    return '\n AND '.join(checks)

def render(snapshot,mapping):
    before,after,added,removed,users=prepare(snapshot,mapping);pairs=[tuple(p) for p in snapshot['selectedRoles']]
    token=digest(mapping)[:16];proc='sf_v430_map_'+token;out=[f'-- IF-OPT-02 exact mapping {token}; snapshot {snapshot["sha256"]}',
        '-- Generated for a frozen maintenance window. Do not edit generated SQL; re-review a new snapshot.',
        'DELIMITER //',f'DROP PROCEDURE IF EXISTS {proc}//',f'CREATE PROCEDURE {proc}()', 'main: BEGIN',
        ' DECLARE lock_id BIGINT;', ' DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;',
        ' IF DATABASE() <> '+lit(snapshot['database'])+" THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 selected database differs'; END IF;",
        ' SET TRANSACTION ISOLATION LEVEL READ COMMITTED;', ' START TRANSACTION;']
    for table in ['merchant','admin_permission',*(table for table,_ in TABLES.values())]:
        out.append(" IF NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name="+lit(table)+" AND engine='InnoDB') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 authority table must be InnoDB'; END IF;")
    # Merchant parents coordinate the standard authorization editor; users precede roles/grants.
    for m in sorted({m for m,_ in pairs}):
        out.append(f" IF NOT EXISTS(SELECT 1 FROM merchant WHERE id={m}) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 merchant missing'; END IF;")
        out.append(f' SELECT id INTO lock_id FROM merchant WHERE id={m} FOR UPDATE;')
    for user in before['users']: out.append(f' SELECT id INTO lock_id FROM admin_user WHERE id={user["id"]} FOR UPDATE;')
    for _,r in sorted(pairs): out.append(f' SELECT id INTO lock_id FROM admin_role WHERE id={r} FOR UPDATE;')
    for key in ('bindings','shops','grants'):
        for row in before[key]: out.append(f' SELECT id INTO lock_id FROM {TABLES[key][0]} WHERE id={row["id"]} FOR UPDATE;')
    for row in DICT: out.append(f' SELECT id INTO lock_id FROM admin_permission WHERE id={row["id"]} FOR SHARE;')
    dict_checks=['(SELECT COUNT(*) FROM admin_permission WHERE id IN (6,23) OR perm_code IN (\'order:refund\',\'order:settle\'))=2']
    dict_checks += ['EXISTS(SELECT 1 FROM admin_permission WHERE '+' AND '.join(f'`{k}` <=> {lit(v)}' for k,v in row.items())+')' for row in DICT]
    out += [' IF NOT ('+' AND '.join(dict_checks)+") THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 dictionary drift'; END IF;",
            ' IF ('+state_sql(after,pairs)+") THEN COMMIT; SELECT 'already-applied' AS result; LEAVE main; END IF;",
            ' IF NOT ('+state_sql(before,pairs)+") THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 authority snapshot drift; entire batch refused'; END IF;"]
    for grant in added:
        out.append(f" IF EXISTS(SELECT 1 FROM admin_role_permission WHERE id={grant['id']}) THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 grant id collision'; END IF;")
    for grant in removed: out.append(f'DELETE FROM admin_role_permission WHERE id={grant["id"]} AND merchant_id={grant["merchant_id"]} AND role_id={grant["role_id"]} AND perm_id=6;')
    for grant in added: out.append('INSERT INTO admin_role_permission('+','.join(grant)+') VALUES('+','.join(lit(v) for v in grant.values())+');')
    for user in sorted(users): out.append(f'UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE id={user};')
    out += [' IF NOT ('+state_sql(after,pairs)+") THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='v430 post-state mismatch'; END IF;", ' COMMIT;',
            " SELECT 'applied' AS result,"+lit(digest(before))+' AS before_sha256,'+lit(digest(after))+' AS after_sha256;',
            'END//',f'CALL {proc}()//',f'DROP PROCEDURE {proc}//','DELIMITER ;']
    return '\n'.join(out)+'\n',{'before':before,'after':after,'beforeSha256':digest(before),'afterSha256':digest(after),'mappingSha256':digest(mapping),'changedUsers':sorted(users)}

def main():
    parser=argparse.ArgumentParser(description=__doc__);sub=parser.add_subparsers(dest='action',required=True)
    exp=sub.add_parser('snapshot');exp.add_argument('--mysql',default='mysql');exp.add_argument('--defaults-file',required=True);exp.add_argument('--database',required=True);exp.add_argument('--roles',required=True);exp.add_argument('--out',required=True)
    gen=sub.add_parser('render');gen.add_argument('--snapshot',required=True);gen.add_argument('--mapping',required=True);gen.add_argument('--out',required=True)
    args=parser.parse_args()
    if args.action=='snapshot': export(args)
    else:
        sql,states=render(json.loads(pathlib.Path(args.snapshot).read_text()),json.loads(pathlib.Path(args.mapping).read_text()))
        path=pathlib.Path(args.out)
        if path.exists() or path.with_suffix('.states.json').exists(): raise ValueError('Output exists; use a new run path')
        path.write_text(sql);path.with_suffix('.states.json').write_text(json.dumps(states,ensure_ascii=False,indent=2)+'\n');print('Rendered only; no database writes: '+str(path))

if __name__=='__main__': main()
