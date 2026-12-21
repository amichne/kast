"""Audit a proposed set of Kotlin callers. All targets and substitutions come from compiler probes."""

import argparse
import hashlib
from collections import defaultdict
from pathlib import Path
from statistics import median

import agent_navigation as study
from agent_navigation import Arm, Packet, Runner
from review_placement import exact_mcnemar

type Lines = dict[str, frozenset[str]]


def rank(purpose: str, value: str) -> bytes:
    return hashlib.sha256(f"review-20261220/{purpose}/{value}".encode()).digest()


def propose(truth: Lines) -> Lines:
    """One new target per name, with a real caller of another declaration available as a decoy."""
    earlier = {t.rsplit(":", 1)[1] for p in (*study.plan(), *study.stage_packets("family")) for t in p.targets}
    names = defaultdict(list)
    for target in truth:
        name = target.rsplit(":", 1)[1]
        if name not in earlier and target.startswith(study.nav.MODULE + "/src/main/"):
            names[name].append(target)
    return proposals_for_names(names, truth, require_even=False)


def proposals_for_names(names: dict[str, list[str]], truth: Lines, *, require_even: bool) -> Lines:
    alternatives: dict[str, frozenset[str]] = {}
    for targets in names.values():
        union = frozenset().union(*(truth[t] for t in targets))
        eligible = [t for t in targets if 2 <= len(truth[t]) <= 24 and union - truth[t]]
        if eligible:
            target = min(eligible, key=lambda t: rank("target", t))
            alternatives[target] = union - truth[target]
    if require_even and len(alternatives) % 2:
        del alternatives[max(alternatives, key=lambda t: rank("order", t))]
    corrupt = set(sorted(alternatives, key=lambda t: rank("substitute", t))[:len(alternatives) // 2])
    proposals = {}
    for target in sorted(alternatives, key=lambda t: rank("order", t)):
        lines = truth[target]
        if target in corrupt:
            omit = min(lines, key=lambda site: rank("omit/" + target, site))
            add = min(alternatives[target], key=lambda site: rank("add/" + target, site))
            lines = (lines - {omit}) | {add}
        proposals[target] = lines
    return proposals


def packets(proposals: Lines, *, clarified: bool = False) -> tuple[Packet, ...]:
    targets = tuple(proposals)
    if len(targets) != 34:
        raise ValueError("Unexpected number of review targets")
    prefix = "clear" if clarified else "review"
    return tuple(Packet(f"{prefix}{i // 2 + 1:02}", targets[i:i + 2]) for i in range(0, len(targets), 2))


def corrections(truth: Lines, proposals: Lines) -> Lines:
    return {target: truth[target] ^ proposed for target, proposed in proposals.items()}


def header_only(answer: study.Answer, target: str, wanted: frozenset[str]) -> bool:
    """Diagnostic only. A header may itself be a listed line that needs removal."""
    header = target.rsplit(":", 1)[0]
    return header not in wanted and answer == wanted | {header}


def prompt(packet: Packet, proposals: Lines, arm: Arm) -> str:
    replication = packet.name.startswith("replica")
    project = "Kast" if replication else "http4k"
    module = study.RELATION_MODULE if replication else study.nav.MODULE
    guidance = ""
    if arm == Arm.KAST:
        guidance = (
            " Kast is optional. Run each Kast command directly, without pipes. "
            "If you know the declaration's file and line, go straight to "
            "kast uses --name NAME --file PATH --line LINE. Add --relation-in DIR to limit the search for uses. "
            f"Here DIR is {module}. Reuse a complete result, including zero sites, while the source and scope stay "
            "the same. For an exact declaration, leave --dispatch off. Incomplete results need source checks."
        )
    clarified = replication or packet.name.startswith("clear")
    if clarified:
        guidance += (
            " Only indented lines are proposed callers. The target identifies which API to review. "
            "Its coordinates alone are not a proposed caller. A line can also appear in the indented list, "
            "in which case check the call on that line."
        )
    body = []
    for label, target in zip(packet.labels, packet.targets, strict=True):
        location, name = target.rsplit(":", 1)
        if clarified:
            path, line = location.rsplit(":", 1)
            body.append(f"Target {label} — {name} in {path} at line {line}")
            body.append("Proposed callers")
            body.extend("    " + site for site in sorted(proposals[target]))
        else:
            body.append(f"{label} {location} {name}")
            body.extend(sorted(proposals[target]))
    return (
        f"Review two proposed caller lists for separate Kotlin API migrations in {project}. Each list should contain "
        f"all and only distinct lines statically calling that exact declaration in {module}/src including tests and "
        "fixtures. A plan may be correct. Flag missing callers and unrelated lines. Include implicit calls, exclude "
        "imports, callable references, declarations and other overloads or overrides. Check the receiver type. "
        f"Use only look to inspect {module}/src read-only from the {project} root. Source tools include rg, sed, "
        "git grep and python3. No builds, edits, history, network or delegation." + guidance + "\n"
        f"Pass one quoted command string per inspection, e.g. look 'rg -n foo {module}/src'. If a command returns "
        "session_id, wait for it with tools.write_stdin and empty chars. Aim for four minutes. "
        "Submit once via look submit with a shell here-document. Write one line per label listing ONLY locations "
        "that must change membership (both removals and additions, either order), each as a full path:line. "
        "Use A - if correct, A ? if unknown, or A path:line path:line for corrections. Repeat the full "
        "repository-relative path for every line. No commentary. Check for Received.\nProposals\n"
        + "\n".join(body) + "\n"
    )


def holm(values: dict[Runner, float]) -> dict[Runner, float]:
    """Adjust the two predeclared packet comparisons together, preserving the order of p-values."""
    if set(values) != set(Runner) or not all(0 <= p <= 1 for p in values.values()):
        raise ValueError("Expected a valid p-value per runner")
    first, second = sorted(values, key=values.__getitem__)
    adjusted = min(1.0, 2 * values[first])
    return {first: adjusted, second: max(adjusted, values[second])}


def report(plan: tuple[Packet, ...], answers: Lines, records: Path) -> None:
    pairs = study.pairs(plan, records.read_text(), tuple(Runner))
    probabilities = {}
    for runner in Runner:
        group = [pair for pair in pairs if pair.runner == runner]
        scores = study.summarize(group, answers)
        print(*runner.value, scores)
        wins = [0, 0]
        volumes = [[], []]
        correct = [0, 0]
        false_alarms = [0, 0]
        relaxed = [0, 0]
        relaxed_packets = [0, 0]
        for pair in group:
            perfect = []
            for i, sub in enumerate((pair.source, pair.kast)):
                count = sub.exposure.output_tokens
                if count is None:
                    raise ValueError("Review requires output token counts")
                volumes[i].append(count)
                results = []
                diagnostic = []
                for label, target in zip(pair.packet.labels, pair.packet.targets, strict=True):
                    wanted = answers[target]
                    result = study.grade(sub.answers[label], wanted)
                    results.append(result.raw_exact)
                    diagnostic.append(result.raw_exact or header_only(sub.answers[label], target, wanted))
                    if wanted:
                        correct[i] += result.raw_exact
                    else:
                        false_alarms[i] += bool(result.extra)
                perfect.append(all(results))
                relaxed[i] += sum(diagnostic)
                relaxed_packets[i] += all(diagnostic)
            if perfect[0] != perfect[1]:
                wins[perfect.index(True)] += 1
        probabilities[runner] = exact_mcnemar(*wins)
        print("  source then kast. perfect packet wins", wins, "ties", len(group) - sum(wins),
              "exact two-sided p", probabilities[runner])
        print("  complete corrections", correct, "false alarms", false_alarms)
        print("  ignoring only extra target headers. exact plans", relaxed, "perfect packets", relaxed_packets)
        print("  inspection output tokens", list(map(sum, volumes)), "median per packet", list(map(median, volumes)))
    for runner, value in holm(probabilities).items():
        print(*runner.value, "Holm-adjusted p", value)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--checkout", type=Path, help="Regrade on the clean pinned checkout")
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "ARM"), help="Print a review task")
    mode.add_argument("--plan", action="store_true", help="Print the target assignments for the inspection interface")
    parser.add_argument("--records", type=Path, help="Use the submitted records from a repeat")
    parser.add_argument("--clarified", action="store_true", help="Use the second, explicitly labelled presentation")
    args = parser.parse_args()
    document = study.oracle.load_frozen(study.ORACLE)
    probes = document.probes
    if args.checkout:
        root = args.checkout.resolve()
        study.oracle._require_revision(root, document.workspace.revision)
        verified, _ = study.oracle.frozen_probes(document, root)
        probes = verified.values()
    truth = {p.id: study.expected(p) for p in probes if isinstance(p, study.oracle.Compiled)}
    proposals = propose(truth)
    plan = packets(proposals, clarified=args.clarified)
    if args.plan:
        for packet in plan:
            print(packet.name, *packet.targets, sep="\t")
    elif packets(proposals) != study.plan(study.DATA / "review-packets.tsv"):
        parser.error("Review assignments differ from the frozen plan")
    elif args.prompt:
        selected = {p.name: p for p in plan}
        name, arm = args.prompt
        if name not in selected or arm not in Arm:
            parser.error("Specify a review packet and one of source or kast")
        print(prompt(selected[name], proposals, Arm(arm)), end="")
    else:
        records = study.DATA / ("clear.tsv" if args.clarified else "review.tsv")
        report(plan, corrections(truth, proposals), args.records or records)
