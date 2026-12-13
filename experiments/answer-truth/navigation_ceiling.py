"""What the name alone can decide: a lexical ceiling for call-site search, proven from bytecode.

A case needs types when a source line that names the function is a bytecode call to a different
declaration with the same name, and is not a call to the case's own declaration. A text method
can be exact on such a case only if it uses evidence beyond the name, such as receivers, argument
counts or imports. Those cues approximate the type resolution that a compiler supplies.

The count is a lower bound. The inventory leaves out declarations that the bytecode cannot
attribute, and calls into libraries are not attributed, so neither can create a collision here.
"""

import argparse
import hashlib
import json
import re
from collections import Counter
from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import navigation as nav
import navigation_report as report


class Decidability(Enum):
    NAME = "NAME"
    NEEDS_TYPES = "NEEDS_TYPES"


@dataclass(frozen=True)
class Ceiling:
    case: str
    stratum: str
    collisions: frozenset[str]

    @property
    def decidability(self) -> Decidability:
        return Decidability.NEEDS_TYPES if self.collisions else Decidability.NAME


def _site(site: str) -> tuple[str, int]:
    path, line = site.rsplit(":", 1)
    return path, int(line)


def collisions(case: nav.Record, same_named: Iterable[nav.Record], line_text: nav.ReadLine) -> frozenset[str]:
    """Lines that name the function and call only another declaration of the same name."""
    word = re.compile(rf"(?<![\w$]){re.escape(case['name'])}(?![\w$])")
    own = frozenset(case["sites"])
    # A case site on a line without the name may be its own call credited to a neighbouring line.
    # The grader's reconciliation would accept that neighbour, so it is not a collision.
    drifted = [_site(site) for site in own if not word.search(line_text(*_site(site)))]
    found: set[str] = set()
    for other in same_named:
        for site in other["sites"]:
            path, line = _site(site)
            if site in own or not word.search(line_text(path, line)):
                continue
            if any(path == p and abs(line - n) <= nav.truth.ATTRIBUTION_DISTANCE for p, n in drifted):
                continue
            found.add(site)
    return frozenset(found)


def inventory_rows(path: Path, workspace: Mapping[str, object]) -> list[nav.Record]:
    document = json.loads(path.read_text())
    if document["workspace"] != workspace:
        raise ValueError("The inventory is for a different workspace")
    return list(document["candidates"])


def ceilings(cases: Iterable[nav.Record], inventory: list[nav.Record], line_text: nav.ReadLine) -> dict[str, Ceiling]:
    by_id = {str(row["id"]): row for row in inventory}
    by_name: dict[str, list[nav.Record]] = {}
    for row in inventory:
        by_name.setdefault(str(row["name"]), []).append(row)
    result: dict[str, Ceiling] = {}
    for case in cases:
        held = by_id.get(case["id"])
        if held is None or any(held[k] != case[k] for k in ("name", "file", "line", "sites", "stratum")):
            raise ValueError(f"The inventory does not hold case {case['id']} as frozen")
        others = [row for row in by_name[case["name"]] if row["id"] != case["id"]]
        result[case["id"]] = Ceiling(case["id"], case["stratum"], collisions(case, others, line_text))
    return result


def tally(rows: Iterable[Ceiling]) -> nav.Record:
    rows = list(rows)
    counts = Counter(row.decidability for row in rows)
    return {
        "cases": len(rows),
        **{kind.value: counts[kind] for kind in Decidability},
        "collision_lines": sum(len(row.collisions) for row in rows),
    }


def against_retrieval(found: dict[str, Ceiling], pairs: report.Pairs) -> nav.Record:
    """Exact lists by method on each side of the ceiling, and what the source arm's extras are."""
    if set(found) != set(pairs):
        raise ValueError("The retrieval export and the ceiling cover different cases")
    sides: nav.Record = {}
    for kind in Decidability:
        keys = [k for k, c in found.items() if c.decidability is kind]
        sides[kind.value] = {
            "pairs": len(keys),
            **{f"{arm}_exact": sum(pairs[k][arm].grade.exact for k in keys) for arm in nav.ARMS},
        }
    proven = sum(len(pairs[k]["source"].grade.extra & c.collisions) for k, c in found.items())
    extra = sum(len(pair["source"].grade.extra) for pair in pairs.values())
    kast_proven = sum(len(pairs[k]["kast"].grade.extra & c.collisions) for k, c in found.items())
    return {
        "by_decidability": sides,
        "source_extra": {"other_declaration": proven, "unattributed": extra - proven},
        "kast_extra_other_declaration": kast_proven,
    }


def summary(found: dict[str, Ceiling], inventory: list[nav.Record], pairs: report.Pairs | None) -> nav.Record:
    strata = sorted({row.stratum for row in found.values()})
    result: nav.Record = {
        "revision": nav.REVISION,
        "catalog": nav.catalog_digest(),
        "inventory_sha256": hashlib.sha256(json.dumps(inventory, sort_keys=True).encode()).hexdigest(),
        "overall": tally(found.values()),
        "strata": {s: tally(row for row in found.values() if row.stratum == s) for s in strata},
    }
    if pairs is not None:
        result["retrieval"] = against_retrieval(found, pairs)
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--inventory", type=Path, required=True, help="Full inventory from answer_truth.py")
    parser.add_argument("--retrieval", type=Path, help="Full Promptfoo retrieval export to compare")
    args = parser.parse_args()
    try:
        catalog = nav.catalog()
        workspace = json.loads((nav.ROOT / "cases/http4k-core.json").read_text())["workspace"]
        rows = inventory_rows(args.inventory, workspace)
        line_text = nav.truth.line_reader(nav.checkout())
        found = ceilings(catalog.values(), rows, line_text)
        pairs = None
        if args.retrieval:
            pairs = report.read_pairs(json.loads(args.retrieval.read_text()), "full", line_text)
        print(json.dumps(summary(found, rows, pairs), indent=2))
    except (OSError, ValueError, KeyError) as exc:
        parser.error(f"Cannot compute the ceiling: {exc}")
