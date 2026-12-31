"""Keep each spike small, replayable and temporary.

A spike is speculative work that helps us decide on a feature. `.spikes.toml` in the root is its only register. Each
entry names one question, the arms that the spike compares, the command that replays it, the results that the command
must give, and the day on which the spike leaves the tree.

    spikes.py list                      each spike, its expiry, and how much its subject changed since the measurement
    spikes.py check                     the register and the directories agree, and no spike is too large or too old
    spikes.py run NAME [--accept COMMIT]  replay the comparison and validate its results; --accept records new ones
    spikes.py format                    write the register in its one format
    spikes.py retire NAME               delete the spike and its entry; Git keeps both
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, replace
from datetime import UTC, date, datetime, timedelta
from pathlib import Path, PurePosixPath
from typing import TypeGuard

REPOSITORY = Path(__file__).resolve().parents[2]
REGISTER = ".spikes.toml"
FOLDER = "spikes"
GUIDE = "AGENTS.md"

# The limits. Together they keep a spike one comparison. Raise none of them for one spike.
MOST_SPIKES = 4
MOST_LINES = 1200
MOST_GUIDE_LINES = 60
LONGEST_LIFE = timedelta(days=30)
# Code and its guide. A recorded output has no place here: the register holds the results.
CODE = frozenset({"", ".go", ".java", ".kt", ".kts", ".md", ".py", ".sh", ".toml", ".xml"})

HEADER = """\
# The spikes: speculative work that helps us decide on a feature. guidance/spikes.md has the rules.
# `mise run spikes` writes this file. Edit a question, a comparison, a command or an expiry by hand; take results from a replay.
"""


class SpikeError(Exception):
    pass


@dataclass(frozen=True, slots=True)
class Spike:
    name: str
    # The directory of the domain that the spike belongs to. The spike is in DOMAIN/spikes/NAME.
    domain: str
    question: str
    compares: tuple[str, ...]
    issue: int
    # Files whose change can make the measurement old.
    subject: tuple[str, ...]
    command: tuple[str, ...]
    environment: tuple[str, ...]
    minutes: int
    # The commit that built the Kast of the measurement.
    commit: str
    measured: date
    expires: date
    results: Mapping[str, str]

    @property
    def directory(self) -> str:
        return str(PurePosixPath(self.domain) / FOLDER / self.name)


# The register

_NAME = re.compile(r"[a-z][a-z0-9]*(?:-[a-z0-9]+)*")
_KEY = re.compile(r"[a-z0-9]+(?:[-_.][a-z0-9]+)*")
_COMMIT = re.compile(r"[0-9a-f]{40}")


def _table(value: object) -> TypeGuard[dict[str, object]]:
    return isinstance(value, dict)


def _array(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


class Entry:
    """One table of the register. Each field is read once, and a field that nobody read is a mistake."""

    def __init__(self, name: str, fields: dict[str, object]) -> None:
        self.name = name
        self.fields = dict(fields)

    def refuse(self, field: str, need: str) -> SpikeError:
        return SpikeError(f"REGISTER_INVALID: {self.name}.{field} must be {need}")

    def take(self, field: str) -> object:
        if field not in self.fields:
            raise self.refuse(field, "present")
        return self.fields.pop(field)

    def text(self, field: str) -> str:
        value = self.take(field)
        if not isinstance(value, str) or not value.strip() or "\n" in value:
            raise self.refuse(field, "one line of text")
        return value

    def count(self, field: str) -> int:
        value = self.take(field)
        if not isinstance(value, int) or isinstance(value, bool) or value < 1:
            raise self.refuse(field, "a positive whole number")
        return value

    def day(self, field: str) -> date:
        value = self.take(field)
        if not isinstance(value, date) or isinstance(value, datetime):
            raise self.refuse(field, "a date such as 2027-01-31")
        return value

    def texts(self, field: str, least: int) -> tuple[str, ...]:
        value = self.take(field)
        found = [item for item in value if isinstance(item, str) and item] if _array(value) else []
        if (
            not _array(value)
            or len(found) != len(value)
            or len(found) < least
            or len(set(found)) != len(found)
        ):
            raise self.refuse(field, f"a list of at least {least} different texts")
        return tuple(found)

    def results(self) -> dict[str, str]:
        value = self.take("results")
        if not _table(value) or not value:
            raise self.refuse("results", "a table with the results of the replay")
        found = {
            key: item
            for key, item in value.items()
            if isinstance(item, str) and _KEY.fullmatch(key)
        }
        if len(found) != len(value):
            raise self.refuse("results", "names in lower case with text values")
        return found


def spike(name: str, fields: dict[str, object]) -> Spike:
    if not _NAME.fullmatch(name):
        raise SpikeError(f"REGISTER_INVALID: {name} must be a name in lower case with hyphens")
    entry = Entry(name, fields)
    domain = PurePosixPath(entry.text("domain"))
    if domain.is_absolute() or not domain.parts or ".." in domain.parts or FOLDER in domain.parts:
        raise entry.refuse("domain", "the directory of the domain, from the root")
    read = Spike(
        name=name,
        domain=str(domain),
        question=entry.text("question"),
        compares=entry.texts("compares", 2),
        issue=entry.count("issue"),
        subject=entry.texts("subject", 1),
        command=entry.texts("command", 1),
        environment=entry.texts("environment", 0),
        minutes=entry.count("minutes"),
        commit=entry.text("commit"),
        measured=entry.day("measured"),
        expires=entry.day("expires"),
        results=entry.results(),
    )
    if entry.fields:
        raise SpikeError(
            f"REGISTER_INVALID: {name} has the unknown fields {', '.join(sorted(entry.fields))}"
        )
    if not read.question.endswith("?"):
        raise entry.refuse("question", "one question")
    if not _COMMIT.fullmatch(read.commit):
        raise entry.refuse("commit", "a full commit id")
    if not read.measured < read.expires <= read.measured + LONGEST_LIFE:
        raise entry.refuse(
            "expires",
            f"1 to {LONGEST_LIFE.days} days after the measurement; a longer life needs a new replay",
        )
    return read


def parse(text: str) -> tuple[Spike, ...]:
    try:
        document: dict[str, object] = tomllib.loads(text)
    except tomllib.TOMLDecodeError as error:
        raise SpikeError(f"REGISTER_INVALID: {error}") from None
    found: list[Spike] = []
    for name, fields in document.items():
        if not _table(fields):
            raise SpikeError(f"REGISTER_INVALID: {name} must be the table of one spike")
        found.append(spike(name, fields))
    return tuple(found)


def _toml(value: str | tuple[str, ...]) -> str:
    return json.dumps(value, ensure_ascii=False)


def render(spikes: Sequence[Spike]) -> str:
    parts = [HEADER]
    for one in sorted(spikes, key=lambda item: item.name):
        parts.append(
            f"""
[{one.name}]
domain = {_toml(one.domain)}
question = {_toml(one.question)}
compares = {_toml(one.compares)}
issue = {one.issue}
subject = {_toml(one.subject)}
command = {_toml(one.command)}
environment = {_toml(one.environment)}
minutes = {one.minutes}
commit = {_toml(one.commit)}
measured = {one.measured.isoformat()}
expires = {one.expires.isoformat()}

[{one.name}.results]
"""
            + "".join(
                f"{_toml(key)} = {_toml(value)}\n" for key, value in sorted(one.results.items())
            )
        )
    return "".join(parts)


def register(repository: Path) -> tuple[Spike, ...]:
    path = repository / REGISTER
    if not path.is_file():
        raise SpikeError(f"REGISTER_ABSENT: {REGISTER}; it stays when no spike is left")
    return parse(path.read_text(encoding="utf-8"))


def named(spikes: Sequence[Spike], name: str) -> Spike:
    for one in spikes:
        if one.name == name:
            return one
    raise SpikeError(
        f"UNKNOWN_SPIKE: {name}; {REGISTER} has {', '.join(one.name for one in spikes) or 'none'}"
    )


# The tree


def git(repository: Path, *arguments: str) -> str:
    done = subprocess.run(
        ["git", *arguments],  # noqa: S607
        cwd=repository,
        capture_output=True,
        text=True,
        check=False,
    )
    if done.returncode:
        raise SpikeError(f"GIT_FAILED: git {arguments[0]}: {done.stderr.strip()}")
    return done.stdout


def tracked(repository: Path) -> tuple[str, ...]:
    names = git(repository, "ls-files", "-z", "--cached", "--others", "--exclude-standard").split(
        "\0"
    )
    return tuple(name for name in names if name and (repository / name).is_file())


def day_of_commit(repository: Path) -> date:
    """The day of HEAD in UTC. It gives one result for one commit, and the clock of the machine does not."""
    return datetime.fromtimestamp(int(git(repository, "log", "-1", "--format=%ct")), UTC).date()


def check(repository: Path, today: date) -> tuple[str, ...]:
    spikes = register(repository)
    faults: list[str] = []
    if (repository / REGISTER).read_text(encoding="utf-8") != render(spikes):
        faults.append(f"REGISTER_FORMAT: {REGISTER} is not as `mise run spikes format` writes it")
    if len(spikes) > MOST_SPIKES:
        faults.append(f"TOO_MANY_SPIKES: {len(spikes)} of at most {MOST_SPIKES}; retire one first")
    files = tracked(repository)
    known = {one.directory for one in spikes}
    for name in files:
        parts = PurePosixPath(name).parts
        if FOLDER in parts[:-1]:
            at = parts.index(FOLDER)
            home = "/".join(parts[: at + 2])
            if home not in known:
                faults.append(f"UNREGISTERED: {name} is in no spike of {REGISTER}")
    for one in spikes:
        faults += check_spike(repository, one, files, today)
    return tuple(faults)


def check_spike(repository: Path, one: Spike, files: Sequence[str], today: date) -> list[str]:
    faults: list[str] = []
    if today > one.expires:
        faults.append(
            f"EXPIRED: {one.name} ended on {one.expires}; run `mise run spikes run {one.name} --accept COMMIT` to keep it,"
            f" or `mise run spikes retire {one.name}`"
        )
    if one.measured > today:
        faults.append(
            f"MEASURED_LATER: {one.name} has a measurement from {one.measured}, after this commit"
        )
    if not (repository / one.domain / GUIDE).is_file():
        faults.append(f"NO_DOMAIN: {one.domain} has no {GUIDE}")
    faults += [
        f"SUBJECT_ABSENT: {one.name} names {path}"
        for path in one.subject
        if not (repository / path).exists()
    ]
    own = [name for name in files if name.startswith(f"{one.directory}/")]
    if not own:
        return [*faults, f"SPIKE_ABSENT: {one.directory} has no file"]
    if f"{one.directory}/{one.command[0]}" not in own or not os.access(
        repository / one.directory / one.command[0], os.X_OK
    ):
        faults.append(f"NO_COMMAND: {one.directory}/{one.command[0]} is not an executable file")
    if f"{one.directory}/{GUIDE}" not in own:
        faults.append(f"NO_GUIDE: {one.directory} has no {GUIDE}")
    lines = 0
    for name in own:
        path = PurePosixPath(name)
        if path.suffix not in CODE or (path.suffix == ".md" and path.name != GUIDE):
            faults.append(
                f"NOT_CODE: {name}; a spike holds code and one {GUIDE}, and {REGISTER} holds its results"
            )
            continue
        count = len((repository / name).read_text(encoding="utf-8").splitlines())
        lines += count
        if path.name == GUIDE and count > MOST_GUIDE_LINES:
            faults.append(f"GUIDE_TOO_LONG: {name} has {count} lines of at most {MOST_GUIDE_LINES}")
    if lines > MOST_LINES:
        faults.append(f"SPIKE_TOO_LARGE: {one.name} has {lines} lines of at most {MOST_LINES}")
    return faults + dependents(repository, one, files)


def dependents(repository: Path, one: Spike, files: Sequence[str]) -> list[str]:
    """Code outside the spike that names it. Such code would stop the removal of the spike."""
    found: list[str] = []
    for name in files:
        if name == REGISTER or name.startswith(f"{one.directory}/") or name.endswith(".md"):
            continue
        if f"{FOLDER}/{one.name}".encode() in (repository / name).read_bytes():
            found.append(f"DEPENDS_ON_A_SPIKE: {name} names {one.directory}")
    return found


def drift(repository: Path, one: Spike) -> str:
    """How far the subject moved since the measurement. A fact for the reader; it fails nothing."""
    known = subprocess.run(
        ["git", "cat-file", "-e", f"{one.commit}^{{commit}}"],  # noqa: S607
        cwd=repository,
        capture_output=True,
        check=False,
    )
    if known.returncode:
        return f"commit {one.commit[:10]} is not in this clone"
    changes = git(
        repository, "rev-list", "--count", f"{one.commit}..HEAD", "--", *one.subject
    ).strip()
    return f"{changes} commits changed its subject since {one.commit[:10]}"


# The replay

_RESULT = re.compile(r"^RESULT ([^=\s]+)=(.+)$", re.MULTILINE)


def replay(repository: Path, one: Spike, work: Path) -> dict[str, str]:
    missing = [name for name in one.environment if not os.environ.get(name)]
    if missing:
        raise SpikeError(
            f"MISSING_ENV: set {', '.join(missing)}; {one.directory}/{GUIDE} describes each"
        )
    argv = [str(repository / one.directory / one.command[0]), *one.command[1:], str(work)]
    print(
        f"{one.name}: {' '.join(one.command)}, at most {one.minutes} minutes, in {work}", flush=True
    )
    try:
        done = subprocess.run(
            argv,
            cwd=repository,
            stdout=subprocess.PIPE,
            text=True,
            timeout=one.minutes * 60,
            check=False,
        )
    except subprocess.TimeoutExpired:
        raise SpikeError(
            f"REPLAY_TOO_SLOW: {one.name} took more than {one.minutes} minutes"
        ) from None
    print(done.stdout, end="")
    if done.returncode:
        raise SpikeError(f"REPLAY_FAILED: {one.name} ended with status {done.returncode}")
    pairs = _RESULT.findall(done.stdout)
    results = dict(pairs)
    if not results or len(results) != len(pairs):
        raise SpikeError(
            f"NO_RESULT: {one.name} must print each result once, as `RESULT name=value`"
        )
    return results


def differences(expected: Mapping[str, str], found: Mapping[str, str]) -> list[str]:
    names = sorted(expected.keys() | found.keys())
    return [
        f"{name}: expected {expected.get(name, 'no result')}, found {found.get(name, 'no result')}"
        for name in names
        if expected.get(name) != found.get(name)
    ]


def run(repository: Path, name: str, work: Path, accepted: str | None) -> int:
    spikes = register(repository)
    one = named(spikes, name)
    found = replay(repository, one, work)
    changed = differences(one.results, found)
    print(f"{'CHANGED' if changed else 'REPRODUCED'}: {one.name}")
    for line in changed:
        print(f"  {line}")
    if accepted is None:
        return 1 if changed else 0
    today = datetime.now(UTC).date()
    renewed = replace(
        one, results=found, commit=accepted, measured=today, expires=today + LONGEST_LIFE
    )
    write(repository, [renewed if other.name == name else other for other in spikes])
    print(
        f"accepted: {REGISTER} has the results of {today}, and {one.name} expires on {renewed.expires}"
    )
    return 0


def write(repository: Path, spikes: Sequence[Spike]) -> None:
    text = render(spikes)
    if parse(text) != tuple(sorted(spikes, key=lambda item: item.name)):
        raise SpikeError("REGISTER_INVALID: the new register does not read back as written")
    (repository / REGISTER).write_text(text, encoding="utf-8")


def retire(repository: Path, name: str) -> None:
    spikes = register(repository)
    one = named(spikes, name)
    changed = git(repository, "status", "--porcelain", "--", one.directory).strip()
    if changed:
        raise SpikeError(f"NOT_COMMITTED: commit {one.directory} first, so that Git keeps it")
    shutil.rmtree(repository / one.directory)
    write(repository, [other for other in spikes if other.name != name])
    print(
        f"retired {name}. Remove its links from the guides, and state the decision in issue {one.issue}"
    )


def main(arguments: Sequence[str], repository: Path = REPOSITORY) -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("list")
    commands.add_parser("check")
    commands.add_parser("format")
    replayed = commands.add_parser("run")
    replayed.add_argument("name")
    replayed.add_argument(
        "--work", type=Path, help="a directory to keep; the default is a new one that is removed"
    )
    replayed.add_argument(
        "--accept",
        metavar="COMMIT",
        help="record the results, with the commit that built Kast",
    )
    commands.add_parser("retire").add_argument("name")
    options = parser.parse_args(arguments)
    match str(options.command):
        case "list":
            for one in register(repository):
                print(
                    f"{one.name}  {one.directory}\n  {one.question}\n  measured {one.measured}, expires {one.expires}; {drift(repository, one)}"
                )
            return 0
        case "check":
            faults = check(repository, day_of_commit(repository))
            print(
                "\n".join(faults)
                or f"spikes: {len(register(repository))} of at most {MOST_SPIKES}, no fault"
            )
            return 1 if faults else 0
        case "format":
            write(repository, register(repository))
            return 0
        case "run":
            accepted: str | None = options.accept
            if accepted is not None and not _COMMIT.fullmatch(accepted):
                raise SpikeError(
                    "COMMIT_INVALID: --accept needs the full commit id that built Kast"
                )
            kept: Path | None = options.work
            if kept is not None:
                kept.mkdir(parents=True, exist_ok=True)
                return run(repository, str(options.name), kept.resolve(), accepted)
            with tempfile.TemporaryDirectory(prefix="kast-spike-") as work:
                return run(repository, str(options.name), Path(work), accepted)
        case "retire":
            retire(repository, str(options.name))
            return 0
        case unknown:
            raise AssertionError(unknown)


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except SpikeError as error:
        print(error, file=sys.stderr)
        sys.exit(2)
