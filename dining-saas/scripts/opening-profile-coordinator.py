"""One fixed initial Profile custody chain. No resume after failure or loss of the inherited lock.

No clone/import, arbitrary database, root override, retry over an existing database, or fallback is supported.
The source DDL is fixed through v421; v422 and coverage storage have never been installed by this collector.
The root must review the exact resulting custody and final package before issuance.
"""
from pathlib import Path
import datetime, fcntl, hashlib, json, os, re, secrets, stat, subprocess, sys, time, uuid

R=Path('/Users/LXH/claude/y-2')
B=R/'docs/history/20261208-before-unified/docs/development/saas-foundation/tests/DEV-SAAS-20261108-01'
CONTROL=Path('/Users/LXH/.codex/y2-local-control')
CYCLE='DEV-SAAS-20261108-01'
CYCLE_ROOT=Path('/tmp/y2-DEV-SAAS-20261108-01')
DATABASE='dining_saas_opening_owned005'
ORIGIN=CONTROL/'origins'/DATABASE
SOURCE=CONTROL/'bin/profile-source-ddl.sql'
SOURCE_HASH='e2cb438ec260b84dd141ad1c178894044ff399f5ed297f8157fb95be7ae4f4db'
PROBE=CONTROL/'bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
PROBE_RELATIVE='probe/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java'
JAVA=Path('/opt/homebrew/Cellar/openjdk@25/25.0.4/libexec/openjdk.jdk/Contents/Home/bin/java')
MYSQL=Path('/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql')
FORBIDDEN=('shop_rehearsal','shop_rehearsal_event','opening_coverage_environment','opening_source_coverage','opening_coverage_change')
MAX_BYTES=524288
EVENT_SEQUENCE=0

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
    argv=[str(MYSQL),'--no-defaults','--socket='+str(CYCLE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode']
    if db:argv.append(db)
    start=now();p=subprocess.run(argv,input=query.encode(),capture_output=True,timeout=90)
    result={'label':label,'startedAt':start,'completedAt':now(),'database':db,'sql':query,'exitCode':p.returncode,'stdout':p.stdout.decode(),'stderr':p.stderr.decode()}
    append_result(result)
    if p.returncode:raise RuntimeError('SQL failed: '+label)
    return result['stdout'].rstrip('\n')
def identity():
    raw=sql('SELECT @@server_uuid,@@port,@@socket,@@datadir,CURRENT_USER(),@@pid_file','server-identity').split('\t')
    assert len(raw)==6 and raw[1]=='3418' and raw[4]=='root@localhost'
    expected=CYCLE_ROOT.resolve(strict=True)
    assert Path(raw[2]).resolve(strict=True)==expected/'mysql.sock'
    assert Path(raw[3]).resolve(strict=True)==expected/'mysql-data'
    assert Path(raw[5]).resolve(strict=True)==expected/'mysql.pid'
    pid=Path(raw[5]).read_text().strip();assert re.fullmatch('[1-9][0-9]*',pid)
    result=subprocess.run([str(JAVA),'--source','17',str(ORIGIN/PROBE_RELATIVE),pid],capture_output=True,timeout=20)
    record(ORIGIN/'server-process-command.json',{'command':[str(JAVA),'--source','17',PROBE_RELATIVE,pid],'exitCode':result.returncode,'stderr':result.stderr.decode()})
    assert result.returncode==0
    process=json.loads(result.stdout);assert process['pid']==pid and Path(process['executable']).name=='mysqld'
    return {'serverUuid':raw[0],'port':int(raw[1]),'socket':raw[2],'dataDirectory':raw[3],'database':DATABASE,'account':raw[4]},process
def scoped_ddl(raw):
    text=raw.decode();marker='-- NEXT004-C0 v4.0.22 isolated simulation history\n';assert text.count(marker)==1
    text=text.split(marker)[0]
    text,count=re.subn(r'CREATE DATABASE IF NOT EXISTS `dining_saas`\n  DEFAULT CHARACTER SET utf8mb4\n  DEFAULT COLLATE utf8mb4_0900_ai_ci;','',text)
    assert count==1
    text,count=re.subn(r'^USE `?dining_saas`?;$','USE `'+DATABASE+'`;',text,flags=re.M);assert count==5,count
    assert not re.search(r'^CREATE DATABASE|^USE (?!`'+DATABASE+r'`;)',text,re.M)
    for name in FORBIDDEN:assert not re.search(r'\b'+name+r'\b',text),name
    assert re.search(r'CREATE TABLE shop_opening_material \(',text)
    return text.encode()
def snapshot():
    columns={}
    for line in sql('SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position','all-columns',DATABASE).splitlines():
        table,column=line.split('\t');assert re.fullmatch('[a-z][a-z0-9_]*',table) and re.fullmatch('[a-z][a-z0-9_]*',column)
        columns.setdefault(table,[]).append(column)
    assert len(columns)==92 and not set(FORBIDDEN)&set(columns),len(columns)
    directory(ORIGIN/'schema');result={}
    for table,cols in columns.items():
        create=sql('SHOW CREATE TABLE `'+table+'`','schema-'+table,DATABASE)
        record(ORIGIN/'schema'/(table+'.json'),{'table':table,'showCreate':create})
        rows=sql('SELECT JSON_ARRAY('+','.join('HEX(`'+column+'`)' for column in cols)+') FROM `'+table+'`','rows-'+table,DATABASE).splitlines()
        result[table]={'rows':len(rows),'hash':digest('\n'.join(sorted(rows)).encode())}
    return result
def create_origin():
    assert SOURCE.is_file() and digest(SOURCE.read_bytes())==SOURCE_HASH
    assert JAVA.resolve()==JAVA and MYSQL.resolve()==MYSQL
    directory(CONTROL);directory(CONTROL/'origins');directory(CONTROL/'locks')
    assert not ORIGIN.exists(),'Never retry a prior origin or existing database; preserve evidence for diagnosis.'
    directory(ORIGIN);directory(ORIGIN/'events');newfile(ORIGIN/'execution.jsonl',b'')
    source=SOURCE.read_bytes();collector=Path(__file__).read_bytes();probe=PROBE.read_bytes();ddl=scoped_ddl(source)
    parent=ORIGIN
    for part in Path(PROBE_RELATIVE).parent.parts:parent=parent/part;directory(parent)
    for name,raw in [('source-ddl.sql',source),('applied-v421.sql',ddl),('collector.py',collector),(PROBE_RELATIVE,probe)]:newfile(ORIGIN/name,raw)
    target,process=identity();origin_id=str(uuid.uuid4());started=now()
    existence=sql("SELECT schema_name FROM information_schema.schemata WHERE schema_name='"+DATABASE+"'",'before-existence')
    assert existence=='','Target already exists; no mutation was authorized for it.'
    writers=sql("SELECT ID FROM information_schema.processlist WHERE DB='"+DATABASE+"'",'before-writers');assert writers==''
    record(ORIGIN/'creation-intent.json',{'version':1,'evidenceType':'OWNED_NEW_DATABASE_INTENT','cycleId':CYCLE,'originId':origin_id,'target':target,'ownerUid':str(os.getuid()),'serverProcess':process,'startedAt':started,'collectorHash':digest(collector),'sourceDdlHash':digest(source),'appliedDdlHash':digest(ddl),'decisionId':'D-SAAS-DEV-001'})
    sql('CREATE DATABASE `'+DATABASE+'` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci','create-database')
    empty=sql('SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name','new-empty-schema',DATABASE);assert empty==''
    record(ORIGIN/'empty-schema.json',{'databaseExistedBefore':False,'createCompleted':True,'tables':[],'capturedAt':now()})
    sql(ddl.decode(),'apply-frozen-v421',DATABASE)
    after=snapshot();record(ORIGIN/'after-snapshot.json',after)
    assert sql('SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()','after-trigger-count',DATABASE)=='0'
    assert sql('SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE()','after-routine-count',DATABASE)=='0'
    assert sql("SELECT ID FROM information_schema.processlist WHERE DB='"+DATABASE+"' AND ID<>CONNECTION_ID()",'after-writers',DATABASE)==''
    assert digest(SOURCE.read_bytes())==digest(source) and digest(Path(__file__).read_bytes())==digest(collector) and digest(PROBE.read_bytes())==digest(probe)
    record(ORIGIN/'result.json',{'version':1,'evidenceType':'OWNED_NEW_DATABASE_RESULT','cycleId':CYCLE,'originId':origin_id,'target':target,'startedAt':started,'completedAt':now(),'tables':len(after),'rows':sum(v['rows'] for v in after.values()),'neverInstalledTables':list(FORBIDDEN),'boundary':'Origin facts only; no OwnedLegacyRecord, ELIGIBLE label, permit, application process or granted writer.'})
    files={str(p.relative_to(ORIGIN)):digest(p.read_bytes()) for p in sorted(ORIGIN.rglob('*')) if p.is_file()}
    record(ORIGIN/'manifest.json',{'version':1,'target':target,'collectorHash':digest(collector),'processProbeHash':digest(probe),'sourceDdlHash':digest(source),'files':files})
    return target,process,origin_id

# Fixed first-launch operations; matched literally by the Java custody verifier.
COLUMNS='SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position'
PROCESS_SQL="SELECT JSON_ARRAY(ID,USER,HOST,COALESCE(DB,''),COMMAND) FROM information_schema.processlist WHERE ID<>CONNECTION_ID() ORDER BY ID"
TRANSACTIONS_SQL='SELECT trx_id FROM information_schema.innodb_trx ORDER BY trx_id'
SEED_SQL="START TRANSACTION;\nINSERT INTO merchant(id,merchant_no,name,status) VALUES(899850300,'OWNED_PROFILE005','Profile local verification',1);\nINSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(899850301,899850300,'Profile local shop',1,0);\nINSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(899850302,899850300,'profile-local','launch-only-no-password',1,1,'ALL');\nCOMMIT;\n"
ACCOUNT_TEMPLATE="CREATE USER 'opening_profile005'@'127.0.0.1' IDENTIFIED BY <private-generated-password>;\nGRANT SELECT, LOCK TABLES ON `dining\\_saas\\_opening\\_owned005`.* TO 'opening_profile005'@'127.0.0.1';\nGRANT INSERT ON `dining_saas_opening_owned005`.`opening_request` TO 'opening_profile005'@'127.0.0.1';\nGRANT INSERT,UPDATE ON `dining_saas_opening_owned005`.`shop_opening_profile` TO 'opening_profile005'@'127.0.0.1';\nGRANT INSERT,UPDATE ON `dining_saas_opening_owned005`.`opening_source_revision` TO 'opening_profile005'@'127.0.0.1';\nGRANT INSERT ON `dining_saas_opening_owned005`.`admin_operation_log` TO 'opening_profile005'@'127.0.0.1';\n"
INVENTORY_SQL={'users': 'SELECT JSON_ARRAY(User,Host,plugin,account_locked,password_expired) FROM mysql.user ORDER BY User,Host', 'global': 'SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges ORDER BY GRANTEE,PRIVILEGE_TYPE', 'schema': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges ORDER BY GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE', 'table': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.table_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE', 'column': 'SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.column_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE', 'dynamic': 'SELECT JSON_ARRAY(USER,HOST,PRIV,WITH_GRANT_OPTION) FROM mysql.global_grants ORDER BY USER,HOST,PRIV', 'roles': 'SELECT JSON_ARRAY(FROM_USER,FROM_HOST,TO_USER,TO_HOST,WITH_ADMIN_OPTION) FROM mysql.role_edges ORDER BY FROM_USER,FROM_HOST,TO_USER,TO_HOST', 'defaults': 'SELECT JSON_ARRAY(USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST) FROM mysql.default_roles ORDER BY USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST', 'proxies': 'SELECT JSON_ARRAY(User,Host,Proxied_user,Proxied_host,With_grant) FROM mysql.proxies_priv ORDER BY User,Host,Proxied_user,Proxied_host'}
METADATA_SQL={'triggers': 'SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name', 'routines': 'SELECT routine_name FROM information_schema.routines WHERE routine_schema=DATABASE() ORDER BY routine_name', 'events': 'SELECT event_name FROM information_schema.events WHERE event_schema=DATABASE() ORDER BY event_name', 'views': 'SELECT table_name FROM information_schema.views WHERE table_schema=DATABASE() ORDER BY table_name'}

SCRIPT=CONTROL/'bin/opening-profile-coordinator.py'
LAUNCHER=CONTROL/'bin/opening-local-launcher.py'
PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/bin/python3.14')
ACTUAL_PYTHON=Path('/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python')
LOCK_FD=198
ACCOUNT='opening_profile005'
ACCOUNT_HOST='127.0.0.1'
MROOT=None
LOCK_IDENTITY=None
FROZEN={}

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

def readref(ref):
    path=secure_relative(ref['relativePath']);raw=path.read_bytes()
    assert len(raw)==ref['bytes'] and digest(raw)==ref['sha256']
    return raw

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
    # A prior failed attempt cannot be silently reused, even when the database was not created.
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
    argv=[str(MYSQL),'--no-defaults','--socket='+str(CYCLE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode']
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
    assert len(columns)==92 and not set(FORBIDDEN)&set(columns)
    for table,cols in columns.items():
        events.append(msql('SHOW CREATE TABLE `'+table+'`','schema-'+table,label+'/schema-'+table+'.json',DATABASE)[0])
        events.append(msql('SELECT JSON_ARRAY('+','.join('HEX(`'+c+'`)' for c in cols)+') FROM `'+table+'`','rows-'+table,label+'/rows-'+table+'.json',DATABASE)[0])
    for name,query in sorted(METADATA_SQL.items()):
        ref,out=msql(query,name,label+'/'+name+'.json',DATABASE);assert out=='';events.append(ref)
    ref,out=msql('SELECT @@event_scheduler','scheduler',label+'/scheduler.json');assert out=='OFF\n';events.append(ref)
    return mrecord(label+'/snapshot.json',{'version':1,'evidenceType':'PROFILE_DATABASE_SNAPSHOT_V1','target':target,'startedAt':start,'completedAt':now(),'events':events})

def account_inventory(label):
    start=now();queries={}
    for name,query in sorted(INVENTORY_SQL.items()):queries[name]=msql(query,name,label+'/'+name+'.json')[0]
    return mrecord(label+'/inventory.json',{'version':1,'evidenceType':'PROFILE_ACCOUNT_INVENTORY_V1','startedAt':start,'completedAt':now(),'queries':queries})

def prepare_account():
    before=account_inventory('before-account')
    # A random, private credential is never stored in process arguments or public evidence.
    password=secrets.token_urlsafe(36)
    raw=ACCOUNT_TEMPLATE.replace('<private-generated-password>',"'"+password+"'").encode()
    directory(CONTROL/'private');newfile(CONTROL/'private/profile-owned005-password',password.encode())
    held();start=now()
    done=subprocess.run([str(MYSQL),'--no-defaults','--socket='+str(CYCLE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode'],input=raw,capture_output=True,timeout=30)
    end=now()
    # MySQL errors may echo SQL. Preserve only the exit status and exact input hash, never the password or stderr.
    execution=mrecord('account-execution.json',{'version':1,'evidenceType':'PROFILE_ACCOUNT_EXECUTION_V1','command':[str(MYSQL),'--no-defaults','--socket='+str(CYCLE_ROOT/'mysql.sock'),'-uroot','-N','-B','--raw','--binary-mode'],'templateHash':digest(ACCOUNT_TEMPLATE.encode()),'credentialHash':digest(password.encode()),'actualInputHash':digest(raw),'startedAt':start,'completedAt':end,'exitCode':done.returncode,'stdoutHash':digest(done.stdout),'stderrHash':digest(done.stderr)})
    assert done.returncode==0;held();after=account_inventory('after-account')
    ref=mrecord('account.json',{'version':1,'evidenceType':'PROFILE_ACCOUNT_PREPARATION_V1','templateHash':digest(ACCOUNT_TEMPLATE.encode()),'actualInputHash':digest(raw),'startedAt':start,'completedAt':end,'exitCode':0,'execution':execution,'beforeInventory':before,'afterInventory':after})
    return ref,password

def process_identity(pid):
    result=subprocess.run([str(JAVA),'--source','17',str(PROBE),str(pid)],capture_output=True,timeout=20)
    assert result.returncode==0;value=json.loads(result.stdout);assert value['pid']==str(pid)
    return value

def process_inventory(self_process,server):
    connections,raw=msql(PROCESS_SQL,'all-connections','connections.json')
    transactions,tx=msql(TRANSACTIONS_SQL,'all-transactions','transactions.json');assert tx==''
    # The verifier checks grants for every connected user, independently of its current database.
    relevant=[process_identity(int(self_process['pid'])),process_identity(int(server['pid']))]
    assert relevant==[self_process,server]
    command=['/bin/ps','-wwaxo','pid=,ppid=,comm='];start=now()
    observed=subprocess.run(command,capture_output=True,timeout=10)
    operating=mrecord('os-processes.json',{'version':1,'evidenceType':'PROFILE_OS_PROCESSES_V1','command':command,'startedAt':start,'completedAt':now(),'exitCode':observed.returncode,'stdout':observed.stdout.decode(),'stderrHash':digest(observed.stderr)})
    assert observed.returncode==0
    known={self_process['pid'],server['pid']};others=[]
    for line in observed.stdout.decode().splitlines():
        fields=line.strip().split(None,2);assert len(fields)==3
        name=Path(fields[2]).name.lower()
        if fields[0] not in known and (name=='java' or name.startswith(('python','mysql'))):
            actual=process_identity(int(fields[0]));assert actual['parentPid']==fields[1] and actual['startedAt']<=start
            others.append(actual)
    return mrecord('processes.json',{'version':1,'evidenceType':'PROFILE_PROCESS_INVENTORY_V1','capturedAt':now(),'connections':connections,'transactions':transactions,'operatingSystem':operating,'relevantProcesses':relevant,'otherProcesses':others})

def prepare_custody(acquired,target,server,self_process):
    global MROOT
    session=str(uuid.uuid4());directory(CONTROL/'custody');MROOT=CONTROL/'custody'/session;directory(MROOT)
    before=db_image('before',target)
    seed,out=msql(SEED_SQL,'profile-seed','seed.json',DATABASE);assert out==''
    after=db_image('after',target);account,password=prepare_account();final=db_image('final',target)
    processes=process_inventory(self_process,server)
    origin=json.loads((ORIGIN/'result.json').read_bytes())
    app_target=dict(target);app_target['account']=ACCOUNT+'@'+ACCOUNT_HOST
    local_host={'hostRecordId':session,'ownerUid':str(os.getuid()),'cycleRoot':str(CYCLE_ROOT.resolve()),'serverPid':server['pid'],'serverStartedAt':server['startedAt']}
    ref=mrecord('custody.json',{'version':1,'evidenceType':'OWNED_PROFILE_CUSTODY_V1','cycleId':CYCLE,'originManifestHash':digest((ORIGIN/'manifest.json').read_bytes()),'target':app_target,'localHost':local_host,'coordinatorHash':digest(SCRIPT.read_bytes()),'maintenanceSessionId':session,'coordinatorProcess':self_process,'lock':LOCK_IDENTITY,'acquiredAt':acquired,'intervalStart':origin['completedAt'],'intervalEnd':now(),'beforeSeed':before,'seedEvent':seed,'afterSeed':after,'accountPreparation':account,'finalSnapshot':final,'processInventory':processes})
    return ref,password

def wait_approval(custody):
    deadline=time.monotonic()+840;path=CONTROL/'approvals/profile-owned005.json'
    print(json.dumps({'status':'WAITING_FOR_EXACT_PACKAGE_APPROVAL','custody':custody,'origin':str(ORIGIN),'coordinatorPid':str(os.getpid())}),flush=True)
    while not path.exists():
        held();assert time.monotonic()<deadline;time.sleep(0.5)
    held();secure(path,False);approval=json.loads(path.read_bytes())
    assert approval['custodyEvidence']==custody and approval['coordinatorHash']==digest(SCRIPT.read_bytes())
    assert approval['launcherHash']==digest(LAUNCHER.read_bytes()) and approval['expiresAt']>now()
    package=json.loads(readref(approval['packageEvidence']));jar=secure_relative('packages/'+package['jarHash']+'.jar')
    assert digest(jar.read_bytes())==package['jarHash'];FROZEN[path]=digest(path.read_bytes());FROZEN[jar]=package['jarHash']
    return jar

def issue_and_exec(jar,password):
    held()
    env={'PATH':str(JAVA.parent)+':/usr/bin:/bin','LANG':'en_US.UTF-8','TZ':'Asia/Shanghai'}
    result=subprocess.run([str(JAVA),'-XX:+DisableAttachMechanism','-jar',str(jar),'--opening-profile-issue'],capture_output=True,timeout=45,env=env)
    mrecord('issuer-result.json',{'exitCode':result.returncode,'stdoutHash':digest(result.stdout),'stderrHash':digest(result.stderr),'completedAt':now()})
    assert result.returncode==0
    release=json.loads(result.stdout);assert release['status']=='PROFILE_PREPARED' and re.fullmatch('[0-9a-f-]{36}',release['launchId'])
    held();os.set_inheritable(LOCK_FD,True);env['SPRING_DATASOURCE_PASSWORD']=password
    # No close, unlock, fork or reopening occurs between the final check and replacement of this process.
    os.execve(PYTHON,[str(PYTHON),'-I','-B',str(LAUNCHER),'--launch-id',release['launchId']],env)
    raise AssertionError('exec returned')

def main():
    acquired=False
    try:
        assert sys.argv==[str(SCRIPT),'--start'] and Path(sys.executable).resolve()==PYTHON and sys.flags.isolated==1 and sys.flags.dont_write_bytecode==1
        for path in [SCRIPT,LAUNCHER,SOURCE,PROBE]:secure(path,False);FROZEN[path]=digest(path.read_bytes())
        assert not (CONTROL/'approvals/profile-owned005.json').exists()
        acquired_at=acquire();acquired=True;self_process=process_identity(os.getpid());assert self_process['executable']==str(ACTUAL_PYTHON)
        target,server,origin_id=create_origin();held();custody,password=prepare_custody(acquired_at,target,server,self_process)
        jar=wait_approval(custody);issue_and_exec(jar,password)
    except Exception as error:
        # The fixed output contains no SQL, process arguments or credentials. Preserve all partial state.
        status={'status':'REJECTED','reason':'COV_ENVIRONMENT_UNTRUSTED','errorType':type(error).__name__,'at':now()}
        sys.stderr.write(json.dumps(status)+'\n')
        if MROOT is not None and not (MROOT/'failure.json').exists():record(MROOT/'failure.json',status)
        return 2
    finally:
        if acquired:os.close(LOCK_FD)

if __name__=='__main__':sys.exit(main())
