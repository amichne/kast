"""Read the product subset of the inventory owned by the Gradle settings plugin."""

import re
from collections.abc import Iterable
from dataclasses import dataclass
from enum import Enum


class Kind(str, Enum):
    PARENT = "parent"
    MEMBER = "member"
    BOUNDARY = "boundary"


@dataclass(frozen=True)
class Project:
    id: str
    directory: str
    capability: str
    role: str
    kind: Kind


def parse_projects(text: str) -> tuple[Project, ...]:
    """Reject ambiguous data before permitting CI to select fewer than all projects."""
    lines = text.splitlines()
    if not lines or lines[0] != "kind\tid\tdirectory\tcapability\trole":
        raise ValueError("invalid gradle/projects.tsv header")
    projects: list[Project] = []
    locations: dict[str, str] = {}
    parents: set[str] = set()
    boundaries: set[str] = set()
    for line in lines[1:]:
        tag, project_id, directory, capability, role = line.split("\t")
        kind = Kind(tag)
        if (
            not re.fullmatch(r"(:[a-z][a-z0-9-]*)+", project_id)
            or not re.fullmatch(r"[A-Za-z][A-Za-z0-9-]*(/[A-Za-z][A-Za-z0-9-]*)*", directory)
            or "build" in project_id.split(":")
            or "build" in directory.split("/")
            or project_id in locations
            or directory in locations.values()
        ):
            raise ValueError(f"invalid or duplicate mapping for {project_id} at {directory}")
        locations[project_id] = directory
        if kind is Kind.PARENT:
            if (capability, role) != ("-", "-"):
                raise ValueError(f"grouping project {project_id} cannot own a capability")
            parents.add(project_id)
            continue
        if not re.fullmatch(r"[a-z][a-z0-9-]*", capability) or not re.fullmatch("[A-Z][A-Z_]*", role):
            raise ValueError(f"invalid capability or role for {project_id}")
        if kind is Kind.BOUNDARY:
            if capability in boundaries:
                raise ValueError(f"duplicate boundary for {capability}")
            boundaries.add(capability)
        projects.append(Project(project_id, directory, capability, role, kind))
    if parents != {key.rpartition(":")[0] for key in locations} - {""}:
        raise ValueError("incomplete project hierarchy")
    if not projects or boundaries != {project.capability for project in projects}:
        raise ValueError("missing capability boundary")
    return tuple(projects)


def unowned_sources(paths: Iterable[str], roots: Iterable[str]) -> list[str]:
    """Find JVM files invisible to Gradle, including sources under arbitrary grouping directories."""
    prefixes = tuple(root + "/" for root in roots)
    fixtures = (
        "kotlin/adapters/intellij/relation/testData/request-response/",
        "kotlin/adapters/intellij/relation/testData/r1-value-flow/",
    )
    admitted = prefixes + fixtures
    return sorted(
        path
        for path in paths
        if path.startswith("kotlin/")
        and path.endswith((".kt", ".java"))
        and not path.startswith(admitted)
    )
