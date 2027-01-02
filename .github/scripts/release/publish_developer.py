#!/usr/bin/env -S uv run --locked --script
# /// script
# requires-python = ">=3.12,<3.14"
# dependencies = []
# [tool.uv]
# no-build = true
# required-version = ">=0.12.9"
# [[tool.uv.index]]
# name = "pypi"
# url = "https://pypi.org/simple"
# default = true
# ///
"""Publish admitted candidate bytes before an atomic developer catalog update."""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from collections.abc import Callable, Sequence
from dataclasses import asdict, dataclass
from enum import StrEnum
from pathlib import Path
from urllib.parse import quote

import build_candidate
import developer_catalog as catalog
import product_candidate

BRANCH = "developer-latest"
MAXIMUM_API_BYTES = 262_144
MAXIMUM_DISCOVERY_PAGES = 100
MAXIMUM_REFUSAL_CHARACTERS = 500
UPLOAD_ATTEMPTS = 3
# An asset in one of these states has a name, but its bytes are not stored.
PARTIAL_ASSET_STATES = ("starter", "open")


class Stage(StrEnum):
    INPUT = "INPUT"
    QUALIFICATION = "QUALIFICATION"
    IMMUTABLE_RELEASE = "IMMUTABLE_RELEASE"
    CATALOG = "CATALOG"


@dataclass(frozen=True, slots=True)
class Rejected:
    stage: Stage
    reason: catalog.Failure | build_candidate.Failure | ReleaseNotesFailure
    evidence: tuple[ReleaseEvidence, ...] = ()


@dataclass(frozen=True, slots=True)
class PublicationAsset:
    source: Path
    sha256: str
    bytes: int


# GitHub refuses a release body above 125,000 characters. The notes and the rendered body,
# which appends byte provenance to the notes, are both held to it.
MAXIMUM_RELEASE_BODY_CHARACTERS = 125_000


class ReleaseNotesFailure(StrEnum):
    ABSENT = "RELEASE_NOTES_ABSENT"
    EMPTY = "RELEASE_NOTES_EMPTY"
    TOO_LARGE = "RELEASE_NOTES_TOO_LARGE"
    UNREADABLE = "RELEASE_NOTES_UNREADABLE"


@dataclass(frozen=True, slots=True)
class ReleaseNotes:
    """Reviewed Markdown from main that becomes the body of one stable release."""

    text: str


def read_release_notes(path: Path) -> ReleaseNotes | ReleaseNotesFailure:
    """Admit the checked-in notes before any download or remote effect."""
    try:
        if path.is_symlink() or not path.is_file():
            return ReleaseNotesFailure.ABSENT
        text = path.read_bytes().decode("utf-8")
    except FileNotFoundError:
        return ReleaseNotesFailure.ABSENT
    except (OSError, UnicodeDecodeError):
        return ReleaseNotesFailure.UNREADABLE
    if not text.strip():
        return ReleaseNotesFailure.EMPTY
    if len(text) > MAXIMUM_RELEASE_BODY_CHARACTERS:
        return ReleaseNotesFailure.TOO_LARGE
    return ReleaseNotes(text)


@dataclass(frozen=True, slots=True)
class StablePromotion:
    """A public name for retained bytes; it cannot exist without its release notes."""

    mapping: catalog.product.ReleaseMapping
    notes: ReleaseNotes


@dataclass(frozen=True, slots=True)
class PreparedPublication:
    build: catalog.ProductBuild
    assets: tuple[PublicationAsset, ...]
    stable: StablePromotion | None = None


@dataclass(frozen=True, slots=True)
class IncompleteDraft:
    missing: tuple[PublicationAsset, ...]


class ReleaseState(StrEnum):
    COMPLETE_DRAFT = "COMPLETE_DRAFT"
    PUBLISHED = "PUBLISHED"


@dataclass(frozen=True, slots=True)
class ReleaseId:
    value: int

    def __post_init__(self) -> None:
        if type(self.value) is not int or self.value <= 0:
            raise ValueError("release ID must be a positive integer")


class ReleaseEffect(StrEnum):
    UNCHANGED = "UNCHANGED"
    RECONCILED = "RECONCILED"


@dataclass(frozen=True, slots=True)
class PublishedRelease:
    identity: ReleaseId
    prepared: PreparedPublication
    effect: ReleaseEffect


@dataclass(frozen=True, slots=True)
class InspectedRelease:
    identity: ReleaseId
    upload_url: str
    state: IncompleteDraft | ReleaseState


class DiscoveryState(StrEnum):
    ABSENT = "ABSENT"


@dataclass(frozen=True, slots=True)
class DiscoveredRelease:
    identity: ReleaseId
    tag_name: str
    draft: bool


class ResponseProjection(StrEnum):
    RELEASE_DISCOVERY = "[.[] | {id,tag_name,draft}]"


class InterruptedUpload(StrEnum):
    """What GitHub holds under an asset name after an upload without a confirmed answer."""

    ABSENT = "ABSENT"
    STORED = "STORED"
    UNRESOLVED = "UNRESOLVED"


class UploadState(StrEnum):
    STORED = "STORED"
    INCOMPLETE = "INCOMPLETE"


class TagState(StrEnum):
    MATCHING = "MATCHING"
    ABSENT = "ABSENT"


class ReleaseOperation(StrEnum):
    DISCOVER = "DISCOVER"
    CREATE = "CREATE"
    UPLOAD = "UPLOAD"
    PUBLISH = "PUBLISH"
    INSPECT = "INSPECT"


@dataclass(frozen=True, slots=True)
class ProcessResult:
    exit: int
    output: bytes


@dataclass(frozen=True, slots=True)
class ApiDocument:
    value: object
    has_next: bool = False


class ApiFailure(StrEnum):
    ABSENT = "ABSENT"
    CONTENDED = "CONTENDED"
    FORBIDDEN = "FORBIDDEN"
    UNAVAILABLE = "UNAVAILABLE"
    INVALID = "INVALID"


class DraftVisibility(StrEnum):
    OBSERVED = "DRAFT_OBSERVED"
    UNPROVEN = "DRAFT_VISIBILITY_UNPROVEN"


@dataclass(frozen=True, slots=True)
class ReleaseEvent:
    operation: ReleaseOperation
    outcome: ApiFailure | ReleaseState | DraftVisibility
    identity: ReleaseId | None = None


@dataclass(frozen=True, slots=True)
class ApiRefusal:
    """GitHub's own answer to a refused request, so a log states the cause."""

    method: str
    route: str
    httpStatus: int
    message: str


@dataclass(frozen=True, slots=True)
class DroppedBuild:
    """A listed build that a reset removed, because main no longer contains its commit."""

    droppedTag: str
    revision: str


@dataclass(frozen=True, slots=True)
class ChangedWorkflows:
    """Workflow files of a build that main later changed or removed."""

    revision: str
    paths: tuple[str, ...]


type ReleaseEvidence = ReleaseEvent | ApiRefusal | DroppedBuild | ChangedWorkflows


@dataclass(frozen=True, slots=True)
class Skipped:
    """A preview that GitHub refuses to release, because main changed its workflow files."""

    releaseTag: str
    revision: str


@dataclass(frozen=True, slots=True)
class PublicationEvidence:
    events: tuple[ReleaseEvidence, ...]


class ListedBuilds(StrEnum):
    """What a publication does with a listed build whose commit is not on main."""

    REQUIRE_ON_MAIN = "REQUIRE_ON_MAIN"
    # Only a person selects this, after a rewrite of main gave its commits new hashes.
    DROP_IF_NOT_ON_MAIN = "DROP_IF_NOT_ON_MAIN"


class MainMembership(StrEnum):
    ON_MAIN = "ON_MAIN"
    NOT_ON_MAIN = "NOT_ON_MAIN"


class LatestPolicy(StrEnum):
    TRUE = "true"
    FALSE = "false"


@dataclass(frozen=True, slots=True)
class ReleaseCreation:
    tag_name: str
    target_commitish: str
    name: str
    body: str
    prerelease: bool
    draft: bool = True
    make_latest: LatestPolicy = LatestPolicy.FALSE


@dataclass(frozen=True, slots=True)
class ReleasePublication:
    """Publishes a draft and sets its text, so a resumed draft carries the admitted notes."""

    name: str
    body: str
    make_latest: LatestPolicy
    draft: bool = False


@dataclass(frozen=True, slots=True)
class GitTreeFile:
    path: str
    content: str
    mode: str = "100644"
    type: str = "blob"


def build_path(build: catalog.ProductBuild) -> str:
    return f"builds/{build.mainRevision}.json"


def build_file(build: catalog.ProductBuild) -> GitTreeFile:
    return GitTreeFile(build_path(build), catalog.selectable(build))


@dataclass(frozen=True, slots=True)
class GitTreeRequest:
    base_tree: str
    tree: tuple[GitTreeFile, ...]


@dataclass(frozen=True, slots=True)
class GitCommitRequest:
    message: str
    tree: str
    parents: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class GitRefUpdate:
    sha: str
    force: bool = False


@dataclass(frozen=True, slots=True)
class GitRefCreation:
    ref: str
    sha: str


type GitRequest = GitTreeRequest | GitCommitRequest | GitRefUpdate | GitRefCreation
type ApiRequest = GitRequest | ReleaseCreation | ReleasePublication | PublicationAsset
type Invoke = Callable[[Sequence[str], bytes | None], ProcessResult | catalog.Failure]


def invoke(arguments: Sequence[str], payload: bytes | None) -> ProcessResult | catalog.Failure:
    try:
        result = subprocess.run(
            arguments, input=payload, capture_output=True, timeout=180, check=False
        )
    except (OSError, subprocess.TimeoutExpired):
        return catalog.Failure.REMOTE_UNAVAILABLE
    if len(result.stdout) > MAXIMUM_API_BYTES:
        return catalog.Failure.REMOTE_INVALID
    return ProcessResult(result.returncode, result.stdout)


def digest(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def prepare_product(directory: Path) -> PreparedPublication | Rejected:
    try:
        record = product_candidate.admit(directory)
        if isinstance(record, build_candidate.Failure):
            return Rejected(Stage.QUALIFICATION, record)
        record_path = directory / "build-record.json"
        entry = catalog.ProductBuild(
            record.sourceRevision, f"developer-v{record.version}", record, digest(record_path)
        )
        files = tuple(
            PublicationAsset(directory / "payload" / asset.name, asset.sha256, asset.bytes)
            for asset in (*record.assets(), *product_candidate.acceptance.assets(directory, record))
        ) + (PublicationAsset(record_path, entry.recordSha256, record_path.stat().st_size),)
        return PreparedPublication(entry, files)
    except build_candidate.Rejected as failure:
        return Rejected(Stage.QUALIFICATION, failure.failure)
    except (OSError, ValueError):
        return Rejected(Stage.INPUT, build_candidate.Failure.INVALID_RECORD)


def prepare_stable(
    directory: Path, public_version: str, expected_digest: str, notes: ReleaseNotes
) -> PreparedPublication | Rejected:
    """A stable name maps to the original build record; no archive is opened for writing."""
    record = product_candidate.read(directory, accepted=True)
    if isinstance(record, build_candidate.Failure):
        return Rejected(Stage.QUALIFICATION, record)
    record_path = directory / "build-record.json"
    if (
        len(public_version) > 64
        or not catalog.product.VERSION.fullmatch(public_version)
        or digest(record_path) != expected_digest
    ):
        return Rejected(Stage.INPUT, build_candidate.Failure.INVALID_IDENTITY)
    mapping = catalog.product.ReleaseMapping(1, public_version, expected_digest)
    entry = catalog.ProductBuild(
        record.sourceRevision, f"v{public_version}", record, expected_digest
    )
    promotion = StablePromotion(mapping, notes)
    if len(stable_body(entry, promotion)) > MAXIMUM_RELEASE_BODY_CHARACTERS:
        return Rejected(Stage.INPUT, ReleaseNotesFailure.TOO_LARGE)
    mapping_path = directory.parent / "release-mapping.json"
    raw = (json.dumps(asdict(mapping), separators=(",", ":")) + "\n").encode()
    if mapping_path.exists():
        if mapping_path.is_symlink() or mapping_path.read_bytes() != raw:
            return Rejected(Stage.INPUT, build_candidate.Failure.PAYLOAD_MISMATCH)
    else:
        with mapping_path.open("xb") as output:
            _ = output.write(raw)
    files = tuple(
        PublicationAsset(directory / "payload" / asset.name, asset.sha256, asset.bytes)
        for asset in (*record.assets(), *product_candidate.acceptance.assets(directory, record))
    ) + (
        PublicationAsset(record_path, expected_digest, record_path.stat().st_size),
        PublicationAsset(mapping_path, hashlib.sha256(raw).hexdigest(), len(raw)),
    )
    return PreparedPublication(entry, files, promotion)


class RemotePublisher:
    def __init__(self, repository: str, incoming: catalog.ProductBuild, run: Invoke = invoke):
        self.repository = repository
        self.incoming = incoming
        self.run = run
        self.evidence: list[ReleaseEvidence] = []

    def api(
        self,
        method: str,
        route: str,
        request: ApiRequest | None = None,
        *,
        projection: ResponseProjection | None = None,
    ) -> ApiDocument | ApiFailure:
        arguments = [
            "gh",
            "api",
            "--include",
            "--method",
            method,
            route
            if route.startswith("https://uploads.github.com/")
            else f"repos/{self.repository}/{route}".rstrip("/"),
        ]
        if projection is not None:
            if (
                projection is not ResponseProjection.RELEASE_DISCOVERY
                or method != "GET"
                or request is not None
                or re.fullmatch(r"releases\?per_page=100&page=[1-9][0-9]*", route) is None
            ):
                return ApiFailure.INVALID
            # gh projects the full page before invoke applies its stdout limit.
            # Asset inventory and all other endpoints keep their original schemas.
            arguments.extend(["--jq", projection.value])
        payload = None
        if isinstance(request, PublicationAsset):
            arguments.extend(
                [
                    "--header",
                    "Content-Type: application/octet-stream",
                    "--input",
                    str(request.source),
                ]
            )
        elif request is not None:
            arguments.extend(["--input", "-"])
            payload = json.dumps(asdict(request)).encode()
        result = self.run(arguments, payload)
        if isinstance(result, catalog.Failure):
            return (
                ApiFailure.INVALID
                if result is catalog.Failure.REMOTE_INVALID
                else ApiFailure.UNAVAILABLE
            )
        header, separator, body = result.output.replace(b"\r\n", b"\n").partition(b"\n\n")
        first = header.split(b"\n", 1)[0].split()
        if not separator or len(first) < 2 or not first[1].isdigit():
            return ApiFailure.INVALID
        status = int(first[1])
        if status == 404:
            return ApiFailure.ABSENT
        if status in (409, 422):
            return ApiFailure.CONTENDED
        if result.exit or not 200 <= status < 300:
            self.evidence.append(ApiRefusal(method, route, status, refusal_message(body)))
            return ApiFailure.FORBIDDEN if status == 403 else ApiFailure.UNAVAILABLE
        if status == 204:
            return ApiDocument(None)
        try:
            value: object = json.loads(body, object_pairs_hook=catalog.unique_object)
            relations: set[str] = set()
            for line in header.split(b"\n")[1:]:
                name, separator, raw_value = line.partition(b":")
                if separator and name.lower() == b"link":
                    for link in raw_value.decode("ascii").split(","):
                        match = re.fullmatch(
                            r'<https://api[.]github[.]com/[^<>\s]+>; rel="(next|prev|first|last)"',
                            link.strip(),
                        )
                        if match is None or match[1] in relations:
                            return ApiFailure.INVALID
                        relations.add(match[1])
            return ApiDocument(value, "next" in relations)
        except (ValueError, UnicodeDecodeError):
            return ApiFailure.INVALID

    def listing(
        self, route: str, *, projection: ResponseProjection | None = None
    ) -> tuple[object, ...] | catalog.Failure:
        """Read through an empty terminal page; a failed page never establishes absence."""
        records: list[object] = []
        for page in range(1, MAXIMUM_DISCOVERY_PAGES + 1):
            result = self.api("GET", f"{route}?per_page=100&page={page}", projection=projection)
            if not isinstance(result, ApiDocument):
                return (
                    catalog.Failure.REMOTE_INVALID
                    if result is ApiFailure.INVALID
                    else catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE
                )
            if not catalog.sequence(result.value) or len(result.value) > 100:
                return catalog.Failure.REMOTE_INVALID
            if not result.value:
                return (
                    catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE
                    if result.has_next
                    else tuple(records)
                )
            records.extend(result.value)
        return catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE

    def discover(self, tag: str) -> ReleaseId | DiscoveryState | catalog.Failure:
        repository = self.api("GET", "")
        if not isinstance(repository, ApiDocument) or not catalog.mapping(repository.value):
            failure = repository if isinstance(repository, ApiFailure) else ApiFailure.INVALID
            self.evidence.append(ReleaseEvent(ReleaseOperation.DISCOVER, failure))
            return catalog.Failure.DRAFT_VISIBILITY_UNPROVEN
        if repository.value.get("full_name") != self.repository:
            self.evidence.append(ReleaseEvent(ReleaseOperation.DISCOVER, ApiFailure.INVALID))
            return catalog.Failure.DRAFT_VISIBILITY_UNPROVEN
        permissions = repository.value.get("permissions")
        reports_push = catalog.mapping(permissions) and permissions.get("push") is True
        releases = self.listing("releases", projection=ResponseProjection.RELEASE_DISCOVERY)
        if isinstance(releases, catalog.Failure):
            return releases
        seen: set[ReleaseId] = set()
        matches: list[ReleaseId] = []
        saw_draft = False
        for release in releases:
            admitted = discovered_release(release)
            if isinstance(admitted, catalog.Failure):
                return admitted
            if admitted.identity in seen:
                return catalog.Failure.RELEASE_IDENTITY_CONFLICT
            seen.add(admitted.identity)
            saw_draft |= admitted.draft
            if admitted.tag_name == tag:
                matches.append(admitted.identity)
        if len(matches) > 1:
            return catalog.Failure.RELEASE_IDENTITY_CONFLICT
        if not reports_push:
            # Actions tokens can list drafts even when repository metadata reports push=false.
            visibility = DraftVisibility.OBSERVED if saw_draft else DraftVisibility.UNPROVEN
            self.evidence.append(ReleaseEvent(ReleaseOperation.DISCOVER, visibility))
            if visibility is DraftVisibility.UNPROVEN:
                return catalog.Failure.DRAFT_VISIBILITY_UNPROVEN
        return matches[0] if matches else DiscoveryState.ABSENT

    def inspect(
        self, identity: ReleaseId, prepared: PreparedPublication
    ) -> InspectedRelease | catalog.Failure:
        route = f"releases/{identity.value}"
        result = self.api("GET", route)
        if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
            self.evidence.append(
                ReleaseEvent(
                    ReleaseOperation.INSPECT,
                    result if isinstance(result, ApiFailure) else ApiFailure.INVALID,
                    identity,
                )
            )
            return (
                catalog.Failure.REMOTE_INVALID
                if result is ApiFailure.INVALID or isinstance(result, ApiDocument)
                else catalog.Failure.REMOTE_UNAVAILABLE
            )
        observed_identity = release_id(result.value)
        if isinstance(observed_identity, catalog.Failure):
            return observed_identity
        if observed_identity != identity:
            return catalog.Failure.RELEASE_IDENTITY_CONFLICT
        upload_url = result.value.get("upload_url")
        expected_url = (
            f"https://uploads.github.com/repos/{self.repository}/releases/{identity.value}/assets"
        )
        if upload_url != expected_url + "{?name,label}":
            return catalog.Failure.REMOTE_INVALID
        inventory = self.listing(f"{route}/assets")
        if isinstance(inventory, catalog.Failure):
            return inventory
        state = inspect_release(result.value, prepared, inventory)
        if isinstance(state, catalog.Failure):
            return state
        return InspectedRelease(identity, expected_url, state)

    def tag_target(
        self, prepared: PreparedPublication, *, draft: bool
    ) -> TagState | catalog.Failure:
        result = self.api("GET", f"git/ref/tags/{quote(prepared.build.releaseTag, safe='')}")
        if result is ApiFailure.ABSENT and draft:
            return TagState.ABSENT
        if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
            return catalog.Failure.REMOTE_UNAVAILABLE
        target = result.value.get("object")
        for _ in range(8):
            if not catalog.mapping(target):
                return catalog.Failure.REMOTE_INVALID
            sha, kind = target.get("sha"), target.get("type")
            if not isinstance(sha, str) or not catalog.SHA.fullmatch(sha):
                return catalog.Failure.REMOTE_INVALID
            if kind == "commit":
                return (
                    TagState.MATCHING
                    if sha == prepared.build.buildRevision
                    else catalog.Failure.ASSET_MISMATCH
                )
            if kind != "tag":
                return catalog.Failure.REMOTE_INVALID
            annotated = self.api("GET", f"git/tags/{sha}")
            if not isinstance(annotated, ApiDocument) or not catalog.mapping(annotated.value):
                return catalog.Failure.REMOTE_UNAVAILABLE
            if annotated.value.get("sha") != sha:
                return catalog.Failure.REMOTE_INVALID
            target = annotated.value.get("object")
        return catalog.Failure.REMOTE_INVALID

    def upload(self, identity: ReleaseId, upload_url: str, asset: PublicationAsset) -> UploadState:
        """Send one asset to the draft. The later inspection admits its bytes, not this answer."""
        for _ in range(UPLOAD_ATTEMPTS):
            uploaded = self.api(
                "POST", f"{upload_url}?name={quote(asset.source.name, safe='')}", asset
            )
            if isinstance(uploaded, ApiDocument):
                return UploadState.STORED
            self.evidence.append(ReleaseEvent(ReleaseOperation.UPLOAD, uploaded, identity))
            match self.settle_interrupted_upload(identity, asset.source.name):
                case InterruptedUpload.STORED:
                    return UploadState.STORED
                case InterruptedUpload.UNRESOLVED:
                    return UploadState.INCOMPLETE
                case InterruptedUpload.ABSENT:
                    continue
        return UploadState.INCOMPLETE

    def settle_interrupted_upload(self, identity: ReleaseId, name: str) -> InterruptedUpload:
        """Remove only the partial asset of this name. A stored asset is never deleted."""
        inventory = self.listing(f"releases/{identity.value}/assets")
        if isinstance(inventory, catalog.Failure):
            return InterruptedUpload.UNRESOLVED
        for asset in inventory:
            if not catalog.mapping(asset):
                return InterruptedUpload.UNRESOLVED
            if asset.get("name") != name:
                continue
            if asset.get("state") == "uploaded":
                return InterruptedUpload.STORED
            partial = asset.get("id")
            if (
                asset.get("state") not in PARTIAL_ASSET_STATES
                or type(partial) is not int
                or partial <= 0
            ):
                return InterruptedUpload.UNRESOLVED
            removed = self.api("DELETE", f"releases/assets/{partial}")
            return (
                InterruptedUpload.ABSENT
                if isinstance(removed, ApiDocument)
                else InterruptedUpload.UNRESOLVED
            )
        return InterruptedUpload.ABSENT

    def creation_target(self, prepared: PreparedPublication) -> TagState | catalog.Failure:
        """A stable release names a tag that a maintainer already pushed.

        A workflow token cannot create a tag on a revision whose workflow files differ from
        main. The existing tag keeps promotion independent of later changes on main.
        """
        target = self.tag_target(prepared, draft=True)
        if target is TagState.ABSENT and prepared.stable is not None:
            return catalog.Failure.RELEASE_TAG_ABSENT
        return target

    def workflow_files(self, ref: str) -> frozenset[tuple[str, str]] | catalog.Failure:
        """The path and the content hash of each workflow file at one commit or branch."""
        result = self.api("GET", f"contents/.github/workflows?ref={ref}")
        if not isinstance(result, ApiDocument) or not catalog.sequence(result.value):
            return catalog.Failure.REMOTE_UNAVAILABLE
        files: set[tuple[str, str]] = set()
        for entry in result.value:
            if not catalog.mapping(entry):
                return catalog.Failure.REMOTE_INVALID
            path, sha = entry.get("path"), entry.get("sha")
            if not isinstance(path, str) or not isinstance(sha, str):
                return catalog.Failure.REMOTE_INVALID
            files.add((path, sha))
        return frozenset(files)

    def unwritten_release(
        self, prepared: PreparedPublication, failure: ApiFailure
    ) -> catalog.Failure:
        """The cause of a release that GitHub did not create or publish.

        A workflow token cannot write a release whose commit adds or modifies a workflow file
        relative to main, so no later attempt can publish that build. GitHub answers 403 or 404,
        but it gives the same answers for other causes. The files must prove this one.
        """
        match failure:
            case ApiFailure.FORBIDDEN | ApiFailure.ABSENT:
                pass
            case ApiFailure.CONTENDED | ApiFailure.UNAVAILABLE | ApiFailure.INVALID:
                return catalog.Failure.REMOTE_UNAVAILABLE
        revision = prepared.build.buildRevision
        built = self.workflow_files(revision)
        if isinstance(built, catalog.Failure):
            return built
        current = self.workflow_files("main")
        if isinstance(current, catalog.Failure):
            return current
        changed = built - current
        if not changed:
            return catalog.Failure.REMOTE_UNAVAILABLE
        self.evidence.append(ChangedWorkflows(revision, tuple(sorted(path for path, _ in changed))))
        return catalog.Failure.WORKFLOWS_CHANGED_ON_MAIN

    def release(self, prepared: PreparedPublication) -> PublishedRelease | catalog.Failure:
        self.evidence.clear()
        try:
            if any(
                asset.source.is_symlink()
                or not asset.source.is_file()
                or asset.source.stat().st_size != asset.bytes
                or digest(asset.source) != asset.sha256
                for asset in prepared.assets
            ):
                return catalog.Failure.ASSET_MISMATCH
        except OSError:
            return catalog.Failure.ASSET_MISMATCH
        identity = self.discover(prepared.build.releaseTag)
        if isinstance(identity, catalog.Failure):
            return identity
        effect = ReleaseEffect.UNCHANGED
        if identity is DiscoveryState.ABSENT:
            target_failure = self.creation_target(prepared)
            if isinstance(target_failure, catalog.Failure):
                return target_failure
            build = prepared.build
            effect = ReleaseEffect.RECONCILED
            created = self.api(
                "POST",
                "releases",
                ReleaseCreation(
                    build.releaseTag,
                    build.buildRevision,
                    *release_text(prepared),
                    prepared.stable is None,
                ),
            )
            if isinstance(created, ApiDocument):
                identity = release_id(created.value)
                if isinstance(identity, catalog.Failure):
                    return identity
                state = inspect_release(created.value, prepared)
                if isinstance(state, catalog.Failure):
                    return state
            else:
                self.evidence.append(ReleaseEvent(ReleaseOperation.CREATE, created))
                # Creation is not idempotent. Reconcile once, never blindly create again.
                identity = self.discover(prepared.build.releaseTag)
                if isinstance(identity, catalog.Failure):
                    return identity
                if identity is DiscoveryState.ABSENT:
                    return self.unwritten_release(prepared, created)
        current = self.inspect(identity, prepared)
        if isinstance(current, catalog.Failure):
            return current
        if current.state is not ReleaseState.PUBLISHED:
            target_failure = self.creation_target(prepared)
            if isinstance(target_failure, catalog.Failure):
                return target_failure
        if isinstance(current.state, IncompleteDraft):
            effect = ReleaseEffect.RECONCILED
            for asset in current.state.missing:
                if self.upload(identity, current.upload_url, asset) is UploadState.INCOMPLETE:
                    break
            current = self.inspect(identity, prepared)
            if isinstance(current, catalog.Failure):
                return current
        if current.state is ReleaseState.COMPLETE_DRAFT:
            effect = ReleaseEffect.RECONCILED
            published = self.api(
                "PATCH",
                f"releases/{identity.value}",
                ReleasePublication(
                    *release_text(prepared),
                    LatestPolicy.FALSE if prepared.stable is None else LatestPolicy.TRUE,
                ),
            )
            if not isinstance(published, ApiDocument):
                self.evidence.append(ReleaseEvent(ReleaseOperation.PUBLISH, published, identity))
            else:
                observed_identity = release_id(published.value)
                if isinstance(observed_identity, catalog.Failure):
                    return observed_identity
                if observed_identity != identity:
                    return catalog.Failure.RELEASE_IDENTITY_CONFLICT
            current = self.inspect(identity, prepared)
            if isinstance(current, catalog.Failure):
                return current
            if isinstance(published, ApiFailure) and current.state is not ReleaseState.PUBLISHED:
                return self.unwritten_release(prepared, published)
        if current.state is not ReleaseState.PUBLISHED:
            return catalog.Failure.REMOTE_UNAVAILABLE
        target_failure = self.tag_target(prepared, draft=False)
        if isinstance(target_failure, catalog.Failure):
            return target_failure
        self.evidence.append(
            ReleaseEvent(ReleaseOperation.INSPECT, ReleaseState.PUBLISHED, identity)
        )
        return PublishedRelease(identity, prepared, effect)

    def snapshot(self) -> catalog.Snapshot | catalog.Failure:
        ref = self.api("GET", f"git/ref/heads/{BRANCH}")
        absent = ref is ApiFailure.ABSENT
        if absent:
            head = self.incoming.mainRevision
        elif isinstance(ref, ApiDocument) and catalog.mapping(ref.value):
            target = ref.value.get("object")
            head = target.get("sha") if catalog.mapping(target) else None
        else:
            return catalog.Failure.REMOTE_UNAVAILABLE
        if not isinstance(head, str) or not catalog.SHA.fullmatch(head):
            return catalog.Failure.REMOTE_INVALID
        commit = self.api("GET", f"git/commits/{head}")
        if not isinstance(commit, ApiDocument) or not catalog.mapping(commit.value):
            return catalog.Failure.REMOTE_UNAVAILABLE
        tree = commit.value.get("tree")
        tree_sha = tree.get("sha") if catalog.mapping(tree) else None
        if (
            commit.value.get("sha") != head
            or not isinstance(tree_sha, str)
            or not catalog.SHA.fullmatch(tree_sha)
        ):
            return catalog.Failure.REMOTE_INVALID
        document = (
            self.api("GET", f"contents/builds.json?ref={head}") if not absent else ApiFailure.ABSENT
        )
        if document is ApiFailure.ABSENT:
            return catalog.Snapshot(head, tree_sha, catalog.Catalog(catalog.SCHEMA, ()), absent)
        if not isinstance(document, ApiDocument) or not catalog.mapping(document.value):
            return catalog.Failure.REMOTE_UNAVAILABLE
        raw = file_text(document)
        if isinstance(raw, catalog.Failure):
            return raw
        admitted = catalog.decode(raw)
        if isinstance(admitted, catalog.Failure):
            return admitted
        pointer_document = self.api("GET", f"contents/latest.txt?ref={head}")
        if pointer_document is ApiFailure.ABSENT:
            pointer = None
        else:
            pointer = file_text(pointer_document)
            if isinstance(pointer, catalog.Failure):
                return pointer
        build_document = self.api("GET", f"contents/{build_path(self.incoming)}?ref={head}")
        if build_document is ApiFailure.ABSENT:
            selectable = None
        else:
            selectable = file_text(build_document)
            if isinstance(selectable, catalog.Failure):
                return selectable
        return catalog.Snapshot(head, tree_sha, admitted, absent, pointer, selectable)

    def comparison(self, older: str, newer: str) -> str | catalog.Failure:
        # Status describes the whole comparison on every page. Avoid the first
        # page's unrelated file patches and retain at most one commit record.
        result = self.api("GET", f"compare/{older}...{newer}?per_page=1&page=2")
        if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        status = result.value.get("status")
        if status not in ("ahead", "behind", "identical"):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        assert isinstance(status, str)
        return status

    def main_head(self) -> str | catalog.Failure:
        main = self.api("GET", "git/ref/heads/main")
        if not isinstance(main, ApiDocument) or not catalog.mapping(main.value):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        target = main.value.get("object")
        head = target.get("sha") if catalog.mapping(target) else None
        if not isinstance(head, str) or not catalog.SHA.fullmatch(head):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        return head

    def membership(self, revision: str, head: str) -> MainMembership | catalog.Failure:
        """Only GitHub's own answer proves absence. A failed request proves nothing."""
        result = self.api("GET", f"compare/{revision}...{head}?per_page=1&page=2")
        # GitHub has no such commit, or the two histories share no commit.
        if result is ApiFailure.ABSENT:
            return MainMembership.NOT_ON_MAIN
        if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        match result.value.get("status"):
            case "ahead" | "identical":
                return MainMembership.ON_MAIN
            case "behind" | "diverged":
                return MainMembership.NOT_ON_MAIN
            case _:
                return catalog.Failure.MAIN_HISTORY_UNPROVEN

    def builds_on_main(self, listed: catalog.Catalog) -> catalog.Catalog | catalog.Failure:
        head = self.main_head()
        if isinstance(head, catalog.Failure):
            return head
        kept: list[catalog.ProductBuild] = []
        for build in listed.builds:
            membership = self.membership(build.mainRevision, head)
            match membership:
                case MainMembership.ON_MAIN:
                    kept.append(build)
                case MainMembership.NOT_ON_MAIN:
                    self.evidence.append(DroppedBuild(build.releaseTag, build.mainRevision))
                case catalog.Failure():
                    return membership
        return catalog.Catalog(listed.schemaVersion, tuple(kept))

    def retain(self, policy: ListedBuilds) -> catalog.Retain:
        match policy:
            case ListedBuilds.REQUIRE_ON_MAIN:
                return lambda listed: listed
            case ListedBuilds.DROP_IF_NOT_ON_MAIN:
                return self.builds_on_main

    def history(self, revisions: tuple[str, ...]) -> tuple[str, ...] | catalog.Failure:
        head = self.main_head()
        if isinstance(head, catalog.Failure):
            return head
        for revision in revisions:
            if self.comparison(revision, head) not in ("ahead", "identical"):
                return catalog.Failure.MAIN_HISTORY_UNPROVEN
        positions = dict.fromkeys(revisions, 0)
        for index, left in enumerate(revisions):
            for right in revisions[index + 1 :]:
                order = self.comparison(left, right)
                if order == "ahead":
                    positions[left] += 1
                elif order == "behind":
                    positions[right] += 1
                else:
                    return catalog.Failure.MAIN_HISTORY_UNPROVEN
        if set(positions.values()) != set(range(len(revisions))):
            return catalog.Failure.MAIN_HISTORY_UNPROVEN
        return tuple(sorted(revisions, key=lambda revision: positions[revision]))

    def commit(
        self, snapshot: catalog.Snapshot, document: catalog.Catalog, pointer: str
    ) -> catalog.CommitResult | catalog.Failure:
        tree = self.api(
            "POST",
            "git/trees",
            GitTreeRequest(
                snapshot.tree,
                (
                    GitTreeFile("builds.json", catalog.encode(document)),
                    GitTreeFile("latest.txt", pointer),
                    # The catalog drops old builds. This file keeps each one selectable.
                    build_file(self.incoming),
                ),
            ),
        )
        tree_sha = response_sha(tree)
        if isinstance(tree_sha, catalog.Failure):
            return tree_sha
        commit = self.api(
            "POST",
            "git/commits",
            GitCommitRequest(
                f"chore(distribution): admit {self.incoming.mainRevision} to published main builds",
                tree_sha,
                (snapshot.head,),
            ),
        )
        sha = response_sha(commit)
        if isinstance(sha, catalog.Failure):
            return sha
        result = (
            self.api("POST", "git/refs", GitRefCreation(f"refs/heads/{BRANCH}", sha))
            if snapshot.absent
            else self.api("PATCH", f"git/refs/heads/{BRANCH}", GitRefUpdate(sha))
        )
        if result is ApiFailure.CONTENDED:
            return catalog.CommitResult.CONTENDED
        if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
            return catalog.Failure.REMOTE_UNAVAILABLE
        target = result.value.get("object")
        if not catalog.mapping(target) or target.get("sha") != sha:
            return catalog.Failure.REMOTE_INVALID
        return catalog.CommitResult.COMMITTED


def refusal_message(body: bytes) -> str:
    """GitHub explains a refusal in `message`; any other body has no explanation to keep."""
    try:
        value: object = json.loads(body)
    except ValueError:
        return ""
    message = value.get("message") if catalog.mapping(value) else None
    return message[:MAXIMUM_REFUSAL_CHARACTERS] if isinstance(message, str) else ""


def file_text(result: ApiDocument | ApiFailure) -> str | catalog.Failure:
    if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
        return catalog.Failure.REMOTE_UNAVAILABLE
    content = result.value.get("content")
    if (
        result.value.get("type") != "file"
        or result.value.get("encoding") != "base64"
        or not isinstance(content, str)
    ):
        return catalog.Failure.CATALOG_INVALID
    try:
        return base64.b64decode(content.replace("\n", ""), validate=True).decode("utf-8")
    except (ValueError, UnicodeDecodeError):
        return catalog.Failure.CATALOG_INVALID


def release_id(value: object) -> ReleaseId | catalog.Failure:
    if not catalog.mapping(value):
        return catalog.Failure.REMOTE_INVALID
    identity = value.get("id")
    if type(identity) is not int or identity <= 0:
        return catalog.Failure.REMOTE_INVALID
    return ReleaseId(identity)


def discovered_release(value: object) -> DiscoveredRelease | catalog.Failure:
    if not catalog.mapping(value) or set(value) != {"id", "tag_name", "draft"}:
        return catalog.Failure.REMOTE_INVALID
    identity = release_id(value)
    if isinstance(identity, catalog.Failure):
        return identity
    tag, draft = value["tag_name"], value["draft"]
    if not isinstance(tag, str) or not tag or type(draft) is not bool:
        return catalog.Failure.REMOTE_INVALID
    return DiscoveredRelease(identity, tag, draft)


def response_sha(result: ApiDocument | ApiFailure) -> str | catalog.Failure:
    if not isinstance(result, ApiDocument) or not catalog.mapping(result.value):
        return catalog.Failure.REMOTE_UNAVAILABLE
    sha = result.value.get("sha")
    return (
        sha
        if isinstance(sha, str) and catalog.SHA.fullmatch(sha)
        else catalog.Failure.REMOTE_INVALID
    )


def provenance(build: catalog.ProductBuild) -> str:
    return (
        f"Retained build {build.version} from {build.buildRevision}. "
        "Publication does not rebuild or change archive bytes."
    )


def stable_body(build: catalog.ProductBuild, promotion: StablePromotion) -> str:
    """A stable body is its reviewed notes plus byte provenance."""
    return f"{promotion.notes.text.rstrip()}\n\n---\n\n{provenance(build)}"


def release_text(prepared: PreparedPublication) -> tuple[str, str]:
    """The release name and body."""
    build = prepared.build
    if prepared.stable is None:
        return f"Kast developer {build.version}", provenance(build)
    return (
        f"Kast {prepared.stable.mapping.publicVersion}",
        stable_body(build, prepared.stable),
    )


def inspect_release(
    value: object, prepared: PreparedPublication, inventory: tuple[object, ...] | None = None
) -> IncompleteDraft | ReleaseState | catalog.Failure:
    if not catalog.mapping(value) or value.get("target_commitish") != prepared.build.buildRevision:
        return catalog.Failure.ASSET_MISMATCH
    if (
        value.get("tag_name") != prepared.build.releaseTag
        or type(value.get("draft")) is not bool
        or value.get("prerelease") is not (prepared.stable is None)
    ):
        return catalog.Failure.ASSET_MISMATCH
    raw_assets = value.get("assets")
    assets: Sequence[object]
    if inventory is not None:
        assets = inventory
    elif catalog.sequence(raw_assets):
        assets = raw_assets
    else:
        return catalog.Failure.ASSET_MISMATCH
    actual: dict[str, tuple[str, int]] = {}
    for asset in assets:
        if not catalog.mapping(asset):
            return catalog.Failure.ASSET_MISMATCH
        name, sha, size = asset.get("name"), asset.get("digest"), asset.get("size")
        if (
            not isinstance(name, str)
            or not isinstance(sha, str)
            or type(size) is not int
            or asset.get("state") != "uploaded"
            or name in actual
        ):
            return catalog.Failure.ASSET_MISMATCH
        actual[name] = (sha, size)
    expected = {
        asset.source.name: (f"sha256:{asset.sha256}", asset.bytes) for asset in prepared.assets
    }
    if any(expected.get(name) != identity for name, identity in actual.items()):
        return catalog.Failure.ASSET_MISMATCH
    if value["draft"] is False:
        return ReleaseState.PUBLISHED if actual == expected else catalog.Failure.ASSET_MISMATCH
    missing = tuple(asset for asset in prepared.assets if asset.source.name not in actual)
    return IncompleteDraft(missing) if missing else ReleaseState.COMPLETE_DRAFT


def publish(
    prepared: PreparedPublication,
    remote: RemotePublisher,
    listed: ListedBuilds = ListedBuilds.REQUIRE_ON_MAIN,
) -> catalog.CommitResult | Skipped | Rejected:
    retain = remote.retain(listed)
    if prepared.stable is None:
        # A published release is immutable, so the catalog must admit the build before the upload.
        planned = catalog.plan(prepared.build, remote.snapshot, retain, remote.history)
        if isinstance(planned, catalog.Failure):
            return Rejected(Stage.CATALOG, planned, tuple(remote.evidence))
    released = remote.release(prepared)
    # A person asks for a stable release or a catalog repair, so those two fail instead.
    if (
        released is catalog.Failure.WORKFLOWS_CHANGED_ON_MAIN
        and prepared.stable is None
        and listed is ListedBuilds.REQUIRE_ON_MAIN
    ):
        return Skipped(prepared.build.releaseTag, prepared.build.buildRevision)
    if isinstance(released, catalog.Failure):
        return Rejected(Stage.IMMUTABLE_RELEASE, released, tuple(remote.evidence))
    if prepared.stable is not None:
        return (
            catalog.CommitResult.UNCHANGED
            if released.effect is ReleaseEffect.UNCHANGED
            else catalog.CommitResult.COMMITTED
        )
    result = catalog.publish(
        released.prepared.build, remote.snapshot, retain, remote.history, remote.commit
    )
    if isinstance(result, catalog.Failure):
        return Rejected(Stage.CATALOG, result, tuple(remote.evidence))
    if result is catalog.CommitResult.UNCHANGED and released.effect is ReleaseEffect.RECONCILED:
        return catalog.CommitResult.COMMITTED
    return result


def skip_notice(skipped: Skipped) -> str:
    """A GitHub annotation, so the run page names the build that has no preview."""
    return (
        f"::notice title=Preview skipped::{skipped.releaseTag} is not published. "
        f"GitHub refuses a release of {skipped.revision}, because main changed its workflow "
        "files later. The next preview of main contains this commit."
    )


def main(arguments: list[str]) -> int:
    try:
        return product_main(arguments)
    except (OSError, ValueError):
        print("publish-product: INVALID_RECORD", file=sys.stderr)
        return 1


def product_main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("action", choices=("product", "stable"))
    _ = parser.add_argument("--directory", type=Path)
    _ = parser.add_argument("--source-tag")
    _ = parser.add_argument("--record-sha256")
    _ = parser.add_argument("--public-version")
    _ = parser.add_argument("--release-notes", type=Path)
    _ = parser.add_argument(
        "--listed-builds",
        type=ListedBuilds,
        choices=tuple(ListedBuilds),
        default=ListedBuilds.REQUIRE_ON_MAIN,
        help="after a rewrite of main, DROP_IF_NOT_ON_MAIN removes the builds of its old commits",
    )
    args = parser.parse_args(arguments)
    repository = os.environ.get("GITHUB_REPOSITORY", "amichne/kast")
    if repository != catalog.product.REPOSITORY or not os.environ.get("GH_TOKEN"):
        return 1
    with tempfile.TemporaryDirectory(prefix="kast-product-promotion-") as temporary:
        if args.action == "product":
            if args.directory is None:
                return 1
            prepared = prepare_product(args.directory)
        else:
            if not all((args.source_tag, args.record_sha256, args.public_version)):
                return 1
            # The version names the notes file, so it is admitted before any path is read.
            if len(args.public_version) > 64 or not catalog.product.VERSION.fullmatch(
                args.public_version
            ):
                print(
                    f"publish-stable: {build_candidate.Failure.INVALID_IDENTITY.value}",
                    file=sys.stderr,
                )
                return 1
            if args.release_notes is None:
                print(f"publish-stable: {ReleaseNotesFailure.ABSENT.value}", file=sys.stderr)
                return 1
            notes = read_release_notes(args.release_notes)
            if isinstance(notes, ReleaseNotesFailure):
                print(f"publish-stable: {notes.value}: {args.release_notes}", file=sys.stderr)
                return 1
            directory = Path(temporary) / "candidate"
            fetched = product_candidate.fetch_release(
                args.source_tag, args.record_sha256, directory, catalog.product.HttpReleaseSource()
            )
            if isinstance(fetched, build_candidate.Failure):
                print(f"publish-stable: {fetched.value}", file=sys.stderr)
                return 1
            # The immutable preview release is the trust anchor after Actions retention expires.
            preview = PreparedPublication(
                catalog.ProductBuild(
                    fetched.sourceRevision, args.source_tag, fetched, args.record_sha256
                ),
                tuple(
                    PublicationAsset(directory / "payload" / asset.name, asset.sha256, asset.bytes)
                    for asset in (
                        *fetched.assets(),
                        *product_candidate.acceptance.assets(directory, fetched),
                    )
                )
                + (
                    PublicationAsset(
                        directory / "build-record.json",
                        args.record_sha256,
                        (directory / "build-record.json").stat().st_size,
                    ),
                ),
            )
            remote = RemotePublisher(repository, preview.build)
            observed = remote.api("GET", f"releases/tags/{args.source_tag}")
            if (
                not isinstance(observed, ApiDocument)
                or inspect_release(observed.value, preview) is not ReleaseState.PUBLISHED
            ):
                return 1
            prepared = prepare_stable(directory, args.public_version, args.record_sha256, notes)
        if isinstance(prepared, Rejected):
            print(json.dumps(asdict(prepared)), file=sys.stderr)
            return 1
        remote = RemotePublisher(repository, prepared.build)
        result = publish(prepared, remote, args.listed_builds)
        if remote.evidence:
            print(json.dumps(asdict(PublicationEvidence(tuple(remote.evidence)))), file=sys.stderr)
    if isinstance(result, Rejected):
        print(json.dumps(asdict(result)), file=sys.stderr)
        return 1
    if isinstance(result, Skipped):
        print(skip_notice(result))
        return 0
    print(f"https://raw.githubusercontent.com/{repository}/{BRANCH}/builds.json")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
