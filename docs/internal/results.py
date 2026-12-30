"""Keep the experiment results on public pages equal to docs/results.json."""

from __future__ import annotations

import argparse
import json
import operator
import re
import sys
from collections.abc import Callable
from pathlib import Path
from typing import cast

ROOT = Path(__file__).resolve().parents[2]
RESULTS = "docs/results.json"
MARKER = re.compile(r'(<span data-result="([a-z_]+\.[a-z_]+)">)([^<>{}]*)(</span>)')
CLAIM = re.compile(r'<span data-result-claim="(\S+) ([=<>]) (\S+)">')
COMPARISONS: dict[str, Callable[[int | str, int | str], bool]] = {
    "=": operator.eq,
    "<": operator.lt,
    ">": operator.gt,
}
FACTS = frozenset({"kast", "agent", "date"})


def shown(value: int | str) -> str:
    return f"{value:,}" if isinstance(value, int) else value


def read_results(root: Path) -> tuple[dict[str, int | str], list[str]]:
    """Return each `run.name` with its value, and each value that its report does not confirm."""
    document = json.loads((root / RESULTS).read_text())
    if document["format"] != 1:
        raise ValueError(f"{RESULTS}: format {document['format']} is not supported")
    values: dict[str, int | str] = {}
    problems: list[str] = []
    for run, record in document["runs"].items():
        for name in FACTS & record.keys():
            values[f"{run}.{name}"] = record[name]
        if record["kast"] not in (root / record["report"]).read_text():
            problems.append(f"{RESULTS}: {record['report']} does not name Kast {record['kast']}")
        for name, figure in record["figures"].items():
            value, evidence = figure["value"], figure["evidence"]
            if type(value) is not int or not figure["unit"]:
                raise ValueError(f"{RESULTS}: {run}.{name} needs a whole number and a unit")
            if evidence.count("{}") != 1:
                raise ValueError(f"{RESULTS}: {run}.{name} needs evidence with one {{}}")
            values[f"{run}.{name}"] = value
            source = figure.get("report", record["report"])
            report = " ".join((root / source).read_text().split())
            quote = evidence.replace("{}", shown(value))
            if len(re.findall(rf"(?<![\w.,]){re.escape(quote)}(?![\w%]|[.,]\d)", report)) != 1:
                problems.append(f"{RESULTS}: {source} does not hold {run}.{name} once as: {quote}")
    return values, problems


def check_page(name: str, text: str, values: dict[str, int | str]) -> tuple[str, list[str]]:
    """Return the page with current values, and each marker that needs an author."""
    problems: list[str] = []

    def replace(match: re.Match[str]) -> str:
        start, key, old, end = cast(tuple[str, str, str, str], match.groups())
        if key not in values:
            problems.append(f"{name}: {RESULTS} has no {key}")
            return start + old + end
        return start + shown(values[key]) + end

    updated = MARKER.sub(replace, text)
    claims = CLAIM.findall(text)
    if len(MARKER.findall(text)) + len(claims) != len(re.findall(r"data-result", text)):
        problems.append(f'{name}: write a marker as <span data-result="run.name">text</span>')
    for left, comparison, right in claims:
        terms = [int(term) if term.isdecimal() else values.get(term) for term in (left, right)]
        if terms[0] is None or terms[1] is None or type(terms[0]) is not type(terms[1]):
            problems.append(f"{name}: cannot compare {left} with {right}")
        elif not COMPARISONS[comparison](terms[0], terms[1]):
            problems.append(f"{name}: rewrite the claim that needs {left} {comparison} {right}")
    return updated, problems


def main(root: Path, arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="put the current values on the pages")
    write = parser.parse_args(arguments).write
    values, problems = read_results(root)
    for page in [root / "README.md", *sorted((root / "docs/public").glob("*.mdx"))]:
        name = page.relative_to(root).as_posix()
        text = page.read_text()
        updated, found = check_page(name, text, values)
        problems += found
        if updated != text and write:
            page.write_text(updated)
        elif updated != text:
            problems.append(f"{name}: run `mise run docs-results --write`")
    print("\n".join(problems) or "Every result on the pages is current.")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(ROOT, sys.argv[1:]))
