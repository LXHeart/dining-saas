#!/usr/bin/env python3
"""Create a fresh local test MySQL for a pre-registered owner-approved cycle.

No existing database/directory is reused, and no credentials are printed or saved
inside the repository. This command does not authorize special/physical suites.
"""
from __future__ import annotations
import argparse, datetime, fcntl, hashlib, json, os, pathlib, re, secrets
import shutil, socket, stat, subprocess, tempfile, time

PROJECT = pathlib.Path(__file__).resolve().parents[1]
REPO = PROJECT.parent
REGISTRY = PROJECT / 'scripts/backend-test-environments.json'
LOCK = REPO / '.e2e/backend-verification.lock'

def fail(message): raise SystemExit(message)
def sha(path): return hashlib.sha256(path.read_bytes()).hexdigest()
def now(): return datetime.datetime.now(datetime.timezone.utc).isoformat()
def write_json(path, value, mode=0o600):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False)+'\n'); path.chmod(mode)
def run(command, *, input=None, env=None, log=None):
    result = subprocess.run(command, input=input, env=env, text=True, capture_output=True)
    if log: log.write_text(result.stdout+result.stderr)
    if result.returncode: fail('Preparation step failed: '+pathlib.Path(command[0]).name+'; diagnostics retained privately')
    return result.stdout
def option(value): return '"'+str(value).replace('\\','\\\\').replace('"','\\"')+'"'

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cycle',required=True)
    parser.add_argument('--ddl',type=pathlib.Path,required=True)
    parser.add_argument('--evidence',type=pathlib.Path,required=True)
    args=parser.parse_args()
    registry=json.loads(REGISTRY.read_text()); entry=registry['cycles'].get(args.cycle)
    if not entry or entry.get('state')!='pending': fail('Cycle must have an owner-approved pending registration; existing instances are never overwritten')
    metadata=(REPO/entry['metadata']).resolve(); evidence=args.evidence.resolve(); ddl=args.ddl.resolve()
    if not metadata.is_relative_to(REPO/'.e2e/fixes') or metadata.exists(): fail('New registered metadata path required')
    if not evidence.is_relative_to(metadata.parent) or evidence.exists(): fail('Use a new evidence directory within the registered cycle')
    port=entry['port']; schema=entry['schema']
    if port in (3306,33060,3399,3407,3418,3467) or not 1024<port<65536: fail('Protected or invalid port')
    if not re.fullmatch(r'audit_[A-Za-z0-9_]+',schema): fail('Explicit audit schema required')
    if not re.fullmatch(r'y2-audit-[A-Za-z0-9-]+-',entry['rootPrefix']): fail('Invalid private root prefix')
    if not ddl.is_relative_to(REPO/'docs/db') or not ddl.is_file(): fail('Owner-reviewed repository DDL required')
    LOCK.parent.mkdir(parents=True,exist_ok=True)
    lock=LOCK.open('a')
    try: fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError: fail('Another verification command owns the Maven/database slot')
    with socket.socket() as probe:
        try: probe.bind(('127.0.0.1',port))
        except OSError: fail('Registered port is already occupied')
    evidence.mkdir(parents=True)
    private=pathlib.Path(tempfile.mkdtemp(prefix=entry['rootPrefix'])).resolve(); private.chmod(0o700)
    data=private/'data'; tls=private/'tls'; tls.mkdir(mode=0o700)
    state={'cycle':args.cycle,'root':str(private),'port':port,'schema':schema,'state':'preparing','startedAt':now()}
    write_json(evidence/'preparation.json',state,0o644)
    source=evidence/'source-ddl.sql'; shutil.copy2(ddl,source)
    sql=source.read_text().replace('`dining_saas`','`'+schema+'`')
    sql=re.sub(r'(?m)^USE dining_saas;', 'USE `'+schema+'`;', sql)
    install=evidence/'installed-ddl.sql'; install.write_text(sql)
    mysql=shutil.which('mysql'); mysqld=shutil.which('mysqld'); openssl=shutil.which('openssl'); keytool=shutil.which('keytool')
    if not all((mysql,mysqld,openssl,keytool)): fail('MySQL/OpenSSL/keytool executables are required')
    root_password=secrets.token_urlsafe(32); test_password=secrets.token_urlsafe(32); store_password=secrets.token_urlsafe(32)
    ca=tls/'ca.pem'; ca_key=tls/'ca-key.pem'; cert=tls/'server-cert.pem'; key=tls/'server-key.pem'; csr=tls/'server.csr'
    run([openssl,'req','-x509','-newkey','rsa:2048','-nodes','-days','14','-subj','/CN=Y2 isolated audit CA','-keyout',str(ca_key),'-out',str(ca)],log=tls/'ca-generation.log')
    run([openssl,'req','-newkey','rsa:2048','-nodes','-subj','/CN=127.0.0.1','-keyout',str(key),'-out',str(csr)],log=tls/'server-request.log')
    extensions=tls/'server.ext';extensions.write_text('subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n')
    run([openssl,'x509','-req','-in',str(csr),'-CA',str(ca),'-CAkey',str(ca_key),'-CAcreateserial','-days','14','-extfile',str(extensions),'-out',str(cert)],log=tls/'certificate.log')
    trust=tls/'truststore.p12'; env=os.environ.copy(); env['AUDIT_STORE_PASSWORD']=store_password
    run([keytool,'-importcert','-noprompt','-alias','isolated-audit-ca','-file',str(ca),'-keystore',str(trust),'-storetype','PKCS12','-storepass:env','AUDIT_STORE_PASSWORD'],env=env,log=tls/'truststore.log')
    wrong=tls/'unrelated-truststore.p12'
    run([keytool,'-genkeypair','-alias','unrelated-audit-ca','-dname','CN=Unrelated Audit CA','-keyalg','RSA','-keysize','2048','-validity','14','-ext','bc=ca:true','-storetype','PKCS12','-keystore',str(wrong),'-storepass:env','AUDIT_STORE_PASSWORD','-keypass:env','AUDIT_STORE_PASSWORD','-noprompt'],env=env,log=tls/'unrelated-truststore.log')
    for p in tls.iterdir(): p.chmod(0o600)
    initialize_log=private/'initialize.log'
    run([mysqld,'--no-defaults','--initialize-insecure','--datadir='+str(data)],log=initialize_log)
    sock=private/'mysql.sock'; pidfile=private/'mysql.pid'; error=private/'mysql-error.log'
    command=[mysqld,'--no-defaults','--datadir='+str(data),'--bind-address=127.0.0.1','--port='+str(port),
             '--mysqlx=OFF','--skip-name-resolve','--socket='+str(sock),'--pid-file='+str(pidfile),
             '--log-error='+str(error),'--default-time-zone=+08:00','--ssl-ca='+str(ca),
             '--ssl-cert='+str(cert),'--ssl-key='+str(key),'--daemonize']
    run(command,log=private/'start.log')
    for _ in range(100):
        if sock.exists() and pidfile.exists(): break
        time.sleep(.2)
    else: fail('New instance did not become ready; private diagnostics retained')
    root_cnf=private/'root.cnf';root_cnf.write_text('[client]\nuser=root\n');root_cnf.chmod(0o600)
    def root_sql(value):
        return run([mysql,'--defaults-file='+str(root_cnf),'--protocol=SOCKET','--socket='+str(sock),'-N','-B'],input=value)
    root_sql(install.read_text())
    root_sql(f"CREATE USER 'audit_test'@'127.0.0.1' IDENTIFIED BY '{test_password}';\nGRANT SELECT,INSERT,UPDATE,DELETE,CREATE TEMPORARY TABLES ON `{schema}`.* TO 'audit_test'@'127.0.0.1';\nALTER USER 'root'@'localhost' IDENTIFIED BY '{root_password}';\n")
    root_cnf.write_text('[client]\nuser=root\npassword='+option(root_password)+'\n');root_cnf.chmod(0o600)
    identity=root_sql(f'USE `{schema}`; SELECT DATABASE(),@@port,@@datadir,CURRENT_USER(),@@server_uuid,@@pid_file,@@socket;').strip().split('\t')
    if len(identity)!=7 or identity[0]!=schema or int(identity[1])!=port or pathlib.Path(identity[2]).resolve()!=data.resolve(): fail('New instance identity mismatch')
    pid=int(pidfile.read_text().strip())
    process=subprocess.check_output(['ps','-p',str(pid),'-o','uid=,lstart=,command='],text=True).strip()
    if not process.startswith(str(os.getuid())) or '--datadir='+str(data) not in process: fail('New instance process owner/command mismatch')
    credential=private/'test-environment.json'
    write_json(credential,{'jdbcUrl':f'jdbc:mysql://127.0.0.1:{port}/{schema}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&connectTimeout=3000&socketTimeout=5000',
                           'DINING_TEST_DB_USERNAME':'audit_test','DINING_TEST_DB_PASSWORD':test_password})
    tls_secret=tls/'tls-credentials.json';write_json(tls_secret,{'trustStorePassword':store_password})
    meta={'cycle':args.cycle,'state':'running-ddl-installed','createdAt':now(),'root':str(private),'data':str(data),
          'port':port,'socket':str(sock),'pidFile':str(pidfile),'pid':pid,'processIdentity':process,
          'ownerUid':os.getuid(),'errorLog':str(error),'startCommand':command,'serverUuid':identity[4],
          'schema':{'name':schema,'source':str(ddl.relative_to(REPO)),'sha256':sha(source),'installedSha256':sha(install),'copiedSql':str(install.relative_to(REPO))},
          'testCredentialFile':str(credential),'testUser':'audit_test','rootCredentialFile':str(root_cnf),
          'tls':{'state':'loaded','root':str(tls),'ca':str(ca),'serverCert':str(cert),'serverKey':str(key),'trustStore':str(trust),'wrongTrustStore':str(wrong),'trustStoreType':'PKCS12','credentialFile':str(tls_secret),
                 'publicHashes':{'ca':sha(ca),'serverCert':sha(cert),'trustStore':sha(trust)}}}
    metadata.parent.mkdir(parents=True,exist_ok=True);write_json(metadata,meta,0o644)
    entry.update(state='prepared',metadataSha256=sha(metadata),root=str(private),data=str(data),serverUuid=identity[4],pid=pid,ownerUid=os.getuid())
    write_json(REGISTRY,registry,0o644)
    state.update(state='prepared',finishedAt=now(),metadata=str(metadata.relative_to(REPO)),metadataSha256=sha(metadata),serverUuid=identity[4],pid=pid,sourceDdlSha256=sha(source),installedDdlSha256=sha(install),systemOrHistoricalDatabaseTouched=False)
    write_json(evidence/'preparation.json',state,0o644)
    print(json.dumps({'cycle':args.cycle,'state':'prepared','metadata':str(metadata),'port':port,'schema':schema,'pid':pid}))

if __name__=='__main__': main()
