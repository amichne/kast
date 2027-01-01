"""Publication of workspace baselines by .github/workflows/workspace-baseline.yml.

  select            Admit the inputs of the caller and write them as step outputs.
  merge             Join the layouts of all home directories into one layout, and name its digest.
  scan              Fail when a planted secret is in any layer.
  policy            Refuse a policy that gives the verification nothing to prove, and print its GradleModel.
  admit             Refuse a package that more people can read than the repository.
  promote           Point the tags at a verified digest, never back to an older commit.
  prune             Delete the baselines that no reason keeps.

The workflow passes one digest between its jobs. The bytes that it verified are thus the bytes that it promotes, also
when a tag moves between two jobs. An untagged version was not verified.
"""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import http.client
import json
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
import zlib
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from enum import StrEnum
from pathlib import Path
from typing import IO, Protocol, cast

HOST = "ghcr.io"
INDEX = "application/vnd.oci.image.index.v1+json"
MANIFEST = "application/vnd.oci.image.manifest.v1+json"
ARTIFACT = "application/vnd.kast.baseline.v1"
ANNOTATION = "io.github.amichne.kast.baseline."
SOURCE = "org.opencontainers.image.source"
POLICY = "kast-baseline.json"
CHANNEL = "latest"
LOCAL_TAG = "baseline"
DEFAULT_RETAINED = 5
GRACE = timedelta(days=1)
PAUSES = (1.0, 2.0, 4.0)
# The workflow of a pull request can come from a fork, and so can the code that a comment or a label starts.
PUBLISHING_EVENTS = frozenset({"push", "schedule", "workflow_dispatch", "workflow_run"})

DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
BLOB = re.compile(r"[0-9a-f]{64}")
REVISION = re.compile(r"[0-9a-f]{40}")
VERIFIED = re.compile(r"[0-9a-f]{40}-[0-9a-f]{12}")
VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+")
LINUX_HOME = re.compile(r"/root|/home/([a-z_][a-z0-9_-]{0,31})")
MAC_HOME = re.compile(r"/Users/Shared/[A-Za-z0-9][A-Za-z0-9_-]{0,31}")
NAME = re.compile(r"[a-z0-9]+(?:(?:\.|_|__|-+)[a-z0-9]+)*(?:/[a-z0-9]+(?:(?:\.|_|__|-+)[a-z0-9]+)*)*")
DIRECTORY = re.compile(r"\.|[A-Za-z0-9_][A-Za-z0-9._-]*(?:/[A-Za-z0-9_][A-Za-z0-9._-]*)*")
PACKAGE = re.compile(r"[a-z0-9][a-z0-9+.-]+")
# A class in a JAR in a task output is five deep, because a compressed tar is two levels: layer, output, JAR.
PACKED = 6
SPOOLED = 64 << 20
DOWNLOADS = ("caches/modules-2/files-2.1/", "wrapper/dists/")
# The ZIP methods of a JAR. The modules for the others raise an OSError for damaged bytes, as a full disk does.
JAR_METHODS = (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
# What the archive modules raise for bytes that only look like an archive, or that need a password.
UNREADABLE = (
    zipfile.BadZipFile,
    tarfile.TarError,
    EOFError,
    zlib.error,
    gzip.BadGzipFile,
    NotImplementedError,
    RuntimeError,
    UnicodeDecodeError,
)


class Failure(StrEnum):
    INPUT_REJECTED = "INPUT_REJECTED"
    LAYOUT_INVALID = "LAYOUT_INVALID"
    SECRET_FOUND = "SECRET_FOUND"
    PUBLIC_NOT_ALLOWED = "PUBLIC_NOT_ALLOWED"
    PACKAGE_TOO_VISIBLE = "PACKAGE_TOO_VISIBLE"
    REGISTRY_FAILED = "REGISTRY_FAILED"
    DIGEST_MISMATCH = "DIGEST_MISMATCH"
    BASELINE_MISSING = "BASELINE_MISSING"
    REVISION_MISMATCH = "REVISION_MISMATCH"
    HISTORY_MISSING = "HISTORY_MISSING"
    TOOL_FAILED = "TOOL_FAILED"
    POLICY_INCOMPLETE = "POLICY_INCOMPLETE"


class Rejection(Exception):
    def __init__(self, failure: Failure, detail: str) -> None:
        super().__init__(f"{failure}: {detail}")
        self.failure = failure


class Absent(StrEnum):
    """The registry or GitHub answered that the object does not exist. No other error has this meaning."""

    ABSENT = "ABSENT"


def digest_of(content: bytes) -> str:
    return "sha256:" + hashlib.sha256(content).hexdigest()


def document(content: bytes, what: str) -> dict[str, object]:
    try:
        value: object = json.loads(content)
    except ValueError:
        value = None
    if not isinstance(value, dict):
        raise Rejection(Failure.LAYOUT_INVALID, f"{what} is not a JSON object")
    return cast(dict[str, object], value)


def objects(value: object, what: str) -> list[dict[str, object]]:
    if not isinstance(value, list) or not all(isinstance(item, dict) for item in cast(list[object], value)):
        raise Rejection(Failure.LAYOUT_INVALID, f"{what} is not a list of objects")
    return cast(list[dict[str, object]], value)


def text(value: object, form: re.Pattern[str], what: str) -> str:
    if not isinstance(value, str) or form.fullmatch(value) is None:
        raise Rejection(Failure.LAYOUT_INVALID, f"{what} is not valid")
    return value


class Visibility(StrEnum):
    """Who can read a repository or a package. All readers of a later value include those of an earlier one."""

    PRIVATE = "private"
    INTERNAL = "internal"
    PUBLIC = "public"

    def exceeds(self, other: Visibility) -> bool:
        order = list(Visibility)
        return order.index(self) > order.index(other)


def visibility(facts: Mapping[str, object], what: str) -> Visibility:
    try:
        return Visibility(facts.get("visibility"))
    except ValueError:
        raise Rejection(Failure.TOOL_FAILED, f"GitHub did not say who can read {what}") from None


# --- inputs -----------------------------------------------------------------------------------------------------------


class Runner(StrEnum):
    """The machine that produces and verifies a layout. The platform of an index is that of its producer."""

    LINUX = "ubuntu-24.04"
    MAC = "macos-15"

    @property
    def platform(self) -> str:
        """The name that Kast gives to the platform."""
        match self:
            case Runner.LINUX:
                return "linux-x86_64"
            case Runner.MAC:
                return "macos-aarch64"


@dataclass(frozen=True, slots=True)
class Layout:
    """One consumer home directory. An index and Gradle transforms work only at the paths that made them."""

    home: str
    user: str
    """The owner of a Linux home. A Mac home is below /Users/Shared and has no user of its own."""
    name: str
    runner: Runner

    @property
    def place(self) -> tuple[object, object]:
        """The platform and the Kast store, as Kast writes them into the layout."""
        return self.runner.platform, f"{self.home}/.local/share/kast-workspaces"


@dataclass(frozen=True, slots=True)
class Selection:
    image: str
    layouts: tuple[Layout, ...]
    visibility: Visibility
    publish: bool
    key: str
    """Separates the artifacts of two calls in one workflow run."""


def layout(home: str) -> Layout:
    name = home.strip("/").replace("/", "-")
    if MAC_HOME.fullmatch(home):
        return Layout(home, "", name, Runner.MAC)
    if match := LINUX_HOME.fullmatch(home):
        return Layout(home, match[1] or "root", name, Runner.LINUX)
    raise Rejection(
        Failure.INPUT_REJECTED, f"homes: {home[:80]!r} is not /root, /home/USER or, for Macs, /Users/Shared/NAME"
    )


def rows(layouts: Sequence[Layout]) -> str:
    """The matrix of the jobs. It has each field, because the workflow reads them by name."""
    return json.dumps([asdict(item) for item in layouts])


def selected(environment: Mapping[str, str]) -> tuple[Layout, ...]:
    try:
        homes: object = json.loads(environment["BASELINE_HOMES"])
    except ValueError:
        homes = None
    if not isinstance(homes, list) or not homes or not all(isinstance(home, str) for home in cast(list[object], homes)):
        raise Rejection(Failure.INPUT_REJECTED, 'homes: write a JSON list of directories, such as ["/root"]')
    layouts = tuple(layout(home) for home in cast(list[str], homes))
    if len(set(layouts)) != len(layouts):
        raise Rejection(Failure.INPUT_REJECTED, "homes: a directory is in the list twice")
    return layouts


def select(environment: Mapping[str, str], repository_facts: Mapping[str, object]) -> Selection:
    """The event of a schedule does not describe the repository, so GitHub answers the facts about it."""
    repository = environment["GITHUB_REPOSITORY"].lower()
    owner = repository.split("/")[0]
    layouts = selected(environment)
    directory = environment["BASELINE_DIRECTORY"]
    if DIRECTORY.fullmatch(directory) is None:
        raise Rejection(Failure.INPUT_REJECTED, "directory: write a path below the repository root")
    if directory != "." and not environment["BASELINE_IMAGE"]:
        raise Rejection(
            Failure.INPUT_REJECTED, "image: name one package for each Gradle root below the repository root"
        )
    image = environment["BASELINE_IMAGE"] or f"{HOST}/{repository}-kast-baseline"
    if not image.startswith(f"{HOST}/{owner}/") or NAME.fullmatch(image.removeprefix(f"{HOST}/")) is None:
        raise Rejection(Failure.INPUT_REJECTED, f"image: write {HOST}/{owner}/NAME in lower case, without a tag")
    build = environment["KAST_BUILD"]
    if VERSION.fullmatch(build) is None and REVISION.fullmatch(build) is None:
        raise Rejection(
            Failure.INPUT_REJECTED, "kast: write a release such as 1.2.3, or a full commit of a preview build"
        )
    for package in environment["BASELINE_PACKAGES"].split():
        if PACKAGE.fullmatch(package) is None:
            raise Rejection(Failure.INPUT_REJECTED, f"packages: {package[:80]!r} is not an Ubuntu package name")
        if any(item.runner is Runner.MAC for item in layouts):
            raise Rejection(Failure.INPUT_REJECTED, "packages: a Mac home cannot have Ubuntu packages")
    branch = repository_facts.get("default_branch")
    if not isinstance(branch, str):
        raise Rejection(Failure.TOOL_FAILED, f"GitHub did not name the default branch of {repository}")
    publish = (
        environment["GITHUB_REF"] == f"refs/heads/{branch}" and environment["GITHUB_EVENT_NAME"] in PUBLISHING_EVENTS
    )
    readers = visibility(repository_facts, repository)
    # GitHub gives a new package the readers of its repository. A pull request stops too, so the reason shows before the
    # merge that would publish.
    if readers is Visibility.PUBLIC and environment["BASELINE_PUBLIC"] != "true":
        raise Rejection(
            Failure.PUBLIC_NOT_ALLOWED,
            f"{repository} is public, so everyone could read its baseline; set 'public: true' below 'with:' to allow that",
        )
    # A run can call this workflow more than once. Each call then takes only the layouts that it produced and verifies.
    call = json.dumps([directory, image, build, sorted(item.home for item in layouts)])
    key = hashlib.sha256(call.encode()).hexdigest()[:12]
    return Selection(image, layouts, readers, publish, key)


class GradleModel(StrEnum):
    """Whether the baseline holds the model of the Gradle import."""

    LOCAL = "local"
    PORTABLE = "portable"


def policy(content: bytes) -> GradleModel:
    """Without the two fields, the verification opens the workspace but neither builds nor asks anything."""
    declared = document(content, POLICY)
    tasks, readiness = declared.get("prepare"), declared.get("readiness")
    # Kast ignores an empty task and an empty name.
    named = {
        "prepare": isinstance(tasks, list) and any(cast(list[object], tasks)),
        "readiness": isinstance(readiness, dict) and bool(cast(dict[str, object], readiness).get("name")),
    }
    absent = [name for name, present in named.items() if not present]
    if absent:
        raise Rejection(Failure.POLICY_INCOMPLETE, f"{POLICY} must have {' and '.join(absent)} to prove a baseline")
    # Kast rejects a value that is not a boolean.
    return GradleModel.PORTABLE if declared.get("gradleModel") is True else GradleModel.LOCAL


def output(values: Mapping[str, str]) -> None:
    lines = "".join(f"{name}={value}\n" for name, value in values.items())
    if path := os.environ.get("GITHUB_OUTPUT"):
        with Path(path).open("a") as file:
            _ = file.write(lines)
    print(lines, end="")


def summary(markdown: str) -> None:
    if path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(path).open("a") as file:
            _ = file.write(markdown + "\n")
    print(markdown)


# --- layouts ----------------------------------------------------------------------------------------------------------


def source_revision(config: bytes) -> str:
    source = document(config, "the baseline manifest").get("source")
    if not isinstance(source, dict):
        raise Rejection(Failure.LAYOUT_INVALID, "the baseline manifest names no source")
    return text(cast(dict[str, object], source).get("revision"), REVISION, "the source revision")


def config_digest(manifest: bytes) -> str:
    config = document(manifest, "a manifest").get("config")
    if not isinstance(config, dict):
        raise Rejection(Failure.LAYOUT_INVALID, "a manifest names no config")
    return text(cast(dict[str, object], config).get("digest"), DIGEST, "the config digest")


def children(index: bytes) -> list[str]:
    entries = objects(document(index, "an index").get("manifests"), "the manifests of an index")
    return [text(entry.get("digest"), DIGEST, "a manifest digest") for entry in entries]


def blob(directory: Path, digest: str) -> bytes:
    content = (directory / "blobs/sha256" / digest.removeprefix("sha256:")).read_bytes()
    if digest_of(content) != digest:
        raise Rejection(Failure.DIGEST_MISMATCH, digest)
    return content


def closed(directory: Path) -> None:
    """Accept only the regular files of an OCI layout, with the content that each name promises.

    The build of a caller wrote this directory. A link in it could show a file of the machine that reads it.
    """
    documents, blobs = {"oci-layout", "index.json"}, directory / "blobs/sha256"
    allowed = {directory: {"blobs"}, directory / "blobs": {"sha256"}, blobs: set[str]()}
    for folder, folders in allowed.items():
        if folder.is_symlink() or not folder.is_dir():
            raise Rejection(Failure.LAYOUT_INVALID, f"{folder.name} is not a directory")
        for entry in os.scandir(folder):
            if entry.name in folders:
                continue
            named = BLOB.fullmatch(entry.name) if folder == blobs else folder == directory and entry.name in documents
            if not named or not entry.is_file(follow_symlinks=False):
                raise Rejection(Failure.LAYOUT_INVALID, f"{entry.name[:80]!r} does not belong in a layout")
            if folder == blobs:
                with open(entry.path, "rb") as file:
                    if hashlib.file_digest(file, "sha256").hexdigest() != entry.name:
                        raise Rejection(Failure.DIGEST_MISMATCH, f"sha256:{entry.name}")


def merge(sources: Sequence[Path], target: Path, revision: str, layouts: Sequence[Layout], repository: str) -> str:
    """Join single layouts. The registry client copies the result by its local tag, and Kast opens it by its digest.

    The verification covers the layouts that the caller selected, so the result holds exactly these.
    """
    entries: list[dict[str, object]] = []
    places: list[tuple[object, object]] = []
    blobs = target / "blobs/sha256"
    blobs.mkdir(parents=True)
    for source in sources:
        closed(source)
        index = (source / "index.json").read_bytes()
        for entry, digest in zip(
            objects(document(index, "index.json").get("manifests"), "manifests"), children(index), strict=True
        ):
            found = source_revision(blob(source, config_digest(blob(source, digest))))
            if found != revision:
                raise Rejection(Failure.REVISION_MISMATCH, f"{source.name} was made from {found}, not {revision}")
            annotations = entry.get("annotations")
            if not isinstance(annotations, dict):
                raise Rejection(Failure.LAYOUT_INVALID, f"{source.name} does not name its platform and store")
            named = cast(dict[str, object], annotations)
            places.append((named.get(ANNOTATION + "platform"), named.get(ANNOTATION + "store-root")))
            entries.append(entry)
        for file in (source / "blobs/sha256").iterdir():
            if not (blobs / file.name).exists():
                os.link(file, blobs / file.name)
    if sorted(map(str, places)) != sorted(str(item.place) for item in layouts):
        raise Rejection(Failure.LAYOUT_INVALID, f"the layouts are for {places}, not for {[i.place for i in layouts]}")
    entries.sort(key=lambda entry: str(entry["digest"]))
    annotations = {SOURCE: f"https://github.com/{repository}"}
    combined = json.dumps(
        {"schemaVersion": 2, "mediaType": INDEX, "manifests": entries, "annotations": annotations},
        separators=(",", ":"),
    ).encode()
    digest = digest_of(combined)
    _ = (blobs / digest.removeprefix("sha256:")).write_bytes(combined)
    listing = {
        "schemaVersion": 2,
        "mediaType": INDEX,
        "manifests": [
            {
                "mediaType": INDEX,
                "digest": digest,
                "size": len(combined),
                "annotations": {"org.opencontainers.image.ref.name": LOCAL_TAG},
            }
        ],
    }
    _ = (target / "index.json").write_text(json.dumps(listing))
    _ = (target / "oci-layout").write_text('{"imageLayoutVersion":"1.0.0"}')
    return digest


class Form(StrEnum):
    """How a file packs others."""

    PLAIN = "plain"
    ZIP = "zip"
    TAR = "tar"
    COMPRESSED = "compressed"


def form(head: bytes) -> Form:
    """The first bytes decide. A tar can hold a ZIP file near its end, and zipfile.is_zipfile then takes it for one."""
    if head[:4] == b"PK\x03\x04":
        return Form.ZIP
    if head[:2] == b"\x1f\x8b":
        return Form.COMPRESSED
    return Form.TAR if head[257:262] == b"ustar" else Form.PLAIN


class Place(StrEnum):
    """Where the scan is. A damaged layer is an error. A build can write a file that only looks like an archive."""

    LAYER = "layer"
    MEMBER = "member"
    PACKED = "packed"


def inside(place: Place, kind: Form) -> Place:
    """A layer stays a layer when it is unpacked from its compression. A name in a member is no path of the machine."""
    match place:
        case Place.LAYER:
            return Place.LAYER if kind is Form.COMPRESSED else Place.MEMBER
        case Place.MEMBER | Place.PACKED:
            return Place.PACKED


class Unpacked:
    """Gives all bytes before the damage in a gzip file, and raises only after them."""

    def __init__(self, source: gzip.GzipFile) -> None:
        self._source = source

    def read(self, size: int) -> bytes:
        found = b""
        while len(found) < size:
            try:
                piece = self._source.read1(size - len(found))
            except UNREADABLE:
                if not found:
                    raise
                # The next read meets the same damage.
                return found
            if not piece:
                break
            found += piece
        return found


def traces(secret: str) -> tuple[bytes, ...]:
    """The bytes that show the secret, also within a longer text that Base64 encodes, such as USER:SECRET."""
    found = [secret.encode()]
    for before in range(3):
        for encode in (base64.standard_b64encode, base64.urlsafe_b64encode):
            encoded = encode(b"\0" * before + secret.encode())
            # The first and the last characters also depend on the bytes around the secret.
            found.append(encoded[-(-before * 8 // 6) : (before + len(secret)) * 8 // 6])
    return tuple(dict.fromkeys(found))


class Source(Protocol):
    def read(self, size: int, /) -> bytes: ...


class Scan:
    """Looks for a secret in the name and the bytes of each file, and in the files that it packs."""

    def __init__(self, secret: str) -> None:
        self._traces = traces(secret)
        self._longest = max(map(len, self._traces))
        self.files = 0
        self.unread = 0
        """Archives, and entries of one, that did not open to their end. The raw bytes of the archive were read."""
        self.found: list[str] = []

    def named(self, name: str, *also: str) -> None:
        if any(trace in text.encode(errors="surrogateescape") for text in (name, *also) for trace in self._traces):
            self.found.append(name)

    def file(self, name: str, source: Source, depth: int = 0, place: Place = Place.LAYER) -> None:
        self.files += 1
        self.named(name)
        head = source.read(512)
        kind = form(head)
        # A download has no file that the build of this run wrote.
        download = place is Place.MEMBER and name.startswith(DOWNLOADS)
        if kind is Form.PLAIN or depth == PACKED or download:
            self._bytes(name, head, source, None)
            return
        with tempfile.SpooledTemporaryFile(max_size=SPOOLED) as spooled:
            copy = cast(IO[bytes], spooled)
            self._bytes(name, head, source, copy)
            _ = copy.seek(0)
            try:
                self._packed(name, kind, copy, depth + 1, inside(place, kind))
            except UNREADABLE as problem:
                if place is Place.LAYER:
                    raise Rejection(Failure.LAYOUT_INVALID, f"{name} is a damaged archive: {problem}") from None
                self.unread += 1

    def _packed(self, name: str, kind: Form, file: IO[bytes], depth: int, place: Place) -> None:
        match kind:
            case Form.PLAIN:
                pass
            case Form.ZIP:
                with zipfile.ZipFile(file) as archive:
                    for entry in archive.infolist():
                        self._entry(archive, entry, depth, place)
            case Form.TAR:
                with tarfile.open(fileobj=file, mode="r|") as archive:
                    for member in archive:
                        inner = archive.extractfile(member) if member.isfile() else None
                        if inner is None:
                            self.named(member.name, member.linkname)
                        else:
                            self.file(member.name, inner, depth, place)
                    # tarfile also stops without an error at a damaged header and at the end of a cut file.
                    _ = file.seek(archive.offset)
                    if file.read(1024) != bytes(1024):
                        raise tarfile.ReadError("the archive does not reach its end blocks")
            case Form.COMPRESSED:
                with gzip.open(file) as unpacked:
                    self.file(name, Unpacked(unpacked), depth, place)

    def _entry(self, archive: zipfile.ZipFile, entry: zipfile.ZipInfo, depth: int, place: Place) -> None:
        """One entry that does not open must not hide the entries after it."""
        self.named(entry.filename)
        # A ZIP that lost bytes places its first entries before its own start.
        if entry.compress_type not in JAR_METHODS or entry.header_offset < 0:
            self.unread += 1
            return
        try:
            with archive.open(entry) as inner:
                self.file(entry.filename, inner, depth, place)
        except UNREADABLE:
            self.unread += 1

    def _bytes(self, name: str, head: bytes, source: Source, copy: IO[bytes] | None) -> None:
        tail, piece, found = b"", head, False
        while piece:
            if copy is not None:
                _ = copy.write(piece)
            if not found and any(trace in tail + piece for trace in self._traces):
                # Record it now, because the next read can meet damage.
                found = True
                self.found.append(name)
            tail = (tail + piece)[-self._longest :]
            piece = source.read(1 << 20)


def scan(directory: Path, secret: str) -> Scan:
    closed(directory)
    result = Scan(secret)
    documents = [directory / "index.json", directory / "oci-layout"]
    for path in (*documents, *sorted((directory / "blobs/sha256").iterdir())):
        with path.open("rb") as file:
            result.file(path.name, file)
    if result.found:
        # A file can hold it in its name and in its bytes.
        found = list(dict.fromkeys(result.found))
        raise Rejection(Failure.SECRET_FOUND, f"{len(found)} files hold the planted secret: {', '.join(found[:20])}")
    return result


# --- registry and GitHub ----------------------------------------------------------------------------------------------


class Registry:
    """Reads and tags documents of one repository. Another tool moves the layers."""

    def __init__(
        self, base: str, name: str, user: str, password: str, scope: str, pauses: tuple[float, ...] = PAUSES
    ) -> None:
        self._base = f"{base}/v2/{name}"
        self._pauses = pauses
        basic = base64.b64encode(f"{user}:{password}".encode()).decode()
        answer = self._send(urllib.request.Request(f"{base}/token?scope=repository:{name}:{scope}"), f"Basic {basic}")
        token = None if answer is Absent.ABSENT else document(answer, "the token answer").get("token")
        if not isinstance(token, str):
            raise Rejection(Failure.REGISTRY_FAILED, "the registry gave no token")
        self._token = f"Bearer {token}"

    def _send(self, request: urllib.request.Request, authorization: str) -> bytes | Absent:
        """Ask again after each failure that can pass. The registry sometimes answers 404 for what it has."""
        # A blob request is redirected to a storage host, which must not receive the token.
        request.add_unredirected_header("Authorization", authorization)
        for pause in self._pauses:
            answer = self._attempt(request)
            if isinstance(answer, bytes):
                return answer
            time.sleep(pause)
        answer = self._attempt(request)
        if isinstance(answer, Rejection):
            raise answer
        return answer

    @staticmethod
    def _attempt(request: urllib.request.Request) -> bytes | Absent | Rejection:
        """Raise only for a refusal that another attempt cannot change."""
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return cast(bytes, response.read())
        except urllib.error.HTTPError as error:
            failed = Rejection(Failure.REGISTRY_FAILED, f"status {error.code} for {request.full_url}")
            if error.code == 404:
                return Absent.ABSENT
            if error.code < 500 and error.code != 429:
                raise failed from error
            return failed
        except (OSError, http.client.HTTPException) as error:
            return Rejection(Failure.REGISTRY_FAILED, f"{error!r} for {request.full_url}")

    def manifest(self, reference: str) -> bytes | Absent:
        request = urllib.request.Request(f"{self._base}/manifests/{reference}")
        request.add_header("Accept", f"{INDEX}, {MANIFEST}")
        content = self._send(request, self._token)
        if content is not Absent.ABSENT and DIGEST.fullmatch(reference) and digest_of(content) != reference:
            raise Rejection(Failure.DIGEST_MISMATCH, reference)
        return content

    def existing(self, digest: str) -> bytes:
        content = self.manifest(digest)
        if content is Absent.ABSENT:
            raise Rejection(Failure.BASELINE_MISSING, f"the registry has no {digest}")
        return content

    def blob(self, digest: str) -> bytes:
        content = self._send(urllib.request.Request(f"{self._base}/blobs/{digest}"), self._token)
        if content is Absent.ABSENT:
            raise Rejection(Failure.BASELINE_MISSING, f"the registry has no {digest}")
        if digest_of(content) != digest:
            raise Rejection(Failure.DIGEST_MISMATCH, digest)
        return content

    def tag(self, name: str, index: bytes) -> None:
        request = urllib.request.Request(f"{self._base}/manifests/{name}", data=index, method="PUT")
        request.add_header("Content-Type", INDEX)
        if self._send(request, self._token) is Absent.ABSENT or self.manifest(name) != index:
            raise Rejection(Failure.REGISTRY_FAILED, f"the registry did not store the tag {name}")

    def revision(self, index: bytes) -> str:
        """The one commit from which all layouts of a baseline were made."""
        found = {source_revision(self.blob(config_digest(self.existing(child)))) for child in children(index)}
        if len(found) != 1:
            raise Rejection(Failure.LAYOUT_INVALID, "the layouts of the baseline name different commits")
        return found.pop()


@dataclass(frozen=True, slots=True)
class Version:
    id: int
    digest: str
    created: datetime
    tags: tuple[str, ...]


class GitHub(Protocol):
    def visibility(self) -> Visibility | Absent: ...

    def versions(self) -> list[Version]: ...

    def delete(self, version: int) -> bool: ...

    def relation(self, base: str, head: str) -> str | Absent: ...


def ask(path: str, pauses: tuple[float, ...] = PAUSES) -> bytes | Absent:
    """Ask again before an object counts as absent. One wrong answer could move a tag back or publish private names."""
    for pause in pauses:
        answer = ask_once(path)
        if answer is not Absent.ABSENT:
            return answer
        time.sleep(pause)
    return ask_once(path)


def ask_once(path: str) -> bytes | Absent:
    result = subprocess.run(["gh", "api", "--include", path], capture_output=True, check=False)
    head, _, body = result.stdout.replace(b"\r\n", b"\n").partition(b"\n\n")
    status = head.split(b"\n", 1)[0].split()
    if len(status) > 1 and status[1] == b"404":
        return Absent.ABSENT
    if result.returncode:
        raise Rejection(Failure.TOOL_FAILED, f"gh api {path}: {result.stderr.decode(errors='replace')[:300]}")
    return body


def existing(path: str) -> bytes:
    answer = ask(path)
    if answer is Absent.ABSENT:
        raise Rejection(Failure.TOOL_FAILED, f"GitHub does not show {path}")
    return answer


class Command:
    """GitHub through its own command, which holds the token."""

    def __init__(self, repository: str, name: str) -> None:
        self._repository = repository
        owner, package = name.split("/", 1)
        scope = "orgs" if document(existing(f"users/{owner}"), "the owner").get("type") == "Organization" else "users"
        self._package = f"{scope}/{owner}/packages/container/{package.replace('/', '%2F')}"

    def visibility(self) -> Visibility | Absent:
        answer = ask(self._package)
        return answer if answer is Absent.ABSENT else visibility(document(answer, "the package"), "the package")

    def versions(self) -> list[Version]:
        found: dict[int, Version] = {}
        page = 1
        while True:
            answer = ask(f"{self._package}/versions?per_page=100&page={page}")
            records = [] if answer is Absent.ABSENT else objects(json.loads(answer), "the versions")
            for record in records:
                # A push between two requests can list one version on two pages.
                version = read_version(record)
                found[version.id] = version
            if len(records) < 100:
                return list(found.values())
            page += 1

    def delete(self, version: int) -> bool:
        path = f"{self._package}/versions/{version}"
        return (
            subprocess.run(["gh", "api", "--method", "DELETE", path], stdout=subprocess.DEVNULL, check=False).returncode
            == 0
        )

    def relation(self, base: str, head: str) -> str | Absent:
        answer = ask(f"repos/{self._repository}/compare/{base}...{head}?per_page=1")
        return answer if answer is Absent.ABSENT else str(document(answer, "the comparison").get("status"))


def read_version(record: dict[str, object]) -> Version:
    metadata = cast(dict[str, dict[str, list[str]]], record["metadata"])
    return Version(
        cast(int, record["id"]),
        cast(str, record["name"]),
        datetime.fromisoformat(cast(str, record["created_at"])),
        tuple(metadata["container"]["tags"]),
    )


# --- publication ------------------------------------------------------------------------------------------------------


class Moment(StrEnum):
    """The first push creates the package, so its visibility can be unknown only before it."""

    BEFORE_PUSH = "before"
    AFTER_PUSH = "after"


def admit(seen: Visibility | Absent, repository: Visibility, moment: Moment) -> None:
    """A baseline of a private repository holds the names and resolved dependencies of private code."""
    match seen:
        case Absent.ABSENT:
            if moment is Moment.AFTER_PUSH:
                raise Rejection(
                    Failure.TOOL_FAILED, "GitHub does not show the package, so nothing proves who can read it"
                )
        case Visibility.PRIVATE | Visibility.INTERNAL | Visibility.PUBLIC:
            if seen.exceeds(repository):
                raise Rejection(
                    Failure.PACKAGE_TOO_VISIBLE,
                    f"the repository is {repository} and the package is {seen}; name another image",
                )


class Promotion(StrEnum):
    PROMOTED = "PROMOTED"
    SUPERSEDED = "SUPERSEDED"


def order(github: GitHub, held: str | Absent, revision: str, branch: str) -> Promotion:
    """Decide between the commit that the channel holds and the commit of this run.

    The newer commit of the branch wins. A commit that left the branch, because someone rewrote it, never wins.
    """

    def relation(base: str, head: str) -> str:
        answer = github.relation(base, head)
        if answer is Absent.ABSENT:
            raise Rejection(Failure.HISTORY_MISSING, f"GitHub cannot compare {base} with {head}")
        return answer

    def on_branch(commit: str) -> bool:
        return relation(commit, branch) in ("ahead", "identical")

    if not on_branch(revision):
        return Promotion.SUPERSEDED
    if held is Absent.ABSENT or relation(held, revision) != "behind" or not on_branch(held):
        return Promotion.PROMOTED
    return Promotion.SUPERSEDED


def promote(registry: Registry, github: GitHub, digest: str, revision: str, branch: str) -> Promotion:
    index = registry.existing(digest)
    found = registry.revision(index)
    if found != revision:
        raise Rejection(Failure.REVISION_MISMATCH, f"{digest} was made from {found}, not {revision}")
    current = registry.manifest(CHANNEL)
    if current is Absent.ABSENT and any(CHANNEL in version.tags for version in github.versions()):
        raise Rejection(Failure.REGISTRY_FAILED, f"GitHub lists the tag {CHANNEL}, but the registry does not show it")
    held = current if current is Absent.ABSENT else registry.revision(current)
    if order(github, held, revision, branch) is Promotion.SUPERSEDED:
        return Promotion.SUPERSEDED
    # This tag marks one verified digest and never moves. It comes first, so retention keeps what the channel names.
    registry.tag(f"{revision}-{digest.removeprefix('sha256:')[:12]}", index)
    registry.tag(CHANNEL, index)
    return Promotion.PROMOTED


def reach(starts: Iterable[str], needed: Callable[[str], list[str]]) -> set[str]:
    """The digests that these need, and themselves. An index can name another index."""
    reached: set[str] = set()
    waiting = list(starts)
    while waiting:
        digest = waiting.pop()
        if digest not in reached:
            reached.add(digest)
            waiting += needed(digest)
    return reached


def unreferenced(
    versions: Iterable[Version],
    pinned: frozenset[str],
    retained: int,
    now: datetime,
    index: Callable[[str], list[str]],
) -> list[Version]:
    """The versions that no reason keeps: a pin, a tag, one of the newest verified baselines, or a recent creation.

    A baseline that is kept also keeps each of its manifests, which the registry lists as versions of their own.
    """
    newest = sorted(versions, key=lambda version: version.created, reverse=True)
    verified = [version for version in newest if any(VERIFIED.fullmatch(tag) for tag in version.tags)]
    kept = {version.digest for version in verified[:retained]}
    # A person or another tool made a tag that this program does not know.
    kept |= {version.digest for version in newest if any(VERIFIED.fullmatch(tag) is None for tag in version.tags)}
    kept |= {version.digest for version in newest if version.created > now - GRACE}
    kept |= {version.digest for version in newest if pinned & {version.digest, *version.tags}}
    # The list of GitHub can be late or incomplete, so a pin can name a digest that is not in it.
    kept |= {reference for reference in pinned if DIGEST.fullmatch(reference)}
    needed = reach(kept, index)
    return [version for version in newest if version.digest not in needed]


def pins(checkout: Path, name: str, branch: str, count: int) -> frozenset[str]:
    """The baselines that a policy names on any branch, and the newest that the default branch named before.

    A branch can propose a pin for a long time, and a revert goes back to an earlier pin. A pin is a digest, or a tag
    when the policy names no digest.
    """
    git = ["git", "-C", str(checkout)]
    reference = re.compile(rf"{re.escape(name)}(?::([A-Za-z0-9_][A-Za-z0-9_.-]*))?(?:@({DIGEST.pattern}))?(?![\w./-])")
    paths = ["--", f":(glob)**/{POLICY}"]

    def read(*arguments: str) -> str:
        result = subprocess.run([*git, *arguments, *paths], capture_output=True, check=False)
        # git grep has the status 1 when it finds nothing.
        if result.returncode > (arguments[0] == "grep"):
            raise Rejection(Failure.TOOL_FAILED, f"git {arguments[0]}: {result.stderr.decode(errors='replace')[:300]}")
        return result.stdout.decode(errors="replace")

    def named(content: str) -> list[str]:
        return [digest or tag for tag, digest in reference.findall(content) if digest or tag]

    refs = subprocess.check_output(
        [*git, "for-each-ref", "--format=%(refname)", "refs/remotes/origin"], text=True
    ).split()
    # Without --text, an attribute such as "*.json -diff" hides each pin.
    found = {pin for ref in refs for pin in named(read("grep", "--text", "-hF", name, ref))}
    # A branch that was merged can hold many pins that the default branch itself never had.
    history = read(
        "log", "--text", "--format=", "--patch", "--unified=0", "--first-parent", "--diff-merges=first-parent",
        f"refs/remotes/origin/{branch}",
    )  # fmt: skip
    added = [line for line in history.splitlines() if line.startswith("+")]
    # The first is the pin of today, and the count is for those before it.
    recent = list(dict.fromkeys(pin for line in added for pin in named(line)))[: count + 1]
    return frozenset(found | set(recent))


def retained(checkout: Path, branch: str, directory: str) -> int:
    """Read the count from the head of the default branch, because a repeated run has an old commit."""
    ref, path = f"refs/remotes/origin/{branch}", os.path.normpath(f"{directory}/{POLICY}")
    git = ["git", "-C", str(checkout)]
    entry = subprocess.check_output([*git, "ls-tree", ref, "--", path], text=True)
    if not entry:
        return DEFAULT_RETAINED
    if not entry.startswith("100"):
        raise Rejection(Failure.INPUT_REJECTED, f"{POLICY} on {branch} is not a regular file")
    value = document(subprocess.check_output([*git, "show", f"{ref}:{path}"]), POLICY).get("retain", DEFAULT_RETAINED)
    if not isinstance(value, int) or value < 1:
        raise Rejection(Failure.INPUT_REJECTED, f'"retain" in {POLICY} must be 1 or more')
    return value


def is_baseline(content: bytes, repository: str) -> bool:
    """Whether this workflow made the version for this repository. A package can also hold something else.

    Other tools also set the source of an index, so each of its entries must name the platform of a baseline. A
    manifest does not name its publisher. It goes only when no index that stays names it.
    """
    found = document(content, "a version")
    if found.get("mediaType") != INDEX:
        return found.get("artifactType") == ARTIFACT

    def annotation(item: dict[str, object], name: str) -> object:
        annotations = item.get("annotations")
        return cast(dict[str, object], annotations).get(name) if isinstance(annotations, dict) else None

    entries = objects(found.get("manifests"), "the manifests of an index")
    return annotation(found, SOURCE) == f"https://github.com/{repository}" and all(
        isinstance(annotation(entry, ANNOTATION + "platform"), str) for entry in entries
    )


@dataclass(frozen=True, slots=True)
class Pruned:
    deleted: int
    failed: int
    foreign: int


def listing(github: GitHub) -> list[Version]:
    """List again until nothing changes. A deletion between two pages moves a version to a page that was read."""
    before = github.versions()
    for _ in range(4):
        after = github.versions()
        if set(after) == set(before):
            return after
        before = after
    raise Rejection(Failure.TOOL_FAILED, "the list of versions changes too often")


def prune(
    registry: Registry, github: GitHub, repository: str, pinned: frozenset[str], count: int, now: datetime
) -> Pruned:
    """Delete what nothing refers to. All reads come first, so a registry that does not answer deletes nothing."""
    versions = listing(github)
    # The registry knows a new tag before GitHub lists it.
    documents = {reference: registry.manifest(reference) for reference in pinned}
    current = {digest_of(content) for content in documents.values() if content is not Absent.ABSENT}
    listed = {name for version in versions for name in (version.digest, *version.tags)}
    absent = {reference for reference, content in documents.items() if content is Absent.ABSENT} - listed
    # Before the first promotion, the channel does not exist.
    if missing := sorted(absent - {CHANNEL}):
        print(f"PIN_MISSING: a policy names a baseline that the registry does not have: {', '.join(missing)}")

    def needed(content: bytes) -> list[str]:
        return children(content) if document(content, "a version").get("mediaType") == INDEX else []

    def index(digest: str) -> list[str]:
        # Without the document of a version that stays, the manifests that it needs are unknown.
        return needed(registry.existing(digest))

    unwanted = unreferenced(versions, (pinned - absent) | current, count, now, index)
    answers = {version: registry.manifest(version.digest) for version in unwanted}
    found = {version: content for version, content in answers.items() if content is not Absent.ABSENT}
    ours = [version for version, content in found.items() if is_baseline(content, repository)]
    names = {version.digest: needed(content) for version, content in found.items()}
    unanswered = {version.digest for version in answers if version not in found}

    def named(digest: str) -> list[str]:
        if digest in names:
            return names[digest]
        # The list of GitHub can lack a version that the registry has.
        content = registry.manifest(digest)
        if content is Absent.ABSENT:
            unanswered.add(digest)
            return []
        return needed(content)

    # An index of another tool or repository stays, so each version that it needs stays.
    foreign = [version.digest for version in found if version not in ours]
    spared = reach(foreign, named)
    needs = {version: reach([version.digest], named) for version in ours}
    if unanswered:
        # A version that stays absent stops each later run too, so the owner must see which one to delete.
        shown = ", ".join(sorted(unanswered)[:5])
        print(f"::warning::NOTHING_DELETED: the registry does not show {len(unanswered)} versions: {shown}")
        return Pruned(0, 0, len(foreign))
    # What a version needs is a part of what each index that names it needs. So this order takes an index before each
    # version that it names, and an index that GitHub does not delete keeps all that it needs.
    results: dict[Version, bool] = {}
    for version in sorted(needs, key=lambda version: len(needs[version]), reverse=True):
        if version.digest not in spared:
            results[version] = github.delete(version.id)
            if not results[version]:
                spared |= needs[version]
    deleted = sum(results.values())
    return Pruned(deleted, len(results) - deleted, len(foreign))


def attested(index: bytes, environment: Mapping[str, str]) -> None:
    """Prove who built the digest: this workflow, on a GitHub runner, from this commit of the default branch.

    The command hashes a file, so it needs no login to a registry. The file has the bytes that the digest names.
    """
    repository = environment["GITHUB_REPOSITORY"]
    options = [
        "--repo", repository,
        "--signer-workflow", f"{environment['WORKFLOW_REPOSITORY']}/{environment['WORKFLOW_FILE']}",
        "--source-ref", environment["GITHUB_REF"], "--source-digest", environment["GITHUB_SHA"],
        "--deny-self-hosted-runners",
    ]  # fmt: skip
    with tempfile.TemporaryDirectory() as directory:
        file = Path(directory) / "index.json"
        _ = file.write_bytes(index)
        if subprocess.run(["gh", "attestation", "verify", str(file), *options], check=False).returncode:
            raise Rejection(Failure.TOOL_FAILED, "the attestation does not name this workflow and commit")


def adoption(image: str, digest: str, kast: str, readers: Visibility | Absent) -> str:
    selector = "--version" if VERSION.fullmatch(kast) else "--commit"
    access = (
        ""
        if readers is Visibility.PUBLIC
        else "\nThe package is not public, so a consumer needs a token that can read it.\n"
    )
    return f"""## Verified baseline

`{image}@{digest}`

1. Set this value as `"baseline"` in `{POLICY}`, and commit it.
2. Install the same Kast build with `install.sh {selector} {kast}`.
3. Run `kast workspace prepare` in a new checkout.
{access}"""


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    _ = commands.add_parser("select")
    for name in ("merge", "scan"):
        command = commands.add_parser(name)
        _ = command.add_argument("source", type=Path)
        _ = command.add_argument("target" if name == "merge" else "secret", type=Path if name == "merge" else str)
    _ = commands.add_parser("policy").add_argument("source", type=Path)
    _ = commands.add_parser("admit").add_argument("moment", type=Moment, choices=list(Moment))
    for name in ("promote", "prune"):
        _ = commands.add_parser(name)
    options = parser.parse_args()
    environment = os.environ

    def registry(scope: str) -> Registry:
        name = environment["BASELINE_IMAGE"].removeprefix(f"{HOST}/")
        return Registry(f"https://{HOST}", name, environment["GITHUB_ACTOR"], environment["GH_TOKEN"], scope)

    def github() -> Command:
        return Command(environment["GITHUB_REPOSITORY"], environment["BASELINE_IMAGE"].removeprefix(f"{HOST}/"))

    def branch() -> str:
        # Only a run on the default branch publishes, so its reference names that branch.
        return environment["GITHUB_REF"].removeprefix("refs/heads/")

    match cast(str, options.command):
        case "select":
            facts = document(existing(f"repos/{environment['GITHUB_REPOSITORY']}"), "the repository")
            chosen = select(environment, facts)
            output(
                {
                    "image": chosen.image,
                    "layouts": rows(chosen.layouts),
                    "visibility": chosen.visibility,
                    "key": chosen.key,
                    "publish": json.dumps(chosen.publish),
                }
            )
        case "merge":
            source = cast(Path, options.source)
            # The download of one artifact does not make a directory for it.
            single = (source / "index.json").exists()
            sources = [source] if single else sorted(path for path in source.iterdir() if path.is_dir())
            target, revision = cast(Path, options.target), environment["GITHUB_SHA"]
            digest = merge(sources, target, revision, selected(environment), environment["GITHUB_REPOSITORY"])
            output({"digest": digest})
        case "scan":
            result = scan(cast(Path, options.source), cast(str, options.secret))
            print(f"baseline:scan files={result.files} unread={result.unread} planted=0")
        case "policy":
            source = cast(Path, options.source) / POLICY
            if not source.is_file():
                raise Rejection(
                    Failure.POLICY_INCOMPLETE, f"{POLICY} is not in the Gradle root; kast baseline init writes it"
                )
            if source.is_symlink():
                # Git gives the target of a link in place of its content, so retention could not read the policy.
                raise Rejection(Failure.INPUT_REJECTED, f"{POLICY} is a link; make it a regular file")
            print(policy(source.read_bytes()))
        case "admit":
            moment, package = cast(Moment, options.moment), github()
            admit(package.visibility(), Visibility(environment["BASELINE_VISIBILITY"]), moment)
        case "promote":
            image, digest = environment["BASELINE_IMAGE"], environment["BASELINE_DIGEST"]
            store = registry("pull,push")
            if Visibility(environment["BASELINE_VISIBILITY"]) is Visibility.PUBLIC:
                attested(store.existing(digest), environment)
            result = promote(store, github(), digest, environment["GITHUB_SHA"], branch())
            print(f"baseline:promote {result} {digest}")
            if result is Promotion.PROMOTED:
                output({"reference": f"{image}@{digest}"})
                summary(adoption(image, digest, environment["KAST_BUILD"], github().visibility()))
        case "prune":
            checkout = Path(environment["BASELINE_SOURCE"])
            count = retained(checkout, branch(), environment["BASELINE_DIRECTORY"])
            pinned = pins(checkout, environment["BASELINE_IMAGE"], branch(), count)
            # A repeated run can promote an old version seconds ago, before GitHub lists its tags.
            pinned |= {CHANNEL, environment["BASELINE_DIGEST"]}
            repository = environment["GITHUB_REPOSITORY"]
            done = prune(registry("pull"), github(), repository, pinned, count, datetime.now(UTC))
            print(f"baseline:prune {done} pins={len(pinned)} retained={count}")
            if done.failed:
                # The next run tries again. A version that GitHub never deletes must not fail each publication.
                print(f"::warning::GitHub did not delete {done.failed} old versions of {environment['BASELINE_IMAGE']}")
        case unknown:
            raise AssertionError(unknown)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Rejection as rejection:
        print(rejection, file=sys.stderr)
        raise SystemExit(1) from None
