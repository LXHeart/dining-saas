#!/usr/bin/env python3
"""Export a self-contained source candidate, never dependencies or private runtime state.

Uses filesystem contents (including untracked source), not a business-file allowlist.
Historical copied projects, build output and private evidence are classified separately.
Only directly cited external evidence is hashed; the large historical trees are not copied.
"""
from pathlib import Path
import argparse
import collections
import hashlib
import importlib.util
import json
import os
import re
import shutil
import subprocess
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
APPS = ('dining-saas', 'dining-admin', 'dining-platform', 'dining-miniapp')
CACHE_DIRS = {'.git', '.e2e', '.delivery', '.playwright-mcp', '.workbuddy', '.zcode',
              'node_modules', 'target', '__pycache__', '.vite', '.idea'}
PRIVATE_SUFFIXES = {'.pem', '.key', '.p12', '.pfx', '.jks', '.keystore'}
# User/package-manager credential stores are not required to reproduce public builds.
# Use separately supplied package-manager credentials when installing dependencies.
PRIVATE_CONFIG_NAMES = {'.npmrc', '.yarnrc', '.yarnrc.yml', '.netrc', '_netrc', '.pypirc'}
PUBLIC_PRODUCTION_ENV = Path('dining-admin/.env.production')
BINARY_SUFFIXES = {'.class', '.jar', '.war', '.pyc', '.pyo', '.zip', '.gz', '.tar', '.bin'}
REFERENCE_INDEX = Path('docs/testing/external-evidence.json')


def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n')


def classify(path, is_dir=False):
    parts, name = path.parts, path.name
    if parts[:2] == ('docs', 'history') and is_dir and len(parts) > 2:
        return 'historical-archive'
    if name in CACHE_DIRS or name.startswith('.chrome-profile'):
        return 'cache-or-local-runtime'
    if name.startswith('dist') and (len(parts) < 3 or 'docs' in parts):
        return 'generated-build'
    if name.lower() in PRIVATE_CONFIG_NAMES:
        return 'private-package-manager-config'
    if (name.startswith('.env') and name != '.env.example'
            and path != PUBLIC_PRODUCTION_ENV):
        return 'private-environment'
    if name == 'project.private.config.json' or path.suffix.lower() in PRIVATE_SUFFIXES:
        return 'private-credential-or-ide'
    if 'private' in parts or name.lower() in {'credentials.json', 'secrets.json', 'storage-state.json'}:
        return 'private-evidence'
    if not is_dir and (path.suffix.lower() in BINARY_SUFFIXES or name == '.DS_Store'):
        return 'generated-binary'
    if name.endswith('.sql.bak') or re.match(r'dining-saas-.*backup-.*\.sql$', name):
        return 'database-backup'
    if parts[:2] == ('docs', 'development') and is_dir:
        if name in APPS or name in {'source', 'final-source', 'base-classes', 'docs'}:
            return 'historical-source-copy'
        if name in {'runs', 'blobs', 'worktree', 'worktrees'} or name.startswith(('synthetic', 'tree-', 'build-')):
            return 'generated-historical-fixture'
        if name in {'admin', 'platform'} and path.parent.name == 'input':
            return 'historical-source-copy'
    if not is_dir and parts[0] == 'docs' and any(p in parts for p in ('tests', 'evidence', 'history', 'reviews')):
        # Keep reusable reports/scripts and compact named result/index records. Raw execution
        # dumps, screenshots and copied source stay at source and are indexed when referenced.
        if path.suffix in {'.md', '.py', '.sh', '.mjs', '.js'}:
            return None
        if path.suffix in {'.json', '.txt'} and re.search(r'(result|summary|manifest|index|checkpoint|ledger|receipt|verification|coverage|plan)', name, re.I):
            return None
        return 'raw-historical-evidence'
    return None


def public_production_env(data):
    """Accept only the two documented public admin build keys, with literal values.

    This is deliberately a small dotenv format: blank/comment lines, one KEY=VALUE
    per line, optional paired quotes, no expansion/continuation/inline comments.
    API bases may be empty, a same-origin path, or an HTTP(S) origin/path; credentials,
    query strings and fragments are never part of this public configuration boundary.
    """
    try:
        text = data.decode('utf-8')
    except UnicodeDecodeError:
        return False
    values = {}
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        match = re.fullmatch(r'(VITE_USE_MOCK|VITE_API_BASE)\s*=\s*(.*)', line)
        if not match or match[1] in values:
            return False
        value = match[2]
        if value.startswith(('"', "'")):
            if len(value) < 2 or value[-1] != value[0]:
                return False
            value = value[1:-1]
        values[match[1]] = value
    if set(values) != {'VITE_USE_MOCK', 'VITE_API_BASE'} or values['VITE_USE_MOCK'] not in {'true', 'false'}:
        return False
    base = values['VITE_API_BASE']
    if not base:
        return True
    # Restrict to a plain URL/path alphabet: no shell/dotenv interpolation or credentials.
    if not re.fullmatch(r'[A-Za-z0-9._~:/-]+', base):
        return False
    if base.startswith('/'):
        return not base.startswith('//')
    try:
        parsed = urlsplit(base)
        port = parsed.port
    except ValueError:
        return False
    return (parsed.scheme in {'http', 'https'} and bool(parsed.hostname)
            and not parsed.username and not parsed.password and not parsed.query and not parsed.fragment
            and (port is None or 1 <= port <= 65535)
            and bool(re.fullmatch(r'[A-Za-z0-9.-]+(?::[0-9]+)?', parsed.netloc)))


def sensitive_content(path, data):
    if path.parts[-2:] == PUBLIC_PRODUCTION_ENV.parts and not public_production_env(data):
        return True
    # Do not print matches. Synthetic source literals are not treated as live credentials.
    text = data.decode('utf-8', errors='ignore').replace('\\n', '\n')
    if re.search(r'-----BEGIN (?:RSA |EC )?PRIVATE KEY-----\s+[A-Za-z0-9+/=\s]{80,}', text):
        return True
    if path.suffix.lower() in {'.json', '.jsonl', '.log', '.stdout', '.stderr', '.txt', '.har'}:
        if re.search(r'eyJ[A-Za-z0-9_-]{12,}\.eyJ[A-Za-z0-9_-]{12,}\.[A-Za-z0-9_-]{16,}', text):
            return True
        if re.search(r'"(?:password|clientSecret|apiV3Key|privateKey|access_token|refresh_token)"\s*:\s*"[^"\s]{4,}"', text, re.I):
            return True
    return False


def source_files(root):
    excluded = []
    for base, dirs, names in os.walk(root, followlinks=False):
        directory = Path(base)
        # A copied complete project under docs is an old execution input, not current source.
        if directory.is_relative_to(root / 'docs/development') and (
                'pom.xml' in names or 'package-lock.json' in names):
            excluded.append({'path': str(directory.relative_to(root)), 'reason': 'historical-source-copy', 'kind': 'directory'})
            dirs[:] = []
            continue
        keep = []
        for name in sorted(dirs):
            path = directory / name
            relative = path.relative_to(root)
            reason = classify(relative, True)
            if path.is_symlink():
                reason = reason or 'symlink-not-followed'
            if reason:
                excluded.append({'path': str(relative), 'reason': reason, 'kind': 'directory'})
            else:
                keep.append(name)
        dirs[:] = keep
        for name in sorted(names):
            path = directory / name
            relative = path.relative_to(root)
            reason = classify(relative)
            if path.is_symlink():
                reason = reason or 'symlink-not-followed'
            if not reason and path.is_relative_to(root / 'docs') and path.stat().st_size > 2_000_000 and 'archive' not in relative.parts:
                reason = reason or 'large-historical-artifact'
            if reason:
                excluded.append({'path': str(relative), 'reason': reason, 'kind': 'file'})
                continue
            yield path, relative, excluded
    yield None, None, excluded


def load_checker(root):
    spec = importlib.util.spec_from_file_location('candidate_check_docs', root / 'docs/tools/check_docs.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def referenced_external(root, included, excluded):
    checker = load_checker(root)
    active, _ = checker.discover(root)
    references = set()
    for path in active:
        if path.is_file():
            references.update(dest for _, dest, _ in checker.local_links(path) if dest.is_relative_to(root))
    for manifest in (root / 'docs/archive').glob('*/manifest.json'):
        references.update(root / row['archived'] for row in json.loads(manifest.read_text()))
    prior = {}
    prior_path = root / REFERENCE_INDEX
    if prior_path.is_file():
        prior = checker.load_external_index(root, prior_path)
    rows = []
    for path in sorted(references):
        relative = str(path.relative_to(root))
        if relative in included:
            continue
        if path.is_file():
            reason = next((row['reason'] for row in excluded if relative == row['path'] or relative.startswith(row['path'] + '/')), 'external-evidence')
            # Only a full-artifact hash is indexed. Private bytes are never copied.
            if sensitive_content(path, path.read_bytes()):
                reason = 'private-content-external-only'
            rows.append({'path': relative, 'kind': 'file', 'sha256': sha(path), 'size': path.stat().st_size, 'reason': reason})
        elif relative in prior:
            rows.append(prior[relative])
        elif path.is_dir():
            # A directory itself has no content hash. Only record it if a manifest exists.
            for name in ('source-manifest.json', 'manifest.json'):
                manifest = path / name
                if manifest.is_file() and not sensitive_content(manifest, manifest.read_bytes()):
                    rows.append({'path': relative, 'kind': 'directory', 'sha256': sha(manifest),
                                 'manifest': str(manifest.relative_to(root)), 'reason': 'external-directory-manifest'})
                    break
            else:
                # A directory pointer is not a recursive evidence closure. Hash only its
                # immediate names/types to keep discovery bounded; state this weaker scope.
                entries = [{'name': p.name, 'kind': 'symlink' if p.is_symlink() else 'directory' if p.is_dir() else 'file'}
                           for p in sorted(path.iterdir())]
                digest = hashlib.sha256(json.dumps(entries, sort_keys=True).encode()).hexdigest()
                rows.append({'path': relative, 'kind': 'directory', 'sha256': digest,
                             'entryCount': len(entries), 'reason': 'directory-entry-list-only-not-content'})
    return {'version': 1, 'scope': 'Directly referenced external evidence; originals stay at source and are not included or re-executed', 'files': rows}


def closure(rows):
    value = ''.join(row['path'] + '\0' + row['sha256'] + '\n' for row in sorted(rows, key=lambda row: row['path']))
    return hashlib.sha256(value.encode()).hexdigest()


def validate_inputs(root):
    required = ['dining-saas/pom.xml', 'dining-saas/scripts/verify-backend.py',
                'dining-saas/scripts/backend-test-layers.json', 'dining-saas/scripts/backend-test-environments.json',
                'dining-saas/src/main/resources/application.yml', 'dining-saas/src/test/resources/application.yml',
                'docs/tools/check_docs.py', 'docs/tools/inventory.py', '.github/workflows/offline-checks.yml']
    for app in APPS[1:]:
        required.extend(f'{app}/{name}' for name in ('package.json', 'package-lock.json', 'vite.config.js', '.env.example'))
    catalog = json.loads((root / 'dining-saas/scripts/backend-test-layers.json').read_text())
    for entry in catalog['suites'].values():
        required.extend(entry.get('inputs', []))
    missing = [name for name in sorted(set(required)) if not (root / name).is_file()]
    if missing:
        raise ValueError('Source closure lacks required inputs: ' + ', '.join(missing))


def export(root, output, update_index=False):
    root, output = root.resolve(), output.resolve()
    if output.exists() or output == root or root.is_relative_to(output):
        raise ValueError('Use a new candidate directory; source/parent/existing paths are refused')
    if output.is_relative_to(root) and not output.is_relative_to(root / '.e2e'):
        raise ValueError('In-repository output must be under .e2e')
    output.mkdir(parents=True)
    rows, excluded = [], []
    for path, relative, excluded in source_files(root):
        if path is None:
            break
        data = path.read_bytes()
        if sensitive_content(relative, data):
            if relative.parts[0] in APPS:
                raise ValueError('Possible credential in required source, needs review: ' + str(relative))
            excluded.append({'path': str(relative), 'reason': 'private-content', 'kind': 'file'})
            continue
        dest = output / relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
        dest.chmod(path.stat().st_mode & 0o777)
        rows.append({'path': str(relative), 'sha256': hashlib.sha256(data).hexdigest(), 'size': len(data)})
    included = {row['path'] for row in rows}
    # Reviewed suites may intentionally consume an old source fixture. These exact declared
    # inputs override historical-copy classification, never credential classification.
    catalog = json.loads((root / 'dining-saas/scripts/backend-test-layers.json').read_text())
    required_fixtures = sorted({name for entry in catalog['suites'].values() for name in entry.get('inputs', [])})
    for name in required_fixtures:
        path = root / name
        if name in included:
            continue
        if not path.resolve().is_relative_to(root) or not path.is_file() or path.is_symlink():
            raise ValueError('Missing or unsafe declared fixture: ' + name)
        data = path.read_bytes()
        if sensitive_content(Path(name), data) or (classify(Path(name)) or '').startswith('private'):
            raise ValueError('Private data cannot be copied as a fixture: ' + name)
        dest = output / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, dest)
        rows.append({'path': name, 'sha256': sha(dest), 'size': len(data)})
        included.add(name)
    external = referenced_external(root, included, excluded)
    delivery = output / '.delivery'
    write_json(delivery / 'external-evidence.json', external)
    external_hash = sha(delivery / 'external-evidence.json')
    (delivery / 'external-evidence.sha256').write_text(external_hash + '\n')
    if update_index:
        write_json(root / REFERENCE_INDEX, external)
        (root / REFERENCE_INDEX.with_suffix('.sha256')).write_text(external_hash + '\n')
        for rel in (REFERENCE_INDEX, REFERENCE_INDEX.with_suffix('.sha256')):
            dest = output / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(root / rel, dest)
            rows = [row for row in rows if row['path'] != str(rel)]
            rows.append({'path': str(rel), 'sha256': sha(dest), 'size': dest.stat().st_size})
    validate_inputs(output)
    source_head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    status = subprocess.check_output(['git', 'status', '--porcelain=v1', '-uno'], cwd=root, text=True)
    manifest = {'version': 1, 'sourceHead': source_head, 'sourceTrackedStatusSha256': hashlib.sha256(status.encode()).hexdigest(),
                'meaning': 'sourceHead is ancestry only; sourceClosureSha256 identifies included dirty/untracked bytes. Any candidate Git commit is a separate local execution identity.',
                'sourceClosureSha256': closure(rows), 'fileCount': len(rows),
                'externalEvidenceIndexSha256': external_hash, 'excludedCounts': dict(collections.Counter(row['reason'] for row in excluded)),
                'dependencyBoundary': 'No node_modules/Maven cache/built classes copied; install from package-lock/pom separately.',
                'files': sorted(rows, key=lambda row: row['path'])}
    write_json(delivery / 'source-manifest.json', manifest)
    write_json(delivery / 'excluded-paths.json', {'scope': 'Directory omissions are classified, not recursively hashed; original files are preserved', 'paths': excluded})
    print(json.dumps({'candidate': str(output), 'files': len(rows), 'sourceClosureSha256': manifest['sourceClosureSha256'], 'excludedCounts': manifest['excludedCounts']}, ensure_ascii=False))


def verify(root):
    manifest = json.loads((root / '.delivery/source-manifest.json').read_text())
    errors = [row['path'] for row in manifest['files'] if not (root / row['path']).is_file() or sha(root / row['path']) != row['sha256']]
    if errors or closure(manifest['files']) != manifest['sourceClosureSha256']:
        raise ValueError('Candidate content differs from manifest: ' + ', '.join(errors[:20]))
    if sha(root / '.delivery/external-evidence.json') != manifest['externalEvidenceIndexSha256']:
        raise ValueError('External evidence index differs from manifest')
    validate_inputs(root)
    print(f"OK: {len(manifest['files'])} source files and required validation inputs; {manifest['sourceClosureSha256']}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--output', type=Path)
    group.add_argument('--verify', type=Path)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--update-evidence-index', action='store_true', help='Refresh the reviewable lightweight external evidence index in source docs')
    args = parser.parse_args()
    if args.verify:
        verify(args.verify.resolve())
    else:
        export(args.root, args.output, args.update_evidence_index)


if __name__ == '__main__':
    main()
