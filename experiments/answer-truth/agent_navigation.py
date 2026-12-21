"""Grade searches against frozen http4k compiler probes and share paired records with test selection.

Here both participants start from the declaration. Neither gets a retrieval list.
See agent-navigation.md for the development packets and the limits of the receipts.
"""

import argparse
import re
import shlex
import string
from collections.abc import Callable
from dataclasses import dataclass
from enum import Enum, StrEnum
from pathlib import Path

import compiler_oracle as oracle
import navigation as nav


class Arm(StrEnum):
    SOURCE = "source"
    KAST = "kast"


class Unanswered(Enum):
    UNKNOWN = "?"
    MALFORMED = "invalid edit"


@dataclass(frozen=True)
class NonstandardLines:
    """Preserve a scorable location set without giving strict credit for its presentation."""
    sites: frozenset[str]
    grouped: bool
    duplicates: bool
    signed: bool


type Answer = frozenset[str] | NonstandardLines | Unanswered


def parse_answers(text: str, targets: tuple[str, ...], *, files: bool = False,
                  valid_site: Callable[[str], bool] = nav.valid_site) -> dict[str, Answer]:
    answers: dict[str, Answer] = {}
    for line in text.splitlines():
        fields = line.split()
        if len(fields) < 2 or fields[0] in answers:
            raise ValueError(f"Missing sites or duplicate answer: {line}")
        key, *sites = fields
        if sites == ["?"]:
            answers[key] = Unanswered.UNKNOWN
        elif sites == ["-"]:
            answers[key] = frozenset()
        elif files:
            if not all(re.fullmatch(r"[\w-]+\.kt", site) for site in sites):
                raise ValueError(f"Expected test file names for {key}")
            names = frozenset(sites)
            answers[key] = (names if len(names) == len(sites) else
                            NonstandardLines(names, grouped=False, duplicates=True, signed=False))
        else:
            expanded = []
            signed = grouped = False
            for site in sites:
                path, numbers = site.rsplit(":", 1)
                if path.startswith(("+", "-")):
                    signed = True
                    path = path[1:]
                grouped |= "," in numbers
                expanded.extend(f"{path}:{n}" for n in numbers.split(","))
            if not all(map(valid_site, expanded)):
                raise ValueError(f"Invalid location for {key}")
            locations = frozenset(expanded)
            duplicates = len(expanded) != len(locations)
            if grouped or duplicates or signed:
                answers[key] = NonstandardLines(locations, grouped=grouped, duplicates=duplicates, signed=signed)
            else:
                answers[key] = locations
    if not targets or len(targets) != len(set(targets)) or set(answers) != set(targets):
        raise ValueError(f"Expected exactly one answer per target in {targets}")
    return answers


def expected(probe: oracle.Probe) -> frozenset[str]:
    if not isinstance(probe, oracle.Compiled):
        raise ValueError(f"No compiler answer for {probe.id}")
    return oracle.expected_sites(probe.uses, lambda site: site.startswith(nav.MODULE + "/src/"))


def grade(answer: Answer, sites: frozenset[str]) -> nav.Grade:
    if isinstance(answer, Unanswered):
        return nav.Grade(sites, frozenset(), raw_exact=False, unanswered=True)
    if isinstance(answer, NonstandardLines):
        return nav.Grade(sites - answer.sites, answer.sites - sites, raw_exact=False)
    return nav.Grade(sites - answer, answer - sites, raw_exact=sites == answer)


@dataclass(frozen=True)
class Exposure:
    commands: int
    attempts: int
    successes: int
    bytes: int
    queried: frozenset[str]
    clipped: int
    output_tokens: int | None


SEMANTIC = {"uses", "query", "find", "callers", "implementations", "callees", "walk"}
INFORMATION = {"status", "help", "--help", "--version"}
REVIEW_PASSES = ("review", "clear")
KAST_STAGES = ("select", "replica", "refactor", "discover")
TOKENIZED = (*REVIEW_PASSES, *KAST_STAGES)
RELATION_MODULE = "kotlin/engine/relation/contract"


def relation_site(site: str) -> bool:
    prefix = rf"{RELATION_MODULE}/src/(?:main|test)/kotlin/"
    return bool(re.fullmatch(prefix + r"(?:[\w.-]+/)*[\w.-]+\.kt:[1-9]\d*", site)
                and not {".", ".."}.intersection(site.split("/")))


def refactor_site(site: str) -> bool:
    return bool(re.fullmatch(r"[\w.-]+\.kt:[1-9]\d{0,6}", site))


def refactor_answers(lines: list[str], labels: tuple[str, ...]) -> dict[str, Answer]:
    """Keep rejected editor input in the sample. Never repair a label or location on its behalf."""
    result: dict[str, Answer] = {label: Unanswered.MALFORMED for label in labels}
    if len(lines) != len(labels):
        return result
    for label in labels:
        matching = [line for line in lines if line.split()[:1] == [label]]
        if len(matching) == 1:
            try:
                result[label] = parse_answers(matching[0], (label,), valid_site=refactor_site)[label]
            except ValueError:
                continue
    return result


class Workspace(Enum):
    HTTP4K = ("http4k", nav.REVISION, "jdk21")
    KAST = ("kast-target", "eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d", "jdk25")

    def __init__(self, directory: str, revision: str, jdk: str):
        self.directory = directory
        self.revision = revision
        self.jdk = jdk

    @classmethod
    def for_packet(cls, name: str) -> "Workspace":
        return cls.KAST if name.startswith(KAST_STAGES) else cls.HTTP4K


@dataclass(frozen=True)
class Inspection:
    kind: str
    argv: tuple[str, ...]


def inspection(command: str, arm: Arm) -> Inspection:
    """Attribute a cooperative participant's command. The shell is not a security boundary."""
    if command.startswith("kast ") and arm == Arm.KAST:
        args = tuple(shlex.split(command))
        if (len(args) < 2 or args[1] not in SEMANTIC | INFORMATION
                or any(arg in {"|", ">", "<", "&&", ";"} for arg in args)):
            raise ValueError("Use a single read-only Kast command")
        return Inspection("help" if "--help" in args or "-h" in args else args[1], args)
    # The second workspace has a literal package directory named kast.
    checked = command.replace("io/github/amichne/kast/relation/contract/", "")
    if re.search(r"(?i)\bkast\b|\.\./|/workspace/|\.codex|\.git/", checked):
        raise ValueError("Outside the source comparison")
    return Inspection("source", ("/bin/bash", "--noprofile", "--norc", "-c", command))


def exposure(text: str, arm: Arm, *, limited: bool = False, tokenized: bool = False) -> Exposure:
    """Read one command kind, exit code and output byte count per line."""
    commands = attempts = successes = size = clipped = tokens = 0
    queried = set()
    for line in text.splitlines():
        kind, status, length, *counts = line.split("\t")
        if re.fullmatch(r"uses\.[A-Z]", kind):
            kind, label = kind.split(".")
            if status == "0":
                queried.add(label)
        document = tokenized and kind in ("skill", "recipes")
        if kind != "source" and (arm == Arm.SOURCE or (not document and kind not in SEMANTIC | INFORMATION)):
            raise ValueError(f"Unexpected {arm} command: {kind}")
        if not status.isdecimal() or not length.isdecimal():
            raise ValueError("Expected nonnegative status and byte count")
        if len(counts) != int(tokenized):
            raise ValueError("Unexpected or missing output token count")
        if tokenized:
            count = int(counts[0])
            if not 0 <= count <= int(length) or (count == 0) != (int(length) == 0):
                raise ValueError("Inconsistent output token count")
            tokens += count
        if limited and (int(length) > OUTPUT_LIMIT or size + int(length) > SESSION_LIMIT or size >= SESSION_LIMIT):
            raise ValueError("Inspection or session exceeded the output limit")
        commands += 1
        size += int(length)
        clipped += limited and status == "125"
        if kind in SEMANTIC:
            attempts += 1
            successes += int(status) == 0
    if not commands:
        raise ValueError("Missing command receipt")
    return Exposure(commands, attempts, successes, size, frozenset(queried), clipped, tokens if tokenized else None)


class Runner(Enum):
    SOL = ("gpt-6.2-sol", "low")
    LUNA = ("gpt-6-luna", "high")


@dataclass(frozen=True)
class Packet:
    name: str
    targets: tuple[str, ...]

    def __post_init__(self) -> None:
        if not 1 <= len(self.targets) <= len(string.ascii_uppercase) or len(set(self.targets)) != len(self.targets):
            raise ValueError("A packet requires one to 26 distinct targets")

    @property
    def labels(self) -> tuple[str, ...]:
        return tuple(string.ascii_uppercase[:len(self.targets)])


@dataclass(frozen=True)
class Submission:
    build: str
    exposure: Exposure
    answers: dict[str, Answer]


@dataclass(frozen=True)
class Pair:
    packet: Packet
    runner: Runner
    source: Submission
    kast: Submission


def require_build(build: str, workspace: Workspace = Workspace.HTTP4K) -> None:
    revision, version, checkout = build.split()
    if (checkout != workspace.revision or not re.fullmatch("[0-9a-f]{40}", revision)
            or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version)):
        raise ValueError(f"Invalid build or checkout: {build}")


def pairs(packets: tuple[Packet, ...], records: str, runners: tuple[Runner, ...]) -> list[Pair]:
    """Require a full crossing and a matching build before counting any wins."""
    cells = {(p.name, r, a): p for p in packets for r in runners for a in Arm}
    if not cells or len(cells) != len(packets) * len(runners) * len(Arm):
        raise ValueError("Empty or duplicate plan")
    observed: dict[tuple[str, Runner, Arm], Submission] = {}
    for row in records.splitlines():
        name, model, effort, condition, build, events, *lines = row.split("\t")
        arm = Arm(condition)
        key = (name, Runner((model, effort)), arm)
        if key not in cells or key in observed:
            raise ValueError(f"Unplanned or repeated session: {key}")
        require_build(build, Workspace.for_packet(name))
        receipt = exposure(events.replace(" ", "\n").replace(":", "\t"), arm,
                           limited=name.startswith("budget"), tokenized=name.startswith(TOKENIZED))
        if not receipt.queried.issubset(cells[key].labels):
            raise ValueError(f"Query outside packet {name}")
        if name.startswith("refactor"):
            answers = refactor_answers(lines, cells[key].labels)
        else:
            validate = relation_site if name.startswith("replica") else nav.valid_site
            answers = parse_answers("\n".join(lines), cells[key].labels, files=name.startswith("select"),
                                    valid_site=validate)
        observed[key] = Submission(build, receipt, answers)
    if cells.keys() != observed.keys():
        raise ValueError(f"Missing sessions: {cells.keys() - observed.keys()}")
    if len({s.build for s in observed.values()}) != 1:
        raise ValueError("Different builds within one stage")
    result = []
    for packet in packets:
        for runner in runners:
            source = observed[packet.name, runner, Arm.SOURCE]
            kast = observed[packet.name, runner, Arm.KAST]
            result.append(Pair(packet, runner, source, kast))
    return result


@dataclass(frozen=True)
class Totals:
    exact: int
    location_sets_exact: int
    missing: int
    extra: int
    unanswered: int
    commands: int
    bytes: int
    attempts: int
    successes: int
    sessions_with_attempt: int
    labeled_successes: int
    clipped: int
    packets_correct: int


@dataclass(frozen=True)
class OutputComparison:
    pairs: int
    fewer_with_kast: int
    solved_by_both: int
    fewer_on_shared_solutions: int


def compare_output(group: list[Pair], solved_by_both: set[str]) -> OutputComparison:
    """Count lower inspection output on all pairs and on the subset with two correct solutions."""
    packets = {p.packet.name for p in group}
    if len(packets) != len(group) or len({p.runner for p in group}) != 1 or not solved_by_both <= packets:
        raise ValueError("Expected one runner and unique, known packets")
    fewer = set()
    for pair in group:
        source = pair.source.exposure.output_tokens
        kast = pair.kast.exposure.output_tokens
        if source is None or kast is None:
            raise ValueError("Missing inspection token counts")
        if kast < source:
            fewer.add(pair.packet.name)
    return OutputComparison(len(group), len(fewer), len(solved_by_both), len(solved_by_both & fewer))


@dataclass(frozen=True)
class Summary:
    questions: int
    source: Totals
    kast: Totals
    source_only: int
    kast_only: int
    output: OutputComparison | None


def summarize(group: list[Pair], truth: dict[str, frozenset[str]]) -> Summary:
    if len({pair.runner for pair in group}) != 1:
        raise ValueError("Report one runner at a time")
    targets = [target for pair in group for target in pair.packet.targets]
    if len(set(targets)) != len(targets):
        raise ValueError("Repeated target within an analysis")

    def counts(submissions: list[Submission]) -> tuple[Totals, set[str]]:
        results = {
            target: grade(submission.answers[label], truth[target])
            for pair, submission in zip(group, submissions, strict=True)
            for label, target in zip(pair.packet.labels, pair.packet.targets, strict=True)
        }
        hits = {key for key, result in results.items() if result.raw_exact}
        receipts = [s.exposure for s in submissions]
        return Totals(
            len(hits), sum(g.exact for g in results.values()),
            sum(len(g.missing) for g in results.values()), sum(len(g.extra) for g in results.values()),
            sum(g.unanswered for g in results.values()), sum(r.commands for r in receipts),
            sum(r.bytes for r in receipts), sum(r.attempts for r in receipts), sum(r.successes for r in receipts),
            sum(r.attempts > 0 for r in receipts), sum(len(r.queried) for r in receipts),
            sum(r.clipped for r in receipts),
            sum(hits.issuperset(pair.packet.targets) for pair in group),
        ), hits

    source, left = counts([p.source for p in group])
    kast, right = counts([p.kast for p in group])
    output = None
    if any(s.exposure.output_tokens is not None for pair in group for s in (pair.source, pair.kast)):
        shared = left & right
        output = compare_output(group, {p.packet.name for p in group if shared.issuperset(p.packet.targets)})
    return Summary(len(targets), source, kast, len(left - right), len(right - left), output)


DATA = Path(__file__).resolve().parent / "agent-navigation"
ORACLE = DATA.parent / "cases" / "compiler-http4k-core.json"
STAGES = ("smoke", "orient", "stress", "check", "guided", "family", "budget")
SESSION_LIMIT = 32 * 1024
OUTPUT_LIMIT = 4 * 1024


def plan(path: Path = DATA / "packets.tsv") -> tuple[Packet, ...]:
    rows = (line.split("\t") for line in path.read_text().splitlines())
    return tuple(Packet(name, tuple(ids)) for name, *ids in rows)


def stage_packets(stage: str) -> tuple[Packet, ...]:
    if stage not in STAGES:
        raise ValueError(f"Unknown stage: {stage}")
    if stage == "guided":
        return tuple(Packet(p.name.replace("check", "guided"), p.targets) for p in stage_packets("check"))
    if stage == "family":
        return plan(DATA / "families.tsv")
    if stage == "budget":
        return tuple(Packet(p.name.replace("family", "budget"), p.targets) for p in stage_packets("family"))
    return tuple(p for p in plan() if p.name.startswith(stage))


def prompt(packet: Packet, arm: Arm) -> str:
    """Select the instruction variant before the run. The oracle answers never enter the prompt."""
    tools = "Use source tools such as rg, git grep, sed and python3."
    if packet.name.startswith(("guided", "family", "budget")):
        tools += (
            " Count only calls statically resolved to the given declaration. Exclude calls bound to another"
            " declaration in its override chain. An empty set is valid. Check implicit operator syntax."
            " Use python3 for scripts."
        )
        if arm == Arm.KAST:
            tools += (
                " For each target, first run 'kast uses --name NAME --file PATH --line LINE --relation-in core/core'"
                " directly with its coordinates. Reuse complete results, including zero sites. Keep callable references"
                " separate. Inspect source for gaps or ambiguous rows. Use 'kast --help' if needed."
            )
    elif arm == Arm.KAST:
        tools += " You may also use Kast for Kotlin navigation. See 'kast --help'. Run each Kast command directly without pipes."
        if packet.name not in ("smoke", "orient"):
            tools += (
                " For an exact declaration, try 'kast uses --name NAME --file PATH --line LINE --relation-in core/core'."
                " Reuse complete results. Separate callable references and investigate gaps in source."
            )
    if packet.name.startswith(("family", "budget")):
        tools += (
            " These declarations have the same name. Keep separate lists keyed by declaration file and line."
            " Check the receiver and arguments when a match is ambiguous. Repeat the full path for every line."
            " Do not group numbers with commas. Verify each answer against its own list before submitting."
        )
    if packet.name.startswith("budget"):
        tools += (
            f" You have {SESSION_LIMIT} bytes of inspection output total and at most {OUTPUT_LIMIT} bytes per command."
            " The interface reports remaining bytes. Exit 125 means the output was cut off or the budget is spent."
            " Work selectively. Use compact paths, line numbers, filters or head -c for source searches."
            " You may still submit after the budget is spent."
        )
    if packet.name.startswith(("check", "guided", "family", "budget")):
        tools += (
            " If a command returns a session_id, collect its output with tools.write_stdin and empty chars."
            " Wait for the result before repeating a search."
        )
    targets = []
    for key, target in zip(packet.labels, packet.targets, strict=True):
        location, name = target.rsplit(":", 1)
        targets.append(f"{key} {location} {name}")
    minutes = "two" if packet.name == "smoke" else "four"
    return (
        "Find all distinct lines calling each exact declaration in http4k core/core/src including tests and fixtures. "
        "Include implicit calls. Exclude declarations, imports, callable references, documentation and other overloads. "
        "Use only the supplied interface, read only files under core/core/src, and do not build, edit, consult history, "
        "use the network or delegate. " + tools + "\n"
        "Pass one quoted command string to look per inspection, for example look 'rg -n foo core/core/src'. "
        f"The working directory is the http4k root. Aim for {minutes} minutes, with no fixed command count. "
        "Submit once using look submit with a shell here-document. Write one line per target, "
        "e.g. A path:line path:line with full repository-relative paths, A - for no calls or A ? for unknown. "
        "No commentary in the submission.\nTargets\n" + "\n".join(targets) + "\n"
    )


def record(session: Path, *, initial: bool = False) -> str:
    name, runner, condition = session.name.rsplit("-", 2)
    model, effort = Runner[runner.upper()].value
    version = (session / "version").read_text().strip()
    require_build(version, Workspace.for_packet(name))
    events = (session / ("initial-events" if initial else "events")).read_text()
    exposure(events, Arm(condition), limited=name.startswith("budget"), tokenized=name.startswith(TOKENIZED))
    answers = (session / ("candidate" if initial else "answer")).read_text().splitlines()
    return "\t".join((name, model, effort, condition, version, events.strip().replace("\t", ":").replace("\n", " "),
                      *answers))


def print_report(checkout: Path, details: bool, records_dir: Path, stages: tuple[str, ...]) -> None:
    document = oracle.load_frozen(ORACLE)
    oracle._require_revision(checkout, document.workspace.revision)
    probes, _ = oracle.frozen_probes(document, checkout)
    truth = {target: expected(probes[target]) for stage in stages for packet in stage_packets(stage)
             for target in packet.targets}
    print("stage model effort packets n source_exact kast_exact source_only kast_only")
    for stage in stages:
        selected = stage_packets(stage)
        runners = (Runner.SOL,) if stage == "smoke" else tuple(Runner)
        records = (records_dir / f"{stage}.tsv").read_text()
        sessions = pairs(selected, records, runners)
        for runner in runners:
            group = [pair for pair in sessions if pair.runner == runner]
            stats = summarize(group, truth)
            print(stage, *runner.value, len(group), stats.questions, stats.source.exact, stats.kast.exact,
                  stats.source_only, stats.kast_only)
            if details:
                print("  source", stats.source)
                print("  kast  ", stats.kast)
                for pair in group:
                    for submission, arm in ((pair.source, Arm.SOURCE), (pair.kast, Arm.KAST)):
                        for key, target in zip(pair.packet.labels, pair.packet.targets, strict=True):
                            answer = submission.answers[key]
                            score = grade(answer, truth[target])
                            if not score.raw_exact:
                                print(" ", pair.packet.name, key, arm, target, "unanswered", score.unanswered,
                                      "grouped", isinstance(answer, NonstandardLines) and answer.grouped,
                                      "duplicates", isinstance(answer, NonstandardLines) and answer.duplicates,
                                      "signed", isinstance(answer, NonstandardLines) and answer.signed,
                                      "missing", sorted(score.missing), "extra", sorted(score.extra))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--checkout", type=Path, help="Regrade recorded answers on this http4k checkout")
    mode.add_argument("--record", type=Path, nargs="+", help="Print receipt rows for completed sessions")
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "ARM"), help="Print just the participant task")
    parser.add_argument("--details", action="store_true")
    parser.add_argument("--stage", choices=STAGES, help="Regrade one stage")
    parser.add_argument("--records", type=Path, default=DATA, help="Read stage TSVs from a new run")
    args = parser.parse_args()
    if args.record:
        for directory in args.record:
            print(record(directory))
    elif args.prompt:
        name, arm = args.prompt
        packets = {p.name: p for stage in STAGES for p in stage_packets(stage)}
        if name not in packets or arm not in Arm:
            parser.error("Specify a planned packet and one of source or kast")
        print(prompt(packets[name], Arm(arm)), end="")
    else:
        print_report(args.checkout.resolve(), args.details, args.records, (args.stage,) if args.stage else STAGES)
