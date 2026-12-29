"""Select overload splits from compiler bindings and compile the proposed APIs outside agent workspaces."""

import csv
import os
import shutil
import subprocess
import tempfile
from collections import Counter, defaultdict
from collections.abc import Iterable
from dataclasses import dataclass, field
from pathlib import Path

import change_sets
from overload_migration import Batch, Edit, Site, Target, pack


@dataclass
class Method:
    file: str
    line: int
    name: str
    owner: str
    start: int
    token: int
    end: int
    arity: int
    types: str
    sites: list[Site] = field(default_factory=list)
    qualified: bool = True

    @property
    def lines(self) -> int:
        return len({(s.file, s.line) for s in self.sites})


def read(rows: Iterable[str]) -> list[Method]:
    """ApiBindings emits declarations before invocations, one row per token."""
    methods = {}
    for row in rows:
        tag, file, number, name, *rest = row.rstrip("\n").split("\t")
        key = file, int(number), name
        if tag == "D" and key not in methods:
            owner, start, token, end, arity, types = rest
            methods[key] = Method(*key, owner, int(start), int(token), int(end), int(arity), types)
        elif tag == "U":
            path, line, column, qualified = rest
            methods[key].sites.append(Site(path, int(line), int(column)))
            methods[key].qualified &= qualified == "true"
        else:
            raise ValueError(f"Invalid binding at {key}")
    return list(methods.values())


def targets(picked: list[Method]) -> tuple[Target, ...]:
    counts = Counter(m.types for m in picked)
    result = []
    for m in sorted(picked, key=lambda m: (m.file, m.line)):
        alias = m.name + ("For" + m.types if m.types else "From" + m.owner.rsplit(".", 1)[-1])
        if m.types and counts[m.types] > 1:
            alias += "On" + m.owner.rsplit(".", 1)[-1]
        result.append(Target(m.file, m.line, m.name, alias, tuple(sorted(m.sites))))
    if len({target.alias for target in result}) != len(result):
        raise ValueError(f"Ambiguous new names in {result[0].name}")
    return tuple(result)


def select(project: str, methods: Iterable[Method]) -> tuple[Batch, ...]:
    groups = defaultdict(list)
    for method in methods:
        if method.qualified and method.sites:
            groups[method.name].append(method)
    result = []
    for name, group in sorted(groups.items()):
        ordered = sorted(group, key=lambda m: (-m.lines, m.file, m.line))
        for leave in ordered:
            picked = [m for m in ordered if m is not leave][:10]
            size = change_sets.Size(len(picked), sum(m.lines for m in picked))
            if size.exceeds(change_sets.SOLVED) and any(m.arity == leave.arity for m in picked):
                untouched = sum(len(m.sites) for m in ordered if m not in picked)
                result.append(Batch(f"{project}-{name}", targets(picked), untouched))
                break
    return tuple(result)


def freeze(batches: Iterable[Batch], path: Path, *, builders: bool = False) -> None:
    with path.open("x", newline="", encoding="utf-8") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        fields = ("case", "untouched", "file", "line", "name", "alias", "sites")
        writer.writerow((*fields, "files") if builders else fields)
        for batch in batches:
            for index, (_, t) in enumerate(batch.labelled):
                row = (batch.name, batch.untouched, t.file, t.line, t.name, t.alias, pack(t.sites))
                if builders:
                    row += (" ".join(batch.files) if index == 0 else "-",)
                writer.writerow(row)


def javac(api: Path, sources: list[Path], out: Path) -> subprocess.CompletedProcess:
    classpath = os.pathsep.join((str(api / "classes"), (api / "test.cp").read_text()))
    return subprocess.run(
        ["javac", "-J-Xmx2g", "-encoding", "UTF-8", "-proc:none", "-Xlint:none",
         "-cp", classpath, "-d", str(out), *map(str, sources)], capture_output=True, text=True,
    )


def prepare_api(root: Path, api: Path, methods: list[Method], batches: Iterable[Batch]) -> None:
    """Clone the selected methods including bodies. The original signatures stay callable."""
    api.mkdir(parents=True)
    shutil.copytree(root / "src", api / "src")
    shutil.copyfile(root / "build/test.cp", api / "test.cp")
    declarations = {(m.file, m.line, m.name): m for m in methods}
    additions = defaultdict(list)
    aliases = set()
    for batch in batches:
        for _, t in batch.labelled:
            m = declarations[t.file, t.line, t.name]
            additions[t.file].append((m.end, m, t.alias))
            aliases.add(t.alias)
    for file, entries in additions.items():
        source = (api / file).read_text(encoding="utf-8")
        for end, m, alias in sorted(entries, reverse=True):
            if not source.startswith(m.name, m.token):
                raise ValueError(f"Declaration moved at {m.file}:{m.line}")
            clone = source[m.start:m.token] + alias + source[m.token + len(m.name):end]
            source = source[:end] + "\n" + clone + source[end:]
        (api / file).write_text(source, encoding="utf-8")
    for test in (root / "src/test").rglob("*.java"):
        content = test.read_text(encoding="utf-8")
        if any(alias in content for alias in aliases):
            raise ValueError(f"Alias already present in {test}")
    result = javac(api, sorted((api / "src").rglob("*.java")), api / "classes")
    if result.returncode:
        raise ValueError(result.stderr[:2000])


def rewrite(source: str, replacements: list[tuple[Site, Target]]) -> str:
    lines = source.split("\n")
    for site, target in sorted(replacements, key=lambda pair: pair[0], reverse=True):
        i, j = site.line - 1, site.column - 1
        if i < 0 or j < 0 or not lines[i].startswith(target.name, j):
            raise ValueError(f"Invalid replacement at {site}")
        lines[i] = lines[i][:j] + target.alias + lines[i][j + len(target.name):]
    return "\n".join(lines)


def compiles(api: Path, batch: Batch, edits: frozenset[Edit]) -> bool:
    """Compile only verified substitutions on trusted sources, never agent-provided code."""
    by_file = defaultdict(list)
    labels = dict(batch.labelled)
    for edit in edits:
        by_file[edit.site.file].append((edit.site, labels[edit.label]))
    if not by_file:
        return True  # prepare_api already compiled every unchanged test.
    with tempfile.TemporaryDirectory(dir=api) as tmp:
        files = []
        for file, changes in by_file.items():
            if not Path(file).is_relative_to("src/test/java") or ".." in Path(file).parts:
                raise ValueError(f"Not a test source: {file}")
            original = (api / file).read_text(encoding="utf-8")
            dest = Path(tmp) / file
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(rewrite(original, changes), encoding="utf-8")
            files.append(dest)
        result = javac(api, files, Path(tmp) / "classes")
        if result.returncode and "error:" not in result.stderr:
            raise ValueError(result.stderr[:1000])
        return result.returncode == 0
