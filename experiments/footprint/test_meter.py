import gzip
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

import meter
from maps import mapping
from meter import Meter, role, summarize

# The meter reads a cgroup v2 directory. These tests check the procfs and rusage accounting, so
# they read a fixed cgroup v2 directory and not the host's, whose version and limits vary.
CGROUP_FILES = {
    "cpu.max": "max 100000\n",
    "memory.max": "max\n",
    "memory.current": "1000\n",
    "memory.stat": "anon 600\nfile 400\n",
    "cpu.stat": "usage_usec 10\nthrottled_usec 0\n",
    "memory.events": "low 0\nhigh 0\nmax 0\noom 0\noom_kill 0\n",
}


class MeterTest(unittest.TestCase):
    def setUp(self):
        group = tempfile.TemporaryDirectory()
        self.addCleanup(group.cleanup)
        for name, text in CGROUP_FILES.items():
            (Path(group.name) / name).write_text(text)
        self.addCleanup(setattr, meter, "CG", meter.CG)
        meter.CG = Path(group.name)
    def test_peak_is_simultaneous_and_cpu_handles_exits_and_pid_reuse(self):
        def process(pid, start, pss, read):
            return {
                "pid": pid,
                "start": start,
                "pss": pss,
                "private": pss,
                "anon": pss,
                "file": 0,
                "ticks": 0,
                "threads": 1,
                "read": read,
                "write": 0,
                "faults": 0,
            }

        def sample(*rows):
            return {"processes": list(rows), "group": {"current": 1000}}

        result = summarize(
            [
                sample(process(1, 30, 100, 50)),
                sample(process(1, 30, 10, 60), process(2, 31, 110, 2)),
                sample(process(1, 33, 70, 1)),
            ]
        )
        self.assertEqual(120, result["peak"]["pss"])
        self.assertEqual(70, result["end"]["pss"])
        self.assertEqual(13, result["read"])

    def test_role_and_mapping(self):
        self.assertEqual(
            "coordinator", role(b"java\0KastControlMain\0--internal-entrypoint=daemon")
        )
        self.assertEqual("host", role(b"idea\0kast-headless"))
        self.assertEqual(
            "gradle", role(b"java\0org.gradle.launcher.daemon.bootstrap.GradleDaemon")
        )
        self.assertEqual("indexes", mapping("/store/state/system/index/key"))
        self.assertEqual("project_jbr", mapping("/shared/jdks/digest/lib/modules"))
        self.assertEqual("jbr", mapping("/host/jbr/lib/modules"))
        self.assertEqual("other_jdk_image", mapping("/opt/java/lib/modules"))
        self.assertEqual("system", mapping("/store/state/system/caches/key"))

    @unittest.skipUnless(sys.platform == "linux", "Linux procfs")
    def test_measure_actual_child_without_recording_payload(self):
        with tempfile.TemporaryDirectory() as tmp:
            meter = Meter(Path(tmp) / "data")
            stdout = meter.run(
                "command", [sys.executable, "-c", "print('private-value')"], tmp, {}
            )
            self.assertEqual(b"private-value\n", stdout)
            events = (meter.output / "events.jsonl").read_text()
            self.assertNotIn("private-value", events)
            event = json.loads(events.splitlines()[-1])
            self.assertEqual([0], event["exits"])
            self.assertGreater(event["accounted"]["cpu_seconds"], 0)

    @unittest.skipUnless(sys.platform == "linux", "Linux procfs")
    def test_detached_grandchild_counted_after_its_parent_exits(self):
        with tempfile.TemporaryDirectory() as tmp:
            meter = Meter(Path(tmp) / "data")
            # The short-lived parent reports the detached child's PID on stdout.
            result = meter.run(
                "fork",
                [
                    sys.executable,
                    "-c",
                    """
import os, time
pid = os.fork()
if pid:
    print(pid)
else:
    os.setsid()
    time.sleep(3)
""",
                ],
                tmp,
                {},
            )
            pid = int(result)
            try:
                with gzip.open(meter.output / "samples.jsonl.gz") as stream:
                    final = list(map(json.loads, stream))[-1]
                (child,) = [p for p in final["processes"] if p["pid"] == pid]
                self.assertEqual(os.getpid(), child["parent"])
                self.assertGreater(child["pss"], 0)
            finally:
                os.waitpid(pid, 0)

    @unittest.skipUnless(sys.platform == "linux", "Linux procfs")
    def test_short_lived_writers_count_once(self):
        with tempfile.TemporaryDirectory() as tmp:
            meter = Meter(Path(tmp) / "data")
            meter.run(
                "write",
                [
                    sys.executable,
                    "-c",
                    """
import os, time
pid = os.fork()
if not pid:
    with open("bytes", "wb") as f:
        f.write(b"0" * 1024**2)
    os._exit(0)
os.waitpid(pid, 0)
time.sleep(0.3)
""",
                ],
                tmp,
                {},
            )
            events = (meter.output / "events.jsonl").read_text().splitlines()
            written = json.loads(events[-1])["accounted"]["write"]
            self.assertGreaterEqual(written, 1024**2)
            self.assertLess(written, 2 * 1024**2)

    def test_storage_counts_inodes_and_distinguishes_copies_from_links(self):
        from storage import inventory

        # Mirror the layout, so one of the two places the linked root after the other in any traversal order.
        for linked, other in (("1", "2"), ("2", "1")):
            with self.subTest(linked=linked), tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                runtimes = base / "home/.local/share/kast-workspaces/runtimes"
                roots = {i: runtimes / i / "host/lib" for i in ("1", "2")}
                for root in roots.values():
                    root.mkdir(parents=True)
                    (root / "abc.jar").write_bytes(b"same")
                os.link(roots[linked] / "abc.jar", roots[other] / "alias.jar")
                (roots[other] / "other.jar").write_bytes(b"diff")
                totals = inventory(base)
                self.assertEqual(3, totals["files"])
                self.assertEqual(12, totals["logical"]["ide_libraries"])
                self.assertEqual(4, totals["matched_across"]["runtimes"])

    def test_storage_counts_no_duplicate_bytes_for_a_hard_link_across_roots(self):
        from storage import inventory

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            runtimes = base / "home/.local/share/kast-workspaces/runtimes"
            roots = [runtimes / i / "host/lib" for i in ("1", "2")]
            for root in roots:
                root.mkdir(parents=True)
            (roots[0] / "abc.jar").write_bytes(b"same")
            os.link(roots[0] / "abc.jar", roots[1] / "abc.jar")
            totals = inventory(base)
            self.assertEqual(1, totals["files"])
            self.assertEqual(4, totals["logical"]["ide_libraries"])
            self.assertEqual(0, totals["matched_across"]["runtimes"])

    def test_gc_class_histogram_is_shallow_size_by_category(self):
        from probe import histogram

        groups = histogram(""" num     #instances         #bytes  class name (module)
    1:          1040          48848  [B (java.base@25)
    2:            56           1344  org.jetbrains.kotlin.fir.FirSession
    3:            10            320  com.intellij.psi.PsiReference
Total           1106          50512""")
        self.assertEqual({"instances": 1106, "shallow_bytes": 50512}, groups["total"])
        self.assertEqual(1344, groups["kotlin_fir"]["shallow_bytes"])
        self.assertEqual(10, groups["platform_psi"]["instances"])

    def test_only_finished_gc_pauses_are_counted(self):
        from report import gc_totals

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "gc-file.log"
            path.write_text("""[0.02s][gc,start ] GC(5) Pause Young (Normal)
[0.03s][gc       ] GC(5) Pause Young (Normal) 45M->11M(128M) 10.550ms
[1.12s][gc       ] GC(6) Concurrent Mark Cycle 83.900ms
[1.17s][gc       ] GC(7) Pause Full (Diagnostic Command) 92M->32M(128M) 45.123ms
[42.98s][gc      ] GC(8) Pause Full (JBR shrinking GC) 92M->32M(64M) 25.000ms
[120.000s][gc,exit] Heap
""")
            stats = gc_totals(path)
            self.assertEqual(3, stats["pauses"])
            self.assertEqual(2, stats["full"])
            self.assertEqual(45.123, stats["diagnostic_ms"])
            self.assertEqual(25.0, stats["shrinking_ms"])
            self.assertAlmostEqual(35.550, stats["excluding_probe_ms"])
            self.assertEqual(1, stats["excluding_probe_per_minute"])

    @unittest.skipUnless(sys.platform == "linux", "Linux procfs")
    def test_paired_commands_keep_both_exit_times(self):
        with tempfile.TemporaryDirectory() as tmp:
            meter = Meter(Path(tmp) / "data")
            command = [sys.executable, "-c", "import time; time.sleep(0.5)"]
            meter.run(
                "alongside",
                command,
                tmp,
                {},
                alongside=([sys.executable, "-c", "pass"], {}),
            )
            events = (meter.output / "events.jsonl").read_text().splitlines()
            row = json.loads(events[-1])
            self.assertEqual([0, 0], row["exits"])
            self.assertGreater(row["durations"][0], row["durations"][1])
            self.assertEqual(row["seconds"], row["durations"][0])

    def test_profile_separates_buffer_bytes_and_sampled_allocation_from_execution(self):
        from flight import aggregate

        trace = {
            "frames": [
                {"method": {"type": {"name": owner}, "name": "sample"}}
                for owner in ("jdk/internal/example", "com/intellij/example")
            ]
        }
        profile = aggregate(
            [
                {
                    "type": "jdk.DirectBufferStatistics",
                    "values": {"totalCapacity": 40, "memoryUsed": 30, "count": 2},
                },
                {"type": "jdk.ExecutionSample", "values": {"stackTrace": trace}},
                {
                    "type": "jdk.ObjectAllocationSample",
                    "values": {"stackTrace": trace, "weight": 47},
                },
            ]
        )
        self.assertEqual(30, profile["direct"][0]["memoryUsed"])
        self.assertEqual(1, profile["execution_samples"]["com.intellij.example.sample"])
        self.assertEqual(
            47, profile["allocation_sample_weight"]["com.intellij.example.sample"]
        )

    def test_recording_uses_allocation_deltas_and_keeps_first_samples_separate(self):
        from flight import aggregate

        events = []
        for thread_id, second, counter in [(1, 0, 1024), (2, 0, 512), (1, 5, 1173)]:
            thread = {"javaThreadId": thread_id}
            events.extend(
                [
                    {
                        "type": "jdk.ThreadAllocationStatistics",
                        "values": {
                            "startTime": f"2026-01-01T00:00:0{second}Z",
                            "thread": thread,
                            "allocated": counter,
                        },
                    },
                    {
                        "type": "jdk.ObjectAllocationSample",
                        "values": {
                            "eventThread": thread,
                            "weight": 8,
                        },
                    },
                ]
            )
        profile = aggregate(events)
        self.assertEqual(149, profile["observed_thread_bytes"])
        self.assertEqual(5.0, profile["observed_thread_seconds"])
        self.assertEqual(24, profile["allocation_sample_weight"]["unknown"])
        self.assertEqual(8, profile["later_sample_weight"]["unknown"])

    def test_rotated_log_preserves_import_count_and_order(self):
        from evidence import idea_log

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            for number in (1, 2, 10):
                (path / f"idea.{number}.log").write_text(f"import {number}\n")
            active = path / "idea.log"
            active.write_text("read\n")
            self.assertEqual("import 10\nimport 2\nimport 1\nread\n", idea_log(active))

    def test_resident_cost_counts_a_stopped_host_only_while_resident(self):
        from report import resident_cost

        samples = [
            {"t": 0, "processes": [{"pss": 1024}, {"pss": 2048}]},
            {"t": 3, "processes": [{"pss": 1024}, {"pss": 2048}]},
            {"t": 4, "processes": [{"pss": 1024}]},
            {"t": 8, "processes": [{"pss": 1024}]},
        ]
        self.assertEqual(15, resident_cost(samples))

    def test_role_cpu_tracks_only_consecutive_live_processes(self):
        from report import matched_ticks

        def row(start, ticks):
            return {"pid": 42, "start": start, "ticks": ticks}

        self.assertEqual(
            7,
            matched_ticks(
                [
                    [row(3, 400)],
                    [row(3, 405)],
                    [row(8, 23)],
                    [row(8, 25)],
                    [],
                    [row(8, 72)],
                ]
            ),
        )

    def test_query_series_keeps_cold_edits_separate_and_uses_nearest_rank(self):
        from report import series_summary

        def row(stage, seconds):
            return {
                "trial": "test",
                "stage": stage,
                "seconds": seconds,
                "peak_mib": 10,
                "cpu_s": 1,
                "written_mib": None,
            }

        rows = [row(f"edit-1-{i}", i) for i in range(1, 21)]
        rows += [row("edit", 999), row("first", 400), row("warm-0", 3)]
        edits, warm = series_summary(rows)
        self.assertEqual(
            (20, 10.5, 19), (edits["commands"], edits["seconds"], edits["p95_seconds"])
        )
        self.assertIsNone(edits["written_mib"])
        self.assertEqual("warm", warm["stage"])
        self.assertEqual(3, warm["p95_seconds"])

    def test_thread_delta_uses_start_time_and_preserves_scheduled_wakeups(self):
        from threads import thread_delta

        rows = thread_delta(
            {("8", 4): ("worker", {"ticks": 8}), ("9", 3): ("worker", {"ticks": 1})},
            {
                ("8", 6): ("worker", {"ticks": 2}),
                ("9", 3): ("worker", {"ticks": 3, "voluntary_ctxt_switches": 4}),
            },
        )
        self.assertEqual(4, rows["ticks"]["worker"])
        self.assertEqual(4, rows["voluntary_ctxt_switches"]["worker"])

    def test_parallel_gc_and_g1_readings_count_the_whole_heap(self):
        from probe import heap_usage

        generations = "PSYoungGen      total 8000K, used 7000K\nParOldGen    total 4000K, used 3000K"
        counters = (
            "sun.gc.generation.0.capacity=10240000\nsun.gc.generation.1.capacity=4096000\n"
            "sun.gc.generation.0.maxCapacity=20480000\nsun.gc.generation.1.maxCapacity=8192000\n"
        )
        expected = {"used": "10000", "committed": "14000", "reserved": "28000"}
        self.assertEqual(expected, dict(heap_usage(generations, counters)))
        g1 = "garbage-first heap total reserved 28000K, committed 14000K, used 10000K"
        self.assertEqual(expected, dict(heap_usage(g1, "")))
        with self.assertRaises(ValueError):
            heap_usage(generations.splitlines()[0], counters)

    def test_code_cache_sums_only_once_even_when_total_is_printed(self):
        from probe import code_usage
        from report import code_mib

        heaps = "CodeHeap 'a': size=88Kb used=7Kb max_used=9Kb\nCodeHeap 'b': size=10Kb used=5Kb max_used=8Kb\n"
        summary = "CodeCache: size=98Kb, used=12Kb, max_used=17Kb\n"
        self.assertEqual(12, code_usage(heaps))
        self.assertEqual(12, code_usage(summary))
        self.assertEqual(12, code_usage(heaps + summary))
        self.assertEqual(
            1,
            code_mib(
                {"segments_kib": [["4096", "1024", "2048", "3072"]], "code_kib": 2048}
            ),
        )
        self.assertIsNone(code_mib({"code_kib": 2048}))

    def test_compiler_log_keeps_shutdown_evidence_without_arguments(self):
        from evidence import kotlin_lifecycle

        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "compiler.log"
            path.write_text(
                "2026-12-16 01:02:03.456 [compiler] INFO: No more clients left\n"
                "2026-12-16 01:02:04.467 [compiler] INFO: Shutdown complete\n"
                "2026-12-16 01:02:04.470 [compiler] INFO: private\n"
            )
            events = kotlin_lifecycle(path)
            self.assertEqual(["2026-12-16 01:02:03.456"], events["no_clients"])
            self.assertEqual(["2026-12-16 01:02:04.467"], events["shutdown"])
            self.assertNotIn("private", json.dumps(events))
