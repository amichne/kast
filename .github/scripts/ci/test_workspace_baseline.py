"""Exercise the publication of workspace baselines against a local registry and a list of package versions."""

from __future__ import annotations

import base64
import contextlib
import gzip
import hashlib
import importlib.util
import io
import json
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import threading
import unittest
import zipfile
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import yaml

ROOT = Path(__file__).resolve().parents[3]
SPECIFICATION = importlib.util.spec_from_file_location("publication", ROOT / "config/workspace-baseline/publication.py")
assert SPECIFICATION and SPECIFICATION.loader
publication = importlib.util.module_from_spec(SPECIFICATION)
sys.modules["publication"] = publication
SPECIFICATION.loader.exec_module(publication)

Absent, Failure, Rejection = publication.Absent, publication.Failure, publication.Rejection
Moment, Visibility = publication.Moment, publication.Visibility
WORKFLOW = yaml.safe_load((ROOT / ".github/workflows/workspace-baseline.yml").read_text())
OLD, NEW, OTHER = "a" * 40, "b" * 40, "c" * 40
REPOSITORY = "Example/Library"
SOURCE = {publication.SOURCE: f"https://github.com/{REPOSITORY}"}
NOW = datetime(2027, 1, 31, tzinfo=UTC)
FACTS = {"default_branch": "trunk", "visibility": "public"}
INPUTS = {
    "GITHUB_REPOSITORY": REPOSITORY,
    "GITHUB_REF": "refs/heads/trunk",
    "GITHUB_EVENT_NAME": "push",
    "KAST_BUILD": "1.2.3",
    "BASELINE_HOMES": '["/root"]',
    "BASELINE_IMAGE": "",
    "BASELINE_DIRECTORY": ".",
    "BASELINE_PACKAGES": "",
    "BASELINE_PUBLIC": "true",
}


def digest(content: bytes) -> str:
    return "sha256:" + hashlib.sha256(content).hexdigest()


def members(*files: tuple[str, bytes]) -> bytes:
    raw = io.BytesIO()
    with tarfile.open(fileobj=raw, mode="w") as archive:
        for name, content in files:
            entry = tarfile.TarInfo(name)
            entry.size = len(content)
            archive.addfile(entry, io.BytesIO(content))
    return raw.getvalue()


def tag(letter: str) -> str:
    return letter * 40 + "-" + letter * 12


class Store:
    """The documents of one registry repository, by digest and by tag."""

    def __init__(self) -> None:
        self.documents: dict[str, bytes] = {}
        self.writes: list[str] = []
        self.status = 0
        self.missed = 0
        self.dropped = 0
        store = self

        class Handler(BaseHTTPRequestHandler):
            def answer(self, status: int, content: bytes = b"") -> None:
                self.send_response(status)
                self.send_header("Content-Length", str(len(content)))
                self.end_headers()
                self.wfile.write(content)

            def do_GET(self) -> None:
                if self.path.startswith("/token"):
                    self.answer(200, b'{"token":"fixture"}')
                    return
                reference = self.path.rsplit("/", 1)[1]
                if store.dropped:
                    # Close the connection without an answer.
                    store.dropped -= 1
                    self.close_connection = True
                elif store.missed:
                    store.missed -= 1
                    self.answer(404)
                elif store.status:
                    self.answer(store.status)
                elif reference in store.documents:
                    self.answer(200, store.documents[reference])
                else:
                    self.answer(404)

            def do_PUT(self) -> None:
                content = self.rfile.read(int(self.headers["Content-Length"]))
                store.writes.append(self.path.rsplit("/", 1)[1])
                store.documents[store.writes[-1]] = content
                store.put(content)
                self.answer(201)

            def log_message(self, format: str, *args: object) -> None:
                del format, args

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self) -> None:
        self.server.shutdown()
        self.server.server_close()

    def put(self, content: bytes) -> str:
        self.documents[digest(content)] = content
        return digest(content)

    def baseline(self, *revisions: str, source: dict[str, str] = SOURCE) -> str:
        manifests = []
        for number, revision in enumerate(revisions):
            config = self.put(json.dumps({"source": {"revision": revision}, "layout": number}).encode())
            manifest = self.put(
                json.dumps({"artifactType": publication.ARTIFACT, "config": {"digest": config}}).encode()
            )
            manifests.append({"digest": manifest, "annotations": {publication.ANNOTATION + "platform": "linux-x86_64"}})
        index = {"mediaType": publication.INDEX, "manifests": manifests, "annotations": source}
        return self.put(json.dumps(index).encode())

    def registry(self) -> object:
        return publication.Registry(
            f"http://127.0.0.1:{self.server.server_port}", "example/library", "user", "secret", "pull", (0, 0)
        )


class FakeGitHub:
    """OLD is on the branch before its head. OTHER left the branch when a person rewrote it. Others have no relation."""

    def __init__(
        self, *, versions: tuple[object, ...] = (), fixed: tuple[int, ...] = (), hidden: int = 0, head: str = NEW
    ) -> None:
        self.listed, self.fixed, self.hidden, self.head = list(versions), fixed, hidden, head
        self.deleted: list[int] = []

    def versions(self) -> list[object]:
        """The first `hidden` answers omit the first version."""
        self.hidden -= 1
        return self.listed[1:] if self.hidden >= 0 else list(self.listed)

    def delete(self, version: int) -> bool:
        if version in self.fixed:
            return False
        self.deleted.append(version)
        return True

    def relation(self, base: str, head: str) -> object:
        if "trunk" in (base, head):
            after = "identical" if self.head == NEW else "behind"
            before = "ahead" if self.head == NEW else "identical"
            return {OLD: before, NEW: after, OTHER: "diverged"}.get(base, Absent.ABSENT)
        known = {(OLD, NEW): "ahead", (NEW, OLD): "behind", (OTHER, NEW): "diverged", (NEW, OTHER): "diverged"}
        return known.get((base, head), Absent.ABSENT)


class SelectionTest(unittest.TestCase):
    def rejected(self, message: str, **inputs: str) -> None:
        with self.assertRaises(Rejection) as caught:
            publication.select({**INPUTS, **inputs}, FACTS)
        self.assertEqual(caught.exception.failure, Failure.INPUT_REJECTED)
        self.assertIn(message, str(caught.exception))

    def test_only_a_trusted_event_on_the_default_branch_publishes(self) -> None:
        for event, ref, expected in (
            ("push", "refs/heads/trunk", True),
            ("schedule", "refs/heads/trunk", True),
            ("workflow_dispatch", "refs/heads/trunk", True),
            ("workflow_run", "refs/heads/trunk", True),
            ("push", "refs/heads/main", False),
            ("push", "refs/tags/trunk", False),
            ("workflow_dispatch", "refs/heads/feature", False),
            ("pull_request", "refs/pull/1/merge", False),
            # These events run with the reference of the default branch, and anyone can cause them.
            ("pull_request_target", "refs/heads/trunk", False),
            ("issue_comment", "refs/heads/trunk", False),
        ):
            with self.subTest(event=event, ref=ref):
                chosen = publication.select({**INPUTS, "GITHUB_EVENT_NAME": event, "GITHUB_REF": ref}, FACTS)
                self.assertIs(chosen.publish, expected)

    def test_a_public_repository_publishes_only_with_its_consent(self) -> None:
        silent = {**INPUTS, "BASELINE_PUBLIC": "false"}
        for event in ("push", "pull_request"):
            with self.subTest(event=event), self.assertRaises(Rejection) as caught:
                publication.select({**silent, "GITHUB_EVENT_NAME": event}, FACTS)
            self.assertEqual(caught.exception.failure, Failure.PUBLIC_NOT_ALLOWED)
        for readers in ("private", "internal"):
            self.assertTrue(publication.select(silent, {**FACTS, "visibility": readers}).publish)
        # The workflow gives the value of the caller, and no consent when the caller is silent.
        self.assertIs(WORKFLOW[True]["workflow_call"]["inputs"]["public"]["default"], False)
        step = next(step for step in WORKFLOW["jobs"]["select"]["steps"] if step.get("id") == "select")
        self.assertEqual(step["env"]["BASELINE_PUBLIC"], "${{ inputs.public }}")

    def test_the_defaults_name_the_package_of_the_repository(self) -> None:
        chosen = publication.select({**INPUTS, "BASELINE_HOMES": '["/root", "/home/ubuntu"]'}, FACTS)
        self.assertEqual(chosen.image, "ghcr.io/example/library-kast-baseline")
        self.assertEqual(
            [(item.user, item.name) for item in chosen.layouts], [("root", "root"), ("ubuntu", "home-ubuntu")]
        )

    def test_a_home_selects_the_machine_that_produces_and_verifies_it(self) -> None:
        chosen = publication.select({**INPUTS, "BASELINE_HOMES": '["/root", "/Users/Shared/kast"]'}, FACTS)
        self.assertEqual(
            [(item.name, item.runner) for item in chosen.layouts],
            [("root", "ubuntu-24.04"), ("Users-Shared-kast", "macos-15")],
        )
        for job in ("produce", "verify"):
            self.assertEqual(WORKFLOW["jobs"][job]["runs-on"], "${{ matrix.layout.runner }}")

    def test_the_matrix_has_each_field_that_the_jobs_read(self) -> None:
        """GitHub gives an empty text for a field that the matrix lacks."""
        read = set(re.findall(r"matrix\.layout\.(\w+)", json.dumps(WORKFLOW)))
        given = json.loads(publication.rows(publication.selected({"BASELINE_HOMES": '["/Users/Shared/kast"]'})))
        self.assertEqual((read, given[0]["runner"]), (set(given[0]), "macos-15"))

    def test_a_mac_home_belongs_to_no_user_and_has_no_ubuntu_packages(self) -> None:
        for home in ("/Users/dana", "/Users/Shared", "/Users/Shared/../dana", "/Users/Shared/a/b"):
            self.rejected("homes", BASELINE_HOMES=json.dumps([home]))
        self.rejected("packages", BASELINE_HOMES='["/Users/Shared/kast"]', BASELINE_PACKAGES="openjdk-17-jdk-headless")

    def test_an_unfit_input_is_named(self) -> None:
        for homes in ("", "[]", '"/root"', "[1]", '["/home/../etc"]', '["/home/a b"]', '["/root","/root"]'):
            self.rejected("homes", BASELINE_HOMES=homes)
        for image in (
            "docker.io/example/x",
            "ghcr.io/other/x",
            "ghcr.io/example/X",
            "ghcr.io/example/x:tag",
            "ghcr.io/example/",
        ):
            self.rejected("image", BASELINE_IMAGE=image)
        for build in ("", "latest", "1.2", "abc1234", "1.2.3; id"):
            self.rejected("kast", KAST_BUILD=build)
        for directory in ("", "/etc", "../x", "a/../b", "a b"):
            self.rejected("directory", BASELINE_DIRECTORY=directory)
        self.rejected("packages", BASELINE_PACKAGES="openjdk-17-jdk-headless -oDebug")

    def test_two_gradle_roots_never_share_a_package_or_an_artifact(self) -> None:
        self.rejected("image", BASELINE_DIRECTORY="tools")
        roots = ((".", ""), ("tools", "ghcr.io/example/tools"), ("build", "ghcr.io/example/build"))
        chosen = [
            publication.select({**INPUTS, "BASELINE_DIRECTORY": path, "BASELINE_IMAGE": image}, FACTS)
            for path, image in roots
        ]
        self.assertEqual(len({item.key for item in chosen}), 3)

    def test_two_calls_in_one_run_never_take_the_layouts_of_each_other(self) -> None:
        calls = ({}, {"BASELINE_HOMES": '["/home/ubuntu"]'}, {"KAST_BUILD": "1.2.4"})
        self.assertEqual(len({publication.select({**INPUTS, **call}, FACTS).key for call in calls}), 3)

    def test_a_policy_that_proves_nothing_is_rejected(self) -> None:
        readiness = {"name": "charge", "file": "a.kt"}
        publication.policy(json.dumps({"prepare": ["compileKotlin"], "readiness": readiness}).encode())
        for fields in (
            {},
            {"prepare": ["compileKotlin"]},
            {"prepare": [], "readiness": readiness},
            {"prepare": [""], "readiness": readiness},
            {"prepare": ["compileKotlin"], "readiness": {"name": "", "file": ""}},
        ):
            with self.subTest(fields=fields), self.assertRaises(Rejection) as caught:
                publication.policy(json.dumps(fields).encode())
            self.assertEqual(caught.exception.failure, Failure.POLICY_INCOMPLETE)

    def test_only_a_portable_model_keeps_the_planted_secret_out_of_its_inputs(self) -> None:
        policy = {"prepare": ["compileKotlin"], "readiness": {"name": "charge", "file": "a.kt"}}
        inputs = {"gradle.properties", "init.d/planted.gradle"}
        for fields, expected in (({}, inputs), ({"gradleModel": False}, inputs), ({"gradleModel": True}, set())):
            with self.subTest(fields=fields), tempfile.TemporaryDirectory() as directory:
                home, checkout = Path(directory, "home"), Path(directory, "checkout")
                subprocess.run(["git", "init", "--quiet", checkout], check=True)
                model = publication.policy(json.dumps(policy | fields).encode())
                subprocess.run(
                    [ROOT / "config/workspace-baseline/plant", "kast-planted-1234", checkout, model],
                    check=True,
                    env=os.environ | {"HOME": str(home)},
                )
                found = {
                    str(file.relative_to(directory))
                    for file in Path(directory).rglob("*")
                    if file.is_file() and "kast-planted-1234" in file.read_text(errors="replace")
                }
                gradle = "home/.local/share/kast-workspaces/shared/gradle"
                self.assertEqual(
                    {f"{gradle}/{name}" for name in expected | {"planted.txt", "enterprise/keys.properties"}},
                    {name for name in found if name.startswith(gradle)},
                )
                elsewhere = {f"home/.gradle/{name}" for name in inputs} | {
                    "checkout/.git/config",
                    "home/.claude/planted.json",
                    "home/.codex/planted.json",
                    "home/.config/gh/planted.yml",
                    "home/.docker/planted.json",
                    "home/.git-credentials",
                    "home/.m2/settings.xml",
                    "home/.ssh/id_planted",
                }
                self.assertEqual(elsewhere, {name for name in found if not name.startswith(gradle)})

    def test_an_unreadable_repository_does_not_count_as_public(self) -> None:
        with self.assertRaises(Rejection):
            publication.select(INPUTS, {"default_branch": "trunk"})


ROOT_STORE = "/root/.local/share/kast-workspaces"
UBUNTU_STORE = "/home/ubuntu/.local/share/kast-workspaces"
MAC_STORE = "/Users/Shared/kast/.local/share/kast-workspaces"


class LayoutTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast baseline ")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def layout(
        self, name: str, revision: str, store: str, layer: bytes = b"layer", platform: str = "linux-x86_64"
    ) -> Path:
        blobs = self.root / "in" / name / "blobs/sha256"
        blobs.mkdir(parents=True)

        def put(content: bytes) -> str:
            (blobs / digest(content)[7:]).write_bytes(content)
            return digest(content)

        config = put(json.dumps({"source": {"revision": revision}, "store": store}).encode())
        manifest = put(json.dumps({"config": {"digest": config}, "layers": [{"digest": put(layer)}]}).encode())
        annotations = {
            publication.ANNOTATION + "platform": platform,
            publication.ANNOTATION + "store-root": store,
        }
        entry = {"mediaType": publication.MANIFEST, "digest": manifest, "size": 1, "annotations": annotations}
        (blobs.parents[1] / "index.json").write_text(json.dumps({"manifests": [entry]}))
        (blobs.parents[1] / "oci-layout").write_text('{"imageLayoutVersion":"1.0.0"}')
        return blobs.parents[1]

    def merge(self, layouts: list[Path], target: str, *homes: str) -> str:
        chosen = publication.selected({"BASELINE_HOMES": json.dumps(homes or ["/root"])})
        return publication.merge(layouts, self.root / target, NEW, chosen, REPOSITORY)

    def refused(self, failure: object, layouts: list[Path], target: str, *homes: str) -> None:
        with self.assertRaises(Rejection) as caught:
            self.merge(layouts, target, *homes)
        self.assertEqual(caught.exception.failure, failure)

    def test_the_joined_layout_does_not_depend_on_the_order(self) -> None:
        layouts = [self.layout("one", NEW, ROOT_STORE), self.layout("two", NEW, UBUNTU_STORE)]
        joined = self.merge(layouts, "out", "/root", "/home/ubuntu")
        self.assertEqual(joined, self.merge(layouts[::-1], "again", "/home/ubuntu", "/root"))
        index = publication.blob(self.root / "out", joined)
        self.assertEqual(len(publication.children(index)), 2)
        self.assertTrue(publication.is_baseline(index, REPOSITORY))
        self.assertFalse(publication.is_baseline(index, "Example/Other"))
        for child in publication.children(index):
            config = publication.config_digest(publication.blob(self.root / "out", child))
            self.assertEqual(publication.source_revision(publication.blob(self.root / "out", config)), NEW)

    def test_the_result_holds_exactly_the_layouts_that_the_verification_covers(self) -> None:
        root, ubuntu = self.layout("root", NEW, ROOT_STORE), self.layout("ubuntu", NEW, UBUNTU_STORE)
        self.refused(Failure.LAYOUT_INVALID, [root, ubuntu], "more", "/root")
        self.refused(Failure.LAYOUT_INVALID, [root], "less", "/root", "/home/ubuntu")
        self.refused(Failure.LAYOUT_INVALID, [], "none", "/root")
        self.refused(Failure.LAYOUT_INVALID, [ubuntu], "other", "/root")
        self.refused(Failure.LAYOUT_INVALID, [root, self.layout("twin", NEW, ROOT_STORE, b"x")], "twice", "/root")
        self.refused(Failure.REVISION_MISMATCH, [self.layout("old", OLD, ROOT_STORE)], "old", "/root")
        # The build of one home can write a second entry into its own layout.
        index = json.loads((root / "index.json").read_text())
        for file in (ubuntu / "blobs/sha256").iterdir():
            (root / "blobs/sha256" / file.name).write_bytes(file.read_bytes())
        index["manifests"] += json.loads((ubuntu / "index.json").read_text())["manifests"]
        (root / "index.json").write_text(json.dumps(index))
        self.refused(Failure.LAYOUT_INVALID, [root], "hidden", "/root")

    def test_a_mac_home_takes_only_a_layout_of_a_mac(self) -> None:
        root = self.layout("root", NEW, ROOT_STORE)
        mac = self.layout("mac", NEW, MAC_STORE, platform="macos-aarch64")
        self.merge([root, mac], "out", "/root", "/Users/Shared/kast")
        linux = self.layout("linux", NEW, MAC_STORE)
        self.refused(Failure.LAYOUT_INVALID, [root, linux], "wrong", "/root", "/Users/Shared/kast")

    def test_a_layout_holds_only_its_own_regular_files(self) -> None:
        def link(path: Path) -> None:
            path.symlink_to("/proc/self/environ")

        def replace(path: Path) -> None:
            path.unlink()
            link(path)

        def move(path: Path) -> None:
            path.rename(self.root / "moved")
            path.symlink_to(self.root / "moved", target_is_directory=True)

        cases = (
            ("extra", "environ", link),
            ("blob", "blobs/sha256/" + "0" * 64, link),
            ("beside", "blobs/environ", link),
            ("index", "index.json", replace),
            ("directory", "blobs", move),
            ("name", "blobs/sha256/note", lambda path: path.write_text("")),
            ("inner", "blobs/sha256/sha256", lambda path: path.mkdir()),
        )
        for name, path, change in cases:
            layout = self.layout(name, NEW, ROOT_STORE)
            change(layout / path)
            with self.subTest(name=name), self.assertRaises(Rejection) as caught:
                publication.scan(layout, "kast-planted-1234")
            self.assertEqual(caught.exception.failure, Failure.LAYOUT_INVALID)
            self.refused(Failure.LAYOUT_INVALID, [layout], f"out-{name}")

    def test_a_changed_blob_is_rejected(self) -> None:
        changed = self.layout("changed", NEW, ROOT_STORE)
        (changed / "blobs/sha256" / digest(b"layer")[7:]).write_bytes(b"other")
        self.refused(Failure.DIGEST_MISMATCH, [changed], "out")

    def test_a_secret_is_found_in_each_place_that_a_build_can_write(self) -> None:
        secret = "kast-planted-1234"

        def tar(name: str, content: bytes, link: str = "", kind: bytes = tarfile.REGTYPE) -> bytes:
            raw = io.BytesIO()
            with tarfile.open(fileobj=raw, mode="w", format=tarfile.PAX_FORMAT) as archive:
                entry = tarfile.TarInfo(name)
                entry.size, entry.linkname, entry.type = len(content), link, kind
                archive.addfile(entry, io.BytesIO(content))
            return gzip.compress(raw.getvalue())

        def archived(content: bytes, name: str = "index/records") -> bytes:
            raw = io.BytesIO()
            with zipfile.ZipFile(raw, "w", zipfile.ZIP_DEFLATED) as archive:
                archive.writestr(name, content)
            return raw.getvalue()

        # The secret crosses the boundary between two reads.
        split = b"x" * ((1 << 20) - 512 - 5) + secret.encode() + b"x" * 600
        entry = f"caches/build-cache-1/{'0a' * 16}"
        broken = b"PK\x03\x04 is no archive"
        clean = self.layout("clean", NEW, "/root/store", tar("caches/a.jar", archived(archived(b"library"))))
        self.assertGreaterEqual(publication.scan(clean, secret).files, 8)
        odd = self.layout("odd", NEW, "/root/store", tar("caches/a.jar", broken))
        self.assertEqual(publication.scan(odd, secret).unread, 1)
        for number, layer in enumerate(
            (
                tar("gradle.properties", split),
                tar(f"caches/{secret}", b""),
                tar(f"caches/{secret}", b"", kind=tarfile.DIRTYPE),
                tar("caches/link", b"", link=f"../{secret}", kind=tarfile.SYMTYPE),
                tar(entry, tar("tree-main/Generated.kt", split)),
                tar(entry, tar("tree-main/a.jar", archived(archived(split)))),
                tar("caches/transforms/a.jar", archived(split)),
                tar("caches/transforms/a.jar", archived(b"", name=f"{secret}.class")),
                tar("caches/transforms/a.jar", broken + secret.encode()),
                tar("caches/note.gz", gzip.compress(split)),
                *(tar("config.json", base64.b64encode(user + secret.encode() + b"!")) for user in (b"", b"a", b"ab:")),
                archived(split),
                secret.encode(),
            )
        ):
            with self.subTest(number=number), self.assertRaises(Rejection) as caught:
                publication.scan(self.layout(f"leak{number}", NEW, "/root/store", layer), secret)
            self.assertEqual(caught.exception.failure, Failure.SECRET_FOUND)
        annotated = self.layout("annotated", NEW, "/root/store")
        index = json.loads((annotated / "index.json").read_text())
        index["manifests"][0]["annotations"]["note"] = secret
        (annotated / "index.json").write_text(json.dumps(index))
        with self.assertRaises(Rejection) as caught:
            publication.scan(annotated, secret)
        self.assertEqual(caught.exception.failure, Failure.SECRET_FOUND)

    def test_a_damaged_part_does_not_hide_the_parts_after_it(self) -> None:
        secret = "kast-planted-1234"

        def layer(name: str, content: bytes) -> bytes:
            return gzip.compress(members((name, content)))

        def jar(first: int, change: Callable[[bytearray], None], name: str = "b.class") -> bytes:
            """Two entries. The change damages the first one."""
            raw = io.BytesIO()
            with zipfile.ZipFile(raw, "w") as archive:
                archive.writestr("a.class", b"library", compress_type=first)
                archive.writestr(name, secret, compress_type=zipfile.ZIP_DEFLATED)
            content = bytearray(raw.getvalue())
            change(content)
            return bytes(content)

        def encrypt(content: bytearray) -> None:
            content[6] |= 1
            content[content.index(b"PK\x01\x02") + 8] |= 1

        def spoil(content: bytearray) -> None:
            content[content.index(b"library")] ^= 1

        def method(content: bytearray) -> None:
            content[8] = content[content.index(b"PK\x01\x02") + 10] = 9

        def lose(content: bytearray) -> None:
            del content[content.index(b"library")]

        packed = gzip.compress(b"x" * 600 + secret.encode() * 40)
        cases = {
            "encrypted": jar(zipfile.ZIP_STORED, encrypt),
            "checksum": jar(zipfile.ZIP_STORED, spoil),
            "method": jar(zipfile.ZIP_STORED, method),
            "lost byte": jar(zipfile.ZIP_STORED, lose),
            "bzip2": jar(zipfile.ZIP_BZIP2, lambda content: None),
            "download": jar(zipfile.ZIP_STORED, lambda content: None, name="wrapper/dists/b.class"),
            "text after gzip": packed + b"junk",
            "cut gzip": packed[:-4],
        }
        for name, content in cases.items():
            with self.subTest(name=name), self.assertRaises(Rejection) as caught:
                publication.scan(self.layout(name, NEW, "/root/store", layer("caches/a.jar", content)), secret)
            self.assertEqual(caught.exception.failure, Failure.SECRET_FOUND)
        unnamed = jar(zipfile.ZIP_STORED, encrypt).replace(secret.encode(), b"").replace(b"a.class", b"\xff.class")
        unnamed = bytearray(unnamed)
        unnamed[7] |= 8
        unnamed[unnamed.index(b"PK\x01\x02") + 9] |= 8
        result = publication.scan(self.layout("name", NEW, "/root/store", layer("a.jar", bytes(unnamed))), "other-5678")
        self.assertEqual(result.unread, 1)

    def test_a_damaged_layer_is_not_a_clean_one(self) -> None:
        whole = members(("a", b"first"), ("b", b"second"))
        header = bytearray(whole)
        header[1024 + 148] ^= 1
        for name, layer in {
            "compression": gzip.compress(whole)[:-12],
            "second member": gzip.compress(whole[:1024]),
            "second header": gzip.compress(bytes(header)),
            "without compression": bytes(header),
        }.items():
            with self.subTest(name=name), self.assertRaises(Rejection) as caught:
                publication.scan(self.layout(name, NEW, "/root/store", layer), "kast-planted-1234")
            self.assertEqual(caught.exception.failure, Failure.LAYOUT_INVALID)

    def test_a_zip_file_near_the_end_of_a_layer_does_not_hide_the_layer(self) -> None:
        secret = "kast-planted-1234"
        inner = io.BytesIO()
        with zipfile.ZipFile(inner, "w") as archive:
            archive.writestr("a.class", b"library")
        # A compressor stores bytes that it cannot compress, so the end record of the ZIP file stays visible.
        layer = gzip.compress(members(("gradle.properties", secret.encode()), ("caches/a.jar", inner.getvalue())), 0)
        path = self.layout("stored", NEW, "/root/store", layer)
        self.assertTrue(zipfile.is_zipfile(path / "blobs/sha256" / digest(layer)[7:]))
        with self.assertRaises(Rejection) as caught:
            publication.scan(path, secret)
        self.assertEqual(caught.exception.failure, Failure.SECRET_FOUND)


class PromotionTest(unittest.TestCase):
    def setUp(self) -> None:
        self.store = Store()
        self.addCleanup(self.store.close)
        self.registry = self.store.registry()

    def promote(self, baseline: str, revision: str, **state: object) -> object:
        return publication.promote(self.registry, FakeGitHub(**state), baseline, revision, "trunk")

    def holds(self, tag: str) -> str | None:
        return digest(self.store.documents[tag]) if tag in self.store.documents else None

    def test_the_first_and_the_next_verified_baseline_become_the_channel(self) -> None:
        first, second = self.store.baseline(OLD, OLD), self.store.baseline(NEW)
        self.assertEqual(self.promote(first, OLD), "PROMOTED")
        self.assertEqual(self.promote(second, NEW), "PROMOTED")
        tags = [f"{OLD}-{first[7:19]}", "latest", f"{NEW}-{second[7:19]}", "latest"]
        self.assertEqual(self.store.writes, tags)
        self.assertEqual([self.holds(tag) for tag in tags], [first, second, second, second])

    def test_a_late_run_of_an_older_commit_changes_no_tag(self) -> None:
        newest = self.store.baseline(NEW)
        self.promote(newest, NEW)
        self.store.writes.clear()
        self.assertEqual(self.promote(self.store.baseline(OLD), OLD), "SUPERSEDED")
        self.assertEqual((self.holds("latest"), self.store.writes), (newest, []))

    def test_a_wrong_answer_that_latest_is_absent_does_not_move_it_back(self) -> None:
        newest = self.store.baseline(NEW)
        self.promote(newest, NEW)
        older = self.store.baseline(OLD)
        read = self.registry.manifest

        def forgetful(reference: str) -> object:
            self.store.missed = 2 if reference == "latest" else 0
            return read(reference)

        self.registry.manifest = forgetful
        self.assertEqual(self.promote(older, OLD), "SUPERSEDED")
        self.assertEqual(self.holds("latest"), newest)

    def test_a_channel_that_github_lists_is_not_absent(self) -> None:
        older = self.store.baseline(OLD)
        listed = publication.Version(1, "sha256:" + "0" * 64, NOW, (tag("1"), "latest"))
        with self.assertRaises(Rejection) as caught:
            self.promote(older, OLD, versions=(listed,))
        self.assertEqual((caught.exception.failure, self.store.writes), (Failure.REGISTRY_FAILED, []))

    def test_a_commit_after_a_rewritten_branch_becomes_the_channel(self) -> None:
        self.store.documents["latest"] = self.store.documents[self.store.baseline(OTHER)]
        newest = self.store.baseline(NEW)
        self.assertEqual(self.promote(newest, NEW), "PROMOTED")
        # A repeated run of the commit that left the branch does not take the channel back.
        self.assertEqual(self.promote(self.store.baseline(OTHER, OTHER), OTHER), "SUPERSEDED")
        self.assertEqual(self.holds("latest"), newest)

    def test_a_channel_with_an_unknown_commit_does_not_move(self) -> None:
        held = self.store.baseline("d" * 40)
        self.store.documents["latest"] = self.store.documents[held]
        with self.assertRaises(Rejection) as caught:
            self.promote(self.store.baseline(NEW), NEW)
        self.assertEqual((caught.exception.failure, self.holds("latest")), (Failure.HISTORY_MISSING, held))

    def test_a_commit_that_left_the_branch_gives_the_channel_back(self) -> None:
        dropped, back = self.store.baseline(NEW), self.store.baseline(OLD)
        self.promote(dropped, NEW)
        self.assertEqual(self.promote(back, OLD, head=OLD), "PROMOTED")
        self.assertEqual(self.promote(dropped, NEW, head=OLD), "SUPERSEDED")
        self.assertEqual(self.holds("latest"), back)

    def test_a_lost_connection_is_tried_again(self) -> None:
        self.store.dropped = 2
        self.assertEqual(self.promote(self.store.baseline(NEW), NEW), "PROMOTED")
        self.store.dropped = 3
        with self.assertRaises(Rejection) as caught:
            self.registry.manifest("latest")
        self.assertEqual(caught.exception.failure, Failure.REGISTRY_FAILED)

    def test_a_rejected_promotion_leaves_the_last_good_baseline(self) -> None:
        good = self.store.baseline(OLD)
        self.promote(good, OLD)
        self.store.writes.clear()
        mixed = self.store.baseline(NEW, OLD)
        cases = (
            (Failure.BASELINE_MISSING, "sha256:" + "0" * 64, NEW),
            (Failure.REVISION_MISMATCH, self.store.baseline(OTHER), NEW),
            (Failure.LAYOUT_INVALID, mixed, NEW),
            (Failure.HISTORY_MISSING, self.store.baseline("d" * 40), "d" * 40),
        )
        for failure, baseline, revision in cases:
            with self.subTest(failure=failure), self.assertRaises(Rejection) as caught:
                self.promote(baseline, revision)
            self.assertEqual(caught.exception.failure, failure)
        self.assertEqual((self.holds("latest"), self.store.writes), (good, []))

    def test_changed_bytes_and_a_refusal_are_not_an_absent_baseline(self) -> None:
        baseline = self.store.baseline(NEW)
        self.store.documents[baseline] = b"{}"
        with self.assertRaises(Rejection) as caught:
            self.promote(baseline, NEW)
        self.assertEqual(caught.exception.failure, Failure.DIGEST_MISMATCH)
        self.store.status = 403
        with self.assertRaises(Rejection) as caught:
            self.promote(baseline, NEW)
        self.assertEqual(caught.exception.failure, Failure.REGISTRY_FAILED)
        self.assertEqual(self.store.writes, [])

    def test_a_package_never_has_more_readers_than_its_repository(self) -> None:
        for repository in Visibility:
            for seen in Visibility:
                with self.subTest(repository=repository, seen=seen):
                    if list(Visibility).index(seen) <= list(Visibility).index(repository):
                        publication.admit(seen, repository, Moment.AFTER_PUSH)
                    else:
                        with self.assertRaises(Rejection) as caught:
                            publication.admit(seen, repository, Moment.BEFORE_PUSH)
                        self.assertEqual(caught.exception.failure, Failure.PACKAGE_TOO_VISIBLE)

    def test_a_package_can_be_absent_only_before_the_push(self) -> None:
        publication.admit(Absent.ABSENT, Visibility.PRIVATE, Moment.BEFORE_PUSH)
        with self.assertRaises(Rejection):
            publication.admit(Absent.ABSENT, Visibility.PRIVATE, Moment.AFTER_PUSH)


class RetentionTest(unittest.TestCase):
    def setUp(self) -> None:
        self.store = Store()
        self.addCleanup(self.store.close)
        self.versions: list[object] = []

    def add(self, revision: str, days: float, *tags: str) -> str:
        """List a baseline of two layouts as the registry does: the index, and each manifest without a tag."""
        baseline = self.store.baseline(revision, revision)
        created = NOW - timedelta(days=days)
        for entry in (baseline, *publication.children(self.store.documents[baseline])):
            number = len(self.versions)
            self.versions.append(publication.Version(number, entry, created, tags if entry == baseline else ()))
        return baseline

    def prune(self, *pins: str, count: int = 1, **state: object) -> tuple[object, set[str]]:
        github = FakeGitHub(versions=tuple(self.versions), **state)
        result = publication.prune(self.store.registry(), github, REPOSITORY, frozenset(pins), count, NOW)
        names = {version.id: version.digest for version in self.versions}
        return result, {names[number] for number in names} - {names[number] for number in github.deleted}

    def complete(self, *baselines: str) -> set[str]:
        return {entry for name in baselines for entry in (name, *publication.children(self.store.documents[name]))}

    def test_each_reason_keeps_a_complete_baseline(self) -> None:
        pinned = self.add("1" * 40, 90, tag("1"))
        self.add("2" * 40, 80, tag("2"))
        failed = self.add("3" * 40, 70)
        manual = self.add("4" * 40, 60, "keep-for-release")
        channel = self.add("5" * 40, 50, tag("5"), "latest")
        newest = self.add("6" * 40, 40, tag("6"))
        running = self.add("7" * 40, 0.1)
        result, left = self.prune(pinned)
        self.assertEqual(left, self.complete(pinned, manual, channel, newest, running))
        self.assertNotIn(failed, left)
        self.assertEqual(result, publication.Pruned(deleted=6, failed=0, foreign=0))

    def test_a_baseline_that_github_does_not_delete_stays_complete(self) -> None:
        stuck = self.add("1" * 40, 90, tag("1"))
        self.add("2" * 40, 80, tag("2"))
        channel = self.add("3" * 40, 1.5, tag("3"), "latest")
        result, left = self.prune(fixed=(0,))
        self.assertEqual(result, publication.Pruned(deleted=3, failed=1, foreign=0))
        self.assertEqual(left, self.complete(stuck, channel))

    def test_an_index_that_github_does_not_delete_keeps_a_baseline_that_it_names(self) -> None:
        inner = self.add("1" * 40, 90, tag("1"))
        newest = self.add("2" * 40, 80, tag("2"))
        entry = {"digest": inner, "annotations": {publication.ANNOTATION + "platform": "linux/amd64"}}
        content = {"mediaType": publication.INDEX, "manifests": [entry], "annotations": SOURCE}
        outer = self.store.put(json.dumps(content).encode())
        number = len(self.versions)
        self.versions.append(publication.Version(number, outer, NOW - timedelta(days=99), ()))
        result, left = self.prune(fixed=(number,))
        self.assertEqual(result, publication.Pruned(deleted=0, failed=1, foreign=0))
        self.assertEqual(left, {outer} | self.complete(inner, newest))
        self.assertEqual(self.prune()[1], self.complete(newest))

    def test_a_tag_that_github_does_not_list_yet_keeps_its_baseline(self) -> None:
        late = self.add("1" * 40, 3)
        self.store.documents["latest"] = self.store.documents[late]
        newest = self.add("2" * 40, 2, tag("2"))
        self.assertEqual(self.prune("latest")[1], self.complete(late, newest))

    def test_a_pin_that_github_does_not_list_keeps_its_manifests(self) -> None:
        pinned = self.add("1" * 40, 90, tag("1"))
        newest = self.add("2" * 40, 2, tag("2"))
        del self.versions[0]
        _, left = self.prune(pinned)
        self.assertEqual(left | {pinned}, self.complete(pinned, newest))

    def test_a_list_that_changes_is_read_again(self) -> None:
        # Without the first version in the list, its manifests seem to belong to nothing.
        newest = self.add("1" * 40, 2, tag("1"))
        self.assertEqual(self.prune(hidden=1)[1], self.complete(newest))

    def test_a_pin_by_tag_keeps_its_baseline(self) -> None:
        pinned = self.add("1" * 40, 90, tag("1"))
        self.store.documents[tag("1")] = self.store.documents[pinned]
        self.add("2" * 40, 80, tag("2"))
        newest = self.add("3" * 40, 70, tag("3"))
        self.assertEqual(self.prune(tag("1"))[1], self.complete(pinned, newest))

    def test_a_pin_that_nothing_has_does_not_stop_retention(self) -> None:
        self.add("1" * 40, 90, tag("1"))
        newest = self.add("2" * 40, 80, tag("2"))
        self.assertEqual(self.prune("latest", "gone", "sha256:" + "0" * 64)[1], self.complete(newest))

    def test_each_verified_digest_of_one_commit_counts(self) -> None:
        kept = [self.add("1" * 40, 10 + age, f"{'1' * 40}-{age:012}") for age in range(3)]
        _, left = self.prune(count=2)
        self.assertEqual(left, self.complete(*kept[:2]))

    def test_a_version_of_another_kind_in_the_package_stays(self) -> None:
        self.add("1" * 40, 90, tag("1"))
        self.add("2" * 40, 80, tag("2"))
        image = self.store.put(json.dumps({"config": {"digest": digest(b"image")}}).encode())
        index = self.store.put(json.dumps({"mediaType": publication.INDEX, "manifests": [{"digest": image}]}).encode())
        for foreign in (image, index):
            self.versions.append(publication.Version(len(self.versions), foreign, NOW - timedelta(days=99), ()))
        result, left = self.prune()
        self.assertEqual(result, publication.Pruned(deleted=3, failed=0, foreign=2))
        self.assertLessEqual({image, index}, left)

    def test_the_baselines_of_another_repository_stay(self) -> None:
        theirs = self.store.baseline(OTHER, source={publication.SOURCE: "https://github.com/Example/Other"})
        for entry in (theirs, *publication.children(self.store.documents[theirs])):
            self.versions.append(publication.Version(len(self.versions), entry, NOW - timedelta(days=99), ()))
        self.add("1" * 40, 90, tag("1"))
        newest = self.add("2" * 40, 80, tag("2"))
        self.assertEqual(self.prune()[1], self.complete(theirs, newest))

    def test_a_version_that_the_registry_does_not_show_stops_each_deletion(self) -> None:
        theirs = self.store.baseline(OTHER, source={publication.SOURCE: "https://github.com/Example/Other"})
        for entry in (theirs, *publication.children(self.store.documents[theirs])):
            self.versions.append(publication.Version(len(self.versions), entry, NOW - timedelta(days=99), ()))
        self.add("1" * 40, 90, tag("1"))
        self.add("2" * 40, 80, tag("2"))
        document = self.store.documents.pop(theirs)
        everything = {version.digest for version in self.versions}
        with contextlib.redirect_stdout(io.StringIO()) as shown:
            self.assertEqual(self.prune()[1], everything)
        self.assertRegex(shown.getvalue(), f"::warning::NOTHING_DELETED: .*{theirs}")
        self.store.documents[theirs] = document
        self.assertLessEqual(self.complete(theirs), self.prune()[1])

    def test_a_foreign_index_keeps_the_manifests_that_it_names(self) -> None:
        old = self.add("1" * 40, 90, tag("1"))
        newest = self.add("2" * 40, 80, tag("2"))
        used, _ = publication.children(self.store.documents[old])
        index = self.store.put(json.dumps({"mediaType": publication.INDEX, "manifests": [{"digest": used}]}).encode())
        self.versions.append(publication.Version(len(self.versions), index, NOW - timedelta(days=99), ()))
        self.assertEqual(self.prune()[1], {index, used} | self.complete(newest))

    def test_a_foreign_index_keeps_a_complete_baseline_that_it_names(self) -> None:
        for tags in ((), ("keep-for-release",)):
            with self.subTest(tags=tags):
                self.setUp()
                used = self.add("1" * 40, 90, tag("1"))
                self.add("2" * 40, 80, tag("2"))
                newest = self.add("3" * 40, 70, tag("3"))
                entry = {"mediaType": publication.INDEX, "digest": used}
                index = self.store.put(json.dumps({"mediaType": publication.INDEX, "manifests": [entry]}).encode())
                self.versions.append(publication.Version(len(self.versions), index, NOW - timedelta(days=99), tags))
                self.assertEqual(self.prune()[1], {index} | self.complete(used, newest))
                # The list of GitHub can lack the baseline, and the registry still has it.
                self.versions = [version for version in self.versions if version.digest != used]
                self.assertEqual(self.prune()[1] | {used}, {index} | self.complete(used, newest))

    def test_an_image_index_with_the_source_of_this_repository_stays(self) -> None:
        newest = self.add("1" * 40, 90, tag("1"))
        image = self.store.put(json.dumps({"config": {"digest": digest(b"image")}}).encode())
        content = {"mediaType": publication.INDEX, "manifests": [{"digest": image}], "annotations": SOURCE}
        index = self.store.put(json.dumps(content).encode())
        for foreign in (image, index):
            self.versions.append(publication.Version(len(self.versions), foreign, NOW - timedelta(days=99), ()))
        self.assertEqual(self.prune()[1], {image, index} | self.complete(newest))

    def test_a_registry_that_does_not_answer_deletes_nothing(self) -> None:
        self.add("1" * 40, 90, tag("1"))
        self.add("2" * 40, 80, tag("2"))
        self.store.status = 403
        github = FakeGitHub(versions=tuple(self.versions))
        with self.assertRaises(Rejection):
            publication.prune(self.store.registry(), github, REPOSITORY, frozenset(), 1, NOW)
        self.assertEqual(github.deleted, [])

    def test_a_kept_version_that_the_registry_does_not_show_deletes_nothing(self) -> None:
        self.add("1" * 40, 90, tag("1"))
        channel = self.add("2" * 40, 80, tag("2"), "latest")
        del self.store.documents[channel]
        github = FakeGitHub(versions=tuple(self.versions))
        with self.assertRaises(Rejection) as caught:
            publication.prune(self.store.registry(), github, REPOSITORY, frozenset(), 1, NOW)
        self.assertEqual((caught.exception.failure, github.deleted), (Failure.BASELINE_MISSING, []))


class PinTest(unittest.TestCase):
    IMAGE = "ghcr.io/example/library-kast-baseline"
    DIGESTS = tuple("sha256:" + letter * 64 for letter in "0123456")

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast baseline pins ")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.git("init", "-q", "-b", "trunk")

    def git(self, *arguments: str) -> None:
        identity = ("-c", "user.name=Test", "-c", "user.email=test@example.org", "-c", "commit.gpgsign=false")
        subprocess.run(["git", "-C", str(self.root), *identity, *arguments], check=True, capture_output=True)

    def pin(self, reference: str, file: str = "kast-baseline.json") -> None:
        (self.root / file).parent.mkdir(exist_ok=True)
        (self.root / file).write_text(json.dumps({"baseline": reference}))
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "pin")

    def pins(self, count: int, *branches: str) -> frozenset[str]:
        for branch in ("trunk", *branches):
            self.git("update-ref", f"refs/remotes/origin/{branch}", branch)
        return publication.pins(self.root, self.IMAGE, "trunk", count)

    def test_the_pins_of_each_branch_and_the_last_pins_of_the_default_branch_count(self) -> None:
        first, second, third, proposed, foreign = self.DIGESTS[:5]
        for reference in (first, second, third):
            self.pin(f"{self.IMAGE}@{reference}")
        self.git("switch", "-q", "-c", "next")
        self.pin(f"{self.IMAGE}:latest@{proposed}", "tools/kast-baseline.json")
        self.git("switch", "-q", "-c", "other")
        self.pin(f"{self.IMAGE}-tools@{foreign}")
        self.assertEqual(self.pins(1, "next", "other"), {second, third, proposed})
        self.assertEqual(self.pins(2, "next", "other"), {first, second, third, proposed})

    def test_an_attribute_that_hides_a_difference_does_not_hide_a_pin(self) -> None:
        first, second = self.DIGESTS[:2]
        (self.root / ".gitattributes").write_text("*.json binary\n")
        self.pin(f"{self.IMAGE}@{first}")
        self.pin(f"{self.IMAGE}@{second}")
        self.assertEqual(self.pins(1), {first, second})

    def test_the_pins_within_a_merged_branch_do_not_count_as_earlier_pins(self) -> None:
        before, *within, last = self.DIGESTS
        self.pin(f"{self.IMAGE}@{before}")
        self.git("switch", "-q", "-c", "long")
        for reference in (*within, last):
            self.pin(f"{self.IMAGE}@{reference}")
        self.git("switch", "-q", "trunk")
        self.git("merge", "-q", "--no-ff", "-m", "merge", "long")
        self.assertEqual(self.pins(1), {before, last})

    def test_the_count_comes_from_the_head_of_the_default_branch(self) -> None:
        for number, content in ((7, '{"retain": 7}'), (5, "{}"), (5, None)):
            file = self.root / "tools/kast-baseline.json"
            file.parent.mkdir(exist_ok=True)
            file.write_text(content) if content else file.unlink()
            self.git("add", "-A")
            self.git("commit", "-q", "--allow-empty", "-m", "policy")
            self.git("update-ref", "refs/remotes/origin/trunk", "HEAD")
            # The checkout of a repeated run has another commit.
            file.parent.mkdir(exist_ok=True)
            file.write_text('{"retain": 1}')
            self.assertEqual(publication.retained(self.root, "trunk", "tools"), number)
        self.assertEqual(publication.retained(self.root, "trunk", "."), publication.DEFAULT_RETAINED)

    def test_a_policy_that_is_a_link_is_rejected(self) -> None:
        (self.root / "real.json").write_text('{"retain": 7}')
        (self.root / "kast-baseline.json").symlink_to("real.json")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "link")
        self.git("update-ref", "refs/remotes/origin/trunk", "HEAD")
        with self.assertRaises(Rejection) as caught:
            publication.retained(self.root, "trunk", ".")
        self.assertEqual(caught.exception.failure, Failure.INPUT_REJECTED)
        script = ROOT / "config/workspace-baseline/publication.py"
        result = subprocess.run(
            [sys.executable, "-I", script, "policy", self.root], capture_output=True, text=True, check=False
        )
        self.assertEqual((result.returncode, result.stderr.split(":")[0]), (1, "INPUT_REJECTED"))

    def test_a_tag_is_a_pin_when_no_digest_is_there(self) -> None:
        self.pin(f"{self.IMAGE}:{tag('1')}")
        self.assertEqual(self.pins(1), {tag("1")})


class FixtureTest(unittest.TestCase):
    def test_the_small_build_uses_the_gradle_release_of_the_repository(self) -> None:
        """Its gradlew runs the wrapper of the repository, and Kast saves the release that its own properties name."""
        name = "gradle/wrapper/gradle-wrapper.properties"
        self.assertEqual((ROOT / "fixtures/workspace-baseline" / name).read_text(), (ROOT / name).read_text())


class OwnBaselineTest(unittest.TestCase):
    def test_a_change_of_the_build_logic_makes_a_new_baseline(self) -> None:
        """The plugins of these builds are in the class loader of each task, which Gradle hashes into its cache key."""
        builds = [*re.findall(r'includeBuild\("([^"]+)"\)', (ROOT / "settings.gradle.kts").read_text()), "buildSrc"]
        own = yaml.safe_load((ROOT / ".github/workflows/kast-baseline.yml").read_text())
        # YAML 1.1 reads the key `on` as the boolean.
        paths = own[True]["push"]["paths"]
        self.assertIn("build-logic", builds)
        self.assertEqual([build for build in builds if f"{build}/**" not in paths], [])


class QuestionTest(unittest.TestCase):
    """GitHub sometimes answers 404 for what it has."""

    def ask(self, *statuses: int) -> object:
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory, "gh")
            for number, status in enumerate(statuses):
                Path(directory, str(number)).write_text(f"HTTP/2.0 {status} X\r\n\r\n{{}}")
            script.write_text(
                f'#!/bin/bash\ncd "{directory}"\nfile=$(ls [0-9]* | head -1)\ncat "$file"\n'
                'grep -q " 200 " "$file"; code=$?\nrm "$file"\nexit $code\n'
            )
            script.chmod(0o755)
            with mock.patch.dict(os.environ, {"PATH": f"{directory}:{os.environ['PATH']}"}):
                return publication.ask("x", (0, 0))

    def test_only_a_repeated_404_means_absent(self) -> None:
        self.assertEqual(self.ask(404, 404, 200), b"{}")
        self.assertIs(self.ask(404, 404, 404), Absent.ABSENT)
        with self.assertRaises(Rejection):
            self.ask(404, 500, 200)


class MacTest(unittest.TestCase):
    def test_a_command_gets_no_variable_of_the_runner(self) -> None:
        """The environment of a runner holds its tokens. A container hides them on Linux, and nothing does on a Mac."""
        with tempfile.TemporaryDirectory() as directory:
            tools, home = Path(directory, "tools"), Path(directory, "home")
            home.mkdir()
            tools.mkdir()
            for name, answer in (("brew", directory), ("getconf", "/tmp")):
                (tools / name).write_text(f"#!/bin/sh\necho {answer}\n")
                (tools / name).chmod(0o755)
            script = 'set -euo pipefail; source=/x passed=(KEPT); source "$1"; run /usr/bin/env'
            result = subprocess.run(
                ["bash", "-c", script, "test", ROOT / "config/workspace-baseline/mac.sh"],
                env={
                    "PATH": f"{tools}:/usr/bin:/bin",
                    "HOME": "/runner",
                    "BASELINE_HOME": str(home),
                    "GH_TOKEN": "secret",
                    "ACTIONS_RUNTIME_TOKEN": "secret",
                    "JAVA_HOME": "/runner/java",
                    "CI": "true",
                    "KEPT": "value",
                },
                capture_output=True,
                text=True,
                check=True,
            )
        seen = dict(line.split("=", 1) for line in result.stdout.splitlines())
        # Bash itself sets the last four.
        names = {"HOME", "PATH", "USER", "LOGNAME", "TMPDIR", "LANG", "KEPT"} | {"PWD", "SHLVL", "_", "OLDPWD"}
        self.assertLessEqual(set(seen), names)
        self.assertEqual((seen["HOME"], seen["KEPT"]), (str(home), "value"))

    def test_a_release_ends_each_process_of_the_build_and_no_older_one(self) -> None:
        """A program that the build left behind could change the layout after its check."""
        with tempfile.TemporaryDirectory() as directory:
            # The real list holds the other programs of the person who runs this test.
            listed = Path(directory, "listed")
            tool = Path(directory, "ps")
            tool.write_text(f'#!/bin/sh\ncat "{listed}"\n')
            tool.chmod(0o755)
            script = """
                set -euo pipefail; source=/x; source "$1"
                sleep 60 & old=$!; sleep 60 & build=$!; sleep 60 & system=$!
                echo "$old /bin/sleep" > "$2"
                older=" $old "
                echo "$build /tmp/a program" >> "$2"
                echo "$system /usr/libexec/agent" >> "$2"
                release
                for pid in "$old" "$build" "$system"; do kill "$pid" 2>/dev/null && echo alive || echo ended; done
            """
            result = subprocess.run(
                ["bash", "-c", script, "test", ROOT / "config/workspace-baseline/mac.sh", listed],
                env={"PATH": f"{directory}:{os.environ['PATH']}", "BASELINE_HOME": "/Users/Shared/kast"},
                capture_output=True,
                text=True,
                check=True,
            )
        self.assertEqual(result.stdout.split(), ["alive", "ended", "alive"])

    def test_the_filter_never_takes_the_network_from_the_runner_service(self) -> None:
        """GitHub loses a job when its machine keeps no address or cannot reach a new address of the service."""
        with tempfile.TemporaryDirectory() as directory:
            tools, state = Path(directory, "tools"), Path(directory, "state")
            tools.mkdir()
            state.mkdir()
            connections, commands = state / "connections", state / "commands"
            connections.write_text("p7\nn10.0.0.2:5000->192.0.2.1:443\nn127.0.0.1:1->127.0.0.1:2\n")
            for name, body in {
                "sudo": 'exec "$@"',
                # Each program of GitHub on a hosted Mac has one connection.
                "lsof": f'''cat "{connections}"
                    case "$*" in *"-c Runner "*) echo "n10.0.0.2:1->192.0.2.2:443" ;; esac
                    case "$*" in *"-c hosted-compute "*) echo "n10.0.0.2:2->192.0.2.3:443" ;; esac
                    case "$*" in *"-c provjobd "*) echo "n10.0.0.2:3->192.0.2.4:443" ;; esac''',
                "pfctl": f'echo "$*" >> "{commands}"; case "$*" in *"-f -") cat > "{state}/rules" ;; esac',
                "sleep": "exec /bin/sleep 0.05",
            }.items():
                (tools / name).write_text(f"#!/bin/sh\n{body}\n")
                (tools / name).chmod(0o755)
            script = """
                set -euo pipefail; source=/x; source "$1"
                trap restore_machine EXIT
                disconnect
                echo "n10.0.0.2:5001->192.0.2.9:443" >> "$2"
                for attempt in $(seq 100); do ! grep -q 192.0.2.9 "$3" || break; /bin/sleep 0.05; done
                echo "$follower"
            """
            result = subprocess.run(
                ["bash", "-c", script, "test", ROOT / "config/workspace-baseline/mac.sh", connections, commands],
                env={"PATH": f"{tools}:{os.environ['PATH']}", "BASELINE_HOME": "/Users/Shared/kast"},
                capture_output=True,
                text=True,
                check=True,
                # The follower must not hold the output of the step open, or the job never ends.
                timeout=30,
            )
            rules, seen = (state / "rules").read_text().splitlines(), commands.read_text().splitlines()
        self.assertIn("table <runner> persist { 192.0.2.1 192.0.2.2 192.0.2.3 192.0.2.4 }", rules)
        self.assertLess(
            rules.index("pass out quick proto udp from any to any port { 53, 67 }"),
            rules.index("block return out quick proto udp from any to ! <runner>"),
        )
        # An attempt that is refused at once ends before anything can see its address.
        self.assertIn("block drop out quick proto tcp from any to ! <runner>", rules)
        self.assertIn("-q -t runner -T add 192.0.2.1 192.0.2.2 192.0.2.3 192.0.2.4 192.0.2.9", seen)
        self.assertEqual(seen[-1], "-q -d")
        with self.assertRaises(ProcessLookupError):
            os.kill(int(result.stdout), 0)


class WorkflowTest(unittest.TestCase):
    def test_no_job_takes_a_program_from_the_cache_of_the_caller(self) -> None:
        for name, job in WORKFLOW["jobs"].items():
            tools = [step["with"] for step in job["steps"] if step.get("uses", "").startswith("jdx/mise-action@")]
            self.assertEqual([item["cache"] for item in tools], [False], name)
            self.assertFalse([step for step in job["steps"] if "actions/cache" in step.get("uses", "")], name)

    def test_only_a_step_that_calls_github_gets_a_token(self) -> None:
        def holders(environment: dict[str, str] | None) -> set[str]:
            return {name for name, value in (environment or {}).items() if "github.token" in str(value)}

        self.assertEqual(holders(WORKFLOW["env"]), set())
        for name, job in WORKFLOW["jobs"].items():
            self.assertEqual(holders(job.get("env")), set(), name)
        steps = [step for job in WORKFLOW["jobs"].values() for step in job["steps"]]
        found = {step["run"].rpartition(":")[2]: holders(step.get("env")) for step in steps if "run" in step}
        calls = {name: {"GH_TOKEN"} for name in ("select", "push", "pull", "promote", "prune")}
        self.assertEqual(found, {**calls, "produce": set(), "verify": {"KAST_BASELINE_TOKEN"}})

    def test_only_the_jobs_that_run_no_build_can_write(self) -> None:
        writers = {
            name
            for name, job in WORKFLOW["jobs"].items()
            if "write" in (job.get("permissions") or WORKFLOW["permissions"]).values()
        }
        self.assertEqual(writers, {"push", "promote", "prune"})
        for name in writers:
            job = WORKFLOW["jobs"][name]
            self.assertIn("needs.select.outputs.publish == 'true'", job["if"])
            commands = {step["run"] for step in job["steps"] if "run" in step}
            self.assertLessEqual(commands, {f"mise run baseline:{task}" for task in ("push", "promote", "prune")})

    def test_the_promotion_needs_the_verification_of_the_pushed_digest(self) -> None:
        jobs = WORKFLOW["jobs"]
        self.assertIn("needs.verify.result == 'success'", jobs["promote"]["if"])
        digests = {jobs[name]["env"]["BASELINE_DIGEST"] for name in ("verify", "promote", "prune")}
        self.assertEqual(digests, {"${{ needs.push.outputs.digest }}"})

    def test_each_job_runs_the_code_of_the_pinned_workflow_and_keeps_no_token(self) -> None:
        for name, job in WORKFLOW["jobs"].items():
            checkouts = [step["with"] for step in job["steps"] if step.get("uses", "").startswith("actions/checkout@")]
            # Without the second value, an empty property would select the code of the caller.
            self.assertEqual(
                checkouts[0]["repository"], "${{ job.workflow_repository || 'MISSING_WORKFLOW_REPOSITORY' }}", name
            )
            self.assertEqual(checkouts[0]["ref"], "${{ job.workflow_sha || 'MISSING_WORKFLOW_SHA' }}", name)
            self.assertTrue(all(item["persist-credentials"] is False for item in checkouts), name)


if __name__ == "__main__":
    unittest.main()
