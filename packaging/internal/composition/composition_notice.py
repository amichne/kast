"""State the origin of the composed runtime and where the source of its copyleft parts is.

The donor describes its own libraries and Java runtime, so an upgrade needs no new list here.
"""

import hashlib
import json
import re
from dataclasses import dataclass
from enum import StrEnum
from typing import Final

from managed_headless import object_fields, object_items

NOTICE_NAME: Final = "KAST-NOTICE.txt"
LIBRARIES: Final = "license/third-party-libraries.json"
# The donor ships this copy with the Kotlin compiler, in every runtime that Kast composes.
APACHE_LICENSE: Final = "plugins/Kotlin/kotlinc/license/LICENSE.txt"
_APACHE_SHA256: Final = "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
# The terms that a person read before Kast distributed this donor.
REVIEWED_BUILD_TERMS: Final = "1.3"
_BUILD_TERMS: Final = re.compile(
    r"JETBRAINS OPEN-SOURCE BUILD TERMS\s+Version ([0-9]+(?:\.[0-9]+)*), effective as of ([^\r\n]+)"
)
# These licenses give the recipient of a binary a right to the source of the component.
_SOURCE_LICENSE: Final = re.compile(r"(?:L?GPL|CDDL|EPL|MPL) ")
_JBR_VERSION: Final = re.compile(
    r'^JAVA_RUNTIME_VERSION="([0-9]+(?:\.[0-9]+)*)\+[0-9]+-b([0-9]+\.[0-9]+)"$', re.MULTILINE
)
# The library list gives the Java runtime of the platform line, not the build in this archive.
_JAVA_RUNTIME: Final = "JetBrains Runtime"


class NoticeFailure(StrEnum):
    INVALID_LIBRARIES = "INVALID_LIBRARIES"
    INVALID_JAVA_RUNTIME = "INVALID_JAVA_RUNTIME"
    UNREVIEWED_BUILD_TERMS = "UNREVIEWED_BUILD_TERMS"
    INVALID_APACHE_LICENSE = "INVALID_APACHE_LICENSE"


@dataclass(frozen=True, slots=True)
class NoticeRejected:
    reason: NoticeFailure


@dataclass(frozen=True, slots=True)
class SourceLibrary:
    name: str
    version: str
    license: str
    url: str


@dataclass(frozen=True, slots=True)
class DonorNotice:
    """The identity of the donor archive and the files that Kast writes into the runtime."""

    build: str
    archive_sha256: str
    origin: str
    generated: tuple[str, ...]


def source_libraries(data: bytes) -> tuple[SourceLibrary, ...] | NoticeRejected:
    """Read the donor's libraries whose license gives a right to source."""
    invalid = NoticeRejected(NoticeFailure.INVALID_LIBRARIES)
    try:
        raw: object = json.loads(data)
    except (json.JSONDecodeError, UnicodeDecodeError):
        return invalid
    if not object_items(raw):
        return invalid
    libraries: list[SourceLibrary] = []
    for item in raw:
        if not object_fields(item):
            return invalid
        name, version, terms, url = (item.get(key) for key in ("name", "version", "license", "url"))
        if not isinstance(name, str) or not isinstance(terms, str):
            return invalid
        if _SOURCE_LICENSE.match(terms) is None or name == _JAVA_RUNTIME:
            continue
        if not isinstance(version, str) or not isinstance(url, str):
            return invalid
        libraries.append(SourceLibrary(name, version, terms, url))
    return tuple(libraries) if libraries else invalid


def java_runtime_tag(release: str) -> str | NoticeRejected:
    """Name the JetBrainsRuntime tag of the `release` file in the donor's Java runtime."""
    found = _JBR_VERSION.search(release)
    if found is None:
        return NoticeRejected(NoticeFailure.INVALID_JAVA_RUNTIME)
    return f"jbr-release-{found.group(1)}b{found.group(2)}"


@dataclass(frozen=True, slots=True)
class DonorTexts:
    """The donor's own files that the notice reads or names."""

    libraries: bytes
    java_release: str
    build_terms: str
    apache_license: bytes


def build_terms_version(terms: str) -> str | NoticeRejected:
    """Name the terms in the donor's LICENSE.txt. A review precedes a donor with other terms."""
    found = _BUILD_TERMS.match(terms)
    if found is None or found.group(1) != REVIEWED_BUILD_TERMS:
        return NoticeRejected(NoticeFailure.UNREVIEWED_BUILD_TERMS)
    return f"version {found.group(1)} of {found.group(2)}"


def runtime_notice(donor: DonorNotice, texts: DonorTexts) -> str | NoticeRejected:
    selected = source_libraries(texts.libraries)
    if isinstance(selected, NoticeRejected):
        return selected
    tag = java_runtime_tag(texts.java_release)
    if isinstance(tag, NoticeRejected):
        return tag
    terms = build_terms_version(texts.build_terms)
    if isinstance(terms, NoticeRejected):
        return terms
    if hashlib.sha256(texts.apache_license).hexdigest() != _APACHE_SHA256:
        return NoticeRejected(NoticeFailure.INVALID_APACHE_LICENSE)
    generated = "\n".join(f"  {name}" for name in donor.generated)
    sources = "\n".join(
        f"  {item.name} {item.version}, {item.license}\n    {item.url}" for item in selected
    )
    return f"""Kast Analysis Host

Kast is not a JetBrains product. JetBrains does not endorse it or give support for it.

This runtime holds selected files of the open-source build {donor.build} of IntelliJ IDEA.
  {donor.origin}
  SHA-256 of the archive: {donor.archive_sha256}

The build is software under the Apache License 2.0. JetBrains publishes it with the JetBrains
Open-Source Build Terms, {terms}. They also cover data that the software
can send to JetBrains, feedback, liability and the law that applies. These files hold the terms:
  LICENSE.txt, the JetBrains Open-Source Build Terms
  {APACHE_LICENSE}, the Apache License 2.0
  NOTICE.txt, the copyright notice of the build
  {LIBRARIES}, the third-party libraries of the full build.
    This runtime holds some of them.

Kast copied the files of the build without changes. It replaced or added these files:
{generated}

Source code

JetBrains Runtime, GPL 2.0 with the Classpath Exception. The jbr directory holds its terms.
  https://github.com/JetBrains/JetBrainsRuntime/tree/{tag}

Some other libraries also have a license that gives you a right to their source code.
This list is for the full build:
{sources}
"""
