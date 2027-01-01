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
import shlex
import shutil
import subprocess
import threading
import time
import zipfile
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass, field, replace
from datetime import datetime
from fractions import Fraction
from pathlib import Path
from typing import assert_never

from subjects import HERE, CompiledControl, HarnessError, NoControl, Revision, Subject, add_policy, check_out, reader, require_tools, run, source_digest, subject_ids

from answer import Evidence, Judgement, LibraryFunction, NoLibraryCalls, Reply, Target, Verdict, encode_evidence, evidence_window, judge, presented
from decoding import ContractError, as_list, as_object, closed_object, decode, natural, positive, text
from host import MeasurementError, read_installation, this_machine

REPOSITORY = HERE.parents[1]
DESIGN = HERE / "design.json"
POLICIES = HERE / "policies"
DESIGN_KIND = "kast.first-answer.design.v1"
MANIFEST_KIND = "kast.first-answer.manifest.v1"
ANSWER_KIND = "kast.first-answer.answer.v1"
CHECK_KIND = "kast.first-answer.check.v1"
# Settings that can change an answer or its time, or that name the run. The manifest has no value of another variable.
RECORDED = ("CI", "JAVA_HOME", "LANG", "LC_ALL", "ImageOS", "ImageVersion", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")
# JVM options can hold the password of a proxy, so the manifest says only that they are set.
NAMED_ONLY = ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "GRADLE_OPTS")
# These can point Kast or Gradle to a store outside HOME, where the check of the empty stores does not look.
REFUSED = re.compile(r"^(GRADLE_USER_HOME|KAST_[A-Z0-9_]+)$")
SETTINGS = {"KAST_WORKSPACE_PREPARATION_WAIT": "indefinite", "HOMEBREW_NO_AUTO_UPDATE": "1"}
SAMPLE_SECONDS = 0.5
PAGE_LIMIT = 200
# A question to a Host that has answered before.
ASK_SECONDS = 600
INDEXING_PAUSE_SECONDS = 5


@dataclass(frozen=True, slots=True)
class Phase:
    """One command before the question, for each of its subjects."""

    name: str
    command: tuple[str, ...]
    subjects: frozenset[str]


@dataclass(frozen=True, slots=True)
class Platform:
    """One kind of machine. Times of two platforms are never combined or compared."""

    name: str
    # The label of the hosted runner.
    runner: str
    system: str
    architecture: str
    # The HOME of each trial, or RUNNER for the HOME of the machine. A Mac baseline is bound to the path of its home.
    home: str


@dataclass(frozen=True, slots=True)
class Baseline:
    """A published baseline, and the policy file that it was made with.

    Kast compares the files of the checkout with those of the producer before it uses the Gradle model. So the checkout of
    the trial has the same policy. It also names the Gradle tasks that the restore runs, and the heap of the Host.
    """

    reference: str
    policy: Path


@dataclass(frozen=True, slots=True)
class Baselines:
    """What the phases of one platform restore. Kast uses a restored index only with the build that made it."""

    build: str
    # The baseline of each subject that has one. The arm has no trials of another subject.
    subjects: Mapping[str, Baseline]


@dataclass(frozen=True, slots=True)
class Arm:
    # What each platform runs before the question. An arm has no trials on a platform that is absent here.
    phases: Mapping[str, tuple[Phase, ...]]
    # The baselines of each platform whose phases name `{baseline}`.
    baselines: Mapping[str, Baselines]
    # The index that the Host must say it started from. A restore that fell back to a cold start is not a trial of a restore.
    starts_from: str

    def runs(self, platform_: str, subject: str, build: str) -> bool:
        """Whether the arm has trials of the subject on the platform with this Kast build."""
        if platform_ not in self.phases:
            return False
        baselines = self.baselines.get(platform_)
        return baselines is None or (baselines.build == build and subject in baselines.subjects)


@dataclass(frozen=True, slots=True)
class Comparison:
    """The claim that the measurement tests: `candidate` is faster than `control`, for each platform and each subject.

    All claims together may be wrong by chance in one of `one_false_claim_in` measurements, so each has a part of that.
    """

    control: str
    candidate: str
    one_false_claim_in: int


@dataclass(frozen=True, slots=True)
class Design:
    digest: str
    trials: int
    revisions: tuple[Revision, ...]
    platforms: tuple[Platform, ...]
    arms: Mapping[str, Arm]
    comparison: Comparison
    empty_before: tuple[str, ...]
    phase_limit_seconds: int

    def claim_limit(self, subjects: int) -> Fraction:
        """The part of the error that belongs to the claim about one platform and one subject."""
        return Fraction(1, self.comparison.one_false_claim_in * len(self.platforms) * subjects)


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
        return received_bytes({name.strip(): int(values.split()[0]) for name, values in rows}, Path("/sys/class/net"))

    def watch(self) -> None:
        while not self.stopped.wait(SAMPLE_SECONDS):
            self.peak = max(self.peak, self.used_memory())


def received_bytes(counters: Mapping[str, int], interfaces: Path) -> int:
    """An Azure runner shows one network card twice: as `eth0`, and as a faster interface that has `eth0` as its master."""
    return sum(count for name, count in counters.items() if name != "lo" and not (interfaces / name / "master").exists())


def load_design() -> Design:
    body = DESIGN.read_text()
    where = "design.json"
    root = closed_object(
        decode(body, where), frozenset({"kind", "trials", "revisions", "platforms", "arms", "comparison", "emptyBefore", "phaseLimitSeconds"}), where
    )
    if text(root, "kind", where) != DESIGN_KIND:
        raise ContractError(f"{where}.kind: {DESIGN_KIND} is required")
    platforms: list[Platform] = []
    for name, value in as_object(root["platforms"], where).items():
        at = f"{where}.platforms.{name}"
        fields = closed_object(value, frozenset({"runner", "system", "architecture", "home"}), at)
        platforms.append(Platform(name, text(fields, "runner", at), text(fields, "system", at), text(fields, "architecture", at), text(fields, "home", at)))
    arms: dict[str, Arm] = {}
    for name, value in as_object(root["arms"], where).items():
        arm = closed_object(value, frozenset({"purpose", "phases", "baselines", "startsFrom"}), f"{where}.arms.{name}")
        phases: dict[str, tuple[Phase, ...]] = {}
        for target, items in as_object(arm["phases"], f"{where}.arms.{name}").items():
            if target not in {item.name for item in platforms}:
                raise ContractError(f"{where}.arms.{name}.phases: {target!r} is not a platform")
            phases[target] = decode_phases(items, f"{where}.arms.{name}.phases.{target}")
        baselines = {
            target: decode_baselines(item, f"{where}.arms.{name}.baselines.{target}")
            for target, item in as_object(arm["baselines"], f"{where}.arms.{name}").items()
        }
        restoring = {target for target, items in phases.items() if any("{baseline}" in word for phase in items for word in phase.command)}
        if restoring != set(baselines):
            raise ContractError(f"{where}.arms.{name}: the phases of {sorted(restoring)} name a baseline, and `baselines` has {sorted(baselines)}")
        arms[name] = Arm(phases, baselines, text(arm, "startsFrom", f"{where}.arms.{name}"))
    rule = closed_object(root["comparison"], frozenset({"control", "candidate", "oneFalseClaimIn"}), f"{where}.comparison")
    comparison = Comparison(text(rule, "control", where), text(rule, "candidate", where), positive(rule, "oneFalseClaimIn", where))
    if absent := {comparison.control, comparison.candidate} - set(arms):
        raise ContractError(f"{where}.comparison: {sorted(absent)} is not in the arms")
    for name, arm in arms.items():
        if alone := set(arm.phases) - set(arms[comparison.control].phases):
            raise ContractError(f"{where}.arms.{name}.phases: {sorted(alone)} have no trials of the control arm")
    if comparison.control == comparison.candidate:
        raise ContractError(f"{where}.comparison: {comparison.control!r} is not faster than itself")
    return Design(
        digest="sha256:" + hashlib.sha256(body.encode()).hexdigest(),
        trials=positive(root, "trials", where),
        revisions=tuple(Revision(item) for item in words(root["revisions"], where)),
        platforms=tuple(platforms),
        arms=arms,
        comparison=comparison,
        empty_before=words(root["emptyBefore"], where),
        phase_limit_seconds=positive(root, "phaseLimitSeconds", where),
    )


COMMIT = re.compile(r"[0-9a-f]{40}")
PINNED = re.compile(r"\S+@sha256:[0-9a-f]{64}")


def decode_baselines(value: object, where: str) -> Baselines:
    fields = closed_object(value, frozenset({"kastBuild", "subjects"}), where)
    build = text(fields, "kastBuild", where)
    named = as_object(fields["subjects"], f"{where}.subjects")
    if not named or not named.keys() <= set(subject_ids()):
        raise ContractError(f"{where}.subjects: {sorted(named)} must name one or more of {list(subject_ids())}")
    if COMMIT.fullmatch(build) is None:
        raise ContractError(f"{where}.kastBuild: a full commit is required")
    return Baselines(build, {name: decode_baseline(item, f"{where}.subjects.{name}") for name, item in named.items()})


def decode_baseline(value: object, where: str) -> Baseline:
    fields = closed_object(value, frozenset({"reference", "policy"}), where)
    reference, policy = text(fields, "reference", where), POLICIES / f"{text(fields, 'policy', where)}.json"
    if PINNED.fullmatch(reference) is None:
        raise ContractError(f"{where}.reference: a reference with a sha256 digest is required")
    if not policy.is_file():
        raise ContractError(f"{where}.policy: {policy.name} is not in {POLICIES.name}/")
    return Baseline(reference, policy)


def decode_phases(value: object, where: str) -> tuple[Phase, ...]:
    phases: list[Phase] = []
    for item in as_list(value, where):
        fields = closed_object(item, frozenset({"name", "command", "subjects"}), where)
        subjects = frozenset(words(fields["subjects"], where))
        if not subjects or not subjects <= set(subject_ids()):
            raise ContractError(f"{where}: subjects {sorted(subjects)} must name one or more of {list(subject_ids())}")
        phases.append(Phase(text(fields, "name", where), words(fields["command"], where), subjects))
    names = [phase.name for phase in phases]
    if len({*names, "answer", "repeat"}) != len(names) + 2:
        raise ContractError(f"{where}: {names} must differ, and cannot be answer or repeat; each names a file of the output")
    return tuple(phases)


def find_platform(design: Design, system: str, architecture: str) -> Platform:
    for platform_ in design.platforms:
        if (platform_.system, platform_.architecture) == (system, architecture):
            return platform_
    raise HarnessError(f"UNKNOWN_PLATFORM: {system} {architecture}; design.json has {[item.name for item in design.platforms]}")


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
    return {**os.environ, "PATH": path, **SETTINGS}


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


@dataclass(frozen=True, slots=True)
class Asked:
    """One question outside the clock, with its reply."""

    argv: tuple[str, ...]
    reply: Reply
    stderr: str
    # How often Kast first answered that it was indexing.
    indexing: int

    def encode(self) -> dict[str, object]:
        return {"argv": list(self.argv), "exit": self.reply.exit, "refusedWhileIndexing": self.indexing}


def is_indexing(reply: Reply) -> bool:
    """Kast refuses a question during indexing and names the remedy. The build checks write files that it then indexes."""
    try:
        document = as_object(decode(reply.stdout, "reply"), "reply").get("document")
        recovery = as_object(document, "reply").get("recovery")
        return as_object(recovery, "reply").get("kind") == "AFTER_INDEXING"
    except ContractError:
        return False


def ask(command: Sequence[str], cwd: Path, extra: Mapping[str, str] | None = None) -> Asked:
    """Ask outside the clock. Only the refusal that says to wait for the indexing is asked again."""
    deadline = time.monotonic() + ASK_SECONDS
    settings = {**environment(), **(extra or {})}
    indexing = 0
    while (left := deadline - time.monotonic()) > 0:
        try:
            done = subprocess.run(list(command), cwd=cwd, env=settings, capture_output=True, text=True, check=False, timeout=left)
        except subprocess.TimeoutExpired:
            break
        reply = Reply(done.returncode, done.stdout)
        if not is_indexing(reply):
            return Asked(tuple(command), reply, done.stderr, indexing)
        indexing += 1
        time.sleep(INDEXING_PAUSE_SECONDS)
    return Asked(tuple(command), Reply(124, ""), f"no answer in {ASK_SECONDS} seconds", indexing)


def replies(questions: Sequence[Asked]) -> tuple[Reply, ...]:
    return tuple(item.reply for item in questions)


def next_page(read: Sequence[Reply]) -> tuple[str, ...] | None:
    """The arguments that read the next page: first every row, then the evidence that no page of rows had space for."""
    try:
        bodies = [as_object(as_object(decode(reply.stdout, "page"), "page").get("document"), "page") for reply in read]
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


def audit(kast: Sequence[str], target: Target, checkout: Path, scope: Sequence[str] = ()) -> tuple[Asked, ...]:
    """Every page of the query that asks the question of `kast uses` again and also names its root, scope and columns."""
    return every_page(kast, ["--name", target.name, "--kind", "class", "--in", target.file, *scope], checkout)


def library_audit(kast: Sequence[str], subject: Subject, checkout: Path) -> tuple[Asked, ...]:
    """Every page of the question about the library function of the subject, or no page when the subject has none."""
    match subject.library:
        case NoLibraryCalls():
            return ()
        case LibraryFunction(package, name):
            return every_page(kast, ["--library", package, "--name", name], checkout)
        case _:
            assert_never(subject.library)


def every_page(kast: Sequence[str], declarations: Sequence[str], checkout: Path) -> tuple[Asked, ...]:
    """Each reference to the selected declarations, over as many replies as Kast needs."""
    pages = [ask([*kast, "query", *declarations, "--relation", "references", "--output", "occurrences", "--retain", "--json"], checkout)]
    asked: tuple[str, ...] = ()
    # The same request twice means that the last page did not advance; the judge then finds what is absent.
    while len(pages) < PAGE_LIMIT and (following := next_page(replies(pages))) is not None and following != asked:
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
HOST_JVM = re.compile(r"AppStarter - JVM: (.+)$")
# What the Host decided about the Gradle model that it found, at its first start. `CURRENT` starts no Gradle import.
MODEL = re.compile(r"kast_managed_import_reuse outcome=(\w+)")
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
        "environment": {name: value for name, value in sorted(environment().items()) if name in RECORDED or name in SETTINGS},
        "setWithoutValue": [name for name in NAMED_ONLY if name in os.environ],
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
    return {"version": installation.version, "commit": installation.commit, "runtimeSha256": installation.runtime, "ideBuild": ide, "command": command()}


def command() -> dict[str, str]:
    """The `kast` that the trial ran. On a Mac it comes from a Homebrew formula, which can change without a new Kast build."""
    found = shutil.which("kast", path=environment()["PATH"])
    if found is None:
        raise HarnessError("MISSING_TOOL: the arm installed no `kast` on PATH")
    program = Path(found).resolve()
    return {"path": str(program), "sha256": file_digest(program)}


def harness() -> dict[str, object]:
    """The commit of the harness and of the `install.sh` that the clock includes."""
    return {
        "commit": run(["git", "rev-parse", "HEAD"], REPOSITORY, "HARNESS_COMMIT_UNKNOWN").strip(),
        "changed": bool(run(["git", "status", "--porcelain", "--", str(HERE), "install.sh"], REPOSITORY, "HARNESS_COMMIT_UNKNOWN").strip()),
    }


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
    host = this_machine()
    where = find_platform(design, host.system, host.architecture)
    if where.name not in design.arms[arm].phases:
        raise HarnessError(f"NO_PHASES: design.json does not run the arm {arm} on {where.name}")
    if not COMMIT.fullmatch(build):
        raise HarnessError(f"INVALID_BUILD: {build!r}; give the full commit of a published Kast build")
    baselines = design.arms[arm].baselines.get(where.name)
    if baselines is not None and baselines.build != build:
        raise HarnessError(f"BASELINE_OF_ANOTHER_BUILD: Kast {baselines.build} made the baselines of {arm}, and the trial asks for {build}")
    restored = baselines.subjects.get(subject.id) if baselines else None
    if baselines is not None and restored is None:
        raise HarnessError(f"NO_BASELINE: design.json has no baseline of {subject.id} for {arm} on {where.name}")
    occupied = [name for name in design.empty_before if (home() / name).exists()]
    if occupied:
        raise HarnessError(f"STORE_NOT_EMPTY: {occupied} exist in {home()}; a trial needs a new machine or HOME")
    refused = sorted(name for name in os.environ if REFUSED.match(name))
    if refused:
        raise HarnessError(f"SETTINGS_NOT_NEUTRAL: unset {refused}; they can move a store or change Kast")
    require_tools(subject)
    out.mkdir(parents=True)
    check_out(subject, revision, checkout)
    tree = run(["git", "rev-parse", "HEAD^{tree}"], checkout, "TREE_UNKNOWN").strip()
    if restored is not None:
        add_policy(restored.policy, checkout)
    before = source_digest(checkout)
    record: dict[str, object] = {
        "kind": MANIFEST_KIND, "harness": harness(), "designDigest": design.digest, "platform": where.name, "arm": arm, "block": block,
        "subject": {
            "id": subject.id, "repository": subject.repository, "commit": subject.commit, "revision": revision.value,
            "tree": tree, "sourceDigest": before, "policy": restored.policy.stem if restored else "NONE",
            "keySha256": file_digest(subject.key_path(revision)),
        },
        "requestedBuild": build, "machine": machine(checkout), "toolchain": toolchain(subject, checkout),
        "paths": {"home": str(home()), "checkout": str(checkout)}, "emptyBefore": list(design.empty_before),
        # A trial that ends here, or during a phase, keeps this outcome. It is a failure with a record.
        "outcome": {"type": "UNFINISHED"}, "commands": [], "clock": {"startNs": 0, "stopNs": 0},
        "resources": asdict(NotMeasured(platform.system())), "host": {"type": "NO_HOST_LOG"}, "baseline": {}, "rateLimited": False,
    }
    keep(out, record)
    fill = {"{repository}": str(REPOSITORY), "{build}": build, **({"{baseline}": restored.reference} if restored else {})}
    plan = [(phase.name, tuple(expand(word, fill) for word in phase.command)) for phase in design.arms[arm].phases[where.name] if subject.id in phase.subjects]
    plan.append(("answer", tuple(uses_command(["kast"], subject.target))))

    linux = platform.system() == "Linux"
    sampler = Sampler(checkout, Sampler.used_memory() if linux else 0)
    watcher = threading.Thread(target=sampler.watch, daemon=True)
    received = Sampler.received() if linux else 0
    free = shutil.disk_usage(checkout).free
    if linux:
        watcher.start()
    commands: list[Command] = []
    for name, command in plan:
        commands.append(timed(name, command, checkout, design.phase_limit_seconds, out / "commands"))
        if commands[-1].exit != 0:
            break
    sampler.stopped.set()
    resources: Measured | NotMeasured = (
        Measured(sampler.peak, free - shutil.disk_usage(checkout).free, Sampler.received() - received) if linux else NotMeasured(platform.system())
    )
    clock = {"startNs": commands[0].start_ns, "stopNs": commands[-1].end_ns}
    record |= {"rateLimited": rate_limited(out / "commands"), "commands": [asdict(item) for item in commands], "clock": clock, "resources": asdict(resources), "baseline": baseline(checkout)}
    keep(out, record)

    answered = commands[-1].name == "answer"
    if answered:
        uses = Reply(commands[-1].exit, (out / "commands/answer.stdout").read_text())
        pages: tuple[Asked, ...] = ()
        library: tuple[Asked, ...] = ()
        if uses.exit == 0:
            repeat = timed("repeat", uses_command(["kast"], subject.target), checkout, ASK_SECONDS, out / "commands")
            pages = audit(["kast"], subject.target, checkout)
            library = library_audit(["kast"], subject, checkout)
            record |= {"repeat": asdict(repeat), "audit": [item.encode() for item in (*pages, *library)]}
        evidence = Evidence(uses, replies(pages), replies(library), before, source_digest(checkout))
        (out / "evidence.json").write_text(encode_evidence(evidence))
        judgement = judge_live(subject, revision, checkout, evidence)
        write_answer(out / "answer.json", subject, revision, judgement)
        record |= {
            "outcome": {"type": "JUDGED", "verdict": judgement.verdict.name, "detail": list(judgement.detail[:20])},
            "kast": installed(),
        }
    else:
        record["outcome"] = {"type": "PHASE_FAILED", "phase": commands[-1].name, "exit": commands[-1].exit}
    record["host"] = keep_host_logs(checkout, out)
    record["rateLimited"] = record["rateLimited"] is True or rate_limited(out / "host-log")
    keep(out, record)
    return record


RATE_LIMIT = re.compile(r"Too Many Requests|HTTP(?:/[0-9.]+)?(?: status)? 429|status code:? 429")


def rate_limited(directory: Path) -> bool:
    """Whether a server refused a download for its rate. Such a trial can be right and still be slower than the others.

    It finds only a refusal that a command or a log shows. The downloads of Kast itself try again without a message.
    """
    return any(RATE_LIMIT.search(path.read_text(errors="replace")) for path in directory.glob("*") if path.is_file())


def keep(out: Path, record: Mapping[str, object]) -> None:
    (out / "manifest.json").write_text(json.dumps(record, indent=2) + "\n")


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
    # The JDK of the Host and of its Gradle import differ from the `java` on PATH.
    jvm = next((match[1] for line in body.splitlines() if (match := HOST_JVM.search(line))), "ABSENT")
    model = next((match[1] for line in body.splitlines() if (match := MODEL.search(line))), "ABSENT")
    gradle = logs.parent / "gradle-home.json"
    return {"type": "HOST_LOG", "jvm": jvm, "gradleModel": model, "gradleHome": decode(gradle.read_text(), gradle.name) if gradle.is_file() else "ABSENT", "spans": [asdict(span) for span in spans], "filesQueuedForIndexing": queued}


def host_java(system: str) -> str:
    """The Java of the installed Host, below its runtime. A Control needs the Java version that the Host has."""
    match system:
        case "Linux":
            return "host/jbr/bin/java"
        case "Darwin":
            return "host/Kast.app/Contents/jbr/Contents/Home/bin/java"
        case _:
            raise HarnessError(f"UNKNOWN_PLATFORM: the harness does not know the place of the Host Java on {system}")


def ask_compiled(control: CompiledControl, subject: Subject, revision: Revision, checkout: Path, out: Path) -> dict[str, object]:
    """Ask both questions of the trial again, through the Control that the subject compiled and the scripts of its checkout."""
    try:
        installation = read_installation()
    except MeasurementError as error:
        raise HarnessError(str(error)) from error
    java = installation.store / "runtimes" / installation.runtime / host_java(platform.system())
    fill = {"{java}": str(java), "{checkout}": str(checkout)}
    launch = [expand(word, fill) for word in control.launch]
    # The recipe takes the Control as one program, so the arguments of the JVM need a file.
    launcher = out / "builds/compiled-kast"
    launcher.write_text(f'#!/bin/sh\nexec {shlex.join(launch)} "$@"\n')
    launcher.chmod(0o755)
    before = source_digest(checkout)
    uses = ask(uses_command([str(checkout / control.recipe)], subject.target), checkout, {"KAST_RECIPE_KAST": str(launcher)})
    pages = audit([str(launcher)], subject.target, checkout)
    library = library_audit([str(launcher)], subject, checkout)
    evidence = Evidence(uses.reply, replies(pages), replies(library), before, source_digest(checkout))
    (out / "builds/compiled-evidence.json").write_text(encode_evidence(evidence))
    judgement = judge_live(subject, revision, checkout, evidence)
    passed = judgement.verdict is Verdict.MATCHED
    return {
        "type": "JUDGED", "launch": launch, "questions": [item.encode() for item in (uses, *pages, *library)], "verdict": judgement.verdict.name,
        "detail": list(judgement.detail[:20]), "stderr": "" if passed else uses.stderr[-2000:], "passed": passed,
    }


def run_builds(subject: Subject, revision: Revision, checkout: Path, out: Path) -> dict[str, object]:
    """The build checks of the subject, after the trial and outside its clock. Then the compiled Control answers too."""
    design = load_design()
    results: list[dict[str, object]] = []
    for build in subject.builds:
        command = timed(build.name, build.command, checkout, design.phase_limit_seconds, out / "builds")
        produced = (checkout / build.produces).exists()
        results.append({"name": build.name, "argv": list(build.command), "exit": command.exit, "seconds": round((command.end_ns - command.start_ns) / 1e9, 1),
                        "produces": build.produces, "produced": produced, "passed": command.exit == 0 and produced})
    passed = all(item["passed"] is True for item in results)
    control: dict[str, object]
    match subject.compiled_control:
        case NoControl():
            control = {"type": "NOT_APPLICABLE"}
        case CompiledControl() as compiled:
            control = ask_compiled(compiled, subject, revision, checkout, out) if passed else {"type": "NOT_ASKED"}
            passed = passed and control.get("passed") is True
        case _:
            assert_never(subject.compiled_control)
    report: dict[str, object] = {"kind": CHECK_KIND, "passed": passed, "builds": results, "compiledControl": control}
    (out / "builds.json").write_text(json.dumps(report, indent=2) + "\n")
    return report


@dataclass(frozen=True, slots=True)
class Control:
    name: str
    required: Verdict
    judgement: Judgement

    @property
    def passed(self) -> bool:
        return self.judgement.verdict is self.required


def run_controls(subject: Subject, revision: Revision, checkout: Path, out: Path) -> tuple[Control, ...]:
    """Ask the live Host for answers that must not pass, and keep the result of each in controls.json."""
    target = subject.target
    digest = source_digest(checkout)
    uses = ask(uses_command(["kast"], target), checkout).reply
    pages = replies(audit(["kast"], target, checkout))
    library = replies(library_audit(["kast"], subject, checkout))
    whole = Evidence(uses, pages, library, digest, digest)
    narrow = ["--relation-in", str(Path(target.file).parent)]
    scoped = Evidence(
        ask([*uses_command(["kast"], target), *narrow], checkout).reply, replies(audit(["kast"], target, checkout, narrow)), library, digest, digest
    )
    other = next(item for item in Revision if item is not revision)
    stale = judge(whole, target, str(checkout), subject.key(other), [subject.key(revision)], reader(checkout))
    rows = [
        Control("the complete answer", Verdict.MATCHED, judge_live(subject, revision, checkout, whole)),
        Control("only the first page", Verdict.TRUNCATED, judge_live(subject, revision, checkout, replace(whole, pages=pages[:1]))),
        Control("a search of one directory", Verdict.WRONG_SCOPE, judge_live(subject, revision, checkout, scoped)),
        Control("the answer of the other revision", Verdict.STALE, stale),
    ]
    # Kast finds a new Groovy directory only when a Host starts: https://github.com/amichne/kast/issues/2096
    groovy = checkout / unread_directory(target) / "FirstAnswerControl.groovy"
    groovy.parent.mkdir(parents=True)
    groovy.write_text(f"class FirstAnswerControl {{ {target.qualified_identity} value }}\n")
    try:
        ask(["kast", "stop", "--workspace", str(checkout)], checkout)
        changed = source_digest(checkout)
        partial = Evidence(ask(uses_command(["kast"], target), checkout).reply, (), (), changed, changed)
        rows.append(Control("a Groovy use that Kast cannot read", Verdict.PARTIAL, judge_live(subject, revision, checkout, partial)))
    finally:
        shutil.rmtree(groovy.parent)
    rows += damaged_library(subject, revision, checkout, whole)
    body = {
        "kind": CHECK_KIND, "passed": all(item.passed for item in rows),
        "controls": [
            {"name": item.name, "required": item.required.name, "verdict": item.judgement.verdict.name, "detail": [row[:600] for row in item.judgement.detail[:5]]}
            for item in rows
        ],
    }
    out.mkdir(parents=True, exist_ok=True)
    (out / "controls.json").write_text(json.dumps(body, indent=2) + "\n")
    return tuple(rows)


# Gradle writes the libraries of common source sets here during the import, and only in the checkout itself.
COMMON_LIBRARIES = ".kotlin/metadata"


def damaged_library(subject: Subject, revision: Revision, checkout: Path, whole: Evidence) -> tuple[Control, ...]:
    """Put an empty archive in the place of each library of the common source sets, and ask again.

    An absent file would not do: Kast then runs the Gradle import again, which writes the file. The answer about the
    target stays complete, because no use of the target needs such a library.
    """
    match subject.library:
        case NoLibraryCalls():
            return ()
        case LibraryFunction():
            pass
        case _:
            assert_never(subject.library)
    kept, taken = checkout / COMMON_LIBRARIES, checkout.with_name(f"{checkout.name}-common-libraries")
    libraries = [path.relative_to(kept) for path in kept.rglob("*.klib")]
    if not libraries:
        raise HarnessError(f"NO_COMMON_LIBRARIES: {kept} has no library after the import")
    ask(["kast", "stop", "--workspace", str(checkout)], checkout)
    kept.rename(taken)
    try:
        for library in libraries:
            (kept / library).parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(kept / library, "w"):
                pass
        unread = replies(library_audit(["kast"], subject, checkout))
    finally:
        if kept.exists():
            shutil.rmtree(kept)
        taken.rename(kept)
    # The target question keeps its complete answer, so only the library question can give this verdict.
    return (Control("damaged libraries of the common source sets", Verdict.PARTIAL, judge_live(subject, revision, checkout, replace(whole, library=unread))),)


def unread_directory(target: Target) -> str:
    """The Groovy directory beside the Kotlin source root that holds the target."""
    packages = target.qualified_identity.count(".")
    source_root = Path(target.file).parents[packages]
    return str(source_root.with_name("groovy"))
