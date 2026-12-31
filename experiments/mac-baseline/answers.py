"""Decide whether one `kast uses --json` document is the complete answer to the question of a subject.

An exit code of 0 proves neither that the answer is complete nor that it describes the current sources.
"""

from __future__ import annotations

import hashlib
import json
from collections import Counter
from collections.abc import Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import cast


class ShapeError(Exception):
    """A JSON document does not have the shape that this experiment reads."""


def as_object(value: object, location: str) -> Mapping[str, object]:
    if not isinstance(value, dict):
        raise ShapeError(f"{location}: an object is required")
    return cast(Mapping[str, object], value)


def as_list(value: object, location: str) -> list[object]:
    if not isinstance(value, list):
        raise ShapeError(f"{location}: a list is required")
    return cast(list[object], value)


def member(value: Mapping[str, object], key: str, location: str) -> object:
    if key not in value:
        raise ShapeError(f"{location}.{key}: the field is missing")
    return value[key]


def text(value: Mapping[str, object], key: str, location: str) -> str:
    found = member(value, key, location)
    if not isinstance(found, str) or not found:
        raise ShapeError(f"{location}.{key}: text is required")
    return found


def count(value: Mapping[str, object], key: str, location: str) -> int:
    found = member(value, key, location)
    if not isinstance(found, int) or isinstance(found, bool) or found < 0:
        raise ShapeError(f"{location}.{key}: a count is required")
    return found


@dataclass(frozen=True, order=True)
class Place:
    file: str
    line: int


@dataclass(frozen=True)
class Edit:
    """One source change that removes the known use and adds one use in a new last line of the same file."""

    old: str
    new: str
    append: str

    def apply(self, source: str) -> str:
        if source.count(self.old) != 1 or self.old.count("\n") != self.new.count("\n"):
            raise ShapeError("edit: the old text must occur once and keep its number of lines")
        return source.replace(self.old, self.new) + self.append


@dataclass(frozen=True)
class Question:
    """The uses of one declaration, and one use that a person found in the sources."""

    name: str
    target: Place
    known_use: Place


@dataclass(frozen=True)
class Subject:
    """The clock stops at the answer to [main]. [second] reads code that a restore can miss while [main] stays complete.

    [baseline] is the published baseline of [revision], with its digest.
    """

    name: str
    repository: str
    revision: str
    baseline: str
    main: Question
    second: Question
    edit: Edit


def load_question(root: Mapping[str, object], key: str) -> Question:
    question = as_object(member(root, key, "subject"), key)
    known = as_object(member(question, "knownUse", key), "knownUse")
    return Question(
        name=text(question, "name", key),
        target=Place(text(question, "file", key), count(question, "line", key)),
        known_use=Place(text(known, "file", "knownUse"), count(known, "line", "knownUse")),
    )


def load_subject(path: Path) -> Subject:
    root = as_object(json.loads(path.read_text()), path.name)
    edit = as_object(member(root, "edit", path.name), "edit")
    return Subject(
        name=path.stem,
        repository=text(root, "repository", path.name),
        revision=text(root, "revision", path.name),
        baseline=text(root, "baseline", path.name),
        main=load_question(root, "main"),
        second=load_question(root, "second"),
        edit=Edit(text(edit, "old", "edit"), text(edit, "new", "edit"), text(edit, "append", "edit")),
    )


class Refusal(StrEnum):
    UNREADABLE = "UNREADABLE"
    PARTIAL = "PARTIAL"
    TOTAL_MISMATCH = "TOTAL_MISMATCH"
    KNOWN_USE_MISSING = "KNOWN_USE_MISSING"


@dataclass(frozen=True)
class Refused:
    refusal: Refusal
    detail: str


@dataclass(frozen=True)
class CompleteAnswer:
    """Each use with its context, in order, and the counts that `kast uses` gives without places."""

    uses: tuple[tuple[Place, str], ...]
    imports: int
    links: int
    callable_references: int
    labels: int

    @property
    def digest(self) -> str:
        rows = [[place.file, place.line, context] for place, context in self.uses]
        document = [rows, self.imports, self.links, self.callable_references, self.labels]
        return hashlib.sha256(json.dumps(document).encode()).hexdigest()

    def difference(self, later: CompleteAnswer) -> tuple[list[Place], list[Place]]:
        """The places that [later] lost and gained. A repeated place counts each time."""
        before = Counter(place for place, _ in self.uses)
        after = Counter(place for place, _ in later.uses)
        return sorted((before - after).elements()), sorted((after - before).elements())


def judge(document: str, expected: Place) -> CompleteAnswer | Refused:
    try:
        root = as_object(json.loads(document), "answer")
        completeness = as_object(member(root, "completeness", "answer"), "completeness")
        state = text(completeness, "state", "completeness")
        gaps = as_list(member(completeness, "gaps", "completeness"), "gaps")
        failures = count(completeness, "failures", "completeness")
        omissions = count(completeness, "omissions", "completeness")
        total = count(completeness, "total", "completeness")
        rows = [as_object(row, "uses") for row in as_list(member(root, "uses", "answer"), "uses")]
        answer = CompleteAnswer(
            uses=tuple(sorted(
                (Place(text(row, "file", "uses"), count(row, "line", "uses")), text(row, "context", "uses"))
                for row in rows
            )),
            imports=count(root, "import_lines", "answer"),
            links=count(root, "documentation_links", "answer"),
            callable_references=count(root, "callable_references", "answer"),
            labels=count(root, "labels", "answer"),
        )
    except (json.JSONDecodeError, ShapeError) as error:
        return Refused(Refusal.UNREADABLE, str(error))
    if state != "COMPLETE" or gaps or failures or omissions:
        return Refused(Refusal.PARTIAL, f"state={state} gaps={len(gaps)} failures={failures} omissions={omissions}")
    listed = len(answer.uses) + answer.imports + answer.links + answer.callable_references + answer.labels
    if listed != total:
        return Refused(Refusal.TOTAL_MISMATCH, f"the answer lists {listed} of {total}")
    if expected not in {place for place, _ in answer.uses}:
        return Refused(Refusal.KNOWN_USE_MISSING, f"{expected.file}:{expected.line}")
    return answer
