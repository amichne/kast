#!/usr/bin/env python3
"""Count what a registry receives when only the index of a baseline changed.

    publish.py --base LAYOUT --other LAYOUT --registry DIR --port N --out DIR

It joins the Gradle blobs of BASE with the index of OTHER, as a production does that starts from BASE. Then it pushes
BASE, the joined layout, OTHER and BASE again to a registry on this machine, and measures the files of the registry.
Programs on PATH: regctl, which the workflows use to push, and olareg, a registry that keeps its blobs in files.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import time
from pathlib import Path
from typing import cast

from incompatible import Document, forge
from lab import Layout
from scenarios import Kind


def join(base: Layout, other: Layout, target: Path) -> Path:
    """The layout of a producer that kept each Gradle file of `base` and wrote the index of `other`."""
    if target.exists():
        return target
    new = other.blobs[Kind.INDEX]
    rows = cast(list[Document], other.manifest["blobs"])
    row = next(row for row in rows if row["kind"] == Kind.INDEX)
    old = base.blobs[Kind.INDEX]

    def manifest(document: Document) -> None:
        blobs = cast(list[Document], document["blobs"])
        blobs[:] = [row if blob["kind"] == Kind.INDEX else blob for blob in blobs]

    def image(document: Document) -> None:
        for layer in cast(list[Document], document["layers"]):
            if layer["digest"] == old.digest:
                layer.update({"digest": new.digest, "size": new.bytes})

    _ = forge(base.directory, target, manifest, image)
    name = new.digest.replace(":", "/")
    (target / "blobs" / name).hardlink_to(other.directory / "blobs" / name)
    return target


def stored(registry: Path) -> int:
    return sum(path.stat().st_size for path in registry.rglob("*") if path.is_file())


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("--base", "--other", "--registry", "--out"):
        _ = parser.add_argument(name, type=Path, required=True)
    _ = parser.add_argument("--port", type=int, required=True)
    options = parser.parse_args()
    base, other = (Layout.open(cast(Path, path).resolve()) for path in (options.base, options.other))
    registry, out = cast(Path, options.registry).resolve(), cast(Path, options.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    joined = Layout.open(join(base, other, out / "joined"))
    host = f"localhost:{options.port}"
    server = subprocess.Popen(("olareg", "serve", "--dir", str(registry), "--port", str(options.port)), stderr=subprocess.DEVNULL)
    try:
        time.sleep(1)
        _ = subprocess.run(("regctl", "registry", "set", "--tls", "disabled", host), check=True)
        for name, layout in (("base", base), ("new index", joined), ("clean production", other), ("base again", base)):
            entry = cast(list[Document], json.loads((layout.directory / "index.json").read_text())["manifests"])[0]
            before, started = stored(registry), time.monotonic()
            source = f"ocidir://{layout.directory}@{entry['digest']}"
            _ = subprocess.run(("regctl", "image", "copy", source, f"{host}/baseline:test"), check=True, stdout=subprocess.DEVNULL)
            total = sum(blob.bytes for blob in layout.blobs.values())
            print(json.dumps({
                "push": name, "layoutBytes": total, "receivedBytes": stored(registry) - before,
                "seconds": round(time.monotonic() - started, 1),
            }))  # fmt: skip
    finally:
        server.terminate()
        _ = server.wait()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
