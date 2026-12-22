"""Controls for the pin refresh. They use an owned Git revision and never read a network source."""

from __future__ import annotations

import io
import subprocess
from pathlib import Path
from zipfile import ZipFile

import pytest

import inventory
import refresh as subject

ROOT = Path(__file__).resolve().parents[1]
ENTRY = "org/example/Node.kt"
PAYLOAD = b"package org.example\nclass Node\n"


def upstream(tmp_path: Path, files: dict[str, bytes]) -> subject.UpstreamRevision:
    checkout = tmp_path / "checkout"
    for path, payload in files.items():
        target = checkout / path
        target.parent.mkdir(parents=True, exist_ok=True)
        _ = target.write_bytes(payload)
    identity = ("-c", "user.name=control", "-c", "user.email=control@invalid")
    for arguments in (
        ("init", "-q"),
        ("add", "."),
        (*identity, "-c", "commit.gpgsign=false", "commit", "-q", "-m", "control"),
    ):
        _ = subprocess.run(["git", "-C", str(checkout), *arguments], check=True)
    return subject.UpstreamRevision(checkout, "HEAD")


def sources(payload: bytes) -> bytes:
    stream = io.BytesIO()
    with ZipFile(stream, "w") as output:
        output.writestr(ENTRY, payload)
    return stream.getvalue()


def classification(
    name: str, disposition: inventory.Disposition, line: int
) -> inventory.Classification:
    return inventory.Classification(
        element_id=name,
        disposition=disposition,
        reason="A reviewed reason",
        evidence=f"upstream/FirTree.kt#L{line}|kept",
        case_ids="",
    )


def element(name: str, line: int) -> inventory.Element:
    return inventory.Element(
        element_id=name,
        category=inventory.Category.EXPRESSION,
        property_name="control",
        source_line=line,
    )


def test_the_checked_in_pin_is_the_generated_form() -> None:
    pin = inventory.read_pin(ROOT)
    assert isinstance(pin, inventory.Accepted)
    assert subject.pin_toml(pin.value) == (ROOT / "pin.toml").read_bytes()


def test_source_map_names_the_one_upstream_path(tmp_path: Path) -> None:
    revision = upstream(
        tmp_path, {f"compiler/fir/tree/src/{ENTRY}": PAYLOAD, "docs/Node.kt": PAYLOAD}
    )
    (row,) = subject.source_map(revision, sources(PAYLOAD))
    assert row.source_path == f"compiler/fir/tree/src/{ENTRY}"
    assert revision.read(row.source_path) == PAYLOAD


@pytest.mark.parametrize("control", ["changed", "ambiguous"])
def test_source_map_rejects_unproved_sources(tmp_path: Path, control: str) -> None:
    files = {f"compiler/a/{ENTRY}": PAYLOAD, "README": b"control"}
    if control == "ambiguous":
        files[f"compiler/b/{ENTRY}"] = PAYLOAD
    published = PAYLOAD if control == "ambiguous" else PAYLOAD + b"// changed\n"
    with pytest.raises(subject.RefreshError) as rejected:
        _ = subject.source_map(upstream(tmp_path, files), sources(published))
    assert rejected.value.issues[0].code == inventory.Code.SOURCE_PROVENANCE_REJECTED


def test_reviewed_dispositions_carry_and_new_elements_start_unsupported() -> None:
    recorded = (
        classification("FirKept", inventory.Disposition.TRAVERSAL_ONLY, 1),
        classification("FirGone", inventory.Disposition.UNSUPPORTED, 2),
    )
    kept, new = subject.carried_classifications(
        (element("FirKept", 7), element("FirNew", 9)), recorded
    )
    assert kept.disposition == inventory.Disposition.TRAVERSAL_ONLY
    assert kept.evidence == "upstream/FirTree.kt#L7|kept"
    assert (new.element_id, new.disposition) == ("FirNew", inventory.Disposition.UNSUPPORTED)
    with pytest.raises(subject.RefreshError):
        _ = subject.carried_classifications((element("FirNew", 9),), recorded)


def test_a_rejected_refresh_changes_no_file(tmp_path: Path) -> None:
    root = tmp_path / "coverage"
    root.mkdir()
    for name in ("pin.toml", "inventory.tsv"):
        _ = (root / name).write_bytes((ROOT / name).read_bytes())
    before = {path.name: path.read_bytes() for path in root.iterdir()}
    report = subject.refresh(
        subject.RefreshRequest(
            root=root,
            catalogue=ROOT / "tooling" / "fixtures/recorded-catalogue.toml",
            kotlin_checkout=tmp_path / "absent",
            revision="HEAD",
            idea_home=tmp_path / "absent",
            fir_release=tmp_path / "absent",
            javap=Path("javap"),
        )
    )
    assert report.status == "FAIL"
    assert {item.code for item in report.issues} == {inventory.Code.UNREADABLE}
    assert {path.name: path.read_bytes() for path in root.iterdir()} == before
