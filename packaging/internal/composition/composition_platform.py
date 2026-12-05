"""Pinned native donor layouts cannot mix archive or CPU identities.

This module also declares the IntelliJ platform lines, once for Python and Kotlin.
`generate_platform_lines.py` projects them into Kotlin; run
`mise run generated --write platform-lines` after changing them.
"""

import re
from dataclasses import dataclass
from enum import StrEnum
from typing import Final, assert_never


class PlatformLine(StrEnum):
    """An IntelliJ platform release line that a Kast product has been composed on."""

    IDEA_262 = "262"
    IDEA_263 = "263"


# The line a new product is composed and launched on.
LAUNCH_PLATFORM_LINE: Final = PlatformLine.IDEA_263
# The lines an installed product may already carry. Each stays readable, so that the product can
# be upgraded, stopped, retired and uninstalled. The launch line is always one of them.
RECORDED_PLATFORM_LINES: Final = (PlatformLine.IDEA_262, PlatformLine.IDEA_263)

_PLATFORM_BUILD = re.compile(r"([0-9]+)\.[0-9]+(?:\.[0-9]+)*")


def _line(build: str, admitted: tuple[PlatformLine, ...]) -> PlatformLine | None:
    parsed = _PLATFORM_BUILD.fullmatch(build)
    if parsed is None:
        return None
    return next((line for line in admitted if line.value == parsed.group(1)), None)


def launch_platform_line(build: str) -> PlatformLine | None:
    """The launch line of a build that a new product is composed or launched on; None otherwise."""
    return _line(build, (LAUNCH_PLATFORM_LINE,))


def recorded_platform_line(build: str) -> PlatformLine | None:
    """The line of a build that an installed product records; None for any other build."""
    return _line(build, RECORDED_PLATFORM_LINES)


@dataclass(frozen=True, slots=True)
class PlatformLayout:
    archive_sha256: str
    product: str
    home: str
    launch_os: str
    launch_arch: str
    support: tuple[str, ...]


class HostPlatform(StrEnum):
    MACOS_ARM64 = "macos-aarch64"
    MACOS_X86_64 = "macos-x86_64"
    LINUX_ARM64 = "linux-aarch64"
    LINUX_X86_64 = "linux-x86_64"

    @property
    def is_linux(self) -> bool:
        return self in (HostPlatform.LINUX_ARM64, HostPlatform.LINUX_X86_64)

    @property
    def layout(self) -> PlatformLayout:
        match self:
            case HostPlatform.MACOS_ARM64 | HostPlatform.MACOS_X86_64:
                return PlatformLayout(
                    "89d8c21ea4022bb97f491cb8bec23e4df2290bd9cebb41591b2ca6e946f26d30"
                    if self == HostPlatform.MACOS_ARM64
                    else "652f448ad40200a44246ddb79f37a659858bb0d5334f161970633e0384748947",
                    "Resources/product-info.json",
                    "runtime/Kast Analysis Host.app/Contents",
                    "macOS",
                    "aarch64" if self == HostPlatform.MACOS_ARM64 else "amd64",
                    ("Info.plist", "Resources/build.txt"),
                )
            case HostPlatform.LINUX_ARM64 | HostPlatform.LINUX_X86_64:
                return PlatformLayout(
                    "4c7d26bd9241e188f6a419c22d22ce08510fd0a769489573626987bed15ea4f5"
                    if self == HostPlatform.LINUX_X86_64
                    else "bef5dfd232464f0d0a872ce520ec473e8a0b16faa9e6ed231610d73d8f58c538",
                    "product-info.json",
                    "runtime/kast-analysis-host",
                    "Linux",
                    "amd64" if self == HostPlatform.LINUX_X86_64 else "aarch64",
                    ("build.txt",),
                )
            case _:
                assert_never(self)


@dataclass(frozen=True, slots=True)
class UnsupportedHost:
    system: str
    machine: str


def host_platform(system: str, machine: str) -> HostPlatform | UnsupportedHost:
    match system, machine:
        case "Darwin", "arm64" | "aarch64":
            return HostPlatform.MACOS_ARM64
        case "Darwin", "x86_64" | "amd64":
            return HostPlatform.MACOS_X86_64
        case "Linux", "arm64" | "aarch64":
            return HostPlatform.LINUX_ARM64
        case "Linux", "x86_64" | "amd64":
            return HostPlatform.LINUX_X86_64
        case _:
            return UnsupportedHost(system, machine)
