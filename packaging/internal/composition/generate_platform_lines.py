#!/usr/bin/env python3
"""Project the platform lines that `composition_platform.py` declares into Kotlin.

The launch line goes to `protocol/contract`, which admits the IDE that a new Host runs in. The
recorded lines go to `distribution/contract`, whose readers admit installed state. The two are
distinct Kotlin types, so a reader of installed state cannot take the launch-only rule.
Run it through `mise run generated --write platform-lines`.
"""

from __future__ import annotations

import sys
from collections.abc import Sequence
from pathlib import Path

from composition_platform import LAUNCH_PLATFORM_LINE, RECORDED_PLATFORM_LINES, PlatformLine

ROOT = Path(__file__).resolve().parents[3]
SOURCE = "packaging/internal/composition/composition_platform.py"
LAUNCH = (
    "kotlin/protocol/contract/src/main/kotlin/io/github/amichne/kast/protocol/contract/"
    "LaunchPlatformLine.kt"
)
RECORDED = (
    "kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/"
    "RecordedPlatformLine.kt"
)


def kotlin_enum(package: str, name: str, summary: str, lines: Sequence[PlatformLine]) -> str:
    if not lines or len(set(lines)) != len(lines):
        raise ValueError(f"{name} needs distinct lines")
    # ktfmt keeps a trailing comma only after an entry list of more than one line.
    entries = ",\n".join(f'    {line.name}("{line.value}")' for line in lines)
    if len(lines) > 1:
        entries += ","
    return (
        f"// Generated from {SOURCE} by\n"
        "// packaging/internal/composition/generate_platform_lines.py. Do not edit; change the"
        " source and\n// run `mise run generated --write platform-lines`.\n"
        f"package {package}\n"
        "\n"
        f"/** {summary} */\n"
        f"enum class {name}(val line: String) {{\n"
        f"{entries}\n"
        "}\n"
    )


def render() -> dict[str, str]:
    if LAUNCH_PLATFORM_LINE not in RECORDED_PLATFORM_LINES:
        raise ValueError("the launch line must be a recorded line")
    return {
        LAUNCH: kotlin_enum(
            "io.github.amichne.kast.protocol.contract",
            "LaunchPlatformLine",
            "The IntelliJ platform line that a new product is composed and launched on.",
            (LAUNCH_PLATFORM_LINE,),
        ),
        RECORDED: kotlin_enum(
            "io.github.amichne.kast.distribution.contract",
            "RecordedPlatformLine",
            "The IntelliJ platform lines that an installed product may carry.",
            RECORDED_PLATFORM_LINES,
        ),
    }


def main(arguments: Sequence[str]) -> int:
    if arguments:
        print("generate_platform_lines: takes no arguments", file=sys.stderr)
        return 2
    for path, text in render().items():
        _ = (ROOT / path).write_text(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
