#!/usr/bin/env python3
"""Run the checks of the website, the guides and their claims, and of the installer examples."""

import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
KNOWLEDGE = "config/knowledge"
UV = ("uv", "run", "--locked", "--project")


def commands() -> tuple[tuple[str, ...], ...]:
    configuration = f"{KNOWLEDGE}/pyproject.toml"
    return (
        (*UV, KNOWLEDGE, "pytest", "-c", configuration, KNOWLEDGE),
        (*UV, KNOWLEDGE, "pyright", "--project", configuration),
        (*UV, KNOWLEDGE, "ruff", "check", "--config", configuration, KNOWLEDGE, "bin/kast-repo"),
        (*UV, KNOWLEDGE, "ruff", "format", "--check", "--config", configuration, KNOWLEDGE, "bin/kast-repo"),
        (*UV, KNOWLEDGE, "python", f"{KNOWLEDGE}/surfaces.py"),
        (*UV, KNOWLEDGE, "python", f"{KNOWLEDGE}/ledger.py", "check"),
        ("python3", "experiments/evidence/evidence.py", "check"),
        (*UV, KNOWLEDGE, "python", f"{KNOWLEDGE}/spikes.py", "check"),
        (*UV, "packaging", "python", "packaging/tests/test-installer-entrypoint.py"),
    )


def main() -> None:
    for command in commands():
        subprocess.run(command, cwd=ROOT, check=True)


if __name__ == "__main__":
    main()
