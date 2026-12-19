"""Screen private Kotlin functions, then ask Kast for all references to each exact ref."""

import argparse
import csv
import json
import re
import subprocess
import sys
import time
from collections import Counter
from dataclasses import dataclass
from enum import StrEnum, auto
from pathlib import Path


class Failure(StrEnum):
    NOT_UNIQUE = auto()
    TIMEOUT = auto()
    UNAVAILABLE = auto()
    SOURCE_ERROR = auto()
    INVALID_REQUEST = auto()
    WORKSPACE_REJECTED = auto()
    RUNTIME_FAILED = auto()
    PREPARATION_DEADLINE = auto()
    SEMANTIC_REJECTION = auto()
    BYTE_LIMIT = auto()
    KAST_EXIT = auto()
    INVALID_REPLY = auto()
    UNPROVEN = auto()


class Outcome(StrEnum):
    NO_REFERENCES = auto()
    REFERENCED = auto()


@dataclass(frozen=True)
class Reference:
    name: str
    file: str
    ref: str


def rows(status: int, output: str) -> list | Failure:
    if status == 4:
        try:
            cause = json.loads(output)["document"]["failure"]["cause"]
        except (ValueError, TypeError, KeyError):
            return Failure.RUNTIME_FAILED
        if (
            isinstance(cause, dict)
            and cause.get("type") == "PREPARATION"
            and cause.get("failure") == "DEADLINE_EXCEEDED"
        ):
            return Failure.PREPARATION_DEADLINE
        return Failure.RUNTIME_FAILED
    if status:
        return {
            2: Failure.INVALID_REQUEST,
            3: Failure.WORKSPACE_REJECTED,
            10: Failure.SEMANTIC_REJECTION,
            11: Failure.BYTE_LIMIT,
            124: Failure.TIMEOUT,
        }.get(status, Failure.KAST_EXIT)
    try:
        reply = json.loads(output)
        proof = reply["completeness"]
        items = reply["items"]
        counts = [proof[key] for key in ("failures", "omissions", "excluded_callback_calls", "total")]
        model = proof["proof_model"]["id"]
        state, gaps = proof["state"], proof["gaps"]
    except (ValueError, TypeError, KeyError):
        return Failure.INVALID_REPLY
    if not isinstance(items, list) or any(type(n) is not int for n in counts):
        return Failure.INVALID_REPLY
    if (
        state != "COMPLETE"
        or gaps != []
        or counts != [0, 0, 0, len(items)]
        or model != "COMPILER_RESOLVED_STATIC_V1"
    ):
        return Failure.UNPROVEN
    return items


def assess(status: int, output: str) -> Outcome | Failure:
    items = rows(status, output)
    if isinstance(items, Failure):
        return items
    if any(
        not isinstance(item, dict)
        or not all(isinstance(item.get(key), str) and item[key] for key in ("file", "context"))
        for item in items
    ):
        return Failure.INVALID_REPLY
    return Outcome.REFERENCED if items else Outcome.NO_REFERENCES


# This deliberately narrow source pattern can only discard candidates. Kast supplies
# the declaration identity and visibility and independently checks for references.
PLAIN = re.compile(
    r"private\s+fun\s+(?:<[^(){};=]+>\s+)?"  # Optional type parameters
    r"(?:[\w.]+(?:<[^(){};=]+>)?\??\.)?"  # Optional extension receiver
    r"([A-Za-z_]\w*)\s*\("
)
HOOKS = {"main", "readObject", "writeObject", "readObjectNoData", "readResolve", "writeReplace"}


def shortlist(source: str) -> list[tuple[str, int]]:
    counts = Counter(re.findall(r"\w+", source))
    found = []
    previous = ""
    for number, line in enumerate(source.splitlines(), 1):
        line = line.strip()
        match = PLAIN.match(line)
        if match and counts[match[1]] == 1 and match[1] not in HOOKS and not previous.startswith("@"):
            found.append((match[1], number))
        if line:
            previous = line
    return found


def inventory(items: list, file: str) -> list[Reference] | Failure:
    seen = set()
    refs = []
    for item in items:
        if not isinstance(item, dict) or not all(
            isinstance(item.get(k), str) and item[k] for k in ("name", "file", "ref")
        ):
            return Failure.INVALID_REPLY
        ref = Reference(item["name"], item["file"], item["ref"])
        path = Path(ref.file)
        if path.is_absolute() or ".." in path.parts or ref.file != file or ref.ref in seen:
            return Failure.INVALID_REPLY
        seen.add(ref.ref)
        refs.append(ref)
    return refs


def collect(*args: str, timeout: int) -> subprocess.CompletedProcess | Failure:
    try:
        return subprocess.run(
            ["kast", "recipe", "collect", *args, "--json"],
            check=False,
            stdout=subprocess.PIPE,
            text=True,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        return Failure.TIMEOUT
    except (OSError, UnicodeError):
        return Failure.UNAVAILABLE


def main_files(names: list[str], scope: str) -> list[str]:
    return [
        name
        for name in names
        if name.endswith(".kt") and "/src/main/" in "/" + name and Path(name).is_relative_to(scope)
    ]


def bind(refs: list[Reference], name: str) -> Reference | Failure:
    matches = [ref for ref in refs if ref.name == name]
    return matches[0] if len(matches) == 1 else Failure.NOT_UNIQUE


def private_functions(file: str, timeout: int) -> list[Reference] | Failure:
    listing = collect(
        "--all",
        "--kind",
        "function",
        "--source-set",
        "main",
        "--in",
        file,
        "--visibility",
        "private",
        "--fields",
        "name,location",
        timeout=timeout,
    )
    if isinstance(listing, Failure):
        return listing
    items = rows(listing.returncode, listing.stdout)
    return items if isinstance(items, Failure) else inventory(items, file)


def check(ref: Reference, timeout: int) -> Outcome | Failure:
    reply = collect("--ref", ref.ref, "--relation", "references", "--output", "occurrences", timeout=timeout)
    return reply if isinstance(reply, Failure) else assess(reply.returncode, reply.stdout)


def scan(scope: str, timeout: int) -> int:
    start = time.monotonic()
    candidates = {}
    try:
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
        if subprocess.check_output(["git", "rev-parse", "--show-prefix"]).strip():
            print("Run from the target Git root", file=sys.stderr)
            return 1
        version = subprocess.check_output(["kast", "--version"], timeout=timeout, text=True).strip()
        print(f"HEAD {revision}, Kast {version}", file=sys.stderr)
        names = subprocess.check_output(
            ["git", "--literal-pathspecs", "ls-files", "-z", "--", scope], text=True
        )
        files = main_files(names.split("\0"), scope)
        for file in files:
            path = Path(file)
            if path.is_symlink():
                print(f"{file} unsupported symlink", file=sys.stderr)
                return 1
            leads = shortlist(path.read_text(encoding="utf-8"))
            if leads:
                candidates[file] = leads
    except subprocess.TimeoutExpired:
        print("Kast version check timed out", file=sys.stderr)
        return 1
    except (OSError, UnicodeError, subprocess.CalledProcessError) as error:
        print(f"{scope} {Failure.SOURCE_ERROR} {error}", file=sys.stderr)
        return 1
    if not files:
        print("No tracked src/main Kotlin files in scope", file=sys.stderr)
        return 1
    print(
        f"{scope} {len(files)} files, {sum(map(len, candidates.values()))} leads "
        f"in {len(candidates)} files, {time.monotonic() - start:.2f}s",
        file=sys.stderr,
    )
    output = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    output.writerow(("file", "line", "name", "outcome", "reference_seconds"))
    counts = Counter()
    stopped = {
        Failure.PREPARATION_DEADLINE,
        Failure.RUNTIME_FAILED,
        Failure.WORKSPACE_REJECTED,
        Failure.UNAVAILABLE,
        Failure.TIMEOUT,
        Failure.INVALID_REQUEST,
    }
    for file, leads in candidates.items():
        refs = private_functions(file, timeout)
        for name, line in leads:
            before = time.monotonic()
            ref = refs if isinstance(refs, Failure) else bind(refs, name)
            result = ref if isinstance(ref, Failure) else check(ref, timeout)
            counts[result] += 1
            output.writerow((file, line, name, result, f"{time.monotonic() - before:.2f}"))
            sys.stdout.flush()
            if result in stopped:
                print(f"Stopped after {result}. Remaining leads have not been checked.", file=sys.stderr)
                return 1
    failures = sum(counts[failure] for failure in Failure)
    print(
        f"{counts[Outcome.NO_REFERENCES]} with no static references, "
        f"{counts[Outcome.REFERENCED]} referenced, {failures} unresolved, "
        f"{time.monotonic() - start:.2f}s total",
        file=sys.stderr,
    )
    return int(failures > 0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", help="workspace-relative directory selecting declarations only")
    parser.add_argument("--timeout", type=int, default=1800, help="seconds per Kast command")
    args = parser.parse_args()
    directory = Path(args.scope)
    if directory.is_absolute() or ".." in directory.parts or not directory.is_dir() or args.timeout < 1:
        parser.error("expected a workspace-relative directory and a positive timeout")
    raise SystemExit(scan(str(directory), args.timeout))
