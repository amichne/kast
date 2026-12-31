"""Put one Host build in a private measurement workspace, run a ruler, and collect its receipts.

Every path comes from HOME, XDG_CACHE_HOME, PATH or an argument. A missing one stops with a named error.
"""

from __future__ import annotations

import fcntl
import hashlib
import json
import os
import platform
import shutil
import subprocess
import tempfile
import time
import zipfile
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path

from decoding import as_list, as_object, decode, field, text
from receipts import Receipt, parse_receipt, receipt_lines, total_work
from records import Machine, Pass, Phase, Ruler, Source, SourceState

PLUGIN = "kast-ide-hosted"
CONTRACT_FIELDS = ("runtimeProtocolIdentity", "operationRegistryDigest", "wireSchemaDigest", "capabilities")
# Tokens that name one saved answer or one generation. They differ between two equal answers.
TOKEN_FIELDS = frozenset({"ref", "result"})
# `kast query` also names the Host that answered, and the time of each part of a declaration scan.
QUERY_RUN_FIELDS = TOKEN_FIELDS | {
    "declaration_scan_nanoseconds", "inventory_nanoseconds", "live", "projection_nanoseconds", "reference", "row_id",
}
# Every path that can change the built Host. A record serves other code only when all of them are equal.
BUILD_INPUTS = ("build-logic", "build.gradle.kts", "buildSrc", "gradle", "gradle.properties", "kotlin", "settings.gradle.kts")
# The Host writes a receipt after it sends the answer.
RECEIPT_SETTLE_SECONDS = 2.0


class MeasurementError(Exception):
    """The measurement stopped. The first word names the reason."""


def run(command: Sequence[str], cwd: Path, reason: str) -> str:
    done = subprocess.run(list(command), cwd=cwd, capture_output=True, text=True, check=False)
    if done.returncode != 0:
        detail = "\n".join((done.stdout[-1500:] + "\n" + done.stderr[-1500:]).strip().splitlines()[-15:])
        raise MeasurementError(f"{reason}: `{' '.join(command[:4])}` ended with exit code {done.returncode}\n{detail}")
    return done.stdout


def tool(name: str) -> str:
    found = shutil.which(name)
    if found is None:
        raise MeasurementError(f"MISSING_TOOL: {name} is not on PATH")
    return found


def home() -> Path:
    if "HOME" not in os.environ:
        raise MeasurementError("MISSING_ENV: set HOME; Kast keeps its installation and workspaces below it")
    return Path(os.environ["HOME"])


def tree_digest(root: Path) -> str:
    digest = hashlib.sha256()
    for path in sorted(item for item in root.rglob("*") if item.is_file()):
        digest.update(f"{path.relative_to(root).as_posix()}\0".encode())
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def plugin_contract(plugin: Path) -> Mapping[str, object]:
    with zipfile.ZipFile(plugin / f"lib/{PLUGIN}.jar") as jar:
        return as_object(decode(jar.read("hosted-contract.json").decode(), "hosted-contract.json"), "hosted-contract.json")


def require_complete(state: str, detail: object) -> None:
    if state != "COMPLETE":
        raise MeasurementError(f"PARTIAL_ANSWER: a partial answer has less work, so nothing was recorded: {json.dumps(detail)[:600]}")


def complete_answer(body: str) -> tuple[Mapping[str, object], frozenset[str]]:
    """The complete answer in `body`, and its fields that differ between two equal answers."""
    root = as_object(decode(body, "answer"), "answer")
    if "document" not in root:
        completeness = as_object(field(root, "completeness", "answer"), "answer.completeness")
        require_complete(text(completeness, "state", "answer.completeness"), completeness)
        return root, TOKEN_FIELDS
    document = as_object(field(root, "document", "answer"), "answer.document")
    require_complete(text(root, "type", "answer"), document.get("completeness"))
    if "next_cursor" in document:
        raise MeasurementError(
            "PAGED_ANSWER: the reply holds only the first rows, so a lost row could stay unseen; "
            "raise --max-results and --max-returned-bytes in the ruler"
        )
    return document, QUERY_RUN_FIELDS


def answer_digest(body: str) -> str:
    """Digest a complete answer without the fields that differ between two equal answers."""
    answer, ignored = complete_answer(body)

    def stable(value: object) -> object:
        if isinstance(value, dict):
            fields = as_object(value, "answer")  # pyright: ignore[reportUnknownArgumentType]
            return {name: stable(item) for name, item in fields.items() if name not in ignored}
        if isinstance(value, list):
            return [stable(item) for item in as_list(value, "answer")]  # pyright: ignore[reportUnknownArgumentType]
        return value

    return "sha256:" + hashlib.sha256(json.dumps(stable(answer), sort_keys=True).encode()).hexdigest()


def this_machine() -> Machine:
    system = platform.system()
    cpuinfo = Path("/proc/cpuinfo")
    if system == "Darwin":
        processor = run([tool("sysctl"), "-n", "machdep.cpu.brand_string"], Path.cwd(), "MACHINE_UNKNOWN").strip()
    elif cpuinfo.is_file():
        names = [line.split(":", 1)[1].strip() for line in cpuinfo.read_text().splitlines() if line.startswith("model name")]
        processor = names[0] if names else platform.machine()
    else:
        processor = platform.machine()
    return Machine(system, platform.machine(), processor, os.cpu_count() or 1)


@dataclass(frozen=True, slots=True)
class Installation:
    """The installed Kast. It supplies the CLI and the coordinator of every measurement."""

    version: str
    commit: str
    runtime: str
    contract: Mapping[str, object]
    store: Path

    @property
    def plugin(self) -> Path:
        return self.store / "runtimes" / self.runtime / "components/plugins" / PLUGIN


def read_installation() -> Installation:
    """Read the installation below HOME. This needs no `kast` on PATH; a caller that runs `kast` requires it itself."""
    share = home() / ".local/share"
    delivered = share / "kast/installation/share/kast"
    if not delivered.is_dir():
        raise MeasurementError(f"MISSING_INSTALLATION: no installed Kast is at {delivered}; use install.sh or Homebrew")
    build = as_object(decode((delivered / "build-record.json").read_text(), "build-record.json"), "build-record.json")
    host = as_object(decode((delivered / "ide-host.json").read_text(), "ide-host.json"), "ide-host.json")
    store = share / "kast-workspaces"
    runtimes: list[str] = []
    for index, value in enumerate(as_list(field(build, "targets", "build-record.json"), "build-record.json.targets")):
        location = f"build-record.json.targets[{index}]"
        archive = as_object(field(as_object(value, location), "runtime", location), location)
        runtimes.append(text(archive, "sha256", location))
    present = [runtime for runtime in runtimes if (store / "runtimes" / runtime).is_dir()]
    if len(present) != 1:
        raise MeasurementError(f"MISSING_RUNTIME: {len(present)} runtimes of the installed build are in {store}; run `kast upgrade`")
    return Installation(
        version=text(build, "version", "build-record.json"),
        commit=text(build, "sourceRevision", "build-record.json"),
        runtime=present[0],
        contract=as_object(field(host, "requiredHostedContract", "ide-host.json"), "ide-host.json"),
        store=store,
    )


def require_same_contract(installation: Installation, plugin: Path) -> None:
    contract = plugin_contract(plugin)
    different = [name for name in CONTRACT_FIELDS if contract.get(name) != installation.contract.get(name)]
    if different:
        raise MeasurementError(
            f"CONTRACT_MISMATCH: this Host and the installed Kast {installation.version} differ in {', '.join(different)}. "
            "The CLI rejects the reads of such a Host after a few seconds, which looks like a fast run. "
            "Install a published build that has the same contract (`kast versions`, then `kast upgrade --commit SHA`), "
            "or on a Mac install the checkout with `mise run local-product` and measure with --installed."
        )


def build_inputs(repository: Path, commit: str) -> Mapping[str, str]:
    ids = run(["git", "rev-parse", *(f"{commit}:{path}" for path in BUILD_INPUTS)], repository, "UNKNOWN_COMMIT").split()
    return dict(zip(BUILD_INPUTS, ids, strict=True))


def fetch_commit(repository: Path, origin: str, commit: str, history: int) -> None:
    run(["git", "fetch", "--quiet", "--no-tags", f"--depth={history}", origin, commit], repository, "FETCH_FAILED")


def installed_source(installation: Installation, workspace: Path, origin: str) -> Source:
    known = subprocess.run(["git", "cat-file", "-e", f"{installation.commit}^{{commit}}"], cwd=workspace, capture_output=True, check=False)
    if known.returncode != 0:
        fetch_commit(workspace, origin, installation.commit, 1)
    return Source(SourceState.PUBLISHED, installation.commit, build_inputs(workspace, installation.commit), installation.version)


def checkout_source(checkout: Path, installation: Installation) -> Source:
    commit = run(["git", "rev-parse", "HEAD"], checkout, "UNKNOWN_CHECKOUT").strip()
    changed = run(["git", "status", "--porcelain", "--", *BUILD_INPUTS], checkout, "UNKNOWN_CHECKOUT")
    state = SourceState.UNCOMMITTED if changed.strip() else SourceState.CHECKOUT
    return Source(state, commit, build_inputs(checkout, commit), installation.version)


def build_plugin(checkout: Path, destination: Path) -> Path:
    """Build the Host of a checkout with two workers, and unpack it."""
    run(["./gradlew", "--console=plain", ":runtime:hosted:hostedPlugin", "--max-workers=2"], checkout, "BUILD_FAILED")
    archives = sorted((checkout / "kotlin/host/intellij/build/distributions").glob(f"{PLUGIN}-*.zip"), key=lambda path: path.stat().st_mtime)
    if not archives:
        raise MeasurementError("BUILD_FAILED: hostedPlugin made no archive")
    with zipfile.ZipFile(archives[-1]) as archive:
        archive.extractall(destination)
    return destination / PLUGIN


def cache_root() -> Path:
    base = Path(os.environ["XDG_CACHE_HOME"]) if os.environ.get("XDG_CACHE_HOME") else home() / ".cache"
    return base / "kast-host-work"


@contextmanager
def measurement_workspace(ruler: Ruler, origin: str) -> Iterator[Path]:
    """Lock the ruler's own clone, and give it exactly the ruler's commit and edit."""
    root = cache_root()
    root.mkdir(parents=True, exist_ok=True)
    workspace = root / ruler.workspace_name
    with (root / f"{ruler.workspace_name}.lock").open("w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise MeasurementError("WORKSPACE_BUSY: another measurement uses this ruler now; try again when it ends") from error
        if not (workspace / ".git").is_dir():
            workspace.mkdir(exist_ok=True)
            run(["git", "init", "--quiet"], workspace, "CLONE_FAILED")
        history = run(["git", "rev-list", "--all", "--count"], workspace, "CLONE_FAILED").strip()
        head = subprocess.run(["git", "rev-parse", "-q", "--verify", "HEAD"], cwd=workspace, capture_output=True, text=True, check=False)
        if head.stdout.strip() != ruler.commit or int(history) < ruler.history:
            fetch_commit(workspace, origin, ruler.commit, ruler.history)
            run(["git", "checkout", "--quiet", "--force", "--detach", ruler.commit], workspace, "CLONE_FAILED")
        with tempfile.NamedTemporaryFile("w", suffix=".patch") as patch:
            patch.write(ruler.patch)
            patch.flush()
            expected = {line.split(" b/", 1)[1] for line in ruler.patch.splitlines() if line.startswith("diff --git ")}
            status = run(["git", "status", "--porcelain"], workspace, "CLONE_FAILED").splitlines()
            applied = subprocess.run(["git", "apply", "--check", "--reverse", patch.name], cwd=workspace, capture_output=True, check=False)
            # An unchanged file keeps its time stamp, so the IDE index stays valid.
            if applied.returncode != 0 or {line[3:] for line in status} != expected:
                run(["git", "reset", "--hard", "--quiet"], workspace, "CLONE_FAILED")
                run(["git", "apply", patch.name], workspace, "PATCH_FAILED")
        yield workspace


@dataclass(frozen=True, slots=True)
class Container:
    """Kast's private state of the measurement workspace."""

    root: Path

    def _generation(self) -> Mapping[str, object]:
        return as_object(decode((self.root / "generation.json").read_text(), "generation.json"), "generation.json")

    @property
    def runtime(self) -> str:
        return text(self._generation(), "runtime", "generation.json")

    @property
    def profile(self) -> Path:
        """The state of the current Host. An upgrade gives the container a new generation, and the old state stays."""
        generation = self._generation()
        if field(generation, "generation", "generation.json") is None:
            return self.root
        return self.root / "generations" / text(generation, "generation", "generation.json")

    @property
    def plugin(self) -> Path:
        state = self.profile / "state/home"
        found = [
            path
            for pattern in (f".local/share/JetBrains/*/plugins/{PLUGIN}", f"Library/Application Support/JetBrains/*/plugins/{PLUGIN}")
            for path in state.glob(pattern)
        ]
        if len(found) != 1:
            raise MeasurementError(f"PLUGIN_LOCATION_UNKNOWN: {len(found)} copies of {PLUGIN} are in {state}")
        return found[0]

    def receipt_lines(self) -> frozenset[str]:
        """Every receipt line. The log file rotates, so each file of the series counts."""
        found: set[str] = set()
        for path in (self.profile / "state/log").glob("idea*.log"):
            with path.open(errors="replace") as lines:
                found.update(receipt_lines(lines))
        return frozenset(found)


def find_containers(store: Path, workspace: Path) -> tuple[Container, ...]:
    return tuple(
        Container(path.parent)
        for path in (store / "containers").glob("*/container.json")
        if as_object(decode(path.read_text(), path.name), path.name).get("workspace") == str(workspace.resolve())
    )


def _only(containers: tuple[Container, ...]) -> Container:
    if len(containers) != 1:
        raise MeasurementError(f"CONTAINER_UNKNOWN: Kast has {len(containers)} containers for the measurement workspace")
    return containers[0]


def _wait(kast: str, workspace: Path) -> None:
    run([kast, "workspace", "wait", "--workspace", str(workspace)], workspace, "HOST_NOT_READY")


def _stop(kast: str, workspace: Path) -> None:
    run([kast, "stop", "--workspace", str(workspace)], workspace, "STOP_FAILED")


def _new_receipts(container: Container, known: frozenset[str]) -> tuple[Receipt, ...]:
    """The receipts of one command. Older lines can have another format, so they are never parsed."""
    seen = -1
    while True:
        lines = container.receipt_lines() - known
        if len(lines) == seen:
            return tuple(parse_receipt(line) for line in sorted(lines))
        seen = len(lines)
        time.sleep(RECEIPT_SETTLE_SECONDS)


@dataclass(frozen=True, slots=True)
class Measurement:
    answer: str
    first: Pass
    repeat: Pass


def measure(ruler: Ruler, workspace: Path, installation: Installation, plugin: Path) -> Measurement:
    """Run the ruler two times on a fresh Host with `plugin`, and stop the Host at the end."""
    kast = tool("kast")
    require_same_contract(installation, plugin)
    wanted = tree_digest(plugin)
    containers = find_containers(installation.store, workspace)
    if not containers or _only(containers).runtime != installation.runtime:
        _wait(kast, workspace)
    container = _only(find_containers(installation.store, workspace))
    _stop(kast, workspace)
    if tree_digest(container.plugin) != wanted:
        target = container.plugin
        shutil.rmtree(target)
        shutil.copytree(plugin, target)
    try:
        _wait(kast, workspace)
        taken: dict[Phase, Pass] = {}
        answers: set[str] = set()
        processes: set[int] = set()
        for phase in Phase:
            known = container.receipt_lines()
            started = time.monotonic()
            body = run([kast, *ruler.arguments], workspace, "RULER_FAILED")
            wall = round((time.monotonic() - started) * 1000)
            answers.add(answer_digest(body))
            receipts = _new_receipts(container, known)
            processes.update(receipt.pid for receipt in receipts)
            taken[phase] = Pass(wall, total_work(receipts))
        if container.runtime != installation.runtime or tree_digest(container.plugin) != wanted:
            raise MeasurementError("HOST_REPLACED: Kast replaced the Host plugin during the measurement")
        if len(processes) != 1:
            raise MeasurementError(f"HOST_RESTARTED: {len(processes)} Host processes answered the ruler")
        if len(answers) != 1:
            raise MeasurementError("ANSWER_UNSTABLE: two runs of one build gave different answers")
        return Measurement(answers.pop(), taken[Phase.FIRST], taken[Phase.REPEAT])
    finally:
        _stop(kast, workspace)


