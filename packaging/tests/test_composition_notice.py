"""The runtime names the source of each donor component whose license gives a right to it."""

import json

import pytest

from composition_notice import (
    DonorNotice,
    NoticeFailure,
    NoticeRejected,
    java_runtime_tag,
    runtime_notice,
    source_libraries,
)

RELEASE = 'IMPLEMENTOR="JetBrains s.r.o."\nJAVA_RUNTIME_VERSION="25.0.5.1+1-b635.102"\nLIBC="gnu"\n'
DONOR = DonorNotice("263.1", "a" * 64, "https://example.org/build/", ("product-info.json",))


def library(name: str, terms: str) -> dict[str, str]:
    return {
        "name": name,
        "url": f"https://example.org/{name}",
        "version": "1.0",
        "license": terms,
        "licenseUrl": "https://example.org/license",
    }


def libraries(*items: dict[str, str]) -> bytes:
    return json.dumps(items).encode()


def test_only_licenses_with_a_right_to_source_are_named() -> None:
    selected = source_libraries(
        libraries(
            library("trove", "LGPL 2.1"),
            library("jdi", "GPL 2.0 + Classpath"),
            library("jaxb", "CDDL 1.1"),
            library("mvstore", "EPL 1.0"),
            library("public-suffix", "MPL 2.0"),
            library("commons", "Apache 2.0"),
            library("asm", "BSD 3-Clause"),
            library("JetBrains Runtime", "GPL 2.0 + Classpath"),
        )
    )
    assert not isinstance(selected, NoticeRejected)
    assert [item.name for item in selected] == ["trove", "jdi", "jaxb", "mvstore", "public-suffix"]


def test_the_notice_names_the_donor_the_written_files_and_each_source() -> None:
    notice = runtime_notice(DONOR, libraries(library("trove", "LGPL 2.1")), RELEASE)
    assert isinstance(notice, str)
    assert "  https://example.org/build/\n  SHA-256 of the archive: " + "a" * 64 in notice
    assert "\n  product-info.json\n" in notice
    assert "/JetBrainsRuntime/tree/jbr-release-25.0.5.1b635.102\n" in notice
    assert "  trove 1.0, LGPL 2.1\n    https://example.org/trove\n" in notice


@pytest.mark.parametrize("data", [b"{", b"{}", b"[]", b'[{"name": "trove"}]', b"[1]"])
def test_a_library_list_without_its_known_shape_is_rejected(data: bytes) -> None:
    assert source_libraries(data) == NoticeRejected(NoticeFailure.INVALID_LIBRARIES)


def test_a_java_runtime_without_a_jetbrains_build_number_is_rejected() -> None:
    assert java_runtime_tag('JAVA_RUNTIME_VERSION="25.0.5.1+2-LTS"\n') == NoticeRejected(
        NoticeFailure.INVALID_JAVA_RUNTIME
    )
