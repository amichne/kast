"""Shared registry, installation and query fixtures for the cloud checks."""

import json
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ANSWERS = ROOT / "kotlin/apps/control/src/test/resources/recipe/answers.json"


@dataclass
class Token:
    token: str = "fixture"


@dataclass
class InstalledBuild:
    sourceRevision: str
    runtimeRoot: str = "/runtime"


@dataclass
class Installation:
    product: InstalledBuild


def complete_answer() -> dict:
    # Preserve the CLI fixture's wire spelling, substituting the declaration the seed looks up.
    answer = json.loads(ANSWERS.read_text())["widget"]
    item = answer["document"]["items"][0]
    item["name"] = "KastDirectToolSession"
    item["location"]["file"] = (
        "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt"
    )
    item["signature"] = None
    return answer
