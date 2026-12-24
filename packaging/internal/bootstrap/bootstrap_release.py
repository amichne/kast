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
    "bootstrap-4ee75fbfb454",
    "3f32910162c0416e578ab269227ffc8499ad513b2bbc55ec21456f62abffe042",
)
