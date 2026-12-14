"""Project named sections of the Kast skill into Mintlify snippets for the public site.

The skill in `agent-tools/skills/kast/public-cli.md` owns caller attribution, callback recovery,
and pack authoring. The site page `docs/public/callbacks.mdx` imports the snippets that this
module writes, so the site and the skill state each of these facts in the same words.

A snippet holds the body of one skill section: the lines after its heading, up to the next
heading of any level. Topic tag lines (`#topic/...`) stay in the skill. The projection fails
closed: a missing or repeated heading, an empty body, an unclosed code fence, a link that is not
absolute, or MDX syntax outside code rejects the whole run, and no file is written.
"""

import argparse
import re
import sys
from collections.abc import Sequence
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import assert_never

ROOT = Path(__file__).resolve().parents[3]
SKILL = Path("agent-tools/skills/kast/public-cli.md")
OUTPUT = Path("docs/public/snippets/skill")
ARTIFACT = "skill-snippets"


@dataclass(frozen=True, slots=True)
class Snippet:
    """One generated file, `OUTPUT/<name>.mdx`, from the skill section under `heading`."""

    name: str
    heading: str


SNIPPETS: tuple[Snippet, ...] = (
    Snippet("stored-lambdas", "## Calls inside stored lambdas"),
    Snippet("attribution", "### Details — Interpret caller attribution"),
    Snippet("in-place-proof", "### Details — Read in-place proof without a pack"),
    Snippet("registration", "### Example — Distinguish registration from invocation"),
    Snippet("recovery", "## Recover callers after callback rejection"),
    Snippet("recovery-example", "### Example — Read retained callers"),
    Snippet("proof-dependency", "### Details — Check a proof dependency outside the scope"),
    Snippet("trace-parameter", "### Details — Trace the parameter before you declare a rule"),
    Snippet("register-pack", "### Example — Register a callback pack"),
    Snippet("declare-invoker", "### Example — Declare an invoker"),
    Snippet("rule-owner", "### Details — Select the owner and count callback inputs"),
    Snippet("in-place", "### Details — Declare in place execution"),
    Snippet("nested-lambdas", "### Details — Declare a rule for each lambda in a chain"),
    Snippet("select-packs", "### Details — Select packs for a query"),
    Snippet("check-bindings", "### Details — Check rule bindings"),
    Snippet("check-status", "### Details — Read the pack check status"),
    Snippet("check-ci", "### Details — Run the pack check in CI"),
    Snippet("verify-attribution", "### Details — Verify callback attribution"),
    Snippet("pack-scope", "### Details — Know what a pack changes"),
)


class Failure(StrEnum):
    HEADING_MISSING = "HEADING_MISSING"
    HEADING_REPEATED = "HEADING_REPEATED"
    EMPTY_SECTION = "EMPTY_SECTION"
    UNCLOSED_FENCE = "UNCLOSED_FENCE"
    RELATIVE_LINK = "RELATIVE_LINK"
    MDX_SYNTAX = "MDX_SYNTAX"
    IO = "IO"


@dataclass(frozen=True, slots=True)
class Rejection:
    failure: Failure
    snippet: str
    detail: str


@dataclass(frozen=True, slots=True)
class Projected:
    snippet: Snippet
    text: str


HEADING = re.compile(r"#{1,6} ")
TOPIC = re.compile(r"#topic/\S+\Z")
FENCE = re.compile(r"(`{3,}|~{3,})")
CODE_SPAN = re.compile(r"(`+)(?:.+?)\1")
LINK = re.compile(r"\]\(([^)\s]*)")
# MDX reads these as JSX or expressions in prose. Inside code they are literal text.
MDX_CHARACTERS = frozenset("<>{}")


def header(snippet: Snippet) -> str:
    return (
        f'{{/* Generated from {SKILL.as_posix()}, section "{snippet.heading.lstrip("# ")}". '
        f"Edit the skill, then run `mise run generated --write {ARTIFACT}`. */}}\n\n"
    )


def headings(lines: Sequence[str]) -> list[int]:
    """Indexes of heading lines outside fenced code."""
    found: list[int] = []
    fence: str | None = None
    for index, line in enumerate(lines):
        marker = FENCE.match(line)
        if fence is None and marker:
            fence = marker.group(1)
        elif fence is not None and line.strip() == fence:
            fence = None
        elif fence is None and HEADING.match(line):
            found.append(index)
    return found


def prose_rejection(snippet: Snippet, body: Sequence[str]) -> Rejection | None:
    fence: str | None = None
    for line in body:
        marker = FENCE.match(line)
        if fence is None and marker:
            fence = marker.group(1)
            continue
        if fence is not None:
            if line.strip() == fence:
                fence = None
            continue
        prose = CODE_SPAN.sub("", line)
        for target in LINK.findall(prose):
            if not target.startswith("https://"):
                return Rejection(Failure.RELATIVE_LINK, snippet.name, target)
        if found := sorted(MDX_CHARACTERS.intersection(prose)):
            return Rejection(
                Failure.MDX_SYNTAX, snippet.name, f"{''.join(found)} in: {line.strip()}"
            )
    if fence is not None:
        return Rejection(Failure.UNCLOSED_FENCE, snippet.name, fence)
    return None


def section(lines: Sequence[str], starts: Sequence[int], snippet: Snippet) -> list[str] | Rejection:
    matches = [index for index in starts if lines[index] == snippet.heading]
    if not matches:
        return Rejection(Failure.HEADING_MISSING, snippet.name, snippet.heading)
    if len(matches) > 1:
        return Rejection(Failure.HEADING_REPEATED, snippet.name, snippet.heading)
    start = matches[0]
    end = next((index for index in starts if index > start), len(lines))
    body = [line for line in lines[start + 1 : end] if not TOPIC.match(line)]
    while body and not body[0].strip():
        body.pop(0)
    while body and not body[-1].strip():
        body.pop()
    if not body:
        return Rejection(Failure.EMPTY_SECTION, snippet.name, snippet.heading)
    return body


def project(skill: str, snippets: Sequence[Snippet]) -> tuple[Projected, ...] | Rejection:
    """Pure projection: every snippet or the first rejection."""
    lines = skill.splitlines()
    starts = headings(lines)
    projected: list[Projected] = []
    for snippet in snippets:
        body = section(lines, starts, snippet)
        if isinstance(body, Rejection):
            return body
        if rejection := prose_rejection(snippet, body):
            return rejection
        projected.append(Projected(snippet, header(snippet) + "\n".join(body) + "\n"))
    return tuple(projected)


def write(root: Path, projected: Sequence[Projected]) -> Rejection | None:
    directory = root / OUTPUT
    owned = {f"{item.snippet.name}.mdx" for item in projected}
    try:
        directory.mkdir(parents=True, exist_ok=True)
        for stale in sorted(directory.glob("*.mdx")):
            if stale.name not in owned:
                stale.unlink()
        for item in projected:
            target = directory / f"{item.snippet.name}.mdx"
            if not target.is_file() or target.read_text(encoding="utf-8") != item.text:
                target.write_text(item.text, encoding="utf-8", newline="\n")
    except OSError as error:
        return Rejection(Failure.IO, ARTIFACT, str(error))
    return None


def run(root: Path) -> Rejection | tuple[Projected, ...]:
    try:
        skill = (root / SKILL).read_text(encoding="utf-8")
    except OSError as error:
        return Rejection(Failure.IO, ARTIFACT, str(error))
    projected = project(skill, SNIPPETS)
    if isinstance(projected, Rejection):
        return projected
    return write(root, projected) or projected


def main(arguments: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--root", type=Path, default=ROOT, help="repository root")
    root: Path = parser.parse_args(arguments).root
    outcome = run(root)
    match outcome:
        case Rejection(failure, snippet, detail):
            print(f"{ARTIFACT}: REJECTED {failure.value} {snippet}: {detail}", file=sys.stderr)
            return 2
        case tuple():
            print(f"{ARTIFACT}: wrote {len(outcome)} snippets to {OUTPUT.as_posix()}")
            return 0
        case _:
            assert_never(outcome)


if __name__ == "__main__":
    sys.exit(main())
