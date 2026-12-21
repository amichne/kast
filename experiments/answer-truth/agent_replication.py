"""Build a compiler inventory for an independent, labelled migration review in Kast."""

import argparse
import difflib
import re
from collections import Counter, defaultdict
from pathlib import Path

import agent_navigation as study
import agent_review as review
from agent_selection import REVISION, SOURCE, TARGETS
from compiler_oracle import UseKind

HEADER = re.compile(r" *(?:(?:private|public|internal|protected|inline|suspend|final|open|tailrec) +)*"
                    r"(?P<header>fun (?:[\w.]+\.)?(?P<name>\w+)\()")
MARKER = re.compile(r"kast-probe-([0-9]{4})\b")
GROUPS = ("all", "odd", "even")


def targets(checkout: Path) -> tuple[str, ...]:
    """Choose from source before consulting either compiler diagnostics or Kast."""
    excluded = {p.targets[0].rsplit(":", 1)[1] for p in study.plan(TARGETS)}
    rows = []
    for path in sorted((checkout / SOURCE / "main").rglob("*.kt")):
        for n, line in enumerate(path.read_text().splitlines(), 1):
            if (m := HEADER.match(line)) and m["name"] not in excluded:
                rows.append((path.relative_to(checkout), n, m["name"]))
    frequency = Counter(name for _, _, name in rows)
    return tuple(f"{path}:{n}:{name}" for path, n, name in rows if frequency[name] >= 2)


def marked(ids: tuple[str, ...], group: str) -> dict[int, str]:
    if group not in GROUPS or not 2 <= len(ids) <= 9999 or len(set(ids)) != len(ids):
        raise ValueError("Unexpected compiler inventory")
    return {i: target for i, target in enumerate(ids, 1)
            if group == "all" or (i % 2 == 1) == (group == "odd")}


def edits(ids: tuple[str, ...], group: str) -> dict[str, dict[int, tuple[int, str]]]:
    files = defaultdict(dict)
    for index, target in marked(ids, group).items():
        path, line, name = target.rsplit(":", 2)
        files[path][int(line)] = index, name
    return dict(files)


def annotate(text: str, index: int, name: str) -> str:
    header = HEADER.match(text)
    if not header or header["name"] != name:
        raise ValueError(f"Changed header for {name}")
    position = header.start("header")
    return f'{text[:position]}@Deprecated("kast-probe-{index:04}") {text[position:]}'


def instrument(checkout: Path, ids: tuple[str, ...], group: str = "all") -> str:
    diff = []
    for path, locations in edits(ids, group).items():
        lines = (checkout / path).read_text().splitlines(keepends=True)
        changed = lines.copy()
        for line, (index, name) in locations.items():
            changed[line - 1] = annotate(changed[line - 1], index, name)
        diff.extend(difflib.unified_diff(lines, changed, "a/" + path, "b/" + path))
    return "".join(diff)


def observed(checkout: Path, ids: tuple[str, ...], group: str, log: str,
             kind: UseKind = UseKind.USE) -> review.Lines:
    """Read marked diagnostics only. Recreate each marked source line for column classification."""
    if not re.search(r"^BUILD SUCCESSFUL\b", log, re.MULTILINE) or "BUILD FAILED" in log:
        raise ValueError("The compiler run did not complete")
    active = marked(ids, group)
    changes = edits(ids, group)
    rows = {target: set() for target in active.values()}
    files = {}
    for line in log.splitlines():
        if "kast-probe-" not in line:
            continue
        warning = study.oracle._KOTLIN_WARNING.match(line)
        if not warning or not (match := MARKER.search(warning["message"])) or int(match[1]) not in active:
            raise ValueError(f"Unexpected marked compiler output: {line}")
        absolute = Path(warning["path"]).resolve()
        if not absolute.is_relative_to(checkout / SOURCE) or absolute.suffix != ".kt":
            raise ValueError(f"Out-of-scope compiler warning: {line}")
        path = absolute.relative_to(checkout).as_posix()
        n, col = int(warning["line"]), int(warning["column"])
        if path not in files:
            files[path] = absolute.read_text().splitlines()
        text = files[path][n - 1]
        if change := changes.get(path, {}).get(n):
            text = annotate(text, *change)
        if study.oracle.use_kind(text, col) == kind:
            rows[active[int(match[1])]].add(f"{path}:{n}")
    return {target: frozenset(sites) for target, sites in rows.items()}


def collect(checkout: Path, ids: tuple[str, ...], logs: dict[str, str], *,
            kind: UseKind = UseKind.USE) -> review.Lines:
    full, odd, even = (observed(checkout, ids, group, logs[group], kind) for group in GROUPS)
    split = odd | even
    if not any(full.values()) or full != split:
        changed = [t for t in full if full[t] != split[t]]
        raise ValueError(f"Empty or inconsistent compiler evidence: {changed}")
    return full


def render(rows: review.Lines) -> str:
    return "".join(f"{target}\t{' '.join(sorted(sites)) or '-'}\n" for target, sites in rows.items())


INVENTORY = study.DATA / "replica-callers.tsv"
ASSIGNMENTS = study.DATA / "replica-packets.tsv"


def parse_inventory(text: str) -> review.Lines:
    rows = {}
    for row in text.splitlines():
        target, sites = row.split("\t")
        site, name = target.rsplit(":", 1)
        if (target in rows or not study.relation_site(site) or not site.startswith(f"{SOURCE}/main/")
                or not re.fullmatch(r"\w+", name)):
            raise ValueError(f"Invalid or repeated target: {target}")
        parsed = study.parse_answers("A " + sites, ("A",), valid_site=study.relation_site)["A"]
        if not isinstance(parsed, frozenset):
            raise ValueError(f"Missing or repeated compiler locations: {target}")
        rows[target] = parsed
    if not rows or render(rows) != text:
        raise ValueError("Expected canonical compiler rows")
    return rows


def propose(truth: review.Lines) -> review.Lines:
    names = defaultdict(list)
    for target in truth:
        names[target.rsplit(":", 1)[1]].append(target)
    return review.proposals_for_names(names, truth, require_even=True)


def packets(proposals: review.Lines) -> tuple[study.Packet, ...]:
    ids = tuple(proposals)
    if not ids or len(ids) % 2:
        raise ValueError("Expected a balanced set of proposals")
    return tuple(study.Packet(f"replica{i // 2 + 1:02}", ids[i:i + 2]) for i in range(0, len(ids), 2))


def frozen() -> tuple[review.Lines, review.Lines, tuple[study.Packet, ...]]:
    truth = parse_inventory(INVENTORY.read_text())
    proposals = propose(truth)
    plan = packets(proposals)
    if plan != study.plan(ASSIGNMENTS):
        raise ValueError("Review assignments differ from the frozen plan")
    return truth, proposals, plan


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, help="Clean pinned checkout, required to grade or run probes")
    parser.add_argument("--records", type=Path, default=study.DATA / "replica.tsv")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--plan", action="store_true", help="Show the packet order from the saved compiler table")
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "ARM"))
    mode.add_argument("--diff", choices=GROUPS)
    mode.add_argument("--logs", type=Path)
    mode.add_argument("--references", type=Path, help="Use the same logs to check callable references separately")
    mode.add_argument("--unused-references", type=Path, help="References for declarations outside the review")
    args = parser.parse_args()
    if args.prompt:
        _, proposals, plan = frozen()
        name, arm = args.prompt
        selected = {p.name: p for p in plan}
        if name not in selected or arm not in study.Arm:
            parser.error("Specify a review packet and one of source or kast")
        print(review.prompt(selected[name], proposals, study.Arm(arm)), end="")
        parser.exit()
    if not args.checkout:
        parser.error("A clean pinned checkout is required")
    base = args.checkout.resolve()
    study.oracle._require_revision(base, REVISION)
    inventory = targets(base)
    if args.diff:
        print(instrument(base, inventory, args.diff), end="")
    elif args.logs or args.references or args.unused_references:
        logs = args.logs or args.references or args.unused_references
        outputs = {g: (logs / f"{g}.log").read_text() for g in GROUPS}
        found = collect(base, inventory, outputs)
        if args.references or args.unused_references:
            refs = collect(base, inventory, outputs, kind=UseKind.CALLABLE_REFERENCE)
            reviewed = propose(found)
            order = reviewed if args.references else (t for t in found if t not in reviewed)
            found = {target: refs[target] for target in order if refs[target]}
        print(render(found), end="")
    else:
        truth = parse_inventory(INVENTORY.read_text())
        if tuple(truth) != inventory:
            parser.error("The compiler inventory does not match this checkout")
        if args.plan:
            for packet in packets(propose(truth)):
                print(packet.name, *packet.targets, sep="\t")
        else:
            truth, proposed, plan = frozen()
            review.report(plan, review.corrections(truth, proposed), args.records)
