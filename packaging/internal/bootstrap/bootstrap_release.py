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
    "bootstrap-6bc16a2ddf73",
    "5fbfd0bdf26501965511745fe106506676ff4c250e0982cc59ec2ba6b84a7d29",
)
