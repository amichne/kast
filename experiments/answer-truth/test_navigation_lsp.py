"""The language-server arm: protocol client, reference filtering and its provenance contract."""

import io
import json
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path
from unittest import mock

import navigation as nav
import navigation_contract as contract
import navigation_lsp as lsp
import navigation_lsp_protocol as rpc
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
            info = {"serverInfo": {"name": "scripted", "version": "1.2"}}
            if reply == "anonymous":
                info = {}
            elif reply == "unversioned":
                info = {"serverInfo": {"name": "scripted"}}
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
            elif reply == "silent":
                pass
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
        found = session.references(self.workspace.file, 2, 4, 30)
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
                    session.references(self.workspace.file, 2, 4, 30)

    def test_a_request_without_a_reply_is_cancelled_and_the_server_keeps_running(self):
        session = self.workspace.start("silent")
        self.addCleanup(session.close)
        with self.assertRaisesRegex(lsp.NoReply, "No reply to textDocument/references"):
            session.references(self.workspace.file, 2, 4, 0.3)
        self.assertFalse(session.connection.closed)
        session.connection.request("shutdown", None, timeout=30)
        (request,) = [m for m in self.workspace.messages() if m.get("method") == "textDocument/references"]
        cancels = [m for m in self.workspace.messages() if m.get("method") == "$/cancelRequest"]
        self.assertEqual([c["params"] for c in cancels], [{"id": request["id"]}])

    def test_a_failed_start_stops_the_server(self):
        started: list[lsp.Session] = []

        class Recorded(lsp.Session):
            def __init__(self, *args: object) -> None:
                super().__init__(*args)
                started.append(self)

        command = f"{sys.executable} -I {self.workspace.server} anonymous {self.workspace.log}"
        with (
            mock.patch.object(lsp, "Session", Recorded),
            mock.patch.dict("os.environ", {"KAST_NAV_LSP_COMMAND": command, "KAST_NAV_LSP_SETTLE_S": "0.05"}),
            self.assertRaisesRegex(lsp.LspError, "KAST_NAV_LSP_VERSION"),
        ):
            lsp.session(self.workspace.root)
        self.assertIsNotNone(started[0].process.wait(timeout=10))

    def test_a_server_without_a_version_needs_one_from_the_runner(self):
        session = lsp.Session(
            self.workspace.root,
            [sys.executable, "-I", str(self.workspace.server), "anonymous", str(self.workspace.log)],
        )
        self.addCleanup(session.close)
        with self.assertRaisesRegex(lsp.LspError, "KAST_NAV_LSP_VERSION"):
            session.start(settle_s=0.05, timeout_s=30, fallback_version=None)

    def test_a_server_name_without_a_version_takes_the_runner_version(self):
        command = [sys.executable, "-I", str(self.workspace.server), "unversioned", str(self.workspace.log)]
        session = lsp.Session(self.workspace.root, command)
        self.addCleanup(session.close)
        session.start(settle_s=0.05, timeout_s=30, fallback_version="scripted 1.3")
        self.assertEqual(session.version, "scripted 1.3")
        bare = lsp.Session(self.workspace.root, command)
        self.addCleanup(bare.close)
        with self.assertRaisesRegex(lsp.LspError, "KAST_NAV_LSP_VERSION"):
            bare.start(settle_s=0.05, timeout_s=30, fallback_version=None)

    def test_startup_waits_until_open_progress_ends(self):
        session = lsp.Session(
            self.workspace.root, [sys.executable, "-I", str(self.workspace.server), "[]", str(self.workspace.log)]
        )
        self.addCleanup(session.close)
        session.connection.notifications.put(
            rpc.ServerNotification(method="$/progress", params={"token": "index", "value": {"kind": "begin"}})
        )
        with self.assertRaisesRegex(lsp.LspError, "still busy"):
            session.settle(quiet_s=0.05, timeout_s=0.5)


class FramingTest(unittest.TestCase):
    def test_a_frame_without_length_is_an_error_and_a_short_body_ends_the_stream(self):
        with self.assertRaises(lsp.LspError):
            lsp.read_message(io.BytesIO(b"Content-Type: x\r\n\r\n{}"))
        self.assertIsNone(lsp.read_message(io.BytesIO(b"Content-Length: 10\r\n\r\n{}")))
        self.assertEqual(lsp.read_message(io.BytesIO(b"Content-Length: 2\r\n\r\n{}")), {})


class ProtocolTest(unittest.TestCase):
    def test_each_sent_message_has_its_fixed_shape(self):
        root = "file:///w"
        expected = {
            rpc.Request(
                id=1, method="initialize", params=rpc.InitializeParams(process_id=7, root_uri=root, folder_name="w")
            ): {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "processId": 7,
                    "rootUri": root,
                    "workspaceFolders": [{"uri": root, "name": "w"}],
                    "capabilities": {
                        "window": {"workDoneProgress": True},
                        "workspace": {"configuration": True, "workspaceFolders": True},
                        "textDocument": {"references": {}, "synchronization": {}},
                    },
                },
            },
            rpc.Notification(method="initialized", params=rpc.EmptyParams()): {
                "jsonrpc": "2.0",
                "method": "initialized",
                "params": {},
            },
            rpc.Notification(
                method="textDocument/didOpen",
                params=rpc.DidOpenParams(uri=root + "/a.kt", language_id="kotlin", version=1, text="x"),
            ): {
                "jsonrpc": "2.0",
                "method": "textDocument/didOpen",
                "params": {"textDocument": {"uri": root + "/a.kt", "languageId": "kotlin", "version": 1, "text": "x"}},
            },
            rpc.Request(
                id=2,
                method="textDocument/references",
                params=rpc.ReferenceParams(uri=root + "/a.kt", line=0, character=4, include_declaration=False),
            ): {
                "jsonrpc": "2.0",
                "id": 2,
                "method": "textDocument/references",
                "params": {
                    "textDocument": {"uri": root + "/a.kt"},
                    "position": {"line": 0, "character": 4},
                    "context": {"includeDeclaration": False},
                },
            },
            rpc.Notification(method="$/cancelRequest", params=rpc.CancelParams(2)): {
                "jsonrpc": "2.0",
                "method": "$/cancelRequest",
                "params": {"id": 2},
            },
            rpc.Request(id=3, method="shutdown", params=None): {"jsonrpc": "2.0", "id": 3, "method": "shutdown"},
            rpc.Notification(method="exit", params=None): {"jsonrpc": "2.0", "method": "exit"},
            rpc.Response(id="c", result=rpc.ConfigurationResult(2)): {
                "jsonrpc": "2.0",
                "id": "c",
                "result": [None, None],
            },
            rpc.Response(id=4, result=rpc.NullResult()): {"jsonrpc": "2.0", "id": 4, "result": None},
            rpc.ErrorResponse(id=5, message="bad"): {
                "jsonrpc": "2.0",
                "id": 5,
                "error": {"code": -32603, "message": "bad"},
            },
        }
        for message, shape in expected.items():
            with self.subTest(message=type(message).__name__):
                self.assertEqual(json.loads(json.dumps(message.encode())), shape)

    def test_incoming_messages_decode_into_their_variant(self):
        self.assertEqual(
            rpc.decode({"jsonrpc": "2.0", "id": "c", "method": "workspace/configuration", "params": {"items": []}}),
            rpc.ServerRequest(id="c", method="workspace/configuration", params={"items": []}),
        )
        self.assertEqual(
            rpc.decode({"jsonrpc": "2.0", "method": "$/progress", "params": None}),
            rpc.ServerNotification(method="$/progress", params=None),
        )
        self.assertEqual(
            rpc.decode({"jsonrpc": "2.0", "id": 1, "result": None}), rpc.Reply(id=1, result=None, error=None)
        )
        self.assertEqual(
            rpc.decode({"jsonrpc": "2.0", "id": 1, "error": {"code": -1, "message": "m"}}),
            rpc.Reply(id=1, result=None, error=rpc.ReplyError(code=-1, message="m")),
        )

    def test_invalid_incoming_messages_are_rejected(self):
        invalid = [
            [],
            {"id": 1, "result": None},
            {"jsonrpc": "1.0", "id": 1, "result": None},
            {"jsonrpc": "2.0", "id": 1},
            {"jsonrpc": "2.0", "id": 1, "result": None, "error": {"code": 1, "message": "m"}},
            {"jsonrpc": "2.0", "id": 1, "error": {"message": "m"}},
            {"jsonrpc": "2.0", "id": 1.5, "result": None},
            {"jsonrpc": "2.0", "id": True, "method": "m"},
            {"jsonrpc": "2.0", "method": 3},
        ]
        for message in invalid:
            with self.subTest(message=message), self.assertRaises(rpc.LspError):
                rpc.decode(message)

    def test_typed_readers_refine_results_and_reject_other_shapes(self):
        self.assertEqual(
            rpc.server_info({"serverInfo": {"name": "s", "version": "1"}}), rpc.ServerInfo(name="s", version="1")
        )
        self.assertEqual(
            rpc.server_info({"serverInfo": {"name": "s", "version": ""}}), rpc.ServerInfo(name="s", version=None)
        )
        self.assertIsNone(rpc.server_info({"capabilities": {}}))
        self.assertEqual(rpc.progress({"token": 3, "value": {"kind": "end"}}), rpc.Progress(token=3, kind="end"))
        self.assertEqual(rpc.locations(None), [])
        for reader, value in [
            (rpc.server_info, None),
            (rpc.server_info, {"serverInfo": {"version": "1"}}),
            (rpc.server_info, {"serverInfo": {"name": "s", "version": 1}}),
            (rpc.progress, {"token": 3, "value": {"kind": "done"}}),
            (rpc.progress, {"value": {"kind": "end"}}),
            (rpc.locations, {}),
            (rpc.locations, [{"uri": "file:///a"}]),
            (rpc.locations, [{"range": {"start": {"line": 0, "character": 0}}}]),
        ]:
            with self.subTest(reader=reader.__name__, value=value), self.assertRaises(rpc.LspError):
                reader(value)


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
            ("/** [save] keeps it */", 5): False,
            ("val f = ::save", 10): False,
            ("val f = Store::`save`", 16): False,
            ("run(1) // then save", 15): False,
            ('@MethodSource("save")', 15): False,
            ('val c = "save(1)"', 9): False,
            ("store.save(1)", 6): True,
            ("save { 1 } // save", 0): True,
            ('get("http://a") { save(1) }', 18): True,
            ("val c = '\"'; save(1)", 14): True,
            ('val s = "${save(1)}"', 11): True,
            ('val s = "${mapOf("a" to save(1))}"', 25): True,
            ('val s = "$save and ${"x"}" + save(2)', 29): True,
            ('val s = "a\\"" + save(1)', 17): True,
        }
        for (text, column), expected in cases.items():
            with self.subTest(text=text):
                self.assertIs(lsp.SourceFile(text, kotlin=True).is_call_reference(1, column), expected)

    def test_comments_and_strings_across_lines_are_not_calls(self):
        text = "\n".join(
            [
                "/* outer /* inner */",  # Kotlin block comments nest.
                "save(1) */ save(2)",
                'val raw = """',
                "  save(3) // \\",
                '  ${save(4)} """"""; save(5)',
                'val url = "http://h"; save(6)',
            ]
        )
        source = lsp.SourceFile(text, kotlin=True)
        found = {
            (line, column): source.is_call_reference(line, column)
            for line, column in [(2, 0), (2, 11), (4, 2), (5, 4), (5, 22), (6, 24)]
        }
        self.assertEqual(
            found,
            {(2, 0): False, (2, 11): True, (4, 2): False, (5, 4): True, (5, 22): True, (6, 24): True},
        )

    def test_java_block_comments_do_not_nest_and_text_blocks_escape(self):
        text = '/* a /* b */ save(1);\nString t = """\n  \\""" save(2)\n  """; save(3);'
        source = lsp.SourceFile(text, kotlin=False)
        self.assertTrue(source.is_call_reference(1, 13))
        self.assertFalse(source.is_call_reference(3, 9))
        self.assertTrue(source.is_call_reference(4, 7))

    def test_sites_are_distinct_lines_inside_the_scope(self):
        files = {
            "a.kt": lsp.SourceFile("save(1); save(2)\nimport x.save", kotlin=True),
            "b.kt": lsp.SourceFile("save(3)", kotlin=True),
        }
        references = [
            lsp.Reference("a.kt", 1, 0),
            lsp.Reference("a.kt", 1, 9),
            lsp.Reference("a.kt", 2, 9),
            lsp.Reference("b.kt", 1, 0),
        ]
        found = lsp.call_sites(references, files.__getitem__, lambda site: site.startswith("a.kt"))
        self.assertEqual(found, {"a.kt:1"})

    def test_a_list_without_a_reply_is_never_exact(self):
        row = {"name": "save", "sites": []}
        grade = nav.score({"sites": []}, row, lambda *_: "", answered=False)
        self.assertFalse(grade.exact)
        self.assertTrue(grade.unanswered)
        with self.assertRaisesRegex(ValueError, "must be empty"):
            nav.score({"sites": ["core/core/a.kt:1"]}, row, lambda *_: "", answered=False)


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


def with_lsp_arm(exact_cases: int, no_reply: int = 0) -> dict:
    """The smoke matrix with a language-server arm that is exact on its first `exact_cases` cases, empty after.

    The last `no_reply` cases have no reply from the server.
    """
    document = smoke_results()
    results = document["results"]["results"]
    added, passes = [], 0
    sources = [r for r in results if r["provider"]["label"] == "source"]
    for index, source in enumerate(sources):
        case = nav.target(source["testCase"])
        answered = index < len(sources) - no_reply
        sites = case["sites"] if answered and index < exact_cases else []
        exact = answered and sites == case["sites"]
        passes += exact
        meta = contract.RetrievalMeta(
            retrieval=contract.Retrieval(
                arm=contract.Arm.LSP,
                run="trial",
                revision=nav.REVISION,
                scope=nav.SCOPE,
                catalog=nav.DIGEST,
                evidence=contract.Evidence.LSP if answered else contract.Evidence.LSP_NO_REPLY,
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

    def test_a_case_without_a_reply_counts_as_a_miss_for_the_server(self):
        compared = report.summarize(report.read_pairs(with_lsp_arm(4, no_reply=1), "smoke", lambda *_: ""))["lsp"]
        self.assertEqual(1, compared["no_reply"])
        self.assertEqual(3, compared["stats"]["exact"])

    def test_input_sizes_measure_each_arm_of_a_three_arm_export(self):
        sizes = report.question_sizes(with_lsp_arm(2)["results"]["results"], lambda q: list(map(len, q)))
        self.assertEqual({"source", "kast", "lsp"}, {arm for arm in sizes if arm in contract.Arm})
        self.assertEqual(4, sum(sizes[key] for key in ("shorter", "same", "longer")))

    def test_a_three_arm_smoke_export_loads_as_smoke_evidence(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "lsp-smoke.json"
            path.write_text(json.dumps(with_lsp_arm(2)))
            with (
                mock.patch.object(nav, "checkout", lambda: Path(folder)),
                mock.patch.object(nav.truth, "line_reader", lambda root: lambda *_: ""),
            ):
                pairs = report.load_evidence(path)
        self.assertEqual(4, len(pairs))
        self.assertTrue(all(set(pair) == set(nav.LSP_ARMS) for pair in pairs.values()))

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
