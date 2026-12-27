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

# JetBrains publishes this build of the open-source repository under the Apache License 2.0. The
# download.jetbrains.com archives have the same names and build number, but their user agreement
# forbids redistribution, so no Kast product may be composed from them.
DONOR_ORIGIN: Final = (
    "https://github.com/JetBrains/intellij-community/releases/download/idea/2026.3.1/"
)
DONOR_PRODUCT_CODE: Final = "IC"
DONOR_PLATFORM_PREFIX: Final = "Idea"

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
    java_release: str
    home: str
    launch_os: str
    launch_arch: str
    support: tuple[str, ...]
    # Vendor programs whose signature binds a file that the runtime does not hold.
    signed_programs: tuple[str, ...]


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
                    "00e2be25fcaa535671a610a2bc28bf10664b5004033c2ff65660a126f4143bc8"
                    if self == HostPlatform.MACOS_ARM64
                    else "1b58480781f4ad6b44c9e45659c820cf121d0ee7ecd87603df4463bdc6163f11",
                    "Resources/product-info.json",
                    "jbr/Contents/Home/release",
                    "runtime/Kast Analysis Host.app/Contents",
                    "macOS",
                    "aarch64" if self == HostPlatform.MACOS_ARM64 else "amd64",
                    (
                        "Resources/build.txt",
                        "Resources/LICENSE.txt",
                        "Resources/NOTICE.txt",
                    ),
                    ("MacOS/idea",),
                )
            case HostPlatform.LINUX_ARM64 | HostPlatform.LINUX_X86_64:
                return PlatformLayout(
                    "30eac75e89954ac893a984cd68160cece40fdab7e591934663e4daa1d51531b9"
                    if self == HostPlatform.LINUX_X86_64
                    else "1b72934cb289ffe2b711cc3c19d41c85831c93e24128f4b309a3094a752622e5",
                    "product-info.json",
                    "jbr/release",
                    "runtime/kast-analysis-host",
                    "Linux",
                    "amd64" if self == HostPlatform.LINUX_X86_64 else "aarch64",
                    ("build.txt", "LICENSE.txt", "NOTICE.txt"),
                    (),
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
