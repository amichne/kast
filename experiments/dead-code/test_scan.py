import json
import unittest
from dataclasses import asdict, dataclass, replace

from scan import (
    Failure,
    Outcome,
    Reference,
    assess,
    bind,
    inventory,
    main_files,
    shortlist,
)


@dataclass(frozen=True)
class Model:
    id: str = "COMPILER_RESOLVED_STATIC_V1"


@dataclass(frozen=True)
class Summary:
    state: str = "COMPLETE"
    total: int = 0
    failures: int = 0
    omissions: int = 0
    excluded_callback_calls: int = 0
    gaps: tuple[str, ...] = ()
    proof_model: Model = Model()


@dataclass(frozen=True)
class Occurrence:
    target: str
    file: str
    owner: str
    context: str


@dataclass(frozen=True)
class Reply:
    completeness: Summary = Summary()
    items: tuple[Occurrence, ...] = ()
    result: str = "result-1"

    def encode(self):
        return json.dumps(asdict(self))


@dataclass(frozen=True)
class Preparation:
    type: str = "preparation"
    failure: str = "DEADLINE_EXCEEDED"


@dataclass(frozen=True)
class WorkspaceFailure:
    type: str = "workspace"
    id: str = "workspace-1"
    cause: Preparation = Preparation()


@dataclass(frozen=True)
class Rejection:
    failure: WorkspaceFailure = WorkspaceFailure()
    status: str = "REJECTED"
    boundary: str = "MANAGED_PREPARATION"


@dataclass(frozen=True)
class RejectedReply:
    type: str = "REJECTED_DOCUMENT"
    document: Rejection = Rejection()


class ScanTest(unittest.TestCase):
    def test_workspace_deadline_is_distinct_from_an_empty_result(self):
        self.assertEqual(assess(4, json.dumps(asdict(RejectedReply()))), "preparation_deadline")

    def test_empty_needs_proof(self):
        self.assertEqual(assess(0, Reply().encode()), Outcome.NO_REFERENCES)
        for change in (
            Summary(state="PARTIAL"),
            Summary(total=1),
            Summary(failures=1),
            Summary(omissions=1),
            Summary(gaps=("NOT_EXHAUSTIVE",)),
            Summary(excluded_callback_calls=1),
            Summary(proof_model=Model("other")),
        ):
            with self.subTest(change=change):
                self.assertEqual(assess(0, Reply(change).encode()), Failure.UNPROVEN)

    def test_missing_or_invalid_evidence(self):
        for bad in ("", "{}", "null", '{"items":[]}', '{"completeness":{},"items":[]}'):
            self.assertEqual(assess(0, bad), Failure.INVALID_REPLY)

    def test_exit_status_precedes_any_success_shaped_payload(self):
        for code, expected in (
            (2, "invalid_request"),
            (3, "workspace_rejected"),
            (4, "runtime_failed"),
            (10, "semantic_rejection"),
            (11, "byte_limit"),
            (124, "timeout"),
            (1, "kast_exit"),
        ):
            with self.subTest(code=code):
                self.assertEqual(assess(code, Reply().encode()), expected)

    def test_invalid_counts_and_malformed_occurrences(self):
        reply = Reply().encode()
        for bad in (
            reply.replace('"total": 0', '"total": false'),
            reply.replace('"total": 0', '"total": 1').replace('"items": []', '"items": [null]'),
        ):
            with self.subTest(bad=bad):
                self.assertEqual(assess(0, bad), Failure.INVALID_REPLY)

    def test_callable_reference_counts(self):
        site = Occurrence("demo.work", "Demo.kt", "demo.use", "CALLABLE_REFERENCE")
        self.assertEqual(assess(0, Reply(Summary(total=1), (site,)).encode()), Outcome.REFERENCED)

    def test_generic_extension_can_be_a_lead(self):
        source = "private fun <V, E> Result<V, E>.onlyValue(): V? = null"
        self.assertEqual(shortlist(source), [("onlyValue", 1)])
        self.assertEqual(shortlist(source + "\nval ref = Result<Int, String>::onlyValue"), [])

    def test_singleton_is_file_scoped_and_requires_a_plain_private_function(self):
        self.assertEqual(shortlist("package demo\nprivate fun Int.work() = this\n"), [("work", 2)])
        for source in (
            "private fun work() {}\nval f = ::work",
            "private fun work() {}\n// work",
            "private fun work() {}\nprivate fun work(n: Int) {}",
            "@Hook\nprivate fun work() {}",
            "private operator fun work() {}",
            "internal fun other() {}",
            "private fun main() {}",
        ):
            with self.subTest(source=source):
                self.assertEqual(shortlist(source), [])


class InventoryTest(unittest.TestCase):
    def test_duplicate_or_unscoped_ref_never_selected(self):
        good = Reference("work", "src/Demo.kt", "id-1")
        self.assertEqual(inventory([asdict(good)], good.file), [good])
        for invalid in (
            replace(good, file="../src/Demo.kt"),
            replace(good, file="src/Other.kt"),
            replace(good, ref=""),
            replace(good, file="/src/Demo.kt"),
        ):
            self.assertEqual(inventory([asdict(invalid)], good.file), Failure.INVALID_REPLY)
        self.assertEqual(inventory([asdict(good)] * 2, good.file), Failure.INVALID_REPLY)

    def test_only_one_private_function_can_bind_a_lead(self):
        good = Reference("work", "src/Demo.kt", "id-1")
        other = replace(good, name="another", ref="id-2")
        self.assertEqual(bind([good, other], "work"), good)
        self.assertEqual(bind([other], "work"), Failure.NOT_UNIQUE)
        self.assertEqual(bind([good, replace(good, ref="id-3")], "work"), Failure.NOT_UNIQUE)

    def test_file_selection_excludes_tests_and_other_modules(self):
        names = [
            "mod/src/main/F.kt",
            "mod/src/test/F.kt",
            "mod/src/main/X.java",
            "mod2/src/main/Other.kt",
            "mod/src/main/kotlin/G.kt",
        ]
        self.assertEqual(main_files(names, "mod"), [names[0], names[4]])
