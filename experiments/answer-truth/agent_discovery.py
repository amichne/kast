"""Choose held-out pairs and offer the same skill listing with two different sets of assets."""

import argparse
import hashlib
from enum import StrEnum
from itertools import permutations
from pathlib import Path

import agent_navigation as study
import agent_refactor as edits
import agent_refactor_check as grading
import agent_replication as replica

PLAN = study.DATA / "discovery-packets.tsv"
LOCAL = "8e0bc07c160c70f0e35bc4d693574699f6254705"
DESCRIPTION = (
    "Find Kotlin and Java callers, overrides, implementations, absence proofs, and every use that an edit "
    "or a signature change breaks in a Gradle workspace. Check or author declared effect sets. For symbol "
    "lookup alone, use `kast find NAME` without reading this skill. Read it for relations or after a rejected call."
)


REVISED = (
    "Find Kotlin and Java callers, overrides, implementations and edit impact in Gradle projects. "
    "For a known declaration, run `kast uses --name NAME --file PATH --line LINE`. Add `--relation-in DIR` to "
    "scope uses. Check calls and callable references. For a name alone, run `kast find NAME`. Read the skill "
    "for relations, absence proofs, declared effects or a rejected call."
)


class Listing(StrEnum):
    PREVIOUS = "previous"
    REVISED = "revised"


class Condition(StrEnum):
    SOURCE = "source"
    INSTALLED = "installed"
    LOCAL = "local"


type Menu = Condition | Listing


def order(number: int, *, listing: bool = False) -> list[tuple[study.Runner, Menu]]:
    patterns = tuple(permutations(tuple(Listing) if listing else tuple(Condition)))
    pattern = patterns[(number - 1) % len(patterns)]
    return [(runner, condition) for runner, sequence in [(study.Runner.SOL, pattern), (study.Runner.LUNA, pattern[::-1])]
            for condition in sequence]


def adjusted(values: list[float]) -> list[float]:
    if len(values) != 4 or not all(0 <= p <= 1 for p in values):
        raise ValueError("Expected two comparisons per runner")
    result = [0.0] * len(values)
    bound = 0.0
    for i, j in enumerate(sorted(range(len(values)), key=values.__getitem__)):
        bound = min(1.0, max(bound, values[j] * (len(values) - i)))
        result[j] = bound
    return result


def choose(checkout: Path) -> tuple[study.Packet, ...]:
    calls, review, _ = replica.frozen()
    refs = replica.parse_inventory(edits.REFERENCES.read_text())
    reserved = set(review) | {t for p in edits.frozen() for t in p.targets}
    sites = edits.locations()
    files = {}

    def editable(target: str) -> bool:
        for site in sites[target]:
            path, n = site.rsplit(":", 1)
            if path not in files:
                files[path] = (checkout / path).read_text().splitlines()
            if len(edits.occurrences(files[path][int(n) - 1], target.rsplit(":", 1)[1])) != 1:
                return False
        return True

    def rank(target: str) -> bytes:
        return hashlib.sha256(("discovery-20261220/" + target).encode()).digest()

    local = sorted(set(refs) - reserved, key=rank)
    spread = {}
    for target in sorted(calls.keys() - reserved - refs.keys(), key=rank):
        if (4 <= len(calls[target]) <= 24 and len({s.rsplit(":", 1)[0] for s in calls[target]}) >= 3
                and editable(target)):
            spread.setdefault(target.rsplit(":", 1)[1], target)
    if len(local) != 13 or len(spread) != 14 or not all(map(editable, local)):
        raise ValueError("The held-out screen changed")
    packets = []
    for i, (a, b) in enumerate(zip(local, list(spread.values())[:13], strict=True), 1):
        if a.rsplit(":", 1)[1] == b.rsplit(":", 1)[1] or not sites[a].isdisjoint(sites[b]):
            raise ValueError("Unexpected overlap between edits")
        packets.append(study.Packet(f"discover{i:02}", (a, b) if i % 2 else (b, a)))
    return tuple(packets)


def prompt(packet: study.Packet, condition: Menu) -> str:
    instructions = (
        f"Rename two Kotlin functions and update every use within {edits.SOURCE}, including tests. "
        "The editor renames both declarations and their implicit receiver labels. You supply all calls "
        "and callable references (::name) to each exact declaration. Use static binding and leave unrelated "
        "same-name functions alone.\n"
        "Inspect only that source tree, read-only, through look. Use one quoted command per inspection, e.g. "
        f"look 'rg -n foo {edits.SOURCE}'. Source tools include rg, sed, git grep and python3. "
        "No edits, builds, history, network, delegation or external inspections.\n"
    )
    if condition != Condition.SOURCE:
        description = REVISED if condition == Listing.REVISED else DESCRIPTION
        instructions += (
            f"Optional tool available via look — kast. Skill listing: {description}\n"
            "Open the skill with look skill or its command reference with look recipes. "
            "Use one Kast command per inspection without pipes.\n"
        )
    instructions += (
        "Submit one final edit list using look submit with a shell here-document. Write two lines, "
        "one per label, e.g. A Example.kt:19 Example.kt:27 then B Sample.kt:90. Use basenames only, "
        "repeating the filename for every line number. Names of files are unique in scope. "
        "Use a dash after the label for no edits. No declaration lines or comments. "
        "Confirm Received. If an inspection returns session_id, poll with tools.write_stdin and empty "
        "chars until it finishes. Aim for four minutes.\n"
    )
    for label, target in zip(packet.labels, packet.targets, strict=True):
        path, line, name = target.rsplit(":", 2)
        instructions += f"{label} — rename {name} in {path} at line {line} to {name}For{label}\n"
    return instructions


def request(views: Path, condition: Menu, command: str) -> study.Inspection:
    if condition == Condition.SOURCE:
        if command in ("skill", "recipes"):
            raise ValueError("Use a source inspection")
        return study.inspection(command, study.Arm.SOURCE)
    folder = views / condition
    if command in ("skill", "recipes"):
        page = "SKILL.md" if command == "skill" else "recipes.md"
        return study.Inspection(command, ("cat", str(folder / page)))
    req = study.inspection(command, study.Arm.KAST)
    if req.argv in (("kast", "--help"), ("kast", "-h")):
        return study.Inspection("help", ("cat", str(folder / "help.txt")))
    if req.argv[:2] == ("kast", "uses"):
        return study.Inspection(req.kind, ("sh", str(folder / "scripts/kast-recipe"), *req.argv[1:]))
    return req


def session_request(views: Path, name: str, condition: str, command: str) -> study.Inspection:
    menu = Listing(condition) if condition in Listing else Condition(condition)
    req = request(views, menu, command)
    if isinstance(menu, Listing) and req.kind == "uses":
        packet = next(p for p in study.plan(PLAN) if p.name == name)
        return study.Inspection(command_label(packet, req), req.argv)
    return req


def command_label(packet: study.Packet, request: study.Inspection) -> str:
    """Keep the matched target, never a participant's raw command."""
    if request.kind != "uses":
        return request.kind
    flags = {}
    args = iter(request.argv[3:])  # sh, the pinned script, uses
    for token in args:
        key, eq, value = token.partition("=")
        if key == "--dispatch":
            return "uses"
        if key in ("--name", "--file", "--line"):
            if key in flags:
                return "uses"
            flags[key] = value if eq else next(args, "")
    candidate = flags.get("--file", "").removeprefix("./"), flags.get("--line"), flags.get("--name")
    for label, target in zip(packet.labels, packet.targets, strict=True):
        if candidate == tuple(target.rsplit(":", 2)):
            return "uses." + label
    return "uses"


def qualify(root: Path, tasks: tuple[study.Packet, ...]) -> None:
    sites = edits.locations()
    references = replica.parse_inventory(edits.REFERENCES.read_text())
    first = tasks[0].targets[0]
    missed = sites | {first: sites[first] - {min(references[first])}}
    for i, packet in enumerate((tasks[0], *tasks)):
        answer = edits.reference(packet, sites if i else missed)
        change = edits.change(root / "kast-target", packet, answer)
        if not isinstance(change, edits.Change):
            raise ValueError(change.problem)
        outcome = grading.check(root, change)
        print(packet.name if i else "control", change.digest, outcome.status, sep="\t", flush=True)
        if outcome.status != (grading.Result.PASS if i else grading.Result.COMPILE_ERROR):
            raise ValueError(f"Unexpected qualification result for {packet.name}: {outcome}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--plan", action="store_true")
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "CONDITION"))
    mode.add_argument("--qualify", type=Path, help="Build reference changes using a separate grader checkout")
    args = parser.parse_args()
    tree = args.checkout.resolve()
    study.oracle._require_revision(tree, replica.REVISION)
    plan = choose(tree)
    if args.plan:
        for task in plan:
            print(task.name, *task.targets, sep="\t")
    elif plan != study.plan(PLAN):
        raise ValueError("Assignment drift")
    elif args.qualify:
        if (args.qualify / "kast-target").resolve() != tree:
            raise ValueError("Unexpected target checkout")
        qualify(args.qualify.resolve(), plan)
    else:
        key, arm = args.prompt
        print(prompt(next(t for t in plan if t.name == key), Listing(arm) if arm in Listing else Condition(arm)), end="")
