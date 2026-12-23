"""No database/process startup: exercise the actual launcher's callback argument boundary."""
import importlib.util
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('opening_launcher', ROOT / 'scripts/opening-local-launcher.py')
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)


class ComponentArgumentsTest(unittest.TestCase):
    def arguments(self, acceptance=True):
        database = 'dining_saas_acceptance901' if acceptance else 'dining_saas_owned901'
        values = ['--server.port=19608', '--spring.datasource.username=opening_acceptance901',
                  '--spring.datasource.url=jdbc:mysql://127.0.0.1:3418/' + database]
        if acceptance:
            values += ['--' + key + '=' + value for key, value in launcher.ACCEPTANCE_COMPONENT.items()]
        return values

    def test_acceptance_fixture_is_complete_and_matches_java_issuer(self):
        source = (ROOT / 'src/main/java/com/dining/saas/module/merchant/service/OpeningLocalProfileIssuer.java').read_text()
        block = source.split('ACCEPTANCE_COMPONENT_ARGUMENTS=List.of(', 1)[1].split(');', 1)[0]
        actual = dict(arg[2:].split('=', 1) for arg in re.findall(r'"(--[^"\n]+)"', block))
        self.assertEqual(actual, launcher.ACCEPTANCE_COMPONENT)
        self.assertEqual(launcher.arguments(self.arguments()), self.arguments())

    def test_profile_still_accepts_its_original_non_component_shape(self):
        launcher.arguments(self.arguments(False))

    def test_missing_or_changed_fixture_is_rejected(self):
        for key, value in launcher.ACCEPTANCE_COMPONENT.items():
            with self.subTest(key=key):
                with self.assertRaises(launcher.Rejected):
                    launcher.arguments([arg for arg in self.arguments() if not arg.startswith('--' + key + '=')])
                with self.assertRaises(launcher.Rejected):
                    launcher.arguments([arg.replace('=' + value, '=changed') if arg.startswith('--' + key + '=') else arg
                                        for arg in self.arguments()])

    def test_profile_cannot_import_acceptance_fixtures(self):
        with self.assertRaises(launcher.Rejected):
            launcher.arguments(self.arguments(False) + self.arguments()[3:])

    def test_http_gateway_and_duplicate_property_are_rejected(self):
        with self.assertRaises(launcher.Rejected):
            launcher.arguments([arg.replace('component-gateway=stub', 'component-gateway=http') for arg in self.arguments()])
        with self.assertRaises(launcher.Rejected):
            launcher.arguments(self.arguments() + [self.arguments()[-1]])

    def test_other_ports_and_config_injection_remain_rejected(self):
        with self.assertRaises(launcher.Rejected):
            launcher.arguments([arg.replace(':3418/', ':3407/') for arg in self.arguments()])
        with self.assertRaises(launcher.Rejected):
            launcher.arguments(self.arguments() + ['--spring.config.additional-location=/tmp/override.yml'])


if __name__ == '__main__':
    unittest.main()
