"""Turn reviewed caller lists into controlled Kotlin renames. No edits in the clean checkout."""

import argparse
import difflib
import hashlib
import re
from pathlib import Path

import agent_navigation as study
import agent_replication as replica
from agent_review import Lines

REFERENCES = study.DATA / "replica-references.tsv"
SUFFIX = "ForMigration"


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


def patches(checkout: Path, records: Path | None):
    truth, proposals, packets = replica.frozen()
    references = replica.parse_inventory(REFERENCES.read_text())
    reference = {target: truth[target] for target in proposals}
    yield "reference", diff(checkout, reference, references)
    yield "unreviewed", diff(checkout, proposals, references)
    if records is not None:
        pairs = study.pairs(packets, records.read_text(), tuple(study.Runner))
        for pair in pairs:
            for arm, sub in zip(study.Arm, (pair.source, pair.kast), strict=True):
                name = f"{pair.packet.name}-{pair.runner.name.lower()}-{arm}"
                plan = revised(pair.packet, sub.answers, proposals, truth)
                yield name, None if plan is None else diff(checkout, plan, references)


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
    parser.add_argument("--out", type=Path, required=True, help="New folder for one diff per distinct result")
    parser.add_argument("--records", type=Path, help="Include these reviews, in addition to the two controls")
    args = parser.parse_args()
    base = args.checkout.resolve()
    study.oracle._require_revision(base, replica.REVISION)
    write(base, args.records, args.out)
