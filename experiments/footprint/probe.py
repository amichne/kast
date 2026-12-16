"""Separate diagnostic trials. Attaching and forcing GC perturbs the measured processes."""

import re
import subprocess
import time
from pathlib import Path

from meter import snapshot


def jcmd(pid, *args):
    return subprocess.check_output(["jcmd", str(pid), *args], timeout=30, text=True)


def watches(pid):
    result = 0
    for fd in Path(f"/proc/{pid}/fdinfo").glob("*"):
        try:
            result += fd.read_text().count("inotify wd:")
        except FileNotFoundError:
            continue
    return result


def code_usage(text):
    # Some JVMs print one line per code heap followed by the same figures summed into CodeCache.
    summary = re.search(r"^CodeCache: .*?\bused=(\d+)Kb", text, re.MULTILINE)
    if summary:
        return int(summary[1])
    heaps = re.findall(r"^CodeHeap .*?\bused=(\d+)Kb", text, re.MULTILINE)
    if not heaps:
        raise ValueError("unrecognized code cache report")
    return sum(map(int, heaps))


def heap_usage(text, counters):
    """G1 exposes the whole heap. Parallel and Serial print separate young and old generation rows."""
    fields = re.findall(r"(reserved|committed|used) (\d+)K", text)
    if any(k == "reserved" for k, _ in fields):
        return fields
    generations = re.findall(
        r"^(?:PSYoungGen|ParOldGen|DefNew|Tenured)\s+total \d+K, used (\d+)K",
        text,
        re.MULTILINE,
    )
    if len(generations) != 2:
        raise ValueError("unrecognized generation layout")
    fields = [("used", str(sum(map(int, generations))))]
    for metric, name in (("maxCapacity", "reserved"), ("capacity", "committed")):
        values = re.findall(
            rf"^sun\.gc\.generation\.\d+\.{metric}=(\d+)$", counters, re.MULTILINE
        )
        if len(values) == 2:
            fields.append((name, str(sum(map(int, values)) // 1024)))
    return fields


def memory(meter, name):
    for p in snapshot()["processes"]:
        if p["role"] not in ("host", "coordinator", "gradle", "kotlin"):
            continue
        pid = p["pid"]
        try:
            heap = jcmd(pid, "GC.heap_info")
            native = jcmd(pid, "VM.native_memory", "summary")
            counts = jcmd(pid, "PerfCounter.print")
            code = jcmd(pid, "Compiler.codecache")
            meta = jcmd(pid, "VM.metaspace", "basic", "scale=KB")
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            if p["role"] in ("host", "coordinator"):
                raise
            meter.record(
                "diagnostic-unavailable",
                phase=name,
                role=p["role"],
                error=type(error).__name__,
            )
            continue
        meter.record(
            name,
            role=p["role"],
            process=p,
            heap=heap_usage(heap, counts),
            metaspace=re.findall(
                r"(reserved|committed|used) (\d+)K",
                next(
                    line for line in meta.splitlines() if line.startswith("Metaspace ")
                ),
            ),
            native=re.findall(
                r"^[- ]*(.+?) \(reserved=(\d+)KB, committed=(\d+)KB",
                native,
                re.MULTILINE,
            ),
            code_kib=code_usage(code),
            code_format="single-total",
            segments_kib=re.findall(
                r"size=(\d+)Kb used=(\d+)Kb max_used=(\d+)Kb free=(\d+)Kb", code
            ),
            gc=re.findall(r"sun.gc.collector.(\d+).(invocations|time)=(\d+)", counts),
            collectors=re.findall(
                r'^sun\.gc\.collector\.(\d+)\.name="([^"]+)"', counts, re.MULTILINE
            ),
            ticks_per_second=int(
                re.search(r"sun\.os\.hrt\.frequency=(\d+)", counts)[1]
            ),
            watches=watches(pid),
        )


def histogram(text):
    prefixes = (
        ("com.intellij.psi.", "platform_psi"),
        ("org.jetbrains.kotlin.psi.", "kotlin_psi"),
        ("org.jetbrains.kotlin.analysis.", "kotlin_analysis"),
        ("org.jetbrains.kotlin.fir.", "kotlin_fir"),
        ("com.intellij.util.indexing.", "platform_indexing"),
        ("io.github.amichne.kast.", "kast"),
    )
    result = {}
    for _, count, size, name in re.findall(
        r"^\s*(\d+):\s+(\d+)\s+(\d+)\s+(\S+)", text, re.MULTILINE
    ):
        group = next(
            (label for prefix, label in prefixes if name.startswith(prefix)), "other"
        )
        for category in (group, "total"):
            bucket = result.setdefault(category, {"instances": 0, "shallow_bytes": 0})
            bucket["instances"] += int(count)
            bucket["shallow_bytes"] += int(size)
    if not result:
        raise ValueError("no histogram")
    return result


def collect(trial, phase):
    for row in snapshot()["processes"]:
        if row["role"] in ("host", "coordinator"):
            start = time.monotonic()
            jcmd(row["pid"], "GC.run")
            trial.meter.record(
                "forced",
                phase=phase,
                role=row["role"],
                elapsed=time.monotonic() - start,
            )
            if row["role"] == "host" or phase.startswith("released-"):
                classes = histogram(jcmd(row["pid"], "GC.class_histogram", "-all"))
                trial.meter.record(
                    "histogram", phase=phase, role=row["role"], classes=classes
                )
    memory(trial.meter, phase)


def probe(trial):
    memory(trial.meter, "pre")
    trial.wait_for_import_idle()
    memory(trial.meter, "post")
    trial.callers("resume")
    trial.callers("repeated")
    from maps import details

    trial.meter.record(
        "maps",
        items=[
            details(p["pid"])
            for p in snapshot()["processes"]
            if p["role"] in ("host", "watcher", "coordinator")
        ],
    )
    collect(trial, "live")
    if trial.args.trim_native:
        for proc in snapshot()["processes"]:
            if proc["role"] in ("host", "coordinator"):
                previous = time.monotonic()
                answer = jcmd(proc["pid"], "System.trim_native_heap")
                elapsed = time.monotonic() - previous
                if "RSS" not in answer:
                    raise ValueError("native trimming unavailable")
                (after,) = [
                    p
                    for p in snapshot()["processes"]
                    if (p["pid"], p["start"]) == (proc["pid"], proc["start"])
                ]
                trial.meter.record(
                    "native-trim",
                    role=proc["role"],
                    before=proc,
                    after=after,
                    elapsed=elapsed,
                )
    trial.callers("after-gc")
    if trial.args.mode == "retention":
        trial.edit()
        reference = trial.affected("first-edit")
        for batch in range(1, 21):
            for edit in range(5):
                trial.edit(5 * batch + edit)
                trial.affected(f"changed-{batch}-{edit}", reference)
            trial.revert()
            for query in range(20):
                trial.callers(f"query-{batch}-{query}")
            if batch in (1, 5, 10, 20):
                collect(trial, f"live-{batch}")
                trial.disk(f"storage-{batch}")
    trial.observe("reused")
    trial.run("shutdown", "kast", "stop")
    trial.observe("stopped")


def lifecycle(trial):
    """Look for accumulation in the coordinator, workspace store and children of successive Hosts."""
    trial.edit()
    reference = trial.affected("initial-edit")
    trial.run("initial-stop", "kast", "stop")
    trial.observe("initial-release")
    memory(trial.meter, "unforced-0")
    collect(trial, "released-0")
    trial.disk("cycle-disk-0")
    for i in range(1, 11):
        trial.edit(i + 2)
        trial.affected(f"restart-{i}", reference)
        trial.observe(f"cycle-open-{i}")
        trial.revert()
        trial.callers(f"revert-{i}")
        trial.run(f"cycle-stop-{i}" if i < 10 else "shutdown", "kast", "stop")
        trial.observe(f"cycle-closed-{i}" if i < 10 else "stopped")
        if i in (1, 5, 10):
            memory(trial.meter, f"unforced-{i}")
            collect(trial, f"released-{i}")
            trial.disk(f"cycle-disk-{i}")
