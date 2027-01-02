"""One bounded discovery window over already admitted immutable developer releases."""

from __future__ import annotations

import json
import re
import sys
from collections.abc import Callable
from dataclasses import asdict, dataclass
from enum import StrEnum
from pathlib import Path
from typing import TypeGuard

if not sys.flags.isolated:
    # managed_release names its assets from the launch line in composition_platform.
    sys.path[:0] = [
        str(Path(__file__).resolve().parents[3] / "packaging/internal" / family)
        for family in ("installation", "composition")
    ]
import managed_release as product

MAXIMUM_PUBLICATION_TRIES = 4
MAXIMUM_CATALOG_BYTES = 65_536
WINDOW = 5
SCHEMA = 2
SHA = re.compile(r"[0-9a-f]{40}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")
VERSION = re.compile(r"0\.0\.[1-9][0-9]*\Z")


class Failure(StrEnum):
    CATALOG_INVALID = "CATALOG_INVALID"
    IDENTITY_CONFLICT = "IDENTITY_CONFLICT"
    MAIN_HISTORY_UNPROVEN = "MAIN_HISTORY_UNPROVEN"
    CONCURRENT_CHANGE = "CONCURRENT_CHANGE"
    REMOTE_UNAVAILABLE = "REMOTE_UNAVAILABLE"
    REMOTE_INVALID = "REMOTE_INVALID"
    ASSET_MISMATCH = "ASSET_MISMATCH"
    DRAFT_VISIBILITY_UNPROVEN = "DRAFT_VISIBILITY_UNPROVEN"
    RELEASE_DISCOVERY_INCOMPLETE = "RELEASE_DISCOVERY_INCOMPLETE"
    RELEASE_IDENTITY_CONFLICT = "RELEASE_IDENTITY_CONFLICT"
    RELEASE_TAG_ABSENT = "RELEASE_TAG_ABSENT"
    WORKFLOWS_CHANGED_ON_MAIN = "WORKFLOWS_CHANGED_ON_MAIN"


class CommitResult(StrEnum):
    COMMITTED = "COMMITTED"
    CONTENDED = "CONTENDED"
    UNCHANGED = "UNCHANGED"


@dataclass(frozen=True, slots=True)
class ProductBuild:
    mainRevision: str
    releaseTag: str
    record: product.ProductRecord
    recordSha256: str

    @property
    def buildRevision(self) -> str:
        return self.record.sourceRevision

    @property
    def sourceTree(self) -> str:
        return self.record.sourceTree

    @property
    def version(self) -> str:
        return self.record.version


@dataclass(frozen=True, slots=True)
class Catalog:
    schemaVersion: int
    builds: tuple[ProductBuild, ...]


@dataclass(frozen=True, slots=True)
class Snapshot:
    head: str
    tree: str
    catalog: Catalog
    absent: bool
    pointer: str | None = None
    # The saved file of the incoming build, which stays when the catalog drops the build.
    selectable: str | None = None


def mapping(value: object) -> TypeGuard[dict[object, object]]:
    return isinstance(value, dict)


def sequence(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


def valid(build: ProductBuild) -> bool:
    return (
        SHA.fullmatch(build.mainRevision) is not None
        and build.mainRevision != "0" * 40
        and build.mainRevision == build.record.sourceRevision
        and build.releaseTag == f"developer-v{build.version}"
        and DIGEST.fullmatch(build.recordSha256) is not None
        and product.decode_product_record(json.dumps(asdict(build.record)).encode()) == build.record
    )


def build(value: object) -> ProductBuild | Failure:
    if not mapping(value) or set(value) != {"mainRevision", "releaseTag", "record", "recordSha256"}:
        return Failure.CATALOG_INVALID
    main, tag, digest = value["mainRevision"], value["releaseTag"], value["recordSha256"]
    record = product.parse_product_record(value["record"])
    if (
        not isinstance(main, str)
        or not isinstance(tag, str)
        or not isinstance(digest, str)
        or isinstance(record, product.Failure)
    ):
        return Failure.CATALOG_INVALID
    admitted = ProductBuild(main, tag, record, digest)
    return admitted if valid(admitted) else Failure.CATALOG_INVALID


def unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate field")
    return result


def decode(raw: str) -> Catalog | Failure:
    if len(raw.encode()) > MAXIMUM_CATALOG_BYTES:
        return Failure.CATALOG_INVALID
    try:
        value: object = json.loads(raw, object_pairs_hook=unique_object)
    except (ValueError, RecursionError):
        return Failure.CATALOG_INVALID
    if not mapping(value) or set(value) != {"schemaVersion", "builds"}:
        return Failure.CATALOG_INVALID
    if type(value["schemaVersion"]) is not int or value["schemaVersion"] != SCHEMA:
        return Failure.CATALOG_INVALID
    values = value["builds"]
    if not sequence(values) or len(values) > WINDOW:
        return Failure.CATALOG_INVALID
    entries: list[ProductBuild] = []
    for item in values:
        admitted = build(item)
        if isinstance(admitted, Failure):
            return Failure.CATALOG_INVALID
        entries.append(admitted)
    if len({item.mainRevision for item in entries}) != len(entries):
        return Failure.CATALOG_INVALID
    return Catalog(SCHEMA, tuple(entries))


def encode(catalog: Catalog) -> str:
    return json.dumps(asdict(catalog), separators=(",", ":")) + "\n"


def merge(
    current: Catalog, incoming: ProductBuild, main_history: tuple[str, ...]
) -> Catalog | Failure:
    """History lists source identities newest first. Job time and version do not order builds."""
    if (
        current.schemaVersion != SCHEMA
        or len(current.builds) > WINDOW
        or not valid(incoming)
        or not all(valid(item) for item in current.builds)
        or len({item.mainRevision for item in current.builds}) != len(current.builds)
    ):
        return Failure.CATALOG_INVALID
    positions = {revision: index for index, revision in enumerate(main_history)}
    if len(positions) != len(main_history) or any(
        item.mainRevision not in positions for item in (*current.builds, incoming)
    ):
        return Failure.MAIN_HISTORY_UNPROVEN
    if (
        tuple(sorted(current.builds, key=lambda item: positions[item.mainRevision]))
        != current.builds
    ):
        return Failure.CATALOG_INVALID
    previous = next(
        (item for item in current.builds if item.mainRevision == incoming.mainRevision), None
    )
    if previous is not None and previous != incoming:
        return Failure.IDENTITY_CONFLICT
    entries = current.builds if previous is not None else (*current.builds, incoming)
    return Catalog(
        SCHEMA,
        tuple(sorted(entries, key=lambda item: positions[item.mainRevision])[:WINDOW]),
    )


def latest_pointer(catalog: Catalog) -> str:
    newest = catalog.builds[0]
    return f"{newest.releaseTag} {newest.version} {newest.buildRevision}\n"


def selectable(build: ProductBuild) -> str:
    """The installer reads this catalog of one build when `builds.json` no longer lists it."""
    return encode(Catalog(SCHEMA, (build,)))


type Read = Callable[[], Snapshot | Failure]
type History = Callable[[tuple[str, ...]], tuple[str, ...] | Failure]
type Retain = Callable[[Catalog], Catalog | Failure]


@dataclass(frozen=True, slots=True)
class Plan:
    """The catalog that one publication writes over the snapshot that it read."""

    snapshot: Snapshot
    merged: Catalog


def plan(incoming: ProductBuild, read: Read, retain: Retain, history: History) -> Plan | Failure:
    """Read-only, so a publication can prove that the catalog admits its build before any upload."""
    snapshot = read()
    if isinstance(snapshot, Failure):
        return snapshot
    if snapshot.selectable not in (None, selectable(incoming)):
        return Failure.IDENTITY_CONFLICT
    retained = retain(snapshot.catalog)
    if isinstance(retained, Failure):
        return retained
    revisions = tuple(dict.fromkeys(item.mainRevision for item in (*retained.builds, incoming)))
    ordered = history(revisions)
    if isinstance(ordered, Failure):
        return ordered
    merged = merge(retained, incoming, ordered)
    return merged if isinstance(merged, Failure) else Plan(snapshot, merged)


def publish(
    incoming: ProductBuild,
    read: Read,
    retain: Retain,
    history: History,
    commit: Callable[[Snapshot, Catalog, str], CommitResult | Failure],
) -> CommitResult | Failure:
    """A contended fast-forward guard always restarts from the newest admitted snapshot."""
    for _ in range(MAXIMUM_PUBLICATION_TRIES):
        planned = plan(incoming, read, retain, history)
        if isinstance(planned, Failure):
            return planned
        snapshot, merged = planned.snapshot, planned.merged
        if (
            not snapshot.absent
            and merged == snapshot.catalog
            and snapshot.pointer == latest_pointer(merged)
            and snapshot.selectable is not None
        ):
            return CommitResult.UNCHANGED
        result = commit(snapshot, merged, latest_pointer(merged))
        if result is not CommitResult.CONTENDED:
            return result
    return Failure.CONCURRENT_CHANGE
