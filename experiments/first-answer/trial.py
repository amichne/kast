"""Run one trial: a fresh checkout, the arm's phases, and the first answer. Only this module has effects on the machine.

The clock starts immediately before the first phase and stops when the first `kast uses` ends. Work before the start
(the checkout, the check of the empty stores) and after the stop (the audit query, the logs) has no part in the time.
"""

from __future__ import annotations

import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import threading
import time
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass, field
from datetime import datetime
from pathlib import Path

from subjects import HERE, HarnessError, Revision, Subject, check_out, reader, require_tools, run, source_digest

from answer import Evidence, Judgement, Reply, Target, Verdict, encode_evidence, evidence_window, judge, presented
from decoding import ContractError, as_list, as_object, closed_object, decode, natural, positive, text
from host import MeasurementError, read_installation, this_machine

REPOSITORY = HERE.parents[1]
DESIGN = HERE / "design.json"
DESIGN_KIND = "kast.first-answer.design.v1"
MANIFEST_KIND = "kast.first-answer.manifest.v1"
ANSWER_KIND = "kast.first-answer.answer.v1"
# Settings that can change an answer or its time. Values of other variables are never recorded.
RECORDED_ENVIRONMENT = re.compile(r"^(CI|JAVA_HOME|LANG|LC_ALL|GRADLE_USER_HOME|GRADLE_OPTS|KAST_[A-Z_]+|ImageOS|ImageVersion)$")
SAMPLE_SECONDS = 0.5
PAGE_LIMIT = 200


@dataclass(frozen=True, slots=True)
class Phase:
    name: str
    command: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class Design:
    digest: str
    trials: int
    revisions: tuple[Revision, ...]
    arms: Mapping[str, tuple[Phase, ...]]
    empty_before: tuple[str, ...]
    phase_limit_seconds: int


@dataclass(frozen=True, slots=True)
class Command:
    name: str
    argv: tuple[str, ...]
    exit: int
    start_ns: int
    end_ns: int


@dataclass(frozen=True, slots=True)
class Span:
    """One stage that the Host reports in its log. Spans can overlap, so their sum is not a time."""

    name: str
    start_ms: int
    millis: int


@dataclass(frozen=True, slots=True)
class Measured:
    """Differences between the start and the stop of the clock, for the whole machine."""

    peak_used_bytes: int
    disk_bytes: int
    received_bytes: int
    type: str = "MEASURED"


@dataclass(frozen=True, slots=True)
class NotMeasured:
    platform: str
    type: str = "NOT_MEASURED"


@dataclass(slots=True)
class Sampler:
    """Watches memory, disk and network while the clock runs. /proc exists only on Linux."""

    disk: Path
    peak: int = 0
    stopped: threading.Event = field(default_factory=threading.Event)

    @staticmethod
    def used_memory() -> int:
        fields = {line.split(":")[0]: int(line.split()[1]) * 1024 for line in Path("/proc/meminfo").read_text().splitlines()}
        return fields["MemTotal"] - fields["MemAvailable"]

    @staticmethod
    def received() -> int:
        rows = [line.split(":", 1) for line in Path("/proc/net/dev").read_text().splitlines()[2:]]
        return sum(int(values.split()[0]) for name, values in rows if name.strip() != "lo")

    def watch(self) -> None:
        while not self.stopped.wait(SAMPLE_SECONDS):
            self.peak = max(self.peak, self.used_memory())


def load_design() -> Design:
    body = DESIGN.read_text()
    where = "design.json"
    root = closed_object(
        decode(body, where), frozenset({"kind", "trials", "revisions", "arms", "emptyBefore", "phaseLimitSeconds"}), where
    )
    if text(root, "kind", where) != DESIGN_KIND:
        raise ContractError(f"{where}.kind: {DESIGN_KIND} is required")
    arms: dict[str, tuple[Phase, ...]] = {}
    for name, value in as_object(root["arms"], where).items():
        arm = closed_object(value, frozenset({"purpose", "phases"}), f"{where}.arms.{name}")
        phases: list[Phase] = []
        for item in as_list(arm["phases"], f"{where}.arms.{name}"):
            fields = closed_object(item, frozenset({"name", "command"}), f"{where}.arms.{name}")
            phases.append(Phase(text(fields, "name", where), words(fields["command"], where)))
        arms[name] = tuple(phases)
    return Design(
        digest="sha256:" + hashlib.sha256(body.encode()).hexdigest(),
        trials=positive(root, "trials", where),
        revisions=tuple(Revision(item) for item in words(root["revisions"], where)),
        arms=arms,
        empty_before=words(root["emptyBefore"], where),
        phase_limit_seconds=positive(root, "phaseLimitSeconds", where),
    )


def words(value: object, location: str) -> tuple[str, ...]:
    found = as_list(value, location)
    if not found or not all(isinstance(item, str) and item for item in found):
        raise ContractError(f"{location}: a list of strings is required")
    return tuple(str(item) for item in found)


def home() -> Path:
    if "HOME" not in os.environ:
        raise HarnessError("MISSING_ENV: set HOME; Kast keeps its installation and workspaces below it")
    return Path(os.environ["HOME"])


def environment() -> dict[str, str]:
    """Every arm gets the same environment. The wait is unlimited, because the harness has its own limit."""
    path = f"{home() / '.local/bin'}{os.pathsep}{os.environ['PATH']}"
    return {**os.environ, "PATH": path, "KAST_WORKSPACE_PREPARATION_WAIT": "indefinite"}


def timed(name: str, argv: Sequence[str], cwd: Path, limit: int, output: Path) -> Command:
    """Run one command and keep its output. A command that exceeds `limit` ends with the exit code 124, as in `timeout`."""
    output.mkdir(parents=True, exist_ok=True)
    with (output / f"{name}.stdout").open("wb") as stdout, (output / f"{name}.stderr").open("wb") as stderr:
        start = time.monotonic_ns()
        try:
            code = subprocess.run(list(argv), cwd=cwd, env=environment(), stdout=stdout, stderr=stderr, timeout=limit, check=False).returncode
        except subprocess.TimeoutExpired:
            code = 124
        except FileNotFoundError:
            code = 127
        return Command(name, tuple(argv), code, start, time.monotonic_ns())


def uses_command(kast: Sequence[str], target: Target) -> list[str]:
    return [*kast, "uses", "--name", target.name, "--file", target.file, "--line", str(target.line), "--json"]


def ask(command: Sequence[str], cwd: Path) -> Reply:
    done = subprocess.run(list(command), cwd=cwd, env=environment(), capture_output=True, text=True, check=False)
    return Reply(done.returncode, done.stdout)


def next_page(replies: Sequence[Reply]) -> tuple[str, ...] | None:
    """The arguments that read the next page: first every row, then the evidence that no page of rows had space for."""
    try:
        bodies = [as_object(as_object(decode(reply.stdout, "page"), "page").get("document"), "page") for reply in replies]
        last = bodies[-1]
        windows = [evidence_window(body, "page") for body in bodies]
        held = presented((start, end) for start, end, _ in windows)
        if isinstance(cursor := last.get("next_cursor"), int):
            position = ("--cursor", str(cursor))
        elif held < windows[-1][2]:
            # An answer that fits in one reply has no row window.
            rows = (
                natural(as_object(last["row_window"], "page"), "total", "page")
                if "row_window" in last
                else len(as_list(last.get("items"), "page"))
            )
            position = ("--cursor", str(rows), "--evidence-cursor", str(held))
        else:
            return None
        return "--ref", text(as_object(last.get("retention"), "page"), "reference", "page"), *position
    except ContractError:
        return None


def audit(kast: Sequence[str], target: Target, checkout: Path, scope: Sequence[str] = ()) -> tuple[Reply, ...]:
    """Every page of the query that asks the question of `kast uses` again and also names its root, scope and columns."""
    pages = [ask([
        *kast, "query", "--name", target.name, "--kind", "class", "--in", target.file, "--relation", "references", *scope,
        "--output", "occurrences", "--retain", "--json",
    ], checkout)]
    asked: tuple[str, ...] = ()
    # The same request twice means that the last page did not advance; the judge then finds what is absent.
    while len(pages) < PAGE_LIMIT and (following := next_page(pages)) is not None and following != asked:
        asked = following
        pages.append(ask([*kast, "result", "read", *following, "--output", "occurrences", "--json"], checkout))
    return tuple(pages)


def judge_live(subject: Subject, revision: Revision, checkout: Path, evidence: Evidence) -> Judgement:
    others = [subject.key(item) for item in Revision if item is not revision]
    return judge(evidence, subject.target, str(checkout), subject.key(revision), others, reader(checkout))


def host_logs(checkout: Path) -> Path | None:
    """The log directory of the Host that owns `checkout`."""
    for container in sorted((home() / ".local/share/kast-workspaces/containers").glob("*/container.json")):
        if as_object(decode(container.read_text(), "container.json"), "container.json").get("workspace") == str(checkout):
            logs = container.parent / "state/log"
            return logs if logs.is_dir() else None
    return None


STAMP = re.compile(r"^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d,\d{3}) ")
INDEXED = re.compile(r"Unindexed files update took (\d+)ms")
QUEUED = re.compile(r"Scanning completed for .*number of files for indexing: (\d+)")


def host_spans(log: str) -> tuple[tuple[Span, ...], int]:
    """The stages of one Host start, relative to its first line, and the number of files that it queued for indexing."""
    first: int | None = None
    imports: list[int] = []
    spans: list[Span] = []
    queued = 0
    for line in log.splitlines():
        stamp = STAMP.match(line)
        if stamp is None:
            continue
        moment = round(datetime.strptime(stamp[1], "%Y-%m-%d %H:%M:%S,%f").timestamp() * 1000)
        if first is None:
            first = moment
        at = moment - first
        if "RESOLVE_PROJECT" in line and line.endswith("is started"):
            imports.append(at)
        elif "RESOLVE_PROJECT" in line and line.endswith("is finished") and imports:
            started = imports.pop()
            spans.append(Span("gradle-import", started, at - started))
        elif indexed := INDEXED.search(line):
            if int(indexed[1]) >= 100:
                spans.append(Span("indexing", at - int(indexed[1]), int(indexed[1])))
        elif scanned := QUEUED.search(line):
            queued += int(scanned[1])
    return tuple(spans), queued


def file_digest(path: Path) -> str:
    return "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest() if path.is_file() else "ABSENT"


def toolchain(subject: Subject, checkout: Path) -> dict[str, object]:
    properties = (checkout / "gradle/wrapper/gradle-wrapper.properties").read_text()
    distribution = re.search(r"^distributionUrl=(.*)$", properties, re.MULTILINE)
    java = subprocess.run(["java", "-version"], capture_output=True, text=True, check=False) if shutil.which("java") else None
    versions = [line for line in java.stderr.splitlines() if not line.startswith("Picked up")] if java else ["ABSENT"]
    return {
        "java": versions,
        "required": {tool: run([tool, "--version"], checkout, "MISSING_TOOL").strip() for tool in subject.requires},
        "gradleDistribution": distribution[1].replace("\\", "") if distribution else "ABSENT",
        "wrapperJarSha256": file_digest(checkout / "gradle/wrapper/gradle-wrapper.jar"),
        "gradlePropertiesSha256": file_digest(checkout / "gradle.properties"),
        "environment": {name: value for name, value in sorted(os.environ.items()) if RECORDED_ENVIRONMENT.match(name)},
    }


def machine(checkout: Path) -> dict[str, object]:
    disk = shutil.disk_usage(checkout)
    memory = os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES")
    return {**asdict(this_machine()), "release": platform.release(), "ramBytes": memory, "diskBytes": disk.total, "freeBytes": disk.free}


def installed() -> dict[str, object]:
    installation = read_installation()
    # The Host reports its IDE build in one product file, whose place differs between Linux and macOS.
    products = sorted((installation.store / "runtimes" / installation.runtime).rglob("product-info.json"))
    ide = as_object(decode(products[0].read_text(), "product-info.json"), "product-info.json").get("buildNumber") if products else "ABSENT"
    return {"version": installation.version, "commit": installation.commit, "runtimeSha256": installation.runtime, "ideBuild": ide}


def baseline(checkout: Path) -> dict[str, object]:
    """What a restored baseline says about each component, and what the workspace says about its index.

    The contracts of #2080 and of the Host own these documents, so the manifest keeps them unread. A receipt alone does
    not prove that the Host used the index: the workspace record names the snapshot that it started from.
    """
    logs = host_logs(checkout)
    documents = {
        "receipt": home() / ".local/share/kast-workspaces/shared/baselines/receipt.json",
        "workspaceSeed": (logs.parent if logs else checkout / "no-host") / "workspace-seed.json",
    }
    return {name: decode(path.read_text(), path.name) if path.is_file() else "ABSENT" for name, path in documents.items()}


def run_trial(subject: Subject, revision: Revision, arm: str, block: int, build: str, checkout: Path, out: Path) -> dict[str, object]:
    design = load_design()
    if arm not in design.arms:
        raise HarnessError(f"UNKNOWN_ARM: {arm}; design.json has {sorted(design.arms)}")
    if not re.fullmatch(r"[0-9a-f]{40}", build):
        raise HarnessError(f"INVALID_BUILD: {build!r}; give the full commit of a published Kast build")
    occupied = [name for name in design.empty_before if (home() / name).exists()]
    if occupied:
        raise HarnessError(f"STORE_NOT_EMPTY: {occupied} exist in {home()}; a trial needs a new machine or HOME")
    require_tools(subject)
    out.mkdir(parents=True)
    check_out(subject, revision, checkout)
    before = source_digest(checkout)
    record: dict[str, object] = {
        "kind": MANIFEST_KIND, "designDigest": design.digest, "arm": arm, "block": block,
        "subject": {
            "id": subject.id, "repository": subject.repository, "commit": subject.commit, "revision": revision.value,
            "tree": run(["git", "rev-parse", "HEAD^{tree}"], checkout, "TREE_UNKNOWN").strip(), "sourceDigest": before,
            "keySha256": file_digest(subject.key_path(revision)),
        },
        "requestedBuild": build, "machine": machine(checkout), "toolchain": toolchain(subject, checkout),
        "paths": {"home": str(home()), "checkout": str(checkout)}, "emptyBefore": list(design.empty_before),
    }
    fill = {"{repository}": str(REPOSITORY), "{build}": build}
    plan = [Phase(phase.name, tuple(expand(word, fill) for word in phase.command)) for phase in design.arms[arm]]
    plan.append(Phase("answer", tuple(uses_command(["kast"], subject.target))))

    linux = platform.system() == "Linux"
    sampler = Sampler(checkout, Sampler.used_memory() if linux else 0)
    watcher = threading.Thread(target=sampler.watch, daemon=True)
    received = Sampler.received() if linux else 0
    free = shutil.disk_usage(checkout).free
    if linux:
        watcher.start()
    commands: list[Command] = []
    for phase in plan:
        commands.append(timed(phase.name, phase.command, checkout, design.phase_limit_seconds, out / "commands"))
        if commands[-1].exit != 0:
            break
    sampler.stopped.set()
    resources: Measured | NotMeasured = (
        Measured(sampler.peak, free - shutil.disk_usage(checkout).free, Sampler.received() - received) if linux else NotMeasured(platform.system())
    )
    clock = {"startNs": commands[0].start_ns, "stopNs": commands[-1].end_ns}
    record |= {"commands": [asdict(item) for item in commands], "clock": clock, "resources": asdict(resources), "baseline": baseline(checkout)}

    answered = commands[-1].name == "answer"
    if answered:
        uses = Reply(commands[-1].exit, (out / "commands/answer.stdout").read_text())
        repeat = timed("repeat", uses_command(["kast"], subject.target), checkout, design.phase_limit_seconds, out / "commands")
        evidence = Evidence(uses, audit(["kast"], subject.target, checkout), before, source_digest(checkout))
        (out / "evidence.json").write_text(encode_evidence(evidence))
        judgement = judge_live(subject, revision, checkout, evidence)
        write_answer(out / "answer.json", subject, revision, judgement)
        record |= {
            "outcome": {"type": "JUDGED", "verdict": judgement.verdict.name, "detail": list(judgement.detail[:20])},
            "repeatMillis": (repeat.end_ns - repeat.start_ns) // 1_000_000,
            "kast": installed(),
        }
    else:
        record["outcome"] = {"type": "PHASE_FAILED", "phase": commands[-1].name, "exit": commands[-1].exit}
    record["host"] = keep_host_logs(checkout, out)
    (out / "manifest.json").write_text(json.dumps(record, indent=2) + "\n")
    return record


def expand(word: str, values: Mapping[str, str]) -> str:
    for name, value in values.items():
        word = word.replace(name, value)
    return word


def write_answer(path: Path, subject: Subject, revision: Revision, judgement: Judgement) -> None:
    """The answer without the tokens that differ between two equal answers."""
    counts: dict[str, int] = {}
    for site in judgement.sites:
        counts[site.category.value] = counts.get(site.category.value, 0) + 1
    body = {
        "kind": ANSWER_KIND, "subject": subject.id, "revision": revision.value, "target": asdict(subject.target),
        "scope": "WORKSPACE, PRODUCTION_AND_TEST, no generated source, no library", "verdict": judgement.verdict.name,
        "counts": counts, "sites": [site.encode() for site in judgement.sites],
    }
    path.write_text(json.dumps(body, indent=1) + "\n")


def keep_host_logs(checkout: Path, out: Path) -> dict[str, object]:
    logs = host_logs(checkout)
    if logs is None:
        return {"type": "NO_HOST_LOG"}
    shutil.copytree(logs, out / "host-log", ignore=shutil.ignore_patterns("telemetry", "indexing-diagnostic"))
    current = logs / "idea.log"
    body = current.read_text(errors="replace") if current.is_file() else ""
    spans, queued = host_spans(body)
    limited = any("Too Many Requests" in path.read_text(errors="replace") for path in logs.glob("*.log"))
    return {"type": "HOST_LOG", "spans": [asdict(span) for span in spans], "filesQueuedForIndexing": queued, "registryRateLimited": limited}


def compiled_control(subject: Subject) -> list[str]:
    try:
        installation = read_installation()
    except MeasurementError as error:
        raise HarnessError(str(error)) from error
    runtime = str(installation.store / "runtimes" / installation.runtime)
    return [expand(word, {"{runtime}": runtime}) for word in subject.compiled_control]


def run_builds(subject: Subject, revision: Revision, checkout: Path, out: Path) -> dict[str, object]:
    """The build checks of the subject, after the trial and outside its clock. Then the compiled Control asks the question again."""
    design = load_design()
    results: list[dict[str, object]] = []
    for build in subject.builds:
        command = timed(build.name, build.command, checkout, design.phase_limit_seconds, out / "builds")
        produced = (checkout / build.produces).exists()
        results.append({"name": build.name, "argv": list(build.command), "exit": command.exit, "seconds": round((command.end_ns - command.start_ns) / 1e9, 1),
                        "produces": build.produces, "produced": produced, "passed": command.exit == 0 and produced})
    report: dict[str, object] = {"builds": results, "compiledControl": {"type": "NOT_APPLICABLE"}}
    if subject.compiled_control:
        kast = compiled_control(subject)
        before = source_digest(checkout)
        evidence = Evidence(ask(uses_command(kast, subject.target), checkout), audit(kast, subject.target, checkout), before, source_digest(checkout))
        judgement = judge_live(subject, revision, checkout, evidence)
        report["compiledControl"] = {"type": "JUDGED", "argv": kast, "verdict": judgement.verdict.name, "detail": list(judgement.detail[:20])}
    out.mkdir(parents=True, exist_ok=True)
    (out / "builds.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


def run_controls(subject: Subject, revision: Revision, checkout: Path) -> list[tuple[str, Verdict, Judgement]]:
    """Ask the live Host for answers that must not pass. Each row has its name, the required verdict and the real one."""
    target = subject.target
    digest = source_digest(checkout)
    uses = ask(uses_command(["kast"], target), checkout)
    pages = audit(["kast"], target, checkout)
    whole = Evidence(uses, pages, digest, digest)
    narrow = ["--relation-in", str(Path(target.file).parent)]
    scoped = Evidence(ask([*uses_command(["kast"], target), *narrow], checkout), audit(["kast"], target, checkout, narrow), digest, digest)
    other = next(item for item in Revision if item is not revision)
    stale = judge(whole, target, str(checkout), subject.key(other), [subject.key(revision)], reader(checkout))
    rows = [
        ("the complete answer", Verdict.MATCHED, judge_live(subject, revision, checkout, whole)),
        ("only the first page", Verdict.TRUNCATED, judge_live(subject, revision, checkout, Evidence(uses, pages[:1], digest, digest))),
        ("a search of one directory", Verdict.WRONG_SCOPE, judge_live(subject, revision, checkout, scoped)),
        ("the answer of the other revision", Verdict.STALE, stale),
    ]
    # Kast finds a new Groovy directory only when a Host starts: https://github.com/amichne/kast/issues/2096
    groovy = checkout / unread_directory(target) / "FirstAnswerControl.groovy"
    groovy.parent.mkdir(parents=True)
    groovy.write_text(f"class FirstAnswerControl {{ {target.qualified_identity} value }}\n")
    try:
        ask(["kast", "stop", "--workspace", str(checkout)], checkout)
        changed = source_digest(checkout)
        partial = Evidence(ask(uses_command(["kast"], target), checkout), (), changed, changed)
        rows.append(("a Groovy use that Kast cannot read", Verdict.PARTIAL, judge_live(subject, revision, checkout, partial)))
    finally:
        shutil.rmtree(groovy.parent)
    return rows


def unread_directory(target: Target) -> str:
    """The Groovy directory beside the Kotlin source root that holds the target."""
    packages = target.qualified_identity.count(".")
    source_root = Path(target.file).parents[packages]
    return str(source_root.with_name("groovy"))
