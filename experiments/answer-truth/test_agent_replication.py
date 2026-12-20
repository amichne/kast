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
            for change in ({"odd": footer}, {"odd": logs["even"]}, {"all": "".join(rows)},
                           {"even": rows[3].replace("0002", "0000") + footer}):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    replica.collect(root, targets, logs | change)
