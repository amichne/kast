"""Independent controls for the paired call-site evaluation."""

import copy
import dataclasses
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

import navigation as nav
import navigation_ceiling as ceiling
import navigation_contract as contract
import navigation_report as report


class CandidateTest(unittest.TestCase):
    def test_search_tracks_aliases_and_leaves_same_named_calls_for_the_reader(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            path = root / "core/core/src/testFixtures/kotlin/demo/Job.kt"
            path.parent.mkdir(parents=True)
            path.write_text("""import example.send as transmit
fun send(x: Int) = x
val f = ::send
fun job() = transmit(1)
fun run() = send<Int>(2)
fun other() = unrelated.send { 3 }
fun absent() = resend(4)
""")
            resources = root / "core/core/src/testFixtures/resources"
            resources.mkdir()
            (resources / "logo.png").write_bytes(b"sample\0 send ")
            (resources / "sample.kt").write_text("send(5)\n")
            mixed = root / "core/core/src/test/java/Mixed.kt"
            mixed.parent.mkdir(parents=True)
            mixed.write_text("send(7)\n")
            (root / "Elsewhere.kt").write_text("send(6)\n")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            self.assertEqual(
                nav.source_sites(root, "send"),
                {f"{path.relative_to(root)}:{line}" for line in [4, 5, 6]} | {f"{mixed.relative_to(root)}:1"},
            )

    def test_semantic_refusal_is_distinct_from_infrastructure_failure(self):
        refused = {"type": "REJECTED_DOCUMENT", "document": {"rejection": {"type": "COMPLETION_UNPROVEN"}}}
        self.assertEqual(nav.semantic_answer(10, json.dumps(refused)).rejection, "kast:COMPLETION_UNPROVEN")
        for status, text in [
            (4, "not running"),
            (0, "{}"),
            (2, json.dumps(refused)),
            (10, "not json"),
            (0, '{"uses":[],"completeness":{}}'),
        ]:
            with self.subTest(status=status, reply=text), self.assertRaises(ValueError):
                nav.semantic_answer(status, text)

    def test_unselectable_declaration_is_not_a_missing_or_malformed_invocation(self):
        local = json.dumps({"type": "RECIPE_REJECTED", "failure": "NO_DECLARATION"})
        self.assertEqual(nav.semantic_answer(64, local).rejection, "recipe:NO_DECLARATION")
        for status, output in [(64, local.replace("NO_DECLARATION", "FLAG_NOT_A_RELATION_SCOPE")), (10, local)]:
            with self.assertRaises(ValueError):
                nav.semantic_answer(status, output)

    def test_separate_inventory_excludes_names_in_all_roles_and_sorts_ids(self):
        rows = [
            {"id": "c", "name": "independent"},
            {"id": "a", "name": "new"},
            {"id": "z", "name": "observed"},
            {"id": "q", "name": "reviewed"},
        ]
        result = nav.other_names(rows, {"observed", "reviewed"})
        self.assertEqual(["a", "c"], [row["id"] for row in result])

    def test_catalog_emits_only_public_task_inputs(self):
        tests = nav.generate_tests()
        self.assertEqual(200, len(tests))
        self.assertEqual(200, len({test["description"] for test in tests}))
        self.assertEqual(4, sum("smoke" in test["description"] for test in tests))
        for test in tests:
            self.assertEqual({"case_id", "name", "file", "line"}, set(test["vars"]))
            self.assertNotIn("sites", test)


class ScoreTest(unittest.TestCase):
    def test_omission_surplus_duplicate_and_empty(self):
        a, b = "core/core/src/main/kotlin/A.kt:4", "core/core/src/main/kotlin/B.kt:6"

        def check(sites, expected=(a,)):
            return nav.score({"sites": sites}, {"sites": expected, "name": "run"}, lambda *_: "run()")

        self.assertTrue(check([a]).exact)
        self.assertTrue(check([], ()).exact)
        self.assertFalse(check([a], ()).exact)
        self.assertEqual({a}, check([]).missing)
        self.assertEqual({b}, check([a, b]).extra)
        self.assertEqual(({a}, {b}), (check([b]).missing, check([b]).extra))
        for sites in [[a, a], ["../../A.kt:1"], ["/tmp/File.kt:3"], ["core/core/src/../x.kt:3"], "invalid", None]:
            with self.subTest(sites=sites), self.assertRaises(ValueError):
                check(sites)

    def test_bytecode_attribution_shift_is_reported_separately(self):
        path = "core/core/src/main/kotlin/Body.kt"
        grade = nav.score(
            {"sites": [f"{path}:12"]},
            {"sites": [f"{path}:11"], "name": "load"},
            lambda _, line: "load()" if line == 12 else "val x =",
        )
        self.assertTrue(grade.exact)
        self.assertFalse(grade.raw_exact)


class RecipeTest(unittest.TestCase):
    def test_partial_qualified_and_invalid_documents(self):
        completeness = {"state": "COMPLETE", "failures": 0, "omissions": 0, "total": 1, "gaps": []}
        site = {"file": "core/core/src/main/kotlin/A.kt", "line": 13}

        def decode(update, sites, status=0):
            return nav.semantic_answer(status, json.dumps({"completeness": completeness | update, "uses": sites}))

        self.assertEqual({site["file"] + ":13"}, decode({}, [site, site]).sites)
        self.assertFalse(decode({"state": "PARTIAL", "gaps": ["EVIDENCE_INCOMPLETE"]}, []).complete)
        self.assertFalse(decode({"state": "PARTIAL", "gaps": ["PARTIAL_REPLY", "NOT_EXHAUSTIVE"]}, [], 10).complete)
        for update, sites, status in [
            ({"state": "ok"}, [], 0),
            ({"state": "complete"}, [], 0),
            ({"failures": -1}, [], 0),
            ({"state": "PARTIAL"}, [], 0),
            ({"gaps": ["EVIDENCE_INCOMPLETE"]}, [], 0),
            ({"state": "PARTIAL", "gaps": ["UNKNOWN"]}, [], 0),
            ({"state": "PARTIAL", "gaps": ["EVIDENCE_INCOMPLETE"]}, [], 10),
            ({}, [site | {"line": True}], 0),
            ({}, [{}], 0),
        ]:
            with self.subTest(update=update, sites=sites, status=status), self.assertRaises(ValueError):
                decode(update, sites, status)


def smoke_results():
    """A small, known matrix. The source arm misses all three nonempty sets."""
    results = []
    for test in nav.generate_tests():
        if not test["description"].endswith(" smoke"):
            continue
        case = nav.target(test)
        for arm in nav.ARMS:
            sites = case["sites"] if arm == "kast" else []
            exact = sites == case["sites"]
            uses_kast = arm == "kast"
            retrieval = contract.Retrieval(
                arm=arm,
                run="trial",
                revision=nav.REVISION,
                scope=nav.SCOPE,
                catalog=nav.DIGEST,
                evidence=contract.Evidence.COMPILER if uses_kast else contract.Evidence.SOURCE,
                retrieval_ms=5,
                kast_version="1.2.3" if uses_kast else None,
            )
            meta = contract.RetrievalMeta(retrieval=retrieval).encode()
            results.append(
                {
                    "provider": {"label": arm},
                    "prompt": {"raw": f"Find {case['id']}"},
                    "testCase": test,
                    "response": {"metadata": meta, "cached": False, "output": {"sites": sites}},
                    "success": exact,
                    "vars": test["vars"],
                    "gradingResult": {"pass": exact},
                    "namedScores": {"exactSet": int(exact)},
                }
            )
    return {
        "evalId": "trial",
        "config": {"prompts": ["Find {{case_id}}"]},
        "results": {"stats": {"errors": 0, "successes": 5, "failures": 3}, "results": results},
    }


class ReportTest(unittest.TestCase):
    def test_pilot_uses_five_per_group_with_distinct_non_smoke_names(self):
        pilot = report.pilot_tests()
        self.assertEqual(pilot, report.pilot_tests())
        names = {test["vars"]["name"] for test in pilot}
        smoke = {t["vars"]["name"] for t in nav.generate_tests() if t["description"].endswith(" smoke")}
        self.assertEqual((20, 20, set()), (len(pilot), len(names), names & smoke))
        groups = [nav.target(test)["stratum"] for test in pilot]
        self.assertEqual({s: 5 for s in ("shared", "many", "few", "zero")}, {s: groups.count(s) for s in groups})
        with self.assertRaisesRegex(ValueError, "Unexpected"):
            report.read_pairs(smoke_results(), "pilot", lambda *_: "")

    def read(self, document, smoke=True):
        return report.read_pairs(document, "smoke" if smoke else "full", lambda *_: "")

    def test_regrades_complete_pairs_with_empty_and_nonempty_answers(self):
        summary = report.summarize(self.read(smoke_results()))
        self.assertEqual(4, summary["pairs"])
        self.assertEqual((3, 0, 75), (summary["kast_only"], summary["source_only"], summary["delta_pp"]))
        self.assertEqual(1, summary["source"]["exact"])
        self.assertEqual(1, summary["source"]["covered_all"])
        self.assertEqual(4, summary["kast"]["exact"])
        self.assertEqual(5, summary["kast"]["retrieval_ms"]["max"])
        self.assertEqual({"pairs": 1, "source_only": 0, "kast_only": 0}, summary["identical_lists"])

    def test_complete_miss_is_counted_and_only_the_source_list_is_a_valid_fallback(self):
        document = smoke_results()
        pair = document["results"]["results"][2:4]
        source, kast = pair
        kast["response"]["output"] = source["response"]["output"]
        kast.update(success=False, gradingResult={"pass": False}, namedScores={"exactSet": 0})
        document["results"]["stats"].update(successes=4, failures=4)
        self.assertEqual(1, report.summarize(self.read(document))["wrong_complete"])
        kast["response"]["metadata"]["evidence"] = "kast:COMPLETION_UNPROVEN"
        summary = report.summarize(self.read(document))
        self.assertEqual((0, 1), (summary["wrong_complete"], summary["neither"]))
        kast["response"]["output"] = {"sites": ["core/core/src/main/kotlin/Incorrect.kt:99"]}
        with self.assertRaisesRegex(ValueError, "Fallback differs"):
            self.read(document)

    def test_rejects_incomplete_or_untrustworthy_comparisons(self):
        with self.assertRaises(ValueError):
            self.read(smoke_results(), smoke=False)
        for fault in (
            "dropped",
            "duplicate",
            "cached",
            "wrong grade",
            "mixed run",
            "label",
            "drift",
            "scope",
            "prompt",
            "failure",
        ):
            document = smoke_results()
            results = document["results"]["results"]
            first = results[0]
            match fault:
                case "dropped":
                    results.pop()
                case "duplicate":
                    results.append(first)
                case "cached":
                    first["response"]["cached"] = True
                case "wrong grade":
                    first["response"]["output"]["sites"] = ["core/core/src/test/kotlin/B.kt:1"]
                case "mixed run":
                    first["response"]["metadata"]["run"] = "another"
                case "label":
                    first["provider"]["label"] = "kast"
                case "scope":
                    first["response"]["metadata"]["scope"] = "excluded-files"
                case "drift":
                    first["response"]["metadata"]["catalog"] = "different"
                case "prompt":
                    first["prompt"]["raw"] = "Use your advantage"
                case "failure":
                    document["results"]["stats"]["errors"] = 1
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.read(document)

    def test_prompt_sizes_pair_by_case_even_when_results_are_in_different_orders(self):
        document = smoke_results()
        rows = list(reversed(document["results"]["results"]))
        texts = []

        def lengths(questions):
            texts.extend(questions)
            return list(map(len, questions))

        sizes = report.question_sizes(rows, lengths)
        self.assertEqual(8, len(texts))
        self.assertTrue(all(question.startswith("Find ") for question in texts))
        self.assertEqual((0, 1, 3), (sizes["shorter"], sizes["same"], sizes["longer"]))
        self.assertGreater(sizes["kast"]["total"], sizes["source"]["total"])

    def decision(self, frozen_document):
        """Decision rows for every arm. Each arm answers with the list it received."""
        frozen = self.read(frozen_document)
        document = copy.deepcopy(frozen_document)
        document["evalId"] = "decision"
        rows = document["results"]["results"]
        for row in [r for r in rows if r["provider"]["label"] == "kast"]:
            verdict = copy.deepcopy(row)
            verdict["provider"]["label"] = report.VERDICT_ARM
            rows.append(verdict)
        for row in rows:
            arm = row["provider"]["label"]
            meta = row["response"]["metadata"]
            held = report.supplied(frozen, nav.target(row["testCase"])["id"], arm)
            task = report.packet(row["prompt"]["raw"], held.sites, report.proven(arm, held))
            usage = contract.Usage(
                model="control",
                effort="low",
                cli="offline",
                decision_ms=45,
                commands=2,
                input_tokens=100,
                cached_input_tokens=30,
                output_tokens=25,
            )
            decision = contract.DecisionMeta(
                retrieval=dataclasses.replace(held.retrieval, arm=contract.Arm(arm), run="decision"),
                evidence_run="trial",
                input_sha256=report.digest(task),
                usage=usage,
            )
            meta.clear()
            meta.update(decision.encode())
        stats = document["results"]["stats"]
        stats["successes"] = sum(r["success"] for r in rows)
        stats["failures"] = len(rows) - stats["successes"]
        return frozen, document

    def test_checks_every_input_receipt_and_equal_model_settings(self):
        frozen, decision = self.decision(smoke_results())

        def read():
            return report.read_pairs(decision, "smoke", lambda *_: "", frozen)

        summary = report.summarize(read(), frozen)
        self.assertEqual(1, summary["identical_lists"]["pairs"])
        self.assertNotIn("wrong_complete", summary)
        self.assertEqual(8, summary["source"]["usage"]["commands"])
        self.assertEqual(50, summary["kast"]["median_total_ms"])
        self.assertEqual(4, summary[report.VERDICT_ARM]["exact"])
        meta = decision["results"]["results"][0]["response"]["metadata"]
        for field, wrong in (
            ("model", "other"),
            ("evidence_run", "other"),
            ("input_sha256", "wrong"),
            ("cached_input_tokens", 101),
            ("commands", -1),
        ):
            original = meta[field]
            meta[field] = wrong
            with self.subTest(field=field), self.assertRaises(ValueError):
                read()
            meta[field] = original

    def test_the_verdict_arm_is_required_and_states_only_a_proven_list(self):
        document = smoke_results()
        source, kast = document["results"]["results"][2:4]
        # Make the second case a source fallback: the Kast arm then holds the source list and no verdict.
        kast["response"]["output"] = source["response"]["output"]
        kast["response"]["metadata"]["evidence"] = "kast:COMPLETION_UNPROVEN"
        kast.update(success=False, gradingResult={"pass": False}, namedScores={"exactSet": 0})
        document["results"]["stats"].update(successes=4, failures=4)
        frozen, decision = self.decision(document)
        rows = decision["results"]["results"]
        effect = report.summarize(report.read_pairs(decision, "smoke", lambda *_: "", frozen), frozen)
        self.assertEqual(
            {"pairs": 4, "stated": 3, "both": 3, "neither": 1, "verdict_only": 0, "blind_only": 0},
            {
                k: effect["verdict_effect"][k]
                for k in ("pairs", "stated", "both", "neither", "verdict_only", "blind_only")
            },
        )
        self.assertEqual({"pairs": 1, "blind_only": 0, "verdict_only": 0}, effect["verdict_effect"]["same_packet"])

        receipts = {}
        for row in rows:
            receipts.setdefault(nav.target(row["testCase"])["id"], {})[row["provider"]["label"]] = row["response"][
                "metadata"
            ]["input_sha256"]
        # Only the fallback case gives the blind and verdict arms the same packet.
        self.assertEqual(
            {nav.target(source["testCase"])["id"]},
            {case for case, arms in receipts.items() if arms["kast"] == arms[report.VERDICT_ARM]},
        )

        for fault in ("unstated", "stated fallback", "missing", "wrong arm"):
            _, broken = self.decision(document)
            rows = broken["results"]["results"]
            verdicts = {
                nav.target(r["testCase"])["id"]: r for r in rows if r["provider"]["label"] == report.VERDICT_ARM
            }
            fallback = verdicts.pop(nav.target(source["testCase"])["id"])
            proven = next(r for r in verdicts.values() if r["response"]["output"]["sites"])
            match fault:
                case "unstated":
                    sites = frozen[nav.target(proven["testCase"])["id"]]["kast"].sites
                    proven["response"]["metadata"]["input_sha256"] = report.digest(
                        report.packet(proven["prompt"]["raw"], sites)
                    )
                case "stated fallback":
                    sites = frozen[nav.target(fallback["testCase"])["id"]]["kast"].sites
                    fallback["response"]["metadata"]["input_sha256"] = report.digest(
                        report.packet(fallback["prompt"]["raw"], sites, True)
                    )
                case "missing":
                    rows.remove(proven)
                    broken["results"]["stats"]["successes"] -= 1
                case "wrong arm":
                    proven["response"]["metadata"]["arm"] = "kast"
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                report.read_pairs(broken, "smoke", lambda *_: "", frozen)


class DecisionTest(unittest.TestCase):
    def test_blind_packet_only_contains_prompt_and_locations(self):
        from navigation_report import packet

        location = "core/core/src/main/kotlin/Example.kt:17"
        text = packet("Find the calls", [location])
        self.assertTrue(text.startswith("Find the calls"))
        self.assertIn(location, text)
        self.assertNotRegex(text, "(?i)kast|bytecode|score|stratum|exactSet")
        # The blind format is frozen: earlier receipts must still verify.
        self.assertEqual(
            "Find the calls\nUse only the checked-out source files. "
            "This candidate list can be wrong or incomplete.\n" + json.dumps([location]),
            text,
        )

    def test_only_the_verdict_arm_states_completion_and_only_for_a_compiler_reply(self):
        location = "core/core/src/main/kotlin/Example.kt:17"
        stated = report.packet("Find the calls", [location], True)
        self.assertIn(report.COMPLETE_STATEMENT, stated)
        self.assertTrue(stated.endswith(report.COMPLETE_STATEMENT + "\n" + json.dumps([location])))
        self.assertNotRegex(stated, "(?i)kast|bytecode|score|stratum|exactSet")

        def held(evidence):
            retrieval = contract.Retrieval(
                arm=contract.Arm.KAST,
                run="trial",
                revision=nav.REVISION,
                scope=nav.SCOPE,
                catalog=nav.DIGEST,
                evidence=evidence,
                retrieval_ms=5,
                kast_version="1.2.3",
            )
            grade = nav.Grade(frozenset(), frozenset(), True)
            return report.Observation([], grade, contract.RetrievalMeta(retrieval=retrieval))

        compiler, fallback = held(contract.Evidence.COMPILER), held(contract.Evidence.COMPLETION_UNPROVEN)
        self.assertEqual(
            [True, False, False, False],
            [
                report.proven(report.VERDICT_ARM, compiler),
                report.proven(report.VERDICT_ARM, fallback),
                report.proven("kast", compiler),
                report.proven("source", compiler),
            ],
        )
        with self.assertRaisesRegex(ValueError, "Unknown decision arm"):
            report.supplied({}, "case", "other")

    def test_one_model_turn_measures_commands_and_preserves_cached_tokens(self):
        from navigation_agent import receipt

        done = {"type": "turn.completed", "usage": {"input_tokens": 18, "cached_input_tokens": 10, "output_tokens": 4}}

        def command(cmd):
            return {"type": "item.completed", "item": {"type": "command_execution", "command": cmd}}

        def trace(*events):
            return receipt("\n".join(map(json.dumps, events)))

        self.assertEqual({"commands": 1, **done["usage"]}, trace(command("rg load core/core"), done))
        for events in [
            (),
            (done, done),
            (command("kast recipe uses"), done),
            (command("cat ../answers.json"), done),
            ({"type": "turn.completed", "usage": {}},),
            ({"type": "item.completed", "item": {"type": "web_search"}}, done),
        ]:
            with self.subTest(events=events), self.assertRaises(ValueError):
                trace(*events)


FILE = "core/core/src/main/kotlin/demo/Job.kt"
JOB = """fun send(x: Int) = x
fun send(x: String) = x
fun a() = send(1)
fun b() = send("b")




fun c() = listOf(
    "c").map { it }
fun d() = send("d")
fun e() = resend("e")
"""


def declaration(line, sites, stratum="shared"):
    return {
        "id": f"{FILE}:{line}:send",
        "name": "send",
        "file": FILE,
        "line": line,
        "sites": [f"{FILE}:{n}" for n in sites],
        "stratum": stratum,
    }


def job_line(path, line):
    lines = JOB.splitlines()
    return lines[line - 1] if path == FILE and 0 < line <= len(lines) else ""


class ContractTest(unittest.TestCase):
    """The provider shapes against literal JSON, which is the form that the recorded exports hold."""

    RETRIEVAL = {
        "arm": "kast",
        "run": "trial",
        "revision": "abc",
        "scope": "def",
        "catalog": "ghi",
        "evidence": "kast:COMPLETION_UNPROVEN",
        "retrieval_ms": 12.5,
        "kast_version": "kast 1.2.3",
        "mode": "retrieval",
    }
    USAGE = {
        "model": "m",
        "effort": "low",
        "cli": "codex 1",
        "decision_ms": 40.0,
        "commands": 3,
        "input_tokens": 100,
        "cached_input_tokens": 30,
        "output_tokens": 20,
    }

    @staticmethod
    def retrieval(**changes):
        fields = dict(
            arm=contract.Arm.KAST,
            run="trial",
            revision="abc",
            scope="def",
            catalog="ghi",
            evidence=contract.Evidence.COMPLETION_UNPROVEN,
            retrieval_ms=12.5,
            kast_version="kast 1.2.3",
        )
        return contract.Retrieval(**(fields | changes))

    def test_encoded_shapes_match_the_recorded_exports(self):
        response = contract.ProviderResponse(
            contract.Answer(["core/core/src/main/kotlin/A.kt:3"]), contract.RetrievalMeta(retrieval=self.retrieval())
        )
        self.assertEqual(
            {"output": {"sites": ["core/core/src/main/kotlin/A.kt:3"]}, "metadata": self.RETRIEVAL}, response.encode()
        )
        source = self.retrieval(arm=contract.Arm.SOURCE, evidence=contract.Evidence.SOURCE, kast_version=None)
        self.assertNotIn("kast_version", contract.RetrievalMeta(retrieval=source).encode())
        decision = contract.DecisionMeta(
            retrieval=self.retrieval(arm=contract.Arm.KAST_VERDICT, run="decision"),
            evidence_run="trial",
            input_sha256="0" * 64,
            usage=contract.Usage(**self.USAGE),
        )
        expected = (
            self.RETRIEVAL
            | self.USAGE
            | {"arm": "kast-verdict", "run": "decision", "mode": "agent", "evidence_run": "trial"}
            | {"input_sha256": "0" * 64}
        )
        self.assertEqual(expected, decision.encode())
        self.assertEqual(decision, contract.decode_metadata(expected))
        self.assertEqual(
            {"pass": False, "score": 0, "reason": "2 missed, 1 extra"}, contract.GradingResult(False, 2, 1).encode()
        )

    def test_decoder_rejects_every_shape_outside_the_contract(self):
        decision = self.RETRIEVAL | self.USAGE | {"mode": "agent", "evidence_run": "trial", "input_sha256": "x"}
        source = self.RETRIEVAL | {"arm": "source", "evidence": "source"}
        del source["kast_version"]
        for fault, record in {
            "unknown field": self.RETRIEVAL | {"note": "x"},
            "missing field": {k: v for k, v in self.RETRIEVAL.items() if k != "scope"},
            "usage in a retrieval": self.RETRIEVAL | self.USAGE,
            "unknown evidence": self.RETRIEVAL | {"evidence": "kast:OTHER"},
            "unknown arm": self.RETRIEVAL | {"arm": "grep"},
            "unknown mode": self.RETRIEVAL | {"mode": "replay"},
            "Kast evidence on the source arm": source | {"evidence": "compiler"},
            "Kast version on the source arm": source | {"kast_version": "kast 1.2.3"},
            "source evidence on a Kast arm": self.RETRIEVAL | {"evidence": "source"},
            "no Kast version on a Kast arm": {k: v for k, v in self.RETRIEVAL.items() if k != "kast_version"},
            "verdict arm in a retrieval": self.RETRIEVAL | {"arm": "kast-verdict"},
            "boolean time": self.RETRIEVAL | {"retrieval_ms": True},
            "negative time": self.RETRIEVAL | {"retrieval_ms": -1},
            "infinite time": self.RETRIEVAL | {"retrieval_ms": float("inf")},
            "missing usage": {k: v for k, v in decision.items() if k != "commands"},
            "negative counter": decision | {"commands": -1},
            "float counter": decision | {"output_tokens": 2.0},
            "cache above input": decision | {"cached_input_tokens": 101},
            "no input": decision | {"input_tokens": 0, "cached_input_tokens": 0},
            "unnamed model": decision | {"model": ""},
        }.items():
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                contract.decode_metadata(record)
        self.assertIsInstance(contract.decode_metadata(source), contract.RetrievalMeta)
        self.assertIsInstance(contract.decode_metadata(decision), contract.DecisionMeta)
        for answer in ({"sites": ["a"], "reason": "x"}, {"sites": [1]}, {"sites": "a"}, ["a"]):
            with self.subTest(answer=answer), self.assertRaises(ValueError):
                contract.Answer.decode(answer)


class CeilingTest(unittest.TestCase):
    def test_a_named_call_to_another_declaration_needs_types(self):
        # Line 3 is shared, and line 12 names a different function.
        mine, other = declaration(1, [3]), declaration(2, [4, 11, 3, 12])
        found = ceiling.ceilings([mine], [mine, other], job_line)[mine["id"]]
        self.assertEqual(frozenset({f"{FILE}:4", f"{FILE}:11"}), found.collisions)
        self.assertIs(ceiling.Decidability.NEEDS_TYPES, found.decidability)
        alone = ceiling.ceilings([mine], [mine], job_line)[mine["id"]]
        self.assertIs(ceiling.Decidability.NAME, alone.decidability)

    def test_a_neighbour_of_an_unnamed_own_site_is_not_a_collision(self):
        # The bytecode credits this case's call to line 10, which does not name it.
        # The grader would accept line 11 for it, so line 11 cannot prove a collision.
        mine, other = declaration(1, [10]), declaration(2, [11, 4])
        found = ceiling.ceilings([mine], [mine, other], job_line)[mine["id"]]
        self.assertEqual(frozenset({f"{FILE}:4"}), found.collisions)

    def test_the_inventory_must_hold_each_case_as_frozen(self):
        mine = declaration(1, [3])
        changed = dict(mine, sites=[f"{FILE}:4"])
        for inventory in ([changed], [declaration(2, [3])]):
            with self.subTest(inventory=inventory), self.assertRaisesRegex(ValueError, "as frozen"):
                ceiling.ceilings([mine], inventory, job_line)

    def test_source_extras_split_into_proven_collisions_and_the_rest(self):
        found = {
            "x": ceiling.Ceiling("x", "shared", frozenset({"a:1", "a:2"})),
            "y": ceiling.Ceiling("y", "few", frozenset()),
        }

        def observe(extra, exact):
            return report.Observation([], nav.Grade(frozenset(), frozenset(extra), exact), {})

        pairs = {
            "x": {"source": observe({"a:1", "a:9"}, False), "kast": observe(set(), True)},
            "y": {"source": observe(set(), True), "kast": observe(set(), True)},
        }
        result = ceiling.against_retrieval(found, pairs)
        self.assertEqual({"other_declaration": 1, "unattributed": 1}, result["source_extra"])
        self.assertEqual(
            {"pairs": 1, "source_exact": 0, "kast_exact": 1}, result["by_decidability"]["NEEDS_TYPES"]
        )
        self.assertEqual({"pairs": 1, "source_exact": 1, "kast_exact": 1}, result["by_decidability"]["NAME"])
        with self.assertRaisesRegex(ValueError, "different cases"):
            ceiling.against_retrieval(found, {"x": pairs["x"]})


class InspectionTest(unittest.TestCase):
    def test_windows_clip_to_the_file_and_merge_when_they_touch(self):
        lines = lambda _: [f"line {n}" for n in range(1, 11)]
        self.assertEqual({"f": [(1, 6)]}, report.windows(["f:2", "f:5"], 1, lines))
        self.assertEqual({"f": [(1, 3), (7, 10)]}, report.windows(["f:10", "f:2", "f:8"], 1, lines))
        self.assertEqual("f:2-2\nline 2\ng:1-1\nline 1\n", report.inspection_text(["g:1", "f:2"], 0, lines))
        for site in ("f:0", "f:11"):
            with self.subTest(site=site), self.assertRaisesRegex(ValueError, "outside"):
                report.windows([site], 1, lines)

    def test_cost_is_paired_by_case_against_the_oracle_floor(self):
        pairs = report.read_pairs(smoke_results(), "smoke", lambda *_: "")
        lines = lambda _: ["x" * 10] * 2000
        cost = report.inspection_cost(pairs, lambda texts: list(map(len, texts)), lines, context=0)
        # The smoke source arm presents nothing and the Kast arm presents the oracle's sites.
        self.assertEqual(0, cost["source"]["total"])
        self.assertEqual(cost["floor"], cost["kast"])
        self.assertEqual({"source": -cost["floor"]["total"], "kast": 0}, cost["excess_over_floor"])
        self.assertEqual((0, 1, 3), (cost["kast_cheaper"], cost["same"], cost["kast_costlier"]))
        self.assertEqual(4, cost["pairs"])
        with self.assertRaisesRegex(ValueError, "different number"):
            report.inspection_cost(pairs, lambda texts: [1], lines)

