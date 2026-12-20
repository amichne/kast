"""Choose pairs of unused declarations and stage two renames without modifying the source tree."""

import argparse
import difflib
import hashlib
import re
from collections import defaultdict
from dataclasses import dataclass
from itertools import combinations
from pathlib import Path

import agent_navigation as study
import agent_replication as replica
from agent_review import Lines
from agent_selection import SOURCE

REFERENCES = study.DATA / "refactor-references.tsv"
TASKS = study.DATA / "refactor-packets.tsv"


def sources(checkout: Path) -> dict[str, str]:
    paths = {}
    for path in (checkout / SOURCE).rglob("*.kt"):
        if path.name in paths or not path.resolve().is_relative_to(checkout.resolve()):
            raise ValueError(f"Not a unique source file inside the checkout: {path}")
        paths[path.name] = str(path.relative_to(checkout))
    return paths


def locations() -> Lines:
    truth, previous, _ = replica.frozen()
    refs = replica.parse_inventory(REFERENCES.read_text())
    if not refs.keys() <= truth.keys() - previous.keys():
        raise ValueError("Unexpected callable references")
    return {t: calls.union(refs.get(t, ())) for t, calls in truth.items() if t not in previous}


def occurrences(line: str, name: str) -> list[re.Match[str]]:
    token = re.escape(name)
    return list(re.finditer(rf"(?<!fun )\b{token}(?=\s*\()|(?<=::){token}\b", line))


def choose(checkout: Path, calls: Lines, references: Lines, previous: set[str]) -> tuple[study.Packet, ...]:
    """One pair per name. Nothing from Kast or any participant enters the screen."""
    files = {}
    grouped = defaultdict(dict)
    sources(checkout)
    for target, direct in calls.items():
        if target in previous:
            continue
        sites = direct.union(references.get(target, ()))
        if not 2 <= len(sites) <= 24:
            continue
        name = target.rsplit(":", 1)[1]
        for site in sites:
            if not study.relation_site(site):
                raise ValueError(f"Unexpected source location: {site}")
            path, n = site.rsplit(":", 1)
            if path not in files:
                files[path] = (checkout / path).read_text().splitlines()
            if len(occurrences(files[path][int(n) - 1], name)) != 1:
                break
        else:
            grouped[name][target] = sites

    def rank(pair: tuple[str, str]) -> bytes:
        return hashlib.sha256(("edit-check-20261220/" + "/".join(pair)).encode()).digest()

    plan = []
    for choices in grouped.values():
        eligible = [(a, b) for a, b in combinations(choices, 2)
                    if choices[a].isdisjoint(choices[b])
                    and len({s.rsplit(":", 1)[0] for s in choices[a] | choices[b]}) >= 3]
        if eligible:
            plan.append(study.Packet(f"refactor{len(plan) + 1:02}", min(eligible, key=rank)))
    return tuple(plan)


def frozen() -> tuple[study.Packet, ...]:
    plan = study.plan(TASKS)
    unused = locations()
    for i, p in enumerate(plan, 1):
        if (p.name != f"refactor{i:02}" or len(p.targets) != 2 or not all(t in unused for t in p.targets)
                or len({t.rsplit(":", 1)[1] for t in p.targets}) != 1):
            raise ValueError(f"Invalid refactoring task: {p.name}")
    return plan


def reference(packet: study.Packet, sites: Lines) -> str:
    return "".join(label + " " + " ".join(sorted(Path(s).name for s in sites[t])) + "\n"
                   for label, t in zip(packet.labels, packet.targets, strict=True))


@dataclass(frozen=True)
class Rejected:
    problem: str


@dataclass(frozen=True)
class Change:
    diff: str

    @property
    def digest(self) -> str:
        return hashlib.sha256(self.diff.encode()).hexdigest()


def change(checkout: Path, packet: study.Packet, text: str) -> Change | Rejected:
    """Read the proposed edits only. Never infer a caller from the compiler table."""
    paths = sources(checkout)
    proposed = {}
    for line in text.splitlines():
        items = line.split()
        if len(items) < 2 or items[0] not in packet.labels or items[0] in proposed:
            return Rejected("Expected one line each for A and B.")
        label, *tokens = items
        proposed[label] = [] if tokens == ["-"] else tokens
    if set(proposed) != set(packet.labels):
        return Rejected("Expected one line each for A and B.")
    changes = {}
    selected = set()
    for label, target in zip(packet.labels, packet.targets, strict=True):
        path, n, name = target.rsplit(":", 2)
        if not study.relation_site(f"{path}:{n}") or paths.get(Path(path).name) != path:
            raise ValueError(f"Unexpected target: {target}")
        changes[(path, int(n))] = (name, label, True)
        for token in proposed[label]:
            if not study.refactor_site(token):
                return Rejected(f"Expected File.kt:line for {label}.")
            filename, num = token.split(":")
            if filename not in paths:
                return Rejected(f"{label} has no matching file for {token}.")
            if token in selected:
                return Rejected(f"Repeated location {token}.")
            selected.add(token)
            site = paths[filename], int(num)
            if site in changes or any(t.rsplit(":", 1)[0] == f"{site[0]}:{num}" for t in packet.targets):
                return Rejected(f"The editor handles the declaration at {token}.")
            changes[site] = (name, label, False)

    files = {}
    for (path, line), (name, label, declaration) in changes.items():
        if path not in files:
            files[path] = (checkout / path).read_text().splitlines(keepends=True)
        lines = files[path]
        if line > len(lines):
            return Rejected(f"No such line at {Path(path).name}:{line}.")
        current = lines[line - 1]
        if declaration:
            header = replica.HEADER.match(current)
            if not header or header["name"] != name:
                raise ValueError(f"Unexpected declaration at {path}:{line}")
            end = header.end("name")
            # The pinned inventory has one implicit receiver label, on the first body line.
            # Match just a when subject so nearby overloads and strings remain untouched.
            if current.rstrip().endswith("{") and line < len(lines):
                subject = rf"^(\s*when\s*\(\s*(?:val\s+\w+\s*=\s*)?this@{re.escape(name)})(?=\s*\))"
                lines[line] = re.sub(subject, rf"\g<1>For{label}", lines[line], count=1)
        else:
            hits = occurrences(current, name)
            if len(hits) != 1:
                return Rejected(f"Expected one {name} call or reference at {Path(path).name}:{line}.")
            end = hits[0].end()
        lines[line - 1] = current[:end] + "For" + label + current[end:]
    output = []
    for path, updated in sorted(files.items()):
        original = (checkout / path).read_text().splitlines(keepends=True)
        output.extend(difflib.unified_diff(original, updated, "a/" + path, "b/" + path))
    return Change("".join(output))


def prompt(packet: study.Packet, arm: study.Arm) -> str:
    scope = SOURCE.parent
    text = (
        f"Rename two Kotlin functions and every use of each within {SOURCE}, including tests. "
        "A line editor handles both declarations and their implicit this@name receiver labels. "
        "Select all call sites and callable references "
        "(::name) for each, leaving unrelated same-name functions untouched. Use static binding. "
        "Only inspect the original checkout via look. Source tools include rg, sed, git grep and python3. "
        "No edits, external commands, history, builds, network or delegation outside this interface."
    )
    if arm == study.Arm.KAST:
        text += (
            " Kast is optional. With a known declaration, try kast uses --name NAME --file PATH --line LINE"
            f" --relation-in {scope}. Run Kast directly without pipes. Read the separate callable references."
            " Check incomplete results in source."
        )
    text += (
        "\nPass one quoted command per inspection. Each source filename in this scope is unique. "
        "Send a first candidate via look check with a shell here-document. Give exactly two lines, "
        "one per label, e.g. A Example.kt:19 Example.kt:27 then B Sample.kt:90. Use basenames only, once per line number. "
        "A dash after a label means no edits. No declaration lines or comments. "
        "An editor changes each selected occurrence to the new name for that label. "
        "A passing check is final. On failure inspect the original source as needed, then send "
        "one complete replacement in the same format via look submit. Check for Received. "
        "If a tool returns session_id, poll with tools.write_stdin and empty chars until it finishes, "
        "including while the build is running. Aim for four minutes plus two for a revision, excluding build waits.\n"
    )
    for label, target in zip(packet.labels, packet.targets, strict=True):
        path, line, name = target.rsplit(":", 2)
        text += f"{label} — rename {name} in {path} at line {line} to {name}For{label}\n"
    return text


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--plan", action="store_true")
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "ARM"))
    mode.add_argument("--patch", type=str, metavar="PACKET", help="Read a candidate from standard input")
    mode.add_argument("--reference", type=str, metavar="PACKET", help="Print the reference edit list")
    args = parser.parse_args()
    base = args.checkout.resolve()
    study.oracle._require_revision(base, replica.REVISION)
    table, prior, _ = replica.frozen()
    new = choose(base, table, replica.parse_inventory(REFERENCES.read_text()), set(prior))
    if args.plan:
        for packet in new:
            print(packet.name, *packet.targets, sep="\t")
        parser.exit()
    if new != frozen():
        parser.error("Selected pairs differ from the frozen tasks")
    task = args.patch or args.reference or args.prompt[0]
    selected = {p.name: p for p in new}[task]
    if args.prompt:
        print(prompt(selected, study.Arm(args.prompt[1])), end="")
    elif args.reference:
        print(reference(selected, locations()), end="")
    else:
        import sys

        patch = change(base, selected, sys.stdin.read())
        if isinstance(patch, Rejected):
            parser.error(patch.problem)
        print(patch.diff, end="")
