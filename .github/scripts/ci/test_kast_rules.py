"""The committed rules cover the functions that verifyKastArchitecture reads, and a disagreement fails."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
from pathlib import Path
from types import ModuleType

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "config/kast-rules/kast-rules"

# The inventory names these references, and no rule can. A constructor has no library key. Java and Kotlin have two
# names for the type of Boolean.getBoolean.
WITHOUT_A_RULE = {
    "v1:library:java_method:java.io.File.<init>:(java.lang.String)",
    "v1:library:java_method:java.lang.Boolean.getBoolean:(java.lang.String)",
    "v1:library:java_method:java.security.SecureRandom.<init>:()",
}


def load() -> ModuleType:
    loader = SourceFileLoader("kast_rules", str(SCRIPT))
    spec = spec_from_loader(loader.name, loader)
    assert spec is not None
    module = module_from_spec(spec)
    # A dataclass reads its module by name.
    sys.modules[loader.name] = module
    loader.exec_module(module)
    return module


class KastRulesTest(unittest.TestCase):
    def test_a_rule_covers_each_function_of_the_inventory(self) -> None:
        script = load()
        rules = script.rules()

        self.assertEqual(set(script.inventory()) - WITHOUT_A_RULE, {rule.target for rule in rules})
        for rule in rules:
            self.assertEqual(rule.path.stem, rule.document["id"])
            self.assertEqual("kotlin/engine/kernel", rule.document["constraint"]["scope"]["directory"])

    def test_a_descriptor_gives_the_types_of_a_library_key(self) -> None:
        types = load().parameters("(Ljava/util/Map$Entry;[[JZ)V")

        self.assertEqual(["java.util.Map.Entry", "long[][]", "boolean"], list(types))

    def test_only_equal_modules_agree(self) -> None:
        script = load()
        modules = script.inventory()
        callers = {rule.document["id"]: sorted(modules[rule.target]) for rule in script.rules()}
        complete = {rule: self.report(names) for rule, names in callers.items()}
        extended = [*callers["kernel-no-wall-clock"], ":kernel"]
        missing = complete | {"kernel-no-elapsed-clock": self.report([":cli"])}
        additional = complete | {"kernel-no-wall-clock": self.report(extended)}
        partial = complete | {"kernel-no-wall-clock": self.report(callers["kernel-no-wall-clock"], "PARTIAL")}

        self.assertEqual(0, self.run_with(complete).returncode)
        for reports, difference in (
            (missing, "only-class-files=:coordinator"),
            (additional, "only-kast=:kernel"),
            (partial, "partial-read"),
        ):
            run = self.run_with(reports)
            self.assertEqual(1, run.returncode, run.stdout)
            self.assertIn(difference, run.stdout)

    def test_a_rule_that_is_not_proven_fails_the_check(self) -> None:
        rules = [rule.document["id"] for rule in load().rules()]
        empty = self.report([])
        proven = {rule: empty | {"result": "PROVEN_ABSENT"} for rule in rules}
        open_rule = proven | {rules[0]: empty | {"result": "NOT_PROVEN"}}

        self.assertEqual(0, self.run_with(proven, "check").returncode)
        self.assertEqual(1, self.run_with(open_rule, "check").returncode)
        self.assertEqual(2, self.run_with({}, "check").returncode)

    @staticmethod
    def report(modules: list[str], state: str = "COMPLETE") -> dict[str, object]:
        """The first module passes the function as a value, and each other one calls it."""
        roots = {owner: root for root, owner in load().source_roots().items()}
        uses = [{"file": f"{roots[module]}A.kt"} for module in modules]
        return {
            "result": "VIOLATED",
            "completeness": {"state": state},
            "violations": uses[1:],
            "function_values": uses[:1],
            "unclassified": [],
        }

    @staticmethod
    def run_with(reports: dict[str, dict[str, object]], command: str = "compare") -> subprocess.CompletedProcess[str]:
        """Runs the script with a `kast` that gives the report of each rule id, and nothing for another id."""
        with tempfile.TemporaryDirectory() as directory:
            kast = Path(directory) / "kast"
            kast.write_text(
                f"#!{sys.executable}\nimport json, sys\n"
                f"report = json.loads({json.dumps(json.dumps(reports))}).get(json.load(open(sys.argv[3]))['id'])\n"
                "print(json.dumps(report) if report else 'refused')\n"
            )
            kast.chmod(0o755)
            environment = os.environ | {"PATH": f"{directory}{os.pathsep}{os.environ['PATH']}"}
            return subprocess.run(
                [sys.executable, SCRIPT, command], env=environment, text=True, capture_output=True, check=False
            )


if __name__ == "__main__":
    unittest.main()
