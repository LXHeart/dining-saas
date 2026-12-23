#!/usr/bin/env python3
"""Repeatable backend compile/test entry. Never chooses a database implicitly."""
from __future__ import annotations
import argparse, datetime, fcntl, hashlib, importlib.util, json, os, pathlib, re, shutil, stat, subprocess, sys, tempfile

PROJECT = pathlib.Path(__file__).resolve().parents[1]
REPO = PROJECT.parent
CATALOG = PROJECT/'scripts/backend-test-layers.json'
REGISTRY = PROJECT/'scripts/backend-test-environments.json'
LOCK = REPO/'.e2e/backend-verification.lock'

def fail(message):
    raise SystemExit(message)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def selection(layer, selectors):
    """An exact reviewed catalog is a scope boundary, not an SQL safety analyzer."""
    catalog=json.loads(CATALOG.read_text())
    module=importlib.util.spec_from_file_location('test_inventory',PROJECT/'scripts/test-mode-inventory.py')
    inventory=importlib.util.module_from_spec(module);module.loader.exec_module(inventory)
    classes={c['class']:c for c in inventory.inventory(PROJECT/'src/test/java')['classes']}
    chosen=[]
    for selector in selectors.split(','):
        if not re.fullmatch(r'[A-Za-z_]\w*(?:#[A-Za-z_]\w*(?:\+[A-Za-z_]\w*)*)?',selector):
            fail('Use exact Class or Class#method+method selectors; patterns/exclusions are not accepted')
        name,_,methods=selector.partition('#')
        item=classes.get(name)
        if not item or item['abstract'] or not item['effectiveTests']:fail('Unknown or non-executable test class: '+name)
        entry=catalog['suites'].get(name)
        if not entry or entry['layer']!=layer:fail('Suite is not reviewed for layer '+layer+': '+name+'; consult backend-test-layers.json')
        available={m['name'] for m in item['effectiveTests']}
        if methods and not set(methods.split('+'))<=available:fail('Unknown method in selector: '+selector)
        chosen.append({'selector':selector,'classification':entry})
    return chosen

def registered_environment(metadata_path):
    """The reviewed registry pins producer output; metadata never registers itself."""
    registry = json.loads(REGISTRY.read_text())
    candidates = [(cycle, entry) for cycle, entry in registry['cycles'].items()
                  if (REPO/entry['metadata']).resolve() == metadata_path]
    if len(candidates) != 1:
        fail('Environment is not owner-registered; arbitrary JSON is not authority')
    cycle, entry = candidates[0]
    if entry.get('state') != 'prepared' or entry.get('metadataSha256') != sha(metadata_path):
        fail('Registered environment is unprepared or metadata differs from producer output')
    meta = json.loads(metadata_path.read_text())
    for key in ('root','data','port','serverUuid','pid','ownerUid'):
        if meta.get(key) != entry.get(key): fail('Registered '+key+' differs from producer output')
    if meta.get('cycle') != cycle or meta['schema']['name'] != entry['schema']:
        fail('Cycle/schema differs from owner registration')
    if meta['port'] in (3306,33060,3399,3407,3418,3467) or meta.get('state') != 'running-ddl-installed':
        fail('Historical/system ports or an unprepared instance are not allowed')
    root, data = pathlib.Path(meta['root']), pathlib.Path(meta['data'])
    if (root.is_symlink() or root.resolve().is_relative_to(REPO) or
            not root.name.startswith(entry['rootPrefix']) or data.resolve().parent != root.resolve() or
            stat.S_IMODE(root.stat().st_mode) != 0o700 or root.stat().st_uid != os.getuid() or
            meta['ownerUid'] != os.getuid() or data.stat().st_uid != os.getuid()):
        fail('Private instance root/data ownership does not match registration')
    pid_file = pathlib.Path(meta['pidFile'])
    if not pid_file.resolve().is_relative_to(root.resolve()) or int(pid_file.read_text().strip()) != meta['pid']:
        fail('Live PID file differs from registered instance')
    process = subprocess.run(['ps','-p',str(meta['pid']),'-o','uid=,lstart=,command='],capture_output=True,text=True)
    if process.returncode or process.stdout.strip() != meta['processIdentity']:
        fail('Live database process generation differs from producer output')
    return meta


def private_file(path, description):
    if (path.is_symlink() or path.resolve().is_relative_to(REPO) or not path.is_file() or
            stat.S_IMODE(path.stat().st_mode) != 0o600 or path.stat().st_uid != os.getuid()):
        fail(description+' must be owner-owned, outside the repository and mode 0600')
    return path.resolve()


def clean_environment():
    env = os.environ.copy()
    for key in list(env):
        if key.startswith(('DINING_TEST_DB_','SPRING_DATASOURCE_','DINING_AUDIT_')): env.pop(key)
    return env


def database_environment(metadata_path, run_dir, production_tls=False):
    meta = registered_environment(metadata_path)
    credential = private_file(pathlib.Path(meta['testCredentialFile']), 'Credentials')
    secrets = json.loads(credential.read_text())
    match = re.fullmatch(r'jdbc:mysql://127\.0\.0\.1:(\d+)/([A-Za-z0-9_]+)(?:\?.*)?', secrets['jdbcUrl'])
    if not match or int(match[1]) != meta['port'] or match[2] != meta['schema']['name']:
        fail('JDBC URL must match the explicit loopback instance and schema metadata')
    for value in (secrets['DINING_TEST_DB_USERNAME'], secrets['DINING_TEST_DB_PASSWORD']):
        if '\n' in value or '\r' in value:
            fail('Unexpected multiline database credential')
    env = clean_environment()
    env.update(DINING_TEST_DB_URL=secrets['jdbcUrl'],
               DINING_TEST_DB_USERNAME=secrets['DINING_TEST_DB_USERNAME'],
               DINING_TEST_DB_PASSWORD=secrets['DINING_TEST_DB_PASSWORD'])
    env.update(SPRING_DATASOURCE_URL=secrets['jdbcUrl'],
               SPRING_DATASOURCE_USERNAME=secrets['DINING_TEST_DB_USERNAME'],
               SPRING_DATASOURCE_PASSWORD=secrets['DINING_TEST_DB_PASSWORD'])
    redactions = [secrets['DINING_TEST_DB_PASSWORD']]
    tls_options = []
    if production_tls:
        tls = meta.get('tls', {})
        if tls.get('state') != 'loaded': fail('Production tests require owner-prepared TLS metadata')
        tls_credential = private_file(pathlib.Path(tls['credentialFile']), 'TLS credentials')
        truststore = private_file(pathlib.Path(tls['trustStore']), 'TLS truststore')
        tls_secret = json.loads(tls_credential.read_text())['trustStorePassword']
        if not truststore.is_file() or not tls_secret or '\n' in tls_secret or '\r' in tls_secret:
            fail('Invalid prepared TLS inputs')
        # Replace transport-only URL options, retaining encoding/timezone and explicit target.
        import urllib.parse
        prefix, _, query = secrets['jdbcUrl'].partition('?')
        options = dict(urllib.parse.parse_qsl(query))
        for key in ('useSSL','requireSSL','verifyServerCertificate','allowPublicKeyRetrieval','sslMode',
                    'trustCertificateKeyStoreUrl','trustCertificateKeyStoreType','trustCertificateKeyStorePassword','fallbackToSystemTrustStore'):
            options.pop(key, None)
        options.update(sslMode='VERIFY_IDENTITY',allowPublicKeyRetrieval='false',fallbackToSystemTrustStore='false')
        url = prefix + '?' + urllib.parse.urlencode(options)
        env.update(DINING_TEST_DB_URL=url,SPRING_DATASOURCE_URL=url,DINING_AUDIT_JDBC_URL=url,
                   DINING_AUDIT_TLS_TRUSTSTORE_URL=truststore.as_uri(),DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD=tls_secret,
                   DINING_AUDIT_DATADIR=meta['data'].rstrip('/')+'/',DINING_AUDIT_RUNTIME='true',
                   DINING_AUDIT_EXPECTED_PORT=str(meta['port']),DINING_AUDIT_EXPECTED_SCHEMA=meta['schema']['name'],
                   DINING_AUDIT_EXPECTED_UUID=meta['serverUuid'])
        if tls.get('wrongTrustStore'):
            wrong_store=private_file(pathlib.Path(tls['wrongTrustStore']), 'Unrelated test truststore')
            env['DINING_AUDIT_WRONG_TRUSTSTORE_URL']=wrong_store.as_uri()
        runtime_evidence=run_dir/'runtime';runtime_evidence.mkdir()
        env['DINING_AUDIT_RUNTIME_EVIDENCE']=str(runtime_evidence)
        tls_options=['--ssl-mode=VERIFY_IDENTITY','--ssl-ca='+tls['ca']]
        redactions.append(tls_secret)
    mysql = shutil.which('mysql') or '/opt/homebrew/opt/mysql/bin/mysql'
    def option(value):
        return '"' + str(value).replace('\\', '\\\\').replace('"', '\\"') + '"'
    with tempfile.TemporaryDirectory(prefix='dining-test-credentials-') as temporary:
        cnf = pathlib.Path(temporary)/'client.cnf'
        cnf.write_text('[client]\nuser='+option(secrets['DINING_TEST_DB_USERNAME'])+'\npassword='+option(secrets['DINING_TEST_DB_PASSWORD'])+'\n')
        cnf.chmod(0o600)
        checked = subprocess.run([mysql, '--defaults-extra-file='+str(cnf), '--protocol=TCP', '-h', '127.0.0.1', '-P', str(meta['port']), '-D', match[2], '-N', '-B', *tls_options, '-e', 'SELECT DATABASE(),@@port,@@datadir,CURRENT_USER(),@@server_uuid,@@pid_file,@@socket'], capture_output=True, text=True)
    if checked.returncode:
        fail('Database identity query failed (credentials and server diagnostics withheld)')
    identity = checked.stdout.strip().split('\t')
    if (len(identity)!=7 or identity[0]!=match[2] or int(identity[1])!=meta['port'] or
            pathlib.Path(identity[2]).resolve()!=pathlib.Path(meta['data']).resolve() or
            identity[3]!=secrets['DINING_TEST_DB_USERNAME']+'@127.0.0.1' or identity[4]!=meta['serverUuid'] or
            pathlib.Path(identity[5]).resolve()!=pathlib.Path(meta['pidFile']).resolve() or
            pathlib.Path(identity[6]).resolve()!=pathlib.Path(meta['socket']).resolve()):
        fail('Live database identity does not match metadata')
    (run_dir/'database-identity.json').write_text(json.dumps({'database':identity[0], 'port':int(identity[1]), 'datadir':identity[2], 'currentUser':identity[3], 'serverUuid':identity[4], 'pid':meta['pid'], 'cycle':meta['cycle'], 'metadataSha256':sha(metadata_path), 'schemaInstallSha256':meta['schema']['sha256']},indent=2)+'\n')
    return env, redactions

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--layer',choices=['compile','logic','mysql','special'],required=True)
    p.add_argument('--tests',help='Explicit Surefire selectors; never inferred for database suites')
    p.add_argument('--environment',type=pathlib.Path,help='Owner-approved isolated MySQL metadata JSON')
    p.add_argument('--special-ready',type=pathlib.Path,help='Required physical-fixture readiness receipt for special suites')
    p.add_argument('--run-dir',type=pathlib.Path,required=True)
    a=p.parse_args()
    if a.layer!='compile' and not a.tests: fail('--tests is required for every executed suite')
    if a.layer=='compile' and a.tests: fail('Compilation checks every source; --tests is not applicable')
    if a.layer in ('mysql','special') and not a.environment: fail('Database suite requires --environment')
    if a.layer=='special': fail('BLOCKED: no owner-approved dedicated physical-fixture environment is registered for this cycle; an arbitrary --special-ready file is not authority')
    if a.special_ready: fail('--special-ready is not applicable to ordinary layers')
    if a.layer in ('logic','compile') and a.environment: fail('Do not bind a database to logic or compilation')
    selected=[] if a.layer=='compile' else selection(a.layer,a.tests)
    if a.run_dir.exists(): fail('Run directory already exists; use a new run id')
    LOCK.parent.mkdir(parents=True,exist_ok=True)
    lock=LOCK.open('a')
    try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:fail('Another verification command owns the Maven/database slot')
    a.run_dir.mkdir(parents=True)
    a.run_dir=a.run_dir.resolve()
    env=clean_environment(); redactions=[]
    if a.layer in ('mysql','special'): env,redactions=database_environment(a.environment.resolve(),a.run_dir,any(item['classification'].get('productionTls',False) for item in selected))
    # No DB identity is available to logic tests. Accidental Spring/MySQL tests fail closed.
    if a.layer=='logic': env['DINING_TEST_DB_URL']='jdbc:mysql://127.0.0.1:1/UNCONFIGURED'
    snapshot=a.run_dir/'source'
    snapshot.mkdir()
    shutil.copytree(PROJECT/'scripts',snapshot/'scripts',ignore=shutil.ignore_patterns('__pycache__'))
    shutil.copy2(PROJECT/'pom.xml',snapshot/'pom.xml')
    shutil.copytree(PROJECT/'src',snapshot/'src')
    # Explicit external fixtures are copied into the executed snapshot, not read from a mutable checkout.
    fixture_inputs=sorted({name for item in selected for name in item['classification'].get('inputs',[])})
    for name in fixture_inputs:
        source=(REPO/name).resolve()
        if not source.is_relative_to(REPO) or not source.is_file() or pathlib.Path(name).is_absolute() or '..' in pathlib.Path(name).parts:
            fail('Invalid catalog fixture input: '+name)
        destination=snapshot/name; destination.parent.mkdir(parents=True,exist_ok=True); shutil.copy2(source,destination)
    paths=[x for x in snapshot.rglob('*') if x.is_file()]
    (a.run_dir/'source-manifest.json').write_text(json.dumps({str(x.relative_to(snapshot)):sha(x) for x in sorted(paths)},indent=2)+'\n')
    command=['mvn','-T1','-B','-Dstyle.color=never','-DargLine=-Dnet.bytebuddy.experimental=true']
    command+=['-DskipTests','test-compile'] if a.layer=='compile' else ['-Dtest='+a.tests,'-DfailIfNoTests=true','test']
    record={'layer':a.layer,'command':command,'cwd':str(snapshot),'startedAt':datetime.datetime.now().astimezone().isoformat(),'head':subprocess.check_output(['git','rev-parse','HEAD'],cwd=REPO,text=True).strip(),'selection':selected,'catalogSha256':sha(CATALOG),'environmentRegistrySha256':sha(REGISTRY),'fixtureInputs':fixture_inputs,'specialReady':None}
    (a.run_dir/'command.json').write_text(json.dumps(record,indent=2)+'\n')
    with (a.run_dir/'maven.log').open('w') as log:
        process=subprocess.Popen(command,cwd=snapshot,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        for line in process.stdout:
            for secret in redactions: line=line.replace(secret,'[REDACTED]')
            log.write(line);log.flush()
        code=process.wait()
    reports=snapshot/'target/surefire-reports'
    if reports.exists(): shutil.copytree(reports,a.run_dir/'surefire')
    (a.run_dir/'exit-code.txt').write_text(str(code)+'\n')
    record.update(finishedAt=datetime.datetime.now().astimezone().isoformat(),exitCode=code)
    (a.run_dir/'command.json').write_text(json.dumps(record,indent=2)+'\n')
    print(json.dumps({'runDir':str(a.run_dir),'layer':a.layer,'exitCode':code}))
    return code

if __name__=='__main__': sys.exit(main())
