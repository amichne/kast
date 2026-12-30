"""Asks Kast the questions of the planned comparison directly, without an agent, and compares each answer with the frozen key.

It shows before a paid run if Kast can answer each case. It reads the parts of a question from the tables that made the cases, and
the key from the cases. `REFUSED` and `PARTIAL` are the word of Kast; `missed` and `extra` come from the key.

It sends one request for each list of `type-facts` and `untested-functions`, and several for each list of `library-uses`.

Usage:
  python tool_suites_ask.py --arm kast|kast-before --out ANSWERS.jsonl [--only CASE...]

The settings are `TOOL_SUITES_HTTP4K`, `TOOL_SUITES_KONSIST` and, for arm `kast`, `TOOL_SUITES_KAST_VERSION`.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import tempfile
import time
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any, cast

import tool_suites_freeze as freezer
from tool_suites import Case, Suite, load
from tool_suites_agent import Arm, Kast, check_version, checkout
from tool_suites_provider import SetupError
from tool_suites_run import plan

# Every answer here fits on one page of this size. A much larger budget ends in `INTERNAL_CONTRACT_VIOLATION`.
MAX_RESULTS, MAX_BYTES = 1_000, 4_000_000
LIMITS = ("--max-results", str(MAX_RESULTS), "--max-returned-bytes", str(MAX_BYTES), "--json")
# The limit of one request.
WAIT_SECONDS = 900
# The declaration key that Kast prints for each overload of `library-uses`, by case and label.
KEYS: Mapping[str, Mapping[str, str]] = {
    "to-list": {
        "array": "function:kotlin.collections.toList:<T>[kotlin.Array<out T>]()",
        "iterable": "function:kotlin.collections.toList:<T>[kotlin.collections.Iterable<T>]()",
        "map": "function:kotlin.collections.toList:<K,V>[kotlin.collections.Map<out K,V>]()",
        "sequence": "function:kotlin.sequences.toList:<T>[kotlin.sequences.Sequence<T>]()",
    },
    "first": {
        "list": "function:kotlin.collections.first:<T>[kotlin.collections.List<T>]()",
        "iterable": "function:kotlin.collections.first:<T>[kotlin.collections.Iterable<T>]()",
        "sequence": "function:kotlin.sequences.first:<T>[kotlin.sequences.Sequence<T>]()",
    },
    "sequences": {
        "map": "function:kotlin.sequences.map:<T,R>[kotlin.sequences.Sequence<T>](kotlin.Function1<T,R>)",
        "filter": "function:kotlin.sequences.filter:<T>[kotlin.sequences.Sequence<T>](kotlin.Function1<T,kotlin.Boolean>)",
        "as_sequence": "function:kotlin.collections.asSequence:<T>[kotlin.collections.Iterable<T>]()",
    },
    "maps": {
        "from_iterable": "function:kotlin.collections.toMap:<K,V>[kotlin.collections.Iterable<kotlin.Pair<K,V>>]()",
        "one_pair": "function:kotlin.collections.mapOf:<K,V>(kotlin.Pair<K,V>)",
        "many_pairs": "function:kotlin.collections.mapOf:<K,V>(vararg kotlin.Pair<K,V>)",
    },
    "text": {
        "equals": "function:kotlin.text.equals:[kotlin.String?](kotlin.String?,kotlin.Boolean)",
        "date_format": "java_method:java.time.format.DateTimeFormatter.format:(java.time.temporal.TemporalAccessor)",
        "url_encode": "java_method:java.net.URLEncoder.encode:(java.lang.String,java.nio.charset.Charset)",
    },
    "atomics": {
        "reference": "java_method:java.util.concurrent.atomic.AtomicReference.get:()",
        "flag": "java_method:java.util.concurrent.atomic.AtomicBoolean.get:()",
        "supplier": "java_method:java.util.function.Supplier.get:()",
    },
}


@dataclass(frozen=True)
class Reply:
    """What Kast said to one request: its state, the document, and the wall time."""

    state: str
    document: Mapping[str, Any]
    seconds: float


def ask(kast: Kast, work: Path, arguments: Sequence[str]) -> Reply:
    started = time.monotonic()
    try:
        asked = subprocess.run([str(kast.command), *arguments], cwd=work, capture_output=True, text=True, check=False, timeout=WAIT_SECONDS)
    except subprocess.TimeoutExpired:
        return Reply("NO_ANSWER", {}, float(WAIT_SECONDS))
    seconds = round(time.monotonic() - started, 1)
    try:
        found = json.loads(asked.stdout)
    except json.JSONDecodeError:
        return Reply("NO_ANSWER", {"text": asked.stdout[-500:] + asked.stderr[-500:]}, seconds)
    return Reply(_state(found), found.get("document", found), seconds)


def _state(found: Mapping[str, Any]) -> str:
    if "completeness" in found:
        return str(found["completeness"]["state"])
    match found["type"]:
        case "COMPLETE" | "PARTIAL" as state:
            return state
        case "REJECTED_DOCUMENT" | "REJECTED":
            return "REFUSED"
        case other:
            return str(other)


def fun_line(work: Path, location: Mapping[str, Any]) -> str:
    """The `path:line` of the `fun` keyword. Offsets count UTF-16 units."""
    text = (work / location["file"]).read_text(encoding="utf-8").encode("utf-16-le")
    until = lambda offset: text[: 2 * offset].decode("utf-16-le")
    before = until(location["name_offset"])
    keyword = [found.start() for found in re.finditer(r"\bfun\b", before)][-1]
    return f"{location['file']}:{before.count(chr(10), 0, keyword) + 1}"


@dataclass(frozen=True)
class Answered:
    states: tuple[str, ...]
    seconds: float
    lists: Mapping[str, frozenset[str]]
    notes: tuple[str, ...]


def _why(reply: Reply) -> tuple[str, ...]:
    """The reasons that Kast gives for an answer that is not complete."""
    if reply.state == "COMPLETE":
        return ()
    return tuple(sorted(set(re.findall(r'"(?:failure|reason)": ?"([A-Z][A-Z_]{8,})"', json.dumps(reply.document)))))


def _joined(replies: Iterable[tuple[str, Reply, frozenset[str]]]) -> Answered:
    held = list(replies)
    lists: dict[str, frozenset[str]] = {}
    for label, _, sites in held:
        lists[label] = lists.get(label, frozenset()) | sites
    return Answered(tuple(reply.state for _, reply, _ in held), round(sum(reply.seconds for _, reply, _ in held), 1), lists,
                    tuple(dict.fromkeys(note for _, reply, _ in held for note in _why(reply))))


def type_facts(case: Case, kast: Kast, work: Path) -> Answered:
    question = next(q for q in freezer.TYPE_QUESTIONS if case.id == f"type-facts-{q.id}")

    def one(name: str) -> tuple[Reply, frozenset[str]]:
        arguments = ["query", "--all", "--kind", "function", "--in", question.scope, "--return-type", name, "--fields", "name,location",
                     "--accepted-completeness=partial", *LIMITS]
        reply = ask(kast, work, arguments)
        return reply, _main(work, reply)

    return _joined((label, *one(name)) for label, name in question.types.items())


def _main(work: Path, reply: Reply) -> frozenset[str]:
    rows = [row["location"] for row in reply.document.get("items", ())]
    return frozenset(fun_line(work, place) for place in rows if "/src/main/" in place["file"] and place["file"].endswith(".kt"))


def untested(case: Case, arm: Arm, kast: Kast, work: Path) -> Answered:
    question = next(q for q in freezer.UNTESTED if case.id == f"untested-functions-{q.id}")
    tests = [Path(directory) for directory in question.tests]
    around, names = str(tests[0].parent.parent), [path.name for path in tests]
    where = lambda predicate: {"type": "WHERE", "predicate": predicate}
    steps: list[dict[str, Any]] = [where({"type": "VISIBILITY", "values": ["PUBLIC", "PROTECTED", "INTERNAL", "PRIVATE"]})]
    steps += [where({"type": "PRIMITIVE", "field": "NAME", "operator": "NOT_EQUALS", "value": name}) for name in sorted(freezer.CALLED_WITHOUT_A_NAME)]
    match arm:
        case Arm.BEFORE:
            scope = {"type": "DIRECTORY", "relative_directory_path": around, "source_set_names": names}
            right = {"type": "QUERY", "source": {"type": "ALL_DECLARATIONS", "declaration_kinds": ["FUNCTION"], "scope": scope},
                     "steps": [{"type": "EXPAND_RELATION", "relation": "CALLEES"}]}
            steps.append({"type": "JOIN", "mode": {"type": "ANTI"}, "right": right})
        case Arm.KAST:
            steps.append(where({"type": "NOT_CALLED_IN", "expansion_scope": {
                "type": "SOURCE_DOMAIN", "directory": around, "source_sets": names, "source_policy": "PRODUCTION_AND_TEST",
                "generated_sources": "INCLUDE"}}))
        case Arm.SOURCE | Arm.GUIDED:
            raise SetupError(f"NOT_PLANNED: arm {arm.value} has no direct question")
    request = {"request": {
        "type": "RUN",
        "source": {"type": "ALL_DECLARATIONS", "declaration_kinds": ["FUNCTION"],
                   "scope": {"type": "DIRECTORY", "relative_directory_path": question.directory, "source_set_names": ["main"]}},
        "steps": steps, "retention": "RETAIN", "execution_budget": {"max_results": MAX_RESULTS, "max_returned_bytes": MAX_BYTES},
        "terminal_step": {"type": "EMIT", "output": {"type": "SYMBOLS", "fields": ["NAME", "LOCATION"]}}}}
    with tempfile.NamedTemporaryFile("w", suffix=".json", encoding="utf-8") as file:
        json.dump(request, file)
        file.flush()
        reply = ask(kast, work, ["query", "--request", file.name, "--json"])
    left_out = set(re.findall(r"`([^`\s]+:\d+)`", case.question))
    return _joined([("functions", reply, _main(work, reply) - left_out)])


def library(case: Case, kast: Kast, work: Path) -> Answered:
    """The uses of each overload. Each imported version of a library has its own declaration, so one overload can have several."""
    question = next(q for q in freezer.LIBRARY_QUESTIONS if case.id == f"library-uses-{q.id}")
    replies: list[tuple[str, Reply, frozenset[str]]] = []
    for function in question.functions:
        key = f"v1:library:{KEYS[question.id][function.label]}"
        package = function.owner.rpartition("/")[0].replace("/", ".")
        found = ask(kast, work, ["query", "--library", package, "--name", function.name, "--fields", "name,key", *LIMITS])
        refs = [row["ref"] for row in found.document.get("items", ()) if row["key"].get("value") == key]
        if not refs:
            found = Reply("NOT_FOUND", found.document, found.seconds)
        replies.append((function.label, found, frozenset()))
        for ref in refs:
            for scope in freezer.LIBRARY_SCOPE:
                reply = ask(kast, work, ["uses", "--ref", ref, "--relation-in", scope, "--relation-source-set", "main",
                                         "--accepted-completeness=partial", "--json"])
                sites = {f"{use['file']}:{use['line']}" for use in reply.document.get("uses", ())}
                replies.append((function.label, reply, frozenset(site for site in sites if "/src/main/" in site)))
    return _joined(replies)


def answer(case: Case, arm: Arm, kast: Kast) -> Answered:
    work = checkout(case.workspace)
    match case.suite:
        case Suite.TYPE_FACTS:
            return type_facts(case, kast, work)
        case Suite.UNTESTED:
            return untested(case, arm, kast, work)
        case Suite.LIBRARY_USES:
            return library(case, kast, work)
        case Suite.RULE_BASELINE | Suite.CALL_REPLACEMENT:
            raise SetupError(f"NOT_PLANNED: {case.suite.value} is not in the comparison")


def compare(case: Case, arm: Arm, answered: Answered) -> dict[str, object]:
    missed = {label: sorted(sites - answered.lists.get(label, frozenset())) for label, sites in case.expected.items()}
    extra = {label: sorted(answered.lists.get(label, frozenset()) - sites) for label, sites in case.expected.items()}
    return {
        "case": case.id, "arm": arm.value, "complete": set(answered.states) == {"COMPLETE"}, "exact": not any([*missed.values(), *extra.values()]),
        "requests": len(answered.states), "seconds": answered.seconds, "missed": {k: v for k, v in missed.items() if v},
        "extra": {k: v for k, v in extra.items() if v}, "states": sorted(set(answered.states)), "reasons": list(answered.notes),
    }


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--arm", choices=(Arm.KAST.value, Arm.BEFORE.value), required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--only", nargs="*", default=())
    arguments = parser.parse_args(argv)
    arm = Arm(arguments.arm)
    cases = {planned.case.id: planned.case for sessions in plan(load(), 0).values() for planned in sessions if planned.arm is arm}
    failed = 0
    try:
        kast = Kast.find()
        version = check_version(arm, kast)
        with arguments.out.open("a", encoding="utf-8") as out:
            for name in sorted(arguments.only or cases):
                row = compare(cases[name], arm, answer(cases[name], arm, kast))
                out.write(json.dumps(cast(dict[str, object], {"version": version, **row})) + "\n")
                out.flush()
                failed += not (row["complete"] and row["exact"])
                print(name, "complete" if row["complete"] else "/".join(cast(list[str], row["states"])), "exact" if row["exact"] else "different",
                      f"{row['seconds']}s", sep="\t", flush=True)
    except SetupError as error:
        print(error, file=sys.stderr)
        return 2
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
