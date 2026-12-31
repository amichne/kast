"""Exercise promotion and retention of cloud seeds against a local registry and package list."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]
SEED = ROOT / "config/cloud-seed"
WORKFLOW = yaml.safe_load((ROOT / ".github/workflows/cloud-seed.yml").read_text())
MEDIA = "application/vnd.docker.distribution.manifest.v2+json"
HOMES = {"latest": "/root", "latest-ubuntu": "/home/ubuntu", "ubuntu": "/home/ubuntu", "other": "/home/ubuntu"}
LAYOUTS = {"latest": "CLOUD_SEED_ROOT_DIGEST", "latest-ubuntu": "CLOUD_SEED_UBUNTU_DIGEST"}

# Serves the files under $REGISTRY by reference and records each write.
CURL = r"""#!/usr/bin/env bash
set -eu
url=${!#}; output=; write=; code=; data=
while (( $# )); do
  case $1 in
    -o) output=$2; shift ;;
    -w) code=1; shift ;;
    -X) write=$2; shift ;;
    --data-binary) data=${2#@}; shift ;;
    *) ;;
  esac
  shift
done
if [[ $url == */token\?* ]]; then echo '{"token":"fixture"}'; exit; fi
file=$REGISTRY/${url##*/}
if [[ -n $write ]]; then
  echo "$write ${url##*/}" >> "$REGISTRY/writes"
  cp "$data" "$file"
  exit
fi
if [[ ${REGISTRY_STATUS:-} ]]; then echo -n "$REGISTRY_STATUS"; exit; fi
# Each reference is first unknown FALSE_404 times, although the registry has it.
misses=$REGISTRY/../misses-${url##*/}
echo >> "$misses"
if (( $(wc -l < "$misses") <= ${FALSE_404:-0} )); then
  [[ -n $code ]] || exit 22
  echo -n 404
  exit
fi
if [[ -f $file ]]; then cp "$file" "$output"; [[ -z $code ]] || echo -n 200; exit; fi
[[ -n $code ]] || exit 22
echo -n 404
"""

GH = r"""#!/usr/bin/env bash
set -eu
if [[ $2 == --method ]]; then
  [[ ${4##*/} != "${UNDELETABLE:-}" ]] || exit 1
  echo "${4##*/}" >> "$REGISTRY/deleted"
  exit
fi
page=${2##*page=}
jq -c --argjson page "$page" '.[($page - 1) * 100 : $page * 100]' "$REGISTRY/versions.json"
"""


@unittest.skipUnless(all(shutil.which(cmd) for cmd in ("git", "jq", "sha256sum")), "requires git, jq and sha256sum")
class PublicationTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast seed publication ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.registry = self.root / "registry"
        self.registry.mkdir()
        self.checkout = self.root / "checkout"
        self.checkout.mkdir()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        for name, body in (("curl", CURL), ("gh", GH), ("sleep", "#!/bin/sh\n")):
            (self.bin / name).write_text(body)
            (self.bin / name).chmod(0o755)
        self.git("init", "-q", "-b", "main")
        self.commits = [self.commit(str(number)) for number in range(3)]

    def git(self, *args: str) -> str:
        identity = ("-c", "user.name=Test", "-c", "user.email=test@example.org", "-c", "commit.gpgsign=false")
        return subprocess.check_output(["git", *identity, *args], cwd=self.checkout, text=True).strip()

    def commit(self, message: str) -> str:
        self.git("commit", "-q", "--allow-empty", "-m", message)
        return self.git("rev-parse", "HEAD")

    def store(self, data: bytes) -> str:
        digest = "sha256:" + hashlib.sha256(data).hexdigest()
        (self.registry / digest).write_bytes(data)
        return digest

    def seed(self, revision: str, layout: str) -> str:
        labels = {"org.opencontainers.image.revision": revision, "io.github.amichne.kast.seed.home": HOMES[layout]}
        config = self.store(json.dumps({"config": {"Labels": labels}}).encode())
        return self.store(json.dumps({"mediaType": MEDIA, "config": {"digest": config}, "layers": []}).encode())

    def tag(self, name: str, digest: str) -> None:
        shutil.copy2(self.registry / digest, self.registry / name)

    def holds(self, name: str) -> str | None:
        file = self.registry / name
        return "sha256:" + hashlib.sha256(file.read_bytes()).hexdigest() if file.exists() else None

    def publish(self, operation: str, **settings: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [SEED / "publish", operation],
            cwd=self.checkout,
            env={
                "HOME": str(self.root),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "REGISTRY": str(self.registry),
                "GITHUB_ACTOR": "fixture",
                "GH_TOKEN": "fixture",
                "GITHUB_REPOSITORY": "amichne/kast",
                **settings,
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def promote(self, revision: str, **settings: str) -> tuple[subprocess.CompletedProcess[str], dict[str, str]]:
        self.git("checkout", "-q", "--detach", revision)
        digests = {tag: self.seed(revision, tag) for tag in LAYOUTS}
        chosen = {variable: digests[tag] for tag, variable in LAYOUTS.items()}
        return self.publish("promote", **{**chosen, **settings}), digests

    def test_the_first_promotion_creates_both_tags(self) -> None:
        result, digests = self.promote(self.commits[1])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual({tag: self.holds(tag) for tag in LAYOUTS}, digests)

    def test_a_false_404_neither_moves_a_tag_backwards_nor_stops_a_promotion(self) -> None:
        _, newest = self.promote(self.commits[2])
        for mark in self.root.glob("misses-*"):
            mark.unlink()
        result, _ = self.promote(self.commits[1], FALSE_404="2")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PROMOTION_SUPERSEDED", result.stdout)
        self.assertEqual({tag: self.holds(tag) for tag in LAYOUTS}, newest)

    def test_a_late_run_of_an_older_commit_changes_no_tag(self) -> None:
        _, newest = self.promote(self.commits[2])
        (self.registry / "writes").unlink()
        result, _ = self.promote(self.commits[1])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PROMOTION_SUPERSEDED", result.stdout)
        self.assertEqual({tag: self.holds(tag) for tag in LAYOUTS}, newest)
        self.assertFalse((self.registry / "writes").exists())

    def test_a_layout_without_a_verified_digest_leaves_both_tags_alone(self) -> None:
        _, before = self.promote(self.commits[0])
        other = self.seed(self.commits[0], "other")
        swapped = self.seed(self.commits[1], "latest")
        for value, failure in (("", "DIGEST_MISSING"), ("sha256:" + "0" * 64, "SEED_MISSING"),
                               (other, "SEED_REVISION_MISMATCH"), (swapped, "SEED_LAYOUT_MISMATCH")):
            with self.subTest(failure=failure):
                result, _ = self.promote(self.commits[1], CLOUD_SEED_UBUNTU_DIGEST=value)
                self.assertEqual(result.returncode, 1)
                self.assertIn(failure, result.stderr)
                self.assertEqual({tag: self.holds(tag) for tag in LAYOUTS}, before)

    def test_a_newer_commit_behind_either_tag_stops_promotion(self) -> None:
        for tag in LAYOUTS:
            with self.subTest(tag=tag):
                for name in (*LAYOUTS, "writes"):
                    (self.registry / name).unlink(missing_ok=True)
                self.tag(tag, self.seed(self.commits[2], tag))
                result, _ = self.promote(self.commits[1])
                self.assertIn("PROMOTION_SUPERSEDED", result.stdout, result.stderr)
                self.assertFalse((self.registry / "writes").exists())

    def test_an_incomplete_history_stops_promotion(self) -> None:
        self.tag("latest", self.seed("9" * 40, "latest"))
        result, _ = self.promote(self.commits[1])
        self.assertEqual(result.returncode, 1)
        self.assertIn("HISTORY_MISSING", result.stderr)
        self.assertFalse((self.registry / "writes").exists())

    def test_a_registry_error_is_not_an_absent_tag(self) -> None:
        result, _ = self.promote(self.commits[1], REGISTRY_STATUS="503")
        self.assertEqual(result.returncode, 1)
        self.assertIn("REGISTRY_FAILED", result.stderr)
        self.assertFalse((self.registry / "writes").exists())

    def test_the_digest_names_the_bytes_behind_the_tag_of_this_layout(self) -> None:
        digest = self.seed(self.commits[2], "ubuntu")
        self.tag(f"{self.commits[2]}-ubuntu", digest)
        result = self.publish("digest", CLOUD_SEED_USER="ubuntu")
        self.assertEqual(result.stdout.strip(), f"ubuntu={digest}", result.stderr)
        self.assertEqual(self.publish("digest", CLOUD_SEED_USER="root").returncode, 1)

    def prune(self, versions: list[tuple[int, str, list[str], int]], **settings: str) -> tuple[subprocess.CompletedProcess[str], set[int]]:
        now = datetime.now(UTC)
        records = [
            {"id": number, "name": digest, "created_at": (now - timedelta(days=age)).strftime("%Y-%m-%dT%H:%M:%SZ"),
             "metadata": {"container": {"tags": tags}}}
            for number, digest, tags, age in versions
        ]
        (self.registry / "versions.json").write_text(json.dumps(records))
        result = self.publish("prune", **settings)
        deleted = self.registry / "deleted"
        return result, {int(line) for line in deleted.read_text().split()} if deleted.exists() else set()

    def pins(self) -> list[str]:
        script = 'source "$1"; echo "$root_pin $ubuntu_pin"'
        environment = {"CLOUD_SEED_REPOSITORY": "", "PATH": os.environ["PATH"]}
        return subprocess.check_output(["bash", "-c", script, "pins", SEED / "layers.sh"], env=environment, text=True).split()

    def test_only_versions_without_a_reason_are_deleted(self) -> None:
        root, ubuntu = self.pins()
        # Enough newer branch seeds to fill a page and to pass any limit on the number of versions.
        branch = [(1000 + n, f"sha256:{n:064x}", [f"{n:040x}"], 30) for n in range(1, 121)]
        result, deleted = self.prune([
            (1, root, [], 400),
            (2, ubuntu, ["f" * 40 + "-ubuntu"], 400),
            (3, "sha256:latest", ["latest", "e" * 40], 400),
            (4, "sha256:main", [self.commits[0]], 400),
            (5, "sha256:main-ubuntu", [f"{self.commits[0]}-ubuntu"], 400),
            (6, "sha256:young", ["d" * 40], 1),
            (7, "sha256:unknown", ["release-1"], 400),
            (8, "sha256:untagged", [], 400),
            *branch,
        ])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(deleted, {8, *(number for number, *_ in branch)})

    def test_the_limits_on_commits_and_age(self) -> None:
        root, ubuntu = self.pins()
        merged = self.git("commit-tree", "-p", self.commits[2], "-m", "side", "HEAD^{tree}")
        self.git("merge", "-q", "--no-ff", "-m", "merge", merged)
        main = [self.commit(f"main {number}") for number in range(11)]
        result, deleted = self.prune([
            (1, root, [], 400), (2, ubuntu, [], 400),
            (3, "sha256:side", [merged], 400), (4, "sha256:six", [], 6), (5, "sha256:eight", [], 8),
            *((100 + number, f"sha256:{number}", [commit], 400) for number, commit in enumerate(main)),
        ])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(deleted, {3, 5, 100})

    def test_a_pin_that_an_open_branch_proposes_is_kept(self) -> None:
        root, ubuntu = self.pins()
        proposed = "sha256:" + "7" * 64
        layers = self.checkout / "config/cloud-seed/layers.sh"
        layers.parent.mkdir(parents=True)
        layers.write_text(f"root_pin={proposed}\n")
        self.git("checkout", "-q", "-b", "refresh")
        self.git("add", ".")
        self.git("update-ref", "refs/remotes/origin/refresh", self.commit("pins"))
        self.git("checkout", "-q", "main")
        versions = [(1, root, [], 400), (2, ubuntu, [], 400), (3, proposed, ["a" * 40], 400), (4, "sha256:old", [], 400)]
        result, deleted = self.prune(versions)
        self.assertEqual((result.returncode, deleted), (0, {4}), result.stderr)

    def test_one_undeletable_or_repeated_version_does_not_keep_the_others(self) -> None:
        root, ubuntu = self.pins()
        old = [(number, f"sha256:{number}", [], 400) for number in (3, 4, 4, 5)]
        result, deleted = self.prune([(1, root, [], 400), (2, ubuntu, [], 400), *old], UNDELETABLE="3")
        self.assertEqual((result.returncode, deleted), (1, {4, 5}))
        self.assertEqual((self.registry / "deleted").read_text().split(), ["4", "5"])

    def test_an_absent_pin_stops_the_deletion(self) -> None:
        root, _ = self.pins()
        result, deleted = self.prune([(1, root, [], 400), (2, "sha256:old", [], 400)])
        self.assertEqual(result.returncode, 1)
        self.assertIn("PIN_MISSING", result.stderr)
        self.assertEqual(deleted, set())


class WorkflowTest(unittest.TestCase):
    def test_verification_and_promotion_use_the_digests_that_production_named(self) -> None:
        jobs = WORKFLOW["jobs"]
        self.assertEqual(
            jobs["verify"]["env"]["CLOUD_SEED_IMAGE"],
            "ghcr.io/amichne/kast-cloud-seed@${{ needs.seed.outputs[matrix.user] }}",
        )
        self.assertEqual(set(jobs["promote"]["needs"]), {"select", "seed", "verify"})
        for layout in ("root", "ubuntu"):
            self.assertEqual(jobs["seed"]["outputs"][layout], f"${{{{ steps.digest.outputs.{layout} }}}}")
        for job, ref in (("promote", "${{ needs.select.outputs.revision }}"), ("prune", "main")):
            checkout = jobs[job]["steps"][0]["with"]
            self.assertEqual((checkout["ref"], checkout["fetch-depth"]), (ref, 0), job)
        step = jobs["promote"]["steps"][-1]["env"]
        self.assertEqual(step["CLOUD_SEED_ROOT_DIGEST"], "${{ needs.seed.outputs.root }}")
        self.assertEqual(step["CLOUD_SEED_UBUNTU_DIGEST"], "${{ needs.seed.outputs.ubuntu }}")

    def test_only_main_promotes_and_no_run_on_main_is_cancelled(self) -> None:
        self.assertEqual(WORKFLOW["jobs"]["promote"]["if"], "github.ref == 'refs/heads/main'")
        self.assertEqual(WORKFLOW["jobs"]["prune"]["needs"], "promote")
        self.assertEqual(WORKFLOW["concurrency"]["cancel-in-progress"], "${{ github.ref != 'refs/heads/main' }}")

    def test_dependency_updates_never_hold_write_access(self) -> None:
        for name in ("cloud-seed", "dev-image"):
            workflow = yaml.safe_load((ROOT / f".github/workflows/{name}.yml").read_text())
            self.assertIn("dependabot/**", workflow[True]["push"]["branches-ignore"], name)


if __name__ == "__main__":
    unittest.main()
