"""Attribute idle CPU and sampled allocation using JDK Flight Recorder in diagnostic runs only."""

import json
import subprocess
import tempfile
from collections import Counter
from datetime import datetime
from pathlib import Path

from meter import snapshot
from probe import jcmd

EVENTS = (
    "jdk.ExecutionSample",
    "jdk.ObjectAllocationSample",
    "jdk.DirectBufferStatistics",
    "jdk.ThreadAllocationStatistics",
)
OWNERS = ("io.github.amichne.kast.", "com.intellij.", "org.jetbrains.", "org.gradle.")


def methods(values):
    for frame in (values.get("stackTrace") or {}).get("frames", []):
        method = frame["method"]
        yield method["type"]["name"].replace("/", ".") + "." + method["name"]


def aggregate(events):
    samples = Counter()
    allocations = Counter()
    later_allocations = Counter()
    observed = set()
    cumulative = {}
    start = end = None
    buffers = []
    for item in events:
        name = item["type"]
        values = item["values"]
        if name == "jdk.ThreadAllocationStatistics":
            thread = (values.get("thread") or {}).get("javaThreadId")
            if thread is None:
                continue
            current = values["allocated"]
            time = datetime.fromisoformat(values["startTime"])
            start = min(start, time) if start else time
            end = max(end, time) if end else time
            first, last = cumulative.get(thread, (current, current))
            cumulative[thread] = min(first, current), max(last, current)
            continue
        if name == "jdk.DirectBufferStatistics":
            buffers.append(
                {k: values[k] for k in ("count", "totalCapacity", "memoryUsed")}
            )
            continue
        stack = list(methods(values))
        # The closest application/platform frame gives a better attribution than a collection or a JVM intrinsic.
        site = next(
            (m for m in stack if m.startswith(OWNERS)), stack[0] if stack else "unknown"
        )
        if name == "jdk.ExecutionSample":
            samples[site] += 1
        elif name == "jdk.ObjectAllocationSample":
            allocations[site] += values["weight"]
            # The first sample from a thread can carry allocation from before JFR started.
            thread = (values.get("eventThread") or {}).get("javaThreadId")
            if thread is not None:
                if thread in observed:
                    later_allocations[site] += values["weight"]
                observed.add(thread)
    return {
        "execution_samples": samples,
        "allocation_sample_weight": allocations,
        "later_sample_weight": later_allocations,
        "observed_thread_bytes": sum(
            last - first for first, last in cumulative.values()
        ),
        "observed_thread_seconds": (end - start).total_seconds() if start else None,
        "direct": buffers,
    }


def profile(trial):
    trial.wait_for_import_idle()
    processes = {
        p["role"]: p["pid"]
        for p in snapshot()["processes"]
        if p["role"] in ("host", "coordinator", "gradle")
    }
    with tempfile.TemporaryDirectory() as temp:
        for pid in processes.values():
            jcmd(
                pid,
                "JFR.start",
                "name=kastIdle",
                "settings=profile",
                "jdk.ThreadAllocationStatistics#period=5s",
            )
        trial.meter.idle([1.5], label="recording")
        for role, pid in processes.items():
            path = Path(temp) / (role + ".jfr")
            jcmd(pid, "JFR.stop", "name=kastIdle", f"filename={path}")
        for role in processes:
            events = json.loads(
                subprocess.check_output(
                    [
                        "jfr",
                        "print",
                        "--events",
                        ",".join(EVENTS),
                        "--json",
                        "--stack-depth",
                        "20",
                        Path(temp) / (role + ".jfr"),
                    ]
                )
            )["recording"]["events"]
            # Record only class and method aggregates. Recordings also contain environment and runtime details.
            trial.meter.record("profile", role=role, **aggregate(events))
    trial.callers("after-profile")
    trial.run("shutdown", "kast", "stop")
    trial.observe("stopped")
