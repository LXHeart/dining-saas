import hashlib
import importlib.util
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parents[1]

def load(name):
    spec = importlib.util.spec_from_file_location(name, TOOLS / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

check_docs = load('check_docs')
export = load('export_candidate')

class DeliveryToolsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        for name in check_docs.ENTRYPOINTS:
            self.put(name, '# Entry\n')

    def tearDown(self):
        self.tmp.cleanup()

    def put(self, name, text):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return path

    def test_new_active_batch_is_discovered_and_broken_link_fails(self):
        self.put('README.md', '<!-- docs:active docs/development/new-batch/tasks/index.md -->\n')
        self.put('docs/development/new-batch/tasks/index.md', '[contract](../api-contract.md)')
        self.put('docs/development/new-batch/api-contract.md', '[missing](missing.md)')
        result = check_docs.check(self.root)
        self.assertIn('docs/development/new-batch', result['activeBatches'])
        self.assertTrue(any('missing.md' in error for error in result['errors']))
        self.put('docs/development/new-batch/missing.md', '# Exists')
        self.assertEqual([], check_docs.check(self.root)['errors'])

    def test_absent_declared_entry_is_not_silently_ignored(self):
        self.put('README.md', '<!-- docs:active docs/development/new-batch/tasks/index.md -->')
        self.assertTrue(any('Current document missing' in error for error in check_docs.check(self.root)['errors']))

    def test_cited_history_is_not_recursively_promoted_to_current(self):
        self.put('README.md', '[history](docs/development/old/tests/report.md)')
        self.put('docs/development/old/tests/report.md', '[expired](gone.log)')
        result = check_docs.check(self.root)
        self.assertEqual([], result['errors'])
        self.assertNotIn('docs/development/old', result['activeBatches'])

    def test_source_lines_and_archive_hash_are_real_assertions(self):
        self.put('README.md', '[source](code.py:2)')
        self.put('code.py', 'one\n')
        archived = self.put('docs/archive/day/original.md', 'original')
        manifest = [{'archived': str(archived.relative_to(self.root)), 'sha256': 'wrong'}]
        self.put('docs/archive/day/manifest.json', json.dumps(manifest))
        errors = check_docs.check(self.root)['errors']
        self.assertTrue(any('invalid source line' in item for item in errors))
        self.assertTrue(any('Archive hash mismatch' in item for item in errors))

    def test_external_index_does_not_hide_an_unlisted_broken_link(self):
        self.put('README.md', '[external](.e2e/original.json) [broken](.e2e/missing.json)')
        index = self.put('external.json', json.dumps({'files': [{'path': '.e2e/original.json', 'sha256': 'a'*64}]}))
        self.put('external.sha256', hashlib.sha256(index.read_bytes()).hexdigest())
        result = check_docs.check(self.root, index)
        self.assertEqual(1, len(result['externalEvidenceLinks']))
        self.assertEqual(['README.md: missing .e2e/missing.json'], result['errors'])
        index.write_text('{"files": []}')
        with self.assertRaises(ValueError):
            check_docs.check(self.root, index)

    def test_complete_source_support_files_survive_classification(self):
        for name in ('dining-admin/package-lock.json', 'dining-miniapp/scripts/postbuild.js',
                     'dining-saas/scripts/backend-test-layers.json', 'dining-saas/src/test/resources/application.yml',
                     'docs/development/overall-audit-20261202/tests/qa/check.py',
                     'docs/development/overall-audit-20261202/tests/qa/result.json'):
            self.assertIsNone(export.classify(Path(name)), name)
        self.assertIsNone(export.classify(Path('dining-admin/.env.example')))
        self.assertIsNone(export.classify(Path('dining-admin/.env.production')))

    def test_private_and_generated_inputs_are_excluded(self):
        for name in ('dining-admin/.env.local', 'dining-miniapp/project.private.config.json',
                     'docs/development/x/private/credentials.json', 'key.pem', 'binary.jar'):
            self.assertIsNotNone(export.classify(Path(name)), name)
        self.assertEqual('historical-source-copy', export.classify(Path('docs/development/x/tests/run/source'), True))
        token = 'eyJ' + 'a'*20 + '.eyJ' + 'b'*20 + '.' + 'c'*20
        self.assertTrue(export.sensitive_content(Path('result.json'), token.encode()))

    def test_source_walk_does_not_follow_broken_links_or_copy_dependencies(self):
        self.put('dining-admin/src/main.js', 'source')
        self.put('dining-admin/scripts/test.mjs', 'test')
        self.put('dining-admin/node_modules/dep/index.js', 'dependency')
        broken = self.root / 'docs/broken'
        broken.symlink_to('absent')
        rows = list(export.source_files(self.root))
        names = {str(relative) for path, relative, _ in rows if path}
        self.assertIn('dining-admin/src/main.js', names)
        self.assertIn('dining-admin/scripts/test.mjs', names)
        self.assertNotIn('dining-admin/node_modules/dep/index.js', names)
        self.assertNotIn('docs/broken', names)
        self.assertTrue(any(row['path'] == 'docs/broken' for row in rows[-1][2]))

    def test_required_fixture_absence_is_rejected(self):
        self.put('dining-saas/scripts/backend-test-layers.json', json.dumps({'suites': {'X': {'inputs': ['docs/testing/fixtures/needed.json']}}}))
        with self.assertRaisesRegex(ValueError, 'needed.json'):
            export.validate_inputs(self.root)

    def minimal_export_tree(self, production_env):
        """Exercise real copy/manifest code; only Git identity is synthetic metadata."""
        self.put('dining-admin/.env.production', production_env)
        self.put('docs/tools/check_docs.py', (TOOLS / 'check_docs.py').read_text())
        for name in ('dining-saas/pom.xml', 'dining-saas/scripts/verify-backend.py',
                     'dining-saas/scripts/backend-test-environments.json',
                     'dining-saas/src/main/resources/application.yml',
                     'dining-saas/src/test/resources/application.yml',
                     'docs/tools/inventory.py', '.github/workflows/offline-checks.yml'):
            self.put(name, '# synthetic required input\n')
        self.put('dining-saas/scripts/backend-test-layers.json', '{"suites": {}}')
        for app in export.APPS:
            self.put(f'{app}/.env.example', (TOOLS.parents[1] / app / '.env.example').read_text())
            if app != 'dining-saas':
                for name in ('package.json', 'package-lock.json', 'vite.config.js'):
                    self.put(f'{app}/{name}', '{}\n')

    def export_synthetic_tree(self, output):
        with patch.object(export.subprocess, 'check_output', return_value='synthetic-git-identity\n'), contextlib.redirect_stdout(io.StringIO()):
            export.export(self.root, output)

    def test_actual_export_keeps_public_build_inputs_and_omits_private_config_files(self):
        public = '# Public build only\nVITE_USE_MOCK=false\nVITE_API_BASE=\n'
        self.minimal_export_tree(public)
        private_names = ('.npmrc', 'dining-admin/.npmrc', 'dining-miniapp/.yarnrc.yml',
                         '.yarnrc', '.netrc', '_netrc', '.pypirc')
        for name in private_names:
            self.put(name, '//registry.example.invalid/:_authToken=synthetic-only-value\n')
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / 'candidate'
            self.export_synthetic_tree(output)
            self.assertEqual(public, (output / 'dining-admin/.env.production').read_text())
            for app in export.APPS:
                self.assertEqual((self.root / app / '.env.example').read_bytes(), (output / app / '.env.example').read_bytes())
            for name in private_names:
                self.assertFalse((output / name).exists(), name)
            self.assertFalse(any(b'synthetic-only-value' in p.read_bytes() for p in output.rglob('*') if p.is_file()))
            excluded = json.loads((output / '.delivery/excluded-paths.json').read_text())['paths']
            self.assertEqual(set(private_names), {row['path'] for row in excluded if row['reason'] == 'private-package-manager-config'})

    def test_actual_export_refuses_mixed_private_production_env_before_copy(self):
        self.minimal_export_tree('VITE_USE_MOCK=false\nVITE_API_BASE=\nDB_PASSWORD=synthetic-only-value\n')
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / 'candidate'
            with self.assertRaisesRegex(ValueError, 'dining-admin/.env.production') as failure:
                self.export_synthetic_tree(output)
            self.assertNotIn('synthetic-only-value', str(failure.exception))
            self.assertFalse((output / 'dining-admin/.env.production').exists())
            self.assertFalse(any(b'synthetic-only-value' in p.read_bytes() for p in output.rglob('*') if p.is_file()))

    def test_production_env_public_keys_and_literal_format_boundary(self):
        path = Path('dining-admin/.env.production')
        for base in ('', '/api', 'https://api.example.invalid', 'http://127.0.0.1:8080/api'):
            for literal in (base, '"' + base + '"', "'" + base + "'"):
                with self.subTest(public=literal):
                    self.assertFalse(export.sensitive_content(path, ('# public\nVITE_USE_MOCK = false\nVITE_API_BASE=' + literal + '\n').encode()))
        denied = [
            b'VITE_USE_MOCK=false\nVITE_API_BASE=\nDB_PASSWORD=synthetic-only-value\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=\nVITE_TOKEN=synthetic-only-value\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=\nexport TOKEN=synthetic-only-value\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=https://user:synthetic-only-value@api.example.invalid\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=https://api.example.invalid?token=synthetic-only-value\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=https://api.example.invalid#synthetic-only-value\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=${PRIVATE_BASE}\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=//api.example.invalid\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE="/api\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=/api # inline not supported\n',
            b'VITE_USE_MOCK=false\nVITE_API_BASE=\nVITE_API_BASE=/other\n',
            b'VITE_USE_MOCK=maybe\nVITE_API_BASE=\n',
            b'VITE_API_BASE=\n', b'\xff\n',
        ]
        for number, data in enumerate(denied):
            with self.subTest(rejectedCase=number):
                self.assertTrue(export.sensitive_content(path, data))

    def test_catalog_fixture_cannot_override_private_config_exclusion(self):
        self.minimal_export_tree('VITE_USE_MOCK=false\nVITE_API_BASE=\n')
        self.put('.npmrc', '//registry.example.invalid/:_authToken=synthetic-only-value\n')
        self.put('dining-saas/scripts/backend-test-layers.json', '{"suites":{"X":{"inputs":[".npmrc"]}}}')
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / 'candidate'
            with self.assertRaisesRegex(ValueError, 'Private data cannot be copied as a fixture'):
                self.export_synthetic_tree(output)
            self.assertFalse((output / '.npmrc').exists())

if __name__ == '__main__':
    unittest.main()
