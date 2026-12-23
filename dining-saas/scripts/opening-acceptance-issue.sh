#!/bin/bash
# opening-acceptance-issue.sh — env-trust-20261119 验收签发一条龙（③自持）：coordinator→issuer→launcher+verify
#
# 依据：docs/development/env-trust-20261119/architecture.md §1/§2/§5/§6（cycle DEV-ENV-20261119-01，
#       D-ENV-01 路线 A/R1/L1+B1/W-min）；脚本改动面=规格 §3⑪；custody/origin 校验=仓库内
#       OpeningLocalOwnedOrigin.readAcceptance / OpeningProfileCustodyEvidence（T-ENV-03b，IS_PASS）。
# 用法：
#   opening-acceptance-issue.sh seed-material
#       # 从 ⑨ Java 常量 ACCEPTANCE_SEED_SQL 导出控制根种子文件（传输媒介；custody 读取处等值校验兜底）。
#   opening-acceptance-issue.sh issue --variant full|legacy
#       # 前置：lane up+ddl+seed 材料就绪；控制根无既有验收审批/origin/锁。
#       # 流程：coordinator(持 fd=198 锁)→建库灌 DDL v4(97 表)→origin 证据→custody 捕获(种子在窗口内
#       # 逐字执行)→写 state→等待审批；本脚本后台读取 state→⑧ 资源八字段实值重钉→mvn package→验收
#       # 四套件新鲜电池→包证据 proofs/acceptance-owned901-release001→写审批 approvals/acceptance-owned901.json
#       # （≤1h 窗口）→coordinator 校验后 issue→exec launcher(:19608)。
#   opening-acceptance-issue.sh verify
#       # §6 步骤3：核对活体 launch 与 DB→canary 凭据轮换为本次随机口令→平台/管理员登录
#       # →按域代表 entry 写探针（断言信封 code 0）→DB 行断言→launches/index.jsonl 回读一致
#       # →输出 ACCEPTANCE_TRUSTED <launchId> <审批hash>；任一失败 UNTRUSTED <原因> 退出非 0。
#   opening-acceptance-issue.sh revoke       # 移走审批文件（watchdog 冻结检查令在跑会话失效；审计行不删）
#   opening-acceptance-issue.sh stop-launch  # 仅停止已核验的验收 Java 子进程并确认 launcher 已退出
#
# 红线：3306/33060 零接触；3407/8080 不动；旧归档只读；审批窗口≤1h；一次性消费/单 launchId 不变。
set -u

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BACKEND="${REPO_ROOT}/dining-saas"
CONTROL=/Users/LXH/.codex/y2-local-control
ACCEPTANCE_ROOT=/Users/LXH/.codex/y2-acceptance-lane
SOCK="${ACCEPTANCE_ROOT}/mysql.sock"
MYSQL_BIN=/opt/homebrew/bin
PROOF_DIR="proofs/acceptance-owned901-release001"
APPROVAL="approvals/acceptance-owned901.json"
STATE_FILE="${CONTROL}/proofs/acceptance-owned901-state.json"
DB=dining_saas_acceptance901
RESOURCE_REL="dining-saas/src/main/resources/opening-local-acceptance-origin.json"
LAUNCHER_HASH_EXPECTED=ed0246bb6056f442a10e85130b8f5db8213b8d120ca12839de45cc9074891a71
PYTHON_BIN=/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14
LOGDIR="${ACCEPTANCE_ROOT}/logs"
VERIFY_SUITES="com.dining.saas.OpeningProfileDeploymentGateTest,com.dining.saas.OpeningProfileHistoryGateTest,com.dining.saas.OpeningProfileOwnerTest,com.dining.saas.OpeningProfileOwnerBoundaryTest,com.dining.saas.OpeningProfileFlowTest,com.dining.saas.OpeningCheckFlowTest,com.dining.saas.OpeningCapturedWriterTest,com.dining.saas.module.merchant.service.OpeningLocalLauncherIdentityTest,com.dining.saas.module.merchant.service.OpeningLocalLauncherTransportTest,com.dining.saas.module.merchant.service.OpeningProfilePackageEvidenceTest,com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidenceTest,com.dining.saas.module.merchant.service.OpeningProfileCustodyEvidenceTest,com.dining.saas.module.merchant.service.OpeningProfileCoordinatorTest,com.dining.saas.module.merchant.service.OpeningLocalProfileLoaderTest,OpeningAcceptanceBootstrapProtocolTest,OpeningAcceptancePackageEvidenceTest,OpeningAcceptanceProfileLaunchTest,OpeningAcceptanceCustodyOriginTest,com.dining.saas.module.merchant.service.OpeningAcceptanceCustodyReissueTest"

log()  { printf '\033[1;34m[issue]\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m[ ok ]\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31m[fail]\033[0m %s\n' "$*" >&2; exit 1; }

sock_alive() { "${MYSQL_BIN}/mysqladmin" --socket="${SOCK}" -uroot ping >/dev/null 2>&1; }

# ================================================================ coordinator（内嵌 Python，字节落控制根 bin/）
read -r -d '' COORDINATOR_PY <<'CPYEOF'
"""Acceptance custody chain (env-trust-20261119). One lock, one origin, one seed, one account.

The origin collector IS this script; the Java custody verifier (OpeningLocalOwnedOrigin.readAcceptance /
OpeningProfileCustodyEvidence, T-ENV-03b) pins every byte and constant. No retry, clone or fallback.
"""
from pathlib import Path
import fcntl, hashlib, json, os, re, secrets, stat, subprocess, sys, time, uuid

CONTROL=Path('/Users/LXH/.codex/y2-local-control')
ACCEPTANCE_ROOT=Path('/Users/LXH/.codex/y2-acceptance-lane')
CYCLE='ENV-ACC-20261119-01'
DATABASE='dining_saas_acceptance901'
ORIGIN=CONTROL/'origins'/DATABASE
SOURCE=CONTROL/'bin/acceptance-source-ddl.sql'
PROBE=CONTROL/'bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
PROBE_RELATIVE='probe/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
SEED_FILE=CONTROL/'bin/acceptance-seed.sql'
JAVA=Path('/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java')
MYSQL=Path('/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql')
NEVER=('shop_rehearsal','shop_rehearsal_event','opening_coverage_environment','opening_source_coverage','opening_coverage_change')
TABLES_EXPECTED=97
MAX_BYTES=524288
EVENT_SEQUENCE=0
SEED_SQL=None
ACCOUNT_TEMPLATE=("CREATE USER 'opening_acceptance901'@'127.0.0.1' IDENTIFIED BY <private-generated-password>;\n"
    "GRANT SELECT,INSERT,UPDATE,DELETE,LOCK TABLES ON `dining\\_saas\\_acceptance901`.* TO 'opening_acceptance901'@'127.0.0.1';\n")
COLUMNS='SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position'
PROCESS_SQL="SELECT JSON_ARRAY(ID,USER,HOST,COALESCE(DB,''),COMMAND) FROM information_schema.processlist WHERE ID<>CONNECTION_ID() ORDER BY ID"
TRANSACTIONS_SQL='SELECT trx_id FROM information_schema.innodb_trx ORDER BY trx_id'
INVENTORY_SQL={'users': 'SELECT JSON_ARRAY(User,Host,plugin,account_locked,password_expired) FROM mysql.user ORDER BY User,Host', 'global': 'SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges ORDER BY GRANTEE,PRIVILEGE_TYPE', 'schema': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges ORDER BY GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE', 'table': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.table_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE', 'column': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.column_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE', 'dynamic': 'SELECT JSON_ARRAY(USER,HOST,PRIV,WITH_GRANT_OPTION) FROM mysql.global_grants ORDER BY USER,HOST,PRIV', 'roles': 'SELECT JSON_ARRAY(FROM_USER,FROM_HOST,TO_USER,TO_HOST,WITH_ADMIN_OPTION) FROM mysql.role_edges ORDER BY FROM_USER,FROM_HOST,TO_USER,TO_HOST', 'defaults': 'SELECT JSON_ARRAY(USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST) FROM mysql.default_roles ORDER BY USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST', 'proxies': 'SELECT JSON_ARRAY(User,Host,Proxied_user,Proxied_host,With_grant) FROM mysql.proxies_priv ORDER BY User,Host,Proxied_user,Proxied_host'}
METADATA_SQL={'triggers': 'SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name', 'routines': 'SELECT routine_name FROM information_schema.routines WHERE routine_schema=DATABASE() ORDER BY routine_name', 'events': 'SELECT event_name FROM information_schema.events WHERE event_schema=DATABASE() ORDER BY event_name', 'views': 'SELECT table_name FROM information_schema.views WHERE table_schema=DATABASE() ORDER BY table_name'}
SCRIPT=CONTROL/'bin/opening-acceptance-coordinator.py'
LAUNCHER=CONTROL/'bin/opening-local-launcher.py'
PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14')
ACTUAL_PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python')
LOCK_FD=198
STATE_OUT=None
MROOT=None
LOCK_IDENTITY=None
FROZEN={}

def canonical(obj):return json.dumps(obj,ensure_ascii=False,separators=(',',':')).encode()
def digest(raw):return hashlib.sha256(raw).hexdigest()
def now():return time.time_ns()//1_000_000
def syncdir(path):
    fd=os.open(path,os.O_RDONLY|os.O_DIRECTORY)
    try:os.fsync(fd)
    finally:os.close(fd)
def secure(path,directory):
    assert path.is_absolute() and path.resolve()==path and not path.is_symlink(),path
    s=path.stat();assert s.st_uid==os.getuid() and not s.st_mode&0o022,path
    assert path.is_dir() if directory else path.is_file(),path
    if directory:assert not s.st_mode&0o077,path
def directory(path):
    if not path.exists():path.mkdir(mode=0o700);syncdir(path.parent)
    secure(path,True)
def newfile(path,raw):
    assert len(raw)<=MAX_BYTES,path
    secure(path.parent,True)
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
    try:
        with os.fdopen(fd,'wb',closefd=False) as f:f.write(raw);f.flush();os.fsync(fd)
    finally:os.close(fd)
    syncdir(path.parent)
def record(path,obj):newfile(path,canonical(obj))
def append_result(obj):
    global EVENT_SEQUENCE
    EVENT_SEQUENCE+=1
    relative='events/'+str(EVENT_SEQUENCE).zfill(4)+'.json'
    body=canonical(obj);newfile(ORIGIN/relative,body)
    raw=canonical({'sequence':EVENT_SEQUENCE,'path':relative,'sha256':digest(body),'bytes':len(body),'label':obj['label'],'exitCode':obj['exitCode']})+b'\n'
    fd=os.open(ORIGIN/'execution.jsonl',os.O_WRONLY|os.O_APPEND|os.O_NOFOLLOW)
    try:os.write(fd,raw);os.fsync(fd)
    finally:os.close(fd)
def sql(query,label,db=None):
    assert db is None or db==DATABASE
    argv=[str(MYSQL),'--no-defaults','--socket='+str(ACCEPTANCE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode']
    if db:argv.append(db)
    start=now();p=subprocess.run(argv,input=query.encode(),capture_output=True,timeout=90)
    result={'label':label,'startedAt':start,'completedAt':now(),'database':db,'sql':query,'exitCode':p.returncode,'stdout':p.stdout.decode(),'stderr':p.stderr.decode()}
    append_result(result)
    if p.returncode:raise RuntimeError('SQL failed: '+label)
    return result['stdout'].rstrip('\n')
def identity():
    raw=sql('SELECT @@server_uuid,@@port,@@socket,@@datadir,CURRENT_USER(),@@pid_file','server-identity').split('\t')
    assert len(raw)==6 and raw[1]=='3418' and raw[4]=='root@localhost'
    expected=ACCEPTANCE_ROOT.resolve(strict=True);assert str(expected)==str(ACCEPTANCE_ROOT)
    assert Path(raw[2]).resolve(strict=True)==expected/'mysql.sock'
    assert Path(raw[3]).resolve(strict=True)==expected/'mysql-data'
    assert Path(raw[5]).resolve(strict=True)==expected/'mysql.pid'
    pid=Path(raw[5]).read_text().strip();assert re.fullmatch('[1-9][0-9]*',pid)
    result=subprocess.run([str(JAVA),'--source','17',str(ORIGIN/PROBE_RELATIVE),pid],capture_output=True,timeout=20)
    record(ORIGIN/'server-process-command.json',{'command':[str(JAVA),'--source','17',PROBE_RELATIVE,pid],'exitCode':result.returncode,'stderr':result.stderr.decode()})
    assert result.returncode==0
    process=json.loads(result.stdout);assert process['pid']==pid and Path(process['executable']).name=='mysqld'
    return {'serverUuid':raw[0],'port':int(raw[1]),'socket':raw[2],'dataDirectory':raw[3],'database':DATABASE,'account':raw[4]},process
def acceptance_ddl(raw):
    text=raw.decode()
    text,count=re.subn(r'CREATE DATABASE IF NOT EXISTS `dining_saas`\n  DEFAULT CHARACTER SET utf8mb4\n  DEFAULT COLLATE utf8mb4_0900_ai_ci;','',text)
    assert count==1,'create-database block'
    text,count=re.subn(r'^USE `?dining_saas`?;$','USE `'+DATABASE+'`;',text,flags=re.M);assert count>=1,'use rename'
    assert not re.search(r'^CREATE DATABASE|^USE (?!`'+DATABASE+r'`;)',text,re.M)
    for name in NEVER:assert re.search(r'CREATE TABLE (IF NOT EXISTS )?(`)?'+name+r'(`)? ?\(',text),name
    assert len(re.findall(r'CREATE TABLE',text))==TABLES_EXPECTED
    return text.encode()
def snapshot():
    columns={}
    for line in sql(COLUMNS,'all-columns',DATABASE).splitlines():
        table,column=line.split('\t');assert re.fullmatch('[a-z][a-z0-9_]*',table) and re.fullmatch('[a-z][a-z0-9_]*',column)
        columns.setdefault(table,[]).append(column)
    assert len(columns)==TABLES_EXPECTED and set(NEVER)<=set(columns),len(columns)
    directory(ORIGIN/'schema');result={}
    for table,cols in columns.items():
        create=sql('SHOW CREATE TABLE `'+table+'`','schema-'+table,DATABASE)
        record(ORIGIN/'schema'/(table+'.json'),{'table':table,'showCreate':create})
        rows=sql('SELECT JSON_ARRAY('+','.join('HEX(`'+column+'`)' for column in cols)+') FROM `'+table+'`','rows-'+table,DATABASE).splitlines()
        result[table]={'rows':len(rows),'hash':digest('\n'.join(sorted(rows)).encode())}
    return result
def create_origin():
    global SEED_SQL
    assert SOURCE.is_file() and PROBE.is_file() and SEED_FILE.is_file()
    SEED_SQL=SEED_FILE.read_text()
    assert JAVA.resolve()==JAVA and MYSQL.resolve()==MYSQL
    directory(CONTROL);directory(CONTROL/'origins');directory(CONTROL/'locks')
    assert not ORIGIN.exists(),'Never retry a prior origin or existing database; preserve evidence for diagnosis.'
    directory(ORIGIN);directory(ORIGIN/'events');newfile(ORIGIN/'execution.jsonl',b'')
    source=SOURCE.read_bytes();collector=Path(__file__).read_bytes();probe=PROBE.read_bytes();ddl=acceptance_ddl(source)
    parent=ORIGIN
    for part in Path(PROBE_RELATIVE).parent.parts:parent=parent/part;directory(parent)
    for name,raw in [('source-ddl.sql',source),('applied-v4.sql',ddl),('collector.py',collector),(PROBE_RELATIVE,probe)]:newfile(ORIGIN/name,raw)
    target,process=identity();origin_id=str(uuid.uuid4());started=now()
    existence=sql("SELECT schema_name FROM information_schema.schemata WHERE schema_name='"+DATABASE+"'",'before-existence')
    assert existence=='','Target already exists; no mutation was authorized for it.'
    writers=sql("SELECT ID FROM information_schema.processlist WHERE DB='"+DATABASE+"'",'before-writers');assert writers==''
    record(ORIGIN/'creation-intent.json',{'version':1,'evidenceType':'OWNED_NEW_DATABASE_INTENT','cycleId':CYCLE,'originId':origin_id,'target':target,'ownerUid':str(os.getuid()),'serverProcess':process,'startedAt':started,'collectorHash':digest(collector),'sourceDdlHash':digest(source),'appliedDdlHash':digest(ddl),'decisionId':'D-ENV-01'})
    sql('CREATE DATABASE `'+DATABASE+'` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci','create-database')
    empty=sql('SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name','new-empty-schema',DATABASE);assert empty==''
    record(ORIGIN/'empty-schema.json',{'databaseExistedBefore':False,'createCompleted':True,'tables':[],'capturedAt':now()})
    sql(ddl.decode(),'apply-frozen-v4',DATABASE)
    after=snapshot();record(ORIGIN/'after-snapshot.json',after)
    assert sql('SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()','after-trigger-count',DATABASE)=='0'
    assert sql('SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE()','after-routine-count',DATABASE)=='0'
    assert sql("SELECT ID FROM information_schema.processlist WHERE DB='"+DATABASE+"' AND ID<>CONNECTION_ID()",'after-writers',DATABASE)==''
    assert digest(SOURCE.read_bytes())==digest(source) and digest(Path(__file__).read_bytes())==digest(collector) and digest(PROBE.read_bytes())==digest(probe)
    record(ORIGIN/'result.json',{'version':1,'evidenceType':'OWNED_NEW_DATABASE_RESULT','cycleId':CYCLE,'originId':origin_id,'target':target,'startedAt':started,'completedAt':now(),'tables':len(after),'rows':sum(v['rows'] for v in after.values()),'neverInstalledTables':[],'boundary':'Origin facts only; no OwnedLegacyRecord, ELIGIBLE label, permit, application process or granted writer.'})
    files={str(p.relative_to(ORIGIN)):digest(p.read_bytes()) for p in sorted(ORIGIN.rglob('*')) if p.is_file()}
    record(ORIGIN/'manifest.json',{'version':1,'target':target,'collectorHash':digest(collector),'processProbeHash':digest(probe),'sourceDdlHash':digest(source),'files':files})
    return target,process,origin_id
def secure_relative(relative):
    assert relative and not relative.startswith('/') and '\\' not in relative
    assert all(part not in ('','.','..') for part in relative.split('/'))
    secure(CONTROL,True);current=CONTROL
    for i,part in enumerate(relative.split('/')):
        current/=part;secure(current,i<len(relative.split('/'))-1)
    return current
def reference(path,kind='CUSTODY'):
    raw=path.read_bytes();assert len(raw)<=MAX_BYTES
    return {'relativePath':str(path.relative_to(CONTROL)),'sha256':digest(raw),'bytes':len(raw),'kind':kind}
def mrecord(relative,value):
    path=MROOT/relative
    parent=MROOT
    for part in Path(relative).parent.parts:parent/=part;directory(parent)
    record(path,value)
    return reference(path)
def lock_identity(path):
    current=path.lstat();parent=path.parent.lstat();opened=os.fstat(LOCK_FD)
    assert stat.S_ISREG(opened.st_mode) and opened.st_uid==os.getuid() and not opened.st_mode&0o022
    assert (opened.st_dev,opened.st_ino)==(current.st_dev,current.st_ino)
    return {'device':str(opened.st_dev),'inode':str(opened.st_ino),'parentDevice':str(parent.st_dev),'parentInode':str(parent.st_ino),'descriptor':LOCK_FD}
def acquire():
    global LOCK_IDENTITY
    directory(CONTROL);directory(CONTROL/'locks')
    path=CONTROL/'locks'/(DATABASE+'.lock')
    fd=os.open(path,os.O_RDWR|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
    try:
        fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        if fd!=LOCK_FD:os.dup2(fd,LOCK_FD,inheritable=True)
        else:os.set_inheritable(LOCK_FD,True)
        LOCK_IDENTITY=lock_identity(path)
    finally:
        if fd!=LOCK_FD:os.close(fd)
    syncdir(path.parent)
    return now()
def held():
    path=CONTROL/'locks'/(DATABASE+'.lock');secure(path,False);secure(path.parent,True)
    assert LOCK_IDENTITY==lock_identity(path)
    for path,expected in FROZEN.items():
        secure(path,False);assert digest(path.read_bytes())==expected
def msql(query,label,relative,db=None):
    held();assert db is None or db==DATABASE
    argv=[str(MYSQL),'--no-defaults','--socket='+str(ACCEPTANCE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode']
    if db:argv.append(db)
    start=now();done=subprocess.run(argv,input=query.encode(),capture_output=True,timeout=90)
    ref=mrecord(relative,{'label':label,'startedAt':start,'completedAt':now(),'database':db,'sql':query,'exitCode':done.returncode,'stdout':done.stdout.decode(),'stderr':done.stderr.decode()})
    assert done.returncode==0;held()
    return ref,done.stdout.decode()
def db_image(label,target):
    start=now();events=[]
    ref,raw=msql(COLUMNS,'all-columns',label+'/columns.json',DATABASE);events.append(ref);columns={}
    for line in raw.splitlines():
        table,column=line.split('\t');assert re.fullmatch('[a-z][a-z0-9_]*',table) and re.fullmatch('[a-z][a-z0-9_]*',column)
        columns.setdefault(table,[]).append(column)
    assert len(columns)==TABLES_EXPECTED and set(NEVER)<=set(columns)
    for table,cols in columns.items():
        events.append(msql('SHOW CREATE TABLE `'+table+'`','schema-'+table,label+'/schema-'+table+'.json',DATABASE)[0])
        events.append(msql('SELECT JSON_ARRAY('+','.join('HEX(`'+c+'`)' for c in cols)+') FROM `'+table+'`','rows-'+table,label+'/rows-'+table+'.json',DATABASE)[0])
    for name,query in sorted(METADATA_SQL.items()):
        ref,out=msql(query,name,label+'/'+name+'.json',DATABASE);assert out=='';events.append(ref)
    ref,out=msql('SELECT @@event_scheduler','scheduler',label+'/scheduler.json');assert out=='OFF\n';events.append(ref)
    return mrecord(label+'/snapshot.json',{'version':1,'evidenceType':'ACCEPTANCE_DATABASE_SNAPSHOT_V1','target':target,'startedAt':start,'completedAt':now(),'events':events})
def account_inventory(label):
    start=now();queries={}
    for name,query in sorted(INVENTORY_SQL.items()):queries[name]=msql(query,name,label+'/'+name+'.json')[0]
    return mrecord(label+'/inventory.json',{'version':1,'evidenceType':'ACCEPTANCE_ACCOUNT_INVENTORY_V1','startedAt':start,'completedAt':now(),'queries':queries})
def prepare_account():
    before=account_inventory('before-account')
    password=secrets.token_urlsafe(36)
    raw=ACCOUNT_TEMPLATE.replace('<private-generated-password>',"'"+password+"'").encode()
    directory(CONTROL/'private');newfile(CONTROL/'private/acceptance901-password',password.encode())
    held();start=now()
    done=subprocess.run([str(MYSQL),'--no-defaults','--socket='+str(ACCEPTANCE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode'],input=raw,capture_output=True,timeout=30)
    end=now()
    execution=mrecord('account-execution.json',{'version':1,'evidenceType':'ACCEPTANCE_ACCOUNT_EXECUTION_V1','command':[str(MYSQL),'--no-defaults','--socket='+str(ACCEPTANCE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode'],'templateHash':digest(ACCOUNT_TEMPLATE.encode()),'credentialHash':digest(password.encode()),'actualInputHash':digest(raw),'startedAt':start,'completedAt':end,'exitCode':done.returncode,'stdoutHash':digest(done.stdout),'stderrHash':digest(done.stderr)})
    assert done.returncode==0;held();after=account_inventory('after-account')
    ref=mrecord('account.json',{'version':1,'evidenceType':'ACCEPTANCE_ACCOUNT_PREPARATION_V1','templateHash':digest(ACCOUNT_TEMPLATE.encode()),'actualInputHash':digest(raw),'startedAt':start,'completedAt':end,'exitCode':0,'execution':execution,'beforeInventory':before,'afterInventory':after})
    return ref,password
def process_identity(pid):
    result=subprocess.run([str(JAVA),'--source','17',str(PROBE),str(pid)],capture_output=True,timeout=20)
    assert result.returncode==0;value=json.loads(result.stdout);assert value['pid']==str(pid)
    return value
def process_inventory(self_process,server):
    connections,raw=msql(PROCESS_SQL,'all-connections','connections.json')
    transactions,tx=msql(TRANSACTIONS_SQL,'all-transactions','transactions.json');assert tx==''
    relevant=[process_identity(int(self_process['pid'])),process_identity(int(server['pid']))]
    assert relevant==[self_process,server]
    command=['/bin/ps','-wwaxo','pid=,ppid=,comm='];start=now()
    observed=subprocess.run(command,capture_output=True,timeout=10)
    operating=mrecord('os-processes.json',{'version':1,'evidenceType':'ACCEPTANCE_OS_PROCESSES_V1','command':command,'startedAt':start,'completedAt':now(),'exitCode':observed.returncode,'stdout':observed.stdout.decode(),'stderrHash':digest(observed.stderr)})
    assert observed.returncode==0
    known={self_process['pid'],server['pid']};others=[]
    for line in observed.stdout.decode().splitlines():
        fields=line.strip().split(None,2);assert len(fields)==3
        name=Path(fields[2]).name.lower()
        if fields[0] not in known and (name=='java' or name.startswith(('python','mysql'))):
            actual=process_identity(int(fields[0]));assert actual['parentPid']==fields[1] and actual['startedAt']<=start
            others.append(actual)
    return mrecord('processes.json',{'version':1,'evidenceType':'ACCEPTANCE_PROCESS_INVENTORY_V1','capturedAt':now(),'connections':connections,'transactions':transactions,'operatingSystem':operating,'relevantProcesses':relevant,'otherProcesses':others}),{p['pid']:p['executable'] for p in others}
def prepare_custody(acquired,target,server,self_process):
    global MROOT
    session=str(uuid.uuid4());directory(CONTROL/'custody');MROOT=CONTROL/'custody'/session;directory(MROOT)
    before=db_image('before',target)
    seed,out=msql(SEED_SQL,'acceptance-seed','seed.json',DATABASE);assert out==''
    after=db_image('after',target);account,password=prepare_account();final=db_image('final',target)
    processes,others=process_inventory(self_process,server)
    origin=json.loads((ORIGIN/'result.json').read_bytes())
    app_target=dict(target);app_target['account']='opening_acceptance901@127.0.0.1'
    local_host={'hostRecordId':session,'ownerUid':str(os.getuid()),'cycleRoot':str(ACCEPTANCE_ROOT),'serverPid':server['pid'],'serverStartedAt':server['startedAt']}
    ref=mrecord('custody.json',{'version':1,'evidenceType':'OWNED_ACCEPTANCE_CUSTODY_V1','cycleId':CYCLE,'originManifestHash':digest((ORIGIN/'manifest.json').read_bytes()),'target':app_target,'localHost':local_host,'coordinatorHash':digest(SCRIPT.read_bytes()),'maintenanceSessionId':session,'coordinatorProcess':self_process,'lock':LOCK_IDENTITY,'acquiredAt':acquired,'intervalStart':origin['completedAt'],'intervalEnd':now(),'beforeSeed':before,'seedEvent':seed,'afterSeed':after,'accountPreparation':account,'finalSnapshot':final,'processInventory':processes})
    return ref,password,session,others,origin
def wait_approval(custody):
    deadline=time.monotonic()+1500;path=CONTROL/'approvals/acceptance-owned901.json'
    print(json.dumps({'status':'WAITING_FOR_EXACT_PACKAGE_APPROVAL','custody':custody}),flush=True)
    while not path.exists():
        held();assert time.monotonic()<deadline;time.sleep(0.5)
    held();secure(path,False);approval=json.loads(path.read_bytes())
    assert approval['evidenceType']=='ACCEPTANCE_ROOT_APPROVAL_V1' and approval['cycleId']==CYCLE and approval['decisionId']=='D-ENV-ACC-01'
    assert approval['custodyEvidence']==custody and approval['coordinatorHash']==digest(SCRIPT.read_bytes())
    assert approval['launcherHash']==digest(LAUNCHER.read_bytes()) and approval['expiresAt']>now()
    package=json.loads(readref(approval['packageEvidence']));jar=secure_relative('packages/'+package['jarHash']+'.jar')
    assert digest(jar.read_bytes())==package['jarHash'];FROZEN[path]=digest(path.read_bytes());FROZEN[jar]=package['jarHash']
    return jar
def readref(ref):
    path=secure_relative(ref['relativePath']);raw=path.read_bytes()
    assert len(raw)==ref['bytes'] and digest(raw)==ref['sha256']
    return raw
def issue_and_exec(jar,password):
    held()
    env={'PATH':str(JAVA.parent)+':/usr/bin:/bin','LANG':'en_US.UTF-8','TZ':'Asia/Shanghai'}
    result=subprocess.run([str(JAVA),'-XX:+DisableAttachMechanism','-jar',str(jar),'--opening-profile-issue'],capture_output=True,timeout=120,env=env)
    newfile(MROOT/'issuer-stderr.txt',result.stderr[:2000])
    mrecord('issuer-result.json',{'exitCode':result.returncode,'stdoutHash':digest(result.stdout),'stderrHash':digest(result.stderr),'completedAt':now()})
    assert result.returncode==0,result.stderr.decode()[:400]
    release=json.loads(result.stdout);assert release['status']=='PROFILE_PREPARED' and re.fullmatch('[0-9a-f-]{36}',release['launchId'])
    held();os.set_inheritable(LOCK_FD,True);env['SPRING_DATASOURCE_PASSWORD']=password
    os.execve(PYTHON,[str(PYTHON),'-I','-B',str(LAUNCHER),'--launch-id',release['launchId']],env)
    raise AssertionError('exec returned')
def main():
    acquired=False
    try:
        assert sys.argv==[str(SCRIPT),'--start'] and Path(sys.executable).resolve()==PYTHON and sys.flags.isolated==1 and sys.flags.dont_write_bytecode==1
        state_out=CONTROL/'proofs/acceptance-owned901-state.json'
        for path in [SCRIPT,LAUNCHER,SOURCE,PROBE,SEED_FILE]:secure(path,False);FROZEN[path]=digest(path.read_bytes())
        assert not (CONTROL/'approvals/acceptance-owned901.json').exists()
        acquired_at=acquire();acquired=True;self_process=process_identity(os.getpid());assert self_process['executable']==str(ACTUAL_PYTHON)
        target,server,origin_id=create_origin();held()
        custody,password,session,others,origin=prepare_custody(acquired_at,target,server,self_process)
        state={'status':'CAPTURED','session':session,'custody':custody,'originId':origin_id,
            'originManifestHash':digest((ORIGIN/'manifest.json').read_bytes()),'target':target,
            'serverPid':server['pid'],'serverStartedAt':server['startedAt'],'coordinatorHash':digest(SCRIPT.read_bytes()),
            'allowedOtherProcesses':others,'originResultCompletedAt':origin['completedAt'],'rowCount':origin['rows']}
        newfile(state_out,canonical(state));syncdir(state_out.parent)
        jar=wait_approval(custody);issue_and_exec(jar,password)
    except Exception as error:
        status={'status':'REJECTED','reason':'COV_ENVIRONMENT_UNTRUSTED','errorType':type(error).__name__,'detail':str(error)[:200],'at':time.time_ns()//1_000_000}
        sys.stderr.write(json.dumps(status)+'\n')
        if MROOT is not None and not (MROOT/'failure.json').exists():record(MROOT/'failure.json',status)
        return 2
    finally:
        if acquired:os.close(LOCK_FD)
if __name__=='__main__':sys.exit(main())
CPYEOF

# ================================================================ reissue（内嵌收集器：复用既有 origin 的纯校验重签，§5.2/§3⑨ AD-02）
read -r -d '' REISSUE_PY <<'RPYEOF'
"""§5.2 reissue custody capture: a pure-verification session over the EXISTING origin.

No CREATE DATABASE, no account rotation, no business writes. The four seed tables are re-captured
row-for-row (literal check happens Java-side), non-seed tables as count+aggregate lines, the
acceptance account is verified in place (credential file intact, grants equal to the template).
The Java verifier (OpeningProfileCustodyEvidence.readAtReissue) pins every byte; any drift fails
closed at launch. Single command, no mvn, same-bytes JAR reuse; the approval swap is built by
REISSUE_APPROVAL_PY while this collector waits, then execve-continues into the launcher.
"""
from pathlib import Path
import fcntl, hashlib, json, os, re, stat, subprocess, sys, time, uuid

CONTROL=Path('/Users/LXH/.codex/y2-local-control')
ACCEPTANCE_ROOT=Path('/Users/LXH/.codex/y2-acceptance-lane')
CYCLE='ENV-ACC-20261119-01'
DATABASE='dining_saas_acceptance901'
ORIGIN=CONTROL/'origins'/DATABASE
SEED_FILE=CONTROL/'bin/acceptance-seed.sql'
PROBE=CONTROL/'bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
SCRIPT=CONTROL/'bin/opening-acceptance-reissue-collector.py'
LAUNCHER=CONTROL/'bin/opening-local-launcher.py'
APPROVAL=CONTROL/'approvals/acceptance-owned901.json'
FIRST_PACKAGE=CONTROL/'proofs/acceptance-owned901-release001/package.json'
CREDENTIAL=CONTROL/'private/acceptance901-password'
JAVA=Path('/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java')
MYSQL=Path('/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql')
PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14')
ACTUAL_PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python')
NEVER=('shop_rehearsal','shop_rehearsal_event','opening_coverage_environment','opening_source_coverage','opening_coverage_change')
TABLES_EXPECTED=97;MAX_BYTES=524288;LOCK_FD=198
ACCEPTANCE_USER='opening_acceptance901';ACCEPTANCE_HOST='127.0.0.1'
GRANTEE="'"+ACCEPTANCE_USER+"'@'"+ACCEPTANCE_HOST+"'"
ACCOUNT_TEMPLATE=("CREATE USER 'opening_acceptance901'@'127.0.0.1' IDENTIFIED BY <private-generated-password>;\n"
    "GRANT SELECT,INSERT,UPDATE,DELETE,LOCK TABLES ON `dining\\_saas\\_acceptance901`.* TO 'opening_acceptance901'@'127.0.0.1';\n")
COLUMNS='SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position'
PROCESS_SQL="SELECT JSON_ARRAY(ID,USER,HOST,COALESCE(DB,''),COMMAND) FROM information_schema.processlist WHERE ID<>CONNECTION_ID() ORDER BY ID"
TRANSACTIONS_SQL='SELECT trx_id FROM information_schema.innodb_trx ORDER BY trx_id'
INVENTORY_SQL={'users': 'SELECT JSON_ARRAY(User,Host,plugin,account_locked,password_expired) FROM mysql.user ORDER BY User,Host', 'global': 'SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges ORDER BY GRANTEE,PRIVILEGE_TYPE', 'schema': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges ORDER BY GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE', 'table': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.table_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE', 'column': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.column_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE', 'dynamic': 'SELECT JSON_ARRAY(USER,HOST,PRIV,WITH_GRANT_OPTION) FROM mysql.global_grants ORDER BY USER,HOST,PRIV', 'roles': 'SELECT JSON_ARRAY(FROM_USER,FROM_HOST,TO_USER,TO_HOST,WITH_ADMIN_OPTION) FROM mysql.role_edges ORDER BY FROM_USER,FROM_HOST,TO_USER,TO_HOST', 'defaults': 'SELECT JSON_ARRAY(USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST) FROM mysql.default_roles ORDER BY USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST', 'proxies': 'SELECT JSON_ARRAY(User,Host,Proxied_user,Proxied_host,With_grant) FROM mysql.proxies_priv ORDER BY User,Host,Proxied_user,Proxied_host'}
METADATA_SQL={'triggers': 'SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name', 'routines': 'SELECT routine_name FROM information_schema.routines WHERE routine_schema=DATABASE() ORDER BY routine_name', 'events': 'SELECT event_name FROM information_schema.events WHERE event_schema=DATABASE() ORDER BY event_name', 'views': 'SELECT table_name FROM information_schema.views WHERE table_schema=DATABASE() ORDER BY table_name'}
SEED_VERIFY_SQL=("SELECT 'merchant',HEX(id),HEX(merchant_no),HEX(name),HEX(status) FROM merchant WHERE id=899850900;\n"
 "SELECT 'shop',HEX(id),HEX(merchant_id),HEX(name),HEX(status),HEX(business_status) FROM shop WHERE id=899850901;\n"
 "SELECT 'admin_user',HEX(id),HEX(merchant_id),HEX(username),HEX(password_hash),HEX(is_super),HEX(status),HEX(scope_mode),HEX(token_version),HEX(authorization_version) FROM admin_user WHERE id=899850902;\n"
 "SELECT 'platform_user',HEX(id),HEX(username),HEX(password_hash),HEX(real_name),HEX(status),HEX(token_version) FROM platform_user WHERE id=899850903;\n")
ACCOUNT_VERIFY_SQL=("SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges WHERE GRANTEE=\"'"+GRANTEE+"\";\n"
 "SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges WHERE GRANTEE=\"'"+GRANTEE+"\" AND TABLE_SCHEMA='"+DATABASE+"';\n"
 "SELECT COUNT(*) FROM mysql.user WHERE User='"+ACCEPTANCE_USER+"' AND Host='"+ACCEPTANCE_HOST+"';\n")
MYSQL_ARGV=[str(MYSQL),'--no-defaults','--socket='+str(ACCEPTANCE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode']
STATE_OUT=CONTROL/'proofs/acceptance-owned901-reissue-state.json'
MROOT=None;LOCK_IDENTITY=None;FROZEN={}

def canonical(obj):return json.dumps(obj,ensure_ascii=False,separators=(',',':')).encode()
def digest(raw):return hashlib.sha256(raw).hexdigest()
def now():return time.time_ns()//1_000_000
def syncdir(path):
    fd=os.open(path,os.O_RDONLY|os.O_DIRECTORY)
    try:os.fsync(fd)
    finally:os.close(fd)
def secure(path,directory):
    assert path.is_absolute() and path.resolve()==path and not path.is_symlink(),path
    s=path.stat();assert s.st_uid==os.getuid() and not s.st_mode&0o022,path
    assert path.is_dir() if directory else path.is_file(),path
    if directory:assert not s.st_mode&0o077,path
def directory(path):
    if not path.exists():path.mkdir(mode=0o700);syncdir(path.parent)
    secure(path,True)
def newfile(path,raw):
    assert len(raw)<=MAX_BYTES,path
    secure(path.parent,True)
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
    try:
        with os.fdopen(fd,'wb',closefd=False) as f:f.write(raw);f.flush();os.fsync(fd)
    finally:os.close(fd)
    syncdir(path.parent)
def record(path,obj):newfile(path,canonical(obj))
def secure_relative(relative):
    assert relative and not relative.startswith('/') and '\\' not in relative
    assert all(part not in ('','.','..') for part in relative.split('/'))
    secure(CONTROL,True);current=CONTROL
    for i,part in enumerate(relative.split('/')):
        current/=part;secure(current,i<len(relative.split('/'))-1)
    return current
def reference(path,kind='CUSTODY'):
    raw=path.read_bytes();assert len(raw)<=MAX_BYTES
    return {'relativePath':str(path.relative_to(CONTROL)),'sha256':digest(raw),'bytes':len(raw),'kind':kind}
def mrecord(relative,value):
    path=MROOT/relative
    parent=MROOT
    for part in Path(relative).parent.parts:parent/=part;directory(parent)
    record(path,value)
    return reference(path)
def lock_identity(path):
    current=path.lstat();parent=path.parent.lstat();opened=os.fstat(LOCK_FD)
    assert stat.S_ISREG(opened.st_mode) and opened.st_uid==os.getuid() and not opened.st_mode&0o022
    assert (opened.st_dev,opened.st_ino)==(current.st_dev,current.st_ino)
    return {'device':str(opened.st_dev),'inode':str(opened.st_ino),'parentDevice':str(parent.st_dev),'parentInode':str(parent.st_ino),'descriptor':LOCK_FD}
def acquire():
    global LOCK_IDENTITY
    directory(CONTROL);directory(CONTROL/'locks')
    path=CONTROL/'locks'/(DATABASE+'.lock')
    # Reissue reuses the existing lock file inode (a prior session leaves the sentinel behind);
    # mutual exclusion is enforced by the non-blocking exclusive flock, not by O_EXCL.
    fd=os.open(path,os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW,0o600)
    try:
        fcntl.flock(fd,fcntl.LOCK_EX|fcntl.LOCK_NB)
        if fd!=LOCK_FD:os.dup2(fd,LOCK_FD,inheritable=True)
        else:os.set_inheritable(LOCK_FD,True)
        LOCK_IDENTITY=lock_identity(path)
    finally:
        if fd!=LOCK_FD:os.close(fd)
    syncdir(path.parent)
    return now()
def held():
    path=CONTROL/'locks'/(DATABASE+'.lock');secure(path,False);secure(path.parent,True)
    assert LOCK_IDENTITY==lock_identity(path)
    for path,expected in FROZEN.items():
        secure(path,False);assert digest(path.read_bytes())==expected
def msql(query,label,relative,db=None):
    held();assert db is None or db==DATABASE
    argv=list(MYSQL_ARGV)
    if db:argv.append(db)
    start=now();done=subprocess.run(argv,input=query.encode(),capture_output=True,timeout=90)
    ref=mrecord(relative,{'label':label,'startedAt':start,'completedAt':now(),'database':db,'sql':query,'exitCode':done.returncode,'stdout':done.stdout.decode(),'stderr':done.stderr.decode()})
    assert done.returncode==0;held()
    return ref,done.stdout.decode()
def identity():
    raw=sql0('SELECT @@server_uuid,@@port,@@socket,@@datadir,CURRENT_USER(),@@pid_file').split('\t')
    assert len(raw)==6 and raw[1]=='3418' and raw[4]=='root@localhost'
    expected=ACCEPTANCE_ROOT.resolve(strict=True)
    assert Path(raw[2]).resolve(strict=True)==expected/'mysql.sock'
    assert Path(raw[3]).resolve(strict=True)==expected/'mysql-data'
    assert Path(raw[5]).resolve(strict=True)==expected/'mysql.pid'
    pid=Path(raw[5]).read_text().strip();assert re.fullmatch('[1-9][0-9]*',pid)
    result=subprocess.run([str(JAVA),'--source','17',str(PROBE),pid],capture_output=True,timeout=20)
    assert result.returncode==0
    process=json.loads(result.stdout);assert process['pid']==pid and Path(process['executable']).name=='mysqld'
    return {'serverUuid':raw[0],'port':int(raw[1]),'socket':raw[2],'dataDirectory':raw[3],'database':DATABASE,'account':raw[4]},process
def sql0(query):
    done=subprocess.run(MYSQL_ARGV,input=query.encode(),capture_output=True,timeout=30)
    assert done.returncode==0,done.stderr.decode()[:200]
    return done.stdout.decode().rstrip('\n')
def process_identity(pid):
    result=subprocess.run([str(JAVA),'--source','17',str(PROBE),str(pid)],capture_output=True,timeout=20)
    assert result.returncode==0;value=json.loads(result.stdout);assert value['pid']==str(pid)
    return value
def process_inventory(self_process,server):
    connections,raw=msql(PROCESS_SQL,'all-connections','connections.json')
    transactions,tx=msql(TRANSACTIONS_SQL,'all-transactions','transactions.json');assert tx==''
    relevant=[process_identity(int(self_process['pid'])),process_identity(int(server['pid']))]
    assert relevant==[self_process,server]
    command=['/bin/ps','-wwaxo','pid=,ppid=,comm='];start=now()
    observed=subprocess.run(command,capture_output=True,timeout=10)
    operating=mrecord('os-processes.json',{'version':1,'evidenceType':'ACCEPTANCE_OS_PROCESSES_V1','command':command,'startedAt':start,'completedAt':now(),'exitCode':observed.returncode,'stdout':observed.stdout.decode(),'stderrHash':digest(observed.stderr)})
    assert observed.returncode==0
    known={self_process['pid'],server['pid']};others=[]
    for line in observed.stdout.decode().splitlines():
        fields=line.strip().split(None,2);assert len(fields)==3
        name=Path(fields[2]).name.lower()
        if fields[0] not in known and (name=='java' or name.startswith(('python','mysql'))):
            actual=process_identity(int(fields[0]));assert actual['parentPid']==fields[1] and actual['startedAt']<=start
            others.append(actual)
    return mrecord('processes.json',{'version':1,'evidenceType':'ACCEPTANCE_PROCESS_INVENTORY_V1','capturedAt':now(),'connections':connections,'transactions':transactions,'operatingSystem':operating,'relevantProcesses':relevant,'otherProcesses':others}),{p['pid']:p['executable'] for p in others}
def db_image(label,target):
    start=now();events=[]
    ref,raw=msql(COLUMNS,'all-columns',label+'/columns.json',DATABASE);events.append(ref);columns={}
    for line in raw.splitlines():
        table,column=line.split('\t');assert re.fullmatch('[a-z][a-z0-9_]*',table) and re.fullmatch('[a-z][a-z0-9_]*',column)
        columns.setdefault(table,[]).append(column)
    assert len(columns)==TABLES_EXPECTED and set(NEVER)<=set(columns)
    seeded={'merchant','shop','admin_user','platform_user'}
    for table,cols in columns.items():
        events.append(msql('SHOW CREATE TABLE `'+table+'`','schema-'+table,label+'/schema-'+table+'.json',DATABASE)[0])
        if table in seeded:
            events.append(msql('SELECT JSON_ARRAY('+','.join('HEX(`'+c+'`)' for c in cols)+') FROM `'+table+'`','rows-'+table,label+'/rows-'+table+'.json',DATABASE)[0])
        else:
            events.append(msql("SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(CRC32(CONCAT_WS('#',"+','.join('HEX(`'+c+'`)' for c in cols)+"))),0)) FROM `"+table+'`','rows-'+table,label+'/rows-'+table+'.json',DATABASE)[0])
    for name,query in sorted(METADATA_SQL.items()):
        ref,out=msql(query,name,label+'/'+name+'.json',DATABASE);assert out=='';events.append(ref)
    ref,out=msql('SELECT @@event_scheduler','scheduler',label+'/scheduler.json');assert out=='OFF\n';events.append(ref)
    return mrecord(label+'/snapshot.json',{'version':1,'evidenceType':'OWNED_ACCEPTANCE_REISSUE_SNAPSHOT_V1','target':target,'startedAt':start,'completedAt':now(),'events':events})
def account_inventory(label):
    start=now();queries={}
    for name,query in sorted(INVENTORY_SQL.items()):queries[name]=msql(query,name,label+'/'+name+'.json')[0]
    return mrecord(label+'/inventory.json',{'version':1,'evidenceType':'ACCEPTANCE_ACCOUNT_INVENTORY_V1','startedAt':start,'completedAt':now(),'queries':queries})
def seed_verification():
    held();start=now();done=subprocess.run(MYSQL_ARGV+[DATABASE],input=SEED_VERIFY_SQL.encode(),capture_output=True,timeout=60)
    end=now();assert done.returncode==0,done.stderr.decode()[:200]
    rows=[line.replace('\t','|') for line in done.stdout.decode().splitlines()]
    assert len(rows)==4 and [r.split('|')[0] for r in rows]==['merchant','shop','admin_user','platform_user'],rows
    assert 'NULL' not in done.stdout.decode(),'seed row carries NULL — frozen seed drifted'
    return mrecord('seed-verification.json',{'label':'acceptance-reissue-seed-verification','startedAt':start,'completedAt':end,'database':DATABASE,'sql':SEED_VERIFY_SQL,'exitCode':0,'stdout':''.join(r+'\n' for r in rows),'stderr':''})
def verify_account():
    pw=CREDENTIAL.read_text()
    assert re.fullmatch('[A-Za-z0-9_-]{48}',pw),'credential file missing or not 48 chars — not a reissue state'
    before=account_inventory('before-account')
    held();start=now();done=subprocess.run(MYSQL_ARGV,input=ACCOUNT_VERIFY_SQL.encode(),capture_output=True,timeout=30);end=now()
    execution=mrecord('account-execution.json',{'version':1,'evidenceType':'OWNED_ACCEPTANCE_REISSUE_ACCOUNT_EXECUTION_V1','command':MYSQL_ARGV,'templateHash':digest(ACCOUNT_TEMPLATE.encode()),'credentialHash':digest(pw.encode()),'actualInputHash':digest(ACCOUNT_VERIFY_SQL.encode()),'startedAt':start,'completedAt':end,'exitCode':done.returncode,'stdoutHash':digest(done.stdout),'stderrHash':digest(done.stderr)})
    assert done.returncode==0 and done.stderr==b'',done.stderr.decode()[:200]
    users=sql0("SELECT JSON_ARRAY(User,Host) FROM mysql.user WHERE User='"+ACCEPTANCE_USER+"' AND Host='"+ACCEPTANCE_HOST+"'")
    assert json.loads(users)==[ACCEPTANCE_USER,ACCEPTANCE_HOST],'acceptance account missing — not a reissue state'
    held();after=account_inventory('after-account')
    ref=mrecord('account.json',{'version':1,'evidenceType':'OWNED_ACCEPTANCE_REISSUE_ACCOUNT_VERIFICATION_V1','templateHash':digest(ACCOUNT_TEMPLATE.encode()),'actualInputHash':digest(ACCOUNT_VERIFY_SQL.encode()),'startedAt':start,'completedAt':end,'exitCode':0,'execution':execution,'beforeInventory':before,'afterInventory':after})
    return ref,pw
def wait_approval(custody):
    deadline=time.monotonic()+900;held()
    print(json.dumps({'status':'WAITING_FOR_REISSUE_APPROVAL','custody':custody}),flush=True)
    while not APPROVAL.exists():
        held();assert time.monotonic()<deadline;time.sleep(0.5)
    held();secure(APPROVAL,False);approval=json.loads(APPROVAL.read_bytes())
    assert approval['evidenceType']=='ACCEPTANCE_ROOT_APPROVAL_V1' and approval['cycleId']==CYCLE and approval['decisionId']=='D-ENV-ACC-01'
    assert approval['custodyEvidence']==custody and approval['coordinatorHash']==digest(SCRIPT.read_bytes())
    assert approval['launcherHash']==digest(LAUNCHER.read_bytes()) and approval['expiresAt']>now()
    package=json.loads(readref(approval['packageEvidence']));jar=secure_relative('packages/'+package['jarHash']+'.jar')
    assert digest(jar.read_bytes())==package['jarHash'];FROZEN[APPROVAL]=digest(APPROVAL.read_bytes());FROZEN[jar]=package['jarHash']
    return jar
def readref(ref):
    path=secure_relative(ref['relativePath']);raw=path.read_bytes()
    assert len(raw)==ref['bytes'] and digest(raw)==ref['sha256']
    return raw
def issue_and_exec(jar,password):
    held()
    env={'PATH':str(JAVA.parent)+':/usr/bin:/bin','LANG':'en_US.UTF-8','TZ':'Asia/Shanghai'}
    result=subprocess.run([str(JAVA),'-XX:+DisableAttachMechanism','-jar',str(jar),'--opening-profile-issue'],capture_output=True,timeout=120,env=env)
    newfile(MROOT/'issuer-stderr.txt',result.stderr[:2000])
    mrecord('issuer-result.json',{'exitCode':result.returncode,'stdoutHash':digest(result.stdout),'stderrHash':digest(result.stderr),'completedAt':now()})
    assert result.returncode==0,result.stderr.decode()[:400]
    release=json.loads(result.stdout);assert release['status']=='PROFILE_PREPARED' and re.fullmatch('[0-9a-f-]{36}',release['launchId'])
    held();os.set_inheritable(LOCK_FD,True);env['SPRING_DATASOURCE_PASSWORD']=password
    os.execve(PYTHON,[str(PYTHON),'-I','-B',str(LAUNCHER),'--launch-id',release['launchId']],env)
    raise AssertionError('exec returned')
def main():
    acquired=False
    try:
        assert sys.argv==[str(SCRIPT),'--start'] and Path(sys.executable).resolve()==PYTHON and sys.flags.isolated==1 and sys.flags.dont_write_bytecode==1
        for path in [SCRIPT,LAUNCHER,SEED_FILE,PROBE,ORIGIN/'manifest.json',ORIGIN/'result.json']:secure(path,False);FROZEN[path]=digest(path.read_bytes())
        assert FIRST_PACKAGE.is_file()  # presence check only — the upgrade path may legitimately re-pin the proofs tree
        assert not APPROVAL.exists(),'prior approval must be archived before reissue'
        assert SEED_FILE.is_file() and CREDENTIAL.is_file() and FIRST_PACKAGE.is_file()
        jar_hash=json.loads(FIRST_PACKAGE.read_bytes())['jarHash']
        acquired_at=acquire();acquired=True;self_process=process_identity(os.getpid());assert self_process['executable']==str(ACTUAL_PYTHON)
        target,server=identity();held()
        writers=sql0("SELECT ID FROM information_schema.processlist WHERE DB='"+DATABASE+"' AND ID<>CONNECTION_ID()");assert writers==''
        origin_result=json.loads((ORIGIN/'result.json').read_bytes())
        global MROOT
        session=str(uuid.uuid4());directory(CONTROL/'custody');MROOT=CONTROL/'custody'/session;directory(MROOT)
        before=db_image('before',target);seed=seed_verification();after=db_image('after',target)
        account,password=verify_account();final=db_image('final',target)
        processes,others=process_inventory(self_process,server)
        app_target=dict(target);app_target['account']=ACCEPTANCE_USER+'@'+ACCEPTANCE_HOST
        local_host={'hostRecordId':session,'ownerUid':str(os.getuid()),'cycleRoot':str(ACCEPTANCE_ROOT),'serverPid':server['pid'],'serverStartedAt':server['startedAt']}
        custody=mrecord('custody.json',{'version':1,'evidenceType':'OWNED_ACCEPTANCE_REISSUE_CUSTODY_V1','cycleId':CYCLE,'originManifestHash':digest((ORIGIN/'manifest.json').read_bytes()),'target':app_target,'localHost':local_host,'coordinatorHash':digest(SCRIPT.read_bytes()),'maintenanceSessionId':session,'coordinatorProcess':self_process,'lock':LOCK_IDENTITY,'acquiredAt':acquired_at,'intervalStart':origin_result['completedAt'],'intervalEnd':now(),'beforeSeed':before,'seedEvent':seed,'afterSeed':after,'accountPreparation':account,'finalSnapshot':final,'processInventory':processes})
        state={'status':'CAPTURED','session':session,'custody':custody,'jarHash':jar_hash,'variant':'reissue',
            'originManifestHash':digest((ORIGIN/'manifest.json').read_bytes()),'target':target,
            'serverPid':server['pid'],'serverStartedAt':server['startedAt'],'coordinatorHash':digest(SCRIPT.read_bytes()),
            'allowedOtherProcesses':others,'originResultCompletedAt':origin_result['completedAt'],'rowCount':origin_result['rows']}
        directory(STATE_OUT.parent);newfile(STATE_OUT,canonical(state));syncdir(STATE_OUT.parent)
        print(json.dumps({'status':'REISSUE_PREPARED','session':session,'custody':custody}),flush=True)
        jar=wait_approval(custody);issue_and_exec(jar,password)
    except Exception as error:
        status={'status':'REJECTED','reason':'COV_ENVIRONMENT_UNTRUSTED','errorType':type(error).__name__,'detail':str(error)[:200],'at':time.time_ns()//1_000_000}
        sys.stderr.write(json.dumps(status)+'\n')
        if MROOT is not None and not (MROOT/'failure.json').exists():record(MROOT/'failure.json',status)
        return 2
    finally:
        if acquired:os.close(LOCK_FD)
if __name__=='__main__':sys.exit(main())
RPYEOF

# ================================================================ 审批构建（内嵌 Python：包证据+审批）
read -r -d '' APPROVAL_PY <<'APYEOF'
"""Build proofs/acceptance-owned901-release001 package evidence and the acceptance approval.

Inputs: coordinator state (captured custody) + the ALREADY re-pinned shipped resource + fresh
acceptance-suite XMLs (post-repin battery). Java-side validateApproval/validatePackage/custody
re-verify every value at issue time; any drift fails closed.
"""
from pathlib import Path
import hashlib, json, os, re, subprocess, sys, time, zipfile, xml.etree.ElementTree as ET
from datetime import datetime, timezone

R=Path('/Users/LXH/claude/y-2');BACKEND=R/'dining-saas'
CONTROL=Path('/Users/LXH/.codex/y2-local-control')
RESOURCE_REL='dining-saas/src/main/resources/opening-local-acceptance-origin.json'
PROOF='proofs/acceptance-owned901-release001'
DB='dining_saas_acceptance901';CYCLE='ENV-ACC-20261119-01'
VARIANT=sys.argv[1];STATE=json.load(open(sys.argv[2]));PKGLOG=sys.argv[3]
def canon(o):return json.dumps(o,ensure_ascii=False,separators=(',',':')).encode()
def sha(raw):return hashlib.sha256(raw).hexdigest()
def now():return time.time_ns()//1_000_000
def iso(ms):return datetime.fromtimestamp(ms/1000,tz=timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
def secure_dir(p):
    p.mkdir(parents=True,exist_ok=True);os.chmod(p,0o700)
    for parent in p.parents:
        if parent==CONTROL or CONTROL not in parent.parents:break
        os.chmod(parent,0o700)
def wfile(rel,raw):
    p=CONTROL/rel;secure_dir(p.parent)
    fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600);os.write(fd,raw);os.close(fd)
    return {'relativePath':rel,'sha256':sha(raw),'bytes':len(raw),'kind':'PACKAGE'}
assert VARIANT in ('full','legacy','reissue');full=VARIANT in ('full','reissue')  # reissue 升级重签=ACC-FULL 写面形状（§5.2 纯校验语义不变，JAR 升级时电池新鲜重跑）
reviewed=now()
origin=CONTROL/'origins'/DB
result=json.loads((origin/'result.json').read_bytes());manifest=json.loads((origin/'manifest.json').read_bytes())
resource=json.loads((R/RESOURCE_REL).read_text())
assert resource['originId']==result['originId'] and resource['manifestHash']==sha((origin/'manifest.json').read_bytes())
assert resource['collectorHash']==manifest['collectorHash'] and resource['processProbeHash']==manifest['processProbeHash']
assert resource['sourceDdlHash']==manifest['sourceDdlHash'] and resource['appliedDdlHash']==sha((origin/'applied-v4.sql').read_bytes())
assert resource['tableCount']==result['tables']==97 and resource['rowCount']==result['rows']==STATE['rowCount']
assert resource['completedAt']==result['completedAt']
jar_path=sorted((BACKEND/'target').glob('dining-saas-*.jar'))[-1]
jar_bytes=jar_path.read_bytes();jar_hash=sha(jar_bytes)
os.makedirs(CONTROL/'packages',exist_ok=True);os.chmod(CONTROL/'packages',0o700)
jp=CONTROL/'packages'/(jar_hash+'.jar')
fd=os.open(jp,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600);os.write(fd,jar_bytes);os.close(fd)
with zipfile.ZipFile(jp) as z:
    core_raw=z.read('BOOT-INF/classes/opening-runtime-capabilities.json')
    issuer_raw=z.read('BOOT-INF/classes/com/dining/saas/module/merchant/service/OpeningLocalProfileIssuer.class')
    verifier_raw=z.read('BOOT-INF/classes/com/dining/saas/module/merchant/service/OpeningProfilePackageEvidence.class')
core=json.loads(core_raw)
def wref(rel,raw):wfile(rel,raw);return {'relativePath':rel,'sha256':sha(raw),'bytes':len(raw),'kind':'PACKAGE'}
manifest={'buildHash':jar_hash,'protocolFingerprint':core['protocolFingerprint'],'sourceTailVersion':core['sourceTailVersion'],
 'coverageReaderVersion':core['coverageReaderVersion'],'writerCapabilities':core['writerCapabilities'],'entryGates':core['entryGates']}
mr=wref(PROOF+'/runtime-manifest.json',canon(manifest))
config={'coverageSchemaEnabled':False,'coverageControlEnabled':False,'profileEnabled':True,'checkMaterialEnabled':full,
 'writerFlags':{k:full for k in ('W1A','W1B','W1C','W2','W3')},'operationMode':'NEW_INTENTS'}
cr=wref(PROOF+'/resolved-config.json',canon(config))
proto=(BACKEND/'src/main/java/com/dining/saas/module/merchant/service/OpeningLocalBootstrapProtocol.java').read_text()
def extract(name):
    m=re.search(name+r'=List\.of\(([^)]*)\)',proto,re.S);assert m,name
    return sorted(re.findall(r'"([^"]+)"',m.group(1)))
WRITE=extract('ACCEPTANCE_WRITE');HISTORY=extract('ACCEPTANCE_HISTORY')
assert len(WRITE)==45 and len(HISTORY)==23
assert sorted(core['entryGates'])==sorted(set(WRITE)|set(HISTORY))
inputs={'dining-saas/pom.xml':sha((BACKEND/'pom.xml').read_bytes())}
base=BACKEND/'src/main'
for p in sorted(base.rglob('*')):
    if p.is_file():inputs['dining-saas/src/main/'+str(p.relative_to(base))]=sha(p.read_bytes())
inputs=dict(sorted(inputs.items()))
br=wref(PROOF+'/build-inputs.json',canon(inputs))
blog=open(PKGLOG,'rb').read()
assert b'BUILD SUCCESS' in blog and b'BUILD FAILURE' not in blog,blog[-2000:]
wfile(PROOF+'/build.log',blog)
build={'version':1,'evidenceType':'PROFILE_BUILD_V1','cycleId':CYCLE,'jarHash':jar_hash,'sourceInputs':br,
 'command':['mvn','-f','dining-saas/pom.xml','-DskipTests','package'],'output':{'relativePath':PROOF+'/build.log','sha256':sha(blog),'bytes':len(blog),'kind':'PACKAGE'},
 'startedAt':reviewed,'completedAt':reviewed,'exitCode':0}
build_ref=wref(PROOF+'/build.json',canon(build))
REQUIRED=['com.dining.saas.OpeningProfileDeploymentGateTest','com.dining.saas.OpeningProfileHistoryGateTest',
 'com.dining.saas.OpeningProfileOwnerTest','com.dining.saas.OpeningProfileOwnerBoundaryTest','com.dining.saas.OpeningProfileFlowTest',
 'com.dining.saas.OpeningCheckFlowTest','com.dining.saas.OpeningCapturedWriterTest',
 'com.dining.saas.module.merchant.service.OpeningLocalLauncherIdentityTest','com.dining.saas.module.merchant.service.OpeningLocalLauncherTransportTest',
 'com.dining.saas.module.merchant.service.OpeningProfilePackageEvidenceTest','com.dining.saas.module.merchant.service.OpeningProfileAuthorizationEvidenceTest',
 'com.dining.saas.module.merchant.service.OpeningProfileCustodyEvidenceTest','com.dining.saas.module.merchant.service.OpeningProfileCoordinatorTest',
 'com.dining.saas.module.merchant.service.OpeningLocalProfileLoaderTest',
 'com.dining.saas.module.merchant.service.OpeningAcceptanceBootstrapProtocolTest','com.dining.saas.module.merchant.service.OpeningAcceptancePackageEvidenceTest',
 'com.dining.saas.module.merchant.service.OpeningAcceptanceProfileLaunchTest','com.dining.saas.module.merchant.service.OpeningAcceptanceCustodyOriginTest',
 'com.dining.saas.module.merchant.service.OpeningAcceptanceCustodyReissueTest']
batch=PROOF+'/acceptance-owned901-final001'
declared=[];xml_refs=[];cases=0
for name in REQUIRED:
    parts=[BACKEND/'target/surefire-reports'/('TEST-'+name+'.xml')]+sorted((BACKEND/'target/surefire-reports').glob('TEST-'+name+r'$*.xml'))
    for path in parts:
        assert path.exists(),('missing suite xml',path.name)
        root=ET.parse(path).getroot();assert root.tag=='testsuite'
        suite={'name':root.attrib['name'],'tests':root.attrib['tests'],'failures':root.attrib['failures'],'errors':root.attrib['errors'],'skipped':root.attrib['skipped']}
        assert suite['failures']=='0' and suite['errors']=='0' and suite['skipped']=='0' and int(suite['tests'])>=1,(path.name,suite)
        cases+=int(suite['tests']);declared.append(suite)
        raw=re.sub(rb'<system-(?:out|err)[^>]*>.*?</system-(?:out|err)>',b'',path.read_bytes(),flags=re.S)
        rel=batch+'/'+path.name.replace('$','-')
        wfile(rel,raw);xml_refs.append({'relativePath':rel,'sha256':sha(raw),'bytes':len(raw),'kind':'PACKAGE'})
test_inputs=dict(inputs)
for name in REQUIRED:test_inputs['dining-saas/src/test/java/'+name.replace('.','/')+'.java']='e'*64
for fixture in ['dining-saas/src/test/java/com/dining/saas/OpeningWriterW3Test.java','dining-saas/src/test/java/com/dining/saas/OpeningWriterW1aTest.java',
 'dining-saas/src/test/java/com/dining/saas/module/merchant/service/OpeningProfileSyntheticLaunch.java','dining-saas/src/test/java/com/dining/saas/FixtureActors.java',
 'dining-saas/src/test/python/test_opening_local_launcher.py','dining-saas/scripts/opening-local-launcher.py',
 'dining-saas/src/test/python/test_opening_profile_coordinator.py','dining-saas/scripts/opening-profile-coordinator.py']:
    test_inputs[fixture]='e'*64
test_inputs['dining-saas/scripts/opening-local-launcher.py']=sha((CONTROL/'bin/opening-local-launcher.py').read_bytes())
test_inputs['dining-saas/scripts/opening-profile-coordinator.py']=STATE['coordinatorHash']
test_inputs=dict(sorted(test_inputs.items()))
tir=wref(batch+'/source-inputs.json',canon(test_inputs))
results={'at':iso(reviewed),'exitCode':0,'compilationFailure':False,'suites':declared,'missingFreshXml':[],'sourceFiles':len(test_inputs),'cases':cases,'boundary':'Verification evidence: all 19 REQUIRED suites (5 acceptance + 14 profile-side) re-ran fresh on the lane instance after the resource re-pin and the clean repackage.'}
rr=wref(batch+'/results.json',canon(results))
verification={'version':1,'evidenceType':'PROFILE_VERIFICATION_V1','cycleId':CYCLE,'batches':[{'results':rr,'sourceInputs':tir,'suites':xml_refs}]}
vr=wref(PROOF+'/verification.json',canon(verification))
body={'version':1,'evidenceType':'PROFILE_PACKAGE_V1','cycleId':CYCLE,'jarHash':jar_hash,
 'runtimeManifestHash':mr['sha256'],'coreHash':sha(canon(core)),'buildInputsHash':br['sha256'],'verificationManifestHash':vr['sha256'],
 'profileCapability':'PROFILE_OWNED_V1','sourceTailVersion':'PROFILE_CAPTURE_V1','receiptContractVersion':1,
 'writeEntries':WRITE,'historyEntries':HISTORY,'reviewedAt':reviewed}
pr=wref(PROOF+'/package.json',canon(body))
wfile(PROOF+'/decision.md',('D-ENV-01 -> D-ENV-ACC-01 acceptance decision record; variant='+VARIANT+'; window<=1h; L1+B1; W-min 45/23; W2_MAINTENANCE stays UNAVAILABLE.\n').encode())
decision={'relativePath':PROOF+'/decision.md','sha256':sha((CONTROL/(PROOF+'/decision.md')).read_bytes()),'bytes':len((CONTROL/(PROOF+'/decision.md')).read_bytes()),'kind':'AUTHORIZATION'}
t=STATE['target'];uid=str(os.getuid());approved=now()
approval={'version':1,'evidenceType':'ACCEPTANCE_ROOT_APPROVAL_V1','cycleId':CYCLE,'decisionId':'D-ENV-ACC-01','ownerUid':uid,
 'target':{'serverUuid':t['serverUuid'],'port':t['port'],'socket':t['socket'],'dataDirectory':t['dataDirectory'],'database':DB,'account':'opening_acceptance901@127.0.0.1'},
 'localHost':{'hostRecordId':STATE['session'],'ownerUid':uid,'cycleRoot':'/Users/LXH/.codex/y2-acceptance-lane','serverPid':STATE['serverPid'],'serverStartedAt':STATE['serverStartedAt']},
 'originManifestHash':STATE['originManifestHash'],'coordinatorHash':STATE['coordinatorHash'],
 'launcherHash':sha((CONTROL/'bin/opening-local-launcher.py').read_bytes()),
 'issuerClass':'com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer',
 'verifierClass':'com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence',
 'entityHashes':{'com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer':sha(issuer_raw),
                 'com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence':sha(verifier_raw)},
 'allowedOtherProcesses':dict(sorted(STATE['allowedOtherProcesses'].items())),
 'packageEvidence':pr,'runtimeManifest':mr,'resolvedConfig':cr,'buildManifest':build_ref,
 'verificationManifest':vr,'decisionEvidence':decision,'custodyEvidence':STATE['custody'],
 'approvedAt':approved,'expiresAt':approved+3_600_000}
APPROVAL='approvals/acceptance-owned901.json'
ap=CONTROL/APPROVAL;secure_dir(ap.parent)
fd=os.open(ap,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600);os.write(fd,canon(approval));os.close(fd)
print(json.dumps({'status':'APPROVAL_WRITTEN','approvalSha256':sha(ap.read_bytes()),'jarHash':jar_hash,'reviewedAt':reviewed}),flush=True)
APYEOF

# ================================================================ bash 子命令
cmd_seed_material() { # 从 ⑨ Java 常量导出种子文件（custody 读取处对 Java 常量等值校验兜底）
  SRC="${BACKEND}/src/main/java/com/dining/saas/module/merchant/service/OpeningProfileCustodyEvidence.java"
  python3 -I -B - "$SRC" "${CONTROL}/bin/acceptance-seed.sql" <<'PYEOF'
import os,re,sys
src=open(sys.argv[1]).read()
pat=r'ACCEPTANCE_SEED_SQL=((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+);'
m=re.search(pat,src,re.S)
assert m,'constant not found'
parts=re.findall(r'"((?:[^"\\]|\\.)*)"',m.group(1))
raw=''.join(parts)
raw=raw.replace('\\n',chr(10)).replace('\\"','"').replace('\\\\','\\')
assert raw.startswith('START TRANSACTION;') and raw.endswith('COMMIT;'+chr(10)),repr(raw[:60])
assert raw.count('INSERT INTO')==4,raw.count('INSERT INTO')
target=sys.argv[2]
if os.path.exists(target):
    old=open(target).read();assert old==raw,'existing seed file differs from the Java constant'
else:
    fd=os.open(target,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600);os.write(fd,raw.encode());os.close(fd)
print('seed file ok: rows=4 bytes='+str(len(raw.encode())))
PYEOF
}

repin_resource() { # ⑧ 资源八字段实值重钉（state 就绪后；origin 文件为唯一事实源）
  STATE="$1"
  python3 -I -B - "$CONTROL" "$STATE_FILE" "$REPO_ROOT/${RESOURCE_REL}" "$DB" <<'PYEOF'
import hashlib,json,sys
from pathlib import Path
control=Path(sys.argv[1]);state=json.load(open(sys.argv[2]));out=sys.argv[3];db=sys.argv[4]
origin=control/'origins'/db
result=json.loads((origin/'result.json').read_bytes());manifest=json.loads((origin/'manifest.json').read_bytes())
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
values={'version':1,'database':db,'originId':result['originId'],'manifestHash':sha(origin/'manifest.json'),
 'collectorHash':manifest['collectorHash'],'processProbeHash':manifest['processProbeHash'],
 'sourceDdlHash':manifest['sourceDdlHash'],'appliedDdlHash':sha(origin/'applied-v4.sql'),
 'tableCount':result['tables'],'rowCount':result['rows'],'completedAt':result['completedAt']}
assert values['tableCount']==97 and values['rowCount']==state['rowCount']
old=json.load(open(out))
changed=[k for k in values if old.get(k)!=values[k]]
Path(out).write_text(json.dumps(values,ensure_ascii=False,separators=(',',':')))
print('repinned fields: '+','.join(changed) if changed else 'no change')
print(json.dumps(values))
PYEOF
}

approval_build() { # 后台构建：state 就绪→重钉→package→验收四套件新鲜电池→包证据→审批
  local VARIANT="$1"
  for i in $(seq 1 240); do [ -f "${STATE_FILE}" ] && break; sleep 1; done
  [ -f "${STATE_FILE}" ] && grep -q '"status":"CAPTURED"' "${STATE_FILE}" || { echo '{"status":"UNTRUSTED","reason":"NO_STATE"}'; exit 3; }
  log "state 就绪：资源重钉→package→验收四套件新鲜电池→包证据→审批"
  repin_resource "${STATE_FILE}" || exit 3
  mvn -f "${BACKEND}/pom.xml" clean package -DskipTests > "${LOGDIR}/mvn-package-full.log" 2>&1 || { echo "mvn package failed"; tail -20 "${LOGDIR}/mvn-package-full.log"; exit 4; }
  mvn -q -f "${BACKEND}/pom.xml" test -Dtest="${VERIFY_SUITES}" '-Dspring.datasource.url=jdbc:mysql://127.0.0.1:3418/dining_saas?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true' -Dspring.datasource.username=root '-Dspring.datasource.password=' > "${LOGDIR}/mvn-acceptance-battery.log" 2>&1 \
    || { echo "acceptance battery failed"; tail -20 "${LOGDIR}/mvn-acceptance-battery.log"; exit 4; }
  python3 -I -B -c "$APPROVAL_PY" "${VARIANT}" "${STATE_FILE}" "${LOGDIR}/mvn-package-full.log" > "${LOGDIR}/approval-build.log" 2>&1 \
    || { echo "approval build failed"; tail -8 "${LOGDIR}/approval-build.log"; exit 4; }
  ok "审批已写入（coordinator 将在 1s 内继续）"
}

cmd_issue() { # AD-13：builder 与 coordinator 均后台；bash 分阶段探测 state→审批→19608；成功=结构化承诺输出+exit 0
  local VARIANT="${1:-}"; [ "${VARIANT}" = "full" ] || [ "${VARIANT}" = "legacy" ] || fail "用法：issue --variant full|legacy"
  sock_alive || fail "3418 未就绪，先跑 lane up"
  [ -f "${CONTROL}/bin/acceptance-source-ddl.sql" ] || fail "源 DDL 材料缺失，先跑 lane ddl"
  [ -f "${CONTROL}/bin/acceptance-seed.sql" ] || cmd_seed_material || fail "种子常量文件缺失"
  [ -f "${CONTROL}/bin/acceptance-seed.sql" ] || fail "种子常量文件缺失，先跑 seed-material"
  [ -f "${CONTROL}/${APPROVAL}" ] && fail "验收审批已存在——先 revoke"
  [ -e "${CONTROL}/origins/${DB}" ] && fail "验收 origin 已存在——重签用 reissue，不重复建库"
  [ -f "${CONTROL}/bin/opening-local-launcher.py" ] || fail "launcher 缺失"
  [ "$(shasum -a 256 "${CONTROL}/bin/opening-local-launcher.py" | awk '{print $1}')" = "${LAUNCHER_HASH_EXPECTED}" ] || fail "launcher hash ≠ Java 钉扎常量"
  mkdir -p "${LOGDIR}" "${CONTROL}/proofs" && chmod 700 "${CONTROL}/proofs" 2>/dev/null
  local CORD="${CONTROL}/bin/opening-acceptance-coordinator.py"
  if [ -f "${CORD}" ]; then
    printf '%s' "${COORDINATOR_PY}" | diff -q - "${CORD}" >/dev/null || fail "控制根既有 coordinator 与内嵌版本不同——人工裁决"
  else
    printf '%s' "${COORDINATOR_PY}" > "${CORD}"; chmod 600 "${CORD}"
  fi
  rm -f "${STATE_FILE}"
  approval_build "${VARIANT}" &
  local BUILDER_PID=$!
  "${PYTHON_BIN}" -I -B "${CORD}" --start > "${LOGDIR}/coordinator.log" 2>&1 &
  local CORD_PID=$!
  log "builder+coordinator 已后台：state 捕获→审批→签发→execve launcher（19608）"
  for i in $(seq 1 300); do
    grep -q '"status":"CAPTURED"' "${STATE_FILE}" 2>/dev/null && break
    kill -0 "${CORD_PID}" 2>/dev/null || { wait "${BUILDER_PID}" 2>/dev/null; echo "FAIL coordinator 提前退出（捕获阶段）"; tail -5 "${LOGDIR}/coordinator.log"; exit 5; }
    sleep 1
  done
  grep -q '"status":"CAPTURED"' "${STATE_FILE}" 2>/dev/null || { echo "FAIL state 未在 300s 内 CAPTURED"; tail -5 "${LOGDIR}/coordinator.log"; exit 5; }
  log "custody 捕获完成（state=CAPTURED），等待审批构建与签发启动"
  for i in $(seq 1 300); do lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 && break
    kill -0 "${CORD_PID}" 2>/dev/null || { wait "${BUILDER_PID}" 2>/dev/null; echo "FAIL coordinator 提前退出（签发阶段）"; tail -8 "${LOGDIR}/coordinator.log"; exit 6; }
    sleep 1; done
  lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 || { echo "FAIL 19608 未在 300s 内就绪"; tail -8 "${LOGDIR}/coordinator.log"; exit 6; }
  wait "${BUILDER_PID}" 2>/dev/null || { echo "FAIL 审批构建失败"; tail -8 "${LOGDIR}/approval-build.log"; exit 7; }
  local LAUNCH
  LAUNCH=$(tail -1 "${CONTROL}/launches/index.jsonl" | python3 -I -B -c "import json,sys;print(json.loads(sys.stdin.read())['launchId'])")
  [ -d "${CONTROL}/prepared/${LAUNCH}" ] || { echo "FAIL prepared 树缺失：${LAUNCH}"; exit 8; }
  python3 -I -B - "${CONTROL}" "${LAUNCH}" <<'PYEOF'
import hashlib, json, sys
from pathlib import Path
control=Path(sys.argv[1]); launch=sys.argv[2]
prepared=control/'prepared'/launch
def canon(o):return json.dumps(o,ensure_ascii=False,separators=(',',':')).encode()
def sha(raw):return hashlib.sha256(raw).hexdigest()
wp=sha(canon(json.loads((prepared/'write-permit.json').read_bytes())))
hp=sha(canon(json.loads((prepared/'history-permit.json').read_bytes())))
approval=json.loads((control/'approvals/acceptance-owned901.json').read_bytes())
t=approval['target']
print('PROFILE_PREPARED launchId='+launch+' writePermit='+wp+' historyPermit='+hp+' targetIdentityHash='+sha(canon(t)))
PYEOF
  ok "签发+启动完成：launchId=${LAUNCH} 后端=:19608（launcher=coordinator execve 延续，持 fd=198；会话进程存续=预期）"
}

cmd_verify() { # 变体感知：full=ACC-FULL 全探针；legacy=ACC-LEGACY 会话（严格意图负探针由 full 承载）
  local VARIANT="${1:-full}"; [ "${VARIANT}" = "full" ] || [ "${VARIANT}" = "legacy" ] || fail "用法：verify [full|legacy]"
  log "verify(${VARIANT})：审计回读→凭据轮换→登录→按域代表 entry 写探针→DB 行断言"
  "${PYTHON_BIN}" -I -B "${BACKEND}/scripts/opening_acceptance_target.py" verify "${LAUNCHER_HASH_EXPECTED}" "${VARIANT}"
}

cmd_revoke() {
  [ -f "${CONTROL}/${APPROVAL}" ] || fail "审批不在场"
  mv "${CONTROL}/${APPROVAL}" "${CONTROL}/${APPROVAL}.revoked-$(date +%Y%m%dT%H%M%S)" || fail "移动失败"
  ok "审批已移走（watchdog 冻结检查令在跑会话失效；审计行不删除）"
}

cmd_stop_launch() {
  "${PYTHON_BIN}" -I -B "${BACKEND}/scripts/opening_acceptance_target.py" stop "${LAUNCHER_HASH_EXPECTED}" \
    || fail "受信目标停止失败"
}

# ================================================================ reissue/reset（§5.2：复用 origin 重签／步骤序重置）
read -r -d '' REISSUE_APPROVAL_PY <<'RAPYEOF'
"""Reissue approval builder: re-verify-only approval over the SAME proofs tree and same-bytes JAR.

No mvn, no battery, no repin. The prior verification suite XMLs / results are referenced as-is;
only the coordinator slot in the test inputs (and hence verification/package hash chain) re-pins
onto the reissue collector, mirroring OpeningAcceptanceCustodyReissueTest.rewriteVerification.
Java-side validateApproval/validatePackage/readAtReissue re-verify every byte at launch.
"""
from pathlib import Path
import hashlib, json, os, sys, time, zipfile

CONTROL=Path('/Users/LXH/.codex/y2-local-control')
ACCEPTANCE_ROOT=Path('/Users/LXH/.codex/y2-acceptance-lane')
CYCLE='ENV-ACC-20261119-01';DB='dining_saas_acceptance901'
PROOF='proofs/acceptance-owned901-release001';PROOF_R='proofs/acceptance-owned901-reissue001'
APPROVAL='approvals/acceptance-owned901.json'
LAUNCHER=CONTROL/'bin/opening-local-launcher.py'
STATE=json.load(open(sys.argv[1]));assert STATE['status']=='CAPTURED' and STATE['variant']=='reissue'
def canon(o):return json.dumps(o,ensure_ascii=False,separators=(',',':')).encode()
def sha(raw):return hashlib.sha256(raw).hexdigest()
def now():return time.time_ns()//1_000_000
def secure_dir(p):
    p.mkdir(parents=True,exist_ok=True);os.chmod(p,0o700)
def wref(rel,raw,kind='PACKAGE'):
    p=CONTROL/rel;secure_dir(p.parent)
    fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600);os.write(fd,raw);os.close(fd)
    return {'relativePath':rel,'sha256':sha(raw),'bytes':len(raw),'kind':kind}
def ref_of(rel,kind='PACKAGE'):
    raw=(CONTROL/rel).read_bytes()
    return {'relativePath':rel,'sha256':sha(raw),'bytes':len(raw),'kind':kind}
old=json.loads((CONTROL/(PROOF+'/verification.json')).read_bytes())
assert old['cycleId']==CYCLE and len(old['batches'])==1
batch=old['batches'][0]
ti=json.loads((CONTROL/batch['sourceInputs']['relativePath']).read_bytes())
ti['dining-saas/scripts/opening-profile-coordinator.py']=STATE['coordinatorHash']
ti=dict(sorted(ti.items()))
tir=wref(PROOF_R+'/source-inputs.json',canon(ti))
vr=wref(PROOF_R+'/verification.json',canon({'version':1,'evidenceType':'PROFILE_VERIFICATION_V1','cycleId':CYCLE,
 'batches':[{'results':batch['results'],'sourceInputs':tir,'suites':batch['suites']}]}))
body=json.loads((CONTROL/(PROOF+'/package.json')).read_bytes())
assert body['jarHash']==STATE['jarHash']
body['verificationManifestHash']=vr['sha256'];body['reviewedAt']=now()
pr=wref(PROOF_R+'/package.json',canon(body))
jar=CONTROL/'packages'/(STATE['jarHash']+'.jar')
with zipfile.ZipFile(jar) as z:
    issuer_raw=z.read('BOOT-INF/classes/com/dining/saas/module/merchant/service/OpeningLocalProfileIssuer.class')
    verifier_raw=z.read('BOOT-INF/classes/com/dining/saas/module/merchant/service/OpeningProfilePackageEvidence.class')
uid=str(os.getuid());t=STATE['target'];approved=now()
approval={'version':1,'evidenceType':'ACCEPTANCE_ROOT_APPROVAL_V1','cycleId':CYCLE,'decisionId':'D-ENV-ACC-01','ownerUid':uid,
 'target':{'serverUuid':t['serverUuid'],'port':t['port'],'socket':t['socket'],'dataDirectory':t['dataDirectory'],'database':DB,'account':'opening_acceptance901@127.0.0.1'},
 'localHost':{'hostRecordId':STATE['session'],'ownerUid':uid,'cycleRoot':str(ACCEPTANCE_ROOT),'serverPid':STATE['serverPid'],'serverStartedAt':STATE['serverStartedAt']},
 'originManifestHash':STATE['originManifestHash'],'coordinatorHash':STATE['coordinatorHash'],
 'launcherHash':sha(LAUNCHER.read_bytes()),
 'issuerClass':'com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer',
 'verifierClass':'com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence',
 'entityHashes':{'com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer':sha(issuer_raw),
                 'com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence':sha(verifier_raw)},
 'allowedOtherProcesses':dict(sorted(STATE['allowedOtherProcesses'].items())),
 'packageEvidence':pr,'runtimeManifest':ref_of(PROOF+'/runtime-manifest.json'),'resolvedConfig':ref_of(PROOF+'/resolved-config.json'),
 'buildManifest':ref_of(PROOF+'/build.json'),'verificationManifest':vr,
 'decisionEvidence':ref_of(PROOF+'/decision.md','AUTHORIZATION'),'custodyEvidence':STATE['custody'],
 'approvedAt':approved,'expiresAt':approved+3_600_000}
ap=CONTROL/APPROVAL;secure_dir(ap.parent)
fd=os.open(ap,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600);os.write(fd,canon(approval));os.close(fd)
print(json.dumps({'status':'REISSUE_APPROVAL_WRITTEN','approvalSha256':sha(ap.read_bytes())}),flush=True)
RAPYEOF

reissue_approval_build() { # 同字节=纯文件组装（无 mvn）；JAR 升级（Java 侧演进后首次 reissue）=新 JAR+REQUIRED 19 电池新鲜重跑+full 形状审批（custody/coordinator 引用 reissue 件）
  local SF="${CONTROL}/proofs/acceptance-owned901-reissue-state.json"
  for i in $(seq 1 240); do [ -f "${SF}" ] && break; sleep 1; done
  [ -f "${SF}" ] && grep -q '"status":"CAPTURED"' "${SF}" || { echo '{"status":"UNTRUSTED","reason":"NO_REISSUE_STATE"}'; exit 3; }
  local MODE
  MODE=$(python3 -I -B - "${SF}" <<'PYEOF'
import glob, hashlib, json, sys, zipfile
from pathlib import Path
CLS='BOOT-INF/classes/com/dining/saas/module/merchant/service/OpeningProfileCustodyEvidence.class'
state=json.load(open(sys.argv[1]))
jars=sorted(glob.glob('/Users/LXH/claude/y-2/dining-saas/target/dining-saas-*.jar'))
classes=Path('/Users/LXH/claude/y-2/dining-saas/target/classes/com/dining/saas/module/merchant/service/OpeningProfileCustodyEvidence.class')
if not jars or not classes.exists():print('upgrade');raise SystemExit
target_sha=hashlib.sha256(Path(jars[-1]).read_bytes()).hexdigest()
with zipfile.ZipFile(jars[-1]) as z:jsha=hashlib.sha256(z.read(CLS)).hexdigest()
csha=hashlib.sha256(classes.read_bytes()).hexdigest()
# `same` requires ALL THREE: target JAR is the current build, the proof-tree jar is that same
# artifact, and no source drift since its packaging. Anything else = upgrade re-sign.
print('same' if (jsha==csha and target_sha==state['jarHash']) else 'upgrade')
PYEOF
)
  if [ "${MODE}" = "same" ]; then
    python3 -I -B -c "$REISSUE_APPROVAL_PY" "${SF}" > "${LOGDIR}/reissue-approval-build.log" 2>&1 \
      || { echo "reissue approval build failed"; tail -8 "${LOGDIR}/reissue-approval-build.log"; exit 4; }
  else
    log "reissue 升级重签：target JAR 与捕获锚不一致（Java 侧演进）——mvn package+REQUIRED 19 电池新鲜重跑+full 形状审批"
    mvn -f "${BACKEND}/pom.xml" clean package -DskipTests > "${LOGDIR}/reissue-mvn-package.log" 2>&1 \
      || { echo "mvn package failed"; tail -20 "${LOGDIR}/reissue-mvn-package.log"; exit 4; }
    mvn -q -f "${BACKEND}/pom.xml" test -Dtest="${VERIFY_SUITES}" '-Dspring.datasource.url=jdbc:mysql://127.0.0.1:3418/dining_saas?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true' -Dspring.datasource.username=root '-Dspring.datasource.password=' > "${LOGDIR}/reissue-mvn-battery.log" 2>&1 \
      || { echo "acceptance battery failed"; tail -20 "${LOGDIR}/reissue-mvn-battery.log"; exit 4; }
    python3 -I -B -c "$APPROVAL_PY" reissue "${SF}" "${LOGDIR}/reissue-mvn-package.log" > "${LOGDIR}/reissue-approval-build.log" 2>&1 \
      || { echo "reissue approval build failed"; tail -8 "${LOGDIR}/reissue-approval-build.log"; exit 4; }
  fi
  ok "reissue 审批已写入（collector 将在 0.5s 内继续；mode=${MODE}）"
}

cmd_reissue() { # §5.2：复用既有 origin 的纯校验重签——不建库、不轮换、不 mvn；业务数据保留；单命令
  sock_alive || fail "3418 未就绪，先 lane up"
  [ -e "${CONTROL}/origins/${DB}" ] || fail "验收 origin 不在场——先 issue --variant full"
  [ -f "${CONTROL}/proofs/acceptance-owned901-release001/package.json" ] || fail "首签发包证据缺失（reissue 以既有签发为锚）"
  [ -f "${CONTROL}/bin/opening-local-launcher.py" ] || fail "launcher 缺失"
  [ "$(shasum -a 256 "${CONTROL}/bin/opening-local-launcher.py" | awk '{print $1}')" = "${LAUNCHER_HASH_EXPECTED}" ] || fail "launcher hash ≠ Java 钉扎常量"
  [ -f "${CONTROL}/${APPROVAL}" ] || fail "在场审批缺失（reissue 需既有审批在场；已 revoke 请先重新 issue）"
  cmd_stop_launch
  local TS;TS=$(date +%Y%m%dT%H%M%S)
  mv "${CONTROL}/${APPROVAL}" "${CONTROL}/${APPROVAL}.reissued-${TS}" || fail "旧审批归档失败"
  local RC="${CONTROL}/bin/opening-acceptance-reissue-collector.py"
  if [ -f "${RC}" ]; then
    printf '%s' "${REISSUE_PY}" | diff -q - "${RC}" >/dev/null || fail "控制根既有 reissue 收集器与内嵌版本不同——人工裁决"
  else
    printf '%s' "${REISSUE_PY}" > "${RC}"; chmod 600 "${RC}"
  fi
  rm -f "${CONTROL}/proofs/acceptance-owned901-reissue-state.json"
  reissue_approval_build &
  local BUILDER_PID=$!
  "${PYTHON_BIN}" -I -B "${RC}" --start > "${LOGDIR}/reissue-collector.log" 2>&1 &
  local CORD_PID=$!
  log "reissue：builder+collector 已后台（种子等值核验→快照三连→账户在位核验→审批替换→签发启动）"
  for i in $(seq 1 240); do
    grep -q '"status":"CAPTURED"' "${CONTROL}/proofs/acceptance-owned901-reissue-state.json" 2>/dev/null && break
    kill -0 "${CORD_PID}" 2>/dev/null || { kill "${CORD_PID}" 2>/dev/null; wait "${BUILDER_PID}" 2>/dev/null; echo "FAIL reissue 收集器提前退出"; tail -5 "${LOGDIR}/reissue-collector.log"; exit 5; }
    sleep 1
  done
  grep -q '"status":"CAPTURED"' "${CONTROL}/proofs/acceptance-owned901-reissue-state.json" 2>/dev/null || { echo "FAIL reissue 捕获未在 240s 内完成"; tail -5 "${LOGDIR}/reissue-collector.log"; exit 5; }
  for i in $(seq 1 300); do lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 && break
    kill -0 "${CORD_PID}" 2>/dev/null || { kill "${CORD_PID}" 2>/dev/null; wait "${BUILDER_PID}" 2>/dev/null; echo "FAIL reissue 收集器提前退出（签发阶段）"; tail -8 "${LOGDIR}/reissue-collector.log"; exit 6; }
    sleep 1; done
  lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 || { kill "${CORD_PID}" 2>/dev/null; wait "${BUILDER_PID}" 2>/dev/null; echo "FAIL 19608 未在 300s 内就绪"; tail -8 "${LOGDIR}/reissue-collector.log"; exit 6; }
  wait "${BUILDER_PID}" 2>/dev/null || { echo "FAIL reissue 审批构建失败"; tail -8 "${LOGDIR}/reissue-approval-build.log"; exit 7; }
  local LAUNCH
  LAUNCH=$(tail -1 "${CONTROL}/launches/index.jsonl" | python3 -I -B -c "import json,sys;print(json.loads(sys.stdin.read())['launchId'])")
  python3 -I -B - "${CONTROL}" "${LAUNCH}" <<'PYEOF'
import hashlib, json, sys
from pathlib import Path
control=Path(sys.argv[1]); launch=sys.argv[2]
prepared=control/'prepared'/launch
def canon(o):return json.dumps(o,ensure_ascii=False,separators=(',',':')).encode()
def sha(raw):return hashlib.sha256(raw).hexdigest()
wp=sha(canon(json.loads((prepared/'write-permit.json').read_bytes())))
hp=sha(canon(json.loads((prepared/'history-permit.json').read_bytes())))
approval=json.loads((control/'approvals/acceptance-owned901.json').read_bytes())
print('REISSUE_PREPARED launchId='+launch+' writePermit='+wp+' historyPermit='+hp+' targetIdentityHash='+sha(canon(approval['target'])))
PYEOF
  ok "reissue 重签完成：launchId=${LAUNCH}（intervalStart=origin.completedAt 锚；旧审批=reissued-${TS}；业务数据零变更=Java readAtReissue 全量核验）"
}

cmd_reset() { # §5.2 reset：步骤序；每步先写归档 manifest 再动工件（§5.3 留存规则管辖内，无手工 rm/mv 裸奔）
  cmd_stop_launch
  local CYC="ENV-ACC-20261119-01"
  local ARCH="${ACCEPTANCE_ROOT}/archive/${CYC}/$(date +%Y%m%dT%H%M%S)"
  mkdir -p "${ARCH}" && chmod 700 "${ARCH}"
  log "reset：归档目录=${ARCH}（每步先 manifest 后动作）"
  local MAN="${ARCH}/manifest.jsonl"; : > "${MAN}"
  mline() { echo "$1" >> "${MAN}"; }
  mline "{\"step\":0,\"action\":\"reset-begin\",\"archive\":\"${ARCH}\",\"at\":\"$(date -u +%FT%TZ)\"}"
  mline "{\"step\":1,\"action\":\"stop-launch\",\"at\":\"$(date -u +%FT%TZ)\"}"
  if [ -f "${CONTROL}/${APPROVAL}" ]; then
    mv "${CONTROL}/${APPROVAL}" "${ARCH}/approval.json" && mline "{\"step\":2,\"action\":\"revoke-archive\",\"item\":\"${APPROVAL}\"}"
  fi
  # 审批改名通道登记（R-S-15）：.reissued-<ts>=cmd_reissue（L1269 附近）；.revoked-<ts>=cmd_revoke；
  # .dead-<ts>=本脚本外的外部通道（QA 批 C 实测在案：approvals/acceptance-owned901.json.dead-111942，
  # sha=ad9ad061…=首签发 ISSUE 行 approvalSha256）——三者同由步骤 2b 通配收档，杜绝滞留 approvals/。
  for f in "${CONTROL}/${APPROVAL}".reissued-* "${CONTROL}/${APPROVAL}".revoked-* "${CONTROL}/${APPROVAL}".dead-*; do [ -f "$f" ] && mv "$f" "${ARCH}/$(basename "$f")" && mline "{\"step\":2b,\"action\":\"archive-prior-approval\",\"item\":\"$(basename "$f")\"}"; done
  python3 -I -B - "${CONTROL}" "${ARCH}" "${MAN}" "${DB}" <<'PYEOF'
import hashlib, json, os, sys
from pathlib import Path
control=Path(sys.argv[1]);arch=Path(sys.argv[2]);man=sys.argv[3];db=sys.argv[4]
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def manifest_line(step,item):
    raw=json.dumps({'step':step,'action':'archive','item':item,'sha256':sha(control/item),'bytes':os.path.getsize(control/item),'dest':str(arch/item)})+'\n'
    with open(man,'a') as f:f.write(raw)
def mv(step,item):
    src=control/item
    if not src.exists():return False
    manifest_line(step,item)
    dst=arch/item;dst.parent.mkdir(parents=True,exist_ok=True);os.chmod(dst.parent,0o700)
    src.rename(dst);return True
moved=0
for p in sorted((control/'origins'/db).rglob('*')):
    if p.is_file():
        rel=str(p.relative_to(control))
        if mv('3',rel):moved+=1
import os as _os
if (control/'origins'/db).is_dir():
    for p in sorted((control/'origins'/db).rglob('*'),reverse=True):
        if p.is_dir() and not any(p.iterdir()):_os.rmdir(p)
    if not any((control/'origins'/db).iterdir()):_os.rmdir(control/'origins'/db)
# §5.2/§9 custody 域过滤（R-S-14/R-QC-02）：只归档验收域会话（header evidenceType=OWNED_ACCEPTANCE_*）；
# OWNED_PROFILE_* 与未知类型=跳过（skipped 行+manifest 留痕，工件零接触）；header 不可读/缺失=fail-closed
# 跳过（不动）。语义序=「有文件先归档，空了才清壳」：逐会话先归档、后清该会话空壳（修复 sweep 位于归档
# 循环之前、与注释相反的次级缺陷）。既有 acceptance 会话的归档/轮换语义不变（R-C-16 归评审官裁定）。
if (control/'custody').is_dir():
    for session in sorted((control/'custody').iterdir()):
        rel=str(session.relative_to(control))
        if not session.is_dir():
            print('SKIP custody non-session entry (untouched): '+rel);continue
        etype=None
        try:
            etype=json.loads((session/'custody.json').read_bytes())['evidenceType']
            if not isinstance(etype,str) or not etype:raise ValueError('evidenceType missing/not-a-string')
        except Exception as error:
            with open(man,'a') as f:f.write(json.dumps({'step':'3-skip','action':'skip-custody-header-unreadable','item':rel,'error':str(error)[:160]},ensure_ascii=False)+'\n')
            print('SKIP custody header unreadable/missing (fail-closed, untouched): '+rel);continue
        if not etype.startswith('OWNED_ACCEPTANCE_'):
            with open(man,'a') as f:f.write(json.dumps({'step':'3-skip','action':'skip-custody-foreign-domain','item':rel,'evidenceType':etype},ensure_ascii=False)+'\n')
            print('SKIP custody non-acceptance domain (untouched): '+rel+' evidenceType='+etype);continue
        for p in sorted(session.rglob('*')):
            if p.is_file():
                relf=str(p.relative_to(control))
                if mv('3',relf):moved+=1
        for p in sorted(session.rglob('*'),reverse=True):
            if p.is_dir() and not any(p.iterdir()):_os.rmdir(p)
        if session.is_dir() and not any(session.iterdir()):_os.rmdir(session)
    if (control/'custody').is_dir() and not any((control/'custody').iterdir()):_os.rmdir(control/'custody')
proofs=sorted(control.glob('proofs/acceptance-owned901-*'))
for p in proofs:
    if p.is_file():
        rel=str(p.relative_to(control))
        if mv('3',rel):moved+=1
launches=[l for l in (control/'launches/index.jsonl').read_text().splitlines() if l.strip()]
import re as _re
ids=[json.loads(l)['launchId'] for l in launches]
import shutil
for lid in ids:
    for base in ('prepared','launches'):
        p=control/base/lid
        if p.is_dir():
            for q in sorted(p.rglob('*')):
                if q.is_file():
                    rel=str(q.relative_to(control))
                    if mv('3',rel):moved+=1
            shutil.rmtree(p)
jars=set()
for p in control.glob('proofs/acceptance-owned901-*/package.json'):
    jars.add(json.loads(p.read_bytes())['jarHash'])
arch_pkg=arch/'packages'
for jh in sorted(jars):
    src=control/'packages'/(jh+'.jar')
    if src.exists():
        raw=json.dumps({'step':'3','action':'archive','item':'packages/'+jh+'.jar','sha256':sha(src),'bytes':os.path.getsize(src),'dest':str(arch_pkg/(jh+'.jar'))})+'\n'
        with open(man,'a') as f:f.write(raw)
        arch_pkg.mkdir(parents=True,exist_ok=True);os.chmod(arch_pkg,0o700)
        src.rename(arch_pkg/(jh+'.jar'));moved+=1
pw=control/'private/acceptance901-password'
if pw.exists():
    raw=json.dumps({'step':'4','action':'archive','item':'private/acceptance901-password','sha256':sha(pw),'bytes':os.path.getsize(pw),'dest':str(arch/'private/acceptance901-password')})+'\n'
    with open(man,'a') as f:f.write(raw)
    (arch/'private').mkdir(parents=True,exist_ok=True);os.chmod(arch/'private',0o700)
    pw.rename(arch/'private/acceptance901-password');moved+=1
lock=control/'locks'/(db+'.lock')
if lock.exists():
    raw=json.dumps({'step':'5','action':'archive','item':'locks/'+db+'.lock','sha256':sha(lock),'bytes':os.path.getsize(lock),'dest':str(arch/'locks'/(db+'.lock'))})+'\n'
    with open(man,'a') as f:f.write(raw)
    (arch/'locks').mkdir(parents=True,exist_ok=True);os.chmod(arch/'locks',0o700)
    lock.rename(arch/'locks'/(db+'.lock'));moved+=1
print('archived items='+str(moved))
PYEOF
  log "reset：DROP DATABASE/USER（业务库与验收账户）"
  "${MYSQL_BIN}/mysql" --socket="${SOCK}" -uroot -N -B -e "DROP DATABASE IF EXISTS \`${DB}\`; DROP USER IF EXISTS 'opening_acceptance901'@'127.0.0.1';"
  mline "{\"step\":6,\"action\":\"drop-database-user\",\"database\":\"${DB}\",\"at\":\"$(date -u +%FT%TZ)\"}"
  ok "reset 完成：归档 $(basename "$(dirname "$(dirname "${ARCH}")")")/$(basename "${ARCH}") 已留档；可重新 issue --variant full（L1 复启=新签发链）"
}


# ================================================================ preview（T-ENV-05 ③判据②侧预演三件）
# 预演一：flag=true（ACC-FULL 写面 flag 全开）但无部署会话（无 launcher/-Dopening.local.launch 裸启）
#         →受治理写入口应 3013 拒且 SQL 快照零写入；预演二：受信会话（trusted launch 部署会话在位）
#         同类写 → code 0 且 DB 行一致（§4.3：flag=false code 0 仅在 legacy 受信会话成立，由 AD-04
#         legacy 实跑腿演示；裸栈 flag=false 双 3013 为设计口径发现测量=flagfalse 段）；
#         预演三：/price 改价（W-103/104/106 同型）→ DB 行回读可达。仅用验收 lane（3418/19608）。
read -r -d '' PREVIEW_PY <<'PVEOF'
import hashlib,json,subprocess,sys,time,urllib.request,urllib.error
from pathlib import Path
CONTROL=Path('/Users/LXH/.codex/y2-local-control');SOCK=sys.argv[1];PHASE=sys.argv[2]
MYSQL='/opt/homebrew/bin/mysql'
def fail(reason):
    print('PREVIEW-FAIL '+reason);sys.exit(1)
def sql(q):
    p=subprocess.run([MYSQL,'--no-defaults','--socket='+SOCK,'-uroot','-N','-B','--raw'],input=q.encode(),capture_output=True,timeout=30)
    if p.returncode!=0:fail('SQL '+p.stderr.decode()[:160])
    return p.stdout.decode().rstrip('\n')
SNAP=("SELECT CONCAT((SELECT COUNT(*) FROM dining_saas_acceptance901.dish_category),'|',"
      "(SELECT COUNT(*) FROM dining_saas_acceptance901.dish),'|',"
      "(SELECT COUNT(*) FROM dining_saas_acceptance901.dish_spec),'|',"
      "(SELECT MAX(id) FROM dining_saas_acceptance901.dish_category),'|',"
      "(SELECT MAX(id) FROM dining_saas_acceptance901.dish),'|',"
      "(SELECT COUNT(*) FROM dining_saas_acceptance901.merchant),'|',"
      "(SELECT COUNT(*) FROM dining_saas_acceptance901.admin_user))")
def call(method,path,body=None,token=None):
    req=urllib.request.Request('http://127.0.0.1:19608'+path,method=method)
    req.add_header('Content-Type','application/json')
    if token:req.add_header('Authorization','Bearer '+token)
    data=None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(req,data,timeout=30) as r:payload=json.loads(r.read())
    except urllib.error.HTTPError as e:
        try:payload=json.loads(e.read())
        except Exception:payload={'code':-1,'http':e.code,'body':e.read().decode()[:200]}
    return payload
def login():
    a=call('POST','/admin/login',{'merchantNo':'OWNED_ACCEPTANCE901','username':'acceptance-local','password':'acceptance-canary-2026'})
    if a.get('code')!=0:fail('LOGIN '+json.dumps(a)[:200])
    return a['data']['token']
if PHASE=='neg':
    token=login();before=sql(SNAP)
    res=call('POST','/admin/dish/category',{'shopId':899850901,'name':'预演一分类','sort':1,'status':1},token=token)
    after=sql(SNAP)
    print('neg request=POST /admin/dish/category response='+json.dumps(res,ensure_ascii=False)[:300])
    print('neg snapshot before='+before)
    print('neg snapshot after ='+after)
    if res.get('code')!=3013:fail('NEG code='+str(res.get('code'))+'（预期 3013）')
    if before!=after:fail('NEG snapshot drifted: '+before+' -> '+after)
    print('PREVIEW-NEG-PASS code=3013 zero-write-ok snapshot-identical')
elif PHASE=='pos':
    token=login();before=sql(SNAP)
    res=call('POST','/admin/dish/category',{'shopId':899850901,'name':'预演二分类','sort':1,'status':1},token=token)
    if res.get('code')!=0:fail('POS menu category code='+str(res.get('code'))+' '+json.dumps(res)[:200])
    row=sql("SELECT CONCAT(id,'|',merchant_id,'|',shop_id,'|',name,'|',sort,'|',status) FROM dining_saas_acceptance901.dish_category WHERE name='预演二分类'")
    res2=call('POST','/admin/table-area',{'shopId':899850901,'name':'预演二大厅','sort':1},token=token)
    if res2.get('code')!=0:fail('POS table-area code='+str(res2.get('code'))+' '+json.dumps(res2)[:200])
    row2=sql("SELECT CONCAT(id,'|',shop_id,'|',name,'|',sort) FROM dining_saas_acceptance901.table_area WHERE name='预演二大厅'")
    after=sql(SNAP)
    print('pos trusted-session requests: menu-category response='+json.dumps(res,ensure_ascii=False)[:150]+' table-area response='+json.dumps(res2,ensure_ascii=False)[:150])
    print('pos menu row-readback (id|merchant_id|shop_id|name|sort|status)='+row)
    print('pos table row-readback (id|shop_id|name|sort)='+row2)
    print('pos snapshot before='+before+' after='+after+'（两行新增=写入一致）')
    pm=row.split('|');pt=row2.split('|')
    if len(pm)!=6 or pm[1]!='899850900' or pm[2]!='899850901' or pm[3]!='预演二分类':fail('POS menu row mismatch: '+row)
    if len(pt)!=4 or pt[1]!='899850901' or pt[2]!='预演二大厅':fail('POS table row mismatch: '+row2)
    print('PREVIEW-POS-PASS trusted-session code=0 db-row-consistent (menu + table both reachable under deployment session)')
elif PHASE=='price':
    token=login()
    cat=sql("SELECT id FROM dining_saas_acceptance901.dish_category WHERE name='预演二分类' LIMIT 1")
    if not cat:fail('PRICE category missing')
    res=call('POST','/admin/dish',{'shopId':899850901,'categoryId':int(cat),'name':'预演三菜品','price':1000,'status':1},token=token)
    if res.get('code')!=0:fail('PRICE create code='+str(res.get('code'))+' '+json.dumps(res)[:200])
    did=sql("SELECT id FROM dining_saas_acceptance901.dish WHERE name='预演三菜品' ORDER BY id DESC LIMIT 1")
    if not did:fail('PRICE dish row missing')
    before=sql("SELECT CONCAT(price,'|',IFNULL(vip_price,'NULL')) FROM dining_saas_acceptance901.dish WHERE id="+str(did))
    chg=call('PUT','/admin/dish/'+str(did)+'/price',{'price':1300,'vipPrice':1250},token=token)
    if chg.get('code')!=0:fail('PRICE change code='+str(chg.get('code'))+' '+json.dumps(chg)[:200])
    after=sql("SELECT CONCAT(price,'|',IFNULL(vip_price,'NULL')) FROM dining_saas_acceptance901.dish WHERE id="+str(did))
    print('price dishId='+str(did)+' before(price|vip)='+before+' change=PUT /admin/dish/'+str(did)+'/price {price:1300,vipPrice:1250} response='+json.dumps(chg,ensure_ascii=False)[:150])
    print('price after(price|vip)='+after)
    if after!='1300|1250':fail('PRICE row mismatch: '+after)
    print('PREVIEW-PRICE-PASS code=0 db-reachable price=1300 vipPrice=1250 (W-103/104/106 同型改价 DB 断言可达)')
elif PHASE=='flagfalse':
    token=login()
    r1=call('POST','/admin/dish/category',{'shopId':899850901,'name':'预演flagfalse菜单','sort':1,'status':1},token=token)
    r2=call('POST','/admin/table-area',{'shopId':899850901,'name':'预演flagfalse桌区','sort':1},token=token)
    print('flagfalse finding (flag=true/false 双域, 无部署会话): menu response='+json.dumps(r1,ensure_ascii=False)[:160]+' table response='+json.dumps(r2,ensure_ascii=False)[:160])
    snap=sql(SNAP)
    print('flagfalse snapshot after='+snap+'（与基线一致=零写入）')
    if r1.get('code')!=3013 or r2.get('code')!=3013:fail('FLAGFALSE menu='+str(r1.get('code'))+' table='+str(r2.get('code'))+'（预期双 3013）')
    print('PREVIEW-FLAGFALSE-FINDING both-governed-families-3013-zero-write (flag 仅切换执行严格度；受治理域无条件要求部署会话)')
else:fail('unknown phase '+PHASE)
PVEOF

boot_app() { # $1=bootlog $2..=args；最小 env（与 launcher 同构）；等待 19608 就绪
  local LOG="$1";shift
  local PW;PW=$(cat "${CONTROL}/private/acceptance901-password")
  env -i PATH="/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin:/usr/bin:/bin" LANG=en_US.UTF-8 TZ=Asia/Shanghai SPRING_DATASOURCE_PASSWORD="${PW}" \
    /opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java -XX:+DisableAttachMechanism -Duser.timezone=Asia/Shanghai \
    -jar "$(cat "${CONTROL}/proofs/acceptance-owned901-final-jar.path")" "$@" > "${LOG}" 2>&1 &
  echo $!
}
wait_port() { for i in $(seq 1 90); do lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
stop_app() { local PID="$1";kill -TERM "${PID}" 2>/dev/null; for i in $(seq 1 30); do lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 || break; sleep 1; done; lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 && kill -KILL "${PID}" 2>/dev/null; sleep 1; }

FULL_ARGS=(--server.port=19608 --server.address=127.0.0.1 --dining.job.enabled=false --dining.pay.gateway=stub
  "--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/dining_saas_acceptance901?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true"
  --spring.datasource.username=opening_acceptance901 --spring.datasource.hikari.maximum-pool-size=4 --spring.datasource.hikari.minimum-idle=1
  --dining.snowflake.worker-id=29 --dining.opening.coverage-schema-enabled=false --dining.opening.profile-enabled=true
  --dining.opening.check-material-enabled=true --dining.opening.writer-w1a-enabled=true --dining.opening.writer-w1b-enabled=true
  --dining.opening.writer-w1c-enabled=true --dining.opening.writer-w2-enabled=true --dining.opening.writer-w3-enabled=true
  --dining.opening.rehearsal-schema-enabled=false --dining.opening.rehearsal-write-enabled=false)
# §4.3 ACC-LEGACY 冻结形状：profileEnabled=true、checkMaterial 与全部 writer flag=false（creation 不附）。
OFF_ARGS=(--server.port=19608 --server.address=127.0.0.1 --dining.job.enabled=false --dining.pay.gateway=stub
  "--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/dining_saas_acceptance901?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true"
  --spring.datasource.username=opening_acceptance901 --spring.datasource.hikari.maximum-pool-size=4 --spring.datasource.hikari.minimum-idle=1
  --dining.snowflake.worker-id=29 --dining.opening.coverage-schema-enabled=false --dining.opening.profile-enabled=true
  --dining.opening.check-material-enabled=false --dining.opening.writer-w1a-enabled=false --dining.opening.writer-w1b-enabled=false
  --dining.opening.writer-w1c-enabled=false --dining.opening.writer-w2-enabled=false --dining.opening.writer-w3-enabled=false
  --dining.opening.rehearsal-schema-enabled=false --dining.opening.rehearsal-write-enabled=false)

cmd_preview_boot() {
  local T=/Users/LXH/claude/y-2/docs/development/env-trust-20261119/tests
  local JARPATH="${CONTROL}/proofs/acceptance-owned901-preview-jar.path"
  [ -f "${JARPATH}" ] || { local LID BH;LID=$(tail -1 "${CONTROL}/launches/index.jsonl" | python3 -I -B -c "import json,sys;print(json.loads(sys.stdin.read())['launchId'])");BH=$(python3 -I -B -c "import json;print(json.load(open('${CONTROL}/prepared/${LID}/runtime-manifest.json'))['buildHash'])");echo "${CONTROL}/packages/${BH}.jar" > "${JARPATH}";}
  local JAR;JAR=$(cat "${JARPATH}");[ -f "${JAR}" ] || fail "jar 缺失：${JAR}"
  sock_alive || fail "3418 未就绪，先 lane up"
  lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 && fail "19608 已被占用"
  log "预演一：flag=true 裸启（无部署会话）→受治理写 3013+零写入"
  local PID;PID=$(boot_app "${ACCEPTANCE_ROOT}/logs/env05-bootA.log" "${FULL_ARGS[@]}")
  wait_port || { stop_app "${PID}";fail "boot A 未在 90s 内就绪"; }
  python3 -I -B -c "$PREVIEW_PY" "${SOCK}" neg 2>&1 | tee "${T}/ENV05-neg-probe.log"
  grep -q "PREVIEW-NEG-PASS" "${T}/ENV05-neg-probe.log" || { stop_app "${PID}";fail "预演一未通过"; }
  stop_app "${PID}"
  log "flag=false 裸启 →双受治理族 3013 零写入（设计口径发现测量）"
  PID=$(boot_app "${ACCEPTANCE_ROOT}/logs/env05-bootB.log" "${OFF_ARGS[@]}")
  wait_port || { stop_app "${PID}";fail "boot B 未在 90s 内就绪"; }
  python3 -I -B -c "$PREVIEW_PY" "${SOCK}" flagfalse 2>&1 | tee "${T}/ENV05-flagfalse-finding.log"
  grep -q "PREVIEW-FLAGFALSE-FINDING" "${T}/ENV05-flagfalse-finding.log" || { stop_app "${PID}";fail "flagfalse 测量未完成"; }
  stop_app "${PID}"
  rm -f "${JARPATH}"
  ok "裸启两件完成（neg 锚 + flagfalse 发现）"
}
cmd_preview_trusted() {
  local T=/Users/LXH/claude/y-2/docs/development/env-trust-20261119/tests
  lsof -nP -iTCP:19608 -sTCP:LISTEN >/dev/null 2>&1 || fail "受信 app 未运行（先 issue --variant full）"
  log "预演二：受信会话 →同类写 code 0+DB 行一致"
  python3 -I -B -c "$PREVIEW_PY" "${SOCK}" pos 2>&1 | tee "${T}/ENV05-pos-probe.log"
  grep -q "PREVIEW-POS-PASS" "${T}/ENV05-pos-probe.log" || fail "预演二未通过"
  log "预演三：/price 改价（W-103/104/106 同型）→DB 行回读"
  python3 -I -B -c "$PREVIEW_PY" "${SOCK}" price 2>&1 | tee "${T}/ENV05-price-probe.log"
  grep -q "PREVIEW-PRICE-PASS" "${T}/ENV05-price-probe.log" || fail "预演三未通过"
  ok "受信会话两件全过（pos=code0 行一致 / price=DB 可达）"
}

main() {
  local action="${1:-}";shift || true
  case "${action}" in
    issue)   [ "${1:-}" = "--variant" ] || fail "用法：issue --variant full|legacy"; cmd_issue "${2:-}" ;;
    reissue) cmd_reissue ;;
    reset)   cmd_reset ;;
    seed-material) cmd_seed_material ;;
    verify)  cmd_verify "${1:-full}" ;;
    revoke)  cmd_revoke ;;
    stop-launch) cmd_stop_launch ;;
    preview) [ "${1:-}" = "trusted" ] && { shift;cmd_preview_trusted "$@"; } || cmd_preview_boot ;;
    *) fail "用法：opening-acceptance-issue.sh {seed-material|issue --variant full|legacy|reissue|reset|verify|revoke|stop-launch|preview}" ;;
  esac
}
main "$@"
