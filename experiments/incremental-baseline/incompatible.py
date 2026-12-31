"""Ask Kast for its plan of a baseline that differs from this machine in one fact.

    incompatible.py --base LAYOUT --checkout DIR --out DIR

Each case rewrites one field of the manifest and every digest above it, so only the compatibility check can refuse it.
The plan runs on a machine without a baseline and writes nothing. LAB settings are those of lab.py.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import cast

from lab import LabError, Machine
from scenarios import Kind

type Document = dict[str, object]

GRADLE = frozenset(Kind) - {Kind.INDEX}


def part(document: Document, name: str) -> Document:
    return cast(Document, document[name])


@dataclass(frozen=True, slots=True)
class Case:
    edit: Callable[[Document], None]
    observation: str
    # The reason of each component that must not be restored.
    refused: dict[Kind, str]


def everywhere(reason: str) -> dict[Kind, str]:
    return dict.fromkeys(Kind, reason)


def change(section: str, field: str, value: str) -> Callable[[Document], None]:
    return lambda manifest: part(manifest, section).__setitem__(field, value)


def root(field: str, value: object) -> Callable[[Document], None]:
    return lambda manifest: manifest.__setitem__(field, value)


def home(manifest: Document) -> None:
    paths = part(manifest, "paths")
    paths.update({name: str(value).replace("/home/", "/other/") for name, value in paths.items()})


def gradle(manifest: Document) -> None:
    release = part(manifest, "gradle")
    version = str(release["version"])
    release.update({"version": "9.9.3", "distributionUrl": str(release["distributionUrl"]).replace(version, "9.9.3")})


CASES: dict[str, Case] = {
    "equal": Case(lambda _: None, "COMPATIBLE", {}),
    # The IDE distribution holds the JDK that the Host runs on, so this case covers that JDK too.
    "ide": Case(change("storage", "distributionSha256", "0" * 64), "PARTLY_COMPATIBLE", {Kind.INDEX: "IDE_DISTRIBUTION"}),
    "index-schema": Case(root("indexFormat", 2), "PARTLY_COMPATIBLE", {Kind.INDEX: "INDEX_FORMAT"}),
    "architecture": Case(change("storage", "platform", "macos-aarch64"), "INCOMPATIBLE", everywhere("PLATFORM")),
    "store-path": Case(home, "PARTLY_COMPATIBLE", {Kind.TRANSFORMS: "GRADLE_HOME", Kind.INDEX: "STORE_ROOT"}),
    "gradle-version": Case(gradle, "INCOMPATIBLE", everywhere("GRADLE_VERSION") | {Kind.DISTRIBUTION: "GRADLE_DISTRIBUTION"}),
    "contradiction": Case(change("gradle", "version", "9.9.3"), "MANIFEST_INVALID", {}),
    "manifest-version": Case(root("schemaVersion", 2), "UNSUPPORTED_VERSION", {}),
    "manifest-field": Case(root("unknown", True), "MANIFEST_INVALID", {}),
}


def forge(base: Path, target: Path, edit: Callable[[Document], None], relayer: Callable[[Document], None] = lambda _: None) -> Path:
    """Copy a layout with one changed manifest, and with other layers in its image manifest if `relayer` sets them. The layers are links, because their bytes stay."""
    blobs = target / "blobs/sha256"
    blobs.mkdir(parents=True)
    for file in (base / "blobs/sha256").iterdir():
        os.link(file, blobs / file.name)
    _ = (target / "oci-layout").write_bytes((base / "oci-layout").read_bytes())

    def read(descriptor: Document) -> Document:
        return cast(Document, json.loads((blobs / str(descriptor["digest"]).removeprefix("sha256:")).read_text()))

    def store(document: Document, descriptor: Document) -> None:
        body = json.dumps(document, separators=(",", ":")).encode()
        name = hashlib.sha256(body).hexdigest()
        if not (blobs / name).exists():
            _ = (blobs / name).write_bytes(body)
        descriptor.update({"digest": f"sha256:{name}", "size": len(body)})

    index = cast(Document, json.loads((base / "index.json").read_text()))
    entry = cast(list[Document], index["manifests"])[0]
    image = read(entry)
    config = part(image, "config")
    manifest = read(config)
    edit(manifest)
    store(manifest, config)
    relayer(image)
    store(image, entry)
    _ = (target / "index.json").write_text(json.dumps(index))
    return target


def plan(machine: Machine, name: str, case: Case, base: Path, checkout: Path, out: Path) -> Document:
    layout = forge(base, out / "forged" / name, case.edit)
    ran = machine.run(
        name, "kast", "baseline", "plan", "--workspace", str(checkout), "--from", f"oci:{layout}", "--json", allow_failure=True
    )
    answer = ran.document()
    refused = {
        str(cast(Document, item["blob"])["kind"]): [str(reason["reason"]) for reason in cast(list[Document], item["rejections"])]
        for item in cast(list[Document], answer.get("candidates", []))
        if item["rejections"]
    }
    expected = answer.get("observation") == case.observation and all(
        reason in refused.get(str(kind), []) for kind, reason in case.refused.items()
    )
    result: Document = {
        "case": name, "asPredicted": expected, "observation": answer.get("observation"),
        "transferBytes": answer.get("transferBytes"), "refused": refused,
    }  # fmt: skip
    print(json.dumps(result), flush=True)
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("--base", "--checkout", "--out"):
        _ = parser.add_argument(name, type=Path, required=True)
    options = parser.parse_args()
    out, base, checkout = (cast(Path, path).resolve() for path in (options.out, options.base, options.checkout))
    with Machine("incompatible", out) as machine:
        results = [plan(machine, name, case, base, checkout, out) for name, case in CASES.items()]
    _ = (out / "incompatible.json").write_text(json.dumps(results, indent=1))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except LabError as error:
        print(error, file=sys.stderr)
        raise SystemExit(1) from None
