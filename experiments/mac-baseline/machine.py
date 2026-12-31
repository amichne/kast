"""Commands, timers and memory samples of one machine. Kast alone runs with the baseline home as HOME."""

from __future__ import annotations

import os
import platform
import re
import shutil
import subprocess
import threading
import time
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from dataclasses import dataclass, field
from pathlib import Path
from types import TracebackType


class ExperimentError(Exception):
    """The experiment stopped. The first word names the reason."""


@dataclass(frozen=True)
class Finished:
    status: int
    stdout: str
    stderr: str


def tool(name: str) -> str:
    found = shutil.which(name)
    if found is None:
        raise ExperimentError(f"MISSING_TOOL: {name} is not on PATH")
    return found


def attempt(command: Sequence[str], cwd: Path, environment: Mapping[str, str] | None = None) -> Finished:
    """Run a command whose failure is a possible observation."""
    print(f"$ {' '.join(command)}", flush=True)
    done = subprocess.run(
        list(command), cwd=cwd, env=None if environment is None else dict(environment),
        stdin=subprocess.DEVNULL, capture_output=True, text=True, check=False,
    )
    return Finished(done.returncode, done.stdout, done.stderr)


def run(command: Sequence[str], cwd: Path, environment: Mapping[str, str] | None = None) -> str:
    done = attempt(command, cwd, environment)
    if done.status != 0:
        raise ExperimentError(
            f"COMMAND_FAILED: `{' '.join(command[:4])}` ended with {done.status}\n{done.stdout[-3000:]}\n{done.stderr[-3000:]}"
        )
    return done.stdout


def pipe(first: Sequence[str], second: Sequence[str]) -> None:
    """Run `first | second` and require success of both."""
    print(f"$ {' '.join(first[:6])} ... | {' '.join(second)}", flush=True)
    environment = {**os.environ, "COPYFILE_DISABLE": "1"}  # bsdtar on a Mac otherwise adds ._ files
    with subprocess.Popen(list(first), stdout=subprocess.PIPE, env=environment) as source:
        sink = subprocess.run(list(second), stdin=source.stdout, env=environment, check=False)
        if source.stdout is not None:
            source.stdout.close()
        status = source.wait()
    if status != 0 or sink.returncode != 0:
        raise ExperimentError(f"PIPE_FAILED: {first[0]} ended with {status}, {second[0]} with {sink.returncode}")


@dataclass
class Clock:
    """Seconds of each named phase, in the order in which they ran."""

    phases: dict[str, float] = field(default_factory=lambda: dict[str, float]())

    @contextmanager
    def phase(self, name: str) -> Iterator[None]:
        start = time.monotonic()
        try:
            yield
        finally:
            self.phases[name] = round(time.monotonic() - start, 1)
            print(f"mac-baseline phase={name} seconds={self.phases[name]}", flush=True)


class MemorySampler:
    """The peak resident memory of the processes that name the baseline home, and the peak swap on a Mac.

    The sum counts a page that two processes share twice, so it is an upper bound.
    """

    def __init__(self, home: Path) -> None:
        self.peak_resident_kib = 0
        self.peak_swap_mib = 0.0
        self.largest: dict[str, int] = {}
        self._home = str(home)
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._sample, daemon=True)

    def __enter__(self) -> MemorySampler:
        self._thread.start()
        return self

    def __exit__(self, kind: type[BaseException] | None, value: BaseException | None, trace: TracebackType | None) -> None:
        self._stop.set()
        self._thread.join()

    def _sample(self) -> None:
        while not self._stop.wait(2):
            listing = subprocess.run(("ps", "-axo", "rss=,command="), capture_output=True, text=True, check=False).stdout
            total = 0
            for line in listing.splitlines():
                resident, _, command = line.strip().partition(" ")
                if self._home not in command or not resident.isdigit():
                    continue
                total += int(resident)
                kind = "gradle-daemon" if "GradleDaemon" in command else Path(command.split(" ")[0]).name
                self.largest[kind] = max(self.largest.get(kind, 0), int(resident))
            self.peak_resident_kib = max(self.peak_resident_kib, total)
            if platform.system() == "Darwin":
                usage = subprocess.run(("sysctl", "-n", "vm.swapusage"), capture_output=True, text=True, check=False).stdout
                used = re.search(r"used = ([0-9.]+)M", usage)
                if used is not None:
                    self.peak_swap_mib = max(self.peak_swap_mib, float(used.group(1)))


def describe(home: Path) -> dict[str, object]:
    memory = os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES")
    return {
        "system": platform.system(),
        "release": platform.release(),
        "macos": platform.mac_ver()[0],
        "architecture": platform.machine(),
        "cpus": os.cpu_count(),
        "memoryBytes": memory,
        "freeDiskBytes": shutil.disk_usage(home.parent).free,
        "runnerImage": os.environ.get("ImageVersion", "local"),
    }
