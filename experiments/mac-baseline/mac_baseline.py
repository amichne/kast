"""Restore a published workspace baseline on a new Mac, use the workspace as a developer does, and judge the answers.

    mac_baseline.py open     --subject S              clone the subject and start the clock
    mac_baseline.py answer   --subject S --arm ARM    answer from nothing or from the baseline, then work in the checkout
    mac_baseline.py report   DIR                      compare the evidence of all jobs

Settings, all required unless a default is named:
    MAC_BASELINE_HOME      the HOME of Kast, equal to the one of the producer
    MAC_BASELINE_CHECKOUT  the path of the subject checkout, which can differ
    MAC_BASELINE_EVIDENCE  the directory that receives the evidence
    MAC_BASELINE_BUILD     the main commit of the Kast build to install, equal to the one of the producer
    MAC_BASELINE_PRODUCT   a directory with the files of that build, for `kast install --local-artifact`; default the
                           preview catalog, which keeps only the newest builds
    MAC_BASELINE_REFERENCE the baseline to restore, with its digest; default the one of the subject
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
from machine import Clock, ExperimentError, MemorySampler, attempt, describe, run, tool

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parents[1]
ARTIFACT_HOSTS = (
    "repo.maven.apache.org", "repo1.maven.org", "plugins.gradle.org", "plugins-artifacts.gradle.org", "services.gradle.org",
    "downloads.gradle.org", "cache-redirector.jetbrains.com", "download.jetbrains.com", "www.jetbrains.com",
    "dl.google.com", "maven.google.com", "api.foojay.io", "github.com", "objects.githubusercontent.com",
    "release-assets.githubusercontent.com", "raw.githubusercontent.com",
)


class Arm(StrEnum):
    COLD = "cold"
    RESTORED = "restored"

    @property
    def required(self) -> tuple[AnswerCheck, ...]:
        """What the job of this arm must show. An absent check is a failure, because a job can stop between two of them."""
        match self:
            case Arm.COLD:
                return tuple(check for check in AnswerCheck if check not in (AnswerCheck.OTHER_HOME, AnswerCheck.REUSED))
            case Arm.RESTORED:
                return tuple(AnswerCheck)
            case _:
                assert_never(self)


class AnswerCheck(StrEnum):
    FIRST = "first answer is complete"
    EDIT = "an edit replaces exactly the known use"
    STOP = "the answer after a stop is equal"
    SIBLING = "the answer in a sibling worktree is equal"
    SECOND = "a second question has a complete answer"
    SECOND_SIBLING = "the second answer in a sibling worktree is equal"
    OTHER_HOME = "a Kast home at another path refuses the baseline"
    REUSED = "no workspace indexes a restored library or JDK file again"


def unproved(arm: Arm, checks: Mapping[AnswerCheck, bool] | Mapping[str, object]) -> list[str]:
    """The checks without a positive result. Keys of the check type and the names in an evidence file compare equal."""
    proved = {str(check) for check, good in checks.items() if good is True}
    return [check.value for check in arm.required if check.value not in proved]


@dataclass(frozen=True)
class Settings:
    home: Path
    checkout: Path
    evidence: Path
    build: str
    product: Path | None
    reference: str | None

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
            product=Path(product).resolve() if (product := os.environ.get("MAC_BASELINE_PRODUCT")) else None,
            reference=os.environ.get("MAC_BASELINE_REFERENCE") or None,
        )

    @property
    def selector(self) -> tuple[str, str]:
        """The option of `kast install` that names the build."""
        return ("--commit", self.build) if self.product is None else ("--local-artifact", str(self.product))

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


def install(home: Path, settings: Settings) -> Kast:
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
            _ = kast.run(REPOSITORY, "install", *settings.selector)
        case "Linux":
            kast = Kast(str(home / ".local/bin/kast"), home)
            _ = run((tool("bash"), "install.sh", *settings.selector), REPOSITORY, kast.environment)
        case other:
            raise ExperimentError(f"UNSUPPORTED_SYSTEM: {other}")
    receipt = as_object(json.loads((share / "kast/management.json").read_text()), "management.json")
    installed = text(as_object(member(receipt, "product", "management.json"), "product"), "sourceRevision", "product")
    if installed != settings.build:
        raise ExperimentError(f"BUILD_MISMATCH: installed {installed}, expected {settings.build}")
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


def in_checkout(roots: Sequence[object], checkout: Path) -> bool:
    """Whether a library lies in the checkout. A multiplatform import writes such libraries, so no baseline holds them."""
    places = [Path(str(root).removeprefix("jar://").removeprefix("file://").split("!/")[0]) for root in roots]
    return bool(places) and all(
        place.is_relative_to(checkout) or place.parts[0].startswith("<project root>") for place in places
    )


def queued(log: Path, checkout: Path) -> dict[str, int]:
    """The files that each IntelliJ scan queued for indexing, by class, and the number of scans that this read."""
    counts = {"scans": 0, "library": 0, "checkoutLibrary": 0, "jdk": 0, "module": 0, "other": 0}
    for path in sorted(log.glob("indexing-diagnostic/**/diagnostic-*.json")):
        history = as_object(as_object(json.loads(path.read_text()), path.name).get("projectIndexingActivityHistory", {}), path.name)
        for raw in as_list(history.get("scanningStatistics") or [], path.name):
            entry = as_object(raw, path.name)
            provider = str(entry.get("providerName", ""))
            files = entry.get("numberOfFilesForIndexing", 0)
            kind = next((kind for prefix, kind in (("Library ", "library"), ("JDK ", "jdk"), ("Module ", "module"))
                         if provider.startswith(prefix)), "other")
            if kind == "library" and in_checkout(as_list(entry.get("roots") or [], provider), checkout):
                kind = "checkoutLibrary"
            counts[kind] += files if isinstance(files, int) else 0
            counts["scans"] += 1
    return counts


def reused(counts: Mapping[str, int]) -> bool:
    """Whether a workspace read its scans and indexed neither a library nor a JDK file that the baseline holds."""
    return counts["scans"] > 0 and counts["library"] == 0 and counts["jdk"] == 0


def host_facts(settings: Settings, checkout: Path) -> dict[str, object]:
    state = container(settings, checkout) / "state"
    log = state / "log/idea.log"
    lines = log.read_text(errors="replace").splitlines() if log.is_file() else []
    seed = state / "workspace-seed.json"
    markers = ("kast_managed_import_reuse", "kast_gradle_model_relocation")
    return {
        "seed": json.loads(seed.read_text()) if seed.is_file() else "ABSENT",
        "outcomes": [line[line.index(marker):][:300] for line in lines for marker in markers if marker in line],
        "queued": queued(state / "log", checkout.resolve()),
    }


def keep_logs(settings: Settings) -> None:
    for state in sorted(settings.store.glob("containers/*/state")):
        kept = settings.evidence / "logs" / state.parent.name[:12]
        if (state / "log").is_dir():
            _ = shutil.copytree(state / "log", kept, dirs_exist_ok=True)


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


def restore(settings: Settings, kast: Kast, reference: str) -> object:
    """Restore the baseline and prepare the workspace. `required` fails when a part of the baseline does not fit."""
    return json.loads(kast.run(settings.checkout, "workspace", "prepare", "--workspace", str(settings.checkout),
                               "--from", reference, "--baseline", "required", "--json"))


def refused_elsewhere(settings: Settings, reference: str) -> bool:
    """Whether Kast in a home at another path refuses the baseline. A plan writes nothing."""
    other = install(settings.home.with_name(f"{settings.home.name}-other"), settings)
    planned = json.loads(other.run(settings.checkout, "baseline", "plan", "--workspace", str(settings.checkout),
                                   "--from", reference, "--baseline", "required", "--json"))
    return text(as_object(planned, "plan"), "decision", "plan") == "REFUSE"


def answer_arm(settings: Settings, subject: Subject, arm: Arm) -> bool:
    started = float(settings.clock_file.read_text())
    clock = Clock(phases={"before": round(time.time() - started, 1)})
    document: dict[str, object] = {
        "kind": "answer", "subject": subject.name, "arm": arm.value, "machine": describe(settings.home),
        "checkout": str(settings.checkout),
    }
    reference = settings.reference or subject.baseline
    checks: dict[AnswerCheck, bool] = {}
    memory = MemorySampler(settings.home)
    try:
        with memory:
            with clock.phase("install"):
                kast = install(settings.home, settings)
            document["kast"] = kast.identity(settings.build)
            with clock.phase("prepare"):
                match arm:
                    case Arm.COLD:
                        kast.prepare(settings.checkout)
                    case Arm.RESTORED:
                        document["restore"] = restore(settings, kast, reference)
                    case _:
                        assert_never(arm)
            with clock.phase("answer"):
                first = kast.ask(settings.checkout, subject.main, subject.main.known_use)
            document["firstAnswerSeconds"] = round(time.time() - started, 1)
            document["answer"] = view(first)
            document["host"] = host_facts(settings, settings.checkout)
            checks[AnswerCheck.FIRST] = isinstance(first, CompleteAnswer)
            if arm is Arm.RESTORED:
                checks[AnswerCheck.OTHER_HOME] = refused_elsewhere(settings, reference)
            if isinstance(first, CompleteAnswer):
                lifecycle(settings, subject, kast, first, clock, checks, document)
    finally:
        document |= measured(settings, clock, memory)
        document["checks"] = checks
        write_evidence(settings, f"answer-{subject.name}-{arm.value}", document)
        keep_logs(settings)
    return not unproved(arm, checks)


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
    if document["arm"] == Arm.RESTORED:
        # Read both logs now, because the first workspace indexed again only after its first stop.
        checks[AnswerCheck.REUSED] = all(
            reused(queued(container(settings, checkout) / "state/log", checkout.resolve()))
            for checkout in (settings.checkout, sibling)
        )
    checks[AnswerCheck.SIBLING] = beside == first
    with clock.phase("second answer in sibling"):
        further_beside = kast.ask(sibling, subject.second, subject.second.known_use)
    document["second answer in sibling"] = view(further_beside)
    checks[AnswerCheck.SECOND_SIBLING] = isinstance(further_beside, CompleteAnswer) and further_beside == further


def answer_digests(entry: Mapping[str, object]) -> tuple[object, ...]:
    """The answers to both questions. `None` stands for an answer that is not complete or that a job never asked for."""
    return tuple(as_object(entry.get(key, {}), key).get("digest") for key in ("answer", "second answer"))


def report(directory: Path) -> bool:
    """Compare each restored answer with the cold answer of the same subject. A missing job is a failure."""
    answers = [as_object(json.loads(path.read_text()), path.name) for path in sorted(directory.glob("**/answer-*.json"))]
    digests = {str(entry["subject"]): answer_digests(entry) for entry in answers if entry["arm"] == Arm.COLD}
    passed = True
    print("| Subject | Arm | First answer (s) | Uses | Equal to cold | Queued library / JDK / library in checkout | Peak RSS (GiB) | Checks not proved |")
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
            failed = unproved(arm, checks)
            scans = as_object(as_object(entry.get("host", {}), "host").get("queued", {}), "queued")
            resident = entry.get("peakResidentKib", 0)
            gib = resident / 1048576 if isinstance(resident, int) else 0.0
            passed = passed and equal and not failed
            print(f"| {subject} | {arm} | {entry.get('firstAnswerSeconds', 'none')} | {answer.get('uses', answer.get('type', 'none'))} "
                  f"| {'yes' if equal else 'NO'} | {scans.get('library', '?')} / {scans.get('jdk', '?')} / {scans.get('checkoutLibrary', '?')} | {gib:.1f} | {', '.join(failed) or 'none'} |")
    return passed


def main(arguments: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    subjects = {path.stem: path for path in sorted((HERE / "subjects").glob("*.json"))}
    for name in ("open", "answer"):
        command = commands.add_parser(name)
        _ = command.add_argument("--subject", choices=sorted(subjects), required=True)
        if name == "answer":
            _ = command.add_argument("--arm", type=Arm, choices=list(Arm), required=True)
    _ = commands.add_parser("report").add_argument("directory", type=Path)
    selected = parser.parse_args(arguments)
    try:
        match selected.command:
            case "open":
                open_subject(Settings.read(), load_subject(subjects[selected.subject]))
                return 0
            case "answer":
                passed = answer_arm(Settings.read(), load_subject(subjects[selected.subject]), selected.arm)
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
