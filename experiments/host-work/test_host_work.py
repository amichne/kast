"""Rules of the measurement: what counts as work, which records can be compared, and which runs are refused."""

from __future__ import annotations

import json
import tempfile
import unittest
import zipfile
from dataclasses import replace
from pathlib import Path

import host
from decoding import ContractError
from host import Container, Installation, MeasurementError
from host_work import RECORDS, already_measured, comparison_lines
from records import (
    Comparison, DifferentRulers, Direction, Machine, Pass, PassComparison, Phase, Record, Ruler, Source, SourceState,
    compare, decode_record, encode_record, load_records, load_rulers,
)
from receipts import OperationCount, Work, parse_receipt, total_work
from scale import Scale, load_scale, read_work

HERE = Path(__file__).resolve().parent
SCALE = Scale(1, {"ANALYSIS": 100, "LOOKUP": 3, "SCOPE": 1}, {"ATTEMPT": "it holds the other operations"})
RULER = Ruler("small", "a" * 40, 1, "patch", ("affected",), "purpose")
MACHINE = Machine("Linux", "x86_64", "Processor", 4)


def native_call(call: str, parent: str, entered: int, nanos: int, qualification: str = "EXACT") -> dict[str, object]:
    owner = {"type": "root"} if parent == "root" else {"type": "call", "call": parent}
    return {
        "call": call, "parent": owner, "entered": entered, "returned": entered, "cancelled": 0, "failed": 0,
        "unfinished": 0, "qualification": qualification, "firstEntry": {"type": "not-entered"}, "durationNanos": nanos,
    }


def receipt_line(calls: list[dict[str, object]], version: int = 17, pid: int = 7, read_id: str = "read") -> str:
    body = {
        "schemaVersion": version, "pid": pid, "readId": read_id, "durationNanos": 1000,
        "counters": [
            {"counter": "PAGES", "contributor": "NONE", "count": 2},
            {"counter": "PAGES", "contributor": "OTHER", "count": 3},
            {"counter": "NEVER", "contributor": "NONE", "count": 0},
        ],
        "nativeCalls": calls,
        "nativeCallVocabulary": ["ATTEMPT", "ANALYSIS", "LOOKUP", "SCOPE"],
    }
    return "2026-12-28 22:29:46,169 [1] INFO - Kast - kast_semantic_read " + json.dumps(body) + "\n"


def record(operations: dict[str, int], vocabulary: frozenset[str] = frozenset(SCALE.prices), answer: str = "same",
           machine: Machine = MACHINE, ruler: str = RULER.digest, state: SourceState = SourceState.CHECKOUT, wall: int = 5000) -> Record:
    counts = {name: OperationCount(entered, entered * 10) for name, entered in operations.items()}
    work = Work(4, 1_000_000_000, vocabulary, counts, {"PAGES": 5})
    source = Source(state, "c" * 40, {"kotlin": "k" * 40, "build-logic": "b" * 40}, "0.0.1")
    return Record("small", ruler, "2026-12-28T22:00:00Z", source, machine, answer, Pass(wall, work), Pass(wall, work))


class ReceiptTest(unittest.TestCase):
    def test_own_time_excludes_the_operations_that_an_operation_called(self) -> None:
        line = receipt_line([native_call("ATTEMPT", "root", 1, 900), native_call("ANALYSIS", "ATTEMPT", 2, 600), native_call("LOOKUP", "ANALYSIS", 5, 100)])
        work = total_work([parse_receipt(line)])
        self.assertEqual({"ATTEMPT": OperationCount(1, 300), "ANALYSIS": OperationCount(2, 500), "LOOKUP": OperationCount(5, 100)}, work.operations)
        self.assertEqual({"PAGES": 5}, work.counters)

    def test_an_operation_that_never_ran_stays_in_the_vocabulary(self) -> None:
        work = total_work([parse_receipt(receipt_line([native_call("SCOPE", "root", 0, 0)]))])
        self.assertNotIn("SCOPE", work.operations)
        self.assertIn("SCOPE", work.vocabulary)

    def test_a_saturated_count_is_refused(self) -> None:
        with self.assertRaisesRegex(ContractError, "SATURATED"):
            parse_receipt(receipt_line([native_call("SCOPE", "root", 5, 1, "SATURATED")]))

    def test_another_receipt_format_is_refused(self) -> None:
        with self.assertRaisesRegex(ContractError, "18 was found"):
            parse_receipt(receipt_line([], version=18))

    def test_a_command_without_receipts_has_unknown_work(self) -> None:
        with self.assertRaisesRegex(ContractError, "no receipt"):
            total_work([])


class ScaleTest(unittest.TestCase):
    def test_steps_come_from_counts_and_never_from_time(self) -> None:
        slow = Work(1, 5000, frozenset(SCALE.prices), {"ANALYSIS": OperationCount(2, 4000), "SCOPE": OperationCount(50, 100)}, {})
        fast = Work(1, 500, frozenset(SCALE.prices), {"ANALYSIS": OperationCount(2, 400), "SCOPE": OperationCount(50, 10)}, {})
        self.assertEqual(250, read_work(SCALE, slow, slow.vocabulary).steps)
        self.assertEqual(250, read_work(SCALE, fast, fast.vocabulary).steps)

    def test_time_outside_the_priced_operations_is_reported(self) -> None:
        work = Work(1, 1000, frozenset({"SCOPE", "ATTEMPT", "NEW"}), {"SCOPE": OperationCount(4, 400), "ATTEMPT": OperationCount(1, 500), "NEW": OperationCount(1, 50)}, {})
        reading = read_work(SCALE, work, work.vocabulary)
        self.assertEqual((400, 600, 40), (reading.counted_nanos, reading.uncounted_nanos, reading.counted_percent))
        self.assertEqual({"NEW"}, reading.unpriced)


class ComparisonTest(unittest.TestCase):
    def compared(self, before: Record, after: Record) -> Comparison:
        result = compare(SCALE, before, after)
        assert isinstance(result, Comparison)
        return result

    def first(self, before: Record, after: Record) -> PassComparison:
        first, repeat = self.compared(before, after).passes
        self.assertEqual((Phase.FIRST, Phase.REPEAT), (first.phase, repeat.phase))
        return first

    def test_the_clock_that_contradicts_the_steps_is_named(self) -> None:
        text = "\n".join(comparison_lines(self.compared(record({"SCOPE": 10}), record({"SCOPE": 30}, wall=1000))))
        self.assertIn("MORE WORK", text)
        self.assertIn("CLOCK DISAGREES: LESS time", text)

    def test_less_work_names_the_operation(self) -> None:
        result = self.first(record({"ANALYSIS": 10, "SCOPE": 5}), record({"ANALYSIS": 4, "SCOPE": 5}))
        self.assertIs(Direction.LESS, result.direction)
        self.assertEqual([("ANALYSIS", -600)], [(change.operation, change.steps) for change in result.changes])

    def test_a_difference_below_the_resolution_is_the_same_work(self) -> None:
        result = self.first(record({"SCOPE": 39_769_062}), record({"SCOPE": 39_769_288}))
        self.assertIs(Direction.SAME, result.direction)
        self.assertEqual((), result.changes)

    def test_an_operation_that_the_old_build_cannot_count_is_no_new_work(self) -> None:
        old = record({"SCOPE": 10}, vocabulary=frozenset({"SCOPE"}))
        result = self.compared(old, record({"SCOPE": 10, "LOOKUP": 900}))
        self.assertIs(Direction.SAME, result.passes[0].direction)
        self.assertEqual(("ANALYSIS", "LOOKUP"), result.unmeasured)

    def test_less_work_with_another_answer_is_marked(self) -> None:
        result = self.compared(record({"SCOPE": 10}), record({"SCOPE": 1}, answer="other"))
        self.assertFalse(result.same_answer)
        self.assertIn("ANSWER DIFFERS", "\n".join(comparison_lines(result)))

    def test_clock_time_is_compared_only_on_equal_machines(self) -> None:
        other = Machine("Darwin", "arm64", "Other", 10)
        self.assertEqual(1, len(self.first(record({"SCOPE": 1}), record({"SCOPE": 1})).times))
        self.assertEqual((), self.first(record({"SCOPE": 1}), record({"SCOPE": 1}, machine=other)).times)

    def test_two_rulers_are_not_comparable(self) -> None:
        self.assertIsInstance(compare(SCALE, record({"SCOPE": 1}), record({"SCOPE": 1}, ruler="other")), DifferentRulers)


class RecordTest(unittest.TestCase):
    def test_a_record_keeps_every_fact(self) -> None:
        original = record({"SCOPE": 3, "ANALYSIS": 1})
        body = encode_record(original)
        self.assertEqual(original, decode_record(body, "record"))
        document = json.loads(body)
        self.assertEqual({"operation": "ANALYSIS", "entered": 1, "ownNanos": 10}, document["first"]["operations"][0])
        self.assertEqual("CHECKOUT", document["source"]["state"])

    def test_unknown_and_missing_fields_are_refused(self) -> None:
        document = json.loads(encode_record(record({"SCOPE": 3})))
        for change in ({**document, "extra": 1}, {key: value for key, value in document.items() if key != "machine"}):
            with self.subTest(fields=sorted(change)), self.assertRaises(ContractError):
                decode_record(json.dumps(change), "record")

    def test_a_kept_record_serves_the_same_code_and_never_uncommitted_code(self) -> None:
        kept = (record({"SCOPE": 3}),)
        self.assertEqual(kept, already_measured(kept, RULER, Source(SourceState.CHECKOUT, "d" * 40, {"kotlin": "k" * 40, "build-logic": "b" * 40}, "0.0.2")))
        self.assertEqual((), already_measured(kept, RULER, Source(SourceState.CHECKOUT, "c" * 40, {"kotlin": "k" * 40, "build-logic": "n" * 40}, "0.0.1")))
        self.assertEqual((), already_measured(kept, RULER, Source(SourceState.UNCOMMITTED, "c" * 40, {"kotlin": "k" * 40, "build-logic": "b" * 40}, "0.0.1")))


class HostTest(unittest.TestCase):
    def test_a_change_of_each_build_input_needs_a_new_measurement(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory)
            installation = Installation("0.0.1", "c" * 40, "runtime", {}, checkout)

            def git(*arguments: str) -> None:
                identity = ("-c", "user.name=test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false")
                host.run(["git", *identity, *arguments], checkout, "TEST_GIT")

            def write(path: str, content: str) -> None:
                target = checkout / path if "." in path else checkout / path / "file"
                target.parent.mkdir(exist_ok=True)
                target.write_text(content)

            git("init", "--quiet")
            for path in (*host.BUILD_INPUTS, "docs"):
                write(path, "first")
            git("add", "-A")
            git("commit", "--quiet", "-m", "first")
            kept = (replace(record({"SCOPE": 3}), source=host.checkout_source(checkout, installation)),)
            write("docs", "second")
            self.assertEqual(kept, already_measured(kept, RULER, host.checkout_source(checkout, installation)))
            for path in host.BUILD_INPUTS:
                with self.subTest(path=path):
                    write(path, f"changed {path}")
                    self.assertIs(SourceState.UNCOMMITTED, host.checkout_source(checkout, installation).state)
                    git("commit", "--quiet", "-m", path, "--", path)
                    changed = host.checkout_source(checkout, installation)
                    self.assertIs(SourceState.CHECKOUT, changed.state)
                    self.assertEqual((), already_measured(kept, RULER, changed))
                    kept = (replace(kept[0], source=changed),)

    def test_the_answer_digest_ignores_only_the_tokens(self) -> None:
        def answer(token: str, line: int, state: str = "COMPLETE") -> str:
            return json.dumps({"completeness": {"state": state, "gaps": []}, "changed": [{"ref": token, "line": line}], "changed_set": {"result": token}})

        self.assertEqual(host.answer_digest(answer("a", 1)), host.answer_digest(answer("b", 1)))
        self.assertNotEqual(host.answer_digest(answer("a", 1)), host.answer_digest(answer("a", 2)))
        with self.assertRaisesRegex(MeasurementError, "PARTIAL_ANSWER"):
            host.answer_digest(answer("a", 1, "PARTIAL"))

    def test_a_query_answer_must_be_complete_and_hold_every_row(self) -> None:
        def answer(token: str, line: int, state: str = "COMPLETE", **more: object) -> str:
            scan = {"inventory_nanoseconds": len(token), "ordering": "FILE"}
            document = {"items": [{"ref": token, "line": line}], "live": {"host": token}, "discovery_observations": [scan], **more}
            return json.dumps({"type": state, "document": document})

        self.assertEqual(host.answer_digest(answer("a", 1)), host.answer_digest(answer("bb", 1)))
        self.assertNotEqual(host.answer_digest(answer("a", 1)), host.answer_digest(answer("a", 2)))
        with self.assertRaisesRegex(MeasurementError, "PARTIAL_ANSWER.*FAILURES"):
            host.answer_digest(answer("a", 1, "PARTIAL", completeness={"gaps": ["FAILURES"]}))
        with self.assertRaisesRegex(MeasurementError, "PAGED_ANSWER"):
            host.answer_digest(answer("a", 1, next_cursor=78))

    def test_a_container_reads_the_state_of_its_current_generation(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            container = Container(root)
            for profile, name in ((root, "old"), (root / "generations/new", "new")):
                plugin = profile / f"state/home/.local/share/JetBrains/Idea/plugins/{host.PLUGIN}"
                plugin.mkdir(parents=True)
                (profile / "state/log").mkdir()
                (profile / "state/log/idea.log").write_text(receipt_line([], read_id=name))
            for generation, profile in ((None, root), ("new", root / "generations/new")):
                (root / "generation.json").write_text(json.dumps({"runtime": "runtime", "generation": generation}))
                with self.subTest(generation=generation):
                    self.assertTrue(container.plugin.is_relative_to(profile / "state"))
                    expected = "old" if generation is None else "new"
                    self.assertEqual([expected], [parse_receipt(line).read_id for line in container.receipt_lines()])

    def test_a_host_with_another_contract_is_refused(self) -> None:
        contract = {"runtimeProtocolIdentity": "v3", "operationRegistryDigest": "one", "wireSchemaDigest": "one", "capabilities": ["query"]}
        with tempfile.TemporaryDirectory() as directory:
            plugin = Path(directory)
            (plugin / "lib").mkdir()
            with zipfile.ZipFile(plugin / "lib/kast-ide-hosted.jar", "w") as jar:
                jar.writestr("hosted-contract.json", json.dumps(contract))
            same = Installation("0.0.1", "c" * 40, "runtime", contract, plugin)
            host.require_same_contract(same, plugin)
            other = Installation("0.0.1", "c" * 40, "runtime", {**contract, "wireSchemaDigest": "two"}, plugin)
            with self.assertRaisesRegex(MeasurementError, "CONTRACT_MISMATCH.*wireSchemaDigest"):
                host.require_same_contract(other, plugin)


class CommittedStateTest(unittest.TestCase):
    """A changed ruler would silently break the comparison, so each kept record must match its ruler."""

    RULERS = load_rulers(HERE / "rulers.json")

    def test_each_ruler_has_one_record_and_records_holds_nothing_else(self) -> None:
        self.assertEqual({f"{ruler}.json" for ruler in self.RULERS}, {path.name for path in RECORDS.iterdir()})

    def test_each_kept_record_matches_its_unchanged_ruler(self) -> None:
        for name, ruler in self.RULERS.items():
            (kept,) = load_records(RECORDS / f"{name}.json")
            with self.subTest(ruler=name):
                self.assertEqual((name, ruler.digest), (kept.ruler, kept.ruler_digest))
                self.assertIsNot(SourceState.UNCOMMITTED, kept.source.state)

    def test_the_scale_prices_every_operation_of_the_kept_records(self) -> None:
        scale = load_scale(HERE / "scale.json")
        self.assertEqual(set(), scale.prices.keys() & scale.uncounted.keys())
        for name in self.RULERS:
            for kept in load_records(RECORDS / f"{name}.json"):
                for phase in Phase:
                    self.assertEqual(frozenset(), read_work(scale, kept.run_of(phase).work, kept.vocabulary).unpriced)


if __name__ == "__main__":
    unittest.main()
