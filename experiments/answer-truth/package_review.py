"""Plan ten-signature reviews from the compiler keys. Score submitted artifacts through Promptfoo."""

import functools
import hashlib
import os
from collections import defaultdict
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path

import change_sets
import compiler_oracle as oracle
import name_frequency as nf
from navigation import Record

WIDTH = 10
# All four of these overloads are ambiguous under Kotlin interface delegation. See name-frequency-konsist.md.
DELEGATED = frozenset({"assertArchitecture"})


def select(project: str, targets: Iterable[nf.Target]) -> tuple[nf.Case, ...]:
    """Use disjoint batches in each package, with the most calls first, then the most unrelated name hits."""
    groups: dict[Path, list[nf.Target]] = defaultdict(list)
    for target in targets:
        if target.expected and target.name not in DELEGATED:
            groups[Path(target.file).parent].append(target)
    cases = []
    for directory, rest in sorted(groups.items()):
        number = 0
        while len(rest) >= WIDTH:
            picked = []
            for t in sorted(rest, key=lambda t: (-len(t.expected), t.id))[:WIDTH]:
                picked.append(t)
                if sum(len(x.expected) for x in picked) > change_sets.SOLVED.sites:
                    break
            else:
                break
            others = sorted((t for t in rest if t not in picked), key=lambda t: (-len(t.text - t.expected), t.id))
            picked.extend(others[: WIDTH - len(picked)])
            number += 1
            case = nf.Case(f"{project}-{directory.name}-{number}", tuple(sorted(picked, key=lambda t: t.id)))
            if not change_sets.Size(len(picked), case.calls).exceeds(change_sets.SOLVED):
                raise ValueError("Review no longer exceeds the solved size")
            cases.append(case)
            rest = [t for t in rest if t not in picked]
    return tuple(cases)


def workspace(case: nf.Case) -> nf.Workspace:
    return nf.WORKSPACES[case.name.split("-", 1)[0]]


def checkout(project: str) -> Path:
    return (Path(os.environ["REVIEW_CHECKOUTS"]) / project).resolve(strict=True)


@functools.cache
def cases_for(project: str) -> tuple[nf.Case, ...]:
    root = checkout(project)
    spec = nf.WORKSPACES[project]
    frozen = oracle.load_frozen(nf.KONSIST.oracle_file if spec == nf.KONSIST else change_sets.CASES)
    oracle._require_revision(root, frozen.workspace.revision)
    _, files = oracle.frozen_probes(frozen, root)
    return select(project, nf.module_targets(frozen.probes, files, spec.path))


@functools.cache
def catalog() -> dict[str, nf.Case]:
    cases = [case for project in nf.WORKSPACES for case in cases_for(project)]
    rows = {case.name: case for case in cases}
    if not cases or len(rows) != len(cases):
        raise ValueError("Empty or duplicate review IDs")
    return rows


def screen(project: str) -> frozenset[str]:
    """One third of each project, sampled before asking either arm."""
    names = [c.name for c in cases_for(project)]
    order = sorted(names, key=lambda name: hashlib.sha256(f"review-20261229:{name}".encode()).digest())
    return frozenset(order[:len(names) // 3])


def declarations(case: nf.Case) -> str:
    return "label\tname\tfile\tline\n" + "".join(
        f"{label}\t{t.name}\t{t.file}\t{t.line}\n" for label, t in case.labelled
    )


def variables(case: nf.Case) -> dict[str, str]:
    task = (
        "Save the requested answer in impact.txt in the working directory. You can use scripts. "
        "The same labels, names, files and declaration lines are in changes.tsv with a header.\n"
    ) + nf.prompt(case, workspace(case))
    return {"case_id": case.name, "task": task}


def instructions(case: nf.Case, arm: nf.Arm) -> str:
    task = variables(case)["task"]
    if arm is nf.Arm.KAST:
        task += (
            "\nYou also have Kast's reports in evidence/F01.json and so on, one per label. "
            "Each is the raw output of kast uses --json for that declaration, scoped to this module. "
            "Check completeness.state and any gaps. The uses list contains file and line. "
            "Callable references are separate. Use source for anything unresolved.\n"
        )
    return task


def generate_tests() -> list[Record]:
    return [
        {"description": f"{case.name} package review", "vars": variables(case)}
        for case in catalog().values()
    ]


def question(context: Record) -> nf.Case:
    case = catalog()[context["vars"]["case_id"]]
    if context["vars"]["task"].strip() != variables(case)["task"].strip():
        raise ValueError("Prompt differs from the pinned declarations")
    return case


@dataclass(frozen=True)
class Grade:
    exact_lists: int
    trusted: int
    misleading: int
    missing: int
    extra: int
    functions: int
    malformed: bool

    @property
    def exact(self) -> bool:
        return not self.malformed and self.exact_lists == self.functions

    @property
    def complete(self) -> bool:
        return self.exact and self.trusted == self.functions


def score(case: nf.Case, spec: nf.Workspace, answer: str) -> Grade:
    """The ledger is machine-readable. Reject extraneous labels, duplicate sites and malformed rows."""
    claims = nf.parse(answer, case, spec)
    labels = set()
    malformed = False
    for row in answer.splitlines():
        if not row.strip():
            continue
        label, *fields = row.split()
        if label in labels or label not in claims or len(fields) < 2:
            malformed = True
        elif fields[0] not in {c.value for c in nf.Confidence} or len(set(fields[1:])) != len(fields) - 1:
            malformed = True
        labels.add(label)
    verdicts = list(nf.grade(claims, case).values())
    missing = extra = 0
    for label, target in case.labelled:
        claim = claims[label]
        if isinstance(claim, nf.Unreadable):
            malformed = True
            missing += len(target.expected)
        else:
            missing += len(target.expected - claim.sites)
            extra += len(claim.sites - target.expected)
    trusted = verdicts.count(nf.Verdict.TRUSTED)
    return Grade(trusted + verdicts.count(nf.Verdict.CAUTIOUS), trusted,
                 verdicts.count(nf.Verdict.MISLEADING), missing, extra, len(claims), malformed)


def call_api(prompt: str, options: Record, context: Record) -> Record:
    """Replay an external agent's finished artifact. Refuse to substitute missing sessions or changed tasks."""
    case = question(context)
    arm = nf.Arm(options["config"]["arm"])
    episode = Path(os.environ["REVIEW_SUBMISSIONS"]) / case.name / arm.value
    if (prompt.strip() != variables(case)["task"].strip()
            or (episode / "task.txt").read_text() != instructions(case, arm)
            or (episode / "changes.tsv").read_text() != declarations(case)):
        raise ValueError(f"Different task for {case.name} {arm.value}")
    return {"output": (episode / "impact.txt").read_text(encoding="utf-8")}


def get_assert(output: object, context: Record) -> Record:
    if not isinstance(output, str):
        raise ValueError("Expected the submitted text of impact.txt")
    case = question(context)
    grade = score(case, workspace(case), output)
    return {"pass": grade.exact, "score": float(grade.exact),
            "reason": f"{grade.exact_lists}/{grade.functions} exact, {grade.trusted} verified complete, "
                      f"{grade.missing} missed, {grade.extra} extra, malformed={grade.malformed}"}


if __name__ == "__main__":
    print("case\tfunctions\tlines\tname_hits\tscreen")
    for project in nf.WORKSPACES:
        for item in cases_for(project):
            print(item.name, len(item.targets), item.calls, item.text_lines, item.name in screen(project), sep="\t")
