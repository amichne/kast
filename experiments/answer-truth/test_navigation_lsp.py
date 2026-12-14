"""The language-server arm: protocol client, reference filtering and its provenance contract."""

import io
import json
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

import navigation as nav
import navigation_contract as contract
import navigation_lsp as lsp
import navigation_report as report
from test_navigation import smoke_results

# A scripted stdio server. It answers initialize, asks one configuration request, reports one progress span,
# then answers references with the locations in its first argument, or with an error when that argument is `error`.
SERVER = textwrap.dedent(
    """
    import json, sys
    def read():
        length = None
        while True:
            line = sys.stdin.buffer.readline()
            if not line:
                return None
            if line in (b"\\r\\n", b"\\n"):
                break
            key, _, value = line.decode().partition(":")
            if key.lower() == "content-length":
                length = int(value)
        return json.loads(sys.stdin.buffer.read(length))
    def send(message):
        body = json.dumps({"jsonrpc": "2.0", **message}).encode()
        sys.stdout.buffer.write(b"Content-Length: %d\\r\\n\\r\\n" % len(body) + body)
        sys.stdout.buffer.flush()
    reply = sys.argv[1]
    log = open(sys.argv[2], "a")
    while (message := read()) is not None:
        log.write(json.dumps(message) + "\\n"); log.flush()
        method = message.get("method")
        if method == "initialize":
            info = {} if reply == "anonymous" else {"serverInfo": {"name": "scripted", "version": "1.2"}}
            send({"id": message["id"], "result": {"capabilities": {"referencesProvider": True}, **info}})
        elif method == "initialized":
            send({"id": "cfg", "method": "workspace/configuration", "params": {"items": [{}, {}]}})
            send({"method": "$/progress", "params": {"token": "import", "value": {"kind": "begin"}}})
            send({"method": "$/progress", "params": {"token": "import", "value": {"kind": "end"}}})
        elif method == "textDocument/references":
            if reply == "error":
                send({"id": message["id"], "error": {"code": -32603, "message": "not indexed"}})
            elif reply == "crash":
                sys.exit(3)
            else:
                send({"id": message["id"], "result": json.loads(reply)})
        elif method == "shutdown":
            send({"id": message["id"], "result": None})
        elif method == "exit":
            break
    """
)


class Workspace:
    def __init__(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name).resolve()
        self.server = self.root / "server.py"
        self.server.write_text(SERVER)
        self.log = self.root / "messages.jsonl"
        source = self.root / "core/core/src/main/kotlin/demo/Store.kt"
        source.parent.mkdir(parents=True)
        source.write_text("package demo\nfun save(x: Int) = x\n")
        self.file = source.relative_to(self.root).as_posix()

    def start(self, reply: object) -> lsp.Session:
        text = reply if isinstance(reply, str) else json.dumps(reply)
        session = lsp.Session(self.root, [sys.executable, "-I", str(self.server), text, str(self.log)])
        session.start(settle_s=0.05, timeout_s=30, fallback_version=None)
        return session

    def messages(self) -> list[dict]:
        return [json.loads(line) for line in self.log.read_text().splitlines()]

    def location(self, path: str, line: int, character: int) -> dict:
        position = {"line": line - 1, "character": character}
        return {"uri": (self.root / path).as_uri(), "range": {"start": position, "end": position}}


class SessionTest(unittest.TestCase):
    def setUp(self) -> None:
        self.workspace = Workspace()
        self.addCleanup(self.workspace.temp.cleanup)

    def test_references_map_to_checkout_paths_and_ask_from_the_declared_name(self):
        other = "core/core/src/test/kotlin/demo/StoreTest.kt"
        session = self.workspace.start(
            [
                self.workspace.location(other, 4, 8),
                {"uri": "jar:file:///lib.jar!/A.class", "range": {"start": {"line": 0, "character": 0}}},
            ]
        )
        self.addCleanup(session.close)
        self.assertEqual(session.version, "scripted 1.2")
        found = session.references(self.workspace.file, 2, 4)
        self.assertEqual(found, [lsp.Reference(other, 4, 8), lsp.Reference("jar:file:///lib.jar!/A.class", 1, 0)])
        sent = {m.get("method"): m for m in self.workspace.messages() if "method" in m}
        self.assertEqual(sent["textDocument/didOpen"]["params"]["textDocument"]["languageId"], "kotlin")
        request = sent["textDocument/references"]["params"]
        self.assertEqual(request["position"], {"line": 1, "character": 4})
        self.assertEqual(request["context"], {"includeDeclaration": False})
        answers = [m for m in self.workspace.messages() if m.get("id") == "cfg"]
        self.assertEqual(answers, [{"jsonrpc": "2.0", "id": "cfg", "result": [None, None]}])

    def test_a_server_error_or_stop_is_never_an_empty_list(self):
        for reply in ("error", "crash"):
            with self.subTest(reply=reply):
                session = self.workspace.start(reply)
                self.addCleanup(session.close)
                with self.assertRaises(lsp.LspError):
                    session.references(self.workspace.file, 2, 4)

    def test_a_server_without_a_version_needs_one_from_the_runner(self):
        session = lsp.Session(
            self.workspace.root,
            [sys.executable, "-I", str(self.workspace.server), "anonymous", str(self.workspace.log)],
        )
        self.addCleanup(session.close)
        with self.assertRaisesRegex(lsp.LspError, "KAST_NAV_LSP_VERSION"):
            session.start(settle_s=0.05, timeout_s=30, fallback_version=None)

    def test_startup_waits_until_open_progress_ends(self):
        session = lsp.Session(
            self.workspace.root, [sys.executable, "-I", str(self.workspace.server), "[]", str(self.workspace.log)]
        )
        self.addCleanup(session.close)
        session.connection.notifications.put(
            {"method": "$/progress", "params": {"token": "index", "value": {"kind": "begin"}}}
        )
        with self.assertRaisesRegex(lsp.LspError, "still busy"):
            session.settle(quiet_s=0.05, timeout_s=0.5)


class FramingTest(unittest.TestCase):
    def test_a_frame_without_length_is_an_error_and_a_short_body_ends_the_stream(self):
        with self.assertRaises(lsp.LspError):
            lsp.read_message(io.BytesIO(b"Content-Type: x\r\n\r\n{}"))
        self.assertIsNone(lsp.read_message(io.BytesIO(b"Content-Length: 10\r\n\r\n{}")))
        self.assertEqual(lsp.read_message(io.BytesIO(b"Content-Length: 2\r\n\r\n{}")), {})


class FilterTest(unittest.TestCase):
    def test_the_column_is_the_declared_name_in_utf16_units(self):
        self.assertEqual(lsp.declaration_column("fun save(x: Int) = x", "save"), 4)
        self.assertEqual(lsp.declaration_column("fun <T> Store<T>.`save`(x: T) = x", "save"), 18)
        self.assertEqual(lsp.declaration_column('val s = "\U0001f600"; fun save() = 1', "save"), 18)
        with self.assertRaises(ValueError):
            lsp.declaration_column("val save = 1", "save")

    def test_excluded_reference_kinds_are_removed_and_calls_stay(self):
        cases = {
            ("import demo.save", 12): False,
            ("    // save(1)", 7): False,
            (" * [save] keeps it", 4): False,
            ("val f = ::save", 10): False,
            ("val f = Store::`save`", 16): False,
            ("run(1) // then save", 15): False,
            ("store.save(1)", 6): True,
            ("save { 1 } // save", 0): True,
        }
        for (text, column), expected in cases.items():
            with self.subTest(text=text):
                self.assertIs(lsp.is_call_reference(text, column, "save"), expected)

    def test_sites_are_distinct_lines_inside_the_scope(self):
        lines = {("a.kt", 1): "save(1); save(2)", ("a.kt", 2): "import x.save", ("b.kt", 1): "save(3)"}
        references = [
            lsp.Reference("a.kt", 1, 0),
            lsp.Reference("a.kt", 1, 9),
            lsp.Reference("a.kt", 2, 9),
            lsp.Reference("b.kt", 1, 0),
        ]
        found = lsp.call_sites(references, "save", lambda f, n: lines[f, n], lambda site: site.startswith("a.kt"))
        self.assertEqual(found, {"a.kt:1"})


class ContractTest(unittest.TestCase):
    def retrieval(self, **changes: object) -> contract.Retrieval:
        fields: dict = {
            "arm": contract.Arm.LSP,
            "run": "eval-1",
            "revision": "r",
            "scope": "s",
            "catalog": "c",
            "evidence": contract.Evidence.LSP,
            "retrieval_ms": 3.0,
            "kast_version": None,
            "lsp_version": "scripted 1.2",
        }
        return contract.Retrieval(**(fields | changes))

    def test_lsp_provenance_round_trips_with_its_exact_fields(self):
        meta = contract.RetrievalMeta(retrieval=self.retrieval())
        encoded = meta.encode()
        self.assertEqual(
            encoded,
            {
                "arm": "lsp",
                "run": "eval-1",
                "revision": "r",
                "scope": "s",
                "catalog": "c",
                "evidence": "lsp",
                "retrieval_ms": 3.0,
                "lsp_version": "scripted 1.2",
                "mode": "retrieval",
            },
        )
        self.assertEqual(contract.decode_metadata(encoded), meta)

    def test_lsp_evidence_and_version_belong_only_to_the_lsp_arm(self):
        invalid = [
            {"lsp_version": None},
            {"lsp_version": ""},
            {"evidence": contract.Evidence.COMPILER},
            {"evidence": contract.Evidence.SOURCE},
            {"kast_version": "0.1"},
            {"arm": contract.Arm.SOURCE, "evidence": contract.Evidence.SOURCE},
            {"arm": contract.Arm.KAST, "evidence": contract.Evidence.LSP, "kast_version": "0.1", "lsp_version": None},
        ]
        for changes in invalid:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.retrieval(**changes)
        self.assertFalse(contract.Evidence.LSP.fallback)

    def test_an_lsp_list_is_not_a_decision_input(self):
        usage = contract.Usage(
            model="m",
            effort="low",
            cli="c",
            decision_ms=1.0,
            commands=1,
            input_tokens=1,
            cached_input_tokens=0,
            output_tokens=1,
        )
        with self.assertRaises(ValueError):
            contract.DecisionMeta(retrieval=self.retrieval(), evidence_run="e", input_sha256="h", usage=usage)


def with_lsp_arm(exact_cases: int) -> dict:
    """The smoke matrix with a language-server arm that is exact on its first `exact_cases` cases, empty after."""
    document = smoke_results()
    results = document["results"]["results"]
    added, passes = [], 0
    for index, source in enumerate(r for r in results if r["provider"]["label"] == "source"):
        case = nav.target(source["testCase"])
        sites = case["sites"] if index < exact_cases else []
        exact = sites == case["sites"]
        passes += exact
        meta = contract.RetrievalMeta(
            retrieval=contract.Retrieval(
                arm=contract.Arm.LSP,
                run="trial",
                revision=nav.REVISION,
                scope=nav.SCOPE,
                catalog=nav.DIGEST,
                evidence=contract.Evidence.LSP,
                retrieval_ms=7,
                kast_version=None,
                lsp_version="scripted 1.2",
            )
        ).encode()
        added.append(
            source
            | {
                "provider": {"label": "lsp"},
                "response": {"metadata": meta, "cached": False, "output": {"sites": sites}},
                "success": exact,
                "gradingResult": {"pass": exact},
                "namedScores": {"exactSet": int(exact)},
            }
        )
    results.extend(added)
    stats = document["results"]["stats"]
    stats.update(successes=stats["successes"] + passes, failures=stats["failures"] + len(added) - passes)
    return document


class ReportTest(unittest.TestCase):
    def test_a_third_arm_is_compared_with_kast_on_the_same_cases(self):
        summary = report.summarize(report.read_pairs(with_lsp_arm(2), "smoke", lambda *_: ""))
        compared = summary["lsp"]
        self.assertEqual(compared["lsp_version"], "scripted 1.2")
        self.assertEqual(4, summary["pairs"])
        exact = compared["both"] + compared["lsp_only"]
        self.assertEqual(exact, compared["stats"]["exact"])
        self.assertEqual(0, compared["lsp_only"])
        self.assertEqual(4, compared["both"] + compared["kast_only"])
        self.assertEqual(7, compared["stats"]["retrieval_ms"]["max"])

    def test_a_missing_or_mixed_lsp_row_rejects_the_export(self):
        document = with_lsp_arm(2)
        document["results"]["results"].pop()
        with self.assertRaisesRegex(ValueError, "Incomplete pairs|totals"):
            report.read_pairs(document, "smoke", lambda *_: "")
        document = with_lsp_arm(2)
        document["results"]["results"][-1]["response"]["metadata"]["lsp_version"] = "other 9"
        with self.assertRaisesRegex(ValueError, "Mixed language-server"):
            report.read_pairs(document, "smoke", lambda *_: "")


if __name__ == "__main__":
    unittest.main()
