"""Turn reviewed caller lists into controlled Kotlin renames. No edits in the clean checkout."""

import argparse
import difflib
import hashlib
import re
from collections import Counter
from collections.abc import Iterable, Iterator
from enum import StrEnum
from pathlib import Path

import agent_navigation as study
import agent_replication as replica
from agent_review import Lines

REFERENCES = study.DATA / "replica-references.tsv"
SUFFIX = "ForMigration"
SUITE_SIZE = 540
type Patch = tuple[str, str | None]


def rename_calls(text: str, name: str) -> str | None:
    """A narrow edit for this inventory. Do not silently skip a line the reviewer selected."""
    pattern = rf"(?<!fun )\b{re.escape(name)}(?=\s*\()"
    result, count = re.subn(pattern, name + SUFFIX, text)
    return result if count else None


def revised(packet: study.Packet, answers: dict[str, study.Answer], proposals: Lines, truth: Lines) -> Lines | None:
    """Hold other lists fixed. The two graded lists start with only the supplied proposals."""
    result = {t: truth[t] for t in proposals if t not in packet.targets}
    for label, target in zip(packet.labels, packet.targets, strict=True):
        answer = answers[label]
        if isinstance(answer, study.Unanswered):
            return None
        sites = answer.sites if isinstance(answer, study.NonstandardLines) else answer
        result[target] = proposals[target] ^ sites
    return result


def diff(checkout: Path, choices: Lines, references: Lines) -> str | None:
    """Generate a deterministic unified diff, or no patch if a submitted location cannot be edited."""
    files = {}
    if not references.keys() <= choices.keys():
        raise ValueError("Unexpected callable reference")
    for target in sorted(choices):
        header, name = target.rsplit(":", 1)
        for site in [header, *sorted(choices[target]), *sorted(references.get(target, ()))]:
            if not study.relation_site(site):
                return None
            path, line = site.rsplit(":", 1)
            original = checkout / path
            if not original.is_file() or not original.resolve().is_relative_to(checkout.resolve()):
                return None
            if path not in files:
                files[path] = original.read_text().splitlines(keepends=True)
            lines = files[path]
            index = int(line) - 1
            if index >= len(lines):
                return None
            text = lines[index]
            if site == header:
                match = replica.HEADER.match(text)
                if not match or match["name"] != name:
                    return None
                pos = match.end("name")
                updated = text[:pos] + SUFFIX + text[pos:]
            elif site in references.get(target, ()):
                if site in choices[target]:
                    return None
                updated = re.sub(rf"::{re.escape(name)}\b", "::" + name + SUFFIX, text)
            else:
                updated = rename_calls(text, name)
            if updated is None or updated == text:
                return None
            lines[index] = updated
    output = []
    for path, lines in sorted(files.items()):
        source = (checkout / path).read_text().splitlines(keepends=True)
        output.extend(difflib.unified_diff(source, lines, "a/" + path, "b/" + path))
    return "".join(output)


def patches(checkout: Path, records: Path | None) -> Iterator[Patch]:
    truth, proposals, packets = replica.frozen()
    references = replica.parse_inventory(REFERENCES.read_text())
    reference = {target: truth[target] for target in proposals}
    correct = diff(checkout, reference, references)
    yield "reference", correct
    yield "unreviewed", diff(checkout, proposals, references)
    if records is not None:
        pairs = study.pairs(packets, records.read_text(), tuple(study.Runner))
        for pair in pairs:
            for arm, sub in zip(study.Arm, (pair.source, pair.kast), strict=True):
                name = f"{pair.packet.name}-{pair.runner.name.lower()}-{arm}"
                plan = revised(pair.packet, sub.answers, proposals, truth)
                if plan == reference:
                    yield name, correct
                else:
                    yield name, None if plan is None else diff(checkout, plan, references)


class Outcome(StrEnum):
    PASS = "PASS"
    TEST_FAILURE = "TEST_FAILURE"
    COMPILE_ERROR = "COMPILE_ERROR"
    UNAPPLIED = "UNAPPLIED"


def verify(generated: Iterable[Patch], records: str) -> dict[str, Outcome]:
    """Rebuild the patch identities and validate the recorded outcomes. Does not run Gradle."""
    builds = {}
    outcomes = {}
    for (expected, patch), row in zip(generated, records.splitlines(), strict=True):
        name, digest, status, *counts = row.split("\t")
        if name != expected or name in outcomes:
            raise ValueError(f"Unexpected or repeated session: {name}")
        identity = "unapplied" if patch is None else hashlib.sha256(patch.encode()).hexdigest()
        if identity != digest or builds.setdefault(identity, (status, counts)) != (status, counts):
            raise ValueError(f"Wrong digest or conflicting build for {name}")
        passed, failed, diagnostics = map(int, counts)
        outcome = Outcome(status)
        match outcome:
            case Outcome.PASS:
                valid = passed == SUITE_SIZE and failed == diagnostics == 0
            case Outcome.TEST_FAILURE:
                valid = passed >= 0 and failed > 0 and passed + failed == SUITE_SIZE and diagnostics == 0
            case Outcome.COMPILE_ERROR:
                valid = passed == failed == 0 and diagnostics > 0
            case Outcome.UNAPPLIED:
                valid = passed == failed == diagnostics == 0
        if not valid or (patch is None) != (outcome == Outcome.UNAPPLIED):
            raise ValueError(f"Invalid test or compiler evidence for {name}")
        outcomes[name] = outcome
    if outcomes.get("reference") != Outcome.PASS or outcomes.get("unreviewed") not in (
        Outcome.COMPILE_ERROR, Outcome.TEST_FAILURE
    ):
        raise ValueError("Missing or unexpected control outcome")
    return outcomes


def report(outcomes: dict[str, Outcome]) -> None:
    for name in ("reference", "unreviewed"):
        print(name, outcomes[name])
    for runner in study.Runner:
        for arm in study.Arm:
            suffix = f"-{runner.name.lower()}-{arm}"
            counts = Counter(result for name, result in outcomes.items() if name.endswith(suffix))
            print(*runner.value, arm, *(f"{result}={counts[result]}" for result in Outcome))


def write(checkout: Path, records: Path | None, directory: Path) -> None:
    directory.mkdir()
    for key, patch in patches(checkout, records):
        if patch is None:
            print(key, "unapplied", sep="\t")
            continue
        digest = hashlib.sha256(patch.encode()).hexdigest()
        location = directory / (digest + ".diff")
        if not location.exists():
            location.write_text(patch)
        print(key, digest, sep="\t")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--out", type=Path, help="New folder for one diff per distinct result")
    mode.add_argument("--verify", type=Path, help="Recompute patch hashes and check the saved build grades")
    parser.add_argument("--records", type=Path, help="Include these reviews, in addition to the two controls")
    args = parser.parse_args()
    base = args.checkout.resolve()
    study.oracle._require_revision(base, replica.REVISION)
    if args.verify:
        submissions = args.records or study.DATA / "replica.tsv"
        report(verify(patches(base, submissions), args.verify.read_text()))
    else:
        write(base, args.records, args.out)
