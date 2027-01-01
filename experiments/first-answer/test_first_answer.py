"""Prove that only the correct, complete answer of the right revision passes, and that a report never hides a bad trial.

`controls/` holds real replies of Kast 0.0.6470 for the two files of fixtures/prepared-checkout/main that use `Ledger`.
Each negative case changes one fact of the real answer, or of the question. The expected rows were read in the source.
"""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import tempfile
import unittest
from collections.abc import Callable, Sequence
from contextlib import AbstractContextManager
from dataclasses import replace
from pathlib import Path
from typing import cast
from unittest import mock

from subjects import add_policy, HERE, HarnessError, Revision, Subject, load_subject, reader, source_digest, subject_ids

import first_answer
import oracle
import trial
import without_index
from answer import (
    KEY_KIND, Category, Context, Evidence, Judgement, Key, LibraryCalls, LibraryFunction, NoLibraryCalls, Reply, Site, Target, Usage, Verdict, category, decode_evidence, decode_key, encode_evidence, encode_key, judge, position,
)
from decoding import ContractError, as_list, as_object

REPOSITORY_ROOT = HERE.parents[1]
FIXTURE = REPOSITORY_ROOT / "fixtures/prepared-checkout/main"
CALLERS = "callers/src/main/kotlin/fixture/preparedcheckout/callers/"
TARGET = Target("Ledger", "fixture.preparedcheckout.ledger.Ledger", "ledger/src/main/kotlin/fixture/preparedcheckout/ledger/Ledger.kt", 3)
KEPT = Site(CALLERS + "Kept.kt", 5, 25, Category.USE)
REMOVED = Site(CALLERS + "Removed.kt", 5, 28, Category.USE)
ADDED = Site(CALLERS + "Added.kt", 5, 26, Category.USE)
IMPORTS = {Site(CALLERS + name, 3, 40, Category.IMPORT) for name in ("Kept.kt", "Removed.kt")}
MAIN = Key("main", KEPT, frozenset({KEPT, REMOVED, *IMPORTS}), NoLibraryCalls())
# The same number of rows as MAIN, so a comparison of counts would accept one for the other.
MOVED = Key("moved", KEPT, frozenset({KEPT, ADDED, *IMPORTS}), NoLibraryCalls())
Document = dict[str, object]


def only_these_settings(**values: str) -> AbstractContextManager[object]:
    """The caller can have settings that a trial refuses, as the build of this repository has on a runner."""
    return mock.patch.dict(os.environ, {"PATH": os.environ["PATH"], **values}, clear=True)


MACHINE: Document = {"system": "Linux", "architecture": "x86_64", "processor": "P", "cores": 4, "ramBytes": 16_760_320_000, "release": "K"}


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

    def test_a_page_that_names_a_loss_is_partial_although_its_summary_counts_none(self) -> None:
        def omission(body: Document) -> None:
            child(body, "document")["omissions"] = [{}]

        def excluded(body: Document) -> None:
            for value in cast(list[Document], child(body, "document")["relation_observations"]):
                value["scope_exclusions"] = [{}]

        def resumable(body: Document) -> None:
            for value in cast(list[Document], child(body, "document")["relation_observations"]):
                value["coverage"] = {"type": "RESUMABLE", "limitations": ["RESULT_LIMIT_REACHED"]}

        for change in (omission, excluded, resumable):
            with self.subTest(change.__name__):
                self.rejects(Verdict.PARTIAL, change_pages(self.evidence, change))

    def test_a_reply_that_a_signal_ended_can_be_judged_again(self) -> None:
        evidence = replace(self.evidence, uses=Reply(-9, ""))
        self.assertEqual(evidence, decode_evidence(encode_evidence(evidence), "evidence"))
        self.rejects(Verdict.REJECTED, evidence)

    def test_an_extra_row_is_a_mismatch(self) -> None:
        result = self.rejects(Verdict.MISMATCH, self.evidence, replace(MAIN, sites=MAIN.sites - {REMOVED}))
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


FUNCTION = LibraryFunction("kotlin.collections", "joinToString")


class LibraryTest(unittest.TestCase):
    """The recorded pages also serve as the answer about a library function: only the identity and the file of the target differ."""

    def setUp(self) -> None:
        evidence = recorded("ledger-main")

        def owned_by_library(body: Document) -> None:
            for index, row in enumerate(cast(list[Document], child(body, "document")["items"])):
                target = child(row, "occurrence", "target")
                # Each imported form of the library has its own file.
                target["qualified_identity"], target["file"] = "kotlin.collections.joinToString", f"jar:///stdlib-{index}.klib!/x.knm"
        self.evidence = replace(evidence, library=change_pages(evidence, owned_by_library).pages)
        self.key = replace(MAIN, library=LibraryCalls(FUNCTION, MAIN.sites))

    def test_the_rows_of_every_form_of_the_library_together_match(self) -> None:
        result = judged(self.evidence, self.key)
        self.assertIs(Verdict.MATCHED, result.verdict, result.detail)
        self.assertEqual(self.evidence, decode_evidence(encode_evidence(self.evidence), "evidence"))

    def test_a_complete_answer_about_the_target_fails_when_a_call_of_the_library_is_absent(self) -> None:
        lost = Site("common/Util.kt", 304, 60, Category.USE)
        result = judged(self.evidence, replace(self.key, library=LibraryCalls(FUNCTION, MAIN.sites | {lost})))
        self.assertIs(Verdict.MISMATCH, result.verdict)
        self.assertEqual(("kotlin.collections.joinToString: absent: common/Util.kt 304 60 USE",), result.detail)

    def test_a_library_question_without_an_answer_or_for_another_place_fails(self) -> None:
        def elsewhere(body: Document) -> None:
            child(body, "document", "live")["root"] = "/workspace/sibling"
        first = self.evidence.library[0]
        cases = (
            (Verdict.TRUNCATED, ()), (Verdict.TRUNCATED, (first,)), (Verdict.PARTIAL, (Reply(10, "{}"),)), (Verdict.UNREADABLE, (Reply(0, "{}"),)),
            (Verdict.WRONG_SCOPE, self.evidence.pages), (Verdict.WRONG_ROOT, tuple(changed(page, elsewhere) for page in self.evidence.library)),
        )
        for verdict, library in cases:
            with self.subTest(verdict.name):
                result = judged(replace(self.evidence, library=library), self.key)
                self.assertIs(verdict, result.verdict, result.detail)
                self.assertTrue(all(row.startswith("kotlin.collections.joinToString: ") for row in result.detail))

    def test_the_line_of_a_call_comes_from_the_line_table_of_its_method(self) -> None:
        listing = "\n".join([
            'Compiled from "Util.kt"', "public final class UtilKt {", "  static java.lang.String one(java.util.List);", "    Code:",
            "       5: invokestatic  #9   // Method kotlin/collections/CollectionsKt.joinToString$default:(Ljava/lang/Iterable;)Ljava/lang/String;",
            "      12: invokestatic  #9   // Method kotlin/collections/CollectionsKt.joinToString:(Ljava/lang/Iterable;)Ljava/lang/String;",
            "      15: invokestatic  #8   // Method kotlin/sequences/SequencesKt.joinToString:(Lkotlin/sequences/Sequence;)Ljava/lang/String;",
            "    LineNumberTable:", "      line 304: 0", "      line 306: 12", "", "  static int two();", "    Code:", "       0: iconst_0",
            "    LineNumberTable:", "      line 1: 0", "}",
        ])
        self.assertEqual({("Util.kt", 304): 1, ("Util.kt", 306): 1}, dict(oracle.bytecode_calls(listing, FUNCTION)))

    def test_the_keys_of_the_multiplatform_subject_have_calls_from_common_code(self) -> None:
        for revision in Revision:
            library = load_subject("kotlinpoet").key(revision).library
            assert isinstance(library, LibraryCalls)
            self.assertEqual(load_subject("kotlinpoet").library, library.function)
            self.assertTrue(any("/commonMain/" in site.file for site in library.sites))
            self.assertTrue(any("/jvmMain/" in site.file for site in library.sites))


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

    def test_a_key_has_the_same_text_after_it_is_read_and_written_again(self) -> None:
        for subject in map(load_subject, subject_ids()):
            for revision in Revision:
                text = subject.key_path(revision).read_text()
                with self.subTest(f"{subject.id} {revision}"):
                    self.assertEqual(text, encode_key(subject.key(revision), json.loads(text)["origin"]))

    def test_each_form_of_a_key_has_its_written_shape(self) -> None:
        start = (
            '{\n  "kind": "kast.first-answer.key.v2",\n  "revision": "r",\n  "origin": {"compiler": 1, "text": 2, "reviewed": 3},\n'
            '  "knownUse": ["A.kt", 1, 2, "USE"],\n  "knownGaps": [],\n  "sites": [\n    ["A.kt", 1, 2, "USE"]\n  ],\n'
        )
        site = Site("A.kt", 1, 2, Category.USE)
        key = Key("r", site, frozenset({site}), NoLibraryCalls())
        self.assertEqual(start + '  "libraryCalls": {"type": "NONE"}\n}\n', encode_key(key, {"compiler": 1, "text": 2, "reviewed": 3}))
        calls = replace(key, library=LibraryCalls(LibraryFunction("p", "f"), frozenset({site})))
        self.assertEqual(
            start + '  "libraryCalls": {\n    "type": "CALLS",\n    "package": "p",\n    "name": "f",\n    "sites": [\n      ["A.kt", 1, 2, "USE"]\n    ]\n  }\n}\n',
            encode_key(calls, {"compiler": 1, "text": 2, "reviewed": 3}),
        )

    def test_a_key_with_an_unknown_form_of_library_calls_is_refused(self) -> None:
        body = load_subject("kast").key_path(Revision.BASE).read_text()
        cases = {
            '{"type": "OTHER"}': "'OTHER' is not NONE or CALLS", '{"type": "NONE", "name": "f"}': "unknown \\['name'\\]",
            '{"type": "CALLS", "package": "p", "name": "f", "sites": []}': "one or more rows",
        }
        for wrong, reason in cases.items():
            with self.subTest(wrong), self.assertRaisesRegex(ContractError, reason):
                decode_key(body.replace('{"type": "NONE"}', wrong), "key")

    def test_a_key_with_repeated_rows_or_without_its_known_use_is_refused(self) -> None:
        body: Document = {"kind": KEY_KIND, "revision": "base", "origin": {"compiler": 1, "text": 0, "reviewed": 0}, "knownUse": KEPT.encode(), "knownGaps": [], "sites": [KEPT.encode()] * 2, "libraryCalls": {"type": "NONE"}}
        with self.assertRaisesRegex(ContractError, "sorted and different"):
            decode_key(json.dumps(body), "key")
        with self.assertRaisesRegex(ContractError, "the known use"):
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
        with tempfile.TemporaryDirectory() as scratch, only_these_settings(HOME=scratch):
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

    def directory(self, block: int = 1, seconds: int = 100, revision: str = "base", subject: str = "kast", change: Document | None = None, platform: str = "linux-x64") -> Path:
        directory = self.root / f"{platform}-{subject}-{revision}-{block}-{len(list(self.root.iterdir()))}"
        directory.mkdir()
        end = seconds * 10**9
        manifest: Document = {
            "kind": trial.MANIFEST_KIND, "harness": {"commit": "h", "changed": False}, "designDigest": trial.load_design().digest,
            "platform": platform, "arm": "cold", "block": block, "requestedBuild": "b", "kast": {"commit": "b", "runtimeSha256": "r", "command": {"path": "p", "sha256": "k"}},
            "subject": {"id": subject, "revision": revision, "commit": "c", "tree": "t", "keySha256": "k"},
            "machine": MACHINE,
            "toolchain": {"environment": {"ImageVersion": "1"}},
            "clock": {"startNs": 0, "stopNs": end}, "commands": [{"name": "answer", "start_ns": 0, "end_ns": end}],
            "resources": {"type": "NOT_MEASURED", "platform": "Darwin"}, "host": {"type": "NO_HOST_LOG"}, "rateLimited": False,
            "baseline": {"receipt": "ABSENT", "workspaceSeed": {"schemaVersion": 1, "result": {"type": "NO_ELIGIBLE_DONOR"}}},
            "outcome": {"type": "JUDGED", "verdict": "MATCHED", "detail": []},
        }
        (directory / "manifest.json").write_text(json.dumps({**manifest, **(change or {})}))
        if block == 1:
            for check in first_answer.CHECKS:
                self.check(directory, check, True)
        return directory

    @staticmethod
    def check(directory: Path, name: str, passed: bool) -> None:
        (directory / f"{name}.json").write_text(json.dumps({"kind": trial.CHECK_KIND, "passed": passed}))

    def full(self, blocks: int = 1) -> list[Path]:
        """Each trial of the design, for the first `blocks` blocks."""
        return [
            self.directory(block, 100 * block, cell.revision, cell.subject, platform=cell.platform)
            for block in range(1, blocks + 1) for cell in first_answer.planned_cells(trial.load_design(), "b")
        ]

    def report(
        self, directories: list[Path], wanted: int = 1, keys: str = "success", platforms: Sequence[str] = (), subjects: Sequence[str] = ()
    ) -> tuple[str, bool]:
        chosen = first_answer.selected(trial.load_design(), platforms, subjects)
        return first_answer.report([first_answer.read_trial(path) for path in directories], [], keys, wanted, chosen)

    def not_full(self, expected: str, directories: list[Path], wanted: int = 1, keys: str = "success") -> str:
        body, full = self.report(directories, wanted, keys)
        self.assertFalse(full)
        self.assertIn(expected, body)
        self.assertIn("not a full result", body)
        return body

    def test_a_full_report_has_the_median_the_range_and_each_time(self) -> None:
        body, full = self.report(self.full(3), 3)
        self.assertTrue(full, body)
        self.assertIn("| linux-x64 | kast | base | cold | 3 of 3 | 200 (100 to 300) | 100, 200, 300 |", body)
        self.assertIn("3 of the 8 trials of each row", body)

    def test_a_wrong_answer_has_no_time_and_the_report_is_not_full(self) -> None:
        stale: Document = {"type": "JUDGED", "verdict": "STALE", "detail": ["old rows"]}
        body = self.not_full("kast base cold, block 2: `STALE`", [*self.full(), self.directory(2, 5, change={"outcome": stale})])
        self.assertIn("| linux-x64 | kast | base | cold | 1 of 2 | 100 (100 to 100) | 100 |", body)

    def test_an_absent_row_and_an_absent_block_are_problems(self) -> None:
        body = self.not_full("- macos-arm64 kotlinpoet edit cold, block 1: no trial", self.full()[:-1])
        self.assertIn("| macos-arm64 | kotlinpoet | edit | cold | 0 of 0 | none | none |", body)
        self.not_full("- linux-x64 kast base cold, block 2: no trial", self.full(), 2)

    def test_a_failed_or_absent_check_is_a_problem_although_every_answer_is_right(self) -> None:
        directories = self.full()
        self.check(directories[0], "builds", False)
        self.not_full("the check `builds` failed", directories)
        (directories[0] / "builds.json").unlink()
        self.not_full("the check `builds` has no result", directories)
        self.not_full("answer keys: `failure`", self.full(), keys="failure")

    def test_an_unfinished_trial_and_a_directory_without_a_manifest_are_problems(self) -> None:
        unfinished: Document = {"outcome": {"type": "UNFINISHED"}, "commands": [], "clock": {"startNs": 0, "stopNs": 0}, "baseline": {}}
        directories = [*self.full()[1:], self.directory(change=unfinished)]
        self.not_full("kast base cold, block 1: `UNFINISHED`", directories)
        body, full = first_answer.report([first_answer.read_trial(path) for path in self.full()], ["lost"], "success", 1, first_answer.selected(trial.load_design(), [], []))
        self.assertFalse(full)
        self.assertIn("No manifest: `lost`", body)

    def test_an_answer_of_another_build_is_not_valid(self) -> None:
        other = self.directory(change={"kast": {"commit": "x", "runtimeSha256": "r", "command": {"path": "p", "sha256": "k"}}})
        self.not_full("kast base cold, block 1: `WRONG_BUILD`", [*self.full()[1:], other])

    def test_trials_under_different_conditions_are_not_combined_and_keep_their_times(self) -> None:
        subject: Document = {"id": "kast", "revision": "base", "commit": "c", "tree": "t", "keySha256": "other"}
        cases: dict[str, Document] = {
            "runner image": {"toolchain": {"environment": {"ImageVersion": "2"}}},
            "harness": {"harness": {"commit": "h", "changed": True}},
            "machine": {"machine": {**MACHINE, "cores": 16}},
            "memory": {"machine": {**MACHINE, "ramBytes": 33_520_640_000}},
            "Kast build": {"requestedBuild": "x", "kast": {"commit": "x", "runtimeSha256": "r", "command": {"path": "p", "sha256": "k"}}},
            "Kast command": {"kast": {"commit": "b", "runtimeSha256": "r", "command": {"path": "p", "sha256": "x"}}},
            "Kast runtime": {"kast": {"commit": "b", "runtimeSha256": "x", "command": {"path": "p", "sha256": "k"}}},
            "key": {"subject": subject},
        }
        for name, change in cases.items():
            with self.subTest(name):
                body = self.not_full(f"the trials differ in the {name}", [*self.full(), self.directory(2, 77, change=change)])
                self.assertIn("| linux-x64 | kast | base | cold | 2 of 2 | not combined | 100, 77 |", body)

    def test_runners_of_two_clouds_with_nearly_equal_memory_are_combined(self) -> None:
        # The two sizes come from run 52993417768, where one label gave a runner of Azure and one of AWS.
        other: Document = {"machine": {**MACHINE, "ramBytes": 16_464_277_504, "release": "7.0.0-1018-aws"}}
        body, full = self.report([*self.full()[1:], self.directory(change=other)])
        self.assertTrue(full, body)
        self.assertIn("| P | 7.0.0-1018-aws | 15.3 |", body)

    def test_a_trial_that_started_from_another_index_than_its_arm_is_not_valid(self) -> None:
        receipt: Document = {"rejected": [{"component": "WORKSPACE_INDEX", "reason": "MACHINE_DIFFERENT"}]}
        seeded: Document = {"receipt": receipt, "workspaceSeed": {"result": {"type": "SNAPSHOT_SEEDED"}}}
        body = self.not_full("kast base cold, block 1: `WRONG_START`", [*self.full()[1:], self.directory(change={"baseline": seeded})])
        self.assertIn("| WRONG_START | SNAPSHOT_SEEDED |", body)
        self.assertIn("MACHINE_DIFFERENT", body)

    def test_a_trial_of_a_later_attempt_is_a_problem_and_a_rate_limit_stays_visible(self) -> None:
        again: Document = {"toolchain": {"environment": {"ImageVersion": "1", "GITHUB_RUN_ATTEMPT": "2"}}}
        self.not_full("from attempt 2 of the run", [*self.full()[1:], self.directory(change=again)])
        body, _ = self.report([*self.full()[1:], self.directory(change={"rateLimited": True})])
        self.assertIn("| linux-x64 kast base cold 1 | 100 | MATCHED | NO_ELIGIBLE_DONOR | NO_HOST_LOG | ABSENT | yes | P | K | 15.6 |", body)

    def test_two_platforms_have_their_own_machine_and_their_own_times(self) -> None:
        mac: Document = {"toolchain": {"environment": {"ImageVersion": "20"}}, "machine": {**MACHINE, "system": "Darwin", "cores": 3, "ramBytes": 7 << 30}, "kast": {"commit": "b", "runtimeSha256": "mac", "command": {"path": "p", "sha256": "k"}}}
        directories = self.full()
        for path in directories:
            if path.name.startswith("macos"):
                (path / "manifest.json").write_text(json.dumps({**json.loads((path / "manifest.json").read_text()), **mac}))
        body, full = self.report(directories)
        self.assertTrue(full, body)
        self.assertIn("- linux-x64: Linux x86_64, 4 cores, image `1`", body)
        self.assertIn("- macos-arm64: Darwin x86_64, 3 cores, image `20`", body)
        self.assertIn("| macos-arm64 | kast | base | cold | 1 of 1 | 100 (100 to 100) | 100 |", body)

    def test_a_run_without_a_platform_says_so(self) -> None:
        directories = [path for path in self.full() if path.name.startswith("linux")]
        body, full = self.report(directories, platforms=["linux-x64"])
        self.assertTrue(full, body)
        self.assertIn("This run did not include macos-arm64.", body)
        self.assertNotIn("| macos-arm64 |", body)
        self.not_full("- macos-arm64 kast base cold, block 1: no trial", directories)
        with self.assertRaisesRegex(HarnessError, "UNKNOWN_PLATFORM"):
            first_answer.selected(trial.load_design(), ["windows"], [])

    def test_the_candidate_is_faster_only_when_chance_does_not_explain_it_and_both_medians_are_lower(self) -> None:
        design = trial.load_design()
        cold = design.arms["cold"]
        design = replace(design, trials=4, arms={"cold": cold, "warm": trial.Arm({"linux-x64": ()}, {}, cold.starts_from)}, comparison=trial.Comparison("cold", "warm", 40))
        times = {"cold": (100, 90, 95, 98), "warm": (80, 70, 75, 78)}
        blocks = range(1, design.trials + 1)

        def verdict(change: Callable[[Path], None] = lambda _: None, against: str = "kotlinpoet on linux-x64, `warm` against `cold`:") -> str:
            directories = [
                self.directory(block, times[cell.arm][block - 1], cell.revision, cell.subject, {"arm": cell.arm}, cell.platform)
                for block in blocks for cell in first_answer.planned_cells(design, "b") if cell.platform == "linux-x64"
            ] + [
                self.directory(block, 100, cell.revision, cell.subject, platform=cell.platform)
                for block in blocks for cell in first_answer.planned_cells(design, "b") if cell.platform != "linux-x64"
            ]
            change(next(path for path in reversed(directories) if path.name.startswith("linux-x64")))
            return next(row for row in self.report(directories, 4)[0].splitlines() if against in row)

        def slow(directory: Path) -> None:
            manifest = json.loads((directory / "manifest.json").read_text())
            manifest["clock"]["stopNs"] = 97 * 10**9
            (directory / "manifest.json").write_text(json.dumps(manifest))

        def limited(directory: Path) -> None:
            manifest = json.loads((directory / "manifest.json").read_text())
            (directory / "manifest.json").write_text(json.dumps({**manifest, "rateLimited": True}))

        def long_installation(directory: Path) -> None:
            for path in directory.parent.glob("linux-x64-*"):
                manifest = json.loads((path / "manifest.json").read_text())
                if manifest["arm"] == "cold":
                    end = manifest["clock"]["stopNs"]
                    phases = [{"name": "install", "start_ns": 0, "end_ns": 25 * 10**9}, {"name": "answer", "start_ns": 25 * 10**9, "end_ns": end}]
                    (path / "manifest.json").write_text(json.dumps({**manifest, "commands": phases}))

        def another_key(directory: Path) -> None:
            for path in directory.parent.glob("linux-x64-kotlinpoet-edit-*"):
                manifest = json.loads((path / "manifest.json").read_text())
                if manifest["arm"] == "warm":
                    (path / "manifest.json").write_text(json.dumps({**manifest, "subject": {**manifest["subject"], "keySha256": "other"}}))

        def stale(directory: Path) -> None:
            manifest = directory / "manifest.json"
            manifest.write_text(manifest.read_text().replace("MATCHED", "STALE"))

        def one_on_another_cloud(directory: Path) -> None:
            manifest = json.loads((directory / "manifest.json").read_text())
            (directory / "manifest.json").write_text(json.dumps({**manifest, "machine": {**MACHINE, "release": "7.0.0-1018-aws"}}))

        def all_on_another_cloud(directory: Path) -> None:
            for path in directory.parent.glob("linux-x64-kotlinpoet-edit-*"):
                if json.loads((path / "manifest.json").read_text())["arm"] == "warm":
                    one_on_another_cloud(path)

        def one_slow_row(directory: Path) -> None:
            for path in directory.parent.glob("linux-x64-kotlinpoet-edit-*"):
                if json.loads((path / "manifest.json").read_text())["arm"] == "warm":
                    slow(path)

        with mock.patch.object(trial, "load_design", return_value=design):
            # Each time is lower: 1 of 70 orders in each of two rows.
            self.assertIn("**FASTER**. Medians: base 76 s against 96 s, edit 76 s against 96 s. p = 0.0002, limit 0.0063.", verdict())
            tools = "kotlinpoet on linux-x64, `warm` against `cold` with the tools installed:"
            self.assertIn("**FASTER**", verdict(against=tools))
            self.assertIn("**FASTER**", verdict(long_installation))
            self.assertIn("**NOT_SHOWN**: the median of base is not lower;", verdict(long_installation, tools))
            self.assertIn("**FASTER**", verdict(slow), "one overlap is not enough to hide the difference")
            self.assertIn("**FASTER**", verdict(one_slow_row, "kast on linux-x64, `warm` against `cold`:"), "each subject has its own result")
            self.assertIn("**NOT_SHOWN**: the median of edit is not lower", verdict(one_slow_row))
            self.assertIn("HTTP 429", verdict(limited))
            for change in (stale, another_key):
                self.assertIn("**NOT_SHOWN**: the result is not full", verdict(change))
            self.assertIn("**FASTER**", verdict(one_on_another_cloud))
            self.assertIn("**NOT_SHOWN**: edit is not lower in most pairs on machines of one kind; chance alone", verdict(all_on_another_cloud))
            with mock.patch.object(trial, "load_design", return_value=replace(design, trials=3)):
                self.assertIn("**NOT_SHOWN**: base does not have 3 valid trials", verdict(), "more trials than the design are refused")
            both = replace(design, arms={"cold": cold, "warm": replace(cold, phases=dict.fromkeys(cold.phases, ()))})
            directories = [
                self.directory(block, times[cell.arm][block - 1], cell.revision, cell.subject, {"arm": cell.arm}, cell.platform)
                for block in blocks for cell in first_answer.planned_cells(both, "b") if cell.platform == "linux-x64"
            ]
            with mock.patch.object(trial, "load_design", return_value=both):
                body, full = self.report(directories, 4, platforms=["linux-x64"])
            self.assertTrue(full, body)
            self.assertIn("- kast on linux-x64, `warm` against `cold`: **FASTER**", body)
            self.assertNotIn("on macos-arm64", body)

    def test_an_arm_that_restores_a_baseline_has_rows_only_for_the_build_that_made_it(self) -> None:
        design = trial.load_design()
        cold = design.arms["cold"]
        for build, runs in (("b", True), ("another", False)):
            warm = trial.Arm({"linux-x64": ()}, {"linux-x64": trial.Baselines(build, {"kast": trial.Baseline("k@sha256:1", Path("k.json")), "kotlinpoet": trial.Baseline("p@sha256:2", Path("p.json"))})}, cold.starts_from)
            with self.subTest(build), mock.patch.object(trial, "load_design", return_value=replace(design, arms={"cold": cold, "warm": warm})):
                rows = json.loads(first_answer.matrix(1, first_answer.selected(design, ["linux-x64"], []), "b"))
                self.assertEqual({"cold", "warm"} if runs else {"cold"}, {row["arm"] for row in rows})
                body, full = self.report([self.directory(1, 100, row["revision"], row["subject"], {"arm": row["arm"]}, row["platform"]) for row in rows], platforms=["linux-x64"])
                self.assertTrue(full, body)
                self.assertIn(
                    "`warm` on linux-x64 restores baselines that Kast build `b` made: kast `k@sha256:1` with the policy `k`, kotlinpoet `p@sha256:2` with the policy `p`." if runs
                    else "This run did not include `warm` on linux-x64, because Kast build `another` made its baselines.", body,
                )

    def test_a_run_of_one_subject_is_full_although_the_other_has_no_baseline(self) -> None:
        design = trial.load_design()
        cold = design.arms["cold"]
        warm = trial.Arm({"linux-x64": ()}, {"linux-x64": trial.Baselines("b", {"kotlinpoet": trial.Baseline("p@sha256:2", Path("p.json"))})}, cold.starts_from)
        with mock.patch.object(trial, "load_design", return_value=replace(design, arms={"cold": cold, "warm": warm})):
            every = {(row["subject"], row["arm"]) for row in json.loads(first_answer.matrix(1, first_answer.selected(design, ["linux-x64"], []), "b"))}
            self.assertEqual({("kast", "cold"), ("kotlinpoet", "cold"), ("kotlinpoet", "warm")}, every)
            rows = json.loads(first_answer.matrix(1, first_answer.selected(design, ["linux-x64"], ["kotlinpoet"]), "b"))
            self.assertEqual({("kotlinpoet", "cold"), ("kotlinpoet", "warm")}, {(row["subject"], row["arm"]) for row in rows})
            directories = [self.directory(1, 100, row["revision"], row["subject"], {"arm": row["arm"]}, row["platform"]) for row in rows]
            body, full = self.report(directories, platforms=["linux-x64"], subjects=["kotlinpoet"])
            self.assertTrue(full, body)
            self.assertIn("This run did not include macos-arm64, kast.", body)

    def test_the_same_trial_twice_is_refused(self) -> None:
        with self.assertRaisesRegex(HarnessError, "DUPLICATE_TRIAL"):
            self.report([self.directory(), self.directory()])


class DesignTest(unittest.TestCase):
    def test_a_design_that_cannot_give_a_comparison_is_refused(self) -> None:
        phases = [{"name": "install", "subjects": ["kast"], "command": ["true"]}]
        cold = {"purpose": "p", "startsFrom": "s", "baselines": {}, "phases": {"linux-x64": phases}}
        restore = [{"name": "prepare", "subjects": ["kast"], "command": ["kast", "workspace", "prepare", "--from", "{baseline}"]}]
        baselines = {"kastBuild": "a" * 40, "subjects": {"kast": {"reference": "registry/name@sha256:" + "b" * 64, "policy": "kast-model"}}}
        cases: dict[str, tuple[Document, str]] = {
            "'other' is not a platform": ({"cold": {**cold, "phases": {"other": phases}}}, "cold"),
            "\\['warm'\\] is not in the arms": ({"cold": cold}, "warm"),
            "'cold' is not faster than itself": ({"cold": cold}, "cold"),
            "have no trials of the control arm": ({"cold": cold, "warm": {**cold, "phases": {"macos-arm64": phases}}}, "cold"),
            "name a baseline, and `baselines` has \\[\\]": ({"cold": {**cold, "phases": {"linux-x64": restore}}}, "cold"),
            "phases of \\[\\] name a baseline": ({"cold": {**cold, "baselines": {"linux-x64": baselines}}}, "cold"),
            "a reference with a sha256 digest": (
                {"cold": {**cold, "phases": {"linux-x64": restore}, "baselines": {"linux-x64": {**baselines, "subjects": {"kast": {"reference": "registry/name:tag", "policy": "kast-model"}}}}}}, "cold",
            ),
            "subjects: \\['other'\\] must name one or more": (
                {"cold": {**cold, "phases": {"linux-x64": restore}, "baselines": {"linux-x64": {**baselines, "subjects": {"other": {}}}}}}, "cold",
            ),
            "no-such.json is not in policies/": (
                {"cold": {**cold, "phases": {"linux-x64": restore}, "baselines": {"linux-x64": {**baselines, "subjects": {"kast": {"reference": "registry/name@sha256:" + "b" * 64, "policy": "no-such"}}}}}}, "cold",
            ),
            "subjects \\['other'\\] must name one or more": ({"cold": {**cold, "phases": {"linux-x64": [{**phases[0], "subjects": ["other"]}]}}}, "cold"),
            "each names a file": ({"cold": {**cold, "phases": {"linux-x64": [*phases, *phases]}}}, "cold"),
        }
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "design.json"
            for expected, (arms, control) in cases.items():
                path.write_text(json.dumps({**json.loads(trial.DESIGN.read_text()), "arms": arms, "comparison": {"control": control, "candidate": "cold", "oneFalseClaimIn": 40}}))
                with self.subTest(expected), mock.patch.object(trial, "DESIGN", path), self.assertRaisesRegex(ContractError, expected):
                    trial.load_design()

    def test_a_machine_that_no_platform_names_is_refused(self) -> None:
        with self.assertRaisesRegex(HarnessError, "UNKNOWN_PLATFORM: Linux aarch64"):
            trial.find_platform(trial.load_design(), "Linux", "aarch64")


class ClockTest(unittest.TestCase):
    """Runs a whole trial with a program in place of Kast. It proves what the clock holds, and no answer."""

    def setUp(self) -> None:
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        (self.root / "home").mkdir()
        (self.root / "checkout").mkdir()

    def run_trial(self, install: str, limit: int = 60) -> Document:
        phases = (trial.Phase("install", ("sh", "-c", install), frozenset(subject_ids())), trial.Phase("of-another-subject", ("false",), frozenset({"kast"})))
        design = trial.load_design()
        design = replace(design, arms={"cold": trial.Arm({item.name: phases for item in design.platforms}, {}, "ABSENT")}, phase_limit_seconds=limit)
        product: Document = {"commit": "0" * 40, "runtimeSha256": "r"}
        with (
            only_these_settings(HOME=str(self.root / "home")), mock.patch.object(trial, "load_design", return_value=design),
            mock.patch.object(trial, "check_out"), mock.patch.object(trial, "toolchain", return_value={"environment": {}}),
            mock.patch.object(trial, "run", return_value="tree"), mock.patch.object(trial, "source_digest", return_value="sha256:s"),
            mock.patch.object(trial, "installed", return_value=product),
        ):
            return trial.run_trial(load_subject("kotlinpoet"), Revision.BASE, "cold", 1, "0" * 40, self.root / "checkout", self.root / "out")

    def test_the_clock_holds_the_installation_and_the_first_answer_and_no_more(self) -> None:
        kast = "mkdir -p $HOME/.local/bin; printf '#!/bin/sh\\necho asked >> $HOME/log\\nsleep 0.2\\nexit 4\\n' > $HOME/.local/bin/kast; chmod +x $HOME/.local/bin/kast"
        record = self.run_trial(f"{kast}; echo 'kast: INSTALL_SOURCE_UNAVAILABLE: HTTP status 429' >&2; sleep 0.2")
        commands = cast(list[Document], record["commands"])
        self.assertEqual(["install", "answer"], [item["name"] for item in commands])
        self.assertEqual({"startNs": commands[0]["start_ns"], "stopNs": commands[1]["end_ns"]}, record["clock"])
        self.assertGreaterEqual(cast(int, commands[1]["end_ns"]) - cast(int, commands[0]["start_ns"]), 400_000_000)
        self.assertEqual("REJECTED", child(record, "outcome")["verdict"])
        self.assertIs(True, record["rateLimited"])
        self.assertEqual("asked\n", (self.root / "home/log").read_text(), "a wrong answer must not be asked again")

    def test_the_installation_is_found_when_its_programs_are_not_on_path(self) -> None:
        delivered = self.root / "home/.local/share/kast/installation/share/kast"
        delivered.mkdir(parents=True)
        (self.root / "home/.local/share/kast-workspaces/runtimes/r").mkdir(parents=True)
        build: Document = {"version": "1", "sourceRevision": "c", "targets": [{"runtime": {"sha256": "r"}}]}
        (delivered / "build-record.json").write_text(json.dumps(build))
        (delivered / "ide-host.json").write_text(json.dumps({"requiredHostedContract": {}}))
        program = self.root / "cellar/1.0/kast"
        program.parent.mkdir(parents=True)
        program.write_text("k")
        program.chmod(0o755)
        (self.root / "home/.local/bin").mkdir(parents=True)
        (self.root / "home/.local/bin/kast").symlink_to(program)
        with only_these_settings(HOME=str(self.root / "home"), PATH="/usr/bin:/bin"):
            found = trial.installed()
        self.assertEqual({"path": str(program.resolve()), "sha256": trial.file_digest(program)}, found.pop("command"))
        self.assertEqual({"version": "1", "commit": "c", "runtimeSha256": "r", "ideBuild": "ABSENT"}, found)

    def test_a_network_card_that_has_two_interfaces_is_counted_once(self) -> None:
        (self.root / "net/eth0").mkdir(parents=True)
        (self.root / "net/enP1s1").mkdir()
        (self.root / "net/enP1s1/master").symlink_to(self.root / "net/eth0")
        self.assertEqual(100, trial.received_bytes({"lo": 7, "eth0": 100, "enP1s1": 100}, self.root / "net"))

    def test_a_phase_that_exceeds_its_limit_fails_the_trial(self) -> None:
        record = self.run_trial("sleep 5", limit=1)
        self.assertEqual({"type": "PHASE_FAILED", "phase": "install", "exit": 124}, record["outcome"])

    def test_the_policy_of_a_baseline_is_a_committed_file_with_the_same_bytes(self) -> None:
        checkout = self.root / "checkout"
        subprocess.run(["git", "init", "--quiet"], cwd=checkout, check=True)
        (checkout / ".gitignore").write_text("*.json\n")
        for name, arm in trial.load_design().arms.items():
            for subject, baseline in (item for found in arm.baselines.values() for item in found.subjects.items()):
                with self.subTest(arm=name, subject=subject):
                    add_policy(baseline.policy, checkout)
                    committed = subprocess.run(["git", "show", "HEAD:kast-baseline.json"], cwd=checkout, check=True, capture_output=True).stdout
                    self.assertEqual(baseline.policy.read_bytes(), committed)
                    self.assertEqual(name == "restored", json.loads(committed)["gradleModel"])

    def test_a_store_that_exists_stops_the_trial_before_the_clock(self) -> None:
        (self.root / "home/.gradle").mkdir()
        with self.assertRaisesRegex(HarnessError, "STORE_NOT_EMPTY.*gradle"):
            self.run_trial("true")
        self.assertFalse((self.root / "out").exists())


class NeutralTest(unittest.TestCase):
    def test_a_setting_that_moves_a_store_stops_a_trial_before_the_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as scratch:
            for name in ("GRADLE_USER_HOME", "KAST_INSTALL_ROOT"):
                with only_these_settings(HOME=scratch, **{name: "/warm"}), self.assertRaisesRegex(HarnessError, f"SETTINGS_NOT_NEUTRAL.*{name}"):
                    trial.run_trial(load_subject("kotlinpoet"), Revision.BASE, "cold", 1, "0" * 40, Path(scratch) / "checkout", Path(scratch) / "out")

    def test_a_trial_that_stops_during_a_phase_leaves_a_manifest(self) -> None:
        def stopped(*_: object) -> None:
            raise KeyboardInterrupt

        def no_checkout(_subject: Subject, _revision: Revision, _destination: Path) -> None:
            """The repository of the test already is a checkout."""

        with tempfile.TemporaryDirectory() as scratch, only_these_settings(HOME=scratch):
            out, checkout = Path(scratch) / "out", REPOSITORY_ROOT
            with (
                mock.patch.object(trial, "check_out", no_checkout), mock.patch.object(trial, "timed", stopped),
                self.assertRaises(KeyboardInterrupt),
            ):
                trial.run_trial(load_subject("kotlinpoet"), Revision.BASE, "cold", 1, "0" * 40, checkout, out)
            self.assertEqual("UNFINISHED", first_answer.read_trial(out).outcome)

    def test_a_question_outside_the_clock_waits_for_the_indexing_and_for_nothing_else(self) -> None:
        # The refusal that Kast 0.0.6474 gave after a build had written new files.
        busy = json.dumps({"type": "REJECTED_DOCUMENT", "document": {
            "failure": "FRESHNESS_REJECTED", "detail": "DUMB_MODE", "stage": "CONTENT_REVALIDATION",
            "recovery": {"kind": "AFTER_INDEXING", "check": "IDE_STATUS", "required": "SMART_MODE", "remediation": "WAIT_FOR_IDE_INDEXING"},
        }})
        other = json.dumps({"type": "REJECTED_DOCUMENT", "document": {"failure": {"type": "WORKSPACE"}, "recovery": "Fix the build"}})
        with tempfile.TemporaryDirectory() as scratch, mock.patch.object(trial, "INDEXING_PAUSE_SECONDS", 0):
            program = Path(scratch) / "kast"
            program.write_text(f"#!/bin/sh\nif [ -e ready ]; then echo '{other}'; exit 4; fi\ntouch ready\necho '{busy}'\nexit 6\n")
            program.chmod(0o755)
            asked = trial.ask([str(program)], Path(scratch))
        self.assertEqual((4, 1), (asked.reply.exit, asked.indexing))

    def test_the_content_of_an_untracked_file_changes_the_digest_of_the_sources(self) -> None:
        with tempfile.TemporaryDirectory() as scratch:
            checkout = Path(scratch)
            git = ["git", "-C", scratch, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"]
            for command in (["init", "--quiet"], ["commit", "--quiet", "--allow-empty", "--no-verify", "--message", "x"]):
                subprocess.run([*git, *command], check=True)
            (checkout / "A.kt").write_text("one")
            before = source_digest(checkout)
            (checkout / "A.kt").write_text("two")
            self.assertNotEqual(before, source_digest(checkout))



class WithoutIndexTest(unittest.TestCase):
    def test_only_the_index_leaves_the_baseline_and_only_the_platform_stays(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            full, new = Path(directory) / "full", Path(directory) / "new"
            (full / "blobs/sha256").mkdir(parents=True)
            (full / "oci-layout").write_text("{}")

            def store(body: bytes) -> dict[str, object]:
                digest = hashlib.sha256(body).hexdigest()
                (full / "blobs/sha256" / digest).write_bytes(body)
                return {"digest": f"sha256:{digest}", "size": len(body)}

            def platform(name: str) -> dict[str, object]:
                kinds = {"GRADLE_MODULES": store(b"modules"), "WORKSPACE_INDEX": store(b"index of " + name.encode())}
                config = store(json.dumps({"kind": "K", "blobs": [{"kind": kind, "digest": item["digest"]} for kind, item in kinds.items()]}).encode())
                return {**store(json.dumps({"config": config, "layers": list(kinds.values())}).encode()), "annotations": {without_index.PLATFORM: name}}

            (full / "index.json").write_text(json.dumps({"manifests": [platform("linux-x86_64"), platform("macos-aarch64")]}))
            with mock.patch("sys.argv", ["without_index.py", "--platform", "linux-x86_64", str(full), str(new)]), mock.patch("sys.stdout"):
                self.assertEqual(0, without_index.main())
            [only] = json.loads((new / "index.json").read_text())["manifests"]
            manifest = without_index.read(new, only)
            baseline = without_index.read(new, as_object(manifest["config"], "config"))
            self.assertEqual("K", baseline["kind"])
            self.assertEqual(["GRADLE_MODULES"], [as_object(item, "blobs")["kind"] for item in as_list(baseline["blobs"], "blobs")])
            self.assertEqual([store(b"modules")], manifest["layers"])
            self.assertEqual(3, len(list((new / "blobs/sha256").iterdir())))


if __name__ == "__main__":
    unittest.main()
