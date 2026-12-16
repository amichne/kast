"""Project the declared value-impact and affected-use flows onto one examined revision.

The flow model in `flow.py` comes from the definition's revision. This extractor reads only the
examined revision's files: `gradle/projects.tsv` names each module, and each stage anchor is checked
against its declaring file. A missing anchor stays in the graph with its finite status, so a
comparison shows where the declared flow and the source disagree.
"""

from __future__ import annotations

import json
import re
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import NoReturn, assert_never

from flow import EDGES, OUTCOMES, OWNERS, STAGES, Edge, Flow, Form, Outcome, Shape, Stage

PROTOCOL_VERSION = 0
INVENTORY = "gradle/projects.tsv"
INVENTORY_HEADER = "kind\tid\tdirectory\tcapability\trole"
DECLARATION_KEYWORDS = r"(?:class|interface|object|fun|typealias)"
ENUM_ENTRY = re.compile(r"^\s*([A-Z][A-Z0-9_]*)\s*(?:\(|,|;|$)")
MODIFIERS = r"(?:(?:public|internal|private|sealed|data|value|enum|abstract|open|fun|inline|suspend|annotation)\s+)*"


class AnchorStatus(StrEnum):
    RESOLVED = "resolved"
    FILE_MISSING = "file-missing"
    DECLARATION_MISSING = "declaration-missing"
    DECLARATION_AMBIGUOUS = "declaration-ambiguous"


@dataclass(frozen=True)
class RepositoryPath:
    """A `/`-separated path relative to the examined project."""

    value: str


@dataclass(frozen=True)
class ModuleId:
    """A Gradle project ID from the examined revision's inventory."""

    value: str


@dataclass(frozen=True)
class Revision:
    root: Path
    files: frozenset[RepositoryPath]

    def read(self, path: RepositoryPath) -> str:
        return (self.root / path.value).read_text(encoding="utf-8")


@dataclass(frozen=True)
class Resolved:
    line: int
    variants: tuple[str, ...]


@dataclass(frozen=True)
class Unresolved:
    status: AnchorStatus


type Anchor = Resolved | Unresolved


class RequestFailure(StrEnum):
    UNREADABLE = "The extractor request on stdin is not a JSON object."
    UNSUPPORTED_PROTOCOL = "The extractor request names an unsupported protocol version."
    NO_ROOT = "The extractor request names no repository root to read."
    NO_INVENTORY = "The examined revision has no gradle/projects.tsv."
    BAD_INVENTORY = "The examined revision's gradle/projects.tsv has an unknown header."


class ExtractionFailed(Exception):
    def __init__(self, failure: RequestFailure) -> None:
        super().__init__(failure.value)
        self.failure = failure


def declaration_pattern(form: Form, name: str) -> re.Pattern[str]:
    escaped = re.escape(name)
    match form:
        case Form.KOTLIN:
            return re.compile(rf"^\s*{MODIFIERS}{DECLARATION_KEYWORDS}\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?{escaped}\b(?!\.)")
        case Form.GO:
            return re.compile(rf"^func\s+(?:\([^)]*\)\s*)?{escaped}\b")
        case Form.SHELL:
            return re.compile(rf"^\s*{escaped}\s*\(\)")
        case _:
            assert_never(form)


def declaration_lines(source: str, form: Form, name: str) -> tuple[int, ...]:
    pattern = declaration_pattern(form, name)
    return tuple(index for index, line in enumerate(source.splitlines(), start=1) if pattern.search(line))


def sealed_variants(source: str, sealed: str) -> tuple[str, ...]:
    """Name the declarations in the anchor file whose supertype list names `sealed` directly."""
    variant = re.compile(
        rf"^\s*{MODIFIERS}(?:class|object|interface)\s+(\w+)(?:\s*<[^>]*>)?"
        rf"(?:\s+(?:private|internal|public|protected)?\s*constructor)?\s*(?:\(.*\))?"
        rf"\s*:\s*(?:[\w.<>]+(?:\([^)]*\))?\s*,\s*)*{re.escape(sealed)}\b(?!\.)"
    )
    return tuple(sorted({match.group(1) for line in source.splitlines() if (match := variant.search(line))}))


def enum_entries(source: str, line: int) -> tuple[str, ...]:
    """Name the entries of the enum declared on `line`, in declaration order, up to its first `;` or `}`."""
    entries: list[str] = []
    for text in source.splitlines()[line:]:
        stripped = text.strip()
        if stripped.startswith(("}", ";")):
            break
        if stripped.startswith(("/", "*", "@")) or not stripped:
            continue
        if match := ENUM_ENTRY.search(text):
            entries.append(match.group(1))
        if stripped.endswith(";"):
            break
    return tuple(entries)


def variants_of(source: str, line: int, declaration: str, shape: Shape | None) -> tuple[str, ...]:
    match shape:
        case None:
            return ()
        case Shape.SEALED:
            return sealed_variants(source, declaration)
        case Shape.ENUM:
            return enum_entries(source, line)
        case _:
            assert_never(shape)


def resolve(revision: Revision, path: RepositoryPath, form: Form, declaration: str, shape: Shape | None) -> Anchor:
    if path not in revision.files:
        return Unresolved(AnchorStatus.FILE_MISSING)
    source = revision.read(path)
    match declaration_lines(source, form, declaration):
        case ():
            return Unresolved(AnchorStatus.DECLARATION_MISSING)
        case (line,):
            return Resolved(line, variants_of(source, line, declaration, shape))
        case _:
            return Unresolved(AnchorStatus.DECLARATION_AMBIGUOUS)


def modules(revision: Revision) -> Mapping[str, ModuleId]:
    path = RepositoryPath(INVENTORY)
    if path not in revision.files:
        raise ExtractionFailed(RequestFailure.NO_INVENTORY)
    lines = revision.read(path).splitlines()
    if not lines or lines[0] != INVENTORY_HEADER:
        raise ExtractionFailed(RequestFailure.BAD_INVENTORY)
    rows = (line.split("\t") for line in lines[1:] if line)
    gradle = {row[2]: ModuleId(row[1]) for row in rows if len(row) == 5 and row[0] in ("member", "boundary")}
    return gradle | {owner.directory: ModuleId(owner.label) for owner in OWNERS}


def flow_label(flow: Flow) -> str:
    match flow:
        case Flow.VALUE:
            return "value impact investigation"
        case Flow.AFFECTED:
            return "affected-use trace"
        case Flow.SHARED:
            return "shared by both"
        case _:
            assert_never(flow)


def anchor_data(anchor: Anchor) -> dict[str, object]:
    match anchor:
        case Resolved(variants=variants):
            listed: dict[str, object] = {"variants": list(variants), "cases": len(variants)} if variants else {}
            return {"anchor": AnchorStatus.RESOLVED.value} | listed
        case Unresolved(status=status):
            return {"anchor": status.value}
        case _:
            assert_never(anchor)


def evidence(path: RepositoryPath, anchor: Anchor) -> list[dict[str, object]]:
    match anchor:
        case Resolved(line=line):
            return [{"kind": "declaration", "source": path.value, "location": {"line": line}}]
        case Unresolved():
            return [{"kind": "declared-anchor", "source": path.value}]
        case _:
            assert_never(anchor)


def confidence(anchor: Anchor) -> str:
    match anchor:
        case Resolved():
            return "derived"
        case Unresolved():
            return "inferred"
        case _:
            assert_never(anchor)


def warning(item: str, path: RepositoryPath, declaration: str, anchor: Anchor) -> list[dict[str, object]]:
    match anchor:
        case Resolved():
            return []
        case Unresolved(status=status):
            return [{"message": f"{item}: {declaration} is {status.value}", "path": path.value}]
        case _:
            assert_never(anchor)


def stage_icon(stage: Stage) -> str:
    match stage.form:
        case Form.SHELL:
            return "terminal"
        case Form.GO:
            return "command"
        case Form.KOTLIN:
            return "cpu" if "/adapters/intellij/" in stage.path else "workflow"
        case _:
            assert_never(stage.form)


def stage_entity(stage: Stage, anchor: Anchor) -> dict[str, object]:
    return {
        "id": f"stage:{stage.id}",
        "kind": "stage",
        "label": stage.label,
        "data": {
            "description": stage.summary,
            "flow": flow_label(stage.flow),
            "declaration": stage.declaration,
            "produces": stage.produces,
            "file": stage.path,
            "icon": stage_icon(stage),
        }
        | anchor_data(anchor),
        "evidence": evidence(RepositoryPath(stage.path), anchor),
        "confidence": confidence(anchor),
    }


def outcome_entity(outcome: Outcome, anchor: Anchor) -> dict[str, object]:
    return {
        "id": f"outcome:{outcome.id}",
        "kind": "outcome",
        "label": outcome.label,
        "data": {
            "description": outcome.summary,
            "flow": flow_label(outcome.flow),
            "declaration": outcome.declaration,
            "file": outcome.path,
            "icon": "flag",
        }
        | anchor_data(anchor),
        "evidence": evidence(RepositoryPath(outcome.path), anchor),
        "confidence": confidence(anchor),
    }


def module_of(path: str, owners: Mapping[str, ModuleId]) -> tuple[str, ModuleId] | None:
    candidates = [directory for directory in owners if path.startswith(directory + "/")]
    if not candidates:
        return None
    directory = max(candidates, key=len)
    return directory, owners[directory]


def extract(revision: Revision) -> dict[str, object]:
    owners = modules(revision)
    entities: list[dict[str, object]] = []
    relationships: list[dict[str, object]] = []
    warnings: list[dict[str, object]] = []
    module_entities: dict[str, dict[str, object]] = {}

    def contain(item_id: str, path: str) -> None:
        owner = module_of(path, owners)
        if owner is None:
            return
        directory, module = owner
        module_entities.setdefault(
            directory,
            {"id": f"module:{module.value}", "kind": "module", "label": module.value, "data": {"directory": directory}},
        )
        relationships.append(
            {"id": f"contains:{module.value}:{item_id}", "kind": "contains", "from": f"module:{module.value}", "to": item_id}
        )

    for stage in STAGES:
        path = RepositoryPath(stage.path)
        anchor = resolve(revision, path, stage.form, stage.declaration, None)
        entities.append(stage_entity(stage, anchor))
        warnings.extend(warning(stage.label, path, stage.declaration, anchor))
        contain(f"stage:{stage.id}", stage.path)

    for outcome in OUTCOMES:
        path = RepositoryPath(outcome.path)
        anchor = resolve(revision, path, Form.KOTLIN, outcome.declaration, outcome.shape)
        entities.append(outcome_entity(outcome, anchor))
        warnings.extend(warning(outcome.label, path, outcome.declaration, anchor))
        contain(f"outcome:{outcome.id}", outcome.path)
        relationships.append(
            {
                "id": f"stops:{outcome.raised_by}:{outcome.id}",
                "kind": "stops-with",
                "from": f"stage:{outcome.raised_by}",
                "to": f"outcome:{outcome.id}",
                "label": outcome.label,
            }
        )

    relationships.extend(edge_relationship(edge) for edge in EDGES)
    entities.extend(module_entities[directory] for directory in sorted(module_entities))
    extraction: dict[str, object] = {
        "protocolVersion": PROTOCOL_VERSION,
        "schema": "architecture/v0",
        "presence": "present",
        "entities": entities,
        "relationships": relationships,
        "metadata": {"flows": [flow_label(flow) for flow in Flow]},
    }
    return extraction | ({"warnings": warnings[:20]} if warnings else {})


def edge_relationship(edge: Edge) -> dict[str, object]:
    return {
        "id": f"flow:{edge.source}:{edge.target}",
        "kind": "flows-to",
        "from": f"stage:{edge.source}",
        "to": f"stage:{edge.target}",
        "label": edge.carries,
        "data": {"flow": flow_label(edge.flow)},
    }


def revision_from(request: object) -> Revision:
    if not isinstance(request, dict):
        raise ExtractionFailed(RequestFailure.UNREADABLE)
    fields: dict[str, object] = {str(key): value for key, value in request.items()}  # pyright: ignore[reportUnknownVariableType]
    if fields.get("protocolVersion") != PROTOCOL_VERSION:
        raise ExtractionFailed(RequestFailure.UNSUPPORTED_PROTOCOL)
    repository = fields.get("repository")
    if not isinstance(repository, dict):
        raise ExtractionFailed(RequestFailure.NO_ROOT)
    repo: dict[str, object] = {str(key): value for key, value in repository.items()}  # pyright: ignore[reportUnknownVariableType]
    root_value = repo.get("root")
    if not isinstance(root_value, str):
        raise ExtractionFailed(RequestFailure.NO_ROOT)
    project = repo.get("project")
    root = Path(root_value) / project if isinstance(project, str) else Path(root_value)
    return Revision(root, frozenset(RepositoryPath(path) for path in listed_files(repo, root)))


def listed_files(repository: Mapping[str, object], root: Path) -> Sequence[str]:
    """Read the runner's file list; walk the root only when the request names none."""
    listing = repository.get("files")
    if isinstance(listing, dict):
        file_value: object = listing.get("file")  # pyright: ignore[reportUnknownMemberType]
        if isinstance(file_value, str):
            loaded: object = json.loads(Path(file_value).read_text(encoding="utf-8"))
            if isinstance(loaded, list):
                return [str(path) for path in loaded]  # pyright: ignore[reportUnknownVariableType, reportUnknownArgumentType]
    return [path.relative_to(root).as_posix() for path in root.rglob("*") if path.is_file() and ".git" not in path.parts]


def fail(failure: RequestFailure) -> NoReturn:
    sys.stdout.write(json.dumps({"protocolVersion": PROTOCOL_VERSION, "failure": {"summary": failure.value}}) + "\n")
    sys.stderr.write(failure.value + "\n")
    raise SystemExit(1)


def main() -> None:
    try:
        request: object = json.loads(sys.stdin.read())
    except json.JSONDecodeError:
        fail(RequestFailure.UNREADABLE)
    try:
        extraction = extract(revision_from(request))
    except ExtractionFailed as failed:
        fail(failed.failure)
    sys.stdout.write(json.dumps(extraction, indent=1, sort_keys=False) + "\n")


if __name__ == "__main__":
    main()
