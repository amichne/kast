"""Prove each kast-recipe rejection against its schema, through the generated shell function that prints it.

The expected document of each reason is built here from the schema and the values given, and encoded by Python's JSON
encoder. The shell output must equal it byte for byte, so the generated escaping is checked against an independent
encoder rather than against itself.
"""

from __future__ import annotations

import importlib.util
import json
import re
import shutil
import subprocess
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCHEMA = ROOT / "packaging/internal/recipe/recipe-rejections.schema.json"
GENERATOR = ROOT / "packaging/internal/recipe/generate_recipe_rejections.py"
HELPER = ROOT / "agent-tools/skills/kast/scripts/recipe-rejections.sh"
RECIPE = ROOT / "agent-tools/skills/kast/scripts/kast-recipe"
SHELL = shutil.which("sh")
# Text that a refusal carries from its caller: quotes, escapes, every control-character class, format directives,
# shell syntax and multibyte UTF-8.
HOSTILE = 'a"b\\c\nd\te\rf\bg\fh\x01i\x1fj\x7fk %s %% \' $HOME `x` é 🙂'
CANDIDATE_ROWS = '[{"location":"src/A.kt:3","signature":"fun a(): Unit","ref":"exact:v5:A"}]'
CANDIDATE_FILES = '{"src/A.kt":["3","9"],"src/B.kt":4}'
# Each reason that rejects the arguments rather than a valid request. It exits 2, as every Kast usage error does.
USAGE_REASONS = {
    "ACCEPTED_COMPLETENESS_INVALID", "DECLARED_EFFECT_SET_IDS_INVALID", "FIELD_UNKNOWN", "FLAG_NOT_A_RELATION_SCOPE",
    "FLAG_OWNED_BY_RECIPE", "FLOW_INVALID", "GENERATED_INVALID", "IMPACT_VIEW_CONFLICT", "MAX_DECLARATIONS_INVALID",
    "MAX_USES_INVALID", "NAME_INVALID", "PACKAGE_NAME_INVALID", "PATH_INDEX_INVALID", "REQUEST_TAKES_ONE_FILE",
    "SEED_INDEX_INVALID", "SOURCES_INVALID", "VALUE_NOT_REPRESENTABLE", "WALK_DEPTH_INVALID",
    "WALK_DISPATCH_REQUIRES_CALLERS", "WALK_RELATION_INVALID",
}


def load_generator():
    spec = importlib.util.spec_from_file_location("generate_recipe_rejections", GENERATOR)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def schema() -> dict:
    return json.loads(SCHEMA.read_text(encoding="utf-8"))


def sample(shape: dict) -> str:
    """One admitted value for a property that is not a constant, as the shell receives it."""
    match shape["type"]:
        case "string" if "enum" in shape:
            return shape["enum"][-1]
        case "string":
            return HOSTILE
        case "integer":
            return "21"
        case "array":
            return CANDIDATE_ROWS
        case "object":
            return CANDIDATE_FILES
    raise AssertionError(f"no sample for {shape}")


def expected(reason: str, values: list[str]) -> bytes:
    """The document that the schema defines for REASON with VALUES, as Python's encoder writes it."""
    document = {}
    remaining = iter(values)
    for name, shape in schema()["$defs"][reason]["properties"].items():
        if "const" in shape:
            document[name] = shape["const"]
        else:
            value = next(remaining)
            document[name] = json.loads(value) if shape["type"] in ("integer", "array", "object") else value
    assert next(remaining, None) is None
    return (json.dumps(document, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def refuse(*arguments: str) -> subprocess.CompletedProcess[bytes]:
    assert SHELL is not None
    return subprocess.run([SHELL, "-c", '. "$0"; refuse "$@"', str(HELPER), *arguments],
                          capture_output=True, check=False, env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"})


class RejectionContractTest(unittest.TestCase):
    def test_each_reason_prints_the_document_its_schema_defines(self) -> None:
        for reason, variant in schema()["$defs"].items():
            values = [sample(shape) for shape in variant["properties"].values() if "const" not in shape]
            with self.subTest(reason=reason):
                result = refuse(reason, *values)
                status = 2 if reason in USAGE_REASONS else 64
                self.assertEqual((status, b""), (result.returncode, result.stderr))
                self.assertEqual(expected(reason, values), result.stdout)

    def test_each_argument_reason_is_a_usage_error_and_each_other_reason_a_refusal(self) -> None:
        for reason, variant in schema()["$defs"].items():
            with self.subTest(reason=reason):
                self.assertEqual("usage" if reason in USAGE_REASONS else "refusal", variant["x-recipe-exit"])
        self.assertLessEqual(USAGE_REASONS, set(schema()["$defs"]))

    def test_text_is_escaped_as_the_json_encoder_escapes_it(self) -> None:
        for text in (HOSTILE, "plain", "\\", '"', "".join(chr(c) for c in range(1, 32)), "émoji 🙂 中文"):
            with self.subTest(text=text):
                values = [text, "3", CANDIDATE_FILES]
                result = refuse("TOO_MANY_DECLARATIONS", *values)
                self.assertEqual(expected("TOO_MANY_DECLARATIONS", values), result.stdout)
                self.assertEqual(text, json.loads(result.stdout)["name"])

    def test_every_enumerated_token_is_admitted(self) -> None:
        for kind in schema()["$defs"]["SUBJECT_NOT_OVERRIDABLE"]["properties"]["kind"]["enum"]:
            with self.subTest(kind=kind):
                self.assertEqual(expected("SUBJECT_NOT_OVERRIDABLE", [kind]),
                                 refuse("SUBJECT_NOT_OVERRIDABLE", kind).stdout)

    def test_a_call_that_breaks_the_contract_prints_no_document(self) -> None:
        calls = {
            "unknown reason": ("NOT_A_REASON",),
            "no reason": (),
            "extra value": ("NO_DECLARATION", "x"),
            "missing value": ("TOO_MANY_DECLARATIONS", "name", "3"),
            "token outside its enum": ("SUBJECT_NOT_OVERRIDABLE", "function"),
            "empty text": ("TOO_MANY_DECLARATIONS", "", "3", CANDIDATE_FILES),
            "count with a sign": ("TOO_MANY_DECLARATIONS", "n", "-1", CANDIDATE_FILES),
            "count with a leading zero": ("TOO_MANY_DECLARATIONS", "n", "03", CANDIDATE_FILES),
            "count that is not a number": ("TOO_MANY_DECLARATIONS", "n", "3x", CANDIDATE_FILES),
            "object where an array belongs": ("AMBIGUOUS_DECLARATION", CANDIDATE_FILES),
            "array where an object belongs": ("TOO_MANY_DECLARATIONS", "n", "3", CANDIDATE_ROWS),
        }
        for case, arguments in calls.items():
            with self.subTest(case=case):
                result = refuse(*arguments)
                self.assertEqual((70, b""), (result.returncode, result.stdout))
                self.assertIn(b"kast-recipe: defect: refuse", result.stderr)

    def test_the_recipe_names_each_reason_of_the_schema_and_no_other(self) -> None:
        code = "\n".join(line for line in RECIPE.read_text(encoding="utf-8").splitlines()
                         if not line.lstrip().startswith("#"))
        named = set(re.findall(r"\brefuse ([A-Z][A-Z_]*)\b", code))
        named |= set(re.findall(r'type: "RECIPE_REJECTED", reason: "([A-Z_]+)"', code))
        self.assertNotRegex(code, r'\brefuse "?\$', "a reason chosen at run time escapes this check")
        self.assertEqual(set(schema()["$defs"]), named)

    def test_the_recipe_writes_no_rejection_by_hand(self) -> None:
        recipe = RECIPE.read_text(encoding="utf-8")
        printed = [line for line in recipe.splitlines() if re.search(r"""printf[^|]*'\{"type":"RECIPE_REJECTED\"""", line)]
        self.assertEqual([], printed)

    def test_a_property_outside_the_jq_projection_shape_is_reason_only(self) -> None:
        # The sites projection builds PATH_NOT_REPRESENTABLE inside Kast's jq, so its shape must stay reason-only.
        self.assertEqual(["type", "reason"], list(schema()["$defs"]["PATH_NOT_REPRESENTABLE"]["properties"]))

    def test_the_helper_is_the_generator_output(self) -> None:
        generator = load_generator()
        rejections = generator.parse_schema(SCHEMA.read_text(encoding="utf-8"))
        self.assertNotIsInstance(rejections, generator.Refused)
        self.assertEqual(generator.render(rejections), HELPER.read_text(encoding="utf-8"))


class GeneratorRefusalTest(unittest.TestCase):
    def setUp(self) -> None:
        self.generator = load_generator()

    def variant(self, reason: str, **extra: dict) -> dict:
        properties = {"type": {"const": "RECIPE_REJECTED"}, "reason": {"const": reason}, **extra}
        return {"type": "object", "x-recipe-exit": "refusal", "additionalProperties": False, "required": list(properties),
                "properties": properties}

    def schema_of(self, **definitions: dict) -> dict:
        return {"oneOf": [{"$ref": f"#/$defs/{reason}"} for reason in definitions], "$defs": definitions}

    def test_each_malformed_schema_is_refused_by_name(self) -> None:
        refusal = self.generator.Refusal
        open_variant = self.variant("OPEN")
        open_variant["additionalProperties"] = True
        optional = self.variant("OPTIONAL", note={"type": "string", "minLength": 1})
        optional["required"] = ["type", "reason"]
        cases = {
            refusal.SCHEMA_UNREADABLE: "{",
            refusal.VARIANTS_MISMATCHED: json.dumps({"oneOf": [], "$defs": {"A": self.variant("A")}}),
            refusal.VARIANT_NOT_CLOSED: json.dumps(self.schema_of(OPEN=open_variant)),
            refusal.VARIANT_NOT_CLOSED + "/optional": json.dumps(self.schema_of(OPTIONAL=optional)),
            refusal.REASON_INVALID: json.dumps(self.schema_of(lower=self.variant("lower"))),
            refusal.REASON_INVALID + "/mismatch": json.dumps(self.schema_of(A=self.variant("B"))),
            refusal.ENVELOPE_INVALID: json.dumps(self.schema_of(A={**self.variant("A"), "properties": {
                "reason": {"const": "A"}, "type": {"const": "RECIPE_REJECTED"}}, "required": ["reason", "type"]})),
            refusal.PROPERTY_UNSUPPORTED: json.dumps(self.schema_of(A=self.variant("A", n={"type": "number"}))),
            refusal.EXIT_INVALID: json.dumps(self.schema_of(A={**self.variant("A"), "x-recipe-exit": "warning"})),
            refusal.EXIT_INVALID + "/absent": json.dumps(self.schema_of(
                A={key: value for key, value in self.variant("A").items() if key != "x-recipe-exit"})),
        }
        for name, text in cases.items():
            with self.subTest(case=name):
                result = self.generator.parse_schema(text)
                self.assertIsInstance(result, self.generator.Refused)
                self.assertEqual(name.split("/")[0], result.refusal)


class ScopeValueRefusalTest(unittest.TestCase):
    """A bad scope value refuses with one {type, reason} document and status 2, before any Kast call, for each command."""

    def refusal(self, *arguments: str) -> tuple[int, str]:
        # A Kast that fails loudly: the refusal must come before any call.
        result = subprocess.run(
            [SHELL, str(RECIPE), *arguments, "--json"], capture_output=True, text=True, timeout=60,
            env={"PATH": "/usr/bin:/bin", "KAST_RECIPE_KAST": "/bin/false"},
        )
        return result.returncode, result.stdout

    def test_each_query_command_refuses_a_bad_scope_value_in_the_same_shape(self) -> None:
        ref = "exact:v5:AAAAAAAAAAAAAAAAAAAAAA"
        cases = {
            ("callers", "--ref", ref, "--relation-sources=bogus"): "SOURCES_INVALID",
            ("callers", "--ref", ref, "--relation-sources", "production-only"): "SOURCES_INVALID",
            ("callers", "--ref", ref, "--relation-generated=excluded"): "GENERATED_INVALID",
            ("implementations", "--ref", ref, "--relation-sources=bogus"): "SOURCES_INVALID",
            ("implementations", "--ref", ref, "--supers", "--relation-generated", "no"): "GENERATED_INVALID",
            ("walk", "--ref", ref, "--relation", "callers", "--relation-sources=bogus"): "SOURCES_INVALID",
            ("walk", "--ref", ref, "--relation", "callers", "--relation-generated", "no"): "GENERATED_INVALID",
            ("uses", "--ref", ref, "--relation-sources=bogus"): "SOURCES_INVALID",
            ("uses", "--ref", ref, "--dispatch", "--impl-sources=bogus"): "SOURCES_INVALID",
            ("uses", "--ref", ref, "--dispatch", "--site-generated=no"): "GENERATED_INVALID",
        }
        for arguments, reason in cases.items():
            with self.subTest(arguments=arguments):
                status, stdout = self.refusal(*arguments)
                self.assertEqual((2, {"type": "RECIPE_REJECTED", "reason": reason}), (status, json.loads(stdout)))


if __name__ == "__main__":
    unittest.main()
