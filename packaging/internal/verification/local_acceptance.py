"""Run one installed acceptance part on a local single-target candidate against the pinned baseline.

Contributor-only. Build the candidate with `mise run local-product build --output DIR`, then:

    mise run local-acceptance --part fresh|upgrade --candidate DIR

The baseline is the one `config/ci/acceptance-baseline.json` pins. It is downloaded once from its
producing run into `build/local-acceptance/baseline/`, or read from a retained copy given with
`--baseline`. Either way, its CI provenance, its recorded platform build and the pinned private
interpreter are admitted exactly as CI admits them. The part then runs the same cases as CI in a
disposable HOME. The Host reuses the caller's Gradle user home, because a fresh one lacks the
wrapper distribution.

The result is a local single-target observation. It is never CI qualification, and no release
reader admits it.
"""

from __future__ import annotations

import argparse
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [
        str(Path(__file__).resolve().parents[1] / family)
        for family in ("bootstrap", "composition", "installation", "product", "runtime")
    ] + [
        str(Path(__file__).resolve().parents[2]),
        str(Path(__file__).resolve().parents[3] / ".github/scripts/ci"),
    ]

import acceptance_inputs as inputs

import product_acceptance as acceptance
import product_lifecycle_probe as probe
from composition_platform import HostPlatform, host_platform

REPOSITORY = Path(__file__).resolve().parents[3]
WORK = REPOSITORY / "build/local-acceptance"


class Failure(StrEnum):
    UNSUPPORTED_PLATFORM = "UNSUPPORTED_PLATFORM"
    GRADLE_HOME_UNAVAILABLE = "GRADLE_HOME_UNAVAILABLE"
    BASELINE_UNAVAILABLE = "BASELINE_UNAVAILABLE"
    INPUTS_REJECTED = "INPUTS_REJECTED"
    OUTPUT_EXISTS = "OUTPUT_EXISTS"
    PART_REJECTED = "PART_REJECTED"


class Rejected(Exception):
    def __init__(self, failure: Failure, detail: str) -> None:
        super().__init__(f"{failure}: {detail}")
        self.failure = failure


def native_target(system: str, machine: str) -> str:
    """The acceptance target of this machine; only targets CI exercises are admitted."""
    native = host_platform(system, machine)
    if not isinstance(native, HostPlatform) or native.value not in probe.product.PRODUCT_TARGETS:
        raise Rejected(Failure.UNSUPPORTED_PLATFORM, f"{system} {machine}")
    return native.value


def gradle_user_home(selected: Path | None, environment: Mapping[str, str], home: Path) -> Path:
    """Discover the caller's Gradle user home the way Gradle does; never create one."""
    configured = environment.get("GRADLE_USER_HOME")
    path = selected or (Path(configured) if configured else home / ".gradle")
    if not path.is_dir():
        raise Rejected(
            Failure.GRADLE_HOME_UNAVAILABLE,
            f"{path} is not a directory; pass --gradle-user-home or set GRADLE_USER_HOME",
        )
    return path.resolve()


def artifact_name(pin: inputs.BaselinePin) -> str:
    """The sealed product artifact that the pinned run's attempt uploaded, as CI names it."""
    return f"ci-product-candidate-{pin.revision}-{pin.run_attempt}"


type Download = Callable[[int, str, Path], None]


def gh_download(run_id: int, name: str, destination: Path) -> None:
    result = subprocess.run(
        [
            "gh",
            "run",
            "download",
            str(run_id),
            "--repo",
            probe.product.REPOSITORY,
            "--name",
            name,
            "--dir",
            str(destination),
        ],
        check=False,
        stdout=sys.stderr,
    )
    if result.returncode:
        raise Rejected(Failure.BASELINE_UNAVAILABLE, f"gh run download {run_id} --name {name}")


def obtain_baseline(
    pin: inputs.BaselinePin, supplied: Path | None, cache: Path, download: Download
) -> Path:
    """A supplied copy, else the pin's cached download, else one fresh download into the cache.

    Nothing here trusts the bytes: admission compares them with the pin afterwards.
    """
    if supplied is not None:
        if not supplied.is_dir():
            raise Rejected(Failure.BASELINE_UNAVAILABLE, f"{supplied} is not a directory")
        return supplied.resolve()
    retained = cache / pin.record_sha256
    if retained.is_dir():
        return retained
    cache.mkdir(parents=True, exist_ok=True)
    partial = Path(tempfile.mkdtemp(prefix=f".{pin.record_sha256}.", dir=cache))
    try:
        download(pin.run_id, artifact_name(pin), partial)
        _ = partial.rename(retained)
    finally:
        if partial.exists():
            shutil.rmtree(partial)
    return retained


type Admit = Callable[[inputs.BaselinePin, str, Path, Path], None]
type Execute = Callable[
    [Path, Path, Path, Path, Path, str, acceptance.Part, Path], acceptance.LocalPartObservation
]


@dataclass(frozen=True)
class Request:
    part: acceptance.Part
    candidate: Path
    gradle_user_home: Path
    output: Path
    target: str


def run(
    request: Request, pin: inputs.BaselinePin, baseline: Path, admit: Admit, execute: Execute
) -> bytes:
    """Admit the baseline and interpreter, then run the part; write and return the observation."""
    if os.path.lexists(request.output):
        raise Rejected(Failure.OUTPUT_EXISTS, str(request.output))
    request.output.mkdir(parents=True)
    interpreter = request.output / "inputs"
    interpreter.mkdir()
    try:
        admit(pin, request.target, baseline, interpreter)
    except inputs.Rejected as rejection:
        shutil.rmtree(interpreter)
        raise Rejected(Failure.INPUTS_REJECTED, str(rejection)) from rejection
    try:
        observation = execute(
            request.candidate,
            baseline,
            interpreter / "private-python.tar.gz",
            interpreter / "defusedxml.whl",
            request.output / "evidence",
            request.target,
            request.part,
            request.gradle_user_home,
        )
    except (OSError, ValueError, AssertionError, subprocess.SubprocessError) as failure:
        notes: list[str] = getattr(failure, "__notes__", [])
        detail = "; ".join((str(failure), *notes))
        raise Rejected(Failure.PART_REJECTED, f"{detail}; evidence: {request.output}") from failure
    finally:
        shutil.rmtree(interpreter)
    encoded = acceptance.encode(observation)
    _ = (request.output / "observation.json").write_bytes(encoded)
    return encoded


def main(arguments: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    _ = parser.add_argument(
        "--part", choices=tuple(acceptance.Part), type=acceptance.Part, required=True
    )
    _ = parser.add_argument("--candidate", type=Path, required=True)
    _ = parser.add_argument("--baseline", type=Path, help="a retained copy of the pinned baseline")
    _ = parser.add_argument("--gradle-user-home", type=Path)
    _ = parser.add_argument("--output", type=Path, help="a new directory for evidence")
    parsed = parser.parse_args(arguments)
    try:
        stamp = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
        request = Request(
            parsed.part,
            parsed.candidate.resolve(),
            gradle_user_home(parsed.gradle_user_home, os.environ, Path.home()),
            (parsed.output or WORK / f"{parsed.part}-{stamp}").resolve(),
            native_target(platform.system(), platform.machine()),
        )
        pin = inputs.read_pin()
        baseline = obtain_baseline(pin, parsed.baseline, WORK / "baseline", gh_download)
        encoded = run(request, pin, baseline, inputs.admit, probe.execute_local)
    except inputs.Rejected as rejection:
        print(f"local acceptance rejected: {Failure.INPUTS_REJECTED}: {rejection}", file=sys.stderr)
        return 1
    except Rejected as rejection:
        print(f"local acceptance rejected: {rejection}", file=sys.stderr)
        return 1
    print(encoded.decode(), end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
