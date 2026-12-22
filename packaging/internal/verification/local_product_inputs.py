"""Prepare contributor-only macOS installation inputs, never release qualification.

Uses genuine component-qualified native archives. Only release acquisition is
virtualized. The unexercised target and Actions producer IDs are schema fixtures;
their payloads do not exist, so these inputs cannot be a sealed release candidate.
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import tarfile
import zipfile
from dataclasses import asdict
from pathlib import Path

import managed_release as product
from composition_platform import HostPlatform


def encoded(record: product.ProductRecord) -> bytes:
    return (json.dumps(asdict(record), separators=(",", ":")) + "\n").encode()


def fixture_record(
    version: str, revision: str, tree: str, native: product.ProductTarget, receipt: object
) -> product.ProductRecord:
    if (
        native.target != HostPlatform.MACOS_ARM64.value
        or native.runtimeBase is not None
        or not product.mapping(receipt)
        or receipt.get("qualification") != "COMPLETE"
        or receipt.get("sourceRevision") != revision
        or receipt.get("bundleSha256") != native.bundle.sha256
        or not product.native_receipt_matches(native, receipt)
    ):
        raise ValueError("exact full native component qualification required")
    other = "linux-x86_64"
    bundle = product.ProductAsset(f"kast-composed-setup-v{version}-{other}.tar.gz", "0" * 64, 1)
    runtime = product.ProductAsset(f"kast-runtime-v{version}-{other}.zip", "0" * 64, 1)
    placeholder = product.ProductTarget(
        other,
        native.inputs,
        bundle,
        runtime,
        product.NativeQualification(
            product.ProductAsset(f"qualification-{other}.json", "0" * 64, 1),
            product.ProductProducer(1, 1, ".github/workflows/composed-linux.yml"),
            bundle.sha256,
            runtime.sha256,
            "0" * 64,
        ),
    )
    record = product.ProductRecord(
        2,
        product.REPOSITORY,
        revision,
        tree,
        version,
        product.ProductProducer(1, 1, ".github/workflows/ci.yml"),
        (placeholder, native),
    )
    if product.decode_product_record(encoded(record)) != record:
        raise ValueError("local schema fixture rejected")
    return record


def asset(path: Path, name: str) -> product.ProductAsset:
    if path.is_symlink() or not path.is_file():
        raise ValueError("regular native input required")
    return product.ProductAsset(name, product.file_digest(path), path.stat().st_size)


def prepare_inputs(
    bundle: Path, runtime: Path, qualification: Path, work: Path
) -> product.ProductRecord:
    from generate_bootstrap import source_file

    with zipfile.ZipFile(runtime) as archive:
        raw = product.document(archive.read("manifest.json"))
        if not product.mapping(raw) or not isinstance(version := raw.get("version"), str):
            raise ValueError("native runtime identity missing")
        from managed_product import runtime_manifest

        metadata = runtime_manifest(
            archive.read("manifest.json"), version, HostPlatform.MACOS_ARM64
        )
        java = hashlib.sha256(
            archive.read("host/Kast.app/Contents/jbr/Contents/Home/release")
        ).hexdigest()
    directory = work / "inputs"
    payload = directory / "payload"
    payload.mkdir(parents=True)
    with tarfile.open(bundle, "r|gz") as archive:
        control_name = f"setup-kast/assets/kast-control-v{version}-macos-aarch64.tar.gz"
        for member in archive:
            if member.name == control_name and member.isfile():
                source = archive.extractfile(member)
                assert source is not None
                with source, (work / "control.tar.gz").open("xb") as output:
                    shutil.copyfileobj(source, output)
                break
        else:
            raise ValueError("native Control archive missing")
    coordinator = work / "coordinator"
    if isinstance(product.extract_control(work / "control.tar.gz", coordinator), product.Failure):
        raise ValueError("native Control rejected")
    identity = product.document((coordinator / "share/kast/build-identity.json").read_bytes())
    if (
        not product.mapping(identity)
        or identity.get("version") != version
        or not product.revision(revision := identity.get("sourceRevision"))
        or not product.revision(tree := identity.get("sourceTree"))
    ):
        raise ValueError("native Control identity rejected")
    receipt = product.document(qualification.read_bytes())
    native = product.ProductTarget(
        HostPlatform.MACOS_ARM64.value,
        product.ProductInputs(
            java,
            "0" * 64,
            product.file_digest(source_file("composition_recipe.py")),
            metadata.distributionSha256,
        ),
        asset(bundle, f"kast-composed-setup-v{version}-macos-aarch64.tar.gz"),
        asset(runtime, f"kast-runtime-v{version}-macos-aarch64.zip"),
        product.NativeQualification(
            asset(qualification, "qualification-macos-aarch64.json"),
            product.ProductProducer(1, 1, ".github/workflows/composed-linux.yml"),
            product.file_digest(bundle),
            product.file_digest(runtime),
            product.file_digest(coordinator / "share/kast/libexec/kast-management"),
        ),
    )
    record = fixture_record(version, revision, tree, native, receipt)
    for source, target in (
        (bundle, native.bundle),
        (runtime, native.runtime),
        (qualification, native.qualification.receipt),
    ):
        # Read-only fixture inputs; production admission makes its own regular copies.
        os.link(source, payload / target.name)
    _ = (directory / "build-record.json").write_bytes(encoded(record))
    return record
