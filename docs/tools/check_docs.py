#!/usr/bin/env python3
"""Check current document links without recursively crawling historical evidence.

Current batches use explicit docs:active markers in root/current entry documents. Batch top-level/tasks
Markdown and linked reviews are checked. Evidence/history targets must exist, but
are not recursively treated as current documentation. No network or title anchors.
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[2]
ENTRYPOINTS = (
    'README.md', 'docs/README.md', 'docs/PROJECT-STATUS.md',
    'docs/requirements/WORKING-CONTEXT.md',
    'docs/requirements/saas-overview/prd.md',
    'docs/requirements/saas-overview/feature-map.md',
    'docs/testing/acceptance-report.md', 'docs/testing/coverage.md',
    'docs/testing/test-plan.md', 'docs/testing/test-cases.md',
    'docs/testing/backend-verification.md', 'docs/db/migrations/README.md',
)
NON_ACTIVE = {'history', 'archive', 'tests', 'evidence', 'artifacts', '.e2e'}


def local_links(path):
    text = re.sub(r'```.*?```', '', path.read_text(encoding='utf-8'), flags=re.S)
    for match in re.finditer(r'!?\[[^\]\n]+\]\(([^)\n]+)\)', text):
        url = match[1].strip().split(' "')[0].strip('<>')
        if (re.match(r'[a-zA-Z][a-zA-Z0-9+.-]*:', url) and not re.fullmatch(r'.+:\d+', url)) or url.startswith('#'):
            continue
        name, _, fragment = url.partition('#')
        line_suffix = re.fullmatch(r'(.*):(\d+)', name)
        if line_suffix:
            name, fragment = line_suffix[1], 'L' + line_suffix[2]
        if name:
            yield url, (path.parent / unquote(name)).resolve(), fragment


def discover(root):
    files = {root / name for name in ENTRYPOINTS}
    for pattern in ('dining-*/README.md', 'dining-admin/docs/*.md', 'docs/*.md',
                    'docs/api/*.md', 'docs/engineering/**/*.md', 'docs/design/*.md'):
        files.update(root.glob(pattern))
    batches = set()
    # A cited old report is not an active batch. Explicit markers make this choice reviewable.
    for path in sorted(files):
        if path.is_file():
            for name in re.findall(r'<!--\s*docs:active\s+(\S+)\s*-->', path.read_text()):
                dest = (root / name).resolve()
                files.add(dest)
                if dest.is_relative_to(root / 'docs/development'):
                    relative = dest.relative_to(root / 'docs/development')
                    if len(relative.parts) >= 2:
                        batches.add(root / 'docs/development' / relative.parts[0])
    for batch in batches:
        files.update(batch.glob('*.md'))
        files.update(batch.glob('tasks/*.md'))
    queue = list(files)
    while queue:
        path = queue.pop()
        if not path.is_file():
            continue
        for _, dest, _ in local_links(path):
            if dest.suffix != '.md' or not dest.is_relative_to(root):
                continue
            relative = dest.relative_to(root)
            if NON_ACTIVE.intersection(relative.parts):
                continue
            if relative.parts[:2] == ('docs', 'development') and not any(
                    dest.is_relative_to(batch) for batch in batches):
                continue
            if dest not in files:
                files.add(dest)
                queue.append(dest)
    return sorted(files), sorted(str(p.relative_to(root)) for p in batches)


def load_external_index(root, path):
    if path is None:
        return {}
    manifest_path = root / '.delivery/source-manifest.json'
    expected = (json.loads(manifest_path.read_text())['externalEvidenceIndexSha256']
                if manifest_path.is_file() else path.with_suffix('.sha256').read_text().strip())
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError('External evidence index differs from the source manifest')
    return {item['path']: item for item in json.loads(path.read_text())['files'] if item.get('sha256')}


def check(root=ROOT, evidence_index=None):
    root = root.resolve()
    external = load_external_index(root, evidence_index)
    files, batches = discover(root)
    errors, external_links = [], []
    links = archived = 0
    for path in files:
        if not path.is_file():
            errors.append(f'Current document missing: {path.relative_to(root)}')
            continue
        for url, dest, fragment in local_links(path):
            links += 1
            relative = str(dest.relative_to(root)) if dest.is_relative_to(root) else str(dest)
            if not dest.exists():
                indexed = relative in external
                if indexed:
                    external_links.append({'document': str(path.relative_to(root)), 'path': relative})
                else:
                    errors.append(f'{path.relative_to(root)}: missing {url}')
            elif re.fullmatch(r'L\d+(?:-L?\d+)?', fragment):
                numbers = [int(n) for n in re.findall(r'\d+', fragment)]
                if not dest.is_file() or not 1 <= numbers[0] <= numbers[-1] <= len(dest.read_text().splitlines()):
                    errors.append(f'{path.relative_to(root)}: invalid source line {url}')
    for manifest in (root / 'docs/archive').glob('*/manifest.json'):
        for entry in json.loads(manifest.read_text()):
            path = root / entry['archived']
            archived += 1
            actual = hashlib.sha256(path.read_bytes()).hexdigest() if path.is_file() else external.get(entry['archived'], {}).get('sha256')
            if actual != entry['sha256']:
                errors.append(f'Archive hash mismatch: {entry["archived"]}')
    return {'activeFiles': len(files), 'localLinks': links, 'archivedFiles': archived,
            'activeBatches': batches, 'externalEvidenceLinks': external_links,
            'files': [str(p.relative_to(root)) for p in files], 'errors': errors}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=ROOT)
    parser.add_argument('--evidence-index', type=Path, help='Explicit exported candidate external-evidence.json')
    parser.add_argument('--report', type=Path)
    args = parser.parse_args()
    result = check(args.root, args.evidence_index)
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
    print(f"{result['activeFiles']} active Markdown files; {result['localLinks']} local links; "
          f"{result['archivedFiles']} archived files; {len(result['externalEvidenceLinks'])} external evidence links")
    print('Active batches: ' + ', '.join(result['activeBatches']))
    for error in result['errors']:
        print(error)
    if result['errors']:
        return 1
    print('OK: local links/source lines/archive hashes; indexed external originals are not bundled or revalidated')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
