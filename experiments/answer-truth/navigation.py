"""Paired source and compiler navigation for Promptfoo, using the frozen Gate A catalog."""

import functools
import hashlib
import json
import os
import re
import subprocess
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any, cast

import answer_truth as truth
import navigation_contract as contract
import navigation_lsp as lsp

Record = dict[str, Any]  # JSON records passed across the Promptfoo and catalog boundaries.
ReadLine = Callable[[str, int], str]
ROOT = Path(__file__).resolve().parent
REVISION = "3200e87303028fd098792f49eca11711aa678037"
DIGEST = "de6f5cf1188775cba67224339071f5cc5e25267ce1c5e9182ddf43a72ccb17bb"
# The 476 rows under the oracle corrected on 14 December 2026. Runs recorded before that date read
# the same declarations with the earlier expected sites, digest dbcf98b8a46bbfb0b18817ad719bd6083da7dcc9ef53572d7d8cbf5ae18e9ca4.
OTHER_DIGEST = "36bbc9d9cdbdced9ad00b3aef30fae92dff0fe0d7f49f3a8ce4ef7f0b696e1c8"
# SHA-256 of the sorted, newline-terminated list of all 234 Kotlin and Java paths.
SCOPE = "ff2de28c643eb48f69db815c0d21b809bdd29998d97e86d4c4b1be7d6c44fb5d"
MODULE = "core/core"
ARMS = (contract.Arm.SOURCE, contract.Arm.KAST)
# An optional third retrieval arm. promptfooconfig-lsp.yaml adds it to the same cases.
LSP_ARMS = (*ARMS, contract.Arm.LSP)
SOURCES = [
    f":(glob){MODULE}/src/{kind}/{language}/**/*.{extension}"
    for kind in truth.SOURCE_SETS
    for language in ("kotlin", "java")
    for extension in ("kt", "java")
]
# The gaps that a recipe completeness summary can name; each keeps a summary from proving every site.
GAPS = frozenset({"PARTIAL_REPLY", "NOT_EXHAUSTIVE", "FAILURES", "OMISSIONS", "EVIDENCE_INCOMPLETE"})
SITE = re.compile(r"core/core/src/(?:main|test|testFixtures)/(?:kotlin|java)/[^:\n]+\.(?:kt|java):[1-9][0-9]*")


def other_names(candidates: list[Record], excluded: set[str]) -> list[Record]:
    return sorted((row for row in candidates if row["name"] not in excluded), key=lambda row: row["id"])


def catalog_digest() -> str:
    return OTHER_DIGEST if "KAST_NAV_INVENTORY" in os.environ else DIGEST


def other_catalog(inventory: Record) -> list[Record]:
    """The pinned rows whose names no frozen case file uses, from an inventory of the same workspace."""
    cases = ROOT / "cases"
    document, rows = truth._frozen_cases(cases / "http4k-core.json")
    if inventory["workspace"] != document["workspace"]:
        raise ValueError("Inventories are for different workspaces")
    excluded = {str(row["name"]) for row in rows}
    for name in ("review-http4k-core.json", "review-http4k-core-d3.json"):
        excluded.update(row["name"] for row in json.loads((cases / name).read_text())["cases"])
    other = other_names(inventory["candidates"], excluded)
    if hashlib.sha256(json.dumps(other, sort_keys=True).encode()).hexdigest() != OTHER_DIGEST:
        raise ValueError("The comparison on different names does not match its pinned digest")
    return other


@functools.cache
def catalog() -> dict[str, Record]:
    cases = ROOT / "cases"
    document, rows = truth._frozen_cases(cases / "http4k-core.json")
    if document["digest"] != DIGEST:
        raise ValueError("Original cases changed")
    if "KAST_NAV_INVENTORY" in os.environ:
        rows = other_catalog(json.loads(Path(os.environ["KAST_NAV_INVENTORY"]).read_text()))
    workspace = cast(Record, document["workspace"])
    if (
        workspace["revision"] != REVISION
        or workspace["module_dir"] != MODULE
        or tuple(workspace["source_sets"]) != truth.SOURCE_SETS
    ):
        raise ValueError("Wrong workspace")
    return {str(row["id"]): row for row in rows}


def variables(row: Record) -> Record:
    return {key: row[key] for key in ("name", "file", "line")} | {"case_id": row["id"]}


def generate_tests() -> list[Record]:
    """Promptfoo test factory. Only public declaration coordinates cross into the participant."""
    tests: list[Record] = []
    seen: set[str] = set()
    for row in catalog().values():
        short = hashlib.sha256(row["id"].encode()).hexdigest()[:10]
        sample = " smoke" if row["stratum"] not in seen else ""
        seen.add(row["stratum"])
        tests.append({"description": f"nav-{short} {row['name']}{sample}", "vars": variables(row)})
    return tests


def target(context: Record) -> Record:
    values = {k: v for k, v in context["vars"].items() if k not in ("__evalId", "__evalStepId", "__repeatIndex")}
    row = catalog()[values["case_id"]]
    if variables(row) != values:
        raise ValueError("Question differs from the pinned case")
    return row


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-c", "core.quotepath=false", *args], cwd=root, text=True)


@functools.cache
def checkout() -> Path:
    root = Path(os.environ["KAST_NAV_CHECKOUT"]).resolve(strict=True)
    if git(root, "rev-parse", "HEAD").strip() != REVISION or git(root, "status", "--porcelain"):
        raise ValueError(f"Use a clean http4k checkout at {REVISION}")
    files = git(root, "ls-files", "--", *SOURCES)
    if hashlib.sha256(files.encode()).hexdigest() != SCOPE:
        raise ValueError("Source paths differ from the pinned set of Kotlin and Java files")
    read = truth.line_reader(root)
    for row in catalog().values():
        if not truth.header_pattern(row["name"]).search(read(row["file"], row["line"])):
            raise ValueError(f"Missing source declaration for {row['id']}")
    return root


def source_sites(root: Path, name: str) -> frozenset[str]:
    """A targeted text search. Same-named overloads remain candidates for source inspection."""
    result = subprocess.run(
        ["git", "-c", "core.quotepath=false", "grep", "-n", "--no-color", "-w", "-F", "-e", name, "--", *SOURCES],
        cwd=root,
        text=True,
        capture_output=True,
        timeout=60,
    )
    if result.returncode not in (0, 1):
        raise ValueError(f"Source search failed: {result.stderr}")
    matches: set[str] = set()

    def collect(path: str, number: int | str, text: str, token: str) -> None:
        if text.lstrip().startswith(("import ", "package ", "//", "/*", "*")):
            return
        remaining = truth.header_pattern(token).sub(" ", text)
        call = rf"(?<![\w$:`])`?{re.escape(token)}`?\s*(?:<[^;()]*>\s*)?[({{]"
        if re.search(call, remaining):
            matches.add(f"{path}:{number}")

    for line in result.stdout.splitlines():
        path, number, text = line.split(":", 2)
        alias = re.match(rf"\s*import\s+\S+\.{re.escape(name)}\s+as\s+(\w+)", text)
        if alias:
            for index, content in enumerate((root / path).read_text().splitlines(), start=1):
                collect(path, index, content, alias[1])
        collect(path, number, text, name)
    return frozenset(matches)


def semantic_answer(status: int, text: str) -> truth.Answer:
    """Do not let failed startup, a bad request or a broken response look like an empty set."""
    doc = json.loads(text)
    if not isinstance(doc, dict):
        raise ValueError("Expected a Kast document")
    if status == 64 and doc.get("type") == "recipe_rejected" and doc.get("reason") == "NO_DECLARATION":
        # checkout() has proved the declaration exists. Local classes need not be selectable.
        return truth.read_answer(status, json.dumps(doc))
    if status == 10 and doc.get("type") == "rejected_document":
        if doc.get("document", {}).get("rejection", {}).get("type") == "COMPLETION_UNPROVEN":
            return truth.read_answer(status, json.dumps(doc))
    completeness, sites = doc.get("completeness"), doc.get("sites")
    if not isinstance(completeness, dict) or not isinstance(sites, list):
        raise ValueError(f"Unexpected Kast result (exit {status}): {text[:200]}")
    state, gaps = completeness.get("state"), completeness.get("gaps")
    if (
        state not in ("partial", "complete")
        or not isinstance(gaps, list)
        or any(gap not in GAPS for gap in gaps)
        or (state == "complete") != (gaps == [])
        or status not in ((0, 10, 11) if "PARTIAL_REPLY" in gaps else (0,))
        or any(type(completeness.get(k)) is not int or completeness[k] < 0 for k in ("failures", "omissions"))
    ):
        raise ValueError("Malformed call-sites completeness")
    for site in sites:
        if (
            not isinstance(site, dict)
            or type(site.get("line")) is not int
            or not isinstance(site.get("file"), str)
            or not valid_site(f"{site['file']}:{site['line']}")
        ):
            raise ValueError("Malformed call site")
    # Two occurrences on a line count as one location in both generators and the oracle.
    return truth.read_answer(0, json.dumps(doc))


def valid_site(site: object) -> bool:
    return (
        isinstance(site, str)
        and SITE.fullmatch(site) is not None
        and not set(site.split("/")).intersection({"", ".", ".."})
        and "\\" not in site
    )


@functools.cache
def kast_version() -> str:
    return subprocess.check_output(["kast", "--version"], timeout=20, text=True).strip()


def retrieve(root: Path, row: Record, arm: contract.Arm) -> tuple[list[str], contract.Evidence, float]:
    """The arm's sorted list, where it came from, and the milliseconds it took."""
    start = time.monotonic()
    evidence = contract.Evidence.SOURCE
    if arm is contract.Arm.KAST:
        result = subprocess.run(
            [
                "kast",
                "recipe",
                "call-sites",
                "--name",
                row["name"],
                "--file",
                row["file"],
                "--line",
                str(row["line"]),
                "--relation-in",
                MODULE,
                "--json",
            ],
            cwd=root,
            capture_output=True,
            text=True,
            timeout=900,
        )
        answer = semantic_answer(result.returncode, result.stdout)
        if answer.complete and answer.sites is not None:
            sites = answer.sites
            evidence = contract.Evidence.COMPILER
        else:
            sites = source_sites(root, row["name"])
            evidence = contract.Evidence(answer.rejection or contract.Evidence.PARTIAL)
    elif arm is contract.Arm.SOURCE:
        sites = source_sites(root, row["name"])
    elif arm is contract.Arm.LSP:
        sites, evidence = lsp_sites(root, row)
    else:
        raise ValueError(f"Unknown condition {arm}")
    return sorted(sites), evidence, round((time.monotonic() - start) * 1000, 3)


def lsp_sites(root: Path, row: Record) -> tuple[frozenset[str], contract.Evidence]:
    """The language server's references to the case's declaration, as call-site locations in the graded scope.

    The first case also pays for server startup and indexing, as the first Kast case pays for its Host.
    A references request without a reply in time is a typed no-reply result: an empty list that is never exact.
    """
    column = lsp.declaration_column(truth.line_reader(root)(row["file"], row["line"]), row["name"])
    try:
        references = lsp.session(root).references(row["file"], row["line"], column, lsp.request_timeout_s())
    except lsp.NoReply:
        return frozenset(), contract.Evidence.LSP_NO_REPLY
    return lsp.call_sites(references, lsp_source(root), valid_site), contract.Evidence.LSP


@functools.cache
def lsp_source(root: Path) -> Callable[[str], lsp.SourceFile]:
    return lsp.source_reader(root)


@functools.cache
def lsp_version() -> str:
    return lsp.session(checkout()).version


@dataclass(frozen=True)
class Grade:
    missing: frozenset[str]
    extra: frozenset[str]
    raw_exact: bool
    # The arm gave no list (a language server without a reply in time). Never exact, even with no expected site.
    unanswered: bool = False

    @property
    def exact(self) -> bool:
        return not self.missing and not self.extra and not self.unanswered


def score(output: object, row: Record, line_text: ReadLine, answered: bool = True) -> Grade:
    if not isinstance(output, dict) or set(output) != {"sites"} or not isinstance(output["sites"], list):
        raise ValueError("Expected one sites array")
    sites = cast(list[str], output["sites"])
    if not answered:
        if sites:
            raise ValueError("A list without a reply must be empty")
        return Grade(frozenset(row["sites"]), frozenset(), False, unanswered=True)
    if not all(map(valid_site, sites)):
        raise ValueError("Invalid module path or line")
    found, expected = frozenset(sites), frozenset(row["sites"])
    if len(found) != len(sites):
        raise ValueError("Duplicate site")
    aligned, _ = truth.reconcile(expected, found, row["name"], line_text)
    return Grade(expected - aligned, aligned - expected, found == expected)


def call_api(prompt: str, options: Record, context: Record) -> Record:
    """Promptfoo provider. The retrieval comparison never contacts a model."""
    arm = contract.Arm(options["config"]["arm"])
    sites, evidence, ms = retrieve(checkout(), variables(target(context)), arm)
    retrieval = contract.Retrieval(
        arm=arm,
        run=context["vars"]["__evalId"],
        revision=REVISION,
        scope=SCOPE,
        catalog=catalog_digest(),
        evidence=evidence,
        retrieval_ms=ms,
        kast_version=kast_version() if arm.uses_kast else None,
        lsp_version=lsp_version() if arm is contract.Arm.LSP else None,
    )
    return contract.ProviderResponse(contract.Answer(sites), contract.RetrievalMeta(retrieval=retrieval)).encode()


def get_assert(output: object, context: Record) -> Record:
    """Grade sites, never prose about how well a method performed."""
    answered = contract.decode_metadata(context["metadata"]).retrieval.evidence.answered
    result = score(output, target(context), truth.line_reader(checkout()), answered)
    return contract.GradingResult(result.exact, len(result.missing), len(result.extra)).encode()
