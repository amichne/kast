"""Publisher effects preserve original qualification and guard both discovery files together."""

from __future__ import annotations

import base64
import json
import subprocess
import tempfile
import unittest
from collections.abc import Sequence
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from unittest.mock import patch

import developer_catalog as catalog
import publish_developer as publisher
from test_developer_catalog import entry

REPOSITORY = "amichne/kast"
BUILD = "a" * 40
MAIN = "b" * 40
TREE = "c" * 40
VERSION = "0.0.123"


@dataclass(frozen=True)
class RemoteAsset:
    name: str
    digest: str
    size: int
    state: str = "uploaded"
    id: int = 41


@dataclass(frozen=True)
class Release:
    tag_name: str
    target_commitish: str
    assets: tuple[RemoteAsset, ...]
    draft: bool = False
    prerelease: bool = True
    id: int = 731
    upload_url: str = (
        "https://uploads.github.com/repos/amichne/kast/releases/731/assets{?name,label}"
    )
    body: str = ""


@dataclass(frozen=True)
class DiscoveryRelease:
    id: int
    tag_name: str
    draft: bool


@dataclass(frozen=True)
class Permissions:
    push: bool = True


@dataclass(frozen=True)
class RepositoryAccess:
    full_name: str = REPOSITORY
    permissions: Permissions = Permissions()


@dataclass(frozen=True)
class Sha:
    sha: str


@dataclass(frozen=True)
class Ref:
    object: Sha


@dataclass(frozen=True)
class TagTarget:
    sha: str = BUILD
    type: str = "commit"


@dataclass(frozen=True)
class TagReference:
    object: TagTarget = TagTarget()


@dataclass(frozen=True)
class AnnotatedTag:
    sha: str
    object: TagTarget


@dataclass(frozen=True)
class Commit:
    sha: str
    tree: Sha


@dataclass(frozen=True)
class Contents:
    content: str
    type: str = "file"
    encoding: str = "base64"


@dataclass(frozen=True)
class Comparison:
    status: str


@dataclass(frozen=True)
class WorkflowFile:
    path: str
    sha: str


type Response = (
    Release
    | RemoteAsset
    | Sha
    | Ref
    | Commit
    | Contents
    | Comparison
    | RepositoryAccess
    | TagReference
    | AnnotatedTag
    | tuple[Release | RemoteAsset | DiscoveryRelease | WorkflowFile, ...]
)


def response(document: Response, status: int = 200) -> publisher.ProcessResult:
    return publisher.ProcessResult(
        0 if status < 400 else 1,
        f"HTTP/2.0 {status}\r\nContent-Type: application/json\r\n\r\n".encode()
        + json.dumps(
            tuple(asdict(item) for item in document)
            if isinstance(document, tuple)
            else asdict(document)
        ).encode(),
    )


@dataclass(frozen=True)
class Step:
    method: str
    route: str
    result: publisher.ProcessResult


class Script:
    def __init__(self, *steps: Step):
        self.steps = list(steps)
        self.requests: list[tuple[Sequence[str], object]] = []

    def run(self, arguments: Sequence[str], payload: bytes | None) -> publisher.ProcessResult:
        if not self.steps:
            raise AssertionError(f"unexpected remote effect: {arguments}")
        expected = self.steps.pop(0)
        if tuple(arguments[:5]) != ("gh", "api", "--include", "--method", expected.method):
            raise AssertionError(f"unexpected method: {arguments}")
        route = (
            expected.route
            if expected.route.startswith("https://")
            else f"repos/{REPOSITORY}/{expected.route}".rstrip("/")
        )
        if arguments[5] != route:
            raise AssertionError(f"unexpected route: {arguments}")
        if expected.route.startswith("releases?"):
            if tuple(arguments[6:]) != ("--jq", "[.[] | {id,tag_name,draft}]"):
                raise AssertionError(f"discovery projection missing: {arguments}")
        elif "--jq" in arguments:
            raise AssertionError(f"unexpected response projection: {arguments}")
        value: object = json.loads(payload) if payload is not None else None
        self.requests.append((arguments, value))
        return expected.result

    def consumed(self) -> None:
        if self.steps:
            raise AssertionError(f"unconsumed remote effects: {self.steps}")


def discovery(*releases: Release) -> tuple[Step, ...]:
    return (
        Step("GET", "", response(RepositoryAccess())),
        Step("GET", "releases?per_page=100&page=1", discovery_page(*releases)),
        *((Step("GET", "releases?per_page=100&page=2", response(())),) if releases else ()),
    )


def discovery_page(*releases: Release) -> publisher.ProcessResult:
    return response(
        tuple(DiscoveryRelease(item.id, item.tag_name, item.draft) for item in releases)
    )


def inspection(release: Release) -> tuple[Step, ...]:
    route = f"releases/{release.id}"
    return (
        Step("GET", route, response(release)),
        Step("GET", f"{route}/assets?per_page=100&page=1", response(release.assets)),
        *(
            (Step("GET", f"{route}/assets?per_page=100&page=2", response(())),)
            if release.assets
            else ()
        ),
    )


def tag_target(tag: str, *, published: bool = False) -> Step:
    return Step(
        "GET",
        f"git/ref/tags/{tag}",
        response(TagReference())
        if published
        else publisher.ProcessResult(1, b"HTTP/2.0 404\n\n{}"),
    )


def upload(asset: publisher.PublicationAsset, *, interrupted: bool = False) -> Step:
    return Step(
        "POST",
        f"https://uploads.github.com/repos/{REPOSITORY}/releases/731/assets?name="
        + asset.source.name,
        publisher.ProcessResult(1, b"")
        if interrupted
        else response(RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes), 201),
    )


def asset_listing(*assets: RemoteAsset) -> tuple[Step, ...]:
    route = "releases/731/assets?per_page=100&page="
    return (
        Step("GET", f"{route}1", response(assets)),
        *((Step("GET", f"{route}2", response(())),) if assets else ()),
    )


def catalog_reads(
    document: catalog.Catalog, pointer: str, saved: str | None = None
) -> tuple[Step, ...]:
    head = "c" * 40
    return (
        Step("GET", "git/ref/heads/developer-latest", response(Ref(Sha(head)))),
        Step("GET", f"git/commits/{head}", response(Commit(head, Sha("d" * 40)))),
        Step(
            "GET",
            f"contents/builds.json?ref={head}",
            response(Contents(base64.b64encode(catalog.encode(document).encode()).decode())),
        ),
        Step(
            "GET",
            f"contents/latest.txt?ref={head}",
            response(Contents(base64.b64encode(pointer.encode()).decode())),
        ),
        Step(
            "GET",
            f"contents/builds/{'a' * 40}.json?ref={head}",
            publisher.ProcessResult(1, b"HTTP/2.0 404\n\n{}")
            if saved is None
            else response(Contents(base64.b64encode(saved.encode()).decode())),
        ),
    )


def main_at(head: str) -> Step:
    return Step("GET", "git/ref/heads/main", response(Ref(Sha(head))))


def compared(base: str, head: str, status: str) -> Step:
    return Step("GET", f"compare/{base}...{head}?per_page=1&page=2", response(Comparison(status)))


def unrelated(base: str, head: str, status: int) -> Step:
    return Step(
        "GET",
        f"compare/{base}...{head}?per_page=1&page=2",
        publisher.ProcessResult(1, f"HTTP/2.0 {status}\n\n{{}}".encode()),
    )


CI_FILE = WorkflowFile(".github/workflows/ci.yml", "1" * 40)
RELEASE_FILE = WorkflowFile(".github/workflows/developer-release.yml", "2" * 40)
REFUSED = publisher.ProcessResult(1, b'HTTP/2.0 403\n\n{"message":"Not accessible"}')


def workflows(ref: str, *files: WorkflowFile) -> Step:
    return Step("GET", f"contents/.github/workflows?ref={ref}", response(files))


def admission() -> tuple[Step, ...]:
    """The reads that prove, before any release effect, that the catalog admits the build."""
    return (
        *catalog_reads(catalog.Catalog(2, ()), ""),
        main_at(BUILD),
        compared(BUILD, BUILD, "identical"),
    )


class CandidateFixture(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.payload = Path(self.temporary.name) / "payload"
        self.payload.mkdir()
        self.build = replace(
            entry(123), mainRevision=BUILD, record=replace(entry(123).record, sourceRevision=BUILD)
        )

    def prepare(self) -> publisher.PreparedPublication:
        """Publication effects need admitted names and digests, not product archives."""

        def asset(name: str) -> publisher.PublicationAsset:
            path = self.payload / name
            _ = path.write_bytes(name.encode())
            return publisher.PublicationAsset(path, publisher.digest(path), path.stat().st_size)

        names = (*(item.name for item in self.build.record.assets()), "build-record.json")
        return publisher.PreparedPublication(self.build, tuple(asset(name) for name in names))

    def test_created_draft_survives_published_tag_404(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        created = False
        uploaded = False
        published = False

        def run(arguments: Sequence[str], payload: bytes | None) -> publisher.ProcessResult:
            nonlocal created, uploaded, published
            if tuple(arguments[:3]) == ("gh", "release", "create"):
                created = True
                return response(Release(prepared.build.releaseTag, BUILD, (), draft=True), 201)
            method, route = arguments[4], arguments[5]
            if "releases/tags/" in route:
                return publisher.ProcessResult(1, b"HTTP/2.0 404\n\n{}")
            if method == "GET" and route == (
                f"repos/{REPOSITORY}/git/ref/tags/{prepared.build.releaseTag}"
            ):
                return (
                    response(TagReference())
                    if published
                    else publisher.ProcessResult(1, b"HTTP/2.0 404\n\n{}")
                )
            if method == "GET" and route.rstrip("/") == f"repos/{REPOSITORY}":
                return response(RepositoryAccess())
            if method == "GET" and route == f"repos/{REPOSITORY}/releases?per_page=100&page=1":
                return response(())
            if method == "POST" and route == f"repos/{REPOSITORY}/releases":
                self.assertFalse(created)
                created = True
                return response(Release(prepared.build.releaseTag, BUILD, (), draft=True), 201)
            if method == "GET" and route == f"repos/{REPOSITORY}/releases/731":
                return response(
                    Release(
                        prepared.build.releaseTag,
                        BUILD,
                        assets if uploaded else (),
                        draft=not published,
                    )
                )
            if method == "GET" and "/releases/731/assets?" in route:
                return response(assets if uploaded and route.endswith("page=1") else ())
            if method == "POST" and route.startswith(
                f"https://uploads.github.com/repos/{REPOSITORY}/releases/731/assets?name="
            ):
                uploaded = True
                return response(assets[0], 201)
            if method == "PATCH" and route == f"repos/{REPOSITORY}/releases/731":
                published = True
                return response(Release(prepared.build.releaseTag, BUILD, assets))
            raise AssertionError(f"unexpected effect: {arguments}")

        result = publisher.RemotePublisher(REPOSITORY, prepared.build, run).release(prepared)
        self.assertNotIsInstance(result, catalog.Failure)
        self.assertTrue(published)

    def test_discovery_projection_precedes_output_guard_without_losing_pages(self) -> None:
        prepared = self.prepare()
        upstream = tuple(
            Release(f"other-{number}", BUILD, (), id=number, body="x" * 4096)
            for number in range(1, 81)
        )
        projected = tuple(DiscoveryRelease(item.id, item.tag_name, item.draft) for item in upstream)
        full_response = response(upstream).output
        projected_response = response(projected).output.replace(
            b"\r\n\r\n",
            b'\r\nLink: <https://api.github.com/repos/amichne/kast/releases?page=2>; rel="next"'
            b"\r\n\r\n",
        )
        self.assertGreater(len(full_response), publisher.MAXIMUM_API_BYTES)
        self.assertLess(len(projected_response), publisher.MAXIMUM_API_BYTES)
        self.assertEqual(80, len(projected))
        requests: list[tuple[str, ...]] = []

        def execute(
            arguments: Sequence[str],
            *,
            input: bytes | None,
            capture_output: bool,
            timeout: int,
            check: bool,
        ) -> subprocess.CompletedProcess[bytes]:
            self.assertEqual((None, True, 180, False), (input, capture_output, timeout, check))
            requests.append(tuple(arguments))
            route = arguments[5]
            if route == f"repos/{REPOSITORY}":
                data = response(RepositoryAccess()).output
            elif route == f"repos/{REPOSITORY}/releases?per_page=100&page=1":
                data = (
                    projected_response
                    if tuple(arguments[6:])
                    == (
                        "--jq",
                        "[.[] | {id,tag_name,draft}]",
                    )
                    else full_response
                )
            elif route == f"repos/{REPOSITORY}/releases?per_page=100&page=2":
                self.assertEqual(("--jq", "[.[] | {id,tag_name,draft}]"), tuple(arguments[6:]))
                data = response((DiscoveryRelease(919, prepared.build.releaseTag, True),)).output
            elif route == f"repos/{REPOSITORY}/releases?per_page=100&page=3":
                self.assertEqual(("--jq", "[.[] | {id,tag_name,draft}]"), tuple(arguments[6:]))
                data = response(()).output
            else:
                raise AssertionError(f"unexpected request: {arguments}")
            return subprocess.CompletedProcess(arguments, 0, data, b"")

        with patch.object(publisher.subprocess, "run", side_effect=execute):
            # The unprojected negative control still trips the real, unchanged guard.
            self.assertEqual(
                catalog.Failure.REMOTE_INVALID,
                publisher.invoke(
                    [
                        "gh",
                        "api",
                        "--include",
                        "--method",
                        "GET",
                        f"repos/{REPOSITORY}/releases?per_page=100&page=1",
                    ],
                    None,
                ),
            )
            self.assertEqual(
                publisher.ReleaseId(919),
                publisher.RemotePublisher(REPOSITORY, prepared.build).discover(
                    prepared.build.releaseTag
                ),
            )
        self.assertEqual(5, len(requests))

    def test_changed_local_asset_cannot_publish_under_the_admitted_digest(self) -> None:
        prepared = self.prepare()
        prepared.assets[0].source.write_bytes(b"different cache bytes")
        script = Script()
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        self.assertEqual(catalog.Failure.ASSET_MISMATCH, remote.release(prepared))
        script.consumed()

    def test_partial_or_changed_release_never_commits_the_catalog(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        valid = Release(prepared.build.releaseTag, BUILD, assets)
        for document in (
            replace(valid, assets=assets[:-1]),
            replace(valid, assets=(replace(assets[0], digest="sha256:" + "e" * 64), *assets[1:])),
            replace(valid, assets=(replace(assets[0], state="new"), *assets[1:])),
            replace(valid, assets=(replace(assets[0], size=assets[0].size + 1), *assets[1:])),
            replace(valid, target_commitish=MAIN),
        ):
            with self.subTest(document=document):
                script = Script(*admission(), *discovery(document), *inspection(document))
                remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                self.assertEqual(
                    publisher.Rejected(
                        publisher.Stage.IMMUTABLE_RELEASE, catalog.Failure.ASSET_MISMATCH
                    ),
                    publisher.publish(prepared, remote),
                )
                script.consumed()

    def test_interrupted_draft_upload_resumes_only_missing_bytes_before_publication(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        partial = Release(prepared.build.releaseTag, BUILD, assets[:-1], draft=True)
        complete = replace(partial, assets=assets)
        script = Script(
            *discovery(partial),
            *inspection(partial),
            tag_target(partial.tag_name),
            # GitHub stored the asset although its answer was lost.
            upload(prepared.assets[-1], interrupted=True),
            *asset_listing(*assets),
            *inspection(complete),
            Step("PATCH", "releases/731", response(replace(complete, draft=False))),
            *inspection(replace(complete, draft=False)),
            tag_target(partial.tag_name, published=True),
        )
        before = tuple(publisher.digest(asset.source) for asset in prepared.assets)
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        result = remote.release(prepared)
        self.assertEqual(
            publisher.PublishedRelease(
                publisher.ReleaseId(731), prepared, publisher.ReleaseEffect.RECONCILED
            ),
            result,
        )
        writes = [(args, value) for args, value in script.requests if args[4] != "GET"]
        self.assertEqual(2, len(writes))
        self.assertEqual(str(prepared.assets[-1].source), writes[0][0][-1])
        self.assertEqual(
            ("--header", "Content-Type: application/octet-stream", "--input"),
            tuple(writes[0][0][-4:-1]),
        )
        self.assertIsNone(writes[0][1])
        name, body = publisher.release_text(prepared)
        self.assertEqual(
            {"name": name, "body": body, "make_latest": "false", "draft": False}, writes[1][1]
        )
        self.assertEqual(
            publisher.ReleaseEvent(
                publisher.ReleaseOperation.UPLOAD,
                publisher.ApiFailure.INVALID,
                publisher.ReleaseId(731),
            ),
            remote.evidence[0],
        )
        self.assertEqual(before, tuple(publisher.digest(asset.source) for asset in prepared.assets))
        script.consumed()

    def test_interrupted_upload_removes_only_its_partial_asset_before_the_next_attempt(
        self,
    ) -> None:
        prepared = self.prepare()
        target = prepared.assets[-1]
        stored = RemoteAsset("other.zip", "sha256:0", 1, id=7)
        partial = RemoteAsset(target.source.name, "", 0, state="starter", id=8)
        removed = Step(
            "DELETE", "releases/assets/8", publisher.ProcessResult(0, b"HTTP/2.0 204\n\n")
        )
        refused = replace(removed, result=publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}"))
        interrupted = upload(target, interrupted=True)
        cases = (
            (
                (interrupted, *asset_listing(stored, partial), removed, upload(target)),
                publisher.UploadState.STORED,
            ),
            (
                (interrupted, *asset_listing(stored, partial), refused),
                publisher.UploadState.INCOMPLETE,
            ),
            (
                (interrupted, *asset_listing(stored, replace(partial, state="unknown"))),
                publisher.UploadState.INCOMPLETE,
            ),
        )
        endpoint = f"https://uploads.github.com/repos/{REPOSITORY}/releases/731/assets"
        for steps, expected in cases:
            with self.subTest(expected=expected, steps=len(steps)):
                script = Script(*steps)
                remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                self.assertEqual(
                    expected, remote.upload(publisher.ReleaseId(731), endpoint, target)
                )
                script.consumed()

    def test_new_release_stays_draft_when_upload_is_incomplete_and_retry_finishes(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        empty = Release(prepared.build.releaseTag, BUILD, (), draft=True)
        partial = replace(empty, assets=assets[:1])
        complete = replace(empty, assets=assets)
        published = replace(complete, draft=False)
        script = Script(
            *discovery(),
            tag_target(empty.tag_name),
            Step("POST", "releases", response(empty, 201)),
            *inspection(empty),
            tag_target(empty.tag_name),
            upload(prepared.assets[0]),
            *(
                step
                for _ in range(publisher.UPLOAD_ATTEMPTS)
                for step in (
                    upload(prepared.assets[1], interrupted=True),
                    *asset_listing(*assets[:1]),
                )
            ),
            *inspection(partial),
            *discovery(partial),
            *inspection(partial),
            tag_target(empty.tag_name),
            *(upload(asset) for asset in prepared.assets[1:]),
            *inspection(complete),
            Step("PATCH", "releases/731", response(published)),
            *inspection(published),
            tag_target(empty.tag_name, published=True),
            *discovery(published),
            *inspection(published),
            tag_target(empty.tag_name, published=True),
        )
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        self.assertEqual(catalog.Failure.REMOTE_UNAVAILABLE, remote.release(prepared))
        result = remote.release(prepared)
        self.assertEqual(
            publisher.PublishedRelease(
                publisher.ReleaseId(731), prepared, publisher.ReleaseEffect.RECONCILED
            ),
            result,
        )
        writes = [(args, value) for args, value in script.requests if args[4] != "GET"]
        self.assertEqual(1, sum(args[5].endswith("/releases") for args, _ in writes))
        self.assertEqual(
            [str(asset.source) for asset in prepared.assets[1:]],
            [args[-1] for args, _ in writes[2 + publisher.UPLOAD_ATTEMPTS : -1]],
        )
        creation = writes[0][1]
        self.assertEqual(
            {
                "tag_name": f"developer-v{VERSION}",
                "target_commitish": BUILD,
                "name": f"Kast developer {VERSION}",
                "body": f"Retained build {VERSION} from {BUILD}. "
                "Publication does not rebuild or change archive bytes.",
                "prerelease": True,
                "draft": True,
                "make_latest": "false",
            },
            creation,
        )
        # A retry after publication performs no write at all.
        self.assertEqual(
            publisher.PublishedRelease(
                publisher.ReleaseId(731), prepared, publisher.ReleaseEffect.UNCHANGED
            ),
            remote.release(prepared),
        )
        self.assertEqual(len(writes), sum(args[4] != "GET" for args, _ in script.requests))
        script.consumed()

    def test_conflicting_draft_never_uploads_or_publishes(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        draft = Release(prepared.build.releaseTag, BUILD, assets, draft=True)
        for rejected in (
            replace(draft, target_commitish=MAIN),
            replace(draft, assets=(replace(assets[0], digest="sha256:" + "f" * 64),)),
            replace(draft, assets=(replace(assets[0], name="foreign.zip"),)),
            replace(draft, assets=(replace(assets[0], state="new"),)),
        ):
            with self.subTest(rejected=rejected):
                script = Script(*discovery(rejected), *inspection(rejected))
                self.assertEqual(
                    catalog.Failure.ASSET_MISMATCH,
                    publisher.RemotePublisher(REPOSITORY, prepared.build, script.run).release(
                        prepared
                    ),
                )
                script.consumed()

    def test_installation_token_discovers_drafts_with_false_repository_push_permission(
        self,
    ) -> None:
        prepared = self.prepare()
        draft = Release(prepared.build.releaseTag, BUILD, (), draft=True)
        for tag, expected in (
            (draft.tag_name, publisher.ReleaseId(draft.id)),
            ("new-release", publisher.DiscoveryState.ABSENT),
        ):
            with self.subTest(tag=tag):
                script = Script(
                    Step("GET", "", response(RepositoryAccess(permissions=Permissions(False)))),
                    Step("GET", "releases?per_page=100&page=1", discovery_page(draft)),
                    Step("GET", "releases?per_page=100&page=2", response(())),
                )
                remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                self.assertEqual(expected, remote.discover(tag))
                self.assertEqual(
                    [
                        publisher.ReleaseEvent(
                            publisher.ReleaseOperation.DISCOVER, publisher.DraftVisibility.OBSERVED
                        )
                    ],
                    remote.evidence,
                )
                script.consumed()

    def test_discovery_rejects_public_only_listing_before_writes(self) -> None:
        prepared = self.prepare()
        release = Release(prepared.build.releaseTag, BUILD, ())
        script = Script(
            *admission(),
            Step("GET", "", response(RepositoryAccess(permissions=Permissions(False)))),
            Step("GET", "releases?per_page=100&page=1", discovery_page(release)),
            Step("GET", "releases?per_page=100&page=2", response(())),
        )
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        self.assertEqual(
            publisher.Rejected(
                publisher.Stage.IMMUTABLE_RELEASE,
                catalog.Failure.DRAFT_VISIBILITY_UNPROVEN,
                (
                    publisher.ReleaseEvent(
                        publisher.ReleaseOperation.DISCOVER, publisher.DraftVisibility.UNPROVEN
                    ),
                ),
            ),
            publisher.publish(prepared, remote),
        )
        script.consumed()

    def test_discovery_rejects_unproven_visibility_pagination_and_identity_before_writes(
        self,
    ) -> None:
        prepared = self.prepare()
        draft = Release(prepared.build.releaseTag, BUILD, (), draft=True)
        unavailable = publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}")
        cases = (
            (
                (
                    Step("GET", "", response(RepositoryAccess())),
                    Step("GET", "releases?per_page=100&page=1", discovery_page(draft)),
                    Step("GET", "releases?per_page=100&page=2", unavailable),
                ),
                catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE,
                (publisher.ApiRefusal("GET", "releases?per_page=100&page=2", 503, ""),),
            ),
            (
                discovery(draft, replace(draft, id=732)),
                catalog.Failure.RELEASE_IDENTITY_CONFLICT,
                (),
            ),
            (
                discovery(draft, replace(draft, tag_name="other")),
                catalog.Failure.RELEASE_IDENTITY_CONFLICT,
                (),
            ),
            (discovery(replace(draft, id=0)), catalog.Failure.REMOTE_INVALID, ()),
            (
                (
                    Step("GET", "", response(RepositoryAccess())),
                    Step(
                        "GET",
                        "releases?per_page=100&page=1",
                        publisher.ProcessResult(
                            0,
                            b'HTTP/2.0 200\n\n[{"tag_name":"other","draft":false}]',
                        ),
                    ),
                    Step("GET", "releases?per_page=100&page=2", response(())),
                ),
                catalog.Failure.REMOTE_INVALID,
                (),
            ),
            (
                (
                    Step("GET", "", response(RepositoryAccess())),
                    Step(
                        "GET",
                        "releases?per_page=100&page=1",
                        publisher.ProcessResult(
                            0,
                            b"HTTP/2.0 200\nLink: <https://api.github.com/repos/amichne/kast/"
                            b'releases?page=2>; rel="next"\n\n[]',
                        ),
                    ),
                ),
                catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE,
                (),
            ),
            (
                (
                    Step("GET", "", response(RepositoryAccess())),
                    Step(
                        "GET",
                        "releases?per_page=100&page=1",
                        publisher.ProcessResult(
                            0,
                            b'HTTP/2.0 200\n\n[{"id":true,"tag_name":"other","draft":false}]',
                        ),
                    ),
                    Step("GET", "releases?per_page=100&page=2", response(())),
                ),
                catalog.Failure.REMOTE_INVALID,
                (),
            ),
        )
        for steps, failure, evidence in cases:
            with self.subTest(failure=failure, steps=steps):
                script = Script(*admission(), *steps)
                self.assertEqual(
                    publisher.Rejected(publisher.Stage.IMMUTABLE_RELEASE, failure, evidence),
                    publisher.publish(
                        prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                    ),
                )
                self.assertTrue(all(args[4] == "GET" for args, _ in script.requests))
                script.consumed()

    def test_lost_creation_response_discovers_draft_on_later_page_without_recreation(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        empty = Release(prepared.build.releaseTag, BUILD, (), draft=True)
        complete = replace(empty, assets=assets)
        published = replace(complete, draft=False)
        script = Script(
            *discovery(),
            tag_target(empty.tag_name),
            Step("POST", "releases", publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}")),
            Step("GET", "", response(RepositoryAccess())),
            Step(
                "GET",
                "releases?per_page=100&page=1",
                discovery_page(replace(empty, tag_name="unrelated", id=730)),
            ),
            Step("GET", "releases?per_page=100&page=2", discovery_page(empty)),
            Step("GET", "releases?per_page=100&page=3", response(())),
            *inspection(empty),
            tag_target(empty.tag_name),
            *(upload(asset) for asset in prepared.assets),
            *inspection(complete),
            Step("PATCH", "releases/731", response(published)),
            *inspection(published),
            tag_target(empty.tag_name, published=True),
        )
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        self.assertEqual(
            publisher.PublishedRelease(
                publisher.ReleaseId(731), prepared, publisher.ReleaseEffect.RECONCILED
            ),
            remote.release(prepared),
        )
        self.assertEqual(
            1,
            sum(args[4] == "POST" and args[5].endswith("/releases") for args, _ in script.requests),
        )
        self.assertEqual(
            [
                publisher.ApiRefusal("POST", "releases", 503, ""),
                publisher.ReleaseEvent(
                    publisher.ReleaseOperation.CREATE, publisher.ApiFailure.UNAVAILABLE
                ),
            ],
            remote.evidence[:2],
        )
        self.assertEqual(
            {"operation": "CREATE", "outcome": "UNAVAILABLE", "identity": None},
            json.loads(json.dumps(asdict(remote.evidence[1]))),
        )
        script.consumed()

    def test_identity_mismatch_and_foreign_upload_endpoint_reject_before_upload(self) -> None:
        prepared = self.prepare()
        draft = Release(prepared.build.releaseTag, BUILD, (), draft=True)
        for document, failure in (
            (replace(draft, id=732), catalog.Failure.RELEASE_IDENTITY_CONFLICT),
            (
                replace(draft, upload_url="https://example.com/assets"),
                catalog.Failure.REMOTE_INVALID,
            ),
        ):
            with self.subTest(document=document):
                script = Script(
                    *admission(),
                    *discovery(draft),
                    Step("GET", "releases/731", response(document)),
                )
                self.assertEqual(
                    publisher.Rejected(publisher.Stage.IMMUTABLE_RELEASE, failure),
                    publisher.publish(
                        prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                    ),
                )
                script.consumed()

    def test_lost_creation_response_with_proven_absence_does_not_retry_creation(self) -> None:
        prepared = self.prepare()
        script = Script(
            *admission(),
            *discovery(),
            tag_target(prepared.build.releaseTag),
            Step("POST", "releases", REFUSED),
            *discovery(),
            workflows(BUILD, CI_FILE, RELEASE_FILE),
            # A workflow that only main has does not make GitHub refuse the release.
            workflows("main", CI_FILE, RELEASE_FILE, WorkflowFile("new.yml", "3" * 40)),
        )
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        result = publisher.publish(prepared, remote)
        self.assertEqual(
            publisher.Rejected(
                publisher.Stage.IMMUTABLE_RELEASE,
                catalog.Failure.REMOTE_UNAVAILABLE,
                (
                    publisher.ApiRefusal("POST", "releases", 403, "Not accessible"),
                    publisher.ReleaseEvent(
                        publisher.ReleaseOperation.CREATE,
                        publisher.ApiFailure.FORBIDDEN,
                    ),
                ),
            ),
            result,
        )
        script.consumed()

    def test_a_preview_whose_workflow_files_main_changed_is_skipped(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        draft = Release(prepared.build.releaseTag, BUILD, assets, draft=True)
        changed = replace(RELEASE_FILE, sha="4" * 40)
        before_creation = (
            *discovery(),
            tag_target(draft.tag_name),
            Step("POST", "releases", REFUSED),
            *discovery(),
        )
        # main can also change while the assets of the draft are uploaded.
        before_publication = (
            *discovery(draft),
            *inspection(draft),
            tag_target(draft.tag_name),
            Step("PATCH", "releases/731", REFUSED),
            *inspection(draft),
        )
        for refused in (before_creation, before_publication):
            for listed in publisher.ListedBuilds:
                resets = listed is publisher.ListedBuilds.DROP_IF_NOT_ON_MAIN
                with self.subTest(refused=refused[-1].route, listed=listed):
                    script = Script(
                        *catalog_reads(catalog.Catalog(2, ()), ""),
                        *((main_at(BUILD),) if resets else ()),
                        main_at(BUILD),
                        compared(BUILD, BUILD, "identical"),
                        *refused,
                        workflows(BUILD, CI_FILE, RELEASE_FILE),
                        workflows("main", CI_FILE, changed),
                    )
                    remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                    result = publisher.publish(prepared, remote, listed)
                    self.assertEqual(
                        publisher.ChangedWorkflows(BUILD, (RELEASE_FILE.path,)),
                        remote.evidence[-1],
                    )
                    match listed:
                        case publisher.ListedBuilds.REQUIRE_ON_MAIN:
                            self.assertEqual(publisher.Skipped(draft.tag_name, BUILD), result)
                        case publisher.ListedBuilds.DROP_IF_NOT_ON_MAIN:
                            # A green run would say that the catalog is repaired.
                            self.assertEqual(
                                publisher.Rejected(
                                    publisher.Stage.IMMUTABLE_RELEASE,
                                    catalog.Failure.WORKFLOWS_CHANGED_ON_MAIN,
                                    tuple(remote.evidence),
                                ),
                                result,
                            )
                    script.consumed()

    def test_an_outage_is_never_a_skip_and_reads_no_workflow_files(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        draft = Release(prepared.build.releaseTag, BUILD, assets, draft=True)
        outage = publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}")
        for steps in (
            (
                *discovery(),
                tag_target(draft.tag_name),
                Step("POST", "releases", outage),
                *discovery(),
            ),
            (
                *discovery(draft),
                *inspection(draft),
                tag_target(draft.tag_name),
                Step("PATCH", "releases/731", outage),
                *inspection(draft),
            ),
        ):
            with self.subTest(steps=len(steps)):
                script = Script(*admission(), *steps)
                result = publisher.publish(
                    prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                )
                assert isinstance(result, publisher.Rejected)
                self.assertEqual(catalog.Failure.REMOTE_UNAVAILABLE, result.reason)
                script.consumed()

    def test_unreadable_workflow_files_never_skip_a_refused_preview(self) -> None:
        prepared = self.prepare()
        unavailable = publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}")
        route = "contents/.github/workflows?ref="
        for reads in (
            (Step("GET", f"{route}{BUILD}", unavailable),),
            (workflows(BUILD, CI_FILE), Step("GET", f"{route}main", unavailable)),
        ):
            with self.subTest(reads=len(reads)):
                script = Script(
                    *admission(),
                    *discovery(),
                    tag_target(prepared.build.releaseTag),
                    Step("POST", "releases", REFUSED),
                    *discovery(),
                    *reads,
                )
                result = publisher.publish(
                    prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                )
                assert isinstance(result, publisher.Rejected)
                self.assertEqual(catalog.Failure.REMOTE_UNAVAILABLE, result.reason)
                script.consumed()

    def test_final_draft_or_changed_identity_never_qualifies_catalog(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        complete = Release(prepared.build.releaseTag, BUILD, assets, draft=True)
        published = replace(complete, draft=False)
        for final, failure in (
            (complete, catalog.Failure.REMOTE_UNAVAILABLE),
            (replace(published, id=732), catalog.Failure.RELEASE_IDENTITY_CONFLICT),
            (replace(published, assets=assets[:-1]), catalog.Failure.ASSET_MISMATCH),
        ):
            with self.subTest(final=final):
                final_steps = (
                    (Step("GET", "releases/731", response(final)),)
                    if final.id != 731
                    else inspection(final)
                )
                script = Script(
                    *admission(),
                    *discovery(complete),
                    *inspection(complete),
                    tag_target(complete.tag_name),
                    Step("PATCH", "releases/731", response(published)),
                    *final_steps,
                )
                self.assertEqual(
                    publisher.Rejected(publisher.Stage.IMMUTABLE_RELEASE, failure),
                    publisher.publish(
                        prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
                    ),
                )
                script.consumed()

    def test_existing_wrong_tag_target_prevents_creation(self) -> None:
        prepared = self.prepare()
        script = Script(
            *discovery(),
            Step(
                "GET",
                f"git/ref/tags/{prepared.build.releaseTag}",
                response(
                    TagReference(TagTarget(MAIN)),
                ),
            ),
        )
        self.assertEqual(
            catalog.Failure.ASSET_MISMATCH,
            publisher.RemotePublisher(REPOSITORY, prepared.build, script.run).release(prepared),
        )
        script.consumed()

    def test_unavailable_final_inspection_records_stage_and_preserves_catalog(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        complete = Release(prepared.build.releaseTag, BUILD, assets, draft=True)
        unavailable = publisher.ProcessResult(1, b"HTTP/2.0 503\n\n{}")
        script = Script(
            *admission(),
            *discovery(complete),
            *inspection(complete),
            tag_target(complete.tag_name),
            Step("PATCH", "releases/731", unavailable),
            Step("GET", "releases/731", unavailable),
        )
        self.assertEqual(
            publisher.Rejected(
                publisher.Stage.IMMUTABLE_RELEASE,
                catalog.Failure.REMOTE_UNAVAILABLE,
                (
                    publisher.ApiRefusal("PATCH", "releases/731", 503, ""),
                    publisher.ReleaseEvent(
                        publisher.ReleaseOperation.PUBLISH,
                        publisher.ApiFailure.UNAVAILABLE,
                        publisher.ReleaseId(731),
                    ),
                    publisher.ApiRefusal("GET", "releases/731", 503, ""),
                    publisher.ReleaseEvent(
                        publisher.ReleaseOperation.INSPECT,
                        publisher.ApiFailure.UNAVAILABLE,
                        publisher.ReleaseId(731),
                    ),
                ),
            ),
            publisher.publish(
                prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
            ),
        )
        script.consumed()

    def test_discovery_capacity_exhaustion_never_establishes_absence(self) -> None:
        prepared = self.prepare()
        unrelated = Release("other", BUILD, (), draft=True)
        script = Script(
            Step("GET", "", response(RepositoryAccess())),
            Step("GET", "releases?per_page=100&page=1", discovery_page(unrelated)),
        )
        with patch.object(publisher, "MAXIMUM_DISCOVERY_PAGES", 1):
            self.assertEqual(
                catalog.Failure.RELEASE_DISCOVERY_INCOMPLETE,
                publisher.RemotePublisher(REPOSITORY, prepared.build, script.run).release(prepared),
            )
        script.consumed()

    def test_published_release_and_matching_catalog_and_pointer_perform_zero_writes(self) -> None:
        prepared = self.prepare()
        assets = tuple(
            RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
            for asset in prepared.assets
        )
        published = Release(prepared.build.releaseTag, BUILD, assets)
        document = catalog.Catalog(2, (prepared.build,))
        pointer = catalog.latest_pointer(document)
        admitted = (
            *catalog_reads(document, pointer, catalog.selectable(prepared.build)),
            main_at(BUILD),
            compared(BUILD, BUILD, "identical"),
        )
        script = Script(
            *admitted,
            *discovery(published),
            *inspection(published),
            Step(
                "GET",
                f"git/ref/tags/{published.tag_name}",
                response(
                    TagReference(TagTarget(TREE, "tag")),
                ),
            ),
            Step("GET", f"git/tags/{TREE}", response(AnnotatedTag(TREE, TagTarget(BUILD)))),
            *admitted,
        )
        self.assertEqual(
            catalog.CommitResult.UNCHANGED,
            publisher.publish(
                prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
            ),
        )
        self.assertTrue(all(args[4] == "GET" for args, _ in script.requests))
        script.consumed()

    def test_builds_that_left_main_reject_the_publication_before_any_release_effect(self) -> None:
        prepared = self.prepare()
        listed = catalog.Catalog(2, (entry(5),))
        script = Script(
            *catalog_reads(listed, catalog.latest_pointer(listed)),
            main_at(BUILD),
            compared(entry(5).mainRevision, BUILD, "diverged"),
        )
        self.assertEqual(
            publisher.Rejected(publisher.Stage.CATALOG, catalog.Failure.MAIN_HISTORY_UNPROVEN),
            publisher.publish(
                prepared, publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
            ),
        )
        script.consumed()

    def test_a_reset_drops_only_the_builds_that_left_main_and_lists_the_new_one(self) -> None:
        prepared = self.prepare()
        kept, rewritten, unknown = entry(4), entry(5), entry(6)
        listed = catalog.Catalog(2, (unknown, rewritten, kept))
        published = Release(
            prepared.build.releaseTag,
            BUILD,
            tuple(
                RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
                for asset in prepared.assets
            ),
        )
        admitted = (
            *catalog_reads(listed, catalog.latest_pointer(listed)),
            main_at(BUILD),
            unrelated(unknown.mainRevision, BUILD, 404),
            compared(rewritten.mainRevision, BUILD, "diverged"),
            compared(kept.mainRevision, BUILD, "ahead"),
            main_at(BUILD),
            compared(kept.mainRevision, BUILD, "ahead"),
            compared(BUILD, BUILD, "identical"),
            compared(kept.mainRevision, BUILD, "ahead"),
        )
        script = Script(
            *admitted,
            *discovery(published),
            *inspection(published),
            tag_target(published.tag_name, published=True),
            *admitted,
            Step("POST", "git/trees", response(Sha("e" * 40), 201)),
            Step("POST", "git/commits", response(Sha("f" * 40), 201)),
            Step("PATCH", "git/refs/heads/developer-latest", response(Ref(Sha("f" * 40)))),
        )
        remote = publisher.RemotePublisher(REPOSITORY, prepared.build, script.run)
        self.assertEqual(
            catalog.CommitResult.COMMITTED,
            publisher.publish(prepared, remote, publisher.ListedBuilds.DROP_IF_NOT_ON_MAIN),
        )
        script.consumed()
        tree = publisher.GitTreeRequest(
            "d" * 40,
            (
                publisher.GitTreeFile(
                    "builds.json", catalog.encode(catalog.Catalog(2, (prepared.build, kept)))
                ),
                publisher.GitTreeFile(
                    "latest.txt",
                    catalog.latest_pointer(catalog.Catalog(2, (prepared.build, kept))),
                ),
                publisher.build_file(prepared.build),
            ),
        )
        self.assertEqual(json.loads(json.dumps(asdict(tree))), script.requests[-3][1])
        self.assertEqual({"sha": "f" * 40, "force": False}, script.requests[-1][1])
        self.assertEqual(
            [
                publisher.DroppedBuild(unknown.releaseTag, unknown.mainRevision),
                publisher.DroppedBuild(rewritten.releaseTag, rewritten.mainRevision),
            ],
            [item for item in remote.evidence if isinstance(item, publisher.DroppedBuild)],
        )

    def test_a_reset_never_drops_a_build_when_github_cannot_answer(self) -> None:
        prepared = self.prepare()
        listed = catalog.Catalog(2, (entry(5),))
        script = Script(
            *catalog_reads(listed, catalog.latest_pointer(listed)),
            main_at(BUILD),
            unrelated(entry(5).mainRevision, BUILD, 503),
        )
        result = publisher.publish(
            prepared,
            publisher.RemotePublisher(REPOSITORY, prepared.build, script.run),
            publisher.ListedBuilds.DROP_IF_NOT_ON_MAIN,
        )
        assert isinstance(result, publisher.Rejected)
        self.assertEqual(
            (publisher.Stage.CATALOG, catalog.Failure.MAIN_HISTORY_UNPROVEN),
            (result.stage, result.reason),
        )
        script.consumed()


class RemoteCatalogTest(unittest.TestCase):
    def test_discovery_projection_cannot_hide_asset_fields_or_apply_to_writes(self) -> None:
        script = Script()
        remote = publisher.RemotePublisher(REPOSITORY, entry(1), script.run)
        for method, route in (
            ("GET", "releases/731/assets?per_page=100&page=1"),
            ("POST", "releases?per_page=100&page=1"),
            ("GET", "releases/731"),
        ):
            with self.subTest(method=method, route=route):
                self.assertEqual(
                    publisher.ApiFailure.INVALID,
                    remote.api(
                        method, route, projection=publisher.ResponseProjection.RELEASE_DISCOVERY
                    ),
                )
        script.consumed()

    def test_catalog_and_text_pointer_share_one_commit_and_nonforced_ref_update(self) -> None:
        value = entry(3)
        document = catalog.Catalog(2, (value,))
        snapshot = catalog.Snapshot("a" * 40, "b" * 40, catalog.Catalog(2, ()), False)
        script = Script(
            Step("POST", "git/trees", response(Sha("c" * 40), 201)),
            Step("POST", "git/commits", response(Sha("d" * 40), 201)),
            Step("PATCH", "git/refs/heads/developer-latest", response(Ref(Sha("d" * 40)))),
        )
        remote = publisher.RemotePublisher(REPOSITORY, value, script.run)
        self.assertEqual(
            catalog.CommitResult.COMMITTED,
            remote.commit(snapshot, document, catalog.latest_pointer(document)),
        )
        self.assertEqual(
            {
                "base_tree": "b" * 40,
                "tree": [
                    {
                        "path": "builds.json",
                        "content": catalog.encode(document),
                        "mode": "100644",
                        "type": "blob",
                    },
                    {
                        "path": "latest.txt",
                        "content": f"developer-v0.0.3 0.0.3 {3:040x}\n",
                        "mode": "100644",
                        "type": "blob",
                    },
                    {
                        "path": f"builds/{value.mainRevision}.json",
                        "content": catalog.encode(catalog.Catalog(2, (value,))),
                        "mode": "100644",
                        "type": "blob",
                    },
                ],
            },
            script.requests[0][1],
        )
        self.assertEqual({"sha": "d" * 40, "force": False}, script.requests[2][1])
        script.consumed()

    def test_snapshot_reads_catalog_at_the_captured_ref(self) -> None:
        document = catalog.Catalog(2, (entry(2),))
        pointer = catalog.latest_pointer(document)
        script = Script(
            Step("GET", "git/ref/heads/developer-latest", response(Ref(Sha("a" * 40)))),
            Step("GET", "git/commits/" + "a" * 40, response(Commit("a" * 40, Sha("b" * 40)))),
            Step(
                "GET",
                "contents/builds.json?ref=" + "a" * 40,
                response(Contents(base64.b64encode(catalog.encode(document).encode()).decode())),
            ),
            Step(
                "GET",
                "contents/latest.txt?ref=" + "a" * 40,
                response(Contents(base64.b64encode(pointer.encode()).decode())),
            ),
            Step(
                "GET",
                f"contents/builds/{entry(3).mainRevision}.json?ref=" + "a" * 40,
                response(Contents(base64.b64encode(b"saved\n").decode())),
            ),
        )
        remote = publisher.RemotePublisher(REPOSITORY, entry(3), script.run)
        self.assertEqual(
            catalog.Snapshot("a" * 40, "b" * 40, document, False, pointer, "saved\n"),
            remote.snapshot(),
        )
        script.consumed()

    def test_main_ancestry_rejects_divergence_and_orders_without_job_time(self) -> None:
        script = Script(
            Step("GET", "git/ref/heads/main", response(Ref(Sha("f" * 40)))),
            Step(
                "GET",
                f"compare/{entry(1).mainRevision}..." + "f" * 40 + "?per_page=1&page=2",
                response(Comparison("ahead")),
            ),
            Step(
                "GET",
                f"compare/{entry(2).mainRevision}..." + "f" * 40 + "?per_page=1&page=2",
                response(Comparison("ahead")),
            ),
            Step(
                "GET",
                f"compare/{entry(1).mainRevision}...{entry(2).mainRevision}?per_page=1&page=2",
                response(Comparison("ahead")),
            ),
        )
        remote = publisher.RemotePublisher(REPOSITORY, entry(2), script.run)
        self.assertEqual(
            (entry(2).mainRevision, entry(1).mainRevision),
            remote.history((entry(1).mainRevision, entry(2).mainRevision)),
        )
        script.consumed()
        invalid = Script(
            Step("GET", "git/ref/heads/main", response(Ref(Sha("f" * 40)))),
            Step(
                "GET",
                f"compare/{entry(1).mainRevision}..." + "f" * 40 + "?per_page=1&page=2",
                response(Comparison("diverged")),
            ),
        )
        self.assertEqual(
            catalog.Failure.MAIN_HISTORY_UNPROVEN,
            publisher.RemotePublisher(REPOSITORY, entry(1), invalid.run).history(
                (entry(1).mainRevision,)
            ),
        )
        invalid.consumed()

    def test_comparison_uses_page_status_without_file_or_commit_evidence(self) -> None:
        older = entry(1).mainRevision
        newer = entry(2).mainRevision
        for status in ("ahead", "behind", "identical", "diverged", "unknown"):
            with self.subTest(status=status):
                script = Script(
                    Step(
                        "GET",
                        f"compare/{older}...{newer}?per_page=1&page=2",
                        response(Comparison(status)),
                    ),
                )
                expected = (
                    status
                    if status in ("ahead", "behind", "identical")
                    else catalog.Failure.MAIN_HISTORY_UNPROVEN
                )
                self.assertEqual(
                    expected,
                    publisher.RemotePublisher(REPOSITORY, entry(2), script.run).comparison(
                        older, newer
                    ),
                )
                script.consumed()


if __name__ == "__main__":
    unittest.main()
