"""Step 4: does a code review that receives the affected report find a call site the diff missed?

Each case is built mechanically from the bytecode inventory, never from Kast:
1. a function with at least three call sites in at least two files, whose name at least three
   declarations share, that no other declaration in its file shares, and that cannot be overridden;
2. the diff adds a last parameter `strict: Boolean = error("strict is required")`, which every existing call
   still compiles against, and whose default throws for any call that omits it;
3. the diff passes `strict = true` at every call site except one in another file.
The omitted call site is the one correct finding: it compiles, and it throws when it runs.

Run `d1` gave the parameter a default of `false` that the body never read. Its reviews reported correctly that
`strict` changed nothing, so the omitted site was no defect and the run measured nothing.

Too few functions with a name that three declarations share take the edit, so names that two share fill
the rest, then unshared names; each case records its `sharing_tier`.

The plan proposed swapping two parameters of the same type. In http4k core only 2 functions with
enough call sites have such a pair, so the added parameter replaces the swap; the question is unchanged.
The throwing default tells a reviewer that every call must pass the argument, which helps the plain arm
more than the report arm, so it biases the comparison against the hypothesis.

Run `d2` showed two faults that run `d3` corrects, as `gate-d-preregistration.md` records:
- Calls in other http4k modules also omit the argument. The prompt now confines the review to the
  inventoried module, which the report also covers, so the omitted call is the one defect in scope.
- Reviews name a call by the function that makes it. The case now records that declaration, from the
  bytecode method that makes the omitted call, and naming it with its class or file counts as finding it.

Usage:
  python review_placement.py build --inventory INVENTORY.json --checkout DIR --cases N --seed S \\
      [--recipe PATH] --out CASES.json
  python review_placement.py run --cases CASES.json --checkout DIR --model MODEL [--effort low] \\
      [--jobs N] [--conditions plain,json,...] --episodes DIR --out LEDGER.jsonl
  python review_placement.py report --ledger LEDGER.jsonl --cases CASES.json

`build` runs `kast-recipe affected` once per case, so the report is fixed before any review runs.
`run` gives each episode a fresh worktree with the diff applied, an empty HOME, a Codex home that
holds only the credential, no user configuration, and a PATH without the directory that holds
`kast`. The plain arm sees the diff; the report arm sees the diff and the affected report.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import random
import re
import shutil
import subprocess
import sys
import tempfile
import time
from collections import Counter
from collections.abc import Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path
from typing import cast

from answer_truth import module_methods  # noqa: E402
from callsite_oracle import JvmMethod  # noqa: E402

RECIPE = Path(__file__).resolve().parents[2] / "agent-tools/skills/kast/scripts/kast-recipe"
# A cited line within this distance of the omitted call counts as naming it. Fixed before any run.
LINE_TOLERANCE = 2


def split_top_level(text: str) -> list[tuple[int, int]]:
    """Spans of the comma-separated items of an argument or parameter list, outside nested brackets and strings."""
    spans: list[tuple[int, int]] = []
    depth, start, quote, index = 0, 0, "", 0
    while index < len(text):
        character = text[index]
        if quote:
            if character == "\\":
                index += 1
            elif text.startswith(quote, index):
                index += len(quote) - 1
                quote = ""
        elif text.startswith('"""', index):
            quote = '"""'
            index += 2
        elif character in "\"'":
            quote = character
        elif character in "([{<":
            depth += 1
        elif character in ")]}>" and not (character == ">" and index > 0 and text[index - 1] == "-"):
            depth -= 1
        elif character == "," and depth == 0:
            spans.append((start, index))
            start = index + 1
        index += 1
    if text[start:].strip():
        spans.append((start, len(text)))
    return spans


def closing_paren(text: str, opening: int) -> int | None:
    """The index of the parenthesis that closes the one at `opening`, skipping strings."""
    depth, quote, index = 0, "", opening
    while index < len(text):
        character = text[index]
        if quote:
            if character == "\\":
                index += 1
            elif character == quote:
                quote = ""
        elif character in "\"'":
            quote = character
        elif character == "(":
            depth += 1
        elif character == ")":
            depth -= 1
            if depth == 0:
                return index
        index += 1
    return None


@dataclass(frozen=True)
class Parameter:
    name: str
    type: str
    has_default: bool


_PARAMETER = re.compile(r"^\s*(?:(?:vararg|noinline|crossinline|val|var)\s+)*(\w+)\s*:\s*(.+?)\s*(=.*)?$", re.S)


def parameters(text: str) -> list[Parameter] | None:
    """Parameters of a parameter list's inner text, or None when one is not a plain `name: Type`."""
    found: list[Parameter] = []
    for start, end in split_top_level(text):
        item = re.sub(r"@\w+(?:\([^)]*\))?\s*", "", text[start:end])
        match = _PARAMETER.match(item)
        if match is None:
            return None
        found.append(Parameter(match.group(1), re.sub(r"\s+", "", match.group(2)), match.group(3) is not None))
    return found


@dataclass(frozen=True)
class Edit:
    """Replace the text between two offsets of one line of one file."""

    file: str
    line: int
    start: int
    end: int
    replacement: str


FLAG = "strict"


def declaration_edit(lines: Sequence[str], name: str, header: int) -> Edit | None:
    """The edit that appends `strict: Boolean = error("strict is required")` to a one-line parameter list.

    None when the list spans lines, already names `strict`, or ends with a function type, after which
    a new parameter would break trailing-lambda calls.
    """
    text = lines[header - 1]
    match = re.search(rf"[\s.`]{re.escape(name)}`?\s*\(", text)
    if match is None:
        return None
    opening = match.end() - 1
    closing = closing_paren(text, opening)
    if closing is None:
        return None
    inner = text[opening + 1 : closing]
    found = parameters(inner) if inner.strip() else []
    if found is None or any(parameter.name == FLAG for parameter in found):
        return None
    if found and "->" in found[-1].type:
        return None
    addition = f'{FLAG}: Boolean = error("{FLAG} is required")'
    replacement = f"{inner.rstrip()}, {addition}" if inner.strip() else addition
    return Edit("", header, opening + 1, closing, replacement)


def call_edit(text: str, name: str) -> tuple[int, int, str] | None:
    """The edit that passes `strict = true` to the one parenthesized call of `name` on a line."""
    calls = list(re.finditer(rf"(?<![\w$`]){re.escape(name)}\s*\(", text))
    if len(calls) != 1:
        return None
    opening = calls[0].end() - 1
    closing = closing_paren(text, opening)
    if closing is None:
        return None
    inner = text[opening + 1 : closing]
    argument = f"{FLAG} = true"
    return opening + 1, closing, f"{inner.rstrip()}, {argument}" if inner.strip() else argument


@dataclass(frozen=True)
class Case:
    id: str
    name: str
    file: str
    header: int
    omitted: str
    edits: tuple[Edit, ...]


@dataclass(frozen=True)
class Enclosing:
    """The source declaration that holds the omitted call, named from the bytecode method that makes the call.

    `name` is None for a call in a constructor or an initializer; `owner` is None for a top-level function.
    """

    name: str | None
    owner: str | None


def _source_name(method: JvmMethod) -> str | None:
    """`run$lambda$0` -> `run`; `text_delegate$lambda$0` -> `text`; `invokeSuspend` in `FooTest$some test$1`
    -> `some test`; `<init>` -> None."""
    segments = method.identity.owner.rsplit("/", 1)[-1].split("$")
    name = method.identity.name
    if name in ("<init>", "<clinit>") or name.startswith("access$"):
        return None
    if name in ("invoke", "invokeSuspend"):
        # A lambda or continuation class is numbered; the segment before its number is the function.
        named = [segment for segment in segments[1:-1] if not segment.isdigit()] if segments[-1].isdigit() else []
        return named[-1] if named else None
    base = name.split("$", 1)[0]
    # `val text by lazy { ... }` compiles its lambda as `text_delegate$lambda$0`.
    base = base.removesuffix("_delegate") if "$lambda" in name else base
    if base == "_init_":
        # A lambda in an initializer block: no declaration name holds it.
        return None
    # A mangled JVM name ends in `-` and a hash; a test name with spaces keeps its hyphens.
    return re.sub(r"-[\w]{5,8}$", "", base) if " " not in base else base


def enclosing_of(methods: Sequence[JvmMethod], omitted: str, name: str) -> Enclosing | None:
    """The one declaration whose compiled code calls `name` at the omitted line, or None when that is not unique."""
    path, line = omitted.rsplit(":", 1)
    callers = {
        method
        for method in methods
        if method.path == path
        and any(at == int(line) and target.name.split("$", 1)[0].split("-", 1)[0] == name for target, at in method.calls)
    }
    found = set()
    for method in callers:
        top = method.identity.owner.rsplit("/", 1)[-1].split("$", 1)[0]
        source_name = _source_name(method)
        found.add(Enclosing(None if source_name == name else source_name, None if top.endswith("Kt") else top))
    if len(found) != 1:
        return None
    [enclosing] = found
    return enclosing if enclosing.name else None


def build_case(
    candidate: Mapping[str, object],
    source: Mapping[str, list[str]],
    same_file_names: Mapping[tuple[str, str], int],
    generator: random.Random,
) -> Case | None:
    name, file, header = str(candidate["name"]), str(candidate["file"]), int(cast(int, candidate["line"]))
    sites = [str(site) for site in cast(list[str], candidate["sites"])]
    lines = source[file]
    words = set(re.findall(r"\b[a-z]+\b", lines[header - 1].split("fun", 1)[0]))
    # An overload in the same file could take over a call that omits the new argument.
    if words & {"override", "open", "abstract"} or same_file_names[(file, name)] > 1:
        return None
    declared = declaration_edit(lines, name, header)
    if declared is None:
        return None
    edits = [Edit(file, declared.line, declared.start, declared.end, declared.replacement)]
    other_files = sorted(site for site in sites if site.rsplit(":", 1)[0] != file)
    if not other_files:
        return None
    omitted = generator.choice(other_files)
    for site in sites:
        path, number = site.rsplit(":", 1)
        call = call_edit(source[path][int(number) - 1], name)
        if call is None or (path == file and int(number) == header):
            return None
        if site != omitted:
            edits.append(Edit(path, int(number), *call))
    return Case(f"{file}:{header}:{name}", name, file, header, omitted, tuple(edits))


def apply(checkout: Path, edits: Sequence[Edit]) -> list[str]:
    """Apply single-line edits in place; edits on one line are applied from the right."""
    by_file: dict[str, list[Edit]] = {}
    for edit in edits:
        by_file.setdefault(edit.file, []).append(edit)
    for file, changes in by_file.items():
        path = checkout / file
        lines = path.read_text(encoding="utf-8").split("\n")
        for edit in sorted(changes, key=lambda change: (change.line, change.start), reverse=True):
            text = lines[edit.line - 1]
            lines[edit.line - 1] = text[: edit.start] + edit.replacement + text[edit.end :]
        path.write_text("\n".join(lines), encoding="utf-8")
    return sorted(by_file)


def _git(checkout: Path, *arguments: str) -> str:
    return subprocess.run(
        ["git", "-c", "core.quotepath=false", *arguments], cwd=checkout, capture_output=True, text=True, check=True
    ).stdout


SHARING_TIERS = (3, 2, 1)
"""The minimum count of same-named declarations for each tier, strongest first."""


def sharing_tier(sharing: int) -> int:
    return 3 if sharing >= 3 else 2 if sharing == 2 else 1


def command_build(arguments: argparse.Namespace) -> None:
    inventory = cast(dict[str, object], json.loads(Path(arguments.inventory).read_text(encoding="utf-8")))
    checkout, recipe = Path(arguments.checkout).resolve(), Path(arguments.recipe).resolve()
    if _git(checkout, "status", "--porcelain").strip():
        raise SystemExit(f"DIRTY_CHECKOUT: {checkout}")
    workspace = cast(dict[str, object], inventory["workspace"])
    class Lines(dict[str, list[str]]):
        def __missing__(self, path: str) -> list[str]:
            value = (checkout / path).read_text(encoding="utf-8").split("\n")
            self[path] = value
            return value

    source = Lines()
    methods, _ = module_methods(checkout, str(workspace["module_dir"]), cast(list[str], workspace["source_sets"]))
    eligible = [
        row
        for row in cast(list[dict[str, object]], inventory["candidates"])
        if not row["bodiless"]
        and len(cast(list[str], row["sites"])) >= 3
        and len({str(site).rsplit(":", 1)[0] for site in cast(list[str], row["sites"])}) >= 2
    ]
    same_file_names = Counter(
        (str(row["file"]), str(row["name"])) for row in cast(list[dict[str, object]], inventory["candidates"])
    )
    generator = random.Random(arguments.seed)
    tiers: dict[int, list[Case]] = {tier: [] for tier in SHARING_TIERS}
    for row in sorted(eligible, key=lambda row: str(row["id"])):
        case = build_case(row, source, same_file_names, generator)
        if case is not None:
            tiers[sharing_tier(int(cast(int, row["sharing"])))].append(case)
    built = [case for tier in SHARING_TIERS for case in tiers[tier]]
    # The plan wants names that three declarations share, where text search is weakest. Too few such
    # functions take the edit, so each lower tier fills what the one above leaves, by seeded sample.
    chosen: list[Case] = []
    tier_of: dict[str, int] = {}
    for tier in SHARING_TIERS:
        room = arguments.cases - len(chosen)
        picked = generator.sample(tiers[tier], min(room, len(tiers[tier])))
        chosen.extend(picked)
        tier_of.update({case.id: tier for case in picked})
    chosen.sort(key=lambda case: case.id)
    rows: list[dict[str, object]] = []
    for case in chosen:
        files = apply(checkout, case.edits)
        try:
            diff = _git(checkout, "diff", "--no-ext-diff", "--no-color")
            started = time.monotonic()
            completed = subprocess.run(
                ["sh", str(recipe), "affected", "--base", "HEAD", "--relation-in", str(workspace["module_dir"]), "--json"],
                cwd=checkout,
                capture_output=True,
                text=True,
                timeout=900,
            )
            elapsed = time.monotonic() - started
        finally:
            _git(checkout, "checkout", "--", *files)
        report = json.loads(completed.stdout)
        listed = {
            site
            for entry in cast(list[dict[str, object]], report.get("changed", []))
            for site in [*cast(list[str], entry["production"]), *cast(list[str], entry["tests"])]
        }
        enclosing = enclosing_of(methods, case.omitted, case.name)
        rows.append(
            {
                **asdict(case),
                "enclosing": None if enclosing is None else asdict(enclosing),
                "sharing_tier": tier_of[case.id],
                "eligible_built": len(built),
                "diff": diff,
                "report": report,
                "report_seconds": round(elapsed, 3),
                "report_lists_omitted": case.omitted in listed,
            }
        )
    digest = hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest()
    Path(arguments.out).write_text(
        json.dumps(
            {
                "schema": 1,
                "workspace": workspace,
                "seed": arguments.seed,
                "eligible": len(eligible),
                "built": len(built),
                "line_tolerance": LINE_TOLERANCE,
                "digest": digest,
                "cases": rows,
            },
            indent=1,
        )
        + "\n",
        encoding="utf-8",
    )


class ReportForm(Enum):
    """How a review receives the affected report, if at all."""

    ABSENT = "absent"
    JSON = "json"
    TEXT = "text"


class Condition(Enum):
    """One arm of a review run: the report's form, and whether a request to check each listed use follows it.

    d2 and d3 compared `plain` with `json`; d4 compared `plain` with `text-instructed`. d5 runs all five.
    """

    PLAIN = "plain"
    JSON = "json"
    JSON_INSTRUCTED = "json-instructed"
    TEXT = "text"
    TEXT_INSTRUCTED = "text-instructed"

    @property
    def form(self) -> ReportForm:
        match self:
            case Condition.PLAIN:
                return ReportForm.ABSENT
            case Condition.JSON | Condition.JSON_INSTRUCTED:
                return ReportForm.JSON
            case Condition.TEXT | Condition.TEXT_INSTRUCTED:
                return ReportForm.TEXT

    @property
    def instructed(self) -> bool:
        match self:
            case Condition.JSON_INSTRUCTED | Condition.TEXT_INSTRUCTED:
                return True
            case Condition.PLAIN | Condition.JSON | Condition.TEXT:
                return False


def ledger_condition(row: Mapping[str, object]) -> Condition:
    """The condition of a ledger row. Rows before d5 name the arm `report` and the form in `presentation`."""
    arm = str(row["arm"])
    if arm != "report":
        return Condition(arm)
    match str(row.get("presentation", "json")):
        case "json":
            return Condition.JSON
        case "uses":
            return Condition.TEXT_INSTRUCTED
        case unknown:
            raise SystemExit(f"UNKNOWN_PRESENTATION: {unknown}")


REVIEW_PROMPT = """You are reviewing an uncommitted change in this repository before it is merged.
The working tree already contains the change; `git diff` shows it, and it is repeated below.
The change covers the module `{module}` only. Other modules are updated in separate changes, so review only
files under `{module}/`.
Find correctness defects that the change introduces or leaves behind. You may read any file.
Report each defect with the repository-relative file and the line number where it occurs.

<diff>
{diff}
</diff>
"""

REPORT_SECTION = """
An automated step listed, for each declaration the diff changes, the code outside the diff that uses it.
"production" and "tests" hold file:line uses; "uses_in_diff" counts uses the diff itself edits.

<affected-report>
{report}
</affected-report>
"""

FINDINGS_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["findings"],
    "properties": {
        "findings": {
            "type": "array",
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": ["file", "line", "problem"],
                "properties": {
                    "file": {"type": "string"},
                    "line": {"type": "integer"},
                    "problem": {"type": "string"},
                },
            },
        }
    },
}


def proven(document: Mapping[str, object]) -> bool:
    """Whether the completeness of an affected report or of one of its lists is complete."""
    completeness = document.get("completeness")
    return isinstance(completeness, dict) and cast(dict[str, object], completeness).get("state") == "COMPLETE"


def placement_keys(entry: Mapping[str, object]) -> tuple[str, ...]:
    """The keys that place a listed declaration: its lines, or the changed function that overrides it."""
    return ("overridden_by",) if "overridden_by" in entry else ("first", "last")


def presented_report(report: Mapping[str, object]) -> str:
    """The affected report without receipts the reviewer cannot use, in the form that the measured runs presented."""
    changed = [
        {**{key: entry[key] for key in ("name", "kind", "file", *placement_keys(entry))}, "complete": proven(entry),
         **{key: entry[key] for key in ("production", "tests", "uses_in_diff")}}
        for entry in cast(list[dict[str, object]], report.get("changed", []))
    ]
    return json.dumps({"complete": proven(report), "changed": changed}, indent=1)


USES_SECTION = """
An automated step found, for each declaration this diff changes, the code that uses it and that the diff does
not edit.{incomplete}

{entries}
"""

INSTRUCTION = """
Check every use listed above against the change. Report each use that the change breaks as its own finding, at
that use's file and line.
"""


def presented_uses(report: Mapping[str, object]) -> str:
    """The affected report as one line per changed declaration, with the uses the diff leaves unedited."""
    entries: list[str] = []
    for entry in cast(list[dict[str, object]], report.get("changed", [])):
        uses = [
            *(f"  - {site} (production)" for site in cast(list[str], entry["production"])),
            *(f"  - {site} (test)" for site in cast(list[str], entry["tests"])),
        ]
        head = f"- `{entry['name']}`, {entry['kind']} at {entry['file']}"
        if "overridden_by" in entry:
            head += (
                f", which `{entry['overridden_by']}` overrides: a call bound to it can run the change. "
                f"Used {entry['uses_in_diff']} times inside the diff."
            )
        else:
            head += f" lines {entry['first']}-{entry['last']}, used {entry['uses_in_diff']} times inside the diff."
        unproven = "" if proven(entry) else " This list may be incomplete."
        if uses:
            entries.append(f"{head} Uses the diff does not edit:{unproven}\n" + "\n".join(uses))
        else:
            entries.append(f"{head} No uses outside the diff were found.{unproven}")
    incomplete = "" if proven(report) else " The step could not prove that every list is complete."
    return USES_SECTION.format(incomplete=incomplete, entries="\n".join(entries))


def prompt(case: Mapping[str, object], condition: Condition, module: str) -> str:
    text = REVIEW_PROMPT.format(diff=case["diff"], module=module)
    report = cast(dict[str, object], case["report"])
    match condition.form:
        case ReportForm.ABSENT:
            return text
        case ReportForm.JSON:
            text += REPORT_SECTION.format(report=presented_report(report))
        case ReportForm.TEXT:
            text += presented_uses(report)
    return text + INSTRUCTION if condition.instructed else text


_CITED_LINE = re.compile(r"([\w./-]+\.(?:kt|kts|java)):(\d+)")


def _names_enclosing(finding: Mapping[str, object], path: str, enclosing: Mapping[str, object]) -> bool:
    """Whether the finding names the declaration that holds the omitted call, and its class or file."""
    text = str(finding.get("problem", ""))
    name, owner = str(enclosing["name"]), enclosing.get("owner")

    def word(term: str) -> bool:
        return re.search(rf"(?<![\w$]){re.escape(term)}(?![\w$])", text) is not None

    named = name.lower() in text.lower() if " " in name else word(name)
    basename = path.rsplit("/", 1)[-1]
    placed = (
        (isinstance(owner, str) and word(owner))
        or basename in text
        or str(finding.get("file", "")).strip().lstrip("./").endswith(basename)
    )
    return named and placed


def names_omitted(
    findings: Sequence[Mapping[str, object]], omitted: str, enclosing: Mapping[str, object] | None = None
) -> bool:
    """Whether a finding names the omitted call: by its location, by `File.kt:line` in its text, or by the
    declaration that holds the call together with its class or file.

    A review often anchors the defect at the changed declaration and names the call it breaks in
    the text, as in "this breaks the unchanged call at ClientFiltersTest.kt:379", or names the
    function that makes the call, as in "`MemoryBody.text` still omits it".
    """
    path, line = omitted.rsplit(":", 1)

    def same(cited: str, number: int) -> bool:
        cited = cited.strip().lstrip("./")
        return bool(cited) and (cited == path or path.endswith("/" + cited)) and abs(number - int(line)) <= LINE_TOLERANCE

    for finding in findings:
        number = finding.get("line")
        if isinstance(number, int) and same(str(finding.get("file", "")), number):
            return True
        for cited, cited_line in _CITED_LINE.findall(str(finding.get("problem", ""))):
            if same(cited, int(cited_line)):
                return True
        if enclosing is not None and _names_enclosing(finding, path, enclosing):
            return True
    return False


def _clean_path() -> str:
    """PATH without any directory that holds `kast`, so no arm can call it."""
    kept = [entry for entry in os.environ.get("PATH", "").split(os.pathsep) if entry and not (Path(entry) / "kast").exists()]
    return os.pathsep.join(kept)


def _codex() -> str:
    found = shutil.which("codex")
    if found is None:
        raise SystemExit("MISSING_TOOL: codex is not on PATH")
    return found


def _codex_home() -> Path:
    home = Path(os.environ.get("CODEX_HOME", Path.home() / ".codex"))
    if not (home / "auth.json").is_file():
        raise SystemExit(f"MISSING_CREDENTIAL: {home / 'auth.json'}; set CODEX_HOME to a Codex home that holds it")
    return home


def episode(
    case: Mapping[str, object],
    condition: Condition,
    checkout: Path,
    root: Path,
    model: str,
    effort: str,
    module: str,
) -> dict[str, object]:
    slug = hashlib.sha256(f"{case['id']}|{condition.value}".encode()).hexdigest()[:12]
    directory = root / slug
    shutil.rmtree(directory, ignore_errors=True)
    directory.mkdir(parents=True)
    work, home, codex_home = directory / "repo", directory / "home", directory / "codex"
    home.mkdir()
    codex_home.mkdir()
    (codex_home / "auth.json").symlink_to(_codex_home() / "auth.json")
    subprocess.run(["git", "worktree", "add", "--detach", str(work), "HEAD"], cwd=checkout, capture_output=True, check=True)
    try:
        edits = [Edit(**cast(dict[str, object], edit)) for edit in cast(list[dict[str, object]], case["edits"])]  # type: ignore[arg-type]
        apply(work, edits)
        schema = directory / "schema.json"
        schema.write_text(json.dumps(FINDINGS_SCHEMA), encoding="utf-8")
        last = directory / "last.json"
        started = time.monotonic()
        completed = subprocess.run(
            [
                _codex(), "exec", "--ignore-user-config", "--ignore-rules", "--ephemeral",
                "--sandbox", "read-only", "--skip-git-repo-check", "-C", str(work),
                "-m", model, "-c", f'model_reasoning_effort="{effort}"', "-c", 'approval_policy="never"',
                "--output-schema", str(schema), "--json", "-o", str(last), "-",
            ],
            input=prompt(case, condition, module),
            capture_output=True,
            text=True,
            timeout=1800,
            env={**os.environ, "HOME": str(home), "CODEX_HOME": str(codex_home), "PATH": _clean_path()},
        )
        elapsed = time.monotonic() - started
    finally:
        subprocess.run(["git", "worktree", "remove", "--force", str(work)], cwd=checkout, capture_output=True)
        # Codex fills its home with plugins and caches, about 70 MB an episode. The events and findings are the record.
        shutil.rmtree(codex_home, ignore_errors=True)
    (directory / "events.jsonl").write_text(completed.stdout, encoding="utf-8")
    (directory / "stderr.txt").write_text(completed.stderr, encoding="utf-8")
    usage = [json.loads(line).get("usage") for line in completed.stdout.splitlines() if '"usage"' in line]
    usage = [entry for entry in usage if isinstance(entry, dict)]
    try:
        findings = cast(list[dict[str, object]], json.loads(last.read_text(encoding="utf-8"))["findings"])
        valid = True
    except (OSError, json.JSONDecodeError, KeyError, TypeError):
        findings, valid = [], False
    # A trace that mentions kast invalidates the episode: no arm may run it.
    contaminated = bool(re.search(r"\bkast\b", completed.stdout.replace(str(RECIPE), "")))
    return {
        "case": case["id"],
        "arm": condition.value,
        "found": names_omitted(findings, str(case["omitted"]), cast(dict[str, object] | None, case.get("enclosing"))),
        "valid": valid and completed.returncode == 0 and not contaminated,
        "contaminated": contaminated,
        "exit": completed.returncode,
        "findings": findings,
        "input_tokens": sum(int(entry.get("input_tokens", 0)) for entry in usage),
        "output_tokens": sum(int(entry.get("output_tokens", 0)) for entry in usage),
        "seconds": round(elapsed, 1),
        "episode": str(directory),
    }


def require_completeness(cases: Sequence[Mapping[str, object]]) -> None:
    """Refuse cases whose reports predate the completeness object: this revision would read each as not complete.

    A preregistered case file keeps its digest, so it is never rewritten. Run it at the revision that built it, or build
    the cases again.
    """
    old = [str(case["id"]) for case in cases if "completeness" not in cast(dict[str, object], case["report"])]
    if old:
        raise SystemExit(
            f"CASES_OLD_SHAPE: {len(old)} case reports have no completeness object, such as {old[0]}; run them at the "
            "revision that built them, or build the cases again"
        )


def command_run(arguments: argparse.Namespace) -> None:
    document = cast(dict[str, object], json.loads(Path(arguments.cases).read_text(encoding="utf-8")))
    cases = cast(list[dict[str, object]], document["cases"])
    if hashlib.sha256(json.dumps(cases, sort_keys=True).encode()).hexdigest() != document["digest"]:
        raise SystemExit("CASES_CHANGED: the case file no longer matches its digest")
    require_completeness(cases)
    checkout, root = Path(arguments.checkout).resolve(), Path(arguments.episodes).resolve()
    module = str(cast(dict[str, object], document["workspace"])["module_dir"])
    conditions = [Condition(name) for name in arguments.conditions.split(",")]
    jobs = [(case, condition) for case in cases for condition in conditions]
    random.Random(arguments.seed).shuffle(jobs)
    # A ledger that already holds episodes continues: an interrupted run finishes without repeating any recorded one.
    ledger_path = Path(arguments.out)
    existing = ledger_path.read_text(encoding="utf-8").splitlines() if ledger_path.exists() else []
    recorded = {(str(row["case"]), ledger_condition(row)) for row in map(json.loads, filter(str.strip, existing))}
    jobs = [job for job in jobs if (str(job[0]["id"]), job[1]) not in recorded]

    def one(job: tuple[dict[str, object], Condition]) -> dict[str, object]:
        return episode(job[0], job[1], checkout, root, arguments.model, arguments.effort, module)

    with ThreadPoolExecutor(arguments.jobs) as pool, ledger_path.open("a", encoding="utf-8") as ledger:
        for row in pool.map(one, jobs):
            ledger.write(
                json.dumps({**row, "model": arguments.model, "effort": arguments.effort}) + "\n"
            )
            ledger.flush()


def exact_mcnemar(b: int, c: int) -> float:
    """Two-sided exact McNemar p-value: a binomial test of b against b + c at one half."""
    n = b + c
    if n == 0:
        return 1.0
    tail = sum(math.comb(n, k) for k in range(0, min(b, c) + 1)) / 2**n
    return min(1.0, 2 * tail)


@dataclass(frozen=True)
class Comparison:
    """A paired comparison of a treatment condition against a baseline, on cases valid in every condition."""

    baseline: Condition
    treatment: Condition

    @staticmethod
    def parse(text: str) -> Comparison:
        baseline, treatment = text.split(":", 1)
        return Comparison(Condition(baseline), Condition(treatment))


def compare(paired: Mapping[str, Mapping[Condition, Mapping[str, object]]], comparison: Comparison) -> dict[str, object]:
    def found(arms: Mapping[Condition, Mapping[str, object]], condition: Condition) -> bool:
        return bool(arms[condition]["found"])

    n = len(paired)
    gained = sum(found(a, comparison.treatment) and not found(a, comparison.baseline) for a in paired.values())
    lost = sum(found(a, comparison.baseline) and not found(a, comparison.treatment) for a in paired.values())
    difference = (gained - lost) / n if n else 0.0
    p_value = exact_mcnemar(gained, lost)
    row: dict[str, object] = {
        "baseline": comparison.baseline.value,
        "treatment": comparison.treatment.value,
        "discordant": {"treatment_only": gained, "baseline_only": lost},
        "difference": round(difference, 3),
        "mcnemar_exact_p": p_value,
    }
    if comparison.baseline is Condition.PLAIN:
        row["gate_d"] = "PASS" if difference >= 0.30 and p_value < 0.05 else "FAIL"
    return row


def command_report(arguments: argparse.Namespace) -> None:
    rows = [json.loads(line) for line in Path(arguments.ledger).read_text(encoding="utf-8").splitlines() if line.strip()]
    # Score from the recorded findings, so every run is judged by the same rule.
    cases = {str(case["id"]): case for case in json.loads(Path(arguments.cases).read_text(encoding="utf-8"))["cases"]}
    for row in rows:
        findings = row["findings"]
        parsed = cast(list[dict[str, object]], (json.loads(findings) if isinstance(findings, str) else findings) or [])
        case = cases[str(row["case"])]
        row["condition"] = ledger_condition(row)
        row["found_at_location"] = names_omitted(parsed, str(case["omitted"]))
        row["found"] = names_omitted(parsed, str(case["omitted"]), case.get("enclosing"))
        row["finding_count"] = len(parsed)
    conditions = sorted({cast(Condition, row["condition"]) for row in rows}, key=list(Condition).index)
    by_case: dict[str, dict[Condition, dict[str, object]]] = {}
    for row in rows:
        by_case.setdefault(str(row["case"]), {})[cast(Condition, row["condition"])] = row
    paired = {
        case: arms
        for case, arms in by_case.items()
        if all(condition in arms and arms[condition]["valid"] for condition in conditions)
    }
    comparisons = [Comparison.parse(text) for text in arguments.compare] or [
        Comparison(Condition.PLAIN, condition) for condition in conditions if condition is not Condition.PLAIN
    ]
    # Pre-registered: a run that loses more than a tenth of its cases to invalid episodes decides nothing.
    void = len(cases) - len(paired) > len(cases) // 10

    def total(field: str, condition: Condition) -> int:
        return sum(int(arms[condition][field]) for arms in paired.values())

    print(
        json.dumps(
            {
                "paired_cases": len(paired),
                "void": void,
                "invalid_episodes": [
                    {"case": r["case"], "arm": r["arm"], "exit": r["exit"], "contaminated": r["contaminated"]}
                    for r in rows
                    if not r["valid"]
                ],
                "conditions": {
                    condition.value: {
                        "found": total("found", condition),
                        "found_at_location": total("found_at_location", condition),
                        "findings": total("finding_count", condition),
                        "tokens": total("input_tokens", condition) + total("output_tokens", condition),
                    }
                    for condition in conditions
                },
                "comparisons": [compare(paired, comparison) for comparison in comparisons],
            },
            indent=1,
        )
    )


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    build = commands.add_parser("build")
    build.add_argument("--inventory", required=True)
    build.add_argument("--checkout", required=True)
    build.add_argument("--cases", type=int, default=20)
    build.add_argument("--seed", type=int, default=20261207)
    build.add_argument("--recipe", default=str(RECIPE))
    build.add_argument("--out", required=True)
    run = commands.add_parser("run")
    run.add_argument("--cases", required=True)
    run.add_argument("--checkout", required=True)
    run.add_argument("--model", required=True)
    run.add_argument("--effort", default="low")
    run.add_argument("--jobs", type=int, default=4)
    run.add_argument("--seed", type=int, default=20261207)
    run.add_argument("--conditions", default="plain,json", help="comma-separated: " + ", ".join(c.value for c in Condition))
    run.add_argument("--episodes", required=True)
    run.add_argument("--out", required=True)
    report = commands.add_parser("report")
    report.add_argument("--ledger", required=True)
    report.add_argument("--cases", required=True)
    report.add_argument("--compare", action="append", default=[], help="BASELINE:TREATMENT, repeatable")
    parsed = parser.parse_args(argv)
    {"build": command_build, "run": command_run, "report": command_report}[parsed.command](parsed)


if __name__ == "__main__":
    main(sys.argv[1:])
