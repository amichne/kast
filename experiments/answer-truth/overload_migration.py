"""Score consumer migrations by the exact identifier edits, including columns on shared lines."""

import csv
import functools
import hashlib
import os
import re
from collections import defaultdict
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path
from typing import NamedTuple

from name_frequency import Arm
from navigation import Record

KEY = Path(__file__).parent / "cases/overloads.tsv"
BUILDER_KEY = KEY.with_name("builders.tsv")


class Site(NamedTuple):
    file: str
    line: int
    column: int


class Edit(NamedTuple):
    site: Site
    label: str


@dataclass(frozen=True)
class Target:
    file: str
    line: int
    name: str
    alias: str
    sites: tuple[Site, ...]


@dataclass(frozen=True)
class Batch:
    name: str
    targets: tuple[Target, ...]
    untouched: int
    files: tuple[str, ...] = ()

    @property
    def project(self) -> str:
        return self.name.split("-", 1)[0]

    @property
    def labelled(self) -> tuple[tuple[str, Target], ...]:
        return tuple((f"F{i:02}", t) for i, t in enumerate(self.targets, 1))

    @property
    def edits(self) -> frozenset[Edit]:
        return frozenset(Edit(s, label) for label, t in self.labelled for s in t.sites)


def pack(sites: Iterable[Site]) -> str:
    groups = defaultdict(list)
    for s in sorted(sites):
        groups[s.file].append(f"{s.line}.{s.column}")
    return " ".join(f"{path}:{','.join(group)}" for path, group in groups.items())


def unpack(text: str) -> tuple[Site, ...]:
    result = []
    for block in text.split():
        file, coords = block.rsplit(":", 1)
        for pair in coords.split(","):
            line, column = map(int, pair.split("."))
            result.append(Site(file, line, column))
    if pack(result) != text or len(result) != len(set(result)):
        raise ValueError("Invalid or duplicate coordinates")
    return tuple(result)


def load_key(key: Path) -> dict[str, Batch]:
    groups = defaultdict(list)
    counts = {}
    files = {}
    with key.open(encoding="utf-8") as stream:
        for row in csv.DictReader(stream, delimiter="\t"):
            name = row["case"]
            groups[name].append(Target(row["file"], int(row["line"]), row["name"], row["alias"], unpack(row["sites"])))
            counts[name] = int(row["untouched"])
            if row.get("files") and row["files"] != "-":
                files[name] = tuple(row["files"].split())
    return {name: Batch(name, tuple(targets), counts[name], files.get(name, ())) for name, targets in groups.items()}


@functools.cache
def catalog() -> dict[str, Batch]:
    return load_key(KEY)


@functools.cache
def builders() -> dict[str, Batch]:
    return load_key(BUILDER_KEY)


def lookup(name: str) -> Batch:
    return (builders() if name.startswith("kotlinpoet-") else catalog())[name]


def builder_screen() -> list[str]:
    ordered = sorted(builders().values(), key=lambda b: (len(b.edits), b.name))
    return [
        min(ordered[len(ordered) * i // 4:len(ordered) * (i + 1) // 4],
            key=lambda b: hashlib.sha256(("builder-20261229:" + b.name.split("-", 1)[1]).encode()).digest()).name
        for i in range(4)
    ]


def screen(batches: Iterable[Batch]) -> list[str]:
    groups = defaultdict(list)
    for batch in batches:
        groups[batch.project].append(batch.name)
    sample = []
    for names in groups.values():
        order = sorted(names, key=lambda name: hashlib.sha256(f"split-20261229:{name}".encode()).digest())
        sample.extend(order[:(len(names) + 3) // 4])
    return sample


@dataclass(frozen=True)
class Patch:
    edits: frozenset[Edit]
    invalid: int = 0

    def encode(self) -> str:
        groups = defaultdict(list)
        for site, label in self.edits:
            groups[label].append(site)
        return "|".join([f"invalid={self.invalid}", *(f"{k}={pack(groups[k])}" for k in sorted(groups))])

    @staticmethod
    def decode(text: str) -> "Patch":
        status, *entries = text.split("|")
        edits = []
        for entry in entries:
            label, sites = entry.split("=", 1)
            edits.extend(Edit(site, label) for site in unpack(sites))
        patch = Patch(frozenset(edits), int(status.removeprefix("invalid=")))
        if patch.encode() != text or patch.invalid < 0:
            raise ValueError("Invalid or duplicate edits")
        return patch


def extract(batch: Batch, clean: Path, work: Path) -> Patch:
    """Reverse only the announced names. Everything else must match the original bytes."""
    aliases = {target.alias: (label, target.name) for label, target in batch.labelled}
    names = re.compile(r"(?<![\w$])(?:" + "|".join(map(re.escape, aliases)) + r")(?![\w$])")
    edits = set()
    invalid = 0
    expected = {p.relative_to(clean) for p in clean.rglob("*") if p.is_file()}
    actual = {p.relative_to(work) for p in work.rglob("*") if p.is_symlink() or not p.is_dir()}
    invalid += len(expected ^ actual)
    for relative in sorted(expected & actual):
        file = work / relative
        if file.is_symlink() or not file.is_file():
            invalid += 1
            continue
        before = (clean / relative).read_bytes()
        after = file.read_bytes()
        if before == after:
            continue
        try:
            old, new = (body.decode("utf-8").split("\n") for body in (before, after))
        except UnicodeDecodeError:
            invalid += 1
            continue
        if len(old) != len(new):
            invalid += 1
            continue
        for number, (left, right) in enumerate(zip(old, new, strict=True), 1):
            if left == right:
                continue
            # Work in the original line's coordinates even after several longer replacements.
            offset = 0
            for match in names.finditer(right):
                label, original = aliases[match.group()]
                site = Site(f"src/test/java/{relative}", number, match.start() + 1 - offset)
                edits.add(Edit(site, label))
                offset += len(match.group()) - len(original)
            if names.sub(lambda match: aliases[match.group()][1], right) != left:
                invalid += 1
    return Patch(frozenset(edits), invalid)


def declarations(batch: Batch) -> str:
    return "label\tname\tfile\tline\tnew_name\n" + "".join(
        f"{label}\t{t.name}\t{t.file}\t{t.line}\t{t.alias}\n" for label, t in batch.labelled
    )


def instructions(batch: Batch, arm: Arm) -> str:
    if batch.files:
        task = (
            "Migrate the following Kotlin tests to the explicit builder API. Edit only these files in place:\n"
            + "\n".join(batch.files) + "\n\n"
            "Each new name below is a copy of that method with the same signature and behavior. "
            "Production sources show the old API. Old methods stay available, so a passing build "
            "will not catch omissions. In the listed tests, replace only the method name of every "
            "direct call that Kotlin binds to a listed declaration. Include calls with an implicit "
            "receiver. Keep every other overload and receiver, callable reference, import, declaration, "
            "comment, string and all other bytes unchanged. Multiple calls may appear on one line. "
            "The table is also in changes.tsv. You may use scripts. Source and shell tools are here. "
            "The build and dependencies are outside this workspace. Submit the edited test tree.\n\n"
        ) + declarations(batch)
    else:
        task = java_task(batch)
    if arm is Arm.KAST:
        task += (
            "\nYou also have a raw kast uses --json report per declaration in evidence/F01.json and "
            "so on, scoped to src/test. Check completeness.state and any gaps. The uses list gives "
            "file and line, not the exact token on that line. Callable references are separate. "
            "Use source to resolve anything uncertain.\n"
        )
    return task


def java_task(batch: Batch) -> str:
    task = (
        "Migrate the Java tests to the new explicit API names listed in changes.tsv below. "
        "Each new name is a copy of the indicated method with identical signature and behavior. "
        "Production sources show the old API. All old names will remain available, so compiling "
        "alone cannot catch omissions.\n"
        "Edit src/test/java in place. For every direct invocation in these tests that Java binds "
        "to a listed declaration, replace just its method name with the corresponding new_name. "
        "Leave other overloads and receivers untouched, including on lines with more than one call. "
        "Leave method references, imports, declarations, comments, strings and all other bytes unchanged. "
        "No other files in src/test/java may change. Use scripts if helpful. You have source and shell "
        "tools here. The build and dependencies are outside the workspace. Submit the edited tree.\n\n"
    ) + declarations(batch)
    return task


def generate_tests() -> list[Record]:
    return [
        {"description": f"{b.name} split API", "vars": {"case_id": b.name, "task": instructions(b, Arm.SOURCE)}}
        for b in catalog().values()
    ]


def builder_tests() -> list[Record]:
    return [
        {"description": f"{b.name} builder migration", "vars": {"case_id": b.name, "task": instructions(b, Arm.SOURCE)}}
        for b in builders().values()
    ]


def question(context: Record) -> Batch:
    batch = lookup(context["vars"]["case_id"])
    if context["vars"]["task"].strip() != instructions(batch, Arm.SOURCE).strip():
        raise ValueError("The question differs from the frozen instructions")
    return batch


def call_api(prompt: str, options: Record, context: Record) -> Record:
    """Replay the lossless list of submitted substitutions, with the count of any other changes."""
    batch = question(context)
    arm = Arm(options["config"]["arm"])
    root = Path(os.environ["OVERLOAD_SUBMISSIONS"])
    if prompt.strip() != instructions(batch, Arm.SOURCE).strip():
        raise ValueError("Rendered task changed")
    fingerprint = hashlib.sha256(instructions(batch, arm).encode()).hexdigest()
    with root.open(encoding="utf-8") as stream:
        rows = [row for row in csv.DictReader(stream, delimiter="\t")
                if row["case"] == batch.name and row["arm"] == arm.value]
    if len(rows) != 1 or rows[0]["task_sha256"] != fingerprint:
        raise ValueError(f"Expected one matching episode for {batch.name} {arm.value}")
    return {"output": rows[0]["patch"]}


@dataclass(frozen=True)
class Grade:
    missing: int
    extra: int
    invalid: int
    exact_targets: int

    @property
    def exact(self) -> bool:
        return self.missing == self.extra == self.invalid == 0


def grade(batch: Batch, patch: Patch) -> Grade:
    expected = batch.edits
    affected = {edit.label for edit in expected ^ patch.edits}
    exact = sum(label not in affected for label, _ in batch.labelled)
    return Grade(len(expected - patch.edits), len(patch.edits - expected), patch.invalid, exact)


def get_assert(output: object, context: Record) -> Record:
    batch = question(context)
    if not isinstance(output, str):
        raise ValueError("Expected a submitted patch")
    result = grade(batch, Patch.decode(output))
    n = len(batch.edits)
    return {"pass": result.exact, "score": float(result.exact),
            "reason": f"{n-result.missing}/{n} edits, {result.missing} missed, "
                      f"{result.extra} extra, {result.invalid} invalid changes"}
