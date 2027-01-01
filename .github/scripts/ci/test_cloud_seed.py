"""Exercise cloud seed preparation and index downloads with a private store and local commands."""

from __future__ import annotations

import hashlib
import io
import json
import os
import shutil
import subprocess
import tarfile
import tempfile
import unittest
import zipfile
from dataclasses import asdict, dataclass
from pathlib import Path

from cloud_fixtures import Installation, InstalledBuild, Token, complete_answer

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "config/cloud-seed/kast-cloud-seed"
INDEX = "opt/kast-cloud-seed/kast-index.zip"
# One file in each part of the Gradle home that the public image may hold.
PUBLIC_PARTS = {
    "caches/9.9.4/dependencies-accessors/a",
    "caches/9.9.4/fileHashes/a",
    "caches/9.9.4/generated-gradle-jars/a",
    "caches/9.9.4/groovy-dsl/a",
    "caches/9.9.4/kotlin-dsl/a",
    "caches/jars-9/a",
    "caches/journal-1/a",
    "native/a",
}


@dataclass
class Descriptor:
    digest: str
    size: int
    mediaType: str


@dataclass
class Manifest:
    config: Descriptor
    layers: list[Descriptor]
    mediaType: str = "application/vnd.oci.image.manifest.v1+json"


@dataclass
class Config:
    Labels: dict[str, str]


@dataclass
class Image:
    config: Config
    os: str = "linux"
    architecture: str = "amd64"


@dataclass
class Index:
    schemaVersion: int


@dataclass
class Container:
    workspace: str


@dataclass
class SeedResult:
    type: str = "SNAPSHOT_SEEDED"


@dataclass
class WorkspaceSeed:
    result: SeedResult


@unittest.skipUnless(all(shutil.which(cmd) for cmd in ("jq", "sha256sum")), "cloud seed tests require jq and sha256sum")
class CloudIndexTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast seed ")
        self.addCleanup(temp.cleanup)
        self.home: Path = Path(temp.name).resolve()
        self.checkout: Path = self.home / "checkout & tools"
        self.checkout.mkdir()
        self.settings: Path = self.checkout / "settings.gradle.kts"
        self.settings.touch()
        self.store: Path = self.home / ".local/share/kast-workspaces"
        self.gradle: Path = self.store / "shared/gradle"
        self.gradle.mkdir(parents=True)
        self.properties: Path = self.gradle / "gradle.properties"
        self.properties.write_text("keep=1\n")
        self.files: Path = self.home / "registry"
        self.files.mkdir()
        self.scratch: Path = self.home / "scratch"
        self.scratch.mkdir()
        self.bin: Path = self.home / ".local/bin"
        self.bin.mkdir(parents=True)
        self.command("uname", "echo 'Linux x86_64'")
        self.command(
            "curl",
            r"""
url=${!#}
case "$url" in
  */token\?*) name=token ;;
  */manifests/latest) name=manifest ;;
  */manifests/sha256:* | */blobs/*) name=${url##*/} ;;
  */developer-latest/builds.json) name=builds ;;
  *) exit 91 ;;
esac
echo "$name" >> "$HOME/requests"
# Each document is first unknown as often as false-404 says, although the registry has it.
if [[ -f $HOME/false-404 && $name != token ]] \
  && (( $(grep -cFx "$name" "$HOME/requests") <= $(< "$HOME/false-404") )); then exit 22; fi
if [[ " $* " == *" --output "* ]]; then
  while [[ $1 != --output ]]; do shift; done
  cp "$HOME/registry/$name" "$2"
else
  cat "$HOME/registry/$name"
fi
""",
        )
        self.command(
            "kast",
            """
printf '%s\\n' "$@" > "$HOME/invocation"
cp "$6" "$HOME/imported"
""",
        )
        self.labels: dict[str, str] = {
            "io.github.amichne.kast.seed.home": str(self.home),
            "io.github.amichne.kast.seed.store": str(self.store),
            "io.github.amichne.kast.seed.gradle-home": str(self.gradle),
            "io.github.amichne.kast.seed.kast-commit": "a" * 40,
            "io.github.amichne.kast.seed.format": "2",
        }
        self.image: Image = Image(Config(self.labels))
        (self.files / "token").write_text(json.dumps(asdict(Token())))

    def command(self, name: str, body: str) -> None:
        script = self.bin / name
        script.write_text("#!/bin/bash\nset -eu\n" + body)
        script.chmod(0o700)

    def verify(self, answer: str, providers: tuple[str, ...] = ("Library 'fixture'",)) -> subprocess.CompletedProcess[str]:
        self.properties.write_text("systemProp.javax.net.ssl.trustStore=/fixture/cacerts\n")
        container = self.store / "containers/fixture"
        state = container / "state"
        state.mkdir(parents=True, exist_ok=True)
        (container / "container.json").write_text(json.dumps(asdict(Container(str(self.checkout)))))
        (state / "workspace-seed.json").write_text(json.dumps(asdict(WorkspaceSeed(SeedResult()))))
        diagnostics = state / "log/indexing-diagnostic/fixture"
        diagnostics.mkdir(parents=True, exist_ok=True)
        scans = [{"providerName": name, "numberOfFilesForIndexing": 0} for name in providers]
        history = {"projectIndexingActivityHistory": {"scanningStatistics": scans}}
        (diagnostics / "diagnostic-1.json").write_text(json.dumps(history))
        (self.home / "answer").write_text(answer)
        calls = self.home / "calls"
        calls.write_text("")
        self.command(
            "kast",
            """
echo "$1 $2" >> "$HOME/calls"
case "$1 $2" in
  "config show" | "workspace wait") ;;
  "query --workspace") cat "$HOME/answer" ;;
  *) exit 91 ;;
esac
""",
        )
        result = subprocess.run(
            ["bash", SCRIPT, "verify", self.checkout],
            cwd=self.home,
            env={"HOME": str(self.home), "PATH": f"{self.bin}:{os.environ['PATH']}"},
            text=True,
            capture_output=True,
            check=False,
        )
        self.assertEqual(calls.read_text().splitlines(), ["config show", "workspace wait", "query --workspace"])
        return result

    def test_cloud_seed_accepts_the_current_query_contract(self) -> None:
        answer = complete_answer()
        answer["document"]["live"]["root"] = str(self.checkout)
        item = answer["document"]["items"][0]
        result = self.verify(json.dumps(answer))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("queued library=0 jdk=0", result.stdout)

        for scope, field, value in (
            (answer, "type", "complete"),
            (answer, "type", "PARTIAL"),
            (answer["document"]["live"], "root", "/elsewhere"),
            (answer["document"]["coverage"], "exhaustive", False),
            (answer["document"], "status", "complete"),
            (answer["document"], "status", "PARTIAL"),
            (answer["document"], "failures", ["unexpected failure"]),
            (answer["document"], "omissions", ["unexpected omission"]),
            (answer["document"], "items", []),
            (answer["document"], "items", [item, item]),
            (item["location"], "file", "Other.kt"),
        ):
            with self.subTest(field=field, value=value):
                previous = scope[field]
                scope[field] = value
                result = self.verify(json.dumps(answer))
                scope[field] = previous
                self.assertEqual(result.returncode, 1)
                self.assertIn("KAST_QUERY_INCOMPLETE", result.stderr)

    def test_a_scan_that_lists_no_library_is_not_evidence_of_reuse(self) -> None:
        answer = complete_answer()
        answer["document"]["live"]["root"] = str(self.checkout)
        for providers in ((), ("Module 'fixture'",), ("Renamed provider",)):
            with self.subTest(providers=providers):
                result = self.verify(json.dumps(answer), providers)
                self.assertEqual(result.returncode, 1)
                self.assertIn("SCAN_EVIDENCE_MISSING", result.stderr)

    def test_changed_bytes_never_permit_cold_preparation(self) -> None:
        """Exit 3 tells setup that no seed exists. Other bytes than the digest names are not an absent seed."""
        for fault in ({"pinned": True, "changed": True}, {"bad_config": True}):
            with self.subTest(fault=fault):
                result = self.restore(self.layer(), **fault)
                self.assertEqual(result.returncode, 1, result.stderr)
                self.assertIn("SEED_INTEGRITY", result.stderr)

    def blob(self, data: bytes, kind: str) -> Descriptor:
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        (self.files / digest).write_bytes(data)
        return Descriptor(digest, len(data), f"application/vnd.oci.image.{kind}")

    def layer(self, version: int = 1, name: str = INDEX) -> Descriptor:
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("kast-index.json", json.dumps(asdict(Index(version))))
        self.index = archive.getvalue()
        layer = io.BytesIO()
        with tarfile.open(fileobj=layer, mode="w:gz") as tar:
            entry = tarfile.TarInfo(name)
            entry.size = len(self.index)
            tar.addfile(entry, io.BytesIO(self.index))
        return self.blob(layer.getvalue(), "layer.v1.tar+gzip")

    def restore(
        self,
        layer: Descriptor,
        mode: str = "restore-index",
        *,
        platform_list: bool = False,
        bad_config: bool = False,
        pinned: bool = False,
        changed: bool = False,
    ) -> subprocess.CompletedProcess[str]:
        config = self.blob(json.dumps(asdict(self.image)).encode() + b"\n", "config.v1+json")
        if bad_config:
            (self.files / config.digest).write_bytes(json.dumps(asdict(self.image)).encode() + b" ")
        dependencies = self.blob(b"do not fetch", "layer.v1.tar+gzip")
        manifest = json.dumps(asdict(Manifest(config, [dependencies] * 4 + [layer])))
        if platform_list:
            child = self.blob(manifest.encode(), "manifest.v1+json")
            manifest = json.dumps(
                {
                    "mediaType": "application/vnd.oci.image.index.v1+json",
                    "manifests": [{**asdict(child), "platform": {"os": "linux", "architecture": "amd64"}}],
                }
            )
        (self.files / "manifest").write_text(manifest)
        image = ""
        if pinned:
            digest = self.blob(manifest.encode(), "manifest.v1+json").digest
            image = f"ghcr.io/amichne/kast-cloud-seed@{digest}"
            if changed:
                (self.files / digest).write_text(manifest + " ")
        result = subprocess.run(
            ["bash", SCRIPT, mode, *([self.checkout] if mode == "restore-index" else [])],
            cwd=self.home,
            env={
                "HOME": str(self.home),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "TMPDIR": str(self.scratch),
                "CLOUD_SEED_IMAGE": image,
                "CLOUD_SEED_TEMP": str(self.checkout),
            },
            text=True,
            capture_output=True,
            check=False,
        )
        self.assertEqual(self.properties.read_text(), "keep=1\n")
        self.assertEqual(list(self.scratch.iterdir()), [])
        self.assertEqual(list(self.checkout.iterdir()), [self.settings])
        self.assertEqual(list(self.store.iterdir()), [self.store / "shared"])
        if result.returncode:
            self.assertFalse((self.home / "invocation").exists())
        return result

    def test_only_the_index_reaches_the_installed_import_command(self) -> None:
        layer = self.layer()
        result = self.restore(layer)
        self.assertEqual(result.returncode, 0, result.stderr)
        requests = (self.home / "requests").read_text().splitlines()
        self.assertEqual(len(requests), 4)
        self.assertEqual(requests[-1], layer.digest)
        args = (self.home / "invocation").read_text().splitlines()
        self.assertEqual(args[:5], ["index", "import", "--workspace", str(self.checkout), "--input"])
        self.assertTrue(Path(args[5]).is_relative_to(self.scratch))
        self.assertEqual(args[6:], ["--json"])
        self.assertEqual((self.home / "imported").read_bytes(), self.index)

    def test_pinned_baseline_reads_only_the_index(self) -> None:
        layer = self.layer()
        result = self.restore(layer, pinned=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        requests = (self.home / "requests").read_text().splitlines()
        self.assertEqual(len(requests), 4)
        self.assertTrue(requests[1].startswith("sha256:"))
        self.assertEqual(requests[-1], layer.digest)

    def test_pinned_baseline_refuses_changed_manifest_before_downloading(self) -> None:
        result = self.restore(self.layer(), pinned=True, changed=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Invalid registry document", result.stderr)
        self.assertEqual(len((self.home / "requests").read_text().splitlines()), 2)

    def test_linux_image_can_be_selected_from_an_image_index(self) -> None:
        layer = self.layer()
        result = self.restore(layer, platform_list=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        requests = (self.home / "requests").read_text().splitlines()
        self.assertEqual(len(requests), 5)
        self.assertEqual(requests[-1], layer.digest)

    def test_image_labels_must_match_the_advertised_config_digest(self) -> None:
        layer = self.layer()
        self.assertIn("SEED_INTEGRITY", self.restore(layer, bad_config=True).stderr)
        self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_a_false_404_does_not_lose_a_seed(self) -> None:
        self.command("sleep", 'echo "$1" >> "$HOME/waits"')
        (self.home / "false-404").write_text("2")
        result = self.restore(self.layer(), platform_list=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.home / "waits").read_text().split(), ["1", "2"] * 4)  # list, manifest, config, layer

    def test_a_seed_that_stays_absent_is_a_miss(self) -> None:
        self.command("sleep", 'echo "$1" >> "$HOME/waits"')
        (self.home / "false-404").write_text("99")
        result = self.restore(self.layer(), "restore")
        self.assertEqual(result.returncode, 3, result.stderr)
        self.assertEqual((self.home / "waits").read_text().split(), ["1", "2", "4"])

    def test_paths_are_checked_before_downloading(self) -> None:
        self.labels["io.github.amichne.kast.seed.store"] = "/different"
        layer = self.layer()
        self.assertIn("SEED_PATH_MISMATCH", self.restore(layer).stderr)
        self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_incompatible_image_platform_never_downloads_a_layer(self) -> None:
        self.image.architecture = "arm64"
        layer = self.layer()
        self.assertIn("SEED_PLATFORM_MISSING", self.restore(layer).stderr)
        self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_missing_kast_never_uses_the_network(self) -> None:
        (self.bin / "kast").unlink()
        self.assertIn("KAST_MISSING", self.restore(self.layer()).stderr)
        self.assertFalse((self.home / "requests").exists())

    def test_an_unsupported_format_never_downloads_a_layer(self) -> None:
        self.labels["io.github.amichne.kast.seed.format"] = "3"
        layer = self.layer()
        self.assertIn("SEED_FORMAT_UNSUPPORTED", self.restore(layer).stderr)
        self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_large_layer_is_refused_before_downloading(self) -> None:
        layer = self.layer()
        layer.size = 1_000_000_001
        self.assertIn("SEED_INDEX_DESCRIPTOR", self.restore(layer).stderr)
        self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_download_must_match_the_advertised_size(self) -> None:
        layer = self.layer()
        layer.size -= 1
        self.assertIn("SEED_INDEX_DOWNLOAD", self.restore(layer).stderr)

    def test_download_must_match_the_digest(self) -> None:
        layer = self.layer()
        (self.files / layer.digest).write_bytes(b"x" * layer.size)
        self.assertIn("SEED_DIGEST_MISMATCH", self.restore(layer).stderr)

    def test_private_models_do_not_enter_a_public_seed(self) -> None:
        for version in (2, 3):
            with self.subTest(version=version):
                self.assertIn("SEED_INDEX_INVALID", self.restore(self.layer(version=version)).stderr)

    def installed_seed_config(self) -> Descriptor:
        self.properties.unlink()
        receipt = self.home / ".local/share/kast/management.json"
        receipt.parent.mkdir()
        build = InstalledBuild(self.labels["io.github.amichne.kast.seed.kast-commit"])
        receipt.write_text(json.dumps(asdict(Installation(build))))
        return self.blob(json.dumps(asdict(self.image)).encode(), "config.v1+json")

    def test_private_restore_requires_gradle_layers_before_the_index(self) -> None:
        manifest = Manifest(self.installed_seed_config(), [self.layer()])
        (self.files / "manifest").write_text(json.dumps(asdict(manifest)))
        private = self.checkout / "prepared.zip"
        private.write_bytes(b"private")
        result = self.run_restore(private)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SEED_LAYERS_INVALID", result.stderr)
        self.assertFalse((self.home / "invocation").exists())

    def gradle_layers(self) -> list[Descriptor]:
        dependencies: list[Descriptor] = []
        for part in ("wrapper", "modules", "transforms", "rest"):
            layer = io.BytesIO()
            with tarfile.open(fileobj=layer, mode="w:gz") as tar:
                entry = tarfile.TarInfo(str(self.gradle.relative_to("/")) + "/" + part)
                tar.addfile(entry)
            dependencies.append(self.blob(layer.getvalue(), "layer.v1.tar+gzip"))
        return dependencies

    def test_full_restore_writes_gradle_and_imports_the_index_in_a_private_home(self) -> None:
        config = self.installed_seed_config()
        public = self.layer()
        manifest = Manifest(config, [*self.gradle_layers(), public])
        (self.files / "manifest").write_text(json.dumps(asdict(manifest)))
        result = self.run_restore(checkout=self.checkout)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.home / "invocation").read_text().splitlines()[3], str(self.checkout))
        self.assertEqual((self.home / "imported").read_bytes(), self.index)
        self.assertTrue((self.gradle / "transforms").is_file())
        self.assertEqual((self.gradle / "transforms").stat().st_uid, os.getuid())
        self.assertEqual((self.home / ".local/share/kast-cloud-seed").stat().st_mode & 0o777, 0o700)
        self.assertEqual(list(self.scratch.iterdir()), [])
        self.assertFalse((self.home / ".local/share/kast-cloud-seed.incomplete").exists())
        self.assertIn("SEED_TARGET_EXISTS", self.run_restore().stderr)

    def test_producer_restores_gradle_for_a_new_build_without_session_properties(self) -> None:
        config = self.installed_seed_config()
        manifest = Manifest(config, [*self.gradle_layers(), self.layer()])
        digest = self.blob(json.dumps(asdict(manifest)).encode(), "manifest.v1+json").digest
        receipt = self.home / ".local/share/kast/management.json"
        receipt.write_text(json.dumps(asdict(Installation(InstalledBuild(BUILD)))))
        result = self.run_restore(checkout=self.checkout, baseline=f"ghcr.io/amichne/kast-cloud-seed@{digest}")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"build={BUILD}", result.stdout)
        self.assertEqual((self.home / "imported").read_bytes(), self.index)
        self.assertTrue((self.gradle / "transforms").is_file())
        self.assertFalse(self.properties.exists())

    def test_producer_uses_the_model_in_place_of_the_public_index(self) -> None:
        config = self.installed_seed_config()
        public = self.layer()
        dependencies = self.gradle_layers()
        manifest = Manifest(config, [*dependencies, public])
        digest = self.blob(json.dumps(asdict(manifest)).encode(), "manifest.v1+json").digest
        receipt = self.home / ".local/share/kast/management.json"
        receipt.write_text(json.dumps(asdict(Installation(InstalledBuild(BUILD)))))
        model = self.home / "model.zip"
        model.write_bytes(b"producer archive")
        result = self.run_restore(model, self.checkout, f"ghcr.io/amichne/kast-cloud-seed@{digest}")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.home / "imported").read_bytes(), model.read_bytes())
        requests = (self.home / "requests").read_text().splitlines()
        self.assertNotIn(public.digest, requests)
        self.assertCountEqual(requests[3:], [layer.digest for layer in dependencies])

    def test_only_the_producer_can_reindex_after_a_storage_mismatch(self) -> None:
        config = self.installed_seed_config()
        manifest = Manifest(config, [*self.gradle_layers(), self.layer()])
        digest = self.blob(json.dumps(asdict(manifest)).encode(), "manifest.v1+json").digest
        receipt = self.home / ".local/share/kast/management.json"
        receipt.write_text(json.dumps(asdict(Installation(InstalledBuild(BUILD)))))
        self.command("kast", """echo '{"type":"MISMATCHED","mismatches":[{"type":"STORAGE"}]}'
exit 1""")
        result = self.run_restore(baseline=f"ghcr.io/amichne/kast-cloud-seed@{digest}")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("BASELINE_INDEX_INCOMPATIBLE", result.stderr)
        self.assertTrue((self.gradle / "transforms").is_file())

    def test_producer_rejects_a_moving_baseline_before_download(self) -> None:
        result = self.run_restore(baseline="ghcr.io/amichne/kast-cloud-seed:latest")
        self.assertIn("BASELINE_DIGEST_REQUIRED", result.stderr)
        self.assertFalse((self.home / "requests").exists())

    def test_corrupt_gradle_layer_cannot_fall_back_or_import(self) -> None:
        config = self.installed_seed_config()
        dependencies = self.gradle_layers()
        (self.files / dependencies[0].digest).write_bytes(b"bad")
        manifest = Manifest(config, [*dependencies, self.layer()])
        (self.files / "manifest").write_text(json.dumps(asdict(manifest)))
        result = self.run_restore()
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("SEED_DIGEST_MISMATCH", result.stderr)
        self.assertTrue((self.home / ".local/share/kast-cloud-seed.incomplete").exists())
        self.assertFalse((self.home / "invocation").exists())

    def test_private_restore_skips_the_public_index_and_preserves_the_supplied_file(self) -> None:
        config = self.installed_seed_config()
        dependencies = self.gradle_layers()
        public = self.blob(b"must not download the portable copy", "layer.v1.tar+gzip")
        manifest = Manifest(config, [*dependencies, public])
        (self.files / "manifest").write_text(json.dumps(asdict(manifest)))
        private = self.checkout / "private archive.zip"
        private.write_bytes(b"opaque input for the installed Kast importer")
        result = self.run_restore(private)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.home / "imported").read_bytes(), private.read_bytes())
        self.assertEqual(
            (self.home / "invocation").read_text().splitlines(),
            ["index", "import", "--workspace", str(ROOT), "--input", str(private), "--json"],
        )
        requests = (self.home / "requests").read_text().splitlines()
        self.assertNotIn(public.digest, requests)
        self.assertCountEqual(requests[3:], [layer.digest for layer in dependencies])
        self.assertTrue(all((self.gradle / name).is_file() for name in ("wrapper", "modules", "transforms", "rest")))
        self.assertEqual(list(self.scratch.iterdir()), [])
        self.assertCountEqual(self.checkout.iterdir(), [private, self.settings])

    def test_missing_private_archive_fails_before_install_or_download(self) -> None:
        result = self.run_restore(self.checkout / "missing.zip")
        self.assertIn("PRIVATE_INDEX_MISSING", result.stderr)
        self.assertFalse((self.home / "requests").exists())
        self.assertFalse((self.home / "invocation").exists())
        self.assertEqual(self.properties.read_text(), "keep=1\n")

    def run_restore(
        self, archive: Path | None = None, checkout: Path = ROOT, baseline: str = ""
    ) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [SCRIPT, "restore-baseline" if baseline else "restore", *(["--private-index", archive] if archive else [])],
            cwd=self.home,
            env={
                "DEV_CHECKOUT": str(checkout),
                "CLOUD_SEED_BASELINE": baseline,
                "CLOUD_SEED_KAST_COMMIT": BUILD,
                "HOME": str(self.home),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "TMPDIR": str(self.scratch),
                "CLOUD_SEED_TEMP": str(self.checkout),
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def test_only_the_named_index_can_leave_the_tar(self) -> None:
        self.assertIn("SEED_INDEX_INVALID", self.restore(self.layer(name="../unexpected")).stderr)

    def test_a_link_with_the_expected_name_cannot_reach_import(self) -> None:
        layer = io.BytesIO()
        with tarfile.open(fileobj=layer, mode="w:gz") as tar:
            entry = tarfile.TarInfo(INDEX)
            entry.type = tarfile.SYMTYPE
            entry.linkname = str(self.properties)
            tar.addfile(entry)
        self.assertIn("SEED_INDEX_INVALID", self.restore(self.blob(layer.getvalue(), "layer.v1.tar+gzip")).stderr)

    def test_kast_still_decides_whether_the_index_is_compatible(self) -> None:
        self.command("kast", "echo MISMATCHED && exit 1")
        self.assertIn("KAST_IMPORT_FAILED: MISMATCHED", self.restore(self.layer()).stderr)

    def test_full_restore_refuses_a_different_layout_before_writes(self) -> None:
        for field, value in (("home", "/root"), ("home", "/home/ubuntu"), ("gradle-home", "/another/gradle")):
            key = f"io.github.amichne.kast.seed.{field}"
            original = self.labels[key]
            self.labels[key] = value
            layer = self.layer()
            result = self.restore(layer, "restore")
            self.labels[key] = original
            self.assertEqual(result.returncode, 3, result.stderr)
            self.assertIn("SEED_PATH_MISMATCH", result.stderr)
            self.assertNotIn(layer.digest, (self.home / "requests").read_text())

    def test_missing_seed_allows_cold_start_without_import(self) -> None:
        (self.files / "token").unlink()
        result = self.restore(self.layer(), "restore")
        self.assertEqual(result.returncode, 3)
        self.assertIn("SEED_UNREACHABLE", result.stderr)

    def test_a_seed_whose_build_is_not_published_allows_cold_start_before_any_write(self) -> None:
        shutil.rmtree(self.gradle)
        catalogs = (
            (json.dumps({"builds": [{"mainRevision": "b" * 40}]}), "SEED_BUILD_UNPUBLISHED"),
            ("not a catalog", "BUILD_CATALOG_UNREACHABLE"),
            (None, "BUILD_CATALOG_UNREACHABLE"),
        )
        for catalog, reason in catalogs:
            with self.subTest(reason=reason, catalog=catalog):
                (self.files / "builds").unlink(missing_ok=True)
                if catalog is not None:
                    (self.files / "builds").write_text(catalog)
                layer = self.layer()
                config = self.blob(json.dumps(asdict(self.image)).encode(), "config.v1+json")
                (self.files / "manifest").write_text(json.dumps(asdict(Manifest(config, [layer] * 5))))
                result = self.run_restore(checkout=self.checkout)
                self.assertEqual(result.returncode, 3, result.stderr)
                self.assertIn(reason, result.stderr)
                self.assertNotIn(layer.digest, (self.home / "requests").read_text())
                self.assertFalse(self.gradle.exists())
                self.assertFalse((self.home / ".local/share/kast-cloud-seed.incomplete").exists())

    def test_full_restore_checks_the_image_platform(self) -> None:
        self.image.architecture = "arm64"
        result = self.restore(self.layer(), "restore")
        self.assertEqual(result.returncode, 3)
        self.assertIn("SEED_PLATFORM_MISSING", result.stderr)

    def test_full_restore_still_rejects_existing_gradle_home(self) -> None:
        self.assertIn("SEED_TARGET_EXISTS", self.restore(self.layer(), "restore").stderr)


class ContainerToolsTest(unittest.TestCase):
    """Install the container packages against stub apt-get, curl and sleep commands."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast seed tools ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.calls = self.root / "calls"
        self.command("uname", "echo Linux x86_64")
        self.command("sudo", 'exec "$@"')
        self.command("dpkg-query", "exit 1")
        for name in ("curl", "sleep"):
            self.command(name, f'echo "{name} $*" >> "{self.calls}"')

    def command(self, name: str, body: str) -> None:
        path = self.bin / name
        path.write_text(f"#!/usr/bin/env bash\n{body}\n")
        path.chmod(0o755)

    def apt_failing(self, failures: int) -> None:
        count = self.root / "apt-count"
        self.command(
            "apt-get",
            f"""echo "apt-get $1" >> "{self.calls}"
[[ $1 == install ]] || exit 0
n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 ))
echo "$n" > "{count}"
(( n > {failures} )) || {{ echo "E: Failed to fetch 404 Not Found" >&2; exit 100; }}""",
        )

    def run_tools(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", ROOT / "config/cloud-session/environment", "packages"],
            env={"HOME": str(self.root), "PATH": f"{self.bin}:{os.environ['PATH']}"},
            text=True,
            capture_output=True,
            check=False,
        )

    def calls_made(self) -> list[str]:
        return [line.split()[0] + " " + line.split()[1] for line in self.calls.read_text().splitlines()]

    def test_a_failed_install_updates_the_index_and_tries_again(self) -> None:
        self.apt_failing(2)
        result = self.run_tools()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr.count("APT_RETRY"), 2)
        self.assertEqual(
            self.calls_made(),
            ["apt-get update", "apt-get install", "sleep 30"] * 2
            + ["apt-get update", "apt-get install"],
        )

    def test_three_failed_attempts_stop_with_the_apt_exit_code(self) -> None:
        self.apt_failing(3)
        result = self.run_tools()
        self.assertEqual(result.returncode, 100)
        self.assertIn("APT_UNAVAILABLE", result.stderr)
        self.assertEqual(self.calls_made().count("apt-get install"), 3)
        self.assertNotIn("curl -LsSf", self.calls_made())

    def test_the_install_names_the_sandbox_of_the_tool_suites(self) -> None:
        # `./gradlew build` runs experiments/answer-truth, whose sessions need bwrap on Linux.
        self.command("apt-get", f'echo "apt-get $*" >> "{self.calls}"')
        result = self.run_tools()
        self.assertEqual(result.returncode, 0, result.stderr)
        installed = [line.split() for line in self.calls.read_text().splitlines() if line.startswith("apt-get install")]
        self.assertEqual(len(installed), 1, installed)
        self.assertIn("bubblewrap", installed[0])



BUILD = "62e357c98d517d185cb41327f8bb140b69fc999c"


class ProduceCatalogTest(unittest.TestCase):
    """Run produce against a local catalog and a private installation."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast seed catalog ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.home = self.root / "home"
        self.home.mkdir()
        self.calls = self.root / "calls"
        self.source = self.root / "source"
        self.source.mkdir()
        (self.source / "install.sh").write_text(f'echo "install $*" >> "{self.calls}"\nexit 7\n')
        older = {"schemaVersion": 2, "builds": [{"releaseTag": "developer-v1", "mainRevision": "0" * 40}]}
        admitted = {"releaseTag": "developer-v2", "mainRevision": BUILD}
        newer = {"schemaVersion": 2, "builds": [admitted, *older["builds"]]}
        (self.root / "older.json").write_text(json.dumps(older))
        (self.root / "newer.json").write_text(json.dumps(newer))
        self.command("sleep", f'echo "sleep $*" >> "{self.calls}"')
        self.command("uv", "exit 0")

    def command(self, name: str, body: str) -> None:
        path = self.bin / name
        path.write_text(f"#!/usr/bin/env bash\n{body}\n")
        path.chmod(0o755)

    def catalog_after(self, stale: int) -> None:
        count = self.root / "curl-count"
        self.command(
            "curl",
            f"""echo "curl ${{@: -1}}" >> "{self.calls}"
n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 ))
echo "$n" > "{count}"
if (( n > {stale} )); then cat "{self.root}/newer.json"; else cat "{self.root}/older.json"; fi""",
        )

    def produce(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", SCRIPT, "produce", self.source, self.root / "output"],
            env={
                "HOME": str(self.home),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "CLOUD_SEED_CHECKOUT": str(self.root / "work/checkout"),
                "CLOUD_SEED_KAST_COMMIT": BUILD,
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def calls_made(self) -> list[str]:
        return self.calls.read_text().splitlines()

    def installed_checkout(self, version: int = 1) -> Path:
        self.catalog_after(0)
        (self.home / "export").write_text(json.dumps({"type": "EXPORTED", "manifest": asdict(Index(version))}))
        checkout = self.root / "work/checkout"
        (self.home / "receipt").write_text(json.dumps(asdict(Installation(InstalledBuild(BUILD)))))
        (self.home / "container").write_text(json.dumps(asdict(Container(str(checkout)))))
        answer = complete_answer()
        answer["document"]["live"]["root"] = str(checkout)
        (self.home / "answer").write_text(json.dumps(answer))
        (self.source / "install.sh").write_text("""
mkdir -p "$HOME/.local/share/kast" "$HOME/.local/share/kast-workspaces/containers/fixture"
cp "$HOME/receipt" "$HOME/.local/share/kast/management.json"
cp "$HOME/container" "$HOME/.local/share/kast-workspaces/containers/fixture/container.json"
""")
        self.command("kast", """
case "$1 $2" in
  "config show" | "workspace wait") ;;
  "index export") touch "$6"; cat "$HOME/export" ;;
  "query --workspace") cat "$HOME/answer" ;;
  *) exit 91 ;;
esac
""")
        (self.home / ".local").mkdir()
        (self.home / ".local/bin").symlink_to(self.bin)
        return checkout

    def test_a_project_export_cannot_enter_the_public_image(self) -> None:
        self.installed_checkout(version=3)
        self.command("gradlew", "exit 0")
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("PUBLIC_INDEX_REQUIRED", result.stderr)
        self.assertFalse((self.root / "output/seed/manifest.json").exists())

    def test_the_image_contains_only_one_copy_of_gradle_dependencies(self) -> None:
        self.installed_checkout()
        self.command("git", """
case "$1" in
  config) exit 0 ;;
  -C) echo "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" ;;
  *) exit 91 ;;
esac
""")
        self.command("gradlew", """
for parent in caches kast-read-only; do
  dir="$GRADLE_USER_HOME/$parent/modules-2/files-2.1"
  mkdir -p "$dir"
  echo artifact > "$dir/sample.jar"
done
""")
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertEqual(result.returncode, 0, result.stderr)
        layers = self.root / "output/layers"
        self.assertEqual(len(list(layers.rglob("sample.jar"))), 1)
        self.assertTrue(list((layers / "modules").rglob("sample.jar")))
        self.assertFalse(list(layers.rglob("kast-read-only")))

    def packed_rest(self, made: set[str]) -> Path:
        """Produce a seed from a Gradle home that has these files, and give the home in the last layer."""
        self.installed_checkout()
        self.command("git", """
case "$1" in
  config) exit 0 ;;
  -C) echo "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" ;;
  *) exit 91 ;;
esac
""")
        files = " ".join(sorted(made))
        self.command(
            "gradlew",
            f'cd "$GRADLE_USER_HOME"; for f in {files}; do mkdir -p "$(dirname "$f")"; echo > "$f"; done; chmod 700 caches',
        )
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertEqual(result.returncode, 0, result.stderr)
        gradle = self.home / ".local/share/kast-workspaces/shared/gradle"
        return self.root / "output/layers/rest" / gradle.relative_to("/")

    def assert_files(self, home: Path, expected: set[str]) -> None:
        self.assertEqual({str(file.relative_to(home)) for file in home.rglob("*") if file.is_file()}, expected)

    def test_the_public_image_holds_only_the_named_parts_of_the_gradle_home(self) -> None:
        private = {
            "build-scan-data/a",
            "caches/9.9.4/cc-keystore/gradle.keystore",
            "caches/user-id.txt",
            "enterprise/keys.properties",
            "gradle.properties",
            "init.d/a.gradle",
            "unknown/a",
        }
        rest = self.packed_rest(PUBLIC_PARTS | private)
        self.assert_files(rest, PUBLIC_PARTS)
        # Kast admits its store only as a private directory.
        for directory in (rest, rest.parent, rest / "caches"):
            self.assertEqual(directory.stat().st_mode & 0o777, 0o700, directory)

    def test_a_part_that_gradle_did_not_make_does_not_drop_the_other_parts(self) -> None:
        # The names are in the order of the list in the script: the first one and one in its middle.
        made = PUBLIC_PARTS - {"native/a", "caches/9.9.4/groovy-dsl/a"}
        self.assert_files(self.packed_rest(made), made)

    def test_a_cold_producer_creates_the_shared_gradle_home_as_a_private_directory(self) -> None:
        """Kast rejects a shared Gradle home that Gradle created with the umask of the shell."""
        self.installed_checkout()
        self.command("gradlew", """
stat -c '%a' "$(dirname "$GRADLE_USER_HOME")" "$GRADLE_USER_HOME" > "$HOME/modes"
exit 7
""")
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertEqual(result.returncode, 7, result.stderr)
        self.assertEqual((self.home / "modes").read_text().split(), ["700", "700"])

    def test_the_combined_transform_budget_blocks_publication(self) -> None:
        self.installed_checkout()
        self.command("gradlew", """
for version in 9.9 9.10; do
  dir="$GRADLE_USER_HOME/caches/$version/transforms"
  mkdir -p "$dir"
  truncate -s 1400000000 "$dir/artifact"
done
""")
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("TRANSFORM_BUDGET_EXCEEDED", result.stderr)
        self.assertFalse((self.root / "output/seed/manifest.json").exists())

    def test_a_missing_compiler_dependency_stops_production_before_packaging(self) -> None:
        checkout = self.installed_checkout()
        self.command("gradlew", """
echo "$PWD $JAVA_HOME $GRADLE_USER_HOME $*" >> "$HOME/../calls"
exit 7
""")
        shutil.copy2(self.bin / "gradlew", self.source)
        result = self.produce()
        self.assertEqual(result.returncode, 7, result.stderr)
        self.assertEqual(
            self.calls_made()[-1],
            f"{checkout} /runtime/host/jbr {self.home}/.local/share/kast-workspaces/shared/gradle "
            "--no-daemon --configuration-cache --dry-run :cli:installDist",
        )
        self.assertFalse((self.root / "output/seed/manifest.json").exists())

    def test_an_existing_store_cannot_become_the_next_seed(self) -> None:
        store = self.home / ".local/share/kast-workspaces"
        store.mkdir(parents=True)
        result = self.produce()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("STORE_EXISTS", result.stderr)
        self.assertFalse(self.calls.exists())

    def test_install_waits_until_the_catalog_lists_the_build(self) -> None:
        self.catalog_after(2)
        result = self.produce()
        self.assertEqual(result.returncode, 7, result.stderr)
        self.assertEqual(result.stderr.count("CATALOG_WAIT"), 2)
        curl = "curl https://raw.githubusercontent.com/amichne/kast/developer-latest/builds.json"
        self.assertEqual(
            self.calls_made(),
            [curl, "sleep 30", curl, "sleep 30", curl, f"install --commit {BUILD}"],
        )

    def test_a_build_the_catalog_never_lists_is_not_installed(self) -> None:
        self.catalog_after(20)
        result = self.produce()
        self.assertEqual(result.returncode, 4)
        self.assertIn("BUILD_NOT_CATALOGUED", result.stderr)
        self.assertEqual(self.calls_made().count("sleep 30"), 19)
        self.assertFalse(any(call.startswith("install") for call in self.calls_made()))


@unittest.skipUnless(shutil.which("sha256sum") and os.uname().sysname == "Linux", "Linux seed tools")
class SeedLayersTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="seed layers ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.modules = self.root / "caches/modules-2"
        self.modules.mkdir(parents=True)

    def shell(self, command: str) -> str:
        return subprocess.check_output(
            ["bash", "-euo", "pipefail", "-c", 'source "$1"; source "$2"; ' + command,
             "layers", SCRIPT.parent / "settings.sh", SCRIPT.parent / "layers.sh"],
            cwd=self.root,
            env={"HOME": "/root", "PATH": os.environ["PATH"]},
            text=True,
        ).strip()

    def fingerprint(self) -> str:
        return self.shell("seed_fingerprint . caches/modules-2")

    def test_seed_container_uses_only_a_matching_development_image(self) -> None:
        image = self.root / "config/cloud-session/image"
        image.parent.mkdir(parents=True)
        image.write_text('#!/bin/bash\necho current\n')
        image.chmod(0o755)
        command = """
docker() {
  case $1 in
    pull) [[ $state != unavailable ]] ;;
    image) printf '[{"Config":{"Labels":{"io.kast.inputs":"%s"}}}]' "$state" ;;
    *) return 1 ;;
  esac
}
for state in current stale unavailable; do cloud_seed_container_base; done
"""
        current, stale, unavailable = self.shell(command).splitlines()
        self.assertRegex(current, r"^ghcr.io/amichne/kast-dev@sha256:[0-9a-f]{64}$")
        self.assertEqual(stale, self.shell('echo "$CLOUD_SEED_BASE"'))
        self.assertEqual(unavailable, stale)

    def test_order_and_directory_times_do_not_change_the_fingerprint(self) -> None:
        files = [self.modules / "a jar", self.modules / "b\njar"]
        for path in files:
            path.write_bytes(b"same")
            os.utime(path, (10, 10))
        first = self.fingerprint()
        for path in files:
            path.unlink()
        for path in reversed(files):
            path.write_bytes(b"same")
            os.utime(path, (10, 10))
        os.utime(self.modules, (20, 20))
        self.assertEqual(self.fingerprint(), first)

    def test_library_content_mode_and_timestamp_each_invalidate_reuse(self) -> None:
        jar = self.modules / "library.jar"
        jar.write_bytes(b"old")
        jar.chmod(0o644)
        os.utime(jar, (10, 10))
        original = self.fingerprint()
        os.utime(jar, (11, 11))
        self.assertNotEqual(self.fingerprint(), original)
        os.utime(jar, (10, 10))
        jar.chmod(0o600)
        self.assertNotEqual(self.fingerprint(), original)
        jar.chmod(0o644)
        jar.write_bytes(b"new")
        os.utime(jar, (10, 10))
        self.assertNotEqual(self.fingerprint(), original)
        jar.unlink()
        self.assertNotEqual(self.fingerprint(), original)

    def test_changed_modules_replace_only_their_slot_and_keep_the_index_last(self) -> None:
        self.shell("""
mkdir -p baseline layers/modules/root/.gradle layers/rest/root/.gradle seed
seed_baseline > baseline/image
touch baseline/distribution.reuse baseline/transforms.reuse
echo jar > layers/modules/root/.gradle/library.jar
touch -d @42 layers/modules/root/.gradle/library.jar
echo data > layers/rest/root/.gradle/metadata
echo zip > seed/kast-index.zip
echo '{"sourceRevision":"rev","kastCommit":"build"}' > seed/manifest.json
seed_delta_build "$PWD"
regctl() { printf '%s\\n' "$@" > invocation; }
seed_delta_assemble "$PWD" ocidir:///temporary/layout rev
""")
        args = (self.root / "invocation").read_text().splitlines()
        self.assertEqual(args[:5], ["image", "mod", "ocidir:///temporary/layout:base", "--create", "ocidir:///temporary/layout:update"])
        removed = [args[i + 1] for i, arg in enumerate(args) if arg == "--layer-rm-index"]
        added = [args[i + 1] for i, arg in enumerate(args) if arg == "--layer-add"]
        self.assertEqual(removed, ["1", "3", "4"])
        self.assertEqual(added, ["tar=delta/modules.tar", "tar=delta/rest.tar", "tar=delta/index.tar"])
        self.assertIn("org.opencontainers.image.revision=rev", args)
        self.assertIn("io.github.amichne.kast.seed.kast-commit=build", args)
        with tarfile.open(self.root / "delta/modules.tar") as layer:
            jar = layer.getmember("root/.gradle/library.jar")
            self.assertEqual((jar.mtime, jar.uid, jar.gid), (42, 0, 0))
            self.assertEqual(layer.getmember("root/.gradle").mtime, 1)
        with tarfile.open(self.root / "delta/index.tar") as layer:
            self.assertEqual(layer.getmember(INDEX).mtime, 1)


class LayoutTest(unittest.TestCase):
    def test_each_home_selects_its_own_tag(self) -> None:
        for home, user, tag in (("/root", "root", "latest"), ("/home/ubuntu", "ubuntu", "latest-ubuntu")):
            with self.subTest(home=home):
                observed = subprocess.check_output(
                    ["bash", "-c", 'source "$1"; echo "$CLOUD_SEED_USER $CLOUD_SEED_HOME latest$CLOUD_SEED_SUFFIX"',
                     "layout", SCRIPT.parent / "settings.sh"],
                    env={"HOME": home, "GITHUB_REPOSITORY": "amichne/kast"},
                    text=True,
                )
                self.assertEqual(observed.strip(), f"{user} {home} {tag}")


class PushRetryTest(unittest.TestCase):
    """Push through cloud_seed_push in settings.sh against a stub docker command."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast seed push ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.calls = self.root / "calls"
        sleep = self.bin / "sleep"
        sleep.write_text(f'#!/usr/bin/env bash\necho "sleep $*" >> "{self.calls}"\n')
        sleep.chmod(0o755)

    def push_failing(self, failures: int) -> subprocess.CompletedProcess[str]:
        return self.failing("docker", "cloud_seed_push", failures, "unknown blob")

    def failing(self, tool: str, function: str, failures: int, reason: str) -> subprocess.CompletedProcess[str]:
        """The command fails this many times. After that it succeeds and prints one document."""
        count = self.root / "count"
        command = self.bin / tool
        command.write_text(
            f"""#!/usr/bin/env bash
echo "{tool} $*" >> "{self.calls}"
n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 ))
echo "$n" > "{count}"
(( n > {failures} )) || {{ echo "{reason}" >&2; exit 1; }}
printf 'document'
"""
        )
        command.chmod(0o755)
        settings = SCRIPT.parent / "settings.sh"
        return subprocess.run(
            ["bash", "-c", f'set -euo pipefail; source "$1"; {function} "$2"', "seed", settings, "seed:abc"],
            env={"GITHUB_REPOSITORY": "amichne/kast", "PATH": f"{self.bin}:{os.environ['PATH']}"},
            text=True,
            capture_output=True,
            check=False,
        )

    def test_a_failed_push_is_tried_again(self) -> None:
        result = self.push_failing(2)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr.count("PUSH_RETRY"), 2)
        self.assertEqual(
            self.calls.read_text().splitlines(),
            ["docker push seed:abc", "sleep 30"] * 2 + ["docker push seed:abc"],
        )

    def test_three_failed_pushes_fail_the_task(self) -> None:
        result = self.push_failing(3)
        self.assertEqual(result.returncode, 1)
        self.assertIn("PUSH_FAILED", result.stderr)
        self.assertEqual(self.calls.read_text().splitlines().count("docker push seed:abc"), 3)

    def test_a_false_absent_manifest_is_read_again(self) -> None:
        result = self.failing("regctl", "cloud_seed_manifest", 3, "MANIFEST_UNKNOWN")
        self.assertEqual((result.returncode, result.stdout), (0, "document"), result.stderr)
        self.assertEqual(
            [call for call in self.calls.read_text().splitlines() if call.startswith("sleep")],
            ["sleep 1", "sleep 2", "sleep 4"],
        )

    def test_an_absent_manifest_fails_after_four_reads(self) -> None:
        result = self.failing("regctl", "cloud_seed_manifest", 4, "MANIFEST_UNKNOWN")
        self.assertEqual((result.returncode, result.stdout), (1, ""))
        self.assertEqual(self.calls.read_text().count("regctl manifest get seed:abc --format raw-body"), 4)
