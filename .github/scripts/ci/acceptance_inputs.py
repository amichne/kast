"""Read the checked-in acceptance baseline pin and admit installed-acceptance inputs.

`fetch` downloads the baseline that `config/ci/acceptance-baseline.json` pins from its public
release. A release keeps its assets, while a workflow artifact expires. `admit` checks the
downloaded baseline against that pin and the producing run's jobs, and requires each of its
runtimes to record the pinned platform build.
The pin is reviewed in a pull request; changing the baseline is a one-file source change.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import zipfile
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from types import ModuleType

ROOT = Path(__file__).resolve().parents[3]
PIN = ROOT / "config/ci/acceptance-baseline.json"
WORKFLOW = ".github/workflows/ci.yml"


class Failure(StrEnum):
    PIN_UNREADABLE = "PIN_UNREADABLE"
    PIN_INVALID = "PIN_INVALID"
    BASELINE_UNAVAILABLE = "BASELINE_UNAVAILABLE"
    BASELINE_REJECTED = "BASELINE_REJECTED"


class Rejected(Exception):
    def __init__(self, failure: Failure, detail: str) -> None:
        super().__init__(f"{failure}: {detail}")
        self.failure = failure


@dataclass(frozen=True)
class BaselinePin:
    # The immutable public release that holds the sealed product.
    release_tag: str
    run_id: int
    run_attempt: int
    revision: str
    record_sha256: str
    # The build every runtime of the baseline records. `admit` proves it against the downloaded
    # runtimes, and source tests require every recorded-line reader to admit it.
    platform_build: str


_FIELDS = {
    "schemaVersion",
    "releaseTag",
    "runId",
    "runAttempt",
    "revision",
    "recordSha256",
    "platformBuild",
}
_RELEASE_TAG = re.compile(r"v[0-9]+\.[0-9]+\.[0-9]+")
_PLATFORM_BUILD = re.compile(r"[0-9]+\.[0-9]+(?:\.[0-9]+)*")
_MAXIMUM_RUNTIME_MANIFEST_BYTES = 16_777_216


def decode(raw: str) -> BaselinePin:
    """Admit exactly one schema-1 pin; any missing, extra, or malformed field rejects."""
    try:
        document = json.loads(raw)
    except json.JSONDecodeError as error:
        raise Rejected(Failure.PIN_INVALID, f"not JSON: {error.msg}") from error
    if not isinstance(document, dict) or set(document) != _FIELDS or document["schemaVersion"] != 1:
        raise Rejected(Failure.PIN_INVALID, f"fields must be exactly {sorted(_FIELDS)} with schemaVersion 1")
    tag = document["releaseTag"]
    if not isinstance(tag, str) or not _RELEASE_TAG.fullmatch(tag):
        raise Rejected(Failure.PIN_INVALID, "releaseTag must name a public release such as v1.2.3")
    run_id, attempt = document["runId"], document["runAttempt"]
    if type(run_id) is not int or run_id <= 0 or type(attempt) is not int or attempt <= 0:
        raise Rejected(Failure.PIN_INVALID, "runId and runAttempt must be positive integers")
    if not isinstance(document["revision"], str) or not re.fullmatch(r"[0-9a-f]{40}", document["revision"]):
        raise Rejected(Failure.PIN_INVALID, "revision must be a full lowercase commit ID")
    if not isinstance(document["recordSha256"], str) or not re.fullmatch(r"[0-9a-f]{64}", document["recordSha256"]):
        raise Rejected(Failure.PIN_INVALID, "recordSha256 must be a lowercase SHA-256")
    build = document["platformBuild"]
    if not isinstance(build, str) or not _PLATFORM_BUILD.fullmatch(build):
        raise Rejected(Failure.PIN_INVALID, "platformBuild must be an IntelliJ build number")
    return BaselinePin(tag, run_id, attempt, document["revision"], document["recordSha256"], build)


def read_pin(path: Path = PIN) -> BaselinePin:
    try:
        return decode(path.read_text())
    except OSError as error:
        raise Rejected(Failure.PIN_UNREADABLE, f"{path}: {error.strerror}") from error


def admit_platform_build(pin: BaselinePin, payload: Path, runtimes: tuple[str, ...]) -> None:
    """Require that each admitted baseline runtime records exactly the pinned platform build."""
    if not runtimes:
        raise Rejected(Failure.BASELINE_REJECTED, "the baseline names no runtime")
    for name in runtimes:
        try:
            with zipfile.ZipFile(payload / name) as archive:
                entry = archive.getinfo("manifest.json")
                if entry.file_size > _MAXIMUM_RUNTIME_MANIFEST_BYTES:
                    raise Rejected(Failure.BASELINE_REJECTED, f"{name}: runtime manifest is too large")
                manifest = json.loads(archive.read(entry))
        except (OSError, KeyError, zipfile.BadZipFile, json.JSONDecodeError, UnicodeDecodeError) as error:
            raise Rejected(Failure.BASELINE_REJECTED, f"{name}: unreadable runtime manifest: {error}") from error
        recorded = manifest.get("platformBuild") if isinstance(manifest, dict) else None
        if recorded != pin.platform_build:
            raise Rejected(
                Failure.BASELINE_REJECTED,
                f"{name} records platform build {recorded!r}; the pin names {pin.platform_build}",
            )


def release_scripts() -> ModuleType:
    sys.path[:0] = [str(ROOT / ".github/scripts/release"), str(ROOT / "packaging")]
    import product_candidate  # noqa: PLC0415 - resolved from the release scripts above

    return product_candidate


def fetch(pin: BaselinePin, baseline: Path) -> None:
    """Download the pinned release's sealed product into `baseline`, which must not exist."""
    product_candidate = release_scripts()
    baseline.parent.mkdir(parents=True, exist_ok=True)
    fetched = product_candidate.fetch_baseline(
        pin.release_tag, pin.record_sha256, baseline, product_candidate.product.HttpReleaseSource()
    )
    if isinstance(fetched, product_candidate.candidate.Failure):
        raise Rejected(Failure.BASELINE_UNAVAILABLE, f"{pin.release_tag}: {fetched.value}")


def admit(pin: BaselinePin, baseline: Path) -> None:
    """Admit the downloaded baseline's provenance and recorded platform build."""
    product_candidate = release_scripts()
    producer = product_candidate.product.ProductProducer(pin.run_id, pin.run_attempt, WORKFLOW)
    route = f"repos/amichne/kast/actions/runs/{pin.run_id}/attempts/{pin.run_attempt}/jobs?per_page=100"
    jobs = product_candidate.product.document(
        subprocess.run(["gh", "api", route], check=True, capture_output=True, timeout=30).stdout
    )
    admitted = product_candidate.admit_baseline(
        baseline, pin.record_sha256, pin.revision, producer, product_candidate.observe(producer), jobs
    )
    if isinstance(admitted, product_candidate.candidate.Failure):
        raise Rejected(Failure.BASELINE_REJECTED, admitted.value)
    admit_platform_build(pin, baseline / "payload", tuple(item.runtime.name for item in admitted.targets))


def main(arguments: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for name, help in (
        ("fetch", "download the pinned baseline from its release"),
        ("admit", "admit the downloaded baseline"),
    ):
        command = commands.add_parser(name, help=help)
        command.add_argument("--baseline", type=Path, default=ROOT / "build/product-baseline")
    parsed = parser.parse_args(arguments)
    try:
        pin = read_pin()
        {"fetch": fetch, "admit": admit}[parsed.command](pin, parsed.baseline)
    except Rejected as rejection:
        print(f"acceptance-inputs: {rejection}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
