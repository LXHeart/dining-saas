#!/usr/bin/env python3
"""Focused author checks for environment admission; no business SQL or DDL.

Negative registrations are injected into the imported consumer only. The CLI
has no alternate-registry option, and the actual owner registry is unchanged.
"""
from __future__ import annotations
import argparse, copy, fcntl, importlib.util, json, os, pathlib, shutil, subprocess, tempfile

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--environment',required=True,type=pathlib.Path)
    parser.add_argument('--evidence',required=True,type=pathlib.Path)
    args=parser.parse_args(); output=args.evidence.resolve();output.mkdir(parents=True,exist_ok=False)
    script=pathlib.Path(__file__).with_name('verify-backend.py').resolve()
    spec=importlib.util.spec_from_file_location('tested_runner',script);runner=importlib.util.module_from_spec(spec);spec.loader.exec_module(runner)
    metadata=args.environment.resolve(); real_registry=runner.REGISTRY
    original_meta=metadata.read_bytes(); original_registry=real_registry.read_bytes()
    meta=runner.registered_environment(metadata); entry=json.loads(original_registry)['cycles'][meta['cycle']]
    results=[]
    def rejected(name, invoke, expected):
        try: invoke()
        except SystemExit as e:
            message=str(e)
            if expected not in message: raise AssertionError(name+': wrong rejection '+message)
            results.append({'case':name,'result':'PASS','rejection':message})
        else: raise AssertionError(name+': unexpectedly accepted')
    with tempfile.TemporaryDirectory(prefix='audit-runner-negative-') as temp:
        private=pathlib.Path(temp); private.chmod(0o700)
        arbitrary=private/'arbitrary.json';arbitrary.write_bytes(original_meta)
        rejected('arbitrary-json',lambda:runner.registered_environment(arbitrary),'not owner-registered')
        negative_registry=private/'registry.json'
        def case(name, change, expected, *, live=False):
            m=copy.deepcopy(meta);e=copy.deepcopy(entry);change(m,e)
            path=output/(name+'-metadata.json');path.write_text(json.dumps(m,indent=2)+'\n')
            e['metadata']=str(path.relative_to(runner.REPO));e['metadataSha256']=runner.sha(path)
            negative_registry.write_text(json.dumps({'cycles':{m['cycle']:e}}))
            runner.REGISTRY=negative_registry
            evidence=output/name;evidence.mkdir()
            try: rejected(name,lambda:runner.database_environment(path,evidence) if live else runner.registered_environment(path),expected)
            finally:runner.REGISTRY=real_registry
        bad=output/'changed-metadata.json';bad.write_bytes(original_meta+b'\n')
        reg={'cycles':{meta['cycle']:{**entry,'metadata':str(bad.relative_to(runner.REPO))}}};negative_registry.write_text(json.dumps(reg));runner.REGISTRY=negative_registry
        rejected('changed-metadata-hash',lambda:runner.registered_environment(bad),'differs from producer output');runner.REGISTRY=real_registry
        case('stale-pid',lambda m,e:(m.update(pid=os.getpid()),e.update(pid=os.getpid())),'PID file differs')
        case('wrong-generation',lambda m,e:m.update(processIdentity='stale generation'),'process generation differs')
        case('protected-port',lambda m,e:(m.update(port=3306),e.update(port=3306)),'Historical/system ports')
        case('wrong-schema-registration',lambda m,e:m['schema'].update(name='unregistered_schema'),'Cycle/schema differs')
        case('wrong-data-registration',lambda m,e:m.update(data=str(private/'not-the-data')),'Registered data differs')
        case('wrong-live-uuid',lambda m,e:(m.update(serverUuid='00000000-0000-0000-0000-000000000000'),e.update(serverUuid='00000000-0000-0000-0000-000000000000')),'Live database identity does not match',live=True)
        credential=private/'unsafe-credentials.json';shutil.copy2(meta['testCredentialFile'],credential);credential.chmod(0o644)
        case('credential-mode',lambda m,e:m.update(testCredentialFile=str(credential)),'mode 0600',live=True)
        credential.chmod(0o600);secrets=json.loads(credential.read_text());secrets['jdbcUrl']=secrets['jdbcUrl'].replace('/'+meta['schema']['name']+'?','/wrong_schema?');credential.write_text(json.dumps(secrets));credential.chmod(0o600)
        case('wrong-jdbc-schema',lambda m,e:m.update(testCredentialFile=str(credential)),'JDBC URL must match',live=True)
        credential.unlink()
    runner.LOCK.parent.mkdir(parents=True,exist_ok=True)
    with runner.LOCK.open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        r=subprocess.run(['python3',str(script),'--layer','compile','--run-dir',str(output/'must-not-run')],capture_output=True,text=True)
        assert r.returncode!=0 and 'Another verification command owns' in r.stderr and not (output/'must-not-run').exists()
        results.append({'case':'cross-cycle-lock','result':'PASS','rejection':r.stderr.strip()})
    assert metadata.read_bytes()==original_meta and real_registry.read_bytes()==original_registry
    # No secrets are saved in the evidence; copied metadata contains paths only.
    summary={'scope':'author focused admission negatives; actual live identity query only, no business writes',
             'checks':results,'pass':len(results),'fail':0,'actualRegistryUnchanged':True,'actualMetadataUnchanged':True,
             'consumerSha256':runner.sha(script),'metadataSha256':runner.sha(metadata)}
    (output/'results.json').write_text(json.dumps(summary,indent=2)+'\n')
    print(json.dumps({'pass':len(results),'fail':0,'evidence':str(output)}))

if __name__=='__main__':main()
