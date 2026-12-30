"""Decide if a repository can join the suite of `outside_use.py`, and draw its cases.

`admit` reads one profile and gives one result: ADMITTED with the number of functions and cases in each stratum, or the name of
the reason. It checks the revision, compiles everything once, makes the key and asks Kast one question. It starts no agent.

`compare` asks Kast about each function of the drawn cases and lists each difference from the key. A person then reads the
source: the key is wrong, or the difference is a finding about Kast. No difference removes a case.

Usage:
  python outside_use_admit.py admit --profile outside-use/profiles/NAME.json --checkout DIR --work DIR
  python outside_use_admit.py draw --set screen --cases NAME=N [--cases ...] --work DIR [--work ...]
  python outside_use_admit.py compare --set screen --repository NAME --checkout DIR

`admit` needs JAVA_HOME_<jdk> for each JDK of the profile. It writes the key, the build log and the result to the work directory,
which is outside this repository. `draw` reads the keys there. N is the number of cases in each stratum.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
import shutil
import subprocess
from collections.abc import Iterable, Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import cast

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import batch_oracle
import outside_use_key as keys
import tool_suites_agent as agent
from outside_use import FUNCTIONS, WITHOUT_USE, Asked, Case, CaseSet, InvalidProfile, Profile, Stratum, freeze, load
from outside_use_key import Disagreement, Key, LeftOut, Pooled
from tool_suites import Record

SEED = 20261230
# Both sources see the same program, so more than this share of differences means that one of them does not work here.
MOST_DISAGREEMENTS = 0.02


class Outcome(Enum):
    ADMITTED = "ADMITTED"
    INVALID_PROFILE = "INVALID_PROFILE"
    CHECKOUT_NOT_READY = "CHECKOUT_NOT_READY"
    MISSING_JDK = "MISSING_JDK"
    BUILD_FAILED = "BUILD_FAILED"
    BUILD_CHANGES_SOURCES = "BUILD_CHANGES_SOURCES"
    KEY_DISAGREES = "KEY_DISAGREES"
    TOO_FEW_FUNCTIONS = "TOO_FEW_FUNCTIONS"
    KAST_NOT_READY = "KAST_NOT_READY"


@dataclass(frozen=True)
class Admission:
    outcome: Outcome
    detail: str
    # The counts, when the key exists.
    key: Key | None

    def encode(self, repository: str) -> Record:
        document: Record = {"repository": repository, "outcome": self.outcome.value, "detail": self.detail}
        if self.key is None:
            return document
        return document | {
            "strata": {s.value: count(self.key.pooled, s) for s in Stratum},
            "left_out": {reason.name: self.key.left_out.get(reason, 0) for reason in LeftOut},
            "compared": self.key.compared,
            "disagreements": len(self.key.disagreements),
        }


def count(pooled: Iterable[Pooled], stratum: Stratum) -> Mapping[str, int]:
    held = [f for f in pooled if f.stratum is stratum]
    unused = sum(not f.outside for f in held)
    return {"functions": len(held), "without_use": unused, "cases": min(unused // WITHOUT_USE, (len(held) - unused) // (FUNCTIONS - WITHOUT_USE))}


def decide(key: Key) -> Admission:
    share = len(key.disagreements) / max(1, key.compared)
    if share > MOST_DISAGREEMENTS:
        return Admission(Outcome.KEY_DISAGREES, f"{len(key.disagreements)} of {key.compared} functions", key)
    empty = [s.value for s in Stratum if count(key.pooled, s)["cases"] == 0]
    if empty:
        return Admission(Outcome.TOO_FEW_FUNCTIONS, f"no complete case in {', '.join(empty)}", key)
    return Admission(Outcome.ADMITTED, f"{min(count(key.pooled, s)['cases'] for s in Stratum)} cases in each stratum", key)


def _git(checkout: Path, *arguments: str) -> str:
    return subprocess.run(["git", *arguments], cwd=checkout, capture_output=True, text=True, check=True).stdout.strip()


def went_wrong(output: str, reason: str) -> str:
    """The first compiler error, or what Gradle says went wrong when no compiler ran."""
    lines = output.splitlines()
    if not any(text.startswith("e: ") for text in lines) and "* What went wrong:" in lines:
        at = lines.index("* What went wrong:")
        return " ".join(text.strip(" >") for text in lines[at + 1 : at + 7] if text.strip())
    return reason


def admit(path: Path, checkout: Path, work: Path) -> tuple[str, Admission]:
    try:
        profile = Profile.read(path)
    except InvalidProfile as error:
        return path.stem, Admission(Outcome.INVALID_PROFILE, str(error), None)
    if _git(checkout, "rev-parse", "HEAD") != profile.revision or _git(checkout, "status", "--porcelain", "--untracked-files=no"):
        return profile.name, Admission(Outcome.CHECKOUT_NOT_READY, f"the checkout is not a clean {profile.revision}", None)
    for name, text in profile.ignored_files.items():
        # A file that Git sees would make the checkout differ from the revision.
        if subprocess.run(["git", "check-ignore", "-q", name], cwd=checkout, check=False).returncode != 0:
            return profile.name, Admission(Outcome.INVALID_PROFILE, f"Git does not ignore {name}", None)
        (checkout / name).write_text(text, encoding="utf-8")
    files, graph = keys.production_files(checkout, profile), work / "graph"
    shutil.rmtree(graph, ignore_errors=True)
    try:
        probes = keys.build(checkout, profile, files, graph)
    except keys.SetupError as error:
        return profile.name, Admission(Outcome.MISSING_JDK, str(error), None)
    except batch_oracle.oracle.SourcesChanged as error:
        return profile.name, Admission(Outcome.BUILD_CHANGES_SOURCES, " ".join(str(error).split()), None)
    except batch_oracle.CompileFailed as error:
        (work / "build.log").write_text(error.output, encoding="utf-8")
        return profile.name, Admission(Outcome.BUILD_FAILED, went_wrong(error.output, str(error)), None)
    (work / "uses.json").write_text(json.dumps([probe.encode() for probe in probes]) + "\n", encoding="utf-8")
    return profile.name, finish(profile, checkout, work, files, probes)


def finish(profile: Profile, checkout: Path, work: Path, files: keys.Files, probes: Sequence[batch_oracle.oracle.Compiled]) -> Admission:
    """All that follows the build."""
    graph = keys.Graph.read(work / "graph", profile)
    functions = batch_oracle.declared({p: lines for p, lines in files.items() if p.endswith(".kt")})
    class_files = keys.read_class_files(checkout, profile, files, functions, graph.usable)
    key = keys.make_key(profile, files, probes, class_files, graph)
    write_key(work / "key.json", profile, key)
    decided = decide(key)
    if decided.outcome is not Outcome.ADMITTED:
        return decided
    try:
        agent.start_kast(agent.Kast.find(), checkout)
    except (agent.SetupError, subprocess.TimeoutExpired) as error:
        return Admission(Outcome.KAST_NOT_READY, str(error), key)
    return decided


# The key on disk, between `admit` and `draw`.


def write_key(path: Path, profile: Profile, key: Key) -> None:
    path.write_text(json.dumps({
        "repository": profile.name, "revision": profile.revision, "source_roots": list(profile.source_roots),
        "omitted": [spot.directory for spot in profile.blind_spots],
        "pooled": [{"site": f.site, "name": f.name, "stratum": f.stratum.value, "outside": sorted(f.outside), "inside": f.inside} for f in key.pooled],
        "disagreements": [_encode(d) for d in key.disagreements],
    }, indent=1) + "\n", encoding="utf-8")


def _encode(d: Disagreement) -> Record:
    return {"site": d.site, "name": d.name, "compiler": list(d.compiler), "class_files": list(d.class_files)}


class NotAdmitted(Exception):
    """The last admission of the repository did not succeed, so no case can come from it."""


@dataclass(frozen=True)
class Pool:
    repository: str
    revision: str
    source_roots: tuple[str, ...]
    omitted: tuple[str, ...]
    functions: tuple[Pooled, ...]

    @staticmethod
    def read(work: Path) -> Pool:
        """The pool of an admitted repository only."""
        admission = json.loads((work / "admission.json").read_text(encoding="utf-8"))
        if Outcome(admission["outcome"]) is not Outcome.ADMITTED:
            raise NotAdmitted(f"NOT_ADMITTED: {admission['repository']} is {admission['outcome']}")
        document = json.loads((work / "key.json").read_text(encoding="utf-8"))
        return Pool(document["repository"], document["revision"], tuple(document["source_roots"]), tuple(document["omitted"]),
                    tuple(Pooled(f["site"], f["name"], Stratum(f["stratum"]), frozenset(f["outside"]), f["inside"]) for f in document["pooled"]))


# The draw.


class TooFew(Exception):
    """The pool cannot give the requested number of cases."""


def draw(pool: Pool, number: int, taken: Iterable[Case]) -> list[Case]:
    """`number` cases in each stratum. The seed, the pool and the taken cases decide all of them, and no function is in two."""
    earlier = [case for case in taken if case.repository == pool.repository]
    used = {function.site for case in earlier for function in case.functions}
    cases = []
    for stratum in Stratum:
        generator = random.Random(f"{SEED} {pool.repository} {stratum.value}")
        held = sorted((f for f in pool.functions if f.stratum is stratum), key=lambda f: f.site)
        generator.shuffle(held)
        free = [f for f in held if f.site not in used]
        without, with_use = [f for f in free if not f.outside], [f for f in free if f.outside]
        many = FUNCTIONS - WITHOUT_USE
        if len(without) < number * WITHOUT_USE or len(with_use) < number * many:
            raise TooFew(f"TOO_FEW_FUNCTIONS: {pool.repository} {stratum.value} has {len(with_use)} functions with a use and {len(without)} without")
        first = 1 + sum(case.stratum is stratum for case in earlier)
        for at in range(number):
            chosen = without[at * WITHOUT_USE : (at + 1) * WITHOUT_USE] + with_use[at * many : (at + 1) * many]
            generator.shuffle(chosen)
            cases.append(Case(f"{pool.repository}-{stratum.value}-{first + at:02d}", pool.repository, stratum, pool.source_roots, pool.omitted,
                              tuple(Asked(f.site, f.name, f.outside, f.inside) for f in chosen)))
    return cases


def command_draw(arguments: argparse.Namespace) -> int:
    chosen = CaseSet(arguments.set)
    try:
        pools = {pool.repository: pool for pool in map(Pool.read, arguments.work)}
    except NotAdmitted as error:
        print(error)
        return 1
    wanted = {name: int(number) for name, _, number in (text.partition("=") for text in arguments.cases)}
    if wanted.keys() != pools.keys():
        print(f"INVALID_ARGUMENTS: --cases names {sorted(wanted)}, and the work directories hold {sorted(pools)}")
        return 2
    taken: tuple[Case, ...] = ()
    match chosen:
        case CaseSet.SCREEN:
            if CaseSet.COMPARISON.path.exists():
                print("COMPARISON_DRAWN: a new screen could hold cases of the comparison")
                return 1
        case CaseSet.COMPARISON:
            taken = load(CaseSet.SCREEN.path)
    try:
        cases = [case for name in sorted(wanted) for case in draw(pools[name], wanted[name], taken)]
    except TooFew as error:
        print(error)
        return 1
    source: Record = {"seed": SEED, "subjects": {name: {
        "revision": pools[name].revision, "cases_in_each_stratum": wanted[name],
        "pool_sha256": hashlib.sha256(json.dumps(sorted((f.site, sorted(f.outside)) for f in pools[name].functions)).encode()).hexdigest(),
    } for name in sorted(wanted)}}
    freeze(cases, source, chosen.path)
    print(f"{len(cases)} cases in {chosen.path.name}")
    return 0


# Kast against the key.


class Match(Enum):
    """How an answer of Kast compares with the key for one function."""

    EQUAL = "the same lines outside the module, and Kast calls its list complete"
    DIFFERENT = "Kast calls another list complete, or a list that is not complete has a line that the key has not"
    NOT_COMPLETE = "each line of Kast is in the key, and Kast does not call its list complete"
    NO_ANSWER = "Kast gave no list"


@dataclass(frozen=True)
class Compared:
    case: str
    asked: Asked
    match: Match
    only_kast: tuple[str, ...]
    only_key: tuple[str, ...]
    # What Kast printed in the place of a list.
    printed: str


def compare(case: Case, asked: Asked, status: int, stdout: str) -> Compared:
    module = min((asked.site[:at] for root in case.source_roots if (at := asked.site.find(f"/{root}/")) >= 0), key=len)
    try:
        answer = json.loads(stdout)
        sites = {f"{use['file']}:{use['line']}" for use in [*answer["uses"], *answer["callable_reference_sites"]]}
        complete = answer["completeness"]["state"] == "COMPLETE"
    except (json.JSONDecodeError, KeyError, TypeError):
        return Compared(case.id, asked, Match.NO_ANSWER, (), (), f"exit {status}: {refusal(stdout)}")
    outside = {site for site in sites if in_question(case, site) and not site.startswith(tuple(f"{module}/{root}/" for root in case.source_roots))}
    more, less = tuple(sorted(outside - asked.outside)), tuple(sorted(asked.outside - outside))
    if more or (less and complete):
        return Compared(case.id, asked, Match.DIFFERENT, more, less, "")
    return Compared(case.id, asked, Match.EQUAL if complete else Match.NOT_COMPLETE, more, less, "")


def refusal(stdout: str) -> str:
    """Why Kast gave no list: the type of the rejection, and the reasons for the files that it could not read."""
    try:
        rejection = json.loads(stdout)["document"]["rejection"]
        summary = rejection["detail"]["evidence"]["original_evidence_summary_state"]["summary"]
        return " ".join([rejection["type"], *summary["omission_reasons"]])
    except (json.JSONDecodeError, KeyError, TypeError):
        return stdout[-300:]


def in_question(case: Case, site: str) -> bool:
    return any(f"/{root}/" in site for root in case.source_roots) and not any(site.startswith(f"{name}/") for name in case.omitted)


def command_compare(arguments: argparse.Namespace) -> int:
    checkout = arguments.checkout.resolve()
    agent.start_kast(agent.Kast.find(), checkout)

    def ask(held: tuple[Case, Asked]) -> Compared:
        case, asked = held
        path, _, line = asked.site.rpartition(":")
        done = subprocess.run(["kast", "uses", "--name", asked.name, "--file", path, "--line", line, "--relation-sources=production", "--json"],
                              cwd=checkout, capture_output=True, text=True, check=False, timeout=900)
        return compare(case, asked, done.returncode, done.stdout)

    wanted = [(case, asked) for case in load(CaseSet(arguments.set).path) if case.repository == arguments.repository for asked in case.functions]
    with ThreadPoolExecutor(4) as pool:
        found = list(pool.map(ask, wanted))
    print(json.dumps({
        "repository": arguments.repository, "kast": kast_version(), "functions": len(found),
        **{match.name: sum(c.match is match for c in found) for match in Match},
        "to_settle": [{"case": c.case, "site": c.asked.site, "name": c.asked.name, "match": c.match.name, "only_kast": c.only_kast,
                       "only_key": c.only_key, "printed": c.printed} for c in found if c.match is not Match.EQUAL],
    }, indent=1))
    return 1 if any(c.match is Match.DIFFERENT for c in found) else 0


def kast_version() -> str:
    return subprocess.run(["kast", "--version"], capture_output=True, text=True, check=True).stdout.strip()


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    command = commands.add_parser("admit")
    command.add_argument("--profile", type=Path, required=True)
    command.add_argument("--checkout", type=Path, required=True)
    command.add_argument("--work", type=Path, required=True)
    command = commands.add_parser("draw")
    command.add_argument("--set", choices=[held.value for held in CaseSet], required=True)
    command.add_argument("--cases", action="append", required=True, metavar="NAME=N")
    command.add_argument("--work", type=Path, action="append", required=True)
    command = commands.add_parser("compare")
    command.add_argument("--set", choices=[held.value for held in CaseSet], required=True)
    command.add_argument("--repository", required=True)
    command.add_argument("--checkout", type=Path, required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "compare":
        return command_compare(arguments)
    if arguments.command == "draw":
        return command_draw(arguments)
    work = arguments.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    # A run that stops must not leave the key of an earlier run for `draw`.
    for name in ("admission.json", "build.log", "uses.json", "key.json"):
        (work / name).unlink(missing_ok=True)
    name, admission = admit(arguments.profile.resolve(), arguments.checkout.resolve(), work)
    text = json.dumps(admission.encode(name), indent=1)
    (work / "admission.json").write_text(text + "\n", encoding="utf-8")
    print(text)
    return 0 if admission.outcome is Outcome.ADMITTED else 1


if __name__ == "__main__":
    raise SystemExit(main())
