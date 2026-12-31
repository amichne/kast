"""Decide whether one saved Kast answer is the correct and complete answer to one question.

Everything here is pure: it reads saved replies, the sources of the checkout and the answer keys, and gives one verdict.
`kast query` puts COMPLETE and `exhaustive: true` on every page, so those fields never prove that all rows arrived.
"""

from __future__ import annotations

import json
from collections import Counter
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import StrEnum, unique
from typing import Literal, TypedDict, assert_never, cast

from decoding import ContractError, as_list, as_object, closed_object, decode, field, natural, positive, text

KEY_KIND: Literal["kast.first-answer.key.v2"] = "kast.first-answer.key.v2"
EVIDENCE_KIND: Literal["kast.first-answer.evidence.v2"] = "kast.first-answer.evidence.v2"
COMPLETE_EXIT = 0
PARTIAL_EXIT = 10


@unique
class Category(StrEnum):
    """What the target's name does at one site. `kast uses` lists USE and only counts the others."""

    USE = "USE"
    IMPORT = "IMPORT"
    LINK = "LINK"
    CALLABLE_REFERENCE = "CALLABLE_REFERENCE"
    LABEL = "LABEL"


@unique
class Context(StrEnum):
    """`RelationReferenceContextDocument` of the Kast protocol."""

    IMPORT = "IMPORT"
    ALIASED_IMPORT = "ALIASED_IMPORT"
    TYPE = "TYPE"
    CODE = "CODE"
    CALLABLE_REFERENCE = "CALLABLE_REFERENCE"
    LABEL = "LABEL"
    COMPANION = "COMPANION"
    FILE_ANNOTATION = "FILE_ANNOTATION"


@unique
class Usage(StrEnum):
    """`RelationReferenceUsageDocument` of the Kast protocol."""

    CALL = "CALL"
    FUNCTION_VALUE = "FUNCTION_VALUE"
    DOCUMENTATION = "DOCUMENTATION"
    MENTION = "MENTION"


@unique
class Verdict(StrEnum):
    """The checks run in this order, and the first one that fails gives the verdict."""

    REJECTED = "Kast refused the question"
    UNREADABLE = "a reply does not have the shape that this harness knows"
    PARTIAL = "Kast says that its answer can lack rows"
    TRUNCATED = "Kast has more rows or evidence than the saved replies hold"
    WRONG_SCOPE = "the answer covers another question"
    WRONG_ROOT = "the answer comes from another checkout"
    MOVED_DURING_READ = "the sources or the Host's content changed between two replies"
    STALE = "the answer is the correct answer for another revision"
    KNOWN_USE_MISSING = "the reviewed use outside the declaration file is absent"
    MISMATCH = "the rows differ from the answer key"
    MATCHED = "every row equals the answer key"


type SiteRow = tuple[str, int, int, str]


@dataclass(frozen=True, slots=True, order=True)
class Site:
    """The first character of the target's name at one place. Line and column count from 1; a column is one UTF-16 unit."""

    file: str
    line: int
    column: int
    category: Category

    def encode(self) -> SiteRow:
        return self.file, self.line, self.column, self.category.value

    @staticmethod
    def decode(value: object, location: str) -> Site:
        row = as_list(value, location)
        if len(row) != 4:
            raise ContractError(f"{location}: a site is [file, line, column, category]")
        fields: Mapping[str, object] = dict(zip(("file", "line", "column", "category"), row, strict=True))
        return Site(
            text(fields, "file", location),
            positive(fields, "line", location),
            positive(fields, "column", location),
            member(Category, text(fields, "category", location), location),
        )


@dataclass(frozen=True, slots=True)
class Target:
    """The class whose uses the harness asks for."""

    name: str
    qualified_identity: str
    file: str
    line: int

    def owns(self, identity: str, file: str) -> bool:
        return (identity, file) == (self.qualified_identity, self.file)


@dataclass(frozen=True, slots=True)
class LibraryFunction:
    """A function that the subject calls and does not declare. Each imported form of the library has its own file."""

    package: str
    name: str

    def owns(self, identity: str, file: str) -> bool:
        return identity == f"{self.package}.{self.name}"


@dataclass(frozen=True, slots=True)
class LibraryCalls:
    """Every call of one library function in the subject. A library that a restore lost takes the rows of its source sets."""

    function: LibraryFunction
    sites: frozenset[Site]


@dataclass(frozen=True, slots=True)
class NoLibraryCalls:
    """The subject has one platform, so each of its source sets reads the same library files."""


@dataclass(frozen=True, slots=True)
class Key:
    """The correct answer for one revision of one subject. No row comes from Kast."""

    revision: str
    known_use: Site
    sites: frozenset[Site]
    library: LibraryCalls | NoLibraryCalls
    # Rows of `sites` that Kast omits because of a reported defect. An answer may have them or not.
    known_gaps: frozenset[Site] = frozenset()

    def __post_init__(self) -> None:
        if self.known_use not in self.sites - self.known_gaps or not self.known_gaps <= self.sites:
            raise ContractError(f"key {self.revision}: the known use and each known gap must be different rows of the sites")

    @property
    def required(self) -> Counter[Site]:
        return Counter(self.sites - self.known_gaps)


@dataclass(frozen=True, slots=True)
class Reply:
    exit: int
    stdout: str


@dataclass(frozen=True, slots=True)
class Evidence:
    """The timed `kast uses` reply, and every page of the `kast query` that asks the same question after the clock stops.

    `library` holds every page of the question about a library function. It is empty when the key has no such question.
    """

    uses: Reply
    pages: tuple[Reply, ...]
    library: tuple[Reply, ...]
    sources_before: str
    sources_after: str


@dataclass(frozen=True, slots=True)
class Judgement:
    verdict: Verdict
    detail: tuple[str, ...] = ()
    # The rows of the answer, also when they are wrong. Empty when no complete set of rows could be read.
    sites: tuple[Site, ...] = ()


@dataclass(frozen=True, slots=True)
class ListedUse:
    """One row of `kast uses`, which gives no column."""

    file: str
    line: int
    context: Context


@dataclass(frozen=True, slots=True)
class Uses:
    rows: Counter[ListedUse]
    counts: Mapping[Category, int]


@dataclass(frozen=True, slots=True)
class Row:
    site: Site
    context: Context


@dataclass(frozen=True, slots=True)
class Moment:
    """The Host, its content version and the view that one page read."""

    host: str
    epoch: int
    content_view: str


@dataclass(frozen=True, slots=True)
class Page:
    start: int
    end: int
    total: int
    final: bool
    # The entries of supporting evidence that the page holds in full, and the number that the answer has.
    evidence: tuple[int, int]
    evidence_total: int
    root: str
    moment: Moment
    scopes: tuple[Mapping[str, object], ...]
    # Whether an observation of the page says that the search reached its end.
    exhausted: bool
    rows: tuple[Row, ...]


@dataclass(frozen=True, slots=True)
class Audit:
    pages: tuple[Page, ...]

    @property
    def rows(self) -> tuple[Row, ...]:
        return tuple(row for page in self.pages for row in page.rows)


# The scope that both questions must have: the whole workspace, production and test sources, no filter.
WHOLE_SCOPE: Mapping[str, object] = {
    "scope": {"type": "WORKSPACE"},
    "source_policy": "PRODUCTION_AND_TEST",
    "generated_sources": "EXCLUDE",
    "libraries": "EXCLUDE",
    "source_sets": {"kind": "ALL"},
    "directory": None,
    "package_name": None,
    "declaration_kinds": [],
}


def member[E: StrEnum](kind: type[E], value: str, location: str) -> E:
    try:
        return kind(value)
    except ValueError as error:
        raise ContractError(f"{location}: {value!r} is not one of {[item.value for item in kind]}") from error


def category(context: Context, usage: Usage) -> Category:
    """A documentation link has the context CODE, so only its usage separates it from a use."""
    match usage:
        case Usage.DOCUMENTATION:
            return Category.LINK
        case Usage.CALL | Usage.FUNCTION_VALUE | Usage.MENTION:
            pass
        case _:
            assert_never(usage)
    match context:
        case Context.IMPORT | Context.ALIASED_IMPORT:
            return Category.IMPORT
        case Context.TYPE | Context.CODE | Context.COMPANION | Context.FILE_ANNOTATION:
            return Category.USE
        case Context.CALLABLE_REFERENCE:
            return Category.CALLABLE_REFERENCE
        case Context.LABEL:
            return Category.LABEL
        case _:
            assert_never(context)


def position(source: str, offset: int, location: str) -> tuple[int, int]:
    """Line and column of a UTF-16 offset, as Kast counts them."""
    units = source.encode("utf-16-le")
    if offset * 2 >= len(units):
        raise ContractError(f"{location}: offset {offset} is after the end of the file")
    before = units[: offset * 2].decode("utf-16-le")
    line_start = before.rfind("\n") + 1
    return before.count("\n") + 1, len(before[line_start:].encode("utf-16-le")) // 2 + 1


def refusal(reply: Reply, location: str) -> Judgement | None:
    """The verdict that the exit code and the outer type of a reply already give."""
    if reply.exit == COMPLETE_EXIT:
        return None
    if reply.exit != PARTIAL_EXIT:
        return Judgement(Verdict.REJECTED, (f"{location}: exit {reply.exit}", reply.stdout[:600]))
    return Judgement(Verdict.PARTIAL, (f"{location}: exit {reply.exit}", reply.stdout[:600]))


def read_uses(reply: Reply) -> Uses | Judgement:
    refused = refusal(reply, "uses")
    if refused is not None:
        return refused
    root = as_object(decode(reply.stdout, "uses"), "uses")
    completeness = as_object(field(root, "completeness", "uses"), "uses.completeness")
    gaps = as_list(field(completeness, "gaps", "uses.completeness"), "uses.completeness.gaps")
    state = text(completeness, "state", "uses.completeness")
    lost = natural(completeness, "failures", "uses.completeness") + natural(completeness, "omissions", "uses.completeness")
    if state != "COMPLETE" or gaps or lost:
        return Judgement(Verdict.PARTIAL, (f"uses: state {state}, gaps {gaps}, failures and omissions {lost}",))
    rows: Counter[ListedUse] = Counter()
    for index, value in enumerate(as_list(field(root, "uses", "uses"), "uses.uses")):
        location = f"uses.uses[{index}]"
        row = as_object(value, location)
        context = member(Context, text(row, "context", location), location)
        rows[ListedUse(text(row, "file", location), positive(row, "line", location), context)] += 1
    counts = {
        Category.USE: rows.total(),
        Category.IMPORT: natural(root, "import_lines", "uses"),
        Category.LINK: natural(root, "documentation_links", "uses"),
        Category.CALLABLE_REFERENCE: natural(root, "callable_references", "uses"),
        Category.LABEL: natural(root, "labels", "uses"),
    }
    total = natural(completeness, "total", "uses.completeness")
    if sum(counts.values()) != total:
        return Judgement(Verdict.TRUNCATED, (f"uses: the reply accounts for {sum(counts.values())} of {total} rows",))
    return Uses(rows, counts)


def read_row(value: object, read: Callable[[str], str], location: str) -> Row:
    item = as_object(field(as_object(value, location), "occurrence", location), location)
    place = as_object(field(item, "occurrence", location), location)
    file = text(place, "file", location)
    start = natural(as_object(field(place, "range", location), location), "start_inclusive", location)
    line, column = position(read(file), start, location)
    context = member(Context, text(item, "context", location), location)
    usage = member(Usage, text(item, "usage", location), location)
    return Row(Site(file, line, column, category(context, usage)), context)


def read_page(reply: Reply, target: Target | LibraryFunction, read: Callable[[str], str], location: str) -> Page | Judgement:
    refused = refusal(reply, location)
    if refused is not None:
        return refused
    root = as_object(decode(reply.stdout, location), location)
    body = as_object(field(root, "document", location), location)
    summary = as_object(field(body, "original_evidence_summary", location), location)
    lost = natural(summary, "failure_count", location) + natural(summary, "omission_count", location)
    states = (text(root, "type", location), text(body, "status", location))
    exhaustive = field(as_object(field(body, "coverage", location), location), "exhaustive", location)
    if states != ("COMPLETE", "COMPLETE") or lost or exhaustive is not True:
        return Judgement(Verdict.PARTIAL, (f"{location}: {states}, failures and omissions {lost}, exhaustive {exhaustive}",))
    named = [name for name in ("failures", "omissions") if as_list(field(body, name, location), location)]
    if named:
        return Judgement(Verdict.PARTIAL, (f"{location}: the page lists {named}, although its summary counts none",))
    items = as_list(field(body, "items", location), location)
    # The identity check comes before the rows: a row of another target would be a wrong question, not a wrong answer.
    for index, item in enumerate(items):
        found = as_object(field(as_object(field(as_object(item, location), "occurrence", location), location), "target", location), location)
        identity = text(found, "qualified_identity", f"{location}.items[{index}]")
        if not target.owns(identity, text(found, "file", location)):
            return Judgement(Verdict.WRONG_SCOPE, (f"{location}: a row belongs to {identity}",))
    # An answer that fits in one reply has no row window.
    window: Mapping[str, object] = (
        as_object(body["row_window"], location)
        if "row_window" in body
        else {"type": "FINAL", "start": 0, "end": len(items), "total": accumulated(body, location)}
    )
    start, end = natural(window, "start", location), natural(window, "end", location)
    final = text(window, "type", location) == "FINAL" and "next_cursor" not in body
    first, following, evidence_total = evidence_window(body, location)
    if end - start != len(items):
        return Judgement(Verdict.TRUNCATED, (f"{location}: rows {start} to {end}, but the page holds {len(items)}",))
    live = as_object(field(body, "live", location), location)
    observations = [as_object(value, location) for value in as_list(field(body, "relation_observations", location), location)]
    if any(as_list(field(value, "scope_exclusions", location), location) for value in observations):
        return Judgement(Verdict.PARTIAL, (f"{location}: the search left out a part of its scope",))
    return Page(
        start,
        end,
        natural(window, "total", location),
        final,
        (first, following),
        evidence_total,
        text(live, "root", location),
        Moment(text(live, "host", location), natural(live, "epoch", location), text(live, "content_view", location)),
        tuple(as_object(field(value, "effective_domain", location), location) for value in observations),
        any(text(as_object(field(value, "coverage", location), location), "type", location) == "EXHAUSTED" for value in observations),
        tuple(read_row(item, read, f"{location}.items[{index}]") for index, item in enumerate(items)),
    )


def evidence_window(body: Mapping[str, object], location: str) -> tuple[int, int, int]:
    """The first entry, the end and the total. A page that defers the detail of an entry holds no entry in full."""
    window = as_object(field(body, "evidence_window", location), location)
    start, end = natural(window, "start", location), natural(window, "end", location)
    return start, start if body.get("deferred_evidence") else end, natural(window, "total", location)


def presented(windows: Iterable[tuple[int, int]]) -> int:
    """How many entries of evidence the pages hold without a gap, from the first one.

    Rows and evidence share the size limit of a page, so the last page of rows can hold only a part of the evidence.
    """
    position = 0
    for start, end in sorted(windows):
        if start > position:
            return position
        position = max(position, end)
    return position


def accumulated(body: Mapping[str, object], location: str) -> int:
    return natural(as_object(field(body, "invocation", location), location), "accumulated_row_count", location)


def read_audit(replies: Sequence[Reply], target: Target | LibraryFunction, read: Callable[[str], str]) -> Audit | Judgement:
    pages: list[Page] = []
    for index, reply in enumerate(replies):
        page = read_page(reply, target, read, f"page {index + 1}")
        if isinstance(page, Judgement):
            return page
        expected = pages[-1].end if pages else 0
        if page.start != expected:
            return Judgement(Verdict.TRUNCATED, (f"page {index + 1} starts at row {page.start}, not at {expected}",))
        pages.append(page)
    if not pages:
        return Judgement(Verdict.TRUNCATED, ("no page of the audit query was saved",))
    last = pages[-1]
    if not last.final or last.end != last.total or any(page.total != last.total for page in pages):
        return Judgement(Verdict.TRUNCATED, (f"the pages end at row {last.end} of {last.total}, final: {last.final}",))
    held = presented(page.evidence for page in pages)
    if any(page.evidence_total != held for page in pages):
        return Judgement(Verdict.TRUNCATED, (f"the pages hold {held} of {last.evidence_total} entries of evidence",))
    if any(page.scopes for page in pages) and not any(page.exhausted for page in pages):
        return Judgement(Verdict.PARTIAL, ("no page says that the search of the references reached its end",))
    return Audit(tuple(pages))


def scope_problem(audit: Audit) -> str | None:
    scopes = [scope for page in audit.pages for scope in page.scopes]
    if not scopes:
        return "no page names the scope of its search"
    return next((f"the search covered {json.dumps(scope, sort_keys=True)}" for scope in scopes if scope != WHOLE_SCOPE), None)


def disagreement(uses: Uses, audit: Audit) -> str | None:
    """`kast uses` and the audit answer one question, so they must hold the same rows."""
    counts = Counter(row.site.category for row in audit.rows)
    different = [f"{item.value}: uses {uses.counts[item]}, audit {counts[item]}" for item in Category if uses.counts[item] != counts[item]]
    if different:
        return "; ".join(different)
    listed = Counter(ListedUse(row.site.file, row.site.line, row.context) for row in audit.rows if row.site.category is Category.USE)
    if listed != uses.rows:
        return f"only in uses: {sorted(map(str, uses.rows - listed))[:5]}; only in the audit: {sorted(map(str, listed - uses.rows))[:5]}"
    return None


def without(observed: Counter[Site], gaps: frozenset[Site]) -> Counter[Site]:
    """One occurrence of each known gap does not count. A second one is a duplicate row, and does."""
    return observed - Counter(gaps)


def misplaced(audit: Audit, root: str, evidence: Evidence, sites: tuple[Site, ...]) -> Judgement | None:
    """The verdict when the pages answer for another scope, another checkout or more than one moment."""
    scope = scope_problem(audit)
    if scope is not None:
        return Judgement(Verdict.WRONG_SCOPE, (scope,), sites)
    roots = {page.root for page in audit.pages}
    if roots != {root}:
        return Judgement(Verdict.WRONG_ROOT, (f"the answer names {sorted(roots)}, the checkout is {root}",), sites)
    moments = {page.moment for page in audit.pages}
    if len(moments) != 1 or evidence.sources_before != evidence.sources_after:
        return Judgement(Verdict.MOVED_DURING_READ, tuple(sorted(map(str, moments))), sites)
    return None


def differences(required: Counter[Site], answered: Counter[Site]) -> tuple[str, ...]:
    absent, extra = sorted((required - answered).elements()), sorted((answered - required).elements())
    return (
        *(f"absent: {' '.join(map(str, site.encode()))}" for site in absent),
        *(f"extra: {' '.join(map(str, site.encode()))}" for site in extra),
    )


def judge_library(evidence: Evidence, root: str, key: Key, read: Callable[[str], str]) -> Judgement:
    """The first problem of the question about a library function. Its rows are never rows of the target."""
    match key.library:
        case NoLibraryCalls():
            return Judgement(Verdict.MATCHED)
        case LibraryCalls(function, required):
            name = f"{function.package}.{function.name}"
        case _:
            assert_never(key.library)
    try:
        audit = read_audit(evidence.library, function, read)
    except ContractError as error:
        return Judgement(Verdict.UNREADABLE, (f"{name}: {error}",))
    if isinstance(audit, Judgement):
        return Judgement(audit.verdict, tuple(f"{name}: {row}" for row in audit.detail))
    placed = misplaced(audit, root, evidence, ())
    if placed is not None:
        return Judgement(placed.verdict, tuple(f"{name}: {row}" for row in placed.detail))
    different = differences(Counter(required), Counter(row.site for row in audit.rows))
    return Judgement(Verdict.MISMATCH if different else Verdict.MATCHED, tuple(f"{name}: {row}" for row in different))


def judge(
    evidence: Evidence, target: Target, root: str, key: Key, other_keys: Sequence[Key], read: Callable[[str], str]
) -> Judgement:
    """`read` gives the text of one source file of the revision that `key` describes."""
    try:
        uses = read_uses(evidence.uses)
        if isinstance(uses, Judgement):
            return uses
        audit = read_audit(evidence.pages, target, read)
    except ContractError as error:
        return Judgement(Verdict.UNREADABLE, (str(error),))
    if isinstance(audit, Judgement):
        return audit
    rows = [row.site for row in audit.rows]
    sites = tuple(sorted(rows))
    placed = misplaced(audit, root, evidence, sites)
    if placed is not None:
        return placed
    observed = Counter(rows)
    for other in other_keys:
        if other.sites != key.sites and without(observed, other.known_gaps) == other.required:
            return Judgement(Verdict.STALE, (f"the rows are those of revision {other.revision}, not of {key.revision}",), sites)
    if key.known_use not in observed:
        return Judgement(Verdict.KNOWN_USE_MISSING, (" ".join(map(str, key.known_use.encode())),), sites)
    split = disagreement(uses, audit)
    if split is not None:
        return Judgement(Verdict.MISMATCH, (split,), sites)
    different = differences(key.required, without(observed, key.known_gaps))
    if different:
        return Judgement(Verdict.MISMATCH, different, sites)
    library = judge_library(evidence, root, key, read)
    return Judgement(library.verdict, library.detail, sites)


def decode_sites(value: object, location: str) -> frozenset[Site]:
    rows = [Site.decode(item, f"{location}[{index}]") for index, item in enumerate(as_list(value, location))]
    if not rows or rows != sorted(set(rows)):
        raise ContractError(f"{location}: one or more rows are required, sorted and different")
    return frozenset(rows)


def library_function(fields: Mapping[str, object], location: str) -> LibraryFunction:
    return LibraryFunction(text(fields, "package", location), text(fields, "name", location))


def decode_library(value: object, location: str) -> LibraryCalls | NoLibraryCalls:
    kind = text(as_object(value, location), "type", location)
    match kind:
        case "NONE":
            closed_object(value, frozenset({"type"}), location)
            return NoLibraryCalls()
        case "CALLS":
            fields = closed_object(value, frozenset({"type", "package", "name", "sites"}), location)
            return LibraryCalls(library_function(fields, location), decode_sites(fields["sites"], f"{location}.sites"))
        case _:
            raise ContractError(f"{location}.type: {kind!r} is not NONE or CALLS")


class OriginDocument(TypedDict):
    """How many rows of a key each source gave."""

    compiler: int
    text: int
    reviewed: int


class NoLibraryCallsDocument(TypedDict):
    type: Literal["NONE"]


class LibraryCallsDocument(TypedDict):
    type: Literal["CALLS"]
    package: str
    name: str
    sites: Sequence[SiteRow]


class KeyDocument(TypedDict):
    """The file `key-REVISION.json`. `decode_key` reads it."""

    kind: Literal["kast.first-answer.key.v2"]
    revision: str
    origin: OriginDocument
    knownUse: SiteRow
    knownGaps: Sequence[SiteRow]
    sites: Sequence[SiteRow]
    libraryCalls: NoLibraryCallsDocument | LibraryCallsDocument


class ReplyDocument(TypedDict):
    exit: int
    stdout: str


class EvidenceDocument(TypedDict):
    """The file `evidence.json`. `decode_evidence` reads it."""

    kind: Literal["kast.first-answer.evidence.v2"]
    sourcesBefore: str
    sourcesAfter: str
    uses: ReplyDocument
    pages: Sequence[ReplyDocument]
    library: Sequence[ReplyDocument]


def rows_of(sites: Iterable[Site]) -> Sequence[SiteRow]:
    return [site.encode() for site in sorted(sites)]


def library_document(library: LibraryCalls | NoLibraryCalls) -> NoLibraryCallsDocument | LibraryCallsDocument:
    match library:
        case NoLibraryCalls():
            return {"type": "NONE"}
        case LibraryCalls(function, sites):
            return {"type": "CALLS", "package": function.package, "name": function.name, "sites": rows_of(sites)}
        case _:
            assert_never(library)


def encode_key(key: Key, origin: OriginDocument) -> str:
    document: KeyDocument = {
        "kind": KEY_KIND, "revision": key.revision, "origin": origin, "knownUse": key.known_use.encode(), "knownGaps": rows_of(key.known_gaps),
        "sites": rows_of(key.sites), "libraryCalls": library_document(key.library),
    }
    return layout(document) + "\n"


def layout(value: object, indent: str = "") -> str:
    """JSON in which each list or object of plain values has one line, so that a change of one site changes one line."""
    deeper = f"{indent}  "
    if isinstance(value, dict):
        fields = as_object(cast(object, value), "layout")
        opened, inner, closed, members = "{", [f"{json.dumps(name)}: {layout(item, deeper)}" for name, item in fields.items()], "}", list(fields.values())
    elif isinstance(value, (list, tuple)):
        members = list(cast(Sequence[object], value))
        opened, inner, closed = "[", [layout(item, deeper) for item in members], "]"
    else:
        return json.dumps(value)
    if not any(isinstance(item, (dict, list, tuple)) for item in members):
        return json.dumps(value)
    return f"{opened}\n{deeper}" + f",\n{deeper}".join(inner) + f"\n{indent}{closed}"


def decode_key(body: str, location: str) -> Key:
    root = closed_object(
        decode(body, location), frozenset({"kind", "revision", "origin", "knownUse", "knownGaps", "sites", "libraryCalls"}), location
    )
    if text(root, "kind", location) != KEY_KIND:
        raise ContractError(f"{location}.kind: {KEY_KIND} is required")
    origin = closed_object(root["origin"], frozenset({"compiler", "text", "reviewed"}), f"{location}.origin")
    for source in origin:
        natural(origin, source, f"{location}.origin")
    sites = decode_sites(root["sites"], f"{location}.sites")
    library = decode_library(root["libraryCalls"], f"{location}.libraryCalls")
    gaps = frozenset(Site.decode(value, f"{location}.knownGaps") for value in as_list(root["knownGaps"], location))
    return Key(text(root, "revision", location), Site.decode(root["knownUse"], f"{location}.knownUse"), sites, library, gaps)


def encode_evidence(evidence: Evidence) -> str:
    def reply(value: Reply) -> ReplyDocument:
        return {"exit": value.exit, "stdout": value.stdout}

    body: EvidenceDocument = {
        "kind": EVIDENCE_KIND,
        "sourcesBefore": evidence.sources_before,
        "sourcesAfter": evidence.sources_after,
        "uses": reply(evidence.uses),
        "pages": [reply(page) for page in evidence.pages],
        "library": [reply(page) for page in evidence.library],
    }
    return json.dumps(body, indent=1) + "\n"


def decode_evidence(body: str, location: str) -> Evidence:
    def reply(value: object, where: str) -> Reply:
        fields = closed_object(value, frozenset({"exit", "stdout"}), where)
        stdout = fields["stdout"]
        if not isinstance(stdout, str):
            raise ContractError(f"{where}.stdout: a string is required")
        code = fields["exit"]
        # A command that a signal ended has a negative exit code.
        if not isinstance(code, int) or isinstance(code, bool):
            raise ContractError(f"{where}.exit: an integer is required")
        return Reply(code, stdout)

    keys = frozenset({"kind", "sourcesBefore", "sourcesAfter", "uses", "pages", "library"})
    root = closed_object(decode(body, location), keys, location)
    if text(root, "kind", location) != EVIDENCE_KIND:
        raise ContractError(f"{location}.kind: {EVIDENCE_KIND} is required")
    pages, library = (
        tuple(reply(value, f"{location}.{name}[{index}]") for index, value in enumerate(as_list(root[name], location))) for name in ("pages", "library")
    )
    return Evidence(
        reply(root["uses"], f"{location}.uses"), pages, library, text(root, "sourcesBefore", location), text(root, "sourcesAfter", location)
    )
