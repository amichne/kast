"""Offline memory-limit run inside a disposable VM. The profile was created once by trial.py --mode image."""

import argparse
import json
import os
import subprocess
from pathlib import Path

import meter
from evidence import extract
from trial import Trial, digest


class Guest(Trial):
    def __init__(self, base, reference):
        self.home = base / "home"
        self.root = base / "ledger"
        self.counter = base / "count"
        self.store = self.home / ".local/share/kast-workspaces"
        self.env = dict(os.environ)
        if Path(self.env["HOME"]) != self.home or self.env.get("GRADLE_USER_HOME"):
            raise ValueError("run in the disposable guest home")
        self.reference = reference.read_bytes()
        events = list(
            map(json.loads, (base / "data/events.jsonl").read_text().splitlines())
        )
        if events[-1] != {"name": "image", "path": str(base)} or self.counter.exists():
            raise ValueError("a clean copy at the original absolute path is required")
        (base / "data").rename(base / "staged")
        self.meter = meter.Meter(base / "data")
        self.import_minutes = 1
        for event in events:
            if event["name"] == "import-window":
                self.import_minutes = event["minutes"]
                self.meter.record(**event)
            if event["name"] in (
                "source",
                "default-jdk",
                "local-jars",
                "local-host",
                "local-idle",
                "image",
            ):
                self.meter.record(**event)
        info = meter.counters(Path("/proc/meminfo"))
        self.meter.record(
            "guest",
            total_kib=info["MemTotal"],
            swap_kib=info["SwapTotal"],
            reference=digest(self.reference),
        )

    def extents(self):
        # Independent sets. Set-shared bytes may appear on multiple lines.
        rows = {}
        gradle = self.store / "shared/gradle"
        for label, directory in (
            ("sdk", self.store / "shared/jdks"),
            ("runtime", self.store / "runtimes"),
            ("snapshot", gradle / "kast-read-only"),
            ("writable", gradle / "caches/modules-2"),
            ("workspaces", self.store / "containers"),
        ):
            if directory.is_dir():
                text = subprocess.check_output(
                    ["btrfs", "filesystem", "du", "--raw", directory], text=True
                )
                values = map(int, text.splitlines()[-1].split()[:3])
                rows[label] = dict(
                    zip(("total", "exclusive", "shared"), values, strict=True)
                )
        self.meter.record("btrfs", usage=rows)

    def exercise(self):
        self.build("build-alone")
        self.build("build-repeated")
        self.observe("without-kast")
        ready = self.run("cold", "kast", "workspace", "wait")
        if json.loads(ready.splitlines()[-1])["preparation"]["type"] != "ready":
            raise RuntimeError("guest workspace not ready")
        self.callers("first")
        self.observe("ready")
        self.meter.idle([self.import_minutes + 1])
        self.observe("idle-end")
        for i in range(5):
            self.callers(f"warm-{i}")
        self.edit()
        self.affected("edit", self.reference)
        self.observe("source-only")
        self.build("alongside", paired=True)
        self.observe("build-verified")
        self.run("stop-before-reuse", "kast", "stop")
        self.affected("restart", self.reference)
        self.observe("after-restart")
        self.finish_build()
        if " btrfs " in Path("/proc/mounts").read_text():
            os.sync()
            self.extents()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("reference", type=Path)
    parser.add_argument("--group", type=Path, default=meter.CG)
    args = parser.parse_args()
    meter.CG = args.group
    guest = Guest(args.directory, args.reference)
    try:
        guest.exercise()
    finally:
        guest.meter.record(
            "limits",
            memory_events=meter.counters(meter.CG / "memory.events"),
            memory_peak=int((meter.CG / "memory.peak").read_text()),
            vm={
                k: v
                for k, v in meter.counters(Path("/proc/vmstat")).items()
                if k in ("oom_kill", "pswpin", "pswpout")
            },
        )
        extract(args.directory)


if __name__ == "__main__":
    main()
