"""Check anchor resolution on owned temporary revisions and on this checkout."""

from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path

from extract import (
    INVENTORY_HEADER,
    AnchorStatus,
    UNOWNED,
    ExtractionFailed,
    ModuleId,
    RepositoryPath,
    RequestFailure,
    Resolved,
    Revision,
    Unresolved,
    extract,
    module_of,
    resolve,
)
from flow import Form, Shape

ROOT = Path(__file__).resolve().parents[3]
SOURCE = "kotlin/engine/demo/src/main/kotlin/Demo.kt"
INVENTORY = f"{INVENTORY_HEADER}\nmember\t:demo\tkotlin/engine/demo\tdemo\tSERVICE\n"


def revision(files: dict[str, str]) -> tuple[tempfile.TemporaryDirectory[str], Revision]:
    owned = tempfile.TemporaryDirectory()
    for path, text in files.items():
        target = Path(owned.name) / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    return owned, Revision(Path(owned.name), frozenset(RepositoryPath(path) for path in files))


class AnchorTest(unittest.TestCase):
    def test_sealed_variants_are_direct_subtypes_only(self) -> None:
        source = (
            "sealed interface Stop {\n"
            "    data class Named(val cause: Stop) : Stop\n"
            "    data class Wrapped(val stop: Stop) :\n"
            "        Other\n"
            "    class Hidden private constructor(val x: Int) : Base(x), Stop {\n"
            "    data object Done : Stop\n"
            "}\n"
            "fun Stop.explain(): String = \"\"\n"
        )
        owned, examined = revision({SOURCE: source})
        with owned:
            anchor = resolve(examined, RepositoryPath(SOURCE), Form.KOTLIN, "Stop", Shape.SEALED)
        self.assertEqual(Resolved(1, ("Done", "Hidden", "Named")), anchor)

    def test_enum_entries_stop_at_the_entry_list_end(self) -> None:
        source = "enum class Cause(val code: Int) {\n    /** Doc. */\n    FIRST(1),\n    SECOND(2);\n    val NOT_AN_ENTRY = 3\n}\n"
        owned, examined = revision({SOURCE: source})
        with owned:
            anchor = resolve(examined, RepositoryPath(SOURCE), Form.KOTLIN, "Cause", Shape.ENUM)
        self.assertEqual(Resolved(1, ("FIRST", "SECOND")), anchor)

    def test_receiver_qualified_name_separates_overloads(self) -> None:
        source = "internal fun Path.document(): Int = 1\nprivate fun Step.document(): Int = 2\n"
        owned, examined = revision({SOURCE: source})
        with owned:
            path = RepositoryPath(SOURCE)
            self.assertEqual(Unresolved(AnchorStatus.DECLARATION_AMBIGUOUS), resolve(examined, path, Form.KOTLIN, "document", None))
            self.assertEqual(Resolved(2, ()), resolve(examined, path, Form.KOTLIN, "Step.document", None))

    def test_missing_file_and_missing_declaration_are_distinct(self) -> None:
        owned, examined = revision({SOURCE: "class Present\n"})
        with owned:
            self.assertEqual(
                Unresolved(AnchorStatus.FILE_MISSING), resolve(examined, RepositoryPath("Absent.kt"), Form.KOTLIN, "Present", None)
            )
            self.assertEqual(
                Unresolved(AnchorStatus.DECLARATION_MISSING), resolve(examined, RepositoryPath(SOURCE), Form.KOTLIN, "Absent", None)
            )

    def test_go_and_shell_forms(self) -> None:
        owned, examined = revision({"run.go": "func (r *runner) Run(args []string) {}\n", "recipe": "  cmd_impact() {\n"})
        with owned:
            self.assertEqual(Resolved(1, ()), resolve(examined, RepositoryPath("run.go"), Form.GO, "Run", None))
            self.assertEqual(Resolved(1, ()), resolve(examined, RepositoryPath("recipe"), Form.SHELL, "cmd_impact", None))


class OwnershipTest(unittest.TestCase):
    def test_the_most_specific_owner_wins_and_an_unowned_path_is_named(self) -> None:
        owners = {"kotlin/engine": ModuleId(":engine"), "kotlin/engine/demo": ModuleId(":demo")}
        self.assertEqual(ModuleId(":demo"), module_of(SOURCE, owners))
        self.assertEqual(ModuleId(":engine"), module_of("kotlin/engine/Other.kt", owners))
        self.assertEqual(UNOWNED, module_of("kotlin/engine-tools/Other.kt", owners))


class ExtractionTest(unittest.TestCase):
    def test_unknown_inventory_header_fails_closed(self) -> None:
        owned, examined = revision({"gradle/projects.tsv": "id\tdirectory\n"})
        with owned, self.assertRaises(ExtractionFailed) as failed:
            extract(examined)
        self.assertEqual(RequestFailure.BAD_INVENTORY, failed.exception.failure)

    def test_unresolved_anchor_stays_in_the_graph_with_a_warning(self) -> None:
        owned, examined = revision({"gradle/projects.tsv": INVENTORY})
        with owned:
            extraction = extract(examined)
        entities = extraction["entities"]
        assert isinstance(entities, list)
        stage = next(item for item in entities if item["id"] == "stage:query-service")  # pyright: ignore[reportUnknownVariableType]
        self.assertEqual("file-missing", stage["data"]["anchor"])
        self.assertEqual("inferred", stage["confidence"])
        self.assertIn("warnings", extraction)

    def test_every_anchor_resolves_in_this_checkout(self) -> None:
        listed = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout
        extraction = extract(Revision(ROOT, frozenset(RepositoryPath(path) for path in listed.splitlines())))
        self.assertNotIn("warnings", extraction)


if __name__ == "__main__":
    unittest.main()
