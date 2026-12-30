"""Native installed-product acceptance in an exclusively owned disposable HOME.

The baseline is an explicit complete qualified composition, never latest/main
or a same-composition repair. Legacy native receipts qualify old baselines;
assembly-only baselines require detached installed acceptance. Publication is not required.
One run exercises one part, so the parts can run in parallel. A part emits no receipt
unless each of its real lifecycle cases completes. The producer joins both parts.

`execute_local` runs the same cases on a locally built single-target candidate against the
pinned baseline, for `local_acceptance.py`. Its result is a local observation, never a receipt.
"""

from __future__ import annotations

import argparse
import contextlib
import hashlib
import io
import json
import os
import platform
import re
import selectors
import shutil
import signal
import subprocess
import sys
import tarfile
import tempfile
import time
import uuid
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass, field
from enum import Enum
from pathlib import Path
from threading import Barrier, Thread
from typing import override

if not sys.flags.isolated:
    sys.path[:0] = [
        str(Path(__file__).resolve().parents[1] / family)
        for family in ("bootstrap", "composition", "installation", "product", "runtime")
    ] + [str(Path(__file__).resolve().parents[2])]

import managed_release as product
import product_acceptance as acceptance
from composed_host_probe import (
    HostIdentity,
    caller_names,
    endpoint,
    java_reference_contexts,
    linux_core_library,
    live_host,
)
from composed_host_probe import (
    complete as compiler_complete,
)
from composition_platform import HostPlatform, host_platform
from harness_launchd import retiring_semantic_jobs

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / ".github/scripts/release"))
import product_candidate as candidate

INVOCATION_FILE = Path(
    "invocation/src/main/kotlin/fixture/staticcallbacks/invocation/Invocation.kt"
)
CALLERS = frozenset({"forwardOnce", "mutualSecond", "aliasWrapper", "mutableAliasWrapper"})
CALLERS_QUERY = (
    "query",
    "--name",
    "invokeCallback",
    "--kind",
    "function",
    "--in",
    "invocation",
    "--source-set",
    "main",
    "--relation",
    "callers",
    "--fields",
    "name,signature,location",
    "--json",
)


EDITED_FILE = Path("invocation/src/main/kotlin/AcceptanceEdited.kt")
EDITED_DECLARATION = "acceptanceEditedDeclaration"
CREATED_ROOT = Path("forwarding/src/main/java")
CREATED_USE = CREATED_ROOT / "AcceptanceJavaUse.java"
SCOPED_CALLERS_QUERY = (
    "callers",
    "--name",
    EDITED_DECLARATION,
    "--file",
    str(EDITED_FILE),
    "--relation-in",
    str(EDITED_FILE.parent),
    "--json",
)
INSPECTED_FILE = Path("forwarding/src/main/kotlin/AcceptanceInspected.kt")
INSPECTED_SOURCE = """/** See [Missing]. */
@Deprecated("", ReplaceWith("renewed()"))
fun retired() = 1

fun renewed() = 1

val retiredValue = retired()
"""
INSPECTION_PROFILE = Path("acceptance-inspections.xml")
# Each rule needs a module of the runtime that no other module brings.
INSPECTION_FINDINGS = frozenset(
    {("KDocUnresolvedReference", "NOT_A_CLEANUP_INSPECTION"), ("KotlinDeprecation", "AVAILABLE")}
)
INSPECTION_RUN = (
    "inspection",
    "run",
    "--path",
    str(INSPECTED_FILE),
    "--profile",
    str(INSPECTION_PROFILE),
    "--json",
)
USES_QUERY = ("uses", "--name", EDITED_DECLARATION, "--file", str(EDITED_FILE), "--json")


def declaration_query(name: str) -> tuple[str, ...]:
    return "query", "--name", name, "--kind", "function", "--json"


class RestartRead(Enum):
    DECLARATION = "restart"
    CALLERS = "callers-after-restart"

    @property
    def arguments(self) -> tuple[str, ...]:
        match self:
            case RestartRead.DECLARATION:
                return declaration_query("invokeCallback")
            case RestartRead.CALLERS:
                return CALLERS_QUERY


class StageKind(str, Enum):
    INSTALLATION = "INSTALLATION"
    COMMAND = "COMMAND"


@dataclass(frozen=True)
class StageTiming:
    """How long one probe stage took. `exitCode` is absent when the stage raised."""

    stage: str
    kind: StageKind
    elapsedMs: int
    exitCode: int | None


@dataclass(frozen=True)
class StageTimings:
    schemaVersion: int
    stages: tuple[StageTiming, ...]


# An installation verifies, unpacks and trains a product; it never waits on the network.
INSTALL_TIMEOUT_SECONDS = 1800
CONTROL_EXECUTABLE = "share/kast/libexec/kast-management"
MAXIMUM_CONTROL_EXECUTABLE_BYTES = 64 << 20


def control_executable(
    directory: Path, record: product.ProductRecord | product.LocalProductRecord, destination: Path
) -> Path:
    """Extract this machine's qualified Go Control command from the product's own bundle."""
    native = host_platform(platform.system(), platform.machine())
    facts = next(
        (
            item
            for item in record.targets
            if isinstance(native, HostPlatform) and item.target == native.value
        ),
        None,
    )
    if facts is None:
        raise ValueError("product has no target for this machine")
    name = f"setup-kast/assets/kast-control-v{record.version}-{facts.target}.tar.gz"
    with tarfile.open(directory / "payload" / facts.bundle.name, "r:gz") as bundle:
        stream = bundle.extractfile(bundle.getmember(name))
        if stream is None:
            raise ValueError("bundle Control archive is not a file")
        with tarfile.open(fileobj=stream, mode="r|gz") as control:
            for member in control:
                if member.name != CONTROL_EXECUTABLE:
                    continue
                source = control.extractfile(member)
                if source is None or member.size > MAXIMUM_CONTROL_EXECUTABLE_BYTES:
                    raise ValueError("Control executable is not a small file")
                with source, destination.open("xb") as output:
                    shutil.copyfileobj(source, output)
                break
    if (
        not destination.is_file()
        or product.file_digest(destination) != facts.qualification.controlSha256
    ):
        raise ValueError("Control executable differs from qualified bytes")
    destination.chmod(0o700)
    return destination


# Far above the probe's cases; a runaway loop cannot grow the evidence without bound.
MAXIMUM_STAGE_TIMINGS = 256
STAGE_TIMINGS_FILE = "stage-timings.json"


def write_stage_timings(evidence: Path, stages: list[StageTiming]) -> Path:
    """Write the stage durations into evidence, once; a failed run records its stages so far."""
    path = evidence / STAGE_TIMINGS_FILE
    if not path.exists():
        document = StageTimings(1, tuple(stages[:MAXIMUM_STAGE_TIMINGS]))
        _ = path.write_text(json.dumps(asdict(document), indent=2) + "\n")
    return path


@dataclass(frozen=True)
class CapturedRun:
    code: int
    stdout: bytes
    stderr: bytes
    # Milliseconds from start at which each stderr line arrived, in line order, bounded.
    lineOffsetsMs: tuple[int, ...]
    truncated: bool


@dataclass(frozen=True)
class StderrTimeline:
    """When each line of `<case>.stderr` arrived; line `i` matches `lineOffsetsMs[i]`."""

    schemaVersion: int
    lineOffsetsMs: tuple[int, ...]
    truncated: bool


MAXIMUM_STDERR_LINE_OFFSETS = 4096


def run_captured(
    command: list[str],
    cwd: Path,
    environment: dict[str, str],
    raw: bytes | None,
    timeout: float,
    clock: Callable[[], int],
    started: int,
) -> CapturedRun:
    """Run a child, keeping its exact output and when each stderr line arrived.

    The product's lifecycle events carry no timestamps; arrival times, measured from the
    stage's `started` clock reading, locate the slow stage.
    """
    process = subprocess.Popen(
        command,
        cwd=cwd,
        env=environment,
        stdin=subprocess.PIPE if raw is not None else None,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    assert process.stdout is not None and process.stderr is not None
    stdout, stderr, offsets = io.BytesIO(), io.BytesIO(), list[int]()

    def drain_stdout() -> None:
        assert process.stdout is not None
        _ = stdout.write(process.stdout.read())

    def drain_stderr() -> None:
        assert process.stderr is not None
        for line in iter(process.stderr.readline, b""):
            if len(offsets) <= MAXIMUM_STDERR_LINE_OFFSETS:
                offsets.append((clock() - started) // 1_000_000)
            _ = stderr.write(line)

    readers = [Thread(target=drain_stdout), Thread(target=drain_stderr)]
    for reader in readers:
        reader.start()
    if raw is not None:
        assert process.stdin is not None
        with contextlib.suppress(BrokenPipeError):
            _ = process.stdin.write(raw)
        process.stdin.close()
    try:
        code = process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        process.kill()
        _ = process.wait()
        raise
    finally:
        for reader in readers:
            reader.join()
    truncated = len(offsets) > MAXIMUM_STDERR_LINE_OFFSETS
    return CapturedRun(
        code,
        stdout.getvalue(),
        stderr.getvalue(),
        tuple(offsets[:MAXIMUM_STDERR_LINE_OFFSETS]),
        truncated,
    )


@dataclass(frozen=True)
class NativeCaseResult:
    code: int
    response: bytes

    def expect(self, case: str, *, rejected: bool = False) -> bytes:
        if (self.code == 0) == rejected:
            raise ValueError(f"native case failed: {case} (exit {self.code})")
        return self.response

    def requests_fresh_read(self) -> bool:
        if self.code != 10:
            return False
        reply = product.document(self.response)
        if not product.mapping(reply) or reply.get("type") != "REJECTED_DOCUMENT":
            return False
        document = reply.get("document")
        return product.mapping(document) and moved_read(document)


def require_uses(raw: bytes, expected: frozenset[Path]) -> None:
    """Admit only a complete answer that lists exactly the files that use the declaration."""
    reply = product.document(raw)
    if not product.mapping(reply):
        raise ValueError("uses answer is not one document")
    completeness, uses = reply.get("completeness"), reply.get("uses")
    if not product.mapping(completeness) or completeness.get("state") != "COMPLETE":
        raise ValueError("uses answer is not complete")
    if not product.sequence(uses):
        raise ValueError("uses answer lists no uses")
    files = frozenset(Path(str(use.get("file"))) for use in uses if product.mapping(use))
    if files != expected:
        raise ValueError(f"complete uses answer names {sorted(map(str, files))}")


def require_unimported_root(raw: bytes) -> None:
    """Admit only the rejection that names the created root."""
    reply = product.document(raw)
    document = reply.get("document") if product.mapping(reply) else None
    rejection = document.get("rejection") if product.mapping(document) else None
    if (
        not product.mapping(rejection)
        or rejection.get("reason") != "DISCOVERY_SOURCE_ROOT_NOT_IMPORTED"
        or rejection.get("unimported_source_roots") != [str(CREATED_ROOT)]
    ):
        raise ValueError("a created source root was not named in a rejection")


def require_inspections(raw: bytes) -> None:
    """Admit only a complete answer for the default profile that has each expected finding."""
    reply = product.document(raw)
    document = reply.get("document") if product.mapping(reply) else None
    result = document.get("result") if product.mapping(document) else None
    if not product.mapping(reply) or reply.get("type") != "COMPLETE" or not product.mapping(result):
        raise ValueError("inspection answer is not complete")
    findings = result.get("findings")
    if not product.sequence(findings):
        raise ValueError("inspection answer lists no findings")
    found = {
        (str(problem.get("rule")), str(finding.get("cleanup")))
        for finding in findings
        if product.mapping(finding) and product.mapping(problem := finding.get("problem"))
    }
    if missing := INSPECTION_FINDINGS - found:
        raise ValueError(f"complete inspection answer omits {sorted(missing)}")


class LocalSource(product.ReleaseSource):
    """Exact retained URLs only; no network fallback or dependency resolution."""

    def __init__(self, directory: Path, record: product.ProductRecord):
        base = f"{product.RELEASE_URL}/developer-v{record.version}"
        self.files = {
            f"{base}/{asset.name}": directory / "payload" / asset.name for asset in record.assets()
        }
        self.files[f"{base}/build-record.json"] = directory / "build-record.json"

    @override
    def read(self, url: str, limit: int) -> bytes | product.TransferFailure:
        path = self.files.get(url)
        if path is None or path.is_symlink() or not path.is_file():
            return product.TransferFailure.NOT_FOUND
        if path.stat().st_size > limit:
            return product.TransferFailure.LIMIT_EXCEEDED
        return path.read_bytes()

    @override
    def download(
        self, url: str, destination: Path, limit: int
    ) -> product.DownloadedFile | product.TransferFailure:
        path = self.files.get(url)
        if path is None or path.is_symlink() or not path.is_file():
            return product.TransferFailure.NOT_FOUND
        if path.stat().st_size > limit:
            return product.TransferFailure.LIMIT_EXCEEDED
        _ = shutil.copyfile(path, destination)
        return product.DownloadedFile(
            destination, product.file_digest(destination), destination.stat().st_size
        )


def moved_read(document: dict[object, object]) -> bool:
    """Whether a hosted read rejection asks for one fresh read because the source moved."""
    match document:
        case {
            "schema_version": int() as version,
            "outcome": "REJECTED",
            "failure": "FRESHNESS_REJECTED",
            "detail": "MOVED",
            "stage": "CONTENT_REVALIDATION" | "EPOCH_OBSERVATION" | "MODEL_CAPTURE",
            "recovery": {"kind": "RESTART_READ"},
        }:
            return type(version) is int and version == 1
        case _:
            return False


def complete(raw: bytes, name: str, expected_file: Path) -> str:
    value = product.document(raw)
    if not product.mapping(value) or value.get("type") != "COMPLETE":
        raise ValueError("semantic operation incomplete")
    return semantic(value.get("document"), name, expected_file)


def semantic(document: object, name: str, expected_file: Path) -> str:
    if not product.mapping(document) or document.get("status") != "COMPLETE":
        raise ValueError("missing or incomplete semantic document")
    coverage, summary, rows = (
        document.get(key) for key in ("coverage", "original_evidence_summary", "items")
    )
    if (
        not product.mapping(coverage)
        or coverage.get("exhaustive") is not True
        or not product.mapping(summary)
        or summary.get("failure_count") != 0
        or summary.get("omission_count") != 0
        or not product.sequence(rows)
        or len(rows) != 1
        or not product.mapping(rows[0])
        or rows[0].get("name") != name
    ):
        raise ValueError("semantic result differs from independent expected declaration")
    location = rows[0].get("location")
    live = document.get("live")
    if (
        not product.mapping(location)
        or not isinstance(location.get("file"), str)
        or not product.mapping(live)
        or not isinstance(live.get("root"), str)
        or not isinstance(live.get("host"), str)
        or not live["host"]
    ):
        raise ValueError("semantic root or compiler workspace lifetime missing")
    file = Path(str(location["file"]))
    # An absolute part replaces the root in a join, so the join alone would accept it.
    if file.is_absolute() or Path(str(live["root"])) / file != expected_file:
        raise ValueError("semantic file differs from independent expected declaration")
    return str(live["host"])


@dataclass(frozen=True)
class WarmCoordinatorCall:
    caller: int
    coordinator: int
    generation: uuid.UUID


def warm_coordinator_call(stderr: bytes) -> WarmCoordinatorCall:
    return coordinator_call(stderr, warm=True)


def trace_pid(value: object) -> int:
    if type(value) is not int or value <= 0:
        raise ValueError("coordinator stage lacks a process identity")
    return value


def trace_generation(value: object) -> uuid.UUID:
    if not isinstance(value, str):
        raise ValueError("coordinator invocation lacks a generation")
    return uuid.UUID(value)


def coordinator_call(stderr: bytes, *, warm: bool) -> WarmCoordinatorCall:
    if len(stderr) > 1_048_576:
        raise ValueError("warm coordinator stage evidence exceeds its limit")
    callers: list[int] = []
    invocations: list[tuple[int, uuid.UUID]] = []
    for line in stderr.splitlines():
        if b'"kast_control_stage"' not in line and b'"frontend_trace"' not in line:
            continue
        value = product.document(line)
        if not product.mapping(value):
            raise ValueError("invalid coordinator stage evidence")
        if value.get("type") == "frontend_trace":
            callers.append(trace_pid(value.get("callerProcessId")))
            invocations.append(
                (
                    trace_pid(value.get("processId")),
                    trace_generation(value.get("serviceGeneration")),
                )
            )
            continue
        if value.get("event") != "kast_control_stage":
            raise ValueError("invalid coordinator stage evidence")
        stage = value.get("stage")
        if warm and stage in (
            "PAYLOAD_VERIFICATION",
            "QUERY_CHILD_LAUNCH",
            "WORKSPACE_PREPARATION",
        ):
            raise ValueError(f"warm coordinator call repeated {stage}")
        pid = trace_pid(value.get("pid"))
        if stage == "PROCESS_START" and value.get("outcome") == "CREATED":
            callers.append(pid)
        if stage == "COORDINATED_INVOCATION" and value.get("outcome") == "COMPLETED":
            invocations.append((pid, trace_generation(value.get("generation"))))
    if len(callers) != 1 or len(invocations) != 1 or callers[0] == invocations[0][0]:
        raise ValueError("warm invocation lacks separate caller and coordinator identities")
    return WarmCoordinatorCall(callers[0], *invocations[0])


def require_warm_coordinator_reuse(first: bytes, second: bytes) -> None:
    previous = warm_coordinator_call(first)
    current = warm_coordinator_call(second)
    if previous.caller == current.caller:
        raise ValueError("warm reads must use separate native callers")
    if (previous.coordinator, previous.generation) != (current.coordinator, current.generation):
        raise ValueError("warm reads changed coordinator process or generation")


_DISPOSABLE_LAUNCHER = """import os, signal, subprocess, sys
descriptor, *command = sys.argv[1:]
with os.fdopen(int(descriptor), "w") as result:
    code = subprocess.run(command, stdin=subprocess.DEVNULL, check=False).returncode
    result.write(str(code))
signal.pause()
"""


def run_in_disposable_group(
    command: list[str], workspace: Path, environment: dict[str, str], output: Path, error: Path
) -> int:
    """Reproduce executor cleanup after the real native caller returns."""
    with output.open("wb") as stdout, error.open("wb") as stderr:
        read_fd, write_fd = os.pipe()
        with os.fdopen(read_fd, "rb") as result, os.fdopen(write_fd, "wb") as launch_result:
            with subprocess.Popen(
                [sys.executable, "-I", "-c", _DISPOSABLE_LAUNCHER, str(write_fd), *command],
                cwd=workspace,
                env=environment,
                stdin=subprocess.DEVNULL,
                stdout=stdout,
                stderr=stderr,
                pass_fds=(write_fd,),
                start_new_session=True,
            ) as launcher:
                launch_result.close()
                try:
                    with selectors.DefaultSelector() as ready:
                        _ = ready.register(result, selectors.EVENT_READ)
                        if not ready.select(timeout=1800):
                            raise ValueError("Disposable caller did not complete")
                        status = result.read(16)
                    if not status or launcher.poll() is not None:
                        raise ValueError(
                            "Disposable caller did not report an exit in its process group"
                        )
                finally:
                    if launcher.poll() is None and os.getpgid(launcher.pid) == launcher.pid:
                        os.killpg(launcher.pid, signal.SIGKILL)
                        _ = launcher.wait(timeout=10)
                return int(status)


@dataclass
class Probe:
    root: Path
    home: Path
    evidence: Path
    environment: dict[str, str]
    completed: set[acceptance.Case] = field(default_factory=lambda: set[acceptance.Case]())
    sandbox: Path | None = None
    timings: list[StageTiming] = field(default_factory=lambda: list[StageTiming]())
    # Monotonic nanoseconds; injected so a test can script elapsed time.
    clock: Callable[[], int] = time.monotonic_ns
    # The candidate's Go command installs every product of a part, including its baseline.
    installer: Path | None = None

    def record_stage(self, stage: str, kind: StageKind, started: int, code: int | None) -> None:
        elapsed = (self.clock() - started) // 1_000_000
        self.timings.append(StageTiming(stage, kind, elapsed, code))

    @property
    def control(self) -> Path:
        return self.root / "installation/share/kast/libexec/kast-management"

    def run(
        self,
        case: str,
        workspace: Path,
        arguments: tuple[str, ...],
        raw: bytes | None = None,
        *,
        launcher: Path | None = None,
        rejected: bool = False,
        trace: bool = False,
        disposable_caller: bool = False,
    ) -> bytes:
        result = self._invoke(
            case,
            workspace,
            arguments,
            raw,
            launcher=launcher,
            trace=trace,
            disposable_caller=disposable_caller,
        )
        return result.expect(case, rejected=rejected)

    def read_after_restart(self, read: RestartRead, workspace: Path) -> bytes:
        result = self._invoke(read.value, workspace, read.arguments)
        if result.requests_fresh_read():
            return self.run(f"{read.value}-fresh-read", workspace, read.arguments)
        return result.expect(read.value)

    def created_source_root(self, workspace: Path) -> None:
        """A complete answer never omits source in a root created after the workspace import."""

        def write() -> None:
            (workspace / CREATED_ROOT).mkdir(parents=True)
            _ = (workspace / CREATED_USE).write_text(
                "class AcceptanceJavaUse {\n"
                f"    int use() {{ return AcceptanceEditedKt.{EDITED_DECLARATION}(); }}\n"
                "}\n"
            )

        def stop(stage: str) -> None:
            _ = self.run(
                f"created-root-{stage}-stop",
                workspace,
                ("stop", "--workspace", str(workspace), "--json"),
            )

        def uses(stage: str, expected: frozenset[Path]) -> None:
            case = f"created-root-{stage}"
            result = self._invoke(case, workspace, USES_QUERY)
            if result.requests_fresh_read():
                result = self._invoke(f"{case}-fresh-read", workspace, USES_QUERY)
            require_uses(result.expect(case), expected)

        uses("absent", frozenset())
        write()
        require_unimported_root(
            self.run("created-root-unimported", workspace, USES_QUERY, rejected=True)
        )
        # Code inside the scope can run a lambda from the created root, so no scope excludes it.
        require_unimported_root(
            self.run("created-root-callers", workspace, SCOPED_CALLERS_QUERY, rejected=True)
        )
        stop("unimported")
        uses("imported", frozenset({CREATED_USE}))
        # The model now registers the root. Remove it, let one Host settle without it, and create it
        # again while no Host runs: that start receives no file event for it.
        stop("imported")
        shutil.rmtree(workspace / CREATED_ROOT)
        uses("removed", frozenset())
        stop("removed")
        write()
        uses("recreated", frozenset({CREATED_USE}))

    def default_inspections(self, workspace: Path) -> None:
        """The installed runtime has what the inspections of a default profile need."""
        _ = (workspace / INSPECTED_FILE).write_text(INSPECTED_SOURCE)
        _ = (workspace / INSPECTION_PROFILE).write_text(
            '<profile version="1.0"><option name="myName" value="Acceptance" /></profile>\n'
        )
        require_inspections(self.run("default-inspections", workspace, INSPECTION_RUN))

    def _invoke(
        self,
        case: str,
        workspace: Path,
        arguments: tuple[str, ...],
        raw: bytes | None = None,
        *,
        launcher: Path | None = None,
        trace: bool = False,
        disposable_caller: bool = False,
    ) -> NativeCaseResult:
        prefix = (
            ["/usr/bin/sandbox-exec", "-f", str(self.sandbox)] if self.sandbox is not None else []
        )
        executable = launcher if launcher is not None else self.home / ".local/bin/kast"
        command = [*prefix, str(executable), *arguments]
        environment = self.environment | {"KAST_DEBUG": "1"} if trace else self.environment
        output = self.evidence / f"{case}.stdout"
        error = self.evidence / f"{case}.stderr"
        if disposable_caller and raw is not None:
            raise ValueError("A disposable caller expects no stdin")
        started, code = self.clock(), None
        try:
            if disposable_caller:
                exit_code = run_in_disposable_group(command, workspace, environment, output, error)
                response = output.read_bytes()
            else:
                result = run_captured(
                    command, workspace, environment, raw, 1800, self.clock, started
                )
                exit_code = result.code
                response = result.stdout
                _ = output.write_bytes(result.stdout)
                _ = error.write_bytes(result.stderr)
                timeline = StderrTimeline(1, result.lineOffsetsMs, result.truncated)
                _ = (self.evidence / f"{case}.stderr-timeline.json").write_text(
                    json.dumps(asdict(timeline)) + "\n"
                )
            code = exit_code
        finally:
            self.record_stage(case, StageKind.COMMAND, started, code)
        return NativeCaseResult(exit_code, response)

    def observe_host(
        self, case: str, workspace: Path, lifetime: str, runtime_digest: str
    ) -> HostIdentity:
        """Bind the answering compiler lifetime to this installation's runtime and profile."""
        target = host_platform(platform.system(), platform.machine())
        if not isinstance(target, HostPlatform):
            raise ValueError("unsupported native Host platform")
        store = self.root.parent / "kast-workspaces"
        directory = store / "containers" / hashlib.sha256(os.fsencode(workspace)).hexdigest()
        record = product.document((directory / "container.json").read_bytes())
        generation = product.document((directory / "generation.json").read_bytes())
        reference = product.document(
            (self.root / "installation/share/kast/product-selection.json").read_bytes()
        )
        runtime = store / "runtimes" / runtime_digest
        if (
            not product.mapping(record)
            or record.get("workspace") != str(workspace)
            or record.get("id") != directory.name
            or not product.mapping(generation)
            or generation.get("archiveSha256") != runtime_digest
            or generation.get("runtime") != runtime_digest
            or not product.mapping(reference)
            or reference.get("runtimeRoot") != str(runtime)
            or reference.get("runtimeArchiveSha256") != runtime_digest
            or runtime.resolve() != runtime
        ):
            raise ValueError("Host generation differs from installed runtime")
        profile = directory
        if generation.get("schemaVersion") == 2:
            identity = generation.get("generation")
            if not isinstance(identity, str) or str(uuid.UUID(identity)) != identity:
                raise ValueError("invalid Host generation identity")
            profile = directory / "generations" / identity
        elif generation.get("schemaVersion") != 1 or generation.get("generation") is not None:
            raise ValueError("invalid Host generation")
        if profile.resolve() != profile:
            raise ValueError("Host profile escaped private generation")
        home = runtime / ("host" if target.is_linux else "host/Kast.app/Contents")
        # The Gradle tooling API loads its native platform library from the declared
        # Gradle user home; no other library outside the installed runtime is admitted.
        gradle = self.environment.get("GRADLE_USER_HOME")
        gradle_native = None if gradle is None else Path(gradle) / "native"
        observed = live_host(
            profile,
            workspace,
            target,
            self.evidence,
            case,
            runtime_home=home,
            gradle_native=gradle_native,
        )
        if observed.workspaceLifetime != lifetime:
            raise ValueError("answering compiler differs from installed Host lifetime")
        outside = tuple(
            library
            for library in observed.libraries
            if not Path(library).is_relative_to(home)
            and not (gradle_native is not None and Path(library).is_relative_to(gradle_native))
            and not linux_core_library(Path(library))
        )
        if target.is_linux and outside:
            raise ValueError(
                "Host loaded a shared library outside the installed runtime: " + ", ".join(outside)
            )
        return observed

    def callers(
        self, case: str, workspace: Path, expected: frozenset[str], lifetime: str
    ) -> tuple[str, ...]:
        return self.require_callers(
            self.run(case, workspace, CALLERS_QUERY), workspace, expected, lifetime
        )

    def require_callers(
        self, raw: bytes, workspace: Path, expected: frozenset[str], lifetime: str
    ) -> tuple[str, ...]:
        document = self.compiler_document(raw, lifetime)
        names = caller_names(document, workspace)
        if names != tuple(sorted(expected)):
            raise ValueError("callers differ from independent expected edges")
        return names

    @staticmethod
    def compiler_document(raw: bytes, lifetime: str) -> dict[object, object]:
        document = compiler_complete(product.document(raw))
        live = document.get("live")
        if (
            document.get("status") != "COMPLETE"
            or not product.mapping(live)
            or live.get("host") != lifetime
        ):
            raise ValueError("compiler result differs from answering Host lifetime")
        return document

    def compiler_cases(self, workspace: Path, lifetime: str, runtime_digest: str) -> HostIdentity:
        original = self.observe_host("answering-host", workspace, lifetime, runtime_digest)
        _ = self.callers("callers", workspace, CALLERS, lifetime)
        self.completed.add(acceptance.Case.CALLERS)
        document = self.compiler_document(
            self.run(
                "java-references",
                workspace,
                (
                    "query",
                    "--name",
                    "Nested",
                    "--kind",
                    "class",
                    "--in",
                    "invocation",
                    "--source-set",
                    "main",
                    "--relation",
                    "references",
                    "--output",
                    "occurrences",
                    "--json",
                ),
            ),
            lifetime,
        )
        _ = java_reference_contexts(document, workspace)
        self.completed.add(acceptance.Case.JAVA)
        unknown = product.document(
            self.run(
                "unknown-result",
                workspace,
                (
                    "result",
                    "read",
                    "--ref",
                    "result:v1:00000000-0000-4000-8000-000000000000",
                    "--json",
                ),
                rejected=True,
            )
        )
        if not product.mapping(unknown) or unknown.get("type") != "REJECTED_DOCUMENT":
            raise ValueError("unknown retained result was not rejected")
        self.completed.add(acceptance.Case.UNKNOWN)
        fresh = "freshExternalCaller"
        forwarding = workspace / (
            "forwarding/src/main/kotlin/fixture/staticcallbacks/forwarding/Forwarding.kt"
        )
        with forwarding.open("a") as source:
            _ = source.write(
                f"\nfun {fresh}(block: () -> String): String = invokeCallback(block)\n"
            )
        _ = self.callers("external-edit", workspace, CALLERS | {fresh}, lifetime)
        reused = self.observe_host("reanalysed-host", workspace, lifetime, runtime_digest)
        if (reused.pid, reused.started, reused.lifetime, reused.workspaceLifetime) != (
            original.pid,
            original.started,
            original.lifetime,
            original.workspaceLifetime,
        ):
            raise ValueError("external edit replaced the answering Host")
        self.completed.update((acceptance.Case.HOST, acceptance.Case.REANALYSIS))
        return reused

    @staticmethod
    def stopped_endpoints(host: HostIdentity) -> None:
        profile = Path(host.profile)
        # The observed IDEA profile is below the generation's private HOME.
        private_home = next((path for path in profile.parents if path.name == "home"), None)
        if private_home is None or private_home.parent.name != "state":
            raise ValueError("Host profile lost private HOME")
        root = private_home.parent.parent
        for path in (
            endpoint(root, "ide-hosted", Path(host.workspace)),
            endpoint(root, "ide-lifecycle", Path(host.runtimeHome)),
        ):
            if os.path.lexists(path) or os.path.lexists(path.with_name("host.sock")):
                raise ValueError("stop retained endpoint or socket")

    def query(
        self,
        case: str,
        workspace: Path,
        name: str = "invokeCallback",
        *,
        trace: bool = False,
        disposable_caller: bool = False,
    ) -> str:
        expected_file = workspace / (
            INVOCATION_FILE
            if name == "invokeCallback"
            else "invocation/src/main/kotlin/AcceptanceEdited.kt"
        )
        return complete(
            self.run(
                case,
                workspace,
                declaration_query(name),
                trace=trace,
                disposable_caller=disposable_caller,
            ),
            name,
            expected_file,
        )

    def parallel_first_queries(self, workspace: Path) -> str:
        try:
            _ = (self.root.parent / "kast-workspaces/containers").lstat()
        except FileNotFoundError:
            pass
        else:
            raise ValueError("parallel first queries require cold workspace state")
        gate = Barrier(3, timeout=60)

        def cold_query(index: int) -> str:
            _ = gate.wait()
            return self.query(
                f"parallel-first-{index}",
                workspace,
                trace=True,
                disposable_caller=True,
            )

        with ThreadPoolExecutor(max_workers=3) as executor:
            futures = [executor.submit(cold_query, index) for index in range(3)]
            first_hosts = [future.result() for future in futures]
        current_host = self.query("repeated", workspace, trace=True)
        if any(host != current_host for host in first_hosts):
            raise ValueError("parallel first queries did not share one compiler lifetime")
        retained = warm_coordinator_call((self.evidence / "repeated.stderr").read_bytes())
        for index in range(3):
            caller = coordinator_call(
                (self.evidence / f"parallel-first-{index}.stderr").read_bytes(), warm=False
            )
            if (caller.coordinator, caller.generation) != (
                retained.coordinator,
                retained.generation,
            ):
                raise ValueError("The coordinator did not outlive its disposable caller group")
        return current_host

    def warm_coordinator_reuse(self, workspace: Path, expected_host: str) -> None:
        cases = ("coordinator-warm-first", "coordinator-warm-second")
        for case in cases:
            if self.query(case, workspace, trace=True) != expected_host:
                raise ValueError("warm coordinator read changed compiler workspace lifetime")
        first, second = ((self.evidence / f"{case}.stderr").read_bytes() for case in cases)
        require_warm_coordinator_reuse(first, second)
        raw = self.run(
            "coordinator-workspace-wait",
            workspace,
            ("workspace", "wait", "--wait", "60000"),
            trace=True,
        )
        output = product.document(raw)
        preparation = output.get("preparation") if product.mapping(output) else None
        if preparation != {"type": "ready", "wait": {"mode": "BOUNDED", "timeoutMillis": 60000}}:
            raise ValueError("Workspace wait did not report readiness with the selected wait")
        waited = (self.evidence / "coordinator-workspace-wait.stderr").read_bytes()
        require_warm_coordinator_reuse(second, waited)

    def install(
        self, directory: Path, record: product.ProductRecord | product.LocalProductRecord
    ) -> None:
        """Install through a Go Control command, as install.sh does; only acquisition is local."""
        stage = f"install-{1 + sum(item.kind is StageKind.INSTALLATION for item in self.timings)}"
        installer = (
            self.installer
            if self.installer is not None
            else control_executable(directory, record, self.evidence / f"{stage}-kast")
        )
        started, code = self.clock(), None
        try:
            with (
                (self.evidence / f"{stage}.stdout").open("wb") as output,
                (self.evidence / f"{stage}.stderr").open("wb") as errors,
            ):
                code = subprocess.run(
                    [str(installer), "install", "--local-artifact", str(directory), "--json"],
                    env=self.environment,
                    stdin=subprocess.DEVNULL,
                    stdout=output,
                    stderr=errors,
                    timeout=INSTALL_TIMEOUT_SECONDS,
                    check=False,
                ).returncode
        finally:
            self.record_stage(stage, StageKind.INSTALLATION, started, code)
        if code != 0:
            raise ValueError("native product installation rejected")


HOST_LOG_NAMES = frozenset({"idea.log", "launcher.log"})
# IDE caches and scratch space hold no Host logs; skipping them keeps the walk small.
HOST_LOG_PRUNED_DIRECTORIES = frozenset({"system", "tmp"})
MAXIMUM_RETAINED_HOST_LOGS = 16
MAXIMUM_RETAINED_HOST_LOG_BYTES = 512 * 1024


# The headless Host logs the address of each HTTPS request before it connects, and names its plugin
# repository at the first start in a workspace. Without Kast's launch options, the IDE uses these
# two JetBrains servers.
VENDOR_DOWNLOAD = re.compile(rb"https://(?:download|plugins)\.jetbrains\.com[^\s,)]*")


def host_logs(home: Path) -> list[Path]:
    found: list[Path] = []
    for directory, children, files in os.walk(home):
        children[:] = sorted(name for name in children if name not in HOST_LOG_PRUNED_DIRECTORIES)
        found.extend(Path(directory) / name for name in sorted(files) if name in HOST_LOG_NAMES)
    return found


def require_no_vendor_download(home: Path) -> None:
    """Every Host that ran under this home worked without a request to JetBrains."""
    logs = [path for path in host_logs(home) if path.name == "idea.log"]
    if not logs:
        raise ValueError("no Host log shows which servers the Host contacted")
    for path in logs:
        found = VENDOR_DOWNLOAD.search(path.read_bytes())
        if found is not None:
            raise ValueError(f"Host names a JetBrains download: {found[0].decode()}")


def retain_host_logs(home: Path, evidence: Path) -> Path:
    """Copy the tail of each Host log under the disposable home into evidence.

    Uninstall deletes the logs on success and the disposable root is not uploaded on failure,
    so this is the only durable copy. The first call wins; later calls keep its result.
    """
    destination = evidence / "host-logs"
    if destination.exists():
        return destination
    destination.mkdir()
    for index, path in enumerate(host_logs(home)[:MAXIMUM_RETAINED_HOST_LOGS]):
        if path.is_symlink() or not path.is_file():
            continue
        with path.open("rb") as source:
            size = source.seek(0, os.SEEK_END)
            _ = source.seek(max(0, size - MAXIMUM_RETAINED_HOST_LOG_BYTES))
            tail = source.read(MAXIMUM_RETAINED_HOST_LOG_BYTES)
        name = f"{index:02d}-" + "-".join(path.relative_to(home).parts)
        _ = (destination / name).write_bytes(tail)
    return destination


def require_baseline(
    directory: Path, record: product.ProductRecord | product.LocalProductRecord
) -> product.ProductRecord:
    baseline = candidate.read_baseline(directory)
    if isinstance(baseline, candidate.candidate.Failure):
        raise ValueError("unmet input: complete qualified baseline product")
    for target in record.targets:
        prior = next(item for item in baseline.targets if item.target == target.target)
        if (prior.bundle.sha256, prior.runtime.sha256, prior.qualification.controlSha256) == (
            target.bundle.sha256,
            target.runtime.sha256,
            target.qualification.controlSha256,
        ):
            raise ValueError("unmet input: different qualified composition; repair is not upgrade")
    return baseline


@dataclass(frozen=True)
class Subject:
    """The admitted product under test and the disposable places that one part may change."""

    directory: Path
    record: product.ProductRecord | product.LocalProductRecord
    facts: product.ProductTarget
    baseline_directory: Path
    baseline: product.ProductRecord
    prior: product.ProductTarget
    root: Path
    home: Path
    evidence: Path
    roots: tuple[Path, Path]
    sentinels: tuple[Path, ...]

    def install(self, probe: Probe) -> None:
        probe.install(self.directory, self.record)
        if product.file_digest(probe.control) != self.facts.qualification.controlSha256:
            raise ValueError("installed Control differs from qualified bytes")

    def require_sentinels(self) -> None:
        if any(path.read_bytes() != b"foreign sentinel\n" for path in self.sentinels):
            raise ValueError("uninstall changed foreign sentinel")


def upgrade_part(probe: Probe, subject: Subject) -> None:
    """Upgrade a queried baseline product, then remove it."""
    root, roots = subject.root, subject.roots
    probe.install(subject.baseline_directory, subject.baseline)
    baseline_host = probe.query("baseline", roots[0])
    baseline_identity = probe.observe_host(
        "baseline-host", roots[0], baseline_host, subject.prior.runtime.sha256
    )
    subject.install(probe)
    upgraded_host = probe.query("upgrade", roots[0])
    upgraded_identity = probe.observe_host(
        "upgraded-host", roots[0], upgraded_host, subject.facts.runtime.sha256
    )
    if upgraded_host == baseline_host or upgraded_identity.lifetime == baseline_identity.lifetime:
        raise ValueError("upgrade retained the baseline compiler workspace lifetime")
    if (root / "installation/share/kast/build-record.json").read_bytes() != (
        subject.directory / "build-record.json"
    ).read_bytes():
        raise ValueError("activation changed original build record")
    probe.completed.add(acceptance.Case.UPGRADE)
    _ = retain_host_logs(subject.home, subject.evidence)
    _ = probe.run("upgrade-uninstall", roots[0], ("uninstall",))
    if root.exists() or (root.parent / "kast-workspaces").exists():
        raise ValueError("uninstall after upgrade left managed state")
    subject.require_sentinels()


def fresh_part(probe: Probe, subject: Subject) -> None:
    """Install into an empty HOME, exercise every other case, then remove and reinstall."""
    root, roots, facts = subject.root, subject.roots, subject.facts
    subject.install(probe)
    containers = root.parent / "kast-workspaces/containers"
    if containers.exists():
        raise ValueError("installation created semantic workspace state")
    for case, arguments in (
        ("help", ("--help",)),
        ("status", ("status", "--json")),
        ("describe", ("describe", "--help")),
        ("plan", ("query", "plan", "--name", "invokeCallback", "--json")),
    ):
        _ = probe.run(f"passive-{case}", roots[0], arguments)
        if containers.exists():
            raise ValueError(f"passive {case} created semantic workspace state")
    probe.completed.add(acceptance.Case.PASSIVE)
    current_host = probe.parallel_first_queries(roots[0])
    probe.warm_coordinator_reuse(roots[0], current_host)
    probe.completed.update((acceptance.Case.FRESH, acceptance.Case.CLI, acceptance.Case.PARALLEL))
    observed_host = probe.compiler_cases(roots[0], current_host, facts.runtime.sha256)
    _ = probe.run("stop", roots[0], ("stop", "--all", "--json"))
    probe.stopped_endpoints(observed_host)
    probe.completed.add(acceptance.Case.CLEANUP)
    restarted = complete(
        probe.read_after_restart(RestartRead.DECLARATION, roots[0]),
        "invokeCallback",
        roots[0] / INVOCATION_FILE,
    )
    if restarted == current_host:
        raise ValueError("stop did not replace the compiler workspace lifetime")
    restarted_host = probe.observe_host("restarted-host", roots[0], restarted, facts.runtime.sha256)
    if (
        restarted_host.lifetime == observed_host.lifetime
        or restarted_host.started <= observed_host.started
    ):
        raise ValueError("stop did not replace the native Host process incarnation")
    _ = probe.require_callers(
        probe.read_after_restart(RestartRead.CALLERS, roots[0]),
        roots[0],
        CALLERS | {"freshExternalCaller"},
        restarted,
    )
    probe.completed.add(acceptance.Case.RESTART)
    with ThreadPoolExecutor(max_workers=2) as executor:
        second = executor.submit(probe.query, "second-root", roots[1])
        first = executor.submit(probe.query, "first-root-again", roots[0])
        second_host, first_host = second.result(), first.result()
    if first_host == second_host or first_host != restarted:
        raise ValueError("workspace roots did not retain separate compiler lifetimes")
    second_identity = probe.observe_host("second-host", roots[1], second_host, facts.runtime.sha256)
    _ = probe.run("stop-second-root", roots[1], ("stop", "--workspace", str(roots[1]), "--json"))
    probe.stopped_endpoints(second_identity)
    if probe.query("first-root-after-scoped-stop", roots[0]) != first_host:
        raise ValueError("scoped stop changed the other workspace's compiler lifetime")
    probe.completed.add(acceptance.Case.ROOTS)
    source = roots[0] / EDITED_FILE
    _ = source.write_text(f"fun {EDITED_DECLARATION}() = 42\n")
    if probe.query("edited", roots[0], EDITED_DECLARATION) != restarted:
        raise ValueError("new-file edit replaced the compiler workspace lifetime")
    probe.created_source_root(roots[0])
    probe.default_inspections(roots[0])
    probe.completed.add(acceptance.Case.EDIT)
    _ = retain_host_logs(subject.home, subject.evidence)
    require_no_vendor_download(subject.home)
    _ = probe.run("uninstall", roots[0], ("uninstall",))
    require_uninstalled(root)
    # A removed product can be installed again in the same HOME.
    subject.install(probe)
    if containers.exists():
        raise ValueError("reinstallation created semantic workspace state")
    _ = probe.run("reinstall-uninstall", roots[0], ("uninstall",))
    require_uninstalled(root)
    probe.completed.add(acceptance.Case.UNINSTALL)
    subject.require_sentinels()
    probe.completed.add(acceptance.Case.SENTINELS)


def require_uninstalled(root: Path) -> None:
    if (
        root.exists()
        or (root.parent / "kast-runtime-bases").exists()
        or (root.parent / "kast-workspaces").exists()
    ):
        raise ValueError("uninstall left managed state")


PARTS: dict[acceptance.Part, Callable[[Probe, Subject], None]] = {
    acceptance.Part.UPGRADE: upgrade_part,
    acceptance.Part.FRESH: fresh_part,
}


@dataclass(frozen=True)
class SealedCandidateRun:
    """CI: a sealed candidate, and a Gradle user home inside the disposable root with a sentinel.

    A failed part keeps its disposable root for investigation.
    """


@dataclass(frozen=True)
class LocalCandidateRun:
    """A contributor's local single-target candidate, observed against the pinned baseline.

    A fresh Gradle user home lacks the wrapper distribution (GRADLE_DISTRIBUTION_UNAVAILABLE),
    so the Host uses the caller's own. The probe places no sentinel there. A failed part removes
    its sealed, read-only disposable root once no process runs from it.
    """

    gradle_user_home: Path


type CandidateRun = SealedCandidateRun | LocalCandidateRun


@dataclass(frozen=True)
class Exercised:
    """The candidate and baseline targets whose installed part completed every case."""

    facts: product.ProductTarget
    prior: product.ProductTarget


def require_native_target(target: str) -> None:
    native = {("Darwin", "arm64"): "macos-aarch64", ("Linux", "x86_64"): "linux-x86_64"}.get(
        (platform.system(), platform.machine())
    )
    if target != native:
        raise ValueError("native target mismatch")


def execute(
    directory: Path,
    baseline_directory: Path,
    evidence: Path,
    target: str,
    part: acceptance.Part,
) -> acceptance.PartReceipt:
    require_native_target(target)
    record = candidate.read_sealed_target(directory, target)
    if isinstance(record, candidate.candidate.Failure):
        raise ValueError("sealed candidate rejected")
    baseline = require_baseline(baseline_directory, record)
    exercised = exercise(
        directory,
        record,
        baseline_directory,
        baseline,
        evidence,
        target,
        part,
        SealedCandidateRun(),
    )
    facts, prior = exercised.facts, exercised.prior
    return acceptance.PartReceipt(
        part,
        product.file_digest(directory / "build-record.json"),
        record.sourceRevision,
        target,
        facts.qualification.controlSha256,
        record.producer,
        product.file_digest(baseline_directory / "build-record.json"),
        baseline.sourceRevision,
        prior.bundle.sha256,
        prior.runtime.sha256,
        prior.qualification.controlSha256,
        acceptance.PART_CASES[part],
    )


def execute_local(
    directory: Path,
    baseline_directory: Path,
    evidence: Path,
    target: str,
    part: acceptance.Part,
    gradle_user_home: Path,
) -> acceptance.LocalPartObservation:
    """Run one part on a local single-target candidate; the result is never CI qualification.

    The caller admits the baseline's CI provenance first. This admits the candidate's local
    record and retained bytes, then runs the same cases as CI.
    """
    require_native_target(target)
    record = candidate.read_local(directory, target)
    if isinstance(record, candidate.candidate.Failure):
        raise ValueError(f"local single-target candidate rejected: {record.value}")
    if not gradle_user_home.is_dir():
        raise ValueError("caller Gradle user home is not a directory")
    baseline = require_baseline(baseline_directory, record)
    exercised = exercise(
        directory,
        record,
        baseline_directory,
        baseline,
        evidence,
        target,
        part,
        LocalCandidateRun(gradle_user_home),
    )
    facts, prior = exercised.facts, exercised.prior
    return acceptance.LocalPartObservation(
        part,
        product.file_digest(directory / "build-record.json"),
        record.sourceRevision,
        target,
        facts.qualification.controlSha256,
        product.file_digest(baseline_directory / "build-record.json"),
        baseline.sourceRevision,
        prior.bundle.sha256,
        prior.runtime.sha256,
        prior.qualification.controlSha256,
        acceptance.PART_CASES[part],
    )


def processes_under(root: Path) -> tuple[str, ...]:
    listing = subprocess.check_output(["/bin/ps", "-axo", "pid=,command="], text=True)
    return tuple(line.strip() for line in listing.splitlines() if str(root) in line)


def discard_failed_root(work: Path, failure: BaseException) -> None:
    """Remove a failed local part's disposable root, sealed read-only trees included.

    A process that still runs from the root keeps it; the failure names the retained path.
    """
    from local_product_install import Rejected, discard_tree

    try:
        remaining = processes_under(work)
        if remaining:
            failure.add_note(f"retained {work}: {len(remaining)} processes still run from it")
            return
        discard_tree(work)
    except (OSError, subprocess.SubprocessError, Rejected) as error:
        failure.add_note(f"retained {work}: removal failed: {error}")


def exercise(
    directory: Path,
    record: product.ProductRecord | product.LocalProductRecord,
    baseline_directory: Path,
    baseline: product.ProductRecord,
    evidence: Path,
    target: str,
    part: acceptance.Part,
    run: CandidateRun,
) -> Exercised:
    """Install and exercise one part in a fresh disposable HOME; remove it on success."""
    if evidence.exists():
        raise ValueError("evidence destination exists")
    evidence.mkdir(parents=True)
    repository = Path(__file__).resolve().parents[3]
    # A failed sealed run retains its owned tree for investigation. Never recursively
    # erase a runtime under a Host whose exit was not established.
    work = Path(tempfile.mkdtemp(prefix="kast-installed-native-")).resolve()
    try:
        # The overridden HOME still registers coordinators in the user's launchd domain.
        with retiring_semantic_jobs(work):
            exercised = exercise_in(
                work,
                repository,
                directory,
                record,
                baseline_directory,
                baseline,
                evidence,
                target,
                part,
                run,
            )
    except BaseException as failure:
        match run:
            case LocalCandidateRun():
                # Launchd jobs are retired; the failure-stop already ran inside the part.
                discard_failed_root(work, failure)
            case SealedCandidateRun():
                pass
        raise
    shutil.rmtree(work)
    return exercised


def exercise_in(
    work: Path,
    repository: Path,
    directory: Path,
    record: product.ProductRecord | product.LocalProductRecord,
    baseline_directory: Path,
    baseline: product.ProductRecord,
    evidence: Path,
    target: str,
    part: acceptance.Part,
    run: CandidateRun,
) -> Exercised:
    _ = (evidence / "disposable-root.txt").write_text(str(work) + "\n")
    home = work / "home"
    home.mkdir(mode=0o700)
    root = home / ".local/share/kast"
    match run:
        case SealedCandidateRun():
            gradle_home = work / "gradle"
            gradle_sentinels: tuple[Path, ...] = (gradle_home / "preserve",)
        case LocalCandidateRun(gradle_user_home=shared):
            gradle_home = shared
            gradle_sentinels = ()
    env = {
        "PATH": os.defpath,
        "HOME": str(home),
        "KAST_INSTALL_ROOT": str(root),
        "XDG_CONFIG_HOME": str(home / ".config"),
        "XDG_CACHE_HOME": str(home / ".cache"),
        "XDG_DATA_HOME": str(home / ".local/share"),
        "XDG_STATE_HOME": str(home / ".local/state"),
        "TMPDIR": str(work),
        "GRADLE_USER_HOME": str(gradle_home),
    }
    roots = (work / "first", work / "second")
    for workspace in roots:
        _ = shutil.copytree(repository / "fixtures/static-callback-fixture", workspace)
        _ = shutil.copytree(
            repository / "fixtures/composed-host-fixture-overlay",
            workspace,
            dirs_exist_ok=True,
        )
        _ = shutil.copytree(repository / "gradle/wrapper", workspace / "gradle/wrapper")
        _ = shutil.copy2(repository / "gradlew", workspace / "gradlew")
    sentinels = (
        home / "preserve",
        home / "foreign-idea-profile/preserve",
        *gradle_sentinels,
        work / "preserve",
        *(path / "preserve" for path in roots),
    )
    for sentinel in sentinels:
        sentinel.parent.mkdir(parents=True, exist_ok=True)
        _ = sentinel.write_bytes(b"foreign sentinel\n")
    before = dict(os.environ)
    os.environ.clear()
    os.environ.update(env)
    probe = Probe(root, home, evidence, env)
    facts = next(item for item in record.targets if item.target == target)
    prior = next(item for item in baseline.targets if item.target == target)
    subject = Subject(
        directory,
        record,
        facts,
        baseline_directory,
        baseline,
        prior,
        root,
        home,
        evidence,
        roots,
        sentinels,
    )
    try:
        probe.installer = control_executable(directory, record, work / "kast-installer")
        PARTS[part](probe, subject)
    finally:
        if probe.control.exists():
            with contextlib.suppress(OSError, ValueError, subprocess.SubprocessError):
                _ = probe.run("failure-stop", roots[0], ("stop", "--all", "--json"))
        with contextlib.suppress(OSError):
            _ = retain_host_logs(home, evidence)
        with contextlib.suppress(OSError):
            _ = write_stage_timings(evidence, probe.timings)
        os.environ.clear()
        os.environ.update(before)
    if probe.completed != set(acceptance.PART_CASES[part]):
        raise ValueError("native cases incomplete")
    return Exercised(facts, prior)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--candidate", type=Path, required=True)
    _ = parser.add_argument("--baseline", type=Path, required=True)
    _ = parser.add_argument("--target", choices=product.PRODUCT_TARGETS, required=True)
    _ = parser.add_argument(
        "--part", choices=tuple(acceptance.Part), type=acceptance.Part, required=True
    )
    _ = parser.add_argument("--evidence", type=Path, required=True)
    _ = parser.add_argument("--receipt", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.receipt.exists():
            raise ValueError("receipt already exists")
        receipt = execute(
            args.candidate.resolve(),
            args.baseline.resolve(),
            args.evidence.resolve(),
            args.target,
            args.part,
        )
        with args.receipt.open("xb") as output:
            _ = output.write(acceptance.encode(receipt))
        return 0
    except (OSError, ValueError, AssertionError, subprocess.SubprocessError) as failure:
        print(f"installed-product acceptance rejected: {failure}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
