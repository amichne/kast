"""Produce a Kast baseline on one machine, restore it on another, and judge the answers.

    mac_baseline.py open     --subject S                    clone the subject and start the clock
    mac_baseline.py produce  --subject S --output DIR       prepare from nothing, export the baseline
    mac_baseline.py answer   --subject S --arm ARM [--baseline DIR] [--foreign DIR]
    mac_baseline.py reject   --baseline DIR --foreign DIR   require that wrong imports are refused
    mac_baseline.py report   DIR                            compare the evidence of all jobs

Settings, all required unless a default is named:
    MAC_BASELINE_HOME      the HOME of Kast, equal on the producer and the consumer
    MAC_BASELINE_CHECKOUT  the path of the subject checkout, which can differ
    MAC_BASELINE_EVIDENCE  the directory that receives the evidence
    MAC_BASELINE_BUILD     the main commit of the Kast build to install
    MAC_BASELINE_BLOCK     `hosts` blocks the artifact hosts in /etc/hosts for the offline checks; default `off`
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import shutil
import sys
import time
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import assert_never

from answers import CompleteAnswer, Place, Question, Refused, ShapeError, Subject, as_list, as_object, judge, load_subject, member, text
from machine import Clock, ExperimentError, MemorySampler, attempt, describe, pipe, run, tool

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parents[1]
# Allowed paths of a Gradle home. Everything else stays behind, above all `cc-keystore`,
# `gradle.properties` and `init.d`, which can hold credentials or run code.
CONTRACT_PARTS = ("wrapper/dists", "caches/modules-2", "caches/*/transforms", "caches/*/generated-gradle-jars")
# Other outputs of Gradle. The baseline contract omits them.
DERIVED_PARTS = ("caches/jars-*", "caches/*/kotlin-dsl")
ARTIFACT_HOSTS = (
    "repo.maven.apache.org", "repo1.maven.org", "plugins.gradle.org", "plugins-artifacts.gradle.org", "services.gradle.org",
    "downloads.gradle.org", "cache-redirector.jetbrains.com", "download.jetbrains.com", "www.jetbrains.com",
    "dl.google.com", "maven.google.com", "api.foojay.io", "github.com", "objects.githubusercontent.com",
    "release-assets.githubusercontent.com", "raw.githubusercontent.com",
)


@dataclass(frozen=True)
class Restored:
    """The files of a baseline that an arm restores."""

    gradle: tuple[str, ...]
    index: str
    foreign_gradle: bool = False


class Arm(StrEnum):
    COLD = "cold"
    INDEX = "index"  # contract paths and the portable index: Gradle still imports the build
    MODEL = "model"  # contract paths, the index and the private Gradle model
    PROJECT = "project"  # as MODEL, with the derived paths
    LINUX_GRADLE = "linux-gradle"  # as INDEX, with a Gradle home that Linux produced

    @property
    def restored(self) -> Restored | None:
        match self:
            case Arm.COLD:
                return None
            case Arm.INDEX:
                return Restored(("gradle.tar.zst",), "index.zip")
            case Arm.MODEL:
                return Restored(("gradle.tar.zst",), "project.zip")
            case Arm.PROJECT:
                return Restored(("gradle.tar.zst", "derived.tar.zst"), "project.zip")
            case Arm.LINUX_GRADLE:
                return Restored(("gradle.tar.zst",), "index.zip", foreign_gradle=True)
            case _:
                assert_never(self)


class AnswerCheck(StrEnum):
    """What each answer job must show. An absent check is a failure, because a job can stop between two of them."""

    FIRST = "first answer is complete"
    EDIT = "an edit replaces exactly the known use"
    STOP = "the answer after a stop is equal"
    SIBLING = "the answer in a sibling worktree is equal"
    SECOND = "a second question has a complete answer"
    SECOND_SIBLING = "the second answer in a sibling worktree is equal"


class RejectCheck(StrEnum):
    """What the refusal job must show."""

    OTHER_HOME = "another home names both paths"
    OTHER_PLATFORM = "a Linux index names only the storage"
    NO_SUCCESS = "every import fails"
    NO_SEED = "no import writes a seed"
    ADMITTED = "the same archive is admitted at the equal home"


type Checks = Mapping[AnswerCheck, bool] | Mapping[RejectCheck, bool] | Mapping[str, object]


def unproved(required: type[AnswerCheck] | type[RejectCheck], checks: Checks) -> list[str]:
    """The checks without a positive result. Keys of a check type and the names in an evidence file compare equal."""
    proved = {str(check) for check, good in checks.items() if good is True}
    return [check.value for check in required if check.value not in proved]


@dataclass(frozen=True)
class Settings:
    home: Path
    checkout: Path
    evidence: Path
    build: str

    @staticmethod
    def read() -> Settings:
        def required(name: str) -> str:
            value = os.environ.get(name, "")
            if not value:
                raise ExperimentError(f"MISSING_ENV: set {name}; the head of mac_baseline.py describes it")
            return value

        return Settings(
            home=Path(required("MAC_BASELINE_HOME")), checkout=Path(required("MAC_BASELINE_CHECKOUT")),
            evidence=Path(required("MAC_BASELINE_EVIDENCE")), build=required("MAC_BASELINE_BUILD"),
        )

    @property
    def store(self) -> Path:
        return self.home / ".local/share/kast-workspaces"

    @property
    def gradle(self) -> Path:
        return self.store / "shared/gradle"

    @property
    def clock_file(self) -> Path:
        return self.evidence / "clock"


@dataclass(frozen=True)
class Kast:
    executable: str
    home: Path

    @property
    def environment(self) -> Mapping[str, str]:
        kept = {name: value for name, value in os.environ.items() if name not in ("GRADLE_USER_HOME", "XDG_DATA_HOME")}
        return {**kept, "HOME": str(self.home), "KAST_WORKSPACE_PREPARATION_WAIT": "indefinite"}

    def run(self, checkout: Path, *arguments: str) -> str:
        return run((self.executable, *arguments), checkout, self.environment)

    def identity(self, build: str) -> dict[str, str]:
        """The product that gave a result: `install` proved the commit, and the command names its version."""
        return {"commit": build, "version": self.run(REPOSITORY, "--version").strip()}

    def prepare(self, checkout: Path) -> None:
        """Import and index the checkout, so that the phases separate this work from the query."""
        _ = self.run(checkout, "config", "show", "--workspace", str(checkout), "--json")
        _ = self.run(checkout, "workspace", "wait", "--workspace", str(checkout), "--wait", "indefinite")

    def ask(self, checkout: Path, question: Question, known: Place) -> CompleteAnswer | Refused:
        done = attempt(
            (self.executable, "uses", "--name", question.name, "--file", question.target.file,
             "--line", str(question.target.line), "--json"), checkout, self.environment,
        )
        if done.status != 0:
            print(done.stderr[-3000:], file=sys.stderr)
        return judge(done.stdout, known)


def private_directory(path: Path) -> None:
    """Make a directory and its absent parents with mode 700, the only mode that Kast admits in its store."""
    for directory in (*reversed(path.parents), path):
        if not directory.exists():
            directory.mkdir(mode=0o700)


def install(home: Path, build: str) -> Kast:
    private_directory(home)
    share = home / ".local/share"
    private_directory(share)
    match platform.system():
        case "Darwin":
            brew = tool("brew")
            listed = run((brew, "list", "--formula", "-1"), REPOSITORY).split()
            if "kast" not in listed:
                _ = run((brew, "install", "amichne/tap/kast"), REPOSITORY, {**os.environ, "HOMEBREW_NO_AUTO_UPDATE": "1"})
            kast = Kast(str(Path(run((brew, "--prefix"), REPOSITORY).strip()) / "bin/kast"), home)
            _ = kast.run(REPOSITORY, "install", "--commit", build)
        case "Linux":
            kast = Kast(str(home / ".local/bin/kast"), home)
            _ = run((tool("bash"), "install.sh", "--commit", build), REPOSITORY, kast.environment)
        case other:
            raise ExperimentError(f"UNSUPPORTED_SYSTEM: {other}")
    receipt = as_object(json.loads((share / "kast/management.json").read_text()), "management.json")
    installed = text(as_object(member(receipt, "product", "management.json"), "product"), "sourceRevision", "product")
    if installed != build:
        raise ExperimentError(f"BUILD_MISMATCH: installed {installed}, expected {build}")
    return kast


def open_subject(settings: Settings, subject: Subject) -> None:
    git = tool("git")
    if settings.home.exists() or settings.checkout.exists():
        raise ExperimentError(f"NOT_FRESH: {settings.home} or {settings.checkout} exists")
    settings.checkout.parent.mkdir(parents=True, exist_ok=True)
    settings.evidence.mkdir(parents=True, exist_ok=True)
    _ = run((git, "clone", "--quiet", subject.repository, str(settings.checkout)), REPOSITORY)
    _ = run((git, "checkout", "--quiet", "--detach", subject.revision), settings.checkout)
    _ = settings.clock_file.write_text(str(time.time()))


def container(settings: Settings, checkout: Path) -> Path:
    for record in sorted(settings.store.glob("containers/*/container.json")):
        if as_object(json.loads(record.read_text()), str(record)).get("workspace") == str(checkout.resolve()):
            return record.parent
    raise ExperimentError(f"MISSING_WORKSPACE: Kast recorded no workspace for {checkout}")


def queued(log: Path) -> dict[str, int]:
    """The files that each IntelliJ scan queued for indexing, by class, and the number of scans that this read."""
    counts = {"scans": 0, "library": 0, "jdk": 0, "module": 0, "other": 0}
    for path in sorted(log.glob("indexing-diagnostic/**/diagnostic-*.json")):
        history = as_object(as_object(json.loads(path.read_text()), path.name).get("projectIndexingActivityHistory", {}), path.name)
        for raw in as_list(history.get("scanningStatistics") or [], path.name):
            entry = as_object(raw, path.name)
            provider = str(entry.get("providerName", ""))
            files = entry.get("numberOfFilesForIndexing", 0)
            kind = next((kind for prefix, kind in (("Library ", "library"), ("JDK ", "jdk"), ("Module ", "module"))
                         if provider.startswith(prefix)), "other")
            counts[kind] += files if isinstance(files, int) else 0
            counts["scans"] += 1
    return counts


def host_facts(settings: Settings, checkout: Path) -> dict[str, object]:
    state = container(settings, checkout) / "state"
    log = state / "log/idea.log"
    lines = log.read_text(errors="replace").splitlines() if log.is_file() else []
    seed = state / "workspace-seed.json"
    markers = ("kast_managed_import_reuse", "kast_gradle_model_relocation")
    return {
        "seed": json.loads(seed.read_text()) if seed.is_file() else "ABSENT",
        "outcomes": [line[line.index(marker):][:300] for line in lines for marker in markers if marker in line],
        "queued": queued(state / "log"),
    }


def keep_logs(settings: Settings) -> None:
    for state in sorted(settings.store.glob("containers/*/state")):
        kept = settings.evidence / "logs" / state.parent.name[:12]
        if (state / "log").is_dir():
            _ = shutil.copytree(state / "log", kept, dirs_exist_ok=True)


def sizes(paths: Sequence[Path]) -> dict[str, int]:
    return {path.name: path.stat().st_size for path in paths if path.is_file()}


@dataclass(frozen=True)
class Selection:
    """The allowed parts of one Gradle home, and the command that writes them as a tar stream."""

    parts: tuple[str, ...]
    write: tuple[str, ...]


def select_gradle(gradle: Path, allowed: Sequence[str]) -> Selection:
    found = {pattern: sorted(path.relative_to(gradle).as_posix() for path in gradle.glob(pattern)) for pattern in allowed}
    parts = tuple(part for matches in found.values() for part in matches)
    if not all(found.values()):
        raise ExperimentError(f"GRADLE_HOME_INCOMPLETE: found only {parts} below {gradle}")
    return Selection(parts, (tool("tar"), "--format", "pax", "--exclude", "*.lock", "-cf", "-", "-C", str(gradle), *parts))


def receive_gradle(gradle: Path) -> tuple[str, ...]:
    """Make the Gradle home, and give the command that reads the tar stream into it."""
    private_directory(gradle)
    return (tool("tar"), "-xf", "-", "-C", str(gradle))


def pack_gradle(gradle: Path, allowed: Sequence[str], target: Path) -> list[str]:
    selected = select_gradle(gradle, allowed)
    pipe(selected.write, (tool("zstd"), "-q", "-T0", "-3", "-f", "-o", str(target)))
    return list(selected.parts)


def unpack_gradle(source: Path, gradle: Path) -> None:
    pipe((tool("zstd"), "-q", "-d", "-c", str(source)), receive_gradle(gradle))


def view(answer: CompleteAnswer | Refused) -> dict[str, object]:
    match answer:
        case CompleteAnswer():
            return {"type": "COMPLETE", "uses": len(answer.uses), "imports": answer.imports, "links": answer.links,
                    "callableReferences": answer.callable_references, "labels": answer.labels, "digest": answer.digest}
        case Refused():
            return {"type": answer.refusal.value, "detail": answer.detail}
        case _:
            assert_never(answer)


def write_evidence(settings: Settings, name: str, document: Mapping[str, object]) -> None:
    settings.evidence.mkdir(parents=True, exist_ok=True)
    rendered = json.dumps(document, indent=2, sort_keys=True) + "\n"
    _ = (settings.evidence / f"{name}.json").write_text(rendered)
    print(rendered, flush=True)


def produce(settings: Settings, subject: Subject, output: Path) -> bool:
    output.mkdir(parents=True, exist_ok=False)
    clock = Clock()
    document: dict[str, object] = {"kind": "produce", "subject": subject.name, "machine": describe(settings.home)}
    memory = MemorySampler(settings.home)
    complete = False
    try:
        with memory:
            with clock.phase("install"):
                kast = install(settings.home, settings.build)
                private_directory(settings.gradle)
            document["kast"] = kast.identity(settings.build)
            with clock.phase("prepare"):
                kast.prepare(settings.checkout)
            with clock.phase("answer"):
                answer = kast.ask(settings.checkout, subject.main, subject.main.known_use)
            document["answer"] = view(answer)
            document["host"] = host_facts(settings, settings.checkout)
            with clock.phase("export"):
                for file, options in (("index.zip", ()), ("project.zip", ("--include-project",))):
                    exported = kast.run(settings.checkout, "index", "export", *options, "--output", str(output / file), "--json")
                    document[f"export {file}"] = as_object(json.loads(exported), file).get("manifest", "ABSENT")
            with clock.phase("pack"):
                document["gradleParts"] = pack_gradle(settings.gradle, CONTRACT_PARTS, output / "gradle.tar.zst")
                document["derivedParts"] = pack_gradle(settings.gradle, DERIVED_PARTS, output / "derived.tar.zst")
            document["bytes"] = sizes(tuple(output.iterdir()))
            complete = isinstance(answer, CompleteAnswer)
    finally:
        document |= measured(settings, clock, memory)
        write_evidence(settings, f"produce-{subject.name}-{platform.system().lower()}", document)
        keep_logs(settings)
    return complete


def measured(settings: Settings, clock: Clock, memory: MemorySampler) -> dict[str, object]:
    return {
        "phases": clock.phases, "peakResidentKib": memory.peak_resident_kib, "peakSwapMib": memory.peak_swap_mib,
        "largestKib": memory.largest, "freeDiskBytesAfter": shutil.disk_usage(settings.home.parent).free,
    }


def block_hosts() -> str:
    """Stop the artifact hosts for every process of this machine, the launchd Host included."""
    if os.environ.get("MAC_BASELINE_BLOCK", "off") != "hosts":
        return "OPEN"
    lines = "".join(f"0.0.0.0 {host}\n::1 {host}\n" for host in ARTIFACT_HOSTS)
    _ = run((tool("sudo"), "sh", "-c", 'printf "%s" "$1" >> /etc/hosts', "sh", lines), REPOSITORY)
    if platform.system() == "Darwin":
        _ = run((tool("sudo"), "dscacheutil", "-flushcache"), REPOSITORY)
    probe = attempt((tool("curl"), "-sS", "--max-time", "10", "-o", os.devnull, "https://repo.maven.apache.org/maven2/"), REPOSITORY)
    if probe.status == 0:
        raise ExperimentError("NETWORK_OPEN: Maven Central still answers after the block")
    return "ARTIFACT_HOSTS_BLOCKED"


def transforms(gradle: Path) -> int:
    return len([path for path in gradle.glob("caches/*/transforms/*") if len(path.name) == 32])


def restore(settings: Settings, kast: Kast, parts: Restored, baseline: Path, foreign: Path | None,
            clock: Clock, document: dict[str, object]) -> None:
    """Restore the baseline, then stop the artifact hosts, so that the first answer proves the baseline sufficient."""
    if parts.foreign_gradle and foreign is None:
        raise ExperimentError("USAGE: this arm needs --foreign")
    source = foreign if parts.foreign_gradle and foreign is not None else baseline
    archives = (*(source / name for name in parts.gradle), baseline / parts.index)
    document["bytes"] = sizes(archives)
    with clock.phase("import"):  # before the Gradle files, as in the baseline contract
        document["import"] = json.loads(
            kast.run(settings.checkout, "index", "import", "--input", str(archives[-1]), "--json"))
    with clock.phase("extract"):
        for archive in archives[:-1]:
            unpack_gradle(archive, settings.gradle)
    document["transforms restored"] = transforms(settings.gradle)
    document["network"] = block_hosts()


def answer_arm(settings: Settings, subject: Subject, arm: Arm, baseline: Path | None, foreign: Path | None) -> bool:
    started = float(settings.clock_file.read_text())
    clock = Clock(phases={"before": round(time.time() - started, 1)})
    document: dict[str, object] = {
        "kind": "answer", "subject": subject.name, "arm": arm.value, "machine": describe(settings.home),
        "checkout": str(settings.checkout),
    }
    checks: dict[AnswerCheck, bool] = {}
    memory = MemorySampler(settings.home)
    try:
        with memory:
            with clock.phase("install"):
                kast = install(settings.home, settings.build)
                private_directory(settings.gradle)
            document["kast"] = kast.identity(settings.build)
            if arm.restored is not None:
                if baseline is None:
                    raise ExperimentError("USAGE: this arm needs --baseline")
                restore(settings, kast, arm.restored, baseline, foreign, clock, document)
            with clock.phase("prepare"):
                kast.prepare(settings.checkout)
            with clock.phase("answer"):
                first = kast.ask(settings.checkout, subject.main, subject.main.known_use)
            document["firstAnswerSeconds"] = round(time.time() - started, 1)
            document["answer"] = view(first)
            document["host"] = host_facts(settings, settings.checkout)
            document["transforms after"] = transforms(settings.gradle)
            checks[AnswerCheck.FIRST] = isinstance(first, CompleteAnswer)
            if isinstance(first, CompleteAnswer):
                lifecycle(settings, subject, kast, first, clock, checks, document)
    finally:
        document |= measured(settings, clock, memory)
        document["checks"] = checks
        write_evidence(settings, f"answer-{subject.name}-{arm.value}", document)
        keep_logs(settings)
    return not unproved(AnswerCheck, checks)


def lifecycle(settings: Settings, subject: Subject, kast: Kast, first: CompleteAnswer, clock: Clock,
              checks: dict[AnswerCheck, bool], document: dict[str, object]) -> None:
    """After the clock: a second question, then an edit that changes the answer, a stop, a sibling and a lost network."""
    with clock.phase("second answer"):
        further = kast.ask(settings.checkout, subject.second, subject.second.known_use)
    document["second answer"] = view(further)
    checks[AnswerCheck.SECOND] = isinstance(further, CompleteAnswer)
    edited = settings.checkout / subject.main.known_use.file
    original = edited.read_text()
    changed = subject.edit.apply(original)
    added = Place(subject.main.known_use.file, changed.count("\n"))
    _ = edited.write_text(changed)
    with clock.phase("answer after edit"):
        second = kast.ask(settings.checkout, subject.main, added)
    document["answer after edit"] = view(second)
    checks[AnswerCheck.EDIT] = (
        isinstance(second, CompleteAnswer) and first.difference(second) == ([subject.main.known_use], [added])
    )
    _ = edited.write_text(original)
    if "network" not in document:
        document["network"] = block_hosts()
    _ = kast.run(settings.checkout, "stop", "--workspace", str(settings.checkout))
    with clock.phase("answer after stop"):
        resumed = kast.ask(settings.checkout, subject.main, subject.main.known_use)
    document["answer after stop"] = view(resumed)
    checks[AnswerCheck.STOP] = resumed == first
    sibling = settings.checkout.with_name(f"{settings.checkout.name}-sibling")
    _ = run((tool("git"), "worktree", "add", "--quiet", "--detach", str(sibling), subject.revision), settings.checkout)
    with clock.phase("answer in sibling"):
        beside = kast.ask(sibling, subject.main, subject.main.known_use)
    document["answer in sibling"] = view(beside)
    document["sibling host"] = host_facts(settings, sibling)
    checks[AnswerCheck.SIBLING] = beside == first
    with clock.phase("second answer in sibling"):
        further_beside = kast.ask(sibling, subject.second, subject.second.known_use)
    document["second answer in sibling"] = view(further_beside)
    checks[AnswerCheck.SECOND_SIBLING] = isinstance(further_beside, CompleteAnswer) and further_beside == further


def import_types(kast: Kast, checkout: Path, archive: Path) -> dict[str, object]:
    """What one import said. It never raises, because each import here should be refused."""
    done = attempt((kast.executable, "index", "import", "--input", str(archive), "--json"), checkout, kast.environment)
    try:
        answer = as_object(json.loads(done.stdout), "import")
        mismatches = [text(as_object(raw, "mismatch"), "type", "mismatch") for raw in as_list(answer.get("mismatches", []), "mismatches")]
        kind = str(answer.get("type", "ABSENT"))
    except (json.JSONDecodeError, ShapeError):
        mismatches, kind = [], "UNREADABLE"
    seeds = kast.home / ".local/share/kast-workspaces/shared/seeds"
    return {"status": done.status, "type": kind, "mismatches": sorted(mismatches),
            "seeds": len([path for path in seeds.iterdir() if path.is_dir()]) if seeds.is_dir() else 0,
            "stdout": done.stdout[-1500:], "stderr": done.stderr[-1500:]}


def reject(settings: Settings, baseline: Path, foreign: Path) -> bool:
    checkout = settings.checkout
    observed: dict[str, dict[str, object]] = {}
    other = settings.home.with_name(f"{settings.home.name}-other")
    observed["other home"] = import_types(install(other, settings.build), checkout, baseline / "index.zip")
    kast = install(settings.home, settings.build)
    observed["other platform"] = import_types(kast, checkout, foreign / "index.zip")
    damaged = settings.evidence / "damaged.zip"
    content = bytearray((baseline / "index.zip").read_bytes())
    content[len(content) // 2] ^= 0xFF
    _ = damaged.write_bytes(content)
    observed["damaged archive"] = import_types(kast, checkout, damaged)
    damaged.unlink()
    checks = {
        RejectCheck.OTHER_HOME: observed["other home"]["mismatches"] == ["GRADLE_HOME", "STORE_ROOT"],
        RejectCheck.OTHER_PLATFORM: observed["other platform"]["mismatches"] == ["STORAGE"],
        RejectCheck.NO_SUCCESS: all(entry["status"] != 0 for entry in observed.values()),
        RejectCheck.NO_SEED: all(entry["seeds"] == 0 for entry in observed.values()),
    }
    accepted = import_types(kast, checkout, baseline / "index.zip")
    checks[RejectCheck.ADMITTED] = accepted["status"] == 0 and accepted["seeds"] == 1
    # An observation without an expectation: Kast resolves a linked home to the real one.
    link = settings.home.with_name(f"{settings.home.name}-link")
    link.symlink_to(settings.home)
    observed["home through a link"] = import_types(Kast(kast.executable, link), checkout, baseline / "index.zip")
    write_evidence(settings, "reject", {
        "kind": "reject", "machine": describe(settings.home), "kast": kast.identity(settings.build),
        "observed": observed, "accepted": accepted, "checks": checks,
    })
    return not unproved(RejectCheck, checks)


def answer_digests(entry: Mapping[str, object]) -> tuple[object, ...]:
    """The answers to both questions. `None` stands for an answer that is not complete or that a job never asked for."""
    return tuple(as_object(entry.get(key, {}), key).get("digest") for key in ("answer", "second answer"))


def report(directory: Path) -> bool:
    """Compare each restored answer with the cold answer of the same subject. A missing job is a failure."""
    documents = [as_object(json.loads(path.read_text()), path.name) for path in sorted(directory.glob("**/*.json"))
                 if path.name.startswith(("answer-", "produce-", "reject"))]
    answers = [entry for entry in documents if entry.get("kind") == "answer"]
    digests = {str(entry["subject"]): answer_digests(entry) for entry in answers if entry["arm"] == Arm.COLD}
    passed = True
    print("| Subject | Arm | First answer (s) | Uses | Equal to cold | Queued library / JDK | Peak RSS (GiB) | Checks not proved |")
    print("|---|---|---|---|---|---|---|---|")
    for subject in sorted(path.stem for path in (HERE / "subjects").glob("*.json")):
        for arm in Arm:
            entry = next((entry for entry in answers if entry["subject"] == subject and entry["arm"] == arm), None)
            if entry is None:
                passed = False
                print(f"| {subject} | {arm} | NO EVIDENCE | | | | | |")
                continue
            answer = as_object(entry.get("answer", {}), "answer")
            observed = answer_digests(entry)
            equal = observed[0] is not None and observed == digests.get(subject)
            checks = as_object(entry.get("checks", {}), "checks")
            failed = unproved(AnswerCheck, checks)
            scans = as_object(as_object(entry.get("host", {}), "host").get("queued", {}), "queued")
            resident = entry.get("peakResidentKib", 0)
            gib = resident / 1048576 if isinstance(resident, int) else 0.0
            passed = passed and equal and not failed
            print(f"| {subject} | {arm} | {entry.get('firstAnswerSeconds', 'none')} | {answer.get('uses', answer.get('type', 'none'))} "
                  f"| {'yes' if equal else 'NO'} | {scans.get('library', '?')} / {scans.get('jdk', '?')} | {gib:.1f} | {', '.join(failed) or 'none'} |")
    print()
    for entry in documents:
        if entry.get("kind") == "produce":
            print(f"- Producer {entry['subject']} on {as_object(entry['machine'], 'machine')['system']}: "
                  f"{json.dumps(entry.get('phases'))}, bytes {json.dumps(entry.get('bytes'))}")
    rejections = [as_object(entry["checks"], "checks") for entry in documents if entry.get("kind") == "reject"]
    if not rejections:
        passed = False
        print("- Rejected imports: NO EVIDENCE")
    for checks in rejections:
        failed = unproved(RejectCheck, checks)
        passed = passed and not failed
        for check in RejectCheck:
            print(f"- {'FAILED' if check in failed else 'passed'}: {check}")
    return passed


def main(arguments: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    subjects = {path.stem: path for path in sorted((HERE / "subjects").glob("*.json"))}
    for name in ("open", "produce", "answer"):
        command = commands.add_parser(name)
        _ = command.add_argument("--subject", choices=sorted(subjects), required=True)
        if name == "produce":
            _ = command.add_argument("--output", type=Path, required=True)
        if name == "answer":
            _ = command.add_argument("--arm", type=Arm, choices=list(Arm), required=True)
            _ = command.add_argument("--baseline", type=Path)
            _ = command.add_argument("--foreign", type=Path)
    rejecting = commands.add_parser("reject")
    _ = rejecting.add_argument("--baseline", type=Path, required=True)
    _ = rejecting.add_argument("--foreign", type=Path, required=True)
    _ = commands.add_parser("report").add_argument("directory", type=Path)
    selected = parser.parse_args(arguments)
    try:
        match selected.command:
            case "open":
                open_subject(Settings.read(), load_subject(subjects[selected.subject]))
                return 0
            case "produce":
                passed = produce(Settings.read(), load_subject(subjects[selected.subject]), selected.output.resolve())
            case "answer":
                passed = answer_arm(Settings.read(), load_subject(subjects[selected.subject]), selected.arm,
                                    selected.baseline and selected.baseline.resolve(), selected.foreign and selected.foreign.resolve())
            case "reject":
                passed = reject(Settings.read(), selected.baseline.resolve(), selected.foreign.resolve())
            case "report":
                passed = report(selected.directory)
            case other:
                raise ExperimentError(f"USAGE: {other}")
    except (ExperimentError, ShapeError) as error:
        print(error, file=sys.stderr)
        return 2
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
