"""Measure what one change to a repository invalidates in its workspace baseline.

    lab.py produce --subject S --scenario N --out DIR [--from LAYOUT] [--machine NAME]
    lab.py trial   --subject S --scenario N --base LAYOUT --out DIR
    lab.py chain   --subject S --base LAYOUT --out DIR
    lab.py present --subject S --base LAYOUT --other LAYOUT --out DIR
    lab.py compare BASE OTHER
    lab.py report  DIR...

`base` is the scenario without a change. `trial` does three things with one change, each with its own observations:
a consumer restores the base baseline, the same machine produces again, and a machine without a baseline does both.
`chain` repeats a production that starts from the baseline before it, and shows how the baseline grows.
`present` restores one baseline, then asks what another one would transfer to the same machine.

Settings, required:
    LAB           directory for machines and checkouts, on a file system that supports overlayfs
    LAB_LAYERS    the read-only layers of a machine with Kast and nothing else, separated by ':'
    LAB_SOURCES   a directory with one Git clone for each subject, named as the subject
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time
import zipfile
from collections.abc import Iterator, Mapping, Sequence
from dataclasses import asdict, dataclass
from enum import StrEnum
from pathlib import Path
from typing import IO, cast

from scenarios import NOTHING, SUBJECTS, Kind, Scenario, ScenarioError, Subject, both

HERE = Path(__file__).resolve().parent
STORE = Path(".local/share/kast-workspaces")
GRADLE = STORE / "shared/gradle"
BASE = Scenario(lambda _: None, NOTHING, seen_by_build_inputs=False)
PROVIDERS = {"Library ": "library", "JDK ": "jdk", "Module ": "module", "Indexable set contributor ": "ide"}


class LabError(Exception):
    pass


def setting(name: str) -> str:
    value = os.environ.get(name, "")
    if not value:
        raise LabError(f"MISSING_ENV: set {name}; the head of lab.py describes it")
    return value


# --- layouts ----------------------------------------------------------------------------------------------------------


@dataclass(frozen=True, slots=True)
class File:
    bytes: int
    modified: float
    sha256: str


@dataclass(frozen=True, slots=True)
class Blob:
    kind: Kind
    digest: str
    bytes: int
    content: str


@dataclass(frozen=True, slots=True)
class Layout:
    directory: Path
    manifest: Mapping[str, object]

    @staticmethod
    def open(directory: Path) -> Layout:
        def read(digest: str) -> dict[str, object]:
            return cast(dict[str, object], json.loads((directory / "blobs" / digest.replace(":", "/")).read_text()))

        entries = cast(list[dict[str, str]], json.loads((directory / "index.json").read_text())["manifests"])
        config = cast(dict[str, str], read(entries[0]["digest"])["config"])
        return Layout(directory, read(config["digest"]))

    @property
    def blobs(self) -> dict[Kind, Blob]:
        rows = cast(list[dict[str, object]], self.manifest["blobs"])
        found = [Blob(Kind(str(row["kind"])), str(row["digest"]), int(str(row["bytes"])), str(row["content"])) for row in rows]
        return {blob.kind: blob for blob in found}

    def files(self, kind: Kind) -> dict[str, File]:
        path = self.directory / "blobs" / self.blobs[kind].digest.replace(":", "/")
        return dict(index_files(path) if kind is Kind.INDEX else archive_files(path))


def digest(stream: IO[bytes]) -> str:
    found = hashlib.sha256()
    while block := stream.read(1 << 20):
        found.update(block)
    return found.hexdigest()


def archive_files(path: Path) -> Iterator[tuple[str, File]]:
    with tarfile.open(path, "r|gz") as archive:
        for member in archive:
            stream = archive.extractfile(member) if member.isfile() else None
            if stream is not None:
                yield member.name, File(member.size, member.mtime, digest(stream))


def index_files(path: Path) -> Iterator[tuple[str, File]]:
    with zipfile.ZipFile(path) as archive:
        for entry in archive.infolist():
            with archive.open(entry) as stream:
                yield entry.filename, File(entry.file_size, 0, digest(stream))


class Reuse(StrEnum):
    SAME_BYTES = "SAME_BYTES"  # the registry holds the blob already
    SAME_CONTENT = "SAME_CONTENT"  # equal files, other times: a new blob for the same content
    CHANGED = "CHANGED"
    ADDED = "ADDED"
    REMOVED = "REMOVED"


@dataclass(frozen=True, slots=True)
class Difference:
    kind: Kind
    reuse: Reuse
    # Compressed bytes that a publication sends, because the registry has no blob with this digest.
    published: int
    files: int
    added: int
    removed: int
    altered: int
    retimed: int
    # Uncompressed bytes of the files that the other layout does not hold at any path.
    novel: int
    total: int


def compare(base: Layout, other: Layout) -> list[Difference]:
    return [difference(kind, base, other) for kind in Kind if kind in base.blobs or kind in other.blobs]


def difference(kind: Kind, base: Layout, other: Layout) -> Difference:
    before, after = base.blobs.get(kind), other.blobs.get(kind)
    if after is None:
        return Difference(kind, Reuse.REMOVED, 0, 0, 0, 0, 0, 0, 0, 0)
    if before is not None and before.digest == after.digest:
        return Difference(kind, Reuse.SAME_BYTES, 0, 0, 0, 0, 0, 0, 0, 0)
    old = base.files(kind) if before is not None else {}
    new = other.files(kind)
    shared = old.keys() & new.keys()
    known = {file.sha256 for file in old.values()}
    reuse = Reuse.ADDED if before is None else Reuse.SAME_CONTENT if before.content == after.content else Reuse.CHANGED
    return Difference(
        kind, reuse, after.bytes, len(new), len(new.keys() - old.keys()), len(old.keys() - new.keys()),
        sum(old[name].sha256 != new[name].sha256 for name in shared),
        sum(old[name].sha256 == new[name].sha256 and old[name].modified != new[name].modified for name in shared),
        sum(file.bytes for file in new.values() if file.sha256 not in known), sum(file.bytes for file in new.values()),
    )  # fmt: skip


# --- machines ---------------------------------------------------------------------------------------------------------


@dataclass(frozen=True, slots=True)
class Ran:
    status: int
    seconds: float
    stdout: str
    stderr: Path

    def document(self) -> dict[str, object]:
        """The JSON object of the answer. A tool can print other lines before it."""
        start = self.stdout.find("{")
        try:
            return cast(dict[str, object], json.loads(self.stdout[start:]))
        except ValueError:
            raise LabError(f"UNREADABLE_ANSWER: status {self.status}, see {self.stderr}") from None


@dataclass(frozen=True, slots=True)
class Machine:
    name: str
    evidence: Path
    # Files that lie above the layers of LAB_LAYERS, such as a Gradle home that another machine made.
    above: tuple[Path, ...] = ()

    @property
    def home(self) -> Path:
        return Path(setting("LAB")) / "machines" / self.name / "upper"

    def __enter__(self) -> Machine:
        layers = ":".join((*map(str, self.above), setting("LAB_LAYERS")))
        _ = subprocess.run([str(HERE / "machine"), "start", self.name, layers], check=True)
        return self

    def __exit__(self, *failure: object) -> None:
        _ = subprocess.run([str(HERE / "machine"), "stop", self.name], check=True)
        # The files of a machine take gigabytes. Its evidence is in another directory.
        shutil.rmtree(self.home.parent, ignore_errors=True)

    def run(self, step: str, *command: str, allow_failure: bool = False) -> Ran:
        self.evidence.mkdir(parents=True, exist_ok=True)
        log = self.evidence / f"{self.name}-{step}.log"
        argv = [str(HERE / "machine"), "run", self.name, *command]
        started = time.monotonic()
        with log.open("wb") as errors:
            done = subprocess.run(argv, stdout=subprocess.PIPE, stderr=errors, check=False)
        _ = log.with_suffix(".out").write_bytes(done.stdout)
        ran = Ran(done.returncode, round(time.monotonic() - started, 1), done.stdout.decode(errors="replace"), log)
        print(f"{self.name} {step} status={ran.status} seconds={ran.seconds}", flush=True)
        if ran.status and not allow_failure:
            print("\n".join(log.read_text(errors="replace").splitlines()[-40:]), file=sys.stderr)
            raise LabError(f"COMMAND_FAILED: {' '.join(command[:3])}, see {log}")
        return ran


def check_out(subject: Subject, name: str, scenario: Scenario, directory: Path) -> Path:
    if directory.exists():
        raise LabError(f"CHECKOUT_EXISTS: {directory}")
    git = ("git", "-C", str(directory), "-c", "user.name=lab", "-c", "user.email=lab@example.invalid", "-c", "core.hooksPath=/dev/null")
    source = Path(setting("LAB_SOURCES")) / name
    for command in (
        ("git", "clone", "--quiet", "--no-hardlinks", str(source), str(directory)),
        (*git, "checkout", "--quiet", subject.commit),
        (*git, "remote", "set-url", "origin", subject.repository),
    ):
        _ = subprocess.run(command, check=True)
    _ = (directory / "kast-baseline.json").write_text(subject.policy)
    scenario.edit(directory)
    _ = subprocess.run((*git, "add", "--all"), check=True)
    _ = subprocess.run((*git, "commit", "--quiet", "--message", "lab"), check=True)
    return directory


# --- observations -----------------------------------------------------------------------------------------------------


def scans(machine: Machine) -> Iterator[list[dict[str, object]]]:
    """The providers of every scan of this machine, as IntelliJ's own diagnostics record them."""
    for record in (machine.home / STORE / "containers").glob("*/state/log/indexing-diagnostic/**/diagnostic-*.json"):
        history = json.loads(record.read_text())["projectIndexingActivityHistory"]
        yield cast(list[dict[str, object]], history.get("scanningStatistics", []))


def queued_providers(machine: Machine) -> dict[str, int]:
    """The library and JDK providers that queued files, by name."""
    names: dict[str, int] = {}
    for provider in (row for scan in scans(machine) for row in scan):
        name, count = str(provider["providerName"]), int(str(provider["numberOfFilesForIndexing"]))
        if count and not name.startswith("Module "):
            names[name] = names.get(name, 0) + count
    return names


def queued(machine: Machine) -> dict[str, int]:
    """Files that every scan of this machine queued for indexing, by the class of IntelliJ's provider."""
    totals = dict.fromkeys((*PROVIDERS.values(), "other", "scans"), 0)
    for scan in scans(machine):
        totals["scans"] += bool(scan)
        for provider in scan:
            kind = next((kind for prefix, kind in PROVIDERS.items() if str(provider["providerName"]).startswith(prefix)), "other")
            totals[kind] += int(str(provider["numberOfFilesForIndexing"]))
    return totals


def host_log(machine: Machine) -> dict[str, int]:
    """How often the Host imported the Gradle build, and how it judged a saved model."""
    counts: dict[str, int] = {}
    for log in (machine.home / STORE / "containers").glob("*/state/log/idea.log"):
        for line in log.read_text(errors="replace").splitlines():
            if "RESOLVE_PROJECT" in line and line.endswith("is started"):
                counts["gradleImports"] = counts.get("gradleImports", 0) + 1
            for found in re.findall(r"kast_(?:managed_import_reuse|gradle_model_relocation) outcome=\w+|kast_managed_import_build_logic .*", line):
                counts[found] = counts.get(found, 0) + 1
    return counts


def fetched(machine: Machine, base: Layout | None) -> dict[str, dict[str, int]]:
    """What Gradle added to the restored parts of its home: downloads, and transforms that it computed again."""
    roots = {Kind.DISTRIBUTION: "wrapper/dists", Kind.MODULES: "caches/modules-2/files-2.1", Kind.TRANSFORMS: "caches/*/transforms"}
    added: dict[str, dict[str, int]] = {}
    for kind, pattern in roots.items():
        known = base.files(kind).keys() if base is not None and kind in base.blobs else set[str]()
        home = machine.home / GRADLE
        found = [
            path
            for root in home.glob(pattern)
            for path in root.rglob("*")
            if path.is_file() and not path.is_symlink() and path.suffix != ".lock" and str(path.relative_to(home)) not in known
        ]
        added[kind] = {"files": len(found), "bytes": sum(path.stat().st_size for path in found)}
    return added


def ask(machine: Machine, subject: Subject, checkout: Path) -> dict[str, object]:
    """The answer to the subject's question, without values that differ between two equal answers."""
    question = subject.question
    ran = machine.run(
        f"ask-{question.name}", "bash", "-c", 'cd "$1" && shift && exec "$@"', "ask", str(checkout),
        "kast", "uses", "--name", question.name, "--file", question.file, "--line", str(question.line), "--json", allow_failure=True,
    )  # fmt: skip
    document = ran.document()
    if "uses" not in document:
        return {"seconds": ran.seconds, "rows": 0, "state": "REFUSED", "digest": json.dumps(document)[:300]}
    return {"seconds": ran.seconds, **normal(document)}


def normal(document: Mapping[str, object]) -> dict[str, object]:
    uses = cast(list[dict[str, object]], document["uses"])
    rows = sorted(json.dumps(row, sort_keys=True) for row in uses)
    completeness = cast(dict[str, object], document["completeness"])
    return {"rows": len(rows), "state": completeness["state"], "digest": hashlib.sha256("\n".join(rows).encode()).hexdigest()}


# --- trials -----------------------------------------------------------------------------------------------------------


def produce(machine: Machine, checkout: Path, output: Path) -> tuple[Layout, float]:
    ran = machine.run("produce", "kast", "baseline", "produce", "--workspace", str(checkout), "--output", str(output), "--json")
    return Layout.open(output), ran.seconds


def summary(layout: Layout) -> dict[str, object]:
    return {"buildInputs": layout.manifest["buildInputs"], "blobs": [asdict(blob) for blob in layout.blobs.values()]}


def consume(machine: Machine, subject: Subject, checkout: Path, base: Layout, output: Path) -> dict[str, object]:
    """Restore the base baseline in a checkout with the change, ask, and produce again on the same machine."""
    source = ("--workspace", str(checkout), "--from", f"oci:{base.directory}", "--json")
    plan = machine.run("plan", "kast", "baseline", "plan", *source, allow_failure=True)
    prepared = machine.run("prepare", "kast", "workspace", "prepare", *source)
    observed: dict[str, object] = {
        "plan": plan.document(),
        "prepareSeconds": prepared.seconds,
        "index": prepared.document()["index"],
        "queued": queued(machine),
        "providers": queued_providers(machine),
        "host": host_log(machine),
        "added": fetched(machine, base),
        "answer": ask(machine, subject, checkout),
    }
    again, seconds = produce(machine, checkout, output)
    observed["producer"] = {"seconds": seconds, **summary(again), "difference": [asdict(row) for row in compare(base, again)]}
    return observed


def trial(name: str, scenario_name: str, base: Layout, out: Path) -> dict[str, object]:
    subject = SUBJECTS[name]
    scenario = subject.scenarios[scenario_name] if scenario_name != "base" else BASE
    lab = Path(setting("LAB"))
    label = f"{name}-{scenario_name}"
    layouts = out / "layouts"
    layouts.mkdir(parents=True, exist_ok=True)

    warm = check_out(subject, name, scenario, lab / "checkouts" / f"{label}-warm")
    with Machine(f"{label}-warm", out) as consumer:
        observed = consume(consumer, subject, warm, base, layouts / "warm")
    cold = check_out(subject, name, scenario, lab / "checkouts" / f"{label}-cold")
    with Machine(f"{label}-cold", out) as control:
        fresh, seconds = produce(control, cold, layouts / "cold")
        reference_answer = ask(control, subject, cold)
    again = Layout.open(layouts / "warm")
    result: dict[str, object] = {
        "subject": name,
        "scenario": scenario_name,
        "machine": {"cores": os.cpu_count(), "memory": os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES")},
        "consumer": observed,
        "cold": {
            "seconds": seconds,
            "answer": reference_answer,
            **summary(fresh),
            "difference": [asdict(row) for row in compare(base, fresh)],
        },
        "growth": [asdict(row) for row in compare(fresh, again)],
    }
    result["defects"] = judge(scenario, base, result)
    return result


def chain(name: str, base: Layout, out: Path) -> dict[str, object]:
    """Produce again and again, each time on a new machine that starts from the baseline before."""
    subject = SUBJECTS[name]
    lab = Path(setting("LAB"))
    label = f"{name}-chain"
    # One path for each generation, as a workflow has. The index would else keep the sources of each earlier path.
    checkout = lab / "checkouts" / label
    (out / "layouts").mkdir(parents=True, exist_ok=True)
    generations: list[dict[str, object]] = []
    before = base
    for number, _ in enumerate(subject.chain, 1):
        edits = both(*(subject.scenarios[one].edit for one in subject.chain[:number]))
        shutil.rmtree(checkout, ignore_errors=True)
        _ = check_out(subject, name, Scenario(edits, NOTHING), checkout)
        with Machine(f"{label}-{number}", out) as machine:
            source = ("--workspace", str(checkout), "--from", f"oci:{before.directory}", "--json")
            prepared = machine.run("prepare", "kast", "workspace", "prepare", *source)
            answer = ask(machine, subject, checkout)
            after, seconds = produce(machine, checkout, out / "layouts" / str(number))
        generations.append({
            "change": subject.chain[number - 1], "prepareSeconds": prepared.seconds, "produceSeconds": seconds, "answer": answer,
            **summary(after), "difference": [asdict(row) for row in compare(before, after)],
        })  # fmt: skip
        before = after
    shutil.rmtree(checkout)
    _ = check_out(subject, name, Scenario(both(*(subject.scenarios[one].edit for one in subject.chain)), NOTHING), checkout)
    with Machine(f"{label}-cold", out) as control:
        fresh, seconds = produce(control, checkout, out / "layouts/cold")
        answer = ask(control, subject, checkout)
    cold = {"seconds": seconds, "answer": answer, **summary(fresh)}
    return {"subject": name, "base": summary(base), "generations": generations, "cold": cold}


def present(name: str, base: Layout, other: Layout, out: Path) -> dict[str, object]:
    """What a machine that holds `base` takes from `other`, in the same checkout and in a second one."""
    subject = SUBJECTS[name]
    lab = Path(setting("LAB"))
    first, second = (check_out(subject, name, BASE, lab / "checkouts" / f"{name}-present-{number}") for number in ("1", "2"))
    with Machine(f"{name}-present", out) as machine:

        def prepare(step: str, checkout: Path, layout: Layout) -> dict[str, object]:
            source = ("--workspace", str(checkout), "--from", f"oci:{layout.directory}", "--json")
            plan = machine.run(f"{step}-plan", "kast", "baseline", "plan", *source, allow_failure=True).document()
            ran = machine.run(step, "kast", "workspace", "prepare", *source, allow_failure=True)
            return {
                "step": step, "plan": plan, "status": ran.status, "seconds": ran.seconds, "outcome": ran.document(),
                "queued": queued(machine),
            }  # fmt: skip

        steps = [
            prepare("restore", first, base), prepare("again", first, base),
            prepare("other", first, other), prepare("second-checkout", second, other),
        ]  # fmt: skip
        return {"subject": name, "steps": steps, "answer": ask(machine, subject, second)}


def judge(scenario: Scenario, base: Layout, result: Mapping[str, object]) -> list[str]:
    """Where the observation differs from the prediction. Only the answer decides correctness; the others decide cost."""
    consumer = cast(dict[str, object], result["consumer"])
    cold = cast(dict[str, object], result["cold"])
    defects: list[str] = []

    def require(holds: bool, defect: str) -> None:
        if not holds:
            defects.append(defect)

    warm_answer, cold_answer = (cast(dict[str, object], side["answer"]) for side in (consumer, cold))
    require(warm_answer["state"] == cold_answer["state"] == "COMPLETE", "ANSWER_NOT_COMPLETE")
    require(warm_answer["digest"] == cold_answer["digest"], "ANSWER_DIFFERS")
    candidates = cast(list[dict[str, object]], cast(dict[str, object], consumer["plan"])["candidates"])
    refused = {str(cast(dict[str, object], item["blob"])["kind"]) for item in candidates if item["rejections"]}
    require(refused == {str(kind) for kind in scenario.refused & base.blobs.keys()}, f"REFUSED {sorted(refused)}")
    producer = cast(dict[str, object], consumer["producer"])
    rows = cast(list[dict[str, object]], producer["difference"])
    changed = {str(row["kind"]) for row in rows if row["reuse"] not in (Reuse.SAME_BYTES, Reuse.SAME_CONTENT)} - {str(Kind.INDEX)}
    require(changed == {str(kind) for kind in (scenario.changes & base.blobs.keys()) - {Kind.INDEX}}, f"CHANGED {sorted(changed)}")
    files = cast(dict[str, int], consumer["queued"])
    require((files["library"] > 0) == scenario.queues_libraries, f"LIBRARIES_QUEUED {files['library']}")
    require((files["jdk"] > 0) == scenario.queues_jdk, f"JDK_QUEUED {files['jdk']}")
    require((producer["buildInputs"] != base.manifest["buildInputs"]) == scenario.seen_by_build_inputs, "BUILD_INPUTS_SEEN_OTHERWISE")
    return defects


def report(results: Sequence[Mapping[str, object]]) -> str:
    lines = [
        "| Subject | Change | Answer equal to cold | Library files queued | JDK files queued | Gradle bytes added | "
        "Prepare s | Published by the warm producer | Published by the cold producer | Differs from the prediction |",
        "| --- | --- | --- | ---: | ---: | ---: | ---: | --- | --- | --- |",
    ]
    for result in results:
        consumer, cold = (cast(dict[str, object], result[side]) for side in ("consumer", "cold"))
        counts = cast(dict[str, int], consumer["queued"])
        added = cast(dict[str, dict[str, int]], consumer["added"])
        defects = cast(list[str], result["defects"])
        equal = not {"ANSWER_DIFFERS", "ANSWER_NOT_COMPLETE"} & set(defects)
        warm = cast(dict[str, object], consumer["producer"])
        lines.append(
            f"| {result['subject']} | {result['scenario']} | {'yes' if equal else 'NO'} | {counts['library']} | {counts['jdk']} | "
            f"{sum(part['bytes'] for part in added.values())} | {consumer['prepareSeconds']} | {published(warm)} | {published(cold)} | "
            f"{'; '.join(defects) or 'no'} |"
        )
    return "\n".join(lines)


def published(side: Mapping[str, object]) -> str:
    rows = cast(list[dict[str, object]], side["difference"])
    names = [f"{row['kind']} {int(str(row['published'])) / 2**20:.0f} MiB ({row['reuse']})" for row in rows if row["published"]]
    return ", ".join(names) or "nothing"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for command in ("produce", "trial", "chain", "present"):
        options = commands.add_parser(command)
        _ = options.add_argument("--subject", choices=sorted(SUBJECTS), required=True)
        _ = options.add_argument("--scenario", default="base")
        _ = options.add_argument("--out", type=Path, required=True)
        if command != "produce":
            _ = options.add_argument("--base", type=Path, required=True)
        if command == "present":
            _ = options.add_argument("--other", type=Path, required=True)
    comparison = commands.add_parser("compare")
    _ = comparison.add_argument("base", type=Path)
    _ = comparison.add_argument("other", type=Path)
    _ = commands.add_parser("report").add_argument("results", type=Path, nargs="+")
    options = parser.parse_args()
    match cast(str, options.command):
        case "produce":
            name, out = cast(str, options.subject), cast(Path, options.out).resolve()
            subject = SUBJECTS[name]
            chosen = BASE if options.scenario == "base" else subject.scenarios[cast(str, options.scenario)]
            label = f"{name}-{options.scenario}-{out.name}"
            checkout = check_out(subject, name, chosen, Path(setting("LAB")) / "checkouts" / label)
            with Machine(label, out) as machine:
                layout, seconds = produce(machine, checkout, out / "layout")
            _ = (out / "produced.json").write_text(json.dumps({"seconds": seconds, **summary(layout)}, indent=1))
        case "trial":
            out = cast(Path, options.out).resolve()
            result = trial(cast(str, options.subject), cast(str, options.scenario), Layout.open(cast(Path, options.base).resolve()), out)
            _ = (out / "trial.json").write_text(json.dumps(result, indent=1))
            print(report([result]))
        case "chain":
            out = cast(Path, options.out).resolve()
            grown = chain(cast(str, options.subject), Layout.open(cast(Path, options.base).resolve()), out)
            _ = (out / "chain.json").write_text(json.dumps(grown, indent=1))
        case "present":
            out = cast(Path, options.out).resolve()
            base, other = (Layout.open(cast(Path, path).resolve()) for path in (options.base, options.other))
            _ = (out / "present.json").write_text(json.dumps(present(cast(str, options.subject), base, other, out), indent=1))
        case "compare":
            for row in compare(Layout.open(cast(Path, options.base)), Layout.open(cast(Path, options.other))):
                print(json.dumps(asdict(row)))
        case "report":
            print(report([json.loads(path.read_text()) for path in cast(list[Path], options.results)]))
        case unknown:
            raise AssertionError(unknown)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (LabError, ScenarioError) as error:
        print(error, file=sys.stderr)
        raise SystemExit(1) from None
