"""Expose read-only navigation to one private review without mounting a Kast installation."""

import csv
import hashlib
import json
import os
import re
import shutil
import socketserver
import subprocess
import tempfile
import threading
import time
from collections import Counter
from collections.abc import Generator
from contextlib import contextmanager
from pathlib import Path
from typing import TypedDict, override

from navigation import Record

ROOT = Path(__file__).resolve().parent
SKILL = ROOT.parents[1] / "agent-tools/skills/kast"
PROMPT = ROOT / "cases/choice-skill.txt"
REFERENCES = {
    "recipes.md": "6e7badf93e2c207b3c4eb97e5edb1071de57a5c3523b21cdf7401052b2e05484",
    "public-cli.md": "2f51d43d8eeda60cfa093cfd96e35e1939478f36868ea913322f63f72a52ed32",
}


def offer() -> str:
    return (
        "\nThe command `kast` is available for read-only navigation in this project. "
        "You can use it or not. The project is ready. The skill follows. Its Markdown "
        "references are in /opt/kast. This shell supports find, callers, uses, callees, "
        "implementations and walk, plus help for those commands.\n\n" + PROMPT.read_text()
    )


def manifest() -> bytes:
    return "".join(f"{name} {digest}\n" for name, digest in sorted(REFERENCES.items())).encode()


VERBS = {"walk", "find", "callers", "callees", "uses", "implementations"}
FLAGS = {"-h", "--help", "--json", "--preview", "--locals", "--supers", "--through-supers", "--dispatch"}
PATHS = {"--file", "--in", "--relation-in", "--impl-in", "--site-in"}
OPTIONS = PATHS | {"--name", "--line", "--ref", "--offset", "--relation", "--depth", "--kind",
                   "--max-declarations", "--max-uses", "--fields", "--accepted-completeness",
                   "--relation-source-set", "--relation-sources", "--relation-generated",
                   "--impl-package", "--impl-source-set", "--impl-sources", "--impl-generated",
                   "--impl-include", "--impl-exclude", "--site-package", "--site-source-set",
                   "--site-sources", "--site-generated"}


def source_path(value: str) -> str:
    return value.removeprefix("/work/").removeprefix("./")


def allowed(args: object) -> bool:
    """Allow only public navigation and source-relative paths. Kast parses the query itself."""
    if not isinstance(args, list) or not all(isinstance(s, str) and s and s.isprintable() and "@" not in s
                                            for s in args):
        return False
    words = [arg for arg in args if arg != "--json"]
    if len(words) == 1 and words[0] in {"-h", "--help", "--version"}:
        return True
    if not words or words[0] not in VERBS:
        return False
    rest = iter(words[1:])
    for word in rest:
        if word in FLAGS:
            continue
        if word == "--declared-effects" or re.fullmatch(r"--declared-effects=[\w.,-]+", word):
            continue
        if not word.startswith("-") and words[0] == "find" and "/" not in word:
            continue
        option, sep, item = word.partition("=")
        if option not in OPTIONS:
            return False
        value = item if sep else next(rest, "")
        if not value or value.startswith("-"):
            return False
        if option in PATHS:
            path = source_path(value)
            if not ((option != "--file" and path == ".") or
                    re.fullmatch(r"src(?:/[\w][\w. +$-]*)*/?", path)):
                return False
        elif "/" in value or "\\" in value:
            return False
    return True


def verify_skill(directory: Path) -> None:
    if PROMPT.read_bytes() != (directory / "SKILL.md").read_bytes() or any(
        hashlib.sha256((directory / name).read_bytes()).hexdigest() != digest for name, digest in REFERENCES.items()
    ):
        raise ValueError("Use the registered version of the Kast skill")


def enable(episode: Path, skill: Path = SKILL) -> None:
    if not episode.parent.name.startswith("choice-") or episode.name != "kast":
        raise ValueError("Navigation is available only in the optional Kast arm")
    snapshot = episode / "navigation"
    snapshot.mkdir()
    for name in ("SKILL.md", *REFERENCES):
        shutil.copyfile(skill / name, snapshot / name)
    verify_skill(snapshot)
    # The coordinator and the worker may have different homes and Java installations.
    # Keep these settings beside the receipts, outside the participant's mount namespace.
    keep = {"PATH", "HOME", "USER", "LANG", "JAVA_HOME", "GRADLE_USER_HOME", "GRADLE_RO_DEP_CACHE",
            "KAST_GRADLE_JAVA_HOME", "KAST_GRADLE_IMPORT_VARIABLES", "KAST_WORKSPACE_PREPARATION_WAIT",
            "KAST_HOST_MAX_HEAP_MIB"}
    env = {key: os.environ[key] for key in keep if key in os.environ}
    if not shutil.which("kast", path=env["PATH"]):
        raise ValueError("Missing Kast in the coordinator's environment")
    (episode / "navigation-env.json").write_text(json.dumps(env))
    (episode / "navigation.jsonl").touch(exist_ok=False)


def kind(args: list[str], status: int) -> str:
    if not allowed(args):
        return "denied"
    if any(a in ("-h", "--help", "--version") for a in args):
        return "help"
    return {0: "complete", 10: "partial"}.get(status, "error")


def query(episode: Path, args: list[str]) -> tuple[int, bytes, bytes]:
    if not allowed(args):
        return 2, b"", b"Use a navigation command and project-relative source paths in this shell.\n"
    root = (episode / "source").resolve(strict=True).parent
    env = json.loads((episode / "navigation-env.json").read_text())
    normalized = [arg.removeprefix("/work/").replace("=/work/", "=") for arg in args]
    try:
        result = subprocess.run(["kast", *normalized], cwd=root, env=env, capture_output=True,
                                stdin=subprocess.DEVNULL, timeout=1500)
    except subprocess.TimeoutExpired:
        return 124, b"", b"Navigation timed out.\n"
    return result.returncode, result.stdout, result.stderr


@contextmanager
def navigation(episode: Path) -> Generator[tuple[str, ...], None, None]:
    """Serve this shell only. Serialize queries, even if the participant starts several at once."""
    log = episode / "navigation.jsonl"
    if not log.is_file():
        yield ()
        return

    class Handler(socketserver.StreamRequestHandler):
        timeout = 5

        @override
        def handle(self) -> None:
            args = json.loads(self.rfile.readline(131072))
            if not isinstance(args, list) or not all(isinstance(arg, str) for arg in args):
                return
            start = time.monotonic_ns()
            status, stdout, stderr = query(episode, args)
            row = {"start_ns": start, "end_ns": time.monotonic_ns(), "exit": status, "args": args,
                   "kind": kind(args, status), "bytes": len(stdout), "sha256": hashlib.sha256(stdout).hexdigest()}
            with log.open("a") as stream:
                stream.write(json.dumps(row) + "\n")
            self.wfile.write(f"{status} {len(stdout)}\n".encode() + stdout + stderr)

    with tempfile.TemporaryDirectory() as tmp:
        share = Path(tmp)
        shutil.copytree(episode / "navigation", share, dirs_exist_ok=True)
        client = share / "kast"
        shutil.copyfile(ROOT / "navigation_client.py", client)
        client.chmod(0o755)
        with socketserver.UnixStreamServer(str(share / "query"), Handler) as server:
            thread = threading.Thread(target=server.serve_forever, args=(0.01,))
            thread.start()
            try:
                yield ("--ro-bind", tmp, "/opt/kast", "--ro-bind", str(client), "/opt/bin/kast")
            finally:
                server.shutdown()
                thread.join()


class Invocation(TypedDict):
    start_ns: int
    end_ns: int
    exit: int
    args: list[str]
    kind: str
    bytes: int
    sha256: str


def audit(episode: Path) -> list[Invocation]:
    """Every call belongs to a timed command. Empty logs are valid non-use."""
    with (episode / "commands.tsv").open() as stream:
        shells = [(int(r["start_ns"]), int(r["end_ns"])) for r in csv.DictReader(stream, delimiter="\t")]
    rows: list[Invocation] = []
    for line in (episode / "navigation.jsonl").read_text().splitlines():
        row = json.loads(line)
        if not any(s <= row["start_ns"] <= row["end_ns"] <= e for s, e in shells):
            raise ValueError("Navigation outside the participant's clock")
        validate(row)
        rows.append(row)
    return rows


def validate(row: Invocation) -> None:
    if (kind(row["args"], row["exit"]) != row["kind"] or row["bytes"] < 0
            or not re.fullmatch(r"[0-9a-f]{64}", row["sha256"]) or not 0 < row["start_ns"] <= row["end_ns"]):
        raise ValueError("Inconsistent navigation receipt")


def usage(rows: list[Record], cases: list[Record]) -> Record:
    """Do not select on use. Every query already falls inside the session clock."""
    by_name = {case["case"]: case for case in cases}
    kinds = Counter()
    users = total_ns = 0
    for row in rows:
        calls = json.loads(row["navigation"])
        if not isinstance(calls, list) or (row["arm"] == "source" and calls):
            raise ValueError("Only the optional arm can issue queries")
        if row["arm"] == "source":
            continue
        for call in calls:
            validate(call)
        duration = sum(call["end_ns"] - call["start_ns"] for call in calls)
        answers = sum(call["kind"] in {"complete", "partial"} for call in calls)
        by_name[row["case"]].update(calls=len(calls), answers=answers, navigation_ms=duration // 1_000_000)
        total_ns += duration
        users += answers > 0
        kinds.update(call["kind"] for call in calls)
    return {"users": users, "kinds": dict(kinds), "milliseconds": total_ns // 1_000_000}
