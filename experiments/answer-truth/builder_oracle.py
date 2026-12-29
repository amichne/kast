"""Regenerate the KotlinPoet keys from a disposable checkout and compile consumer patches."""

import argparse
import os
import re
import subprocess
import tempfile
from collections import Counter, defaultdict
from pathlib import Path

import batch_oracle
import compiler_oracle
import overload_migration as m
import overload_oracle as oracle
from overload_workspaces import POET, clean, stage

OWNERS = {"AnnotationSpec", "CodeBlock", "FileSpec", "FunSpec", "ParameterSpec",
          "PropertySpec", "TypeAliasSpec", "TypeSpec"}
PACKAGE = "src/main/java/com/squareup/kotlinpoet"


def eligible(files):
    """Skip existing multiline deprecations on this pin, and members with a different JVM name."""
    selected = []
    for f in batch_oracle.declared(files):
        lines = files[f.file]
        if f.is_override or not re.match(r"\s*public (?:[a-z]+ )*fun ", lines[f.line - 1]):
            continue
        block = "\n".join(lines[max(0, f.line - 13):f.line - 1]).split("\n\n")[-1]
        if "@Deprecated" not in block and "@JvmName" not in block:
            selected.append(f)
    return tuple(selected)


def candidates(root, probes):
    headers = {}
    calls = defaultdict(lambda: defaultdict(set))
    active = Counter()
    for probe in probes:
        file, line, name = probe.id.rsplit(":", 2)
        header = (root / file).read_text().splitlines()[int(line)-1]
        if not header.startswith("    public fun "):
            continue
        key = (name, Path(file).stem, int(line))
        for use in probe.uses:
            if (use.path.startswith("src/test/") and use.path.endswith(".kt")
                    and use.kind == compiler_oracle.UseKind.USE):
                if key not in headers:
                    headers[key] = header
                    active[name] += 1
                calls[use.path][key].add(m.Site(use.path, use.line, use.column))
    groups = {}
    for file, by_key in calls.items():
        found = {k: v for k, v in by_key.items() if k[1] in OWNERS and k[0] != "get" and active[k[0]] > 1}
        if found:
            groups[file] = found
    return groups, headers


def choose(files, groups):
    sites = defaultdict(set)
    for file in files:
        for key, uses in groups[file].items():
            sites[key].update(uses)
    order = sorted(sites, key=lambda key: (-len(sites[key]), key))
    picked = order[:12]
    if len(picked) < 5 or sum(len(sites[k]) for k in picked) <= 56:
        return None
    rest = order[1:13]
    if len(rest) >= 5 and sum(len(sites[k]) for k in rest) > 56 and any(k[0] == order[0][0] for k in rest):
        picked = rest
    return {k: tuple(sorted(sites[k])) for k in sorted(picked)}


def select(root, probes):
    groups, headers = candidates(root, probes)
    clusters = []
    files = []
    for file in sorted(groups, key=lambda f: (-sum(map(len, groups[f].values())), f)):
        files.append(file)
        if picked := choose(files, groups):
            clusters.append((files, picked))
            files = []
    if files:
        final = clusters[-1][0] + files
        clusters[-1] = final, choose(final, groups)
    keys = {key for _, cluster in clusters for key in cluster}
    counts = Counter((name, owner) for name, owner, _ in keys)
    for files, cluster in clusters:
        targets = []
        for (name, owner, line), sites in cluster.items():
            alias = ("finish" if name == "build" else name + "On") + owner
            if counts[name, owner] > 1:
                types = re.findall(r": (\w+)", headers[name, owner, line].split("):")[0])
                alias += "With" + ("".join(types) if len(types) < 3 else types[1])
            targets.append(m.Target(f"{PACKAGE}/{owner}.kt", line, name, alias, sites))
        available = sum(len(s) for f in files for s in groups[f].values())
        yield m.Batch("kotlinpoet-" + Path(files[0]).stem, tuple(targets),
                      available - sum(len(t.sites) for t in targets), tuple(files))


def clone_methods(file: Path, methods: dict[int, tuple[str, str]]) -> None:
    """Copy the complete public members of these eight uniformly formatted builder classes."""
    lines = file.read_text().splitlines()
    for line, (name, alias) in sorted(methods.items(), reverse=True):
        end = line
        while end < len(lines) and (not lines[end] or lines[end].startswith(("     ", "    }", "    )"))):
            end += 1
        body = "\n".join(lines[line-1:end]).rstrip()
        copy = body.replace(f"fun {name}(", f"fun {alias}(", 1)
        if body.count("fun ") != 1 or copy == body:
            raise ValueError(f"Cannot clone {file}:{line}")
        lines.insert(end, copy + "\n")
    file.write_text("\n".join(lines) + "\n")


def compile_patch(api: Path, root: Path, batch: m.Batch, patch: m.Patch) -> bool:
    labels = dict(batch.labelled)
    edits = defaultdict(list)
    for site, label in patch.edits:
        edits[site.file].append((site, labels[label]))
    build = api / "build"
    main = build / "classes/kotlin/main"
    cp = os.pathsep.join([(build / "test.cp").read_text(), str(build / "classes/kotlin/test"),
                          str(build / "classes/java/test")])
    with tempfile.TemporaryDirectory(dir=api) as tmp:
        sources = []
        for file in sorted(set(batch.files) | edits.keys()):
            if not Path(file).is_relative_to("src/test/java") or ".." in Path(file).parts:
                raise ValueError(file)
            source = Path(tmp) / file
            source.parent.mkdir(parents=True, exist_ok=True)
            source.write_text(oracle.rewrite((root / file).read_text(), edits[file]))
            sources.append(str(source))
        run = subprocess.run([
            "java", "-Xmx2g", "-cp", (build / "compiler.cp").read_text(),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17", "-Xjvm-default=all",
            "-opt-in=com.squareup.kotlinpoet.DelicateKotlinPoetApi", f"-Xfriend-paths={main}",
            "-no-stdlib", "-no-reflect", "-classpath", cp, "-d", f"{tmp}/classes", *sources,
        ], capture_output=True, text=True)
        if run.returncode and "error:" not in run.stderr:
            raise ValueError(run.stderr[:1000])
        return run.returncode == 0


def qualify(root: Path, api: Path) -> None:
    clean(root, POET.tree)
    subprocess.run(["./gradlew", "--no-daemon", "testClasses"], cwd=root, check=True)
    probes = batch_oracle.probe(root, ".", [":compileKotlin", ":compileTestKotlin"], select=eligible)
    batches = list(select(root, probes))
    api.parent.mkdir(parents=True, exist_ok=True)
    git_copy = ["git", "clone", "-q", "--no-hardlinks", str(root), str(api)]
    subprocess.run(git_copy, check=True)
    output = api / "bindings.tsv"
    oracle.freeze(batches, output, builders=True)
    if output.read_bytes() != m.BUILDER_KEY.read_bytes():
        raise ValueError("Compiler bindings differ from the frozen key")
    methods = defaultdict(dict)
    for batch in batches:
        by_file = defaultdict(list)
        for _, target in batch.labelled:
            methods[target.file][target.line] = target.name, target.alias
            for site in target.sites:
                by_file[site.file].append((site, target))
        for path, changes in by_file.items():
            (api / path).write_text(oracle.rewrite((root / path).read_text(), changes))
    for path, names in methods.items():
        clone_methods(api / path, names)
    init = Path(__file__).with_name("builder-paths.gradle").resolve()
    subprocess.run(["./gradlew", "--no-daemon", "-I", str(init), "testClasses", "exportCheckPaths"],
                   check=True, cwd=api)
    clean(root, POET.tree)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--sources", type=Path)
    args = parser.parse_args()
    directory = args.directory.resolve()
    original = directory / "work" / POET.module
    stage(original, POET.module, args.sources)
    qualify(original, directory / "api" / POET.module)
