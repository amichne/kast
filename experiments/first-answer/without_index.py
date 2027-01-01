"""Make a baseline that restores only the Gradle files, from a baseline that also has an index.

    python3 without_index.py --platform linux-x86_64 FULL_LAYOUT NEW_LAYOUT

Both are OCI layouts. Kast has no option to restore some components, and it accepts a baseline without an index. The
archives of the new layout are the same bytes as those of the full one, so the index is the only difference.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
from collections.abc import Mapping
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "host-work"))  # The strict JSON readers have one copy.

from decoding import ContractError, as_list, as_object, decode, text

PLATFORM = "io.github.amichne.kast.baseline.platform"
INDEX = "WORKSPACE_INDEX"


def blob(layout: Path, digest: str) -> Path:
    algorithm, _, name = digest.partition(":")
    return layout / "blobs" / algorithm / name


def read(layout: Path, descriptor: Mapping[str, object]) -> Mapping[str, object]:
    digest = text(descriptor, "digest", "descriptor")
    body = blob(layout, digest).read_bytes()
    if "sha256:" + hashlib.sha256(body).hexdigest() != digest:
        raise ContractError(f"{digest}: the file has other bytes")
    return as_object(decode(body.decode(), digest), digest)


def write(layout: Path, descriptor: Mapping[str, object], document: Mapping[str, object]) -> dict[str, object]:
    """Store the changed document, and return its descriptor with the new digest and size."""
    body = json.dumps(document, separators=(",", ":")).encode()
    digest = "sha256:" + hashlib.sha256(body).hexdigest()
    blob(layout, digest).write_bytes(body)
    return {**descriptor, "digest": digest, "size": len(body)}


def without_index(full: Path, new: Path, descriptor: Mapping[str, object]) -> dict[str, object]:
    manifest = read(full, descriptor)
    settings = as_object(manifest["config"], "config")
    baseline = read(full, settings)
    blobs = [as_object(item, "blobs") for item in as_list(baseline["blobs"], "blobs")]
    index = {text(item, "digest", "blobs") for item in blobs if text(item, "kind", "blobs") == INDEX}
    if len(index) != 1:
        raise ContractError(f"the baseline has {len(index)} archives of kind {INDEX}, and one is required")
    layers = [as_object(item, "layers") for item in as_list(manifest["layers"], "layers")]
    kept = [item for item in layers if item["digest"] not in index]
    for item in kept:
        digest = text(item, "digest", "layers")
        shutil.copyfile(blob(full, digest), blob(new, digest))
    changed = write(new, settings, {**baseline, "blobs": [item for item in blobs if item["digest"] not in index]})
    return write(new, descriptor, {**manifest, "config": changed, "layers": kept})


def main() -> int:
    parser = argparse.ArgumentParser(description="Make a baseline that restores only the Gradle files.")
    parser.add_argument("--platform", required=True, help="the platform to keep, such as linux-x86_64")
    parser.add_argument("full", type=Path)
    parser.add_argument("new", type=Path)
    arguments = parser.parse_args()
    root = as_object(decode((arguments.full / "index.json").read_text(), "index.json"), "index.json")
    found = [
        item for item in (as_object(entry, "manifests") for entry in as_list(root["manifests"], "manifests"))
        if as_object(item["annotations"], "annotations").get(PLATFORM) == arguments.platform
    ]
    if not found:
        raise ContractError(f"index.json has no manifest with {PLATFORM} = {arguments.platform}")
    (arguments.new / "blobs/sha256").mkdir(parents=True)
    shutil.copyfile(arguments.full / "oci-layout", arguments.new / "oci-layout")
    changed = {**root, "manifests": [without_index(arguments.full, arguments.new, item) for item in found]}
    body = json.dumps(changed, separators=(",", ":")).encode()
    (arguments.new / "index.json").write_bytes(body)
    print(f"sha256:{hashlib.sha256(body).hexdigest()}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
