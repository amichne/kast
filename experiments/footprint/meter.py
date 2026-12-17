"""Linux process-tree sampler for an isolated trial. No command lines or environment in results."""

from __future__ import annotations

import ctypes
import gzip
import json
import os
import resource
import select
import subprocess
import tempfile
import time
from contextlib import ExitStack
from pathlib import Path

CG = Path("/sys/fs/cgroup")
HZ = os.sysconf("SC_CLK_TCK")


def counters(path):
    return {
        k.rstrip(":"): int(v)
        for k, v, *_ in map(str.split, path.read_text().splitlines())
    }


def cgroup():
    stat = counters(CG / "memory.stat")
    cpu = counters(CG / "cpu.stat")
    return dict(
        current=int((CG / "memory.current").read_text()),
        cpu_us=cpu["usage_usec"],
        throttled_us=cpu.get("throttled_usec", 0),
        memory_events=counters(CG / "memory.events"),
        **{
            k: stat[k]
            for k in (
                "anon",
                "file",
                "inactive_file",
                "file_dirty",
                "kernel",
                "shmem",
                "slab_reclaimable",
                "workingset_refault_file",
                "pgmajfault",
            )
            if k in stat
        },
    )


def role(args):
    for token, label in (
        (b"kast-headless", "host"),
        (b"GradleDaemon", "gradle"),
        (b"KotlinCompileDaemon", "kotlin"),
        (b"GradleWorkerMain", "worker"),
        (b"--internal-entrypoint=daemon", "coordinator"),
        (b"GradleWrapperMain", "wrapper"),
        (b"gradle-wrapper.jar", "wrapper"),
        (b"fsnotifier", "watcher"),
        (b"KastControlMain", "cli"),
        (b"kast-recipe", "recipe"),
    ):
        if token in args:
            return label
    return "control" if args.partition(b"\0")[0].endswith(b"kast") else "other"


def descendants():
    # PR_SET_CHILD_SUBREAPER keeps detached daemons in this trial, even across setsid and double fork.
    children = {}
    for proc in Path("/proc").glob("[0-9]*"):
        try:
            parent = int((proc / "stat").read_text().rsplit(")", 1)[1].split()[1])
            children.setdefault(parent, []).append(int(proc.name))
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
    pending = [os.getpid()]
    while pending:
        for child in children.get(pending.pop(), ()):
            pending.append(child)
            yield child


def snapshot():
    rows = []
    for pid in descendants():
        proc = Path(f"/proc/{pid}")
        try:
            stat = (proc / "stat").read_text().rsplit(")", 1)[1].split()
            if stat[0] == "Z":
                continue
            mem = {}
            for line in (proc / "smaps_rollup").read_text().splitlines()[1:]:
                key, value, *_ = line.split()
                mem[key.rstrip(":")] = int(value)
            io = counters(proc / "io")
            rows.append(
                {
                    "pid": pid,
                    "parent": int(stat[1]),
                    "start": int(stat[19]),
                    "role": role((proc / "cmdline").read_bytes()),
                    "threads": int(stat[17]),
                    "ticks": int(stat[11]) + int(stat[12]),
                    "child_ticks": int(stat[13]) + int(stat[14]),
                    "faults": int(stat[9]),
                    "child_faults": int(stat[10]),
                    "read": io["read_bytes"],
                    "write": io["write_bytes"],
                    "pss": mem["Pss"],
                    "anon": mem["Pss_Anon"],
                    "shmem": mem.get("Pss_Shmem", 0),
                    "lazy_free": mem.get("LazyFree", 0),
                    "file": mem["Pss_File"],
                    "private": mem["Private_Clean"] + mem["Private_Dirty"],
                    "shared_clean": mem["Shared_Clean"],
                    "swap": mem["SwapPss"],
                }
            )
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
    return {"t": time.monotonic(), "processes": rows, "group": cgroup()}


def boundary():
    # Call only at command boundaries, after Popen has waited for every foreground command.
    # Reap exited detached descendants adopted by this dedicated runner. Waited CPU and major
    # faults roll up to the living parent. Linux /proc/pid/io already includes its waited children.
    while True:
        try:
            if os.waitpid(-1, os.WNOHANG)[0] == 0:
                break
        except ChildProcessError:
            break
    sample = snapshot()
    done = resource.getrusage(resource.RUSAGE_CHILDREN)
    rows = sample["processes"]
    sample["accounted"] = {
        "cpu_seconds": done.ru_utime
        + done.ru_stime
        + sum(p["ticks"] + p["child_ticks"] for p in rows) / HZ,
        "read": done.ru_inblock * 512 + sum(p["read"] for p in rows),
        "write": done.ru_oublock * 512 + sum(p["write"] for p in rows),
        "faults": done.ru_majflt + sum(p["faults"] + p["child_faults"] for p in rows),
    }
    return sample


def totals(sample):
    return {
        k: sum(p[k] for p in sample["processes"])
        for k in ("pss", "anon", "file", "private", "threads")
    }


def summarize(samples):
    previous = {}
    delta = {"ticks": 0, "read": 0, "write": 0, "faults": 0}
    for index, sample in enumerate(samples):
        for row in sample["processes"]:
            key = row["pid"], row["start"]
            for name in delta:
                delta[name] += row[name] - previous.get(
                    key, row if not index else {}
                ).get(name, 0)
            previous[key] = row
    peak = max(samples, key=lambda sample: totals(sample)["pss"])
    return dict(
        peak=totals(peak),
        end=totals(samples[-1]),
        count=len(samples),
        max_processes=max(len(s["processes"]) for s in samples),
        max_threads=max(totals(s)["threads"] for s in samples),
        group_peak=max(s["group"]["current"] for s in samples),
        cpu_seconds=delta.pop("ticks") / HZ,
        **delta,
    )


def subreaper():
    if ctypes.CDLL(None).prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
        raise OSError("cannot become a child subreaper")


def await_exit(timeout=30):
    """Reap adopted descendants after a trial uninstall, including in containers without a reaping init."""
    deadline = time.monotonic() + timeout
    while True:
        try:
            if os.waitpid(-1, os.WNOHANG)[0]:
                continue
        except ChildProcessError:
            return
        if time.monotonic() >= deadline:
            raise TimeoutError("trial processes remain after uninstall")
        time.sleep(0.1)


class Meter:
    def __init__(self, output):
        subreaper()
        self.output = output
        output.mkdir(parents=True)
        self.record(
            "machine",
            hz=HZ,
            clock="pidfd",
            kernel=os.uname().release,
            architecture=os.uname().machine,
            started_utc=time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            affinity=sorted(os.sched_getaffinity(0)),
            cpu=(CG / "cpu.max").read_text().strip(),
            memory=(CG / "memory.max").read_text().strip(),
        )

    def record(self, name, **data):
        with (self.output / "events.jsonl").open("a") as stream:
            print(
                json.dumps(dict(name=name, **data), separators=(",", ":")), file=stream
            )
        print(name, data.get("seconds", ""), flush=True)

    def finish(self, name, samples, seconds, **fields):
        start = samples[0]["accounted"]
        end = samples[-1]["accounted"]
        fields["accounted"] = {k: round(end[k] - start[k], 6) for k in start}
        with gzip.open(self.output / "samples.jsonl.gz", "at") as stream:
            for sample in samples:
                print(
                    json.dumps(dict(name=name, **sample), separators=(",", ":")),
                    file=stream,
                )
        self.record(name, seconds=round(seconds, 3), **summarize(samples), **fields)

    def run(self, name, command, cwd, env, alongside=None):
        samples = [boundary()]
        with tempfile.TemporaryFile() as out, tempfile.TemporaryFile() as err:
            started = time.monotonic()
            commands = [(command, env, out)] + (
                [(alongside[0], alongside[1], err)] if alongside else []
            )
            processes = [
                subprocess.Popen(cmd, cwd=cwd, env=settings, stdout=dest, stderr=err)
                for cmd, settings, dest in commands
            ]
            ends = {}
            # Poll kernel process descriptors so short queries are not rounded up to a Popen
            # timeout, and a slower background build never masks the foreground completion.
            with ExitStack() as handles:
                poll = select.poll()
                active = {}
                for process in processes:
                    fd = os.pidfd_open(process.pid)
                    handles.callback(os.close, fd)
                    active[fd] = process
                    poll.register(fd, select.POLLIN)
                while active:
                    for fd, _ in poll.poll(25 if len(samples) == 1 else 150):
                        process = active.pop(fd)
                        poll.unregister(fd)
                        process.wait()
                        ends[process] = round(time.monotonic() - started, 3)
                    samples.append(snapshot() if active else boundary())
                    if active and len(samples) % 200 == 0:
                        current = samples[-1]
                        print(
                            name,
                            "running",
                            round(current["t"] - started),
                            "s",
                            totals(current)["pss"] // 1024,
                            "MiB PSS",
                            sorted(p["role"] for p in current["processes"]),
                            flush=True,
                        )
            self.finish(
                name,
                samples,
                max(ends.values()),
                exits=[p.returncode for p in processes],
                durations=[ends[p] for p in processes],
            )
            out.seek(0)
            if any(p.returncode for p in processes):
                err.seek(0)
                raise RuntimeError(name, out.read()[-1000:], err.read()[-1500:])
            return out.read()

    def idle(self, minutes, label="idle", observe=None):
        started = time.monotonic()
        samples = [boundary()]
        if observe:
            observe(0)
        for minute in minutes:
            while (left := started + minute * 60 - time.monotonic()) > 0:
                time.sleep(min(10, left))
                if time.monotonic() < started + minute * 60:
                    samples.append(snapshot())
            samples.append(boundary())
            self.finish(
                f"{label}-{minute}",
                samples,
                samples[-1]["t"] - samples[0]["t"],
                elapsed=round(samples[-1]["t"] - started, 3),
            )
            samples = samples[-1:]
            if observe:
                observe(minute)
