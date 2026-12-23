"""Pinned Go bootstrap executable. Its pre-release exists before a pin names it."""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class BootstrapPin:
    tag: str
    sha256: str

    @property
    def url(self) -> str:
        release = f"https://github.com/amichne/kast/releases/download/{self.tag}"
        return f"{release}/kast-bootstrap-linux-x86_64"


# install.sh runs on Linux only. The Homebrew formula pins the macOS executable.
BOOTSTRAP_PIN = BootstrapPin(
    "bootstrap-09752a0ff091",
    "f35829522abd0734968896f1f0ceaca11d233a637ce45d854409ce5de55d6ba1",
)
