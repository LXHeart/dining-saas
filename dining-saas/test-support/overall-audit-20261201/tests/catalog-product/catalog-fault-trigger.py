"""Owner-authorized C12 receipt failure, pinned to one instance/tenant/actor/operation/key."""
from pathlib import Path
import json,hashlib,subprocess,sys
ROOT=Path('/Users/LXH/claude/y-2')
mode,tenant,actor,operation,key,out=sys.argv[1:]
assert mode in ('create','drop') and tenant.isdigit() and actor.isdigit()
assert 892612010000<=int(tenant)<892612030000 and 892612010000<=int(actor)<892612030000
assert (operation,key) in (('DISH_PUBLISH','fault-dish'),('HOME_PUBLISH','fault-home'))
path=ROOT/'.e2e/fixes/2026-12-01-overall-audit/mysql-environment.json'
assert hashlib.sha256(path.read_bytes()).hexdigest()=='0b358c3c89a8cb3cf9a10e32f4c6adad284b02583e6bd4c4d157ad94f04d3c72'
m=json.loads(path.read_text());cnf=Path(m['rootCredentialFile']);assert cnf.stat().st_mode&0o777==0o600
base=['mysql','--defaults-extra-file='+str(cnf),'--protocol=SOCKET','--socket='+m['socket'],'-N','-B','-D','audit_20261201']
def sql(query):
 r=subprocess.run(base,input=query,text=True,capture_output=True)
 if r.returncode:raise RuntimeError(r.stderr)
 return r.stdout
identity=sql('SELECT @@port,@@server_uuid,@@datadir,DATABASE(),@@pid_file;').strip().split('\t')
assert identity[0]=='3468' and identity[1]=='02023df6-ed41-11f1-ab79-400763da1e07' and Path(identity[2]).resolve()==Path(m['data']).resolve() and identity[3]=='audit_20261201' and Path(identity[4]).read_text().strip()=='63100'
name='c12_receipt_fail_'+tenant
condition=f"NEW.merchant_id={tenant} AND NEW.actor_id={actor} AND NEW.operation='{operation}' AND NEW.request_id='{key}'"
statement=f"BEGIN IF {condition} THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='C12_AUTHORIZED_RECEIPT_FAULT'; END IF; END"
existing=sql(f"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name='{name}';").strip()
record={'mode':mode,'trigger':name,'tenant':tenant,'actor':actor,'operation':operation,'requestId':key,'identity':identity,'condition':condition}
if mode=='create':
 assert existing=='0';record['beforeTriggers']=sql('SELECT trigger_name,event_object_table,action_timing,event_manipulation FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name;')
 ddl=f'CREATE TRIGGER `{name}` BEFORE INSERT ON catalog_command_receipt FOR EACH ROW {statement}'
 record['ddl']=ddl;sql('DELIMITER $$\n'+ddl+'$$\nDELIMITER ;\n')
 assert sql(f"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name='{name}';").strip()=='1'
else:
 assert existing=='1'
 actual=sql(f"SELECT action_statement FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name='{name}';").strip()
 assert condition in actual and 'C12_AUTHORIZED_RECEIPT_FAULT' in actual
 sql(f'DROP TRIGGER `{name}`;')
 assert sql(f"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name='{name}';").strip()=='0'
 record['remaining']=0
Path(out).write_text(json.dumps(record,indent=2)+'\n');print(json.dumps({'mode':mode,'trigger':name,'result':'PASS'}))
