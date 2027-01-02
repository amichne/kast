import unittest
import json
from dataclasses import asdict, dataclass
from pathlib import Path
import subprocess
import sys
import tempfile
from configuration_ingress import Failure, source_files, unread_findings, violations

@dataclass(frozen=True)
class EmptyCatalogue:
    parameters: tuple[str, ...] = ()

@dataclass(frozen=True)
class EmptyIngressPolicy:
    ingressOwners: tuple[str, ...] = ()

class ConfigurationIngressTest(unittest.TestCase):
    def test_operational_projection_drift_is_rejected_by_snapshot_check(self):
        for altered in (None, 'INSTALL_DOWNLOAD_RETRIES', 'INSTALL_DOWNLOAD_RETRY_DELAY_MILLIS'):
            with self.subTest(altered=altered), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                shell = {'INSTALL_DOWNLOAD_RETRIES': 5, 'INSTALL_DOWNLOAD_RETRY_DELAY_MILLIS': 2000}
                keys = ['installation.download.retries', 'installation.download.retry_delay']
                schema = {'parameters': [], 'operationalLimits': [dict(key=key, value=value)
                    for key, value in zip(keys, shell.values())]}
                (root / 'install.sh').write_text('\n'.join(f'readonly {key}={value + (key == altered)}' for key, value in shell.items()))
                for name in ('generated.json', 'snapshot.json'):
                    (root / name).write_text(json.dumps(schema))
                (root / 'policy.json').write_text('{"ingressOwners":[]}')
                result = subprocess.run([sys.executable, str(Path(__file__).parents[1] / 'internal/configuration/configuration_ingress.py'),
                    '--root', str(root), '--schema', str(root / 'generated.json'), '--snapshot', str(root / 'snapshot.json'),
                    '--policy', str(root / 'policy.json')], capture_output=True, text=True, timeout=10)
                if altered is None:
                    self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                else:
                    self.assertNotEqual(0, result.returncode, 'altered operational projection was accepted')
                    self.assertEqual('OPERATIONAL_PROJECTION_MISMATCH', json.loads(result.stdout)['findings'][0]['condition'])

    def test_stale_checked_in_snapshot_rejects_even_equivalent_json(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            generated = root / "generated.json"
            snapshot = root / "snapshot.json"
            policy = root / "policy.json"
            generated.write_bytes(b'{"parameters":[]}\n')
            snapshot.write_bytes(b'{ "parameters": [] }\n')
            policy.write_text('{"ingressOwners":[]}')
            command = [sys.executable, str(Path(__file__).parents[1] / "internal/configuration/configuration_ingress.py"),
                       "--root", str(root), "--schema", str(generated), "--policy", str(policy), "--snapshot", str(snapshot)]
            stale = subprocess.run(command, capture_output=True, text=True, timeout=10)
            self.assertNotEqual(0, stale.returncode, "stale generated snapshot was accepted")
            self.assertEqual("GENERATED_SNAPSHOT_MISMATCH", json.loads(stale.stdout)["findings"][0]["condition"])
            snapshot.write_bytes(generated.read_bytes())
            current = subprocess.run(command, capture_output=True, text=True, timeout=10)
            self.assertEqual(0, current.returncode, current.stdout + current.stderr)

    def test_a_declaration_that_no_source_reads_is_rejected(self):
        catalogue = 'kotlin/contract/src/main/kotlin/KastConfigurationCatalogue.kt'
        declared = {
            catalogue: 'BY_KEY("KAST_BY_KEY"), BY_SYMBOL(\n "KAST_BY_SYMBOL"), UNREAD("KAST_UNREAD"), TESTED("KAST_TESTED")',
            'control-go/internal/wire/contracts.go': 'VariableBaseline = "KAST_BASELINE"',
        }
        readers = {
            'install.sh': 'echo "${KAST_BY_KEY:-}" UNREAD',
            'kotlin/app/src/main/kotlin/Reader.kt': 'resolved[ConfigurationParameter.BY_SYMBOL.key]',
            'kotlin/app/src/main/kotlin/Limits.kt': 'limits[ReadLimitParameter.DIAGNOSTIC_COUNT]',
            'control-go/internal/baseline/command.go': 'environment[wire.VariableBaseline]',
            'packaging/tests/fixture.py': 'environ["KAST_TESTED"], environ["KAST_UNREAD"]',
        }
        def parameter(key, authority='owning boundary', mutability='USER_SETTING'):
            return dict(key=key, defaultAuthority=authority, mutability=mutability)
        parameters = [parameter('KAST_BY_KEY'), parameter('KAST_BY_SYMBOL'), parameter('KAST_BASELINE'),
                      parameter('KAST_READ_DIAGNOSTIC_COUNT', 'ReadLimitParameter.DIAGNOSTIC_COUNT'),
                      parameter('KAST_TESTED', mutability='TEST_ONLY'), parameter('KAST_UNREAD')]
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name, source in (declared | readers).items():
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                (root / name).write_text(source)
            self.assertEqual([('UNREAD_DECLARATION', 'KAST_UNREAD')],
                             [(finding['condition'], finding['identity']) for finding in unread_findings(root, parameters)])

    def test_undeclared_kast_input_is_rejected_at_named_ingress(self):
        result = violations('cli/Ingress.kt', 'System.getenv("KAST_UNDECLARED")', {'KAST_INDEXER_MAX_HEAP'}, {'cli/Ingress.kt'})
        self.assertEqual([(Failure.UNDECLARED_KEY, 'KAST_UNDECLARED')], result)

    def test_test_only_inputs_are_excluded_but_production_inputs_still_reject(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            packaging = root / 'packaging'
            packaging.mkdir()
            (packaging / 'tests').mkdir()
            (packaging / 'internal/installation').mkdir(parents=True)
            for name in ('test-fixture.py', 'test_fixture.py'):
                (packaging / name).write_text('os.environ.get("KAST_TEST_ONLY")')
                (packaging / 'tests' / name).write_text('os.environ.get("KAST_TEST_ONLY")')
            for name in ('generated.json', 'snapshot.json'):
                (root / name).write_text(json.dumps(asdict(EmptyCatalogue())))
            (root / 'policy.json').write_text(json.dumps(asdict(EmptyIngressPolicy())))
            command = [sys.executable, str(Path(__file__).parents[1] / 'internal/configuration/configuration_ingress.py'),
                       '--root', str(root), '--schema', str(root / 'generated.json'),
                       '--snapshot', str(root / 'snapshot.json'), '--policy', str(root / 'policy.json')]
            tests_only = subprocess.run(command, capture_output=True, text=True, timeout=10)
            self.assertEqual(0, tests_only.returncode, tests_only.stdout + tests_only.stderr)
            (packaging / 'internal/installation/fixture.py').write_text('os.environ.get("KAST_UNDECLARED")')
            production = subprocess.run(command, capture_output=True, text=True, timeout=10)
            self.assertNotEqual(0, production.returncode)
            findings = json.loads(production.stdout)['findings']
            self.assertEqual({'UNDECLARED_KEY', 'UNOWNED_INGRESS'}, {item['condition'] for item in findings})
            self.assertEqual({'packaging/internal/installation/fixture.py'}, {item['file'] for item in findings})

    def test_source_module_named_build_is_scanned_but_gradle_outputs_are_not(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            files = {
                'build.gradle.kts': '',
                'build/src/main/kotlin/RootOutput.kt': '',
                'topology/build/build.gradle.kts': '',
                'topology/build/src/main/kotlin/kast/topology/build/Read.kt': '',
                'topology/build/build/src/main/kotlin/ModuleOutput.kt': '',
                'node_modules/example/build/src/main/kotlin/Dependency.kt': 'System.getenv("KAST_VENDOR")',
                'node_modules/example/src/main/kotlin/Vendor.kt': 'System.getenv("KAST_VENDOR")',
            }
            for name, text in files.items():
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                (root / name).write_text(text)
            self.assertEqual(['build.gradle.kts', 'topology/build/src/main/kotlin/kast/topology/build/Read.kt'],
                             [name for name, _ in source_files(root)])

    def test_nested_git_checkout_is_another_repository_and_is_not_scanned(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            files = {
                '.git': 'gitdir: /elsewhere/.git/worktrees/root\n',
                'build.gradle.kts': '',
                'cli/src/main/kotlin/Read.kt': '',
                '.claude/worktrees/agent/.git': 'gitdir: /elsewhere/.git/worktrees/agent\n',
                '.claude/worktrees/agent/cli/src/main/kotlin/Read.kt': 'System.getenv("KAST_COPY")',
                'vendor/checkout/.git/HEAD': 'ref: refs/heads/main\n',
                'vendor/checkout/src/main/kotlin/Vendor.kt': 'System.getenv("KAST_VENDOR")',
                'gitless/src/main/kotlin/Kept.kt': '',
            }
            for name, text in files.items():
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                (root / name).write_text(text)
            self.assertEqual(['build.gradle.kts', 'cli/src/main/kotlin/Read.kt', 'gitless/src/main/kotlin/Kept.kt'],
                             [name for name, _ in source_files(root)])

    def test_declared_input_cannot_add_an_ambient_reader_outside_named_ingress(self):
        result = violations('core/Pure.kt', 'System.getenv("KAST_INDEXER_MAX_HEAP")', {'KAST_INDEXER_MAX_HEAP'}, {'cli/Ingress.kt'})
        self.assertEqual([(Failure.UNOWNED_INGRESS, 'core/Pure.kt')], result)

    def test_unknown_script_inputs_and_jvm_properties_are_covered(self):
        self.assertEqual([(Failure.UNDECLARED_KEY, 'KAST_NEW')], violations('install.sh', '${KAST_NEW:-}', set(), {'install.sh'}))
        self.assertEqual([(Failure.UNDECLARED_KEY, 'kast.new.proof')], violations('cli/Ingress.kt', 'System.getProperty("kast.new.proof")', set(), {'cli/Ingress.kt'}))

    def test_symbolic_property_reader_still_requires_declared_key_and_owner(self):
        source = 'private const val PROPERTY = "kast.new.proof"; System.getProperty(PROPERTY)'
        self.assertEqual([(Failure.UNDECLARED_KEY, 'kast.new.proof')], violations('cli/Ingress.kt', source, set(), {'cli/Ingress.kt'}))
        self.assertEqual([], violations('core/Receipt.kt', 'values.getProperty("kast.payload.digest")', set(), set()))

    def test_named_reads_and_third_party_values_are_not_blanket_rejected(self):
        source = 'System.getenv("KAST_INDEXER_MAX_HEAP"); System.getProperty("java.home"); System.getenv("GITHUB_TOKEN")'
        self.assertEqual([], violations('cli/Ingress.kt', source, {'KAST_INDEXER_MAX_HEAP'}, {'cli/Ingress.kt'}))
        self.assertEqual([], violations('core/Pure.kt', 'val KAST_OPERATION = "query.run"', set(), set()))

if __name__ == '__main__':
    unittest.main()
