"""Rebuild the coverage pin and its vendored upstream evidence for the platform that the catalogue names.

Every input is read from a JetBrains source: the Kotlin Git revision, the bundled IDE plugin, and the published
FIR archives. The staged result must pass the strict inventory audit before one checked-in file changes.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from collections import defaultdict
from pathlib import Path
from typing import Literal
from zipfile import BadZipFile, ZipFile

from pydantic import ValidationError

import inventory
from inventory import Accepted, Code, Record, Rejected, issue

RESOLVER_ROOT = "analysis/analysis-api/testData/components/resolver/"
TREE_GENERATOR = "compiler/fir/tree/tree-generator"
FIR_TREE = f"{TREE_GENERATOR}/src/org/jetbrains/kotlin/fir/tree/generator/FirTree.kt"
FIR_VISITOR = "compiler/fir/tree/gen/org/jetbrains/kotlin/fir/visitors/FirVisitor.kt"
VENDORED = (
    (FIR_TREE, "upstream/FirTree.kt"),
    (FIR_VISITOR, "upstream/FirVisitor.kt"),
    (f"{TREE_GENERATOR}/Readme.md", "upstream/Readme.md"),
    ("license/LICENSE.txt", "upstream/LICENSE.txt"),
)
INVOCATION_KIND = "org.jetbrains.kotlin.analysis.api.contracts.description.KaContractInvocationKind"
ARTIFACT = "kotlin-compiler-fir-for-ide"
RECORDED_CATALOGUE = "tooling/fixtures/recorded-catalogue.toml"


class RefreshRequest(Record):
    root: Path
    catalogue: Path
    kotlin_checkout: Path
    revision: str
    idea_home: Path
    fir_release: Path
    javap: Path


class RefreshReport(Record):
    gate: Literal["COVERAGE_PIN_REFRESH"] = "COVERAGE_PIN_REFRESH"
    status: Literal["PASS", "FAIL"]
    platform_build: str = ""
    adapter_compiler_version: str = ""
    upstream_commit: str = ""
    added_elements: tuple[str, ...] = ()
    removed_elements: tuple[str, ...] = ()
    issues: tuple[inventory.Issue, ...] = ()


class RefreshError(Exception):
    """Carries one typed rejection to the single boundary in `refresh`."""

    def __init__(self, *issues: inventory.Issue) -> None:
        super().__init__(issues)
        self.issues = issues


def accept[T](result: Accepted[T] | Rejected) -> T:
    match result:
        case Accepted(value=value):
            return value
        case Rejected(issues=issues):
            raise RefreshError(*issues)


def sha256(payload: bytes) -> str:
    return hashlib.sha256(payload).hexdigest()


def git_blob(payload: bytes) -> str:
    header = b"blob " + str(len(payload)).encode("ascii") + b"\0"
    return hashlib.sha1(header + payload, usedforsecurity=False).hexdigest()


def tsv(model: type[Record], rows: tuple[Record, ...]) -> bytes:
    stream = io.StringIO()
    writer = csv.writer(stream, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE)
    writer.writerow(model.model_fields)
    writer.writerows(tuple(row.model_dump(mode="json").values()) for row in rows)
    return stream.getvalue().encode("utf-8")


class UpstreamRevision:
    """One Git revision. The checkout can be a partial clone; Git then fetches each blob that is read."""

    def __init__(self, checkout: Path, revision: str) -> None:
        self._checkout = checkout
        self.commit = self._git("rev-parse", "--verify", f"{revision}^{{commit}}").decode().strip()
        self.blobs: dict[str, str] = {}
        for entry in self._git("ls-tree", "-r", "-z", self.commit).decode("utf-8").split("\0"):
            if entry:
                metadata, path = entry.split("\t", 1)
                self.blobs[path] = metadata.split()[2]

    def _git(self, *arguments: str) -> bytes:
        result = subprocess.run(
            ["git", "-C", str(self._checkout), *arguments], capture_output=True, check=False
        )
        if result.returncode != 0:
            detail = result.stderr.decode("utf-8", "replace").strip()
            raise RefreshError(issue(Code.UNREADABLE, f"git {arguments[0]}: {detail}"))
        return result.stdout

    def commit_object(self) -> bytes:
        return self._git("cat-file", "commit", self.commit)

    def read(self, path: str) -> bytes:
        if path not in self.blobs:
            raise RefreshError(issue(Code.STALE_UPSTREAM, f"Absent upstream: {path}"))
        return self._git("cat-file", "blob", self.blobs[path])


def source_map(
    upstream: UpstreamRevision, sources: bytes
) -> tuple[inventory.PublishedFirSource, ...]:
    """Each published Kotlin source must be the bytes of exactly one upstream path with the same package path."""
    paths: defaultdict[str, list[str]] = defaultdict(list)
    for path, blob in upstream.blobs.items():
        paths[blob].append(path)
    rows: list[inventory.PublishedFirSource] = []
    with ZipFile(io.BytesIO(sources)) as archive:
        for entry in sorted(name for name in archive.namelist() if name.endswith(".kt")):
            payload = archive.read(entry)
            blob = git_blob(payload)
            candidates = [path for path in paths[blob] if path.endswith("/" + entry)]
            if len(candidates) != 1:
                raise RefreshError(
                    issue(
                        Code.SOURCE_PROVENANCE_REJECTED,
                        f"{entry}: {len(candidates)} upstream paths in {upstream.commit}",
                    )
                )
            rows.append(
                inventory.PublishedFirSource(
                    source_path=candidates[0],
                    git_blob=blob,
                    archive_entry=entry,
                    sha256=sha256(payload),
                )
            )
    return tuple(rows)


def carried_classifications(
    elements: tuple[inventory.Element, ...], recorded: tuple[inventory.Classification, ...]
) -> tuple[inventory.Classification, ...]:
    """Keep each reviewed disposition. A new element has no evidence, so it starts as unsupported."""
    known = {row.element_id: row for row in recorded}
    current = {row.element_id for row in elements}
    lost = [
        row.element_id
        for row in recorded
        if row.element_id not in current and row.disposition != inventory.Disposition.UNSUPPORTED
    ]
    if lost:
        raise RefreshError(
            *(
                issue(Code.EXTRA_CLASSIFICATION, f"Reviewed element is gone: {name}")
                for name in lost
            )
        )
    rows: list[inventory.Classification] = []
    for element in elements:
        location = f"upstream/FirTree.kt#L{element.source_line}"
        if element.element_id in known:
            row = known[element.element_id]
            evidence = re.sub(r"upstream/FirTree\.kt#L\d+", location, row.evidence)
            rows.append(row.model_copy(update={"evidence": evidence}))
        else:
            rows.append(
                inventory.Classification(
                    element_id=element.element_id,
                    disposition=inventory.Disposition.UNSUPPORTED,
                    reason=(
                        f"No item-specific executable oracle proves this {element.category} "
                        "element for the declared callback relation."
                    ),
                    evidence=location,
                    case_ids="",
                )
            )
    return tuple(rows)


def adapter_jars(idea_home: Path) -> inventory.AdapterJars:
    library = idea_home / "plugins/Kotlin/lib"
    return inventory.AdapterJars(
        plugin=library / "kotlin-plugin.jar",
        compiler_common=library / "intellij.libraries.kotlinc.kotlin.compiler.common.jar",
        fir=library / "intellij.libraries.kotlinc.kotlin.compiler.fir.jar",
        analysis_api=library / "modules/intellij.libraries.kotlinc.analysis.api.jar",
    )


def archive_text(jar: Path, entry: str) -> str:
    with ZipFile(jar) as archive:
        return archive.read(entry).decode("utf-8").strip()


def published_file(release: Path, version: str, suffix: str) -> bytes:
    return (release / f"{ARTIFACT}-{version}{suffix}").read_bytes()


def published_jar(release: Path, version: str, suffix: str) -> tuple[bytes, bytes]:
    payload = published_file(release, version, suffix)
    checksum = published_file(release, version, suffix + ".sha1")
    if hashlib.sha1(payload, usedforsecurity=False).hexdigest() != checksum.decode("ascii").strip():
        raise RefreshError(
            issue(Code.SOURCE_PROVENANCE_REJECTED, f"{ARTIFACT}-{version}{suffix}: SHA-1 differs")
        )
    return payload, checksum


def toml_table(record: Record) -> str:
    """A JSON string, integer or array of strings is also a TOML value."""
    values = record.model_dump(mode="json", exclude={"published_fir"})
    return "".join(
        f"{name} = {json.dumps(value, ensure_ascii=False, indent=2)}\n"
        for name, value in values.items()
    )


def pin_toml(pin: inventory.Pin) -> bytes:
    table = toml_table(pin)
    if pin.published_fir is not None:
        table += "\n[published_fir]\n" + toml_table(pin.published_fir)
    return table.encode("utf-8")


def visitor_population(jars: inventory.AdapterJars, javap: Path) -> tuple[str, ...]:
    output = accept(inventory.JavapInspector(executable=javap).inspect(jars.fir))
    return accept(inventory.parse_binary_visitor(output))


def invocation_kinds(jars: inventory.AdapterJars, javap: Path) -> tuple[str, ...]:
    output = accept(
        inventory.JavapInspector(executable=javap, class_name=INVOCATION_KIND).inspect(
            jars.analysis_api
        )
    )
    return tuple(re.findall(rf"static final {re.escape(INVOCATION_KIND)} (\w+);", output))


def class_count(archive: bytes) -> int:
    with ZipFile(io.BytesIO(archive)) as jar:
        return sum(name.endswith(".class") for name in jar.namelist())


def plan(request: RefreshRequest) -> tuple[inventory.Pin, dict[str, bytes]]:
    """Derive the new pin and every file that it names. The order follows the data: upstream, archives, pin."""
    recorded = accept(inventory.read_pin(request.root))
    versions = inventory.Catalogue.model_validate(
        tomllib.loads(request.catalogue.read_text(encoding="utf-8"))
    ).versions
    upstream = UpstreamRevision(request.kotlin_checkout, request.revision)
    files = {local: upstream.read(path) for path, local in VENDORED}
    files["upstream/commit.txt"] = upstream.commit_object()

    elements = accept(inventory.extract_elements(files["upstream/FirTree.kt"].decode("utf-8")))
    classifications = accept(
        inventory.table(request.root / "classifications.tsv", inventory.Classification)
    )
    files["inventory.tsv"] = tsv(inventory.Element, elements)
    files["classifications.tsv"] = tsv(
        inventory.Classification, carried_classifications(elements, classifications)
    )
    files["upstream/resolver-source-index.tsv"] = tsv(
        inventory.SourceFile,
        tuple(
            inventory.SourceFile(source_path=path, git_blob=blob)
            for path, blob in sorted(upstream.blobs.items())
            if path.startswith(RESOLVER_ROOT) and path.endswith(".kt")
        ),
    )
    fixtures: list[inventory.Fixture] = []
    for row in accept(inventory.table(request.root / "selected-fixtures.tsv", inventory.Fixture)):
        payload = upstream.read(row.source_path)
        files[row.local_path] = payload
        fixtures.append(
            row.model_copy(update={"git_blob": git_blob(payload), "sha256": sha256(payload)})
        )
    files["selected-fixtures.tsv"] = tsv(inventory.Fixture, tuple(fixtures))

    jars = adapter_jars(request.idea_home)
    files["upstream/binary-fir-elements.txt"] = "".join(
        f"{name}\n" for name in visitor_population(jars, request.javap)
    ).encode("utf-8")
    compiler = archive_text(jars.compiler_common, "META-INF/compiler.version")
    plugin = re.search(
        r"<version>([^<]+)</version>", archive_text(jars.plugin, "META-INF/plugin.xml")
    )
    if plugin is None:
        raise RefreshError(issue(Code.BINARY_READ_FAILED, "The plugin descriptor has no version"))
    binary, binary_sha1 = published_jar(request.fir_release, compiler, ".jar")
    sources, sources_sha1 = published_jar(request.fir_release, compiler, "-sources.jar")
    mappings = source_map(upstream, sources)
    files["upstream/provenance/fir-binary.sha1"] = binary_sha1
    files["upstream/provenance/fir-sources.sha1"] = sources_sha1
    files["upstream/provenance/fir.pom"] = published_file(request.fir_release, compiler, ".pom")
    files["upstream/provenance/fir.spdx.json"] = published_file(
        request.fir_release, compiler, ".spdx.json"
    )
    files["upstream/provenance/fir-source-map.tsv"] = tsv(inventory.PublishedFirSource, mappings)
    published = inventory.PublishedFirPin(
        version=compiler,
        binary_sha256=sha256(binary),
        sources_sha256=sha256(sources),
        pom_sha256=sha256(files["upstream/provenance/fir.pom"]),
        sbom_sha256=sha256(files["upstream/provenance/fir.spdx.json"]),
        source_map_sha256=sha256(files["upstream/provenance/fir-source-map.tsv"]),
        class_count=class_count(binary),
        source_count=len(mappings),
    )
    pin = recorded.model_copy(
        update={
            "upstream_tag": request.revision,
            "upstream_commit": upstream.commit,
            "source_path": FIR_TREE,
            "source_sha256": sha256(files["upstream/FirTree.kt"]),
            "visitor_sha256": sha256(files["upstream/FirVisitor.kt"]),
            "fixture_index_sha256": sha256(files["upstream/resolver-source-index.tsv"]),
            "selected_fixture_manifest_sha256": sha256(files["selected-fixtures.tsv"]),
            "binary_population_sha256": sha256(files["upstream/binary-fir-elements.txt"]),
            "platform_build": versions.idea_build,
            "kotlin_gradle_version": versions.kotlin,
            "plugin_version": plugin.group(1),
            "plugin_sha256": sha256(jars.plugin.read_bytes()),
            "adapter_compiler_version": compiler,
            "compiler_common_sha256": sha256(jars.compiler_common.read_bytes()),
            "fir_jar_sha256": sha256(jars.fir.read_bytes()),
            "analysis_api_sha256": sha256(jars.analysis_api.read_bytes()),
            "standalone_compiler_version": (
                (request.idea_home / "plugins/Kotlin/kotlinc/build.txt").read_text("utf-8").strip()
            ),
            "analysis_api_invocation_kinds": invocation_kinds(jars, request.javap),
            "correspondence": "EXACT_SOURCE",
            "correspondence_limit": (
                f"The {published.source_count} Kotlin sources published for {compiler} match upstream "
                f"Git blobs. The {published.class_count} published classes match the bundled FIR jar. "
                "This proves the published FIR scope, not the whole compiler Git revision."
            ),
            "published_fir": published,
        }
    )
    files["pin.toml"] = pin_toml(pin)
    files[RECORDED_CATALOGUE] = (
        "# The version catalogue that the pin describes. `refresh.py` writes it. The tests audit the recorded\n"
        "# evidence against it, so they stay independent of the live gradle/libs.versions.toml.\n"
        f'[versions]\nkotlin = "{versions.kotlin}"\nidea-platform-build = "{versions.idea_build}"\n'
    ).encode()
    return pin, files


def write(root: Path, files: dict[str, bytes]) -> None:
    for relative, payload in files.items():
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        _ = target.write_bytes(payload)


def staged_issues(
    request: RefreshRequest, pin: inventory.Pin, files: dict[str, bytes]
) -> tuple[inventory.Issue, ...]:
    """Run the strict audit on a copy. Case evidence belongs to the later native run, not to this refresh."""
    with tempfile.TemporaryDirectory(prefix="kast-coverage-refresh-") as owned:
        staged = Path(owned) / "coverage"
        _ = shutil.copytree(
            request.root, staged, ignore=shutil.ignore_patterns(".venv", "evidence", "__pycache__")
        )
        write(staged, files)
        prefix = f"{ARTIFACT}-{pin.adapter_compiler_version}"
        distribution = accept(
            inventory.observe_distribution(
                pin,
                adapter_jars(request.idea_home),
                inventory.JavapInspector(executable=request.javap),
                source_artifacts=(
                    staged,
                    request.fir_release / f"{prefix}.jar",
                    request.fir_release / f"{prefix}-sources.jar",
                ),
            )
        )
        report = inventory.audit(
            staged,
            request.catalogue,
            gate=inventory.InventoryGate.EXACT_SOURCE,
            distribution=distribution,
        )
    return tuple(item for item in report.issues if item.code != Code.MISSING_CASE_EVIDENCE)


def refresh(request: RefreshRequest) -> RefreshReport:
    try:
        before = accept(inventory.table(request.root / "inventory.tsv", inventory.Element))
        pin, files = plan(request)
        issues = staged_issues(request, pin, files)
        if issues:
            return RefreshReport(status="FAIL", issues=issues)
        write(request.root, files)
        after = accept(inventory.table(request.root / "inventory.tsv", inventory.Element))
    except RefreshError as rejected:
        return RefreshReport(status="FAIL", issues=rejected.issues)
    except (OSError, BadZipFile, KeyError, UnicodeDecodeError) as error:
        return RefreshReport(
            status="FAIL", issues=(issue(Code.UNREADABLE, f"{type(error).__name__}: {error}"),)
        )
    except (ValidationError, tomllib.TOMLDecodeError) as error:
        return RefreshReport(
            status="FAIL", issues=(issue(Code.INVALID_INPUT, type(error).__name__),)
        )
    old, new = ({row.element_id for row in rows} for rows in (before, after))
    return RefreshReport(
        status="PASS",
        platform_build=pin.platform_build,
        adapter_compiler_version=pin.adapter_compiler_version,
        upstream_commit=pin.upstream_commit,
        added_elements=tuple(sorted(new - old)),
        removed_elements=tuple(sorted(old - new)),
    )


def main(arguments: list[str]) -> int:
    coverage = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--root", type=Path, default=coverage)
    _ = parser.add_argument(
        "--catalogue", type=Path, default=coverage.parents[1] / "gradle/libs.versions.toml"
    )
    _ = parser.add_argument("--kotlin-checkout", type=Path, required=True)
    _ = parser.add_argument("--revision", required=True, help="the upstream build tag")
    _ = parser.add_argument("--idea-home", type=Path, required=True)
    _ = parser.add_argument(
        "--fir-release", type=Path, required=True, help="directory of the published FIR files"
    )
    _ = parser.add_argument("--javap", type=Path, default=Path("javap"))
    report = refresh(RefreshRequest.model_validate(vars(parser.parse_args(arguments))))
    print(report.model_dump_json())
    return 0 if report.status == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
