"""The second review requires compiler agreement before the first participant."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_replication as replica
from agent_selection import SOURCE


class ReplicationTest(unittest.TestCase):
    def test_inventory_marks_distinct_overloads_without_moving_lines(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = SOURCE / "main/kotlin/One.kt"
            (root / path).parent.mkdir(parents=True)
            (root / path).write_text(
                "fun work(a: Int) = a\ninternal fun String.work() = length\n"
                "fun other() = 1\nfun matches(a: Int) = a\nfun matches() = 1\n"
                "override fun work() = 1\n"
            )
            targets = replica.targets(root)
            self.assertEqual(targets, (f"{path}:1:work", f"{path}:2:work"))
            diff = replica.instrument(root, targets)
            self.assertEqual(diff.count("@Deprecated"), 2)
            self.assertIn('@Deprecated("kast-probe-0001") fun work', diff)
            self.assertIn('internal @Deprecated("kast-probe-0002") fun String.work', diff)
            self.assertNotIn("@Deprecated", (root / path).read_text())
            for part in ("odd", "even"):
                self.assertEqual(replica.instrument(root, targets, part).count("@Deprecated"), 1)

    def test_marked_warnings_preserve_the_exact_target_and_exclude_imports_and_references(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = SOURCE / "test/kotlin/Use.kt"
            (root / path).parent.mkdir(parents=True)
            (root / path).write_text("import api.work\nval f = ::work\nfun test() = work(1) + work(2)\n")
            targets = (f"{SOURCE}/main/kotlin/Api.kt:1:work", f"{SOURCE}/main/kotlin/Other.kt:2:work")
            rows = [f"w: file://{root / path}:{n}:{c} 'fun work()' is deprecated. kast-probe-{i:04}.\n"
                    for n, c, i in [(1, 12, 1), (2, 11, 1), (3, 14, 1), (3, 24, 2)]]
            footer = "BUILD SUCCESSFUL in 1s\n"
            logs = {"all": "".join(rows) + footer, "odd": "".join(rows[:3]) + footer,
                    "even": rows[3] + footer}
            self.assertEqual(replica.collect(root, targets, logs), {t: {f"{path}:3"} for t in targets})
            refs = replica.collect(root, targets, logs, kind=replica.study.oracle.UseKind.CALLABLE_REFERENCE)
            self.assertEqual(refs, {targets[0]: {f"{path}:2"}, targets[1]: set()})
            for change in ({"odd": footer}, {"odd": logs["even"]}, {"all": "".join(rows)},
                           {"even": rows[3].replace("0002", "0000") + footer}):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    replica.collect(root, targets, logs | change)

    def test_replication_only_uses_eligible_names_and_never_mixes_workspace_sites(self):
        study = replica.study
        prefix = str(SOURCE / "main/kotlin/Api.kt")
        lines = {f"{prefix}:{n}:{name}": frozenset({f"{prefix}:{n + 10}", f"{prefix}:{n + 20}"})
                 for n, name in enumerate(["left", "right", "extra"] * 2, 1)}
        proposals = replica.propose(lines)
        self.assertEqual(len(proposals), 2)
        self.assertEqual(len({t.rsplit(":", 1)[1] for t in proposals}), 2)
        self.assertEqual(sorted(map(len, replica.review.corrections(lines, proposals).values())), [0, 2])
        pair, = replica.packets(proposals)
        self.assertEqual(pair.name, "replica01")
        for arm in study.Arm:
            task = replica.review.prompt(pair, proposals, arm)
            self.assertIn("Only indented lines", task)
            self.assertNotIn("http4k", task)
            self.assertNotIn("core/core", task)
            self.assertEqual("kast uses" in task, arm == study.Arm.KAST)
        version = f"{replica.REVISION} 0.0.5696 {replica.REVISION}"
        records = "".join(f"{pair.name}\tgpt-6-luna\thigh\t{arm}\t{version}\tsource:0:40:10\tA {prefix}:4\tB -\n"
                          for arm in study.Arm)
        self.assertEqual(study.pairs((pair,), records, (study.Runner.LUNA,))[0].kast.answers["A"], {prefix + ":4"})
        for bad in ["core/core/src/main/kotlin/Api.kt", str(SOURCE / "main/kotlin/../X.kt"), "X.kt"]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                study.pairs((pair,), records.replace(prefix, bad), (study.Runner.LUNA,))
        with self.assertRaises(ValueError):
            study.pairs((pair,), records.replace(version, version[:-40] + study.nav.REVISION), (study.Runner.LUNA,))

    def test_tsv_round_trip_discards_no_unmarked_locations_and_preserves_zero(self):
        path = str(SOURCE / "test/kotlin/Tests.kt")
        targets = tuple(f"{SOURCE}/main/kotlin/Api.kt:{i}:job" for i in [1, 2])
        rows = {targets[0]: frozenset({path + ":1", path + ":3"}), targets[1]: frozenset()}
        text = replica.render(rows)
        self.assertEqual(replica.parse_inventory(text), rows)
        for bad in [text * 2, text.replace(":1 ", ":3 "), text.replace("-", "?"), text.replace("Tests.kt", "../X.kt")]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                replica.parse_inventory(bad)

    def test_frozen_targets_proposals_and_prompts_precede_agent_results(self):
        import hashlib
        import agent_batch as batch
        truth, proposals, tasks = replica.frozen()
        self.assertEqual((len(truth), len(proposals), len(tasks)), (400, 68, 34))
        self.assertEqual(sum(map(len, truth.values())), 2838)
        self.assertEqual(sum(map(len, proposals.values())), 319)
        self.assertEqual(sum(bool(v) for v in replica.review.corrections(truth, proposals).values()), 34)
        prompts = "".join(replica.review.prompt(p, proposals, arm) for p in tasks for arm in replica.study.Arm)
        for text, digest in [
            (replica.render(truth), "a90f3d361de3d2e3b9c2645b2e3c518d48a4a3751e791621ea2acf3b4d10f8c5"),
            (replica.render(proposals), "0d14e6ae2bb6505cc61bb8569f5fcba673c9a251488e0047b238c2f6ba323c22"),
            (prompts, "3465f4faaeca58c913e4a43873ebd3dfa3a72f5797ab9379b0185470e18b7ef4"),
        ]:
            self.assertEqual(hashlib.sha256(text.encode()).hexdigest(), digest)
        jobs = batch.assignments("replica01")
        self.assertEqual([j.name for j in jobs], ["replica01-sol-source", "replica01-sol-kast",
                                                  "replica01-luna-kast", "replica01-luna-source"])
        for job in jobs:
            self.assertEqual(replica.study.Workspace.for_packet(job.name), replica.study.Workspace.KAST)
            self.assertEqual(job.task, replica.review.prompt(tasks[0], proposals, job.arm))
