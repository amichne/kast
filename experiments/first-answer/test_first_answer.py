"""Prove that only the correct, complete answer of the right revision passes, and that a report never hides a bad trial.

`controls/` holds real replies of Kast 0.0.6470 for the two files of fixtures/prepared-checkout/main that use `Ledger`.
Each negative case changes one fact of the real answer, or of the question. The expected rows were read in the source.
"""

from __future__ import annotations

import json
import os
import tempfile
import unittest
from collections.abc import Callable
from dataclasses import replace
from pathlib import Path
from typing import cast
from unittest import mock

from subjects import HERE, HarnessError, Revision, load_subject, reader, subject_ids

import first_answer
import trial
from answer import (
    Category, Context, Evidence, Judgement, Key, Reply, Site, Target, Usage, Verdict, category, decode_evidence, decode_key, judge, position,
)
from decoding import ContractError

FIXTURE = HERE.parents[1] / "fixtures/prepared-checkout/main"
CALLERS = "callers/src/main/kotlin/fixture/preparedcheckout/callers/"
TARGET = Target("Ledger", "fixture.preparedcheckout.ledger.Ledger", "ledger/src/main/kotlin/fixture/preparedcheckout/ledger/Ledger.kt", 3)
KEPT = Site(CALLERS + "Kept.kt", 5, 25, Category.USE)
REMOVED = Site(CALLERS + "Removed.kt", 5, 28, Category.USE)
ADDED = Site(CALLERS + "Added.kt", 5, 26, Category.USE)
IMPORTS = {Site(CALLERS + name, 3, 40, Category.IMPORT) for name in ("Kept.kt", "Removed.kt")}
MAIN = Key("main", KEPT, frozenset({KEPT, REMOVED, *IMPORTS}))
# The same number of rows as MAIN, so a comparison of counts would accept one for the other.
MOVED = Key("moved", KEPT, frozenset({KEPT, ADDED, *IMPORTS}))
Document = dict[str, object]


def recorded(name: str) -> Evidence:
    return decode_evidence((HERE / "controls" / f"{name}.json").read_text(), name)


def judged(evidence: Evidence, key: Key = MAIN, others: tuple[Key, ...] = (), root: str = "/workspace") -> Judgement:
    return judge(evidence, TARGET, root, key, others, reader(FIXTURE))


def changed(reply: Reply, change: Callable[[Document], None]) -> Reply:
    body = cast(Document, json.loads(reply.stdout))
    change(body)
    return replace(reply, stdout=json.dumps(body))


def child(value: Document, *path: str) -> Document:
    for name in path:
        value = cast(Document, value[name])
    return value


def change_pages(evidence: Evidence, change: Callable[[Document], None]) -> Evidence:
    return replace(evidence, pages=tuple(changed(page, change) for page in evidence.pages))


class AnswerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.evidence = recorded("ledger-main")

    def rejects(self, verdict: Verdict, evidence: Evidence, key: Key = MAIN, others: tuple[Key, ...] = (), root: str = "/workspace") -> Judgement:
        result = judged(evidence, key, others, root)
        self.assertIs(verdict, result.verdict, result.detail)
        return result

    def test_the_real_paged_answer_matches_the_rows_that_were_read_in_the_source(self) -> None:
        self.assertEqual(2, len(self.evidence.pages))
        result = judged(self.evidence, MAIN, (MOVED,))
        self.assertIs(Verdict.MATCHED, result.verdict, result.detail)
        self.assertEqual(tuple(sorted(MAIN.sites)), result.sites)

    def test_a_refused_partial_answer_is_partial(self) -> None:
        self.assertEqual(10, recorded("ledger-partial").uses.exit)
        self.rejects(Verdict.PARTIAL, recorded("ledger-partial"))

    def test_an_accepted_partial_answer_is_partial_even_with_every_row(self) -> None:
        def partial(body: Document) -> None:
            child(body, "completeness").update(state="PARTIAL", omissions=1, gaps=["OMISSIONS"])
        self.rejects(Verdict.PARTIAL, replace(self.evidence, uses=changed(self.evidence.uses, partial)))

    def test_one_omission_on_a_page_is_partial(self) -> None:
        def omission(body: Document) -> None:
            child(body, "document", "original_evidence_summary")["omission_count"] = 1
        self.rejects(Verdict.PARTIAL, change_pages(self.evidence, omission))

    def test_another_exit_code_is_a_rejection(self) -> None:
        self.rejects(Verdict.REJECTED, replace(self.evidence, uses=replace(self.evidence.uses, exit=2)))
        expired = replace(self.evidence, pages=(self.evidence.pages[0], Reply(2, "{}")))
        self.rejects(Verdict.REJECTED, expired)

    def test_the_first_page_alone_is_truncated_although_kast_calls_it_complete_and_exhaustive(self) -> None:
        first = self.evidence.pages[0]
        document = child(cast(Document, json.loads(first.stdout)), "document")
        self.assertEqual(("COMPLETE", True), (document["status"], child(document, "coverage")["exhaustive"]))
        self.rejects(Verdict.TRUNCATED, replace(self.evidence, pages=(first,)))

    def test_no_page_a_missing_page_and_a_repeated_page_are_truncated(self) -> None:
        first, last = self.evidence.pages
        for pages in ((), (last,), (first, first, last)):
            self.rejects(Verdict.TRUNCATED, replace(self.evidence, pages=pages))

    def test_a_page_without_its_window_is_truncated_when_the_query_has_more_rows(self) -> None:
        def no_window(body: Document) -> None:
            document = child(body, "document")
            del document["row_window"], document["next_cursor"]
        self.rejects(Verdict.TRUNCATED, replace(self.evidence, pages=(changed(self.evidence.pages[0], no_window),)))

    def test_a_last_page_without_space_for_all_evidence_needs_a_page_with_the_rest(self) -> None:
        pages = [json.loads(page.stdout) for page in self.evidence.pages]
        total = child(pages[0], "document", "evidence_window")["total"]
        self.assertIsInstance(total, int)
        for page in pages:
            child(page, "document")["evidence_window"] = {"type": "MORE", "start": 0, "end": 1, "total": total}
        rest = json.loads(json.dumps(pages[-1]))
        body = child(rest, "document")
        rows = child(body, "row_window")["total"]
        body |= {
            "items": [], "row_window": {"type": "FINAL", "start": rows, "end": rows, "total": rows},
            "evidence_window": {"type": "FINAL", "start": 1, "end": total, "total": total},
        }
        cut = tuple(Reply(0, json.dumps(page)) for page in pages)
        self.assertEqual(("--cursor", str(rows), "--evidence-cursor", "1"), (trial.next_page(cut) or ())[2:])
        self.rejects(Verdict.TRUNCATED, replace(self.evidence, pages=cut))
        whole = (*cut, Reply(0, json.dumps(rest)))
        self.assertIsNone(trial.next_page(whole))
        self.assertIs(Verdict.MATCHED, judged(replace(self.evidence, pages=whole)).verdict)
        body["deferred_evidence"] = [{}]
        self.rejects(Verdict.TRUNCATED, replace(self.evidence, pages=(*cut, Reply(0, json.dumps(rest)))))

    def test_a_uses_reply_that_loses_a_row_but_keeps_its_total_is_truncated(self) -> None:
        def lose(body: Document) -> None:
            cast(list[object], body["uses"]).pop()
        self.rejects(Verdict.TRUNCATED, replace(self.evidence, uses=changed(self.evidence.uses, lose)))

    def test_a_filtered_search_and_another_target_have_the_wrong_scope(self) -> None:
        def narrow(body: Document) -> None:
            for value in cast(list[Document], child(body, "document")["relation_observations"]):
                child(value, "effective_domain")["directory"] = {"path": "ledger", "containment": "DESCENDANTS"}
        self.rejects(Verdict.WRONG_SCOPE, change_pages(self.evidence, narrow))
        other = replace(TARGET, qualified_identity="other.Ledger")
        self.assertIs(Verdict.WRONG_SCOPE, judge(self.evidence, other, "/workspace", MAIN, (), reader(FIXTURE)).verdict)

    def test_an_answer_that_names_no_scope_has_the_wrong_scope(self) -> None:
        def silent(body: Document) -> None:
            child(body, "document")["relation_observations"] = []
        self.rejects(Verdict.WRONG_SCOPE, change_pages(self.evidence, silent))

    def test_the_answer_of_a_sibling_checkout_has_the_wrong_root(self) -> None:
        self.rejects(Verdict.WRONG_ROOT, self.evidence, root="/workspace/sibling")

    def test_a_new_epoch_between_pages_or_changed_sources_moved_during_the_read(self) -> None:
        def later(body: Document) -> None:
            child(body, "document", "live")["epoch"] = 2
        first, last = self.evidence.pages
        self.rejects(Verdict.MOVED_DURING_READ, replace(self.evidence, pages=(first, changed(last, later))))
        self.rejects(Verdict.MOVED_DURING_READ, replace(self.evidence, sources_after="sha256:other"))

    def test_the_answer_of_the_earlier_revision_is_stale_although_the_count_is_equal(self) -> None:
        self.assertEqual(len(MAIN.sites), len(MOVED.sites))
        self.rejects(Verdict.STALE, self.evidence, MOVED, (MAIN,))
        self.rejects(Verdict.MISMATCH, self.evidence, MOVED)

    def test_a_consistent_answer_without_the_known_use_fails(self) -> None:
        """Both questions lose the row and correct their totals, so only the reviewed use shows the loss."""
        gone = REMOVED

        def drop_use(body: Document) -> None:
            body["uses"] = [row for row in cast(list[Document], body["uses"]) if row["file"] != gone.file]
            child(body, "completeness")["total"] = 3

        def drop_row(body: Document) -> None:
            document = child(body, "document")
            document["items"] = [row for row in cast(list[Document], document["items"])
                                 if (child(row, "occurrence", "occurrence")["file"], child(row, "occurrence")["context"]) != (gone.file, "TYPE")]
            rows = len(cast(list[object], document["items"]))
            window = child(document, "row_window")
            window["start"] = 0 if window["start"] == 0 else 3 - rows
            window["end"], window["total"] = window["start"] + rows, 3
        lost = replace(change_pages(self.evidence, drop_row), uses=changed(self.evidence.uses, drop_use))
        self.rejects(Verdict.KNOWN_USE_MISSING, lost, replace(MAIN, known_use=gone))
        result = self.rejects(Verdict.MISMATCH, lost)
        self.assertEqual((f"absent: {' '.join(map(str, gone.encode()))}",), result.detail)

    def test_an_extra_row_is_a_mismatch(self) -> None:
        result = self.rejects(Verdict.MISMATCH, self.evidence, Key("main", KEPT, MAIN.sites - {REMOVED}))
        self.assertEqual((f"extra: {' '.join(map(str, REMOVED.encode()))}",), result.detail)

    def test_two_questions_that_disagree_are_a_mismatch(self) -> None:
        def move(body: Document) -> None:
            cast(list[Document], body["uses"])[0]["line"] = 1
        self.rejects(Verdict.MISMATCH, replace(self.evidence, uses=changed(self.evidence.uses, move)))

    def test_a_known_gap_may_be_absent_or_present_but_no_other_row_may(self) -> None:
        gap = replace(ADDED, category=Category.LINK)
        self.assertIs(Verdict.MATCHED, judged(self.evidence, replace(MAIN, sites=MAIN.sites | {gap}, known_gaps=frozenset({gap}))).verdict)
        self.assertIs(Verdict.MATCHED, judged(self.evidence, replace(MAIN, known_gaps=frozenset({REMOVED}))).verdict)
        self.rejects(Verdict.MISMATCH, self.evidence, replace(MAIN, sites=MAIN.sites | {gap}))

    def test_an_unknown_shape_is_unreadable_and_not_a_pass(self) -> None:
        def unknown(body: Document) -> None:
            cast(list[Document], body["uses"])[0]["context"] = "NEW_CONTEXT"
        self.rejects(Verdict.UNREADABLE, replace(self.evidence, uses=changed(self.evidence.uses, unknown)))
        self.rejects(Verdict.UNREADABLE, replace(self.evidence, uses=Reply(0, "not json")))


class RowTest(unittest.TestCase):
    def test_a_position_counts_utf16_units_from_one(self) -> None:
        source = "a\n\U0001f600 Ledger\n"
        self.assertEqual((2, 4), position(source, 5, "source"))
        with self.assertRaises(ContractError):
            position(source, 99, "source")

    def test_a_documentation_link_is_not_a_use_although_its_context_is_code(self) -> None:
        self.assertIs(Category.LINK, category(Context.CODE, Usage.DOCUMENTATION))
        self.assertIs(Category.USE, category(Context.COMPANION, Usage.MENTION))
        self.assertIs(Category.IMPORT, category(Context.ALIASED_IMPORT, Usage.MENTION))


class KeyTest(unittest.TestCase):
    def test_each_kept_key_has_a_known_use_outside_the_target_file_and_the_edit_changes_the_rows(self) -> None:
        for identity in subject_ids():
            subject = load_subject(identity)
            base, edit = subject.key(Revision.BASE), subject.key(Revision.EDIT)
            for revision, key in ((Revision.BASE, base), (Revision.EDIT, edit)):
                self.assertEqual(subject.known_use[revision], key.known_use)
                self.assertNotEqual(subject.target.file, key.known_use.file)
            self.assertNotIn(edit.known_use, base.sites)
            self.assertNotIn(base.known_use, edit.sites)

    def test_a_key_with_repeated_rows_or_without_its_known_use_is_refused(self) -> None:
        body: Document = {"kind": "kast.first-answer.key.v1", "revision": "base", "origin": {}, "knownUse": KEPT.encode(), "knownGaps": [], "sites": [KEPT.encode()] * 2}
        with self.assertRaises(ContractError):
            decode_key(json.dumps(body), "key")
        with self.assertRaises(ContractError):
            decode_key(json.dumps({**body, "sites": [REMOVED.encode()]}), "key")


class HostLogTest(unittest.TestCase):
    def test_the_stages_of_a_host_log_keep_their_start_and_time(self) -> None:
        log = "\n".join([
            "2026-12-31 14:40:03,000 [ 1] INFO - AppStarter - IDE STARTED",
            "2026-12-31 14:40:07,500 [ 2] INFO - task - Gradle (x): Execution RESOLVE_PROJECT:0 is started",
            "  taskId = RESOLVE_PROJECT:0",
            "2026-12-31 14:41:06,500 [ 3] INFO - task - Gradle (x): Execution RESOLVE_PROJECT:0 is finished",
            "2026-12-31 14:41:14,000 [ 4] INFO - Scanner - Scanning completed for [x]. Number of scanned files: 9; number of files for indexing: 7",
            "2026-12-31 14:41:36,000 [ 5] INFO - Indexer - Finished for x. Unindexed files update took 21600ms; general responsiveness: ok",
            "2026-12-31 14:41:36,100 [ 6] INFO - Indexer - Finished for x. Unindexed files update took 1ms; general responsiveness: ok",
        ])
        spans, queued = trial.host_spans(log)
        self.assertEqual((trial.Span("gradle-import", 4500, 59000), trial.Span("indexing", 71400, 21600)), spans)
        self.assertEqual(7, queued)

    def test_the_records_of_a_host_come_from_the_container_of_its_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as scratch, mock.patch.dict(os.environ, {"HOME": scratch}):
            store = Path(scratch) / ".local/share/kast-workspaces/containers"
            for name in ("one", "two"):
                (store / name / "state/log").mkdir(parents=True)
                # The fields of a container that Kast 0.0.6470 made.
                (store / name / "container.json").write_text(json.dumps({"id": name, "workspace": f"/work/{name}", "schemaVersion": 2}))
            (store / "two/state/workspace-seed.json").write_text('{"type": "SNAPSHOT_SEEDED"}')
            self.assertEqual(store / "two/state/log", trial.host_logs(Path("/work/two")))
            self.assertIsNone(trial.host_logs(Path("/work/three")))
            self.assertEqual({"receipt": "ABSENT", "workspaceSeed": {"type": "SNAPSHOT_SEEDED"}}, trial.baseline(Path("/work/two")))


class ReportTest(unittest.TestCase):
    def setUp(self) -> None:
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)

    def trial(self, block: int, seconds: int, outcome: Document | None = None, image: str = "1") -> first_answer.Trial:
        directory = self.root / f"{block}-{seconds}-{image}"
        directory.mkdir()
        end = seconds * 10**9
        manifest: Document = {
            "kind": trial.MANIFEST_KIND, "designDigest": "sha256:d", "arm": "cold", "block": block, "requestedBuild": "b",
            "subject": {"id": "kast", "revision": "base"}, "machine": {"processor": "P"}, "toolchain": {"environment": {"ImageVersion": image}},
            "clock": {"startNs": 0, "stopNs": end}, "commands": [{"name": "answer", "start_ns": 0, "end_ns": end}],
            "resources": {"type": "NOT_MEASURED", "platform": "Darwin"}, "host": {"type": "NO_HOST_LOG"},
            "outcome": outcome or {"type": "JUDGED", "verdict": "MATCHED", "detail": []},
        }
        (directory / "manifest.json").write_text(json.dumps(manifest))
        return first_answer.read_trial(directory)

    def test_a_full_report_has_the_median_the_range_and_each_time(self) -> None:
        body, full = first_answer.report([self.trial(1, 100), self.trial(2, 300), self.trial(3, 110)], 3)
        self.assertTrue(full)
        self.assertIn("| 3 of 3 | 110 (100 to 300) | 100, 300, 110 |", body)

    def test_a_wrong_answer_has_no_time_and_the_report_is_not_full(self) -> None:
        stale: Document = {"type": "JUDGED", "verdict": "STALE", "detail": ["old rows"]}
        body, full = first_answer.report([self.trial(1, 100), self.trial(2, 5, stale)], 1)
        self.assertFalse(full)
        self.assertIn("| 1 of 2 | 100 (100 to 100) | 100 |", body)
        self.assertIn("block 2: `STALE`", body)

    def test_too_few_trials_are_not_a_full_result(self) -> None:
        self.assertFalse(first_answer.report([self.trial(1, 100)], 6)[1])

    def test_trials_of_two_runner_images_are_refused(self) -> None:
        with self.assertRaisesRegex(HarnessError, "MIXED_CONDITIONS"):
            first_answer.report([self.trial(1, 100), self.trial(2, 100, image="2")], 2)


if __name__ == "__main__":
    unittest.main()
