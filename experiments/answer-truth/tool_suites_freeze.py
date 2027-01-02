"""Make the frozen cases of `tool_suites.py` from compiled code and compiler output. Nothing here reads a Kast answer.

| Suite | Where the expected answer comes from |
| --- | --- |
| type-facts | The descriptor of each compiled method, and the written type of a member without code |
| library-uses | The calls in the bytecode, placed by the line tables and the Kotlin source maps |
| untested-functions | The warnings of one compile that marks every function (`batch_oracle.py`) |
| rule-baseline | The same warnings, and the changes that this program makes to a baseline |
| call-replacement | The forms of `replacement_workspace.py`, which `verify` there checks with the compiler |

A baseline names the function around each call by a Kast declaration key, so Kast prints the unchanged baselines that both
arms read. `check_baseline` compares each entry with the compiler's uses before a case can hold it.

Usage:
  python tool_suites_freeze.py rules --out DIR
  python tool_suites_freeze.py freeze --http4k DIR --http4k-batch BATCH.json --konsist DIR --konsist-batch BATCH.json --baselines DIR

`freeze` needs the class files of all main sources of http4k below `core` and `connect`.

`rules` writes the rule files of the rule-baseline cases. Print a baseline for each with
`kast rule baseline RULE.json --json > RULE.baseline.json` in the checkout, in the same directory as the rule.
"""

from __future__ import annotations

import argparse
import json
import random
import re
import subprocess
from collections import Counter, defaultdict
from collections.abc import Iterable, Mapping, Sequence
from collections.abc import Set as AbstractSet
from dataclasses import dataclass
from pathlib import Path

import answer_truth as truth
import batch_oracle
import closure_oracle
import compiler_oracle as oracle
import replacement_workspace as replacement
from answer_truth import JvmMethod
from tool_suites import Case, Suite, Workspace, freeze

SEED = 20261229
REPOSITORY = "https://github.com/http4k/http4k"
REVISION = "3200e87303028fd098792f49eca11711aa678037"
MODULE = "core/core"
KONSIST_REPOSITORY = "https://github.com/LemonAppDev/konsist"
KONSIST_REVISION = "d292a43d7bc25b6558a692bd4bf8a8b2e4042cda"
KONSIST_MODULE = "lib"
MAIN = f"{MODULE}/src/main/kotlin/org/http4k"
Files = Mapping[str, Sequence[str]]


def read_files(checkout: Path) -> dict[str, list[str]]:
    """The Kotlin and Java sources that Git tracks, by path."""
    tracked = subprocess.run(["git", "ls-files", "*.kt", "*.java"], cwd=checkout, capture_output=True, text=True, check=True).stdout
    return {path: (checkout / path).read_text(encoding="utf-8").split("\n") for path in tracked.splitlines() if "/src/" in path}


# type-facts


@dataclass(frozen=True)
class TypeQuestion:
    id: str
    scope: str
    # The label of each list and the qualified name of its class.
    types: Mapping[str, str]


TYPE_QUESTIONS = (
    TypeQuestion("core-messages", "core", {
        "request": "org.http4k.core.Request", "response": "org.http4k.core.Response", "message": "org.http4k.core.HttpMessage"}),
    TypeQuestion("core-lens-specs", "core", {
        "lens_spec": "org.http4k.lens.BiDiLensSpec", "body_spec": "org.http4k.lens.BiDiBodyLensSpec",
        "path_spec": "org.http4k.lens.BiDiPathLensSpec"}),
    TypeQuestion("core-routing", "core", {
        "handler": "org.http4k.routing.RoutingHttpHandler", "router": "org.http4k.routing.Router",
        "matcher": "org.http4k.routing.RouteMatcher"}),
    TypeQuestion("core-filters", "core", {"filter": "org.http4k.core.Filter", "server": "org.http4k.server.Http4kServer"}),
    TypeQuestion("connect-messages", "connect", {"request": "org.http4k.core.Request", "response": "org.http4k.core.Response"}),
    TypeQuestion("connect-amazon", "connect", {
        "uri": "org.http4k.core.Uri", "credentials": "org.http4k.connect.amazon.CredentialsProvider",
        "expression": "org.http4k.connect.amazon.dynamodb.mapper.FilterExpression"}),
)


def descriptor(qualified: str) -> str:
    return "L" + qualified.replace(".", "/") + ";"


class Undecided(Exception):
    """A function whose return type neither the bytecode nor the source states, so no case can include it."""


@dataclass(frozen=True)
class Header:
    file: str
    line: int
    name: str

    @property
    def site(self) -> str:
        return f"{self.file}:{self.line}"


_OBJECT_EXPRESSION = re.compile(r"(?<!companion )\bobject\s*(?::|\{)")
_FUNCTION = re.compile(r"\bfun\b")


def _ancestors(lines: Sequence[str], line: int) -> list[str]:
    """The lines above that hold this one, innermost first, by their indentation."""
    found, indent = [], len(lines[line - 1]) - len(lines[line - 1].lstrip())
    for text in reversed(lines[: line - 1]):
        depth, start = len(text) - len(text.lstrip()), text.lstrip()
        if not start or depth >= indent:
            continue
        if start.startswith(")") and _OBJECT_EXPRESSION.search(text):
            # `): Handler = object : Handler {`: the header above it has the same indentation, and it holds the line too.
            found.append(text)
        elif not start.startswith((")", "*", "//", "}")):
            found.append(text)
            indent = depth
    return found


def is_local(lines: Sequence[str], header: int) -> bool:
    """Whether the body of a function holds the declaration directly. A member of a type inside that body is not local."""
    for text in _ancestors(lines, header):
        if _TYPE_HEADER.match(text) or _COMPANION.match(text) or _OBJECT_EXPRESSION.search(text):
            return False
        if _FUNCTION.search(text):
            return True
    return False


def _opens_function(text: str) -> bool:
    return _FUNCTION.search(text) is not None and _TYPE_HEADER.match(text) is None


def in_unnamed_type(lines: Sequence[str], header: int) -> bool:
    """Whether an object expression or a local class holds the declaration, so that its JVM class has no source name."""
    above = _ancestors(lines, header)
    for number, text in enumerate(above):
        if _OBJECT_EXPRESSION.search(text):
            return True
        if _TYPE_HEADER.match(text) or _COMPANION.match(text):
            return any(_OBJECT_EXPRESSION.search(outer) or _opens_function(outer) for outer in above[number + 1 :])
    return False


# `fun ((Request) -> Boolean).asRouter(`: a receiver that is a function type, which the pattern of `batch_oracle` leaves out.
_ON_FUNCTION_TYPE = re.compile(r"\bfun\s+\(.*\)\.(?P<name>\w+)\s*\(")


def all_headers(files: Files) -> list[Header]:
    """Each function of the main sources, also a local one."""
    found = []
    for file, lines in files.items():
        if "/src/main/" not in file or not file.endswith(".kt"):
            continue
        for number, text in enumerate(lines, 1):
            declared = batch_oracle._DECLARED.search(text) or _ON_FUNCTION_TYPE.search(text)
            if declared and not text.lstrip().startswith(("*", "//", "/*")):
                found.append(Header(file, number, declared["name"].strip("`")))
    return found


def headers(files: Files) -> list[Header]:
    """Each function of the main sources that is not local."""
    return [header for header in all_headers(files) if not is_local(files[header.file], header.line)]


def _after_parameters(lines: Sequence[str], header: Header) -> str:
    """The text that follows the parameter list of the function."""
    text = " ".join(lines[header.line - 1 : header.line + 11])
    depth, start = 0, text.index("(", text.index(header.name, text.index("fun ")))
    for index in range(start, len(text)):
        depth += {"(": 1, ")": -1}.get(text[index], 0)
        if depth == 0:
            return text[index + 1 :].lstrip()
    raise Undecided(header.site)


def _written_type(lines: Sequence[str], header: Header) -> str | None:
    """The return type that the header writes, without its arguments and its null mark. None when it writes none."""
    written = re.match(r":\s*([\w.]+)", _after_parameters(lines, header))
    return written[1] if written else None


_IMPORT = re.compile(r"^import\s+([\w.]+)(?:\s+as\s+(\w+))?\s*$")


def _qualified(lines: Sequence[str], simple: str) -> str | None:
    """The class that an import gives a simple name. None when no import names it."""
    for text in lines:
        found = _IMPORT.match(text)
        if found and (found[2] or found[1].rpartition(".")[2]) == simple:
            return found[1]
    return None


def _package(lines: Sequence[str]) -> str:
    return next(found[1] for text in lines if (found := _PACKAGE.match(text)))


def _has_expression_body(lines: Sequence[str], header: Header) -> bool:
    return _after_parameters(lines, header).startswith("=")


# A lambda that suspends has a class of its own, with a method `invoke` that no source declares.
_LAMBDA = "kotlin/coroutines/jvm/internal/SuspendLambda"
# The compiler adds the name of the module to the JVM name of an internal member.
_INTERNAL = re.compile(r"\$\w*http4k_\w+$")


@dataclass(frozen=True)
class Written:
    """A return type that only the source gives. `qualified` is the class that an import names, or the one of this package."""

    qualified: str


@dataclass(frozen=True)
class Compiled:
    """The JVM descriptor of the type, or `T` for a type parameter."""

    descriptor: str


@dataclass(frozen=True)
class Unknown:
    """Neither the bytecode nor the source gives the type. A person must read the function before a case can cover it."""


ReturnType = Written | Compiled | Unknown


# `outer$local` is the JVM method of a local function. After any other `$` stands a part that the compiler made.
_LOCAL = re.compile(r".+\$(?P<name>[A-Za-z]\w*)")
_MADE = frozenset({"default", "suspendImpl"})


@dataclass(frozen=True)
class SourceName:
    """What the class files tell about the declaration of a method."""

    file: str
    name: str
    in_unnamed_type: bool
    is_local: bool


def source_name(file: str, owner: closure_oracle.ClassType, method: closure_oracle.ClassMethod, renamed: Mapping[str, str]) -> SourceName | None:
    """None for a method that the compiler made, such as a lambda or a default."""
    plain = _INTERNAL.sub("", method.name)
    if "$" not in plain:
        return SourceName(file, renamed.get(plain, plain).split("-")[0], owner.unnamed, False)
    local = _LOCAL.fullmatch(plain)
    if "$lambda" in plain or local is None or local["name"] in _MADE:
        return None
    return SourceName(file, local["name"], owner.unnamed, True)


def return_types(program: closure_oracle.Program, files: Files) -> dict[Header, ReturnType]:
    """The return type of each function: the compiled descriptor for a function with code, or else the written type."""
    known = all_headers(files)
    lines_of: dict[SourceName, set[int]] = defaultdict(set)
    for h in known:
        lines_of[SourceName(h.file, h.name, in_unnamed_type(files[h.file], h.line), is_local(files[h.file], h.line))].add(h.line)
    found: dict[Header, set[str]] = defaultdict(set)
    for name in program.main:
        owner, file = program.types[name], program.paths.get(name)
        if file is None or name.endswith("$DefaultImpls") or _LAMBDA in owner.parents:
            continue
        renamed = closure_oracle.jvm_names("\n".join(files[file]))
        for method in owner.methods:
            if method.flags & closure_oracle.ACC_BRIDGE or method.first_line is None:
                continue
            source = source_name(file, owner, method, renamed)
            if source is None:
                continue
            # The nearest declaration at or above the first line of its code.
            line = max((n for n in lines_of[source] if n <= method.first_line), default=None)
            if line is not None:
                found[Header(file, line, source.name)].add("T" if method.returns_type_parameter else method.descriptor.rpartition(")")[2])
    return {header: _return_type(files[header.file], header, found[header]) for header in known}


def _return_type(lines: Sequence[str], header: Header, compiled: AbstractSet[str]) -> ReturnType:
    if len(compiled) == 1:
        return Compiled(next(iter(compiled)))
    try:
        written, expression = _written_type(lines, header), _has_expression_body(lines, header)
    except Undecided:
        return Unknown()
    if written is not None:
        return Written(written if "." in written else _qualified(lines, written) or f"{_package(lines)}.{written}")
    if compiled or expression:
        return Unknown()
    return Compiled("V")


def returns(actual: ReturnType, qualified: str) -> bool:
    match actual:
        case Compiled(found):
            return found == descriptor(qualified)
        case Written(found):
            return found == qualified
        case Unknown():
            return False


def type_cases(program: closure_oracle.Program, files: Files) -> list[Case]:
    types = return_types(program, files)
    cases = []
    for question in TYPE_QUESTIONS:
        inside = {h: t for h, t in types.items() if h.file.startswith(f"{question.scope}/")}
        unread = [h.site for h, t in inside.items() if isinstance(t, Unknown) and h.site not in READ_BY_A_PERSON]
        if unread:
            raise SystemExit(f"UNKNOWN_RETURN_TYPE: read {unread} and add each one to READ_BY_A_PERSON")
        rows = "\n".join(f"- `{label}`: `{qualified}`" for label, qualified in question.types.items())
        cases.append(
            Case(
                f"type-facts-{question.id}", Suite.TYPE_FACTS, Workspace.HTTP4K,
                "We will replace the classes below and must review each function that returns one of them.\n"
                f"List every function in the main source sets below {question.scope} whose return type is exactly one of the classes.\n{rows}\n"
                "Include a function that does not write its return type: use the type that the Kotlin compiler infers. A nullable "
                "type and any type arguments count. A subtype, a supertype, or a type that only contains the class does not count. "
                "Include members, also of object expressions, extensions, overrides, local functions, and functions without a body. "
                "Leave out properties, constructors, Java code, and functions that the compiler generates. A type parameter is not its bound.\n"
                "Each list holds the `path:line` of the `fun` keyword of each function that returns its class.",
                {},
                {label: frozenset(h.site for h, t in inside.items() if returns(t, qualified)) for label, qualified in question.types.items()},
            )
        )
    return cases


# Functions that the rules above do not decide. Someone read each one, and none returns a class of a question.
READ_BY_A_PERSON = frozenset({
    "core/server/jetty11/src/main/kotlin/org/http4k/server/Http4kWebSocketFrameHandler.kt:64",  # Unit
    "core/testing/chaos/src/main/kotlin/org/http4k/chaos/ChaosTriggers.kt:68",  # Boolean
    # A byte array or a string, in an object expression.
    *(f"core/testing/servirtium/src/main/kotlin/org/http4k/traffic/extensions.kt:{line}" for line in (75, 82, 88, 90, 94)),
})


# library-uses


@dataclass(frozen=True)
class LibraryFunction:
    label: str
    description: str
    owner: str
    name: str
    descriptor: str
    # What a line must hold to be a call in the source. The compiler can also put inlined library code on a line.
    spelling: str


@dataclass(frozen=True)
class LibraryQuestion:
    id: str
    functions: tuple[LibraryFunction, ...]


def _spelled(name: str) -> str:
    """A call in the source by the name of the function. `x::name` is a reference, also when the compiler makes a call of it."""
    return rf"(?<!::)\b{name}\b"


def _kotlin(label: str, description: str, facade: str, name: str, descriptor: str) -> LibraryFunction:
    package = "text" if facade == "StringsKt" else "sequences" if facade == "SequencesKt" else "collections"
    return LibraryFunction(label, f"`kotlin.{package}.{name}`, the overload {description}", f"kotlin/{package}/{facade}", name, descriptor,
                           _spelled(name))


_LIST = "Ljava/util/List;"
_SEQUENCE = "Lkotlin/sequences/Sequence;"
_ANY = "Ljava/lang/Object;"
_MAP = "Ljava/util/Map;"
LIBRARY_SCOPE = ("core", "connect")
LIBRARY_QUESTIONS = (
    LibraryQuestion("to-list", (
        _kotlin("array", "`Array<out T>.toList(): List<T>`", "ArraysKt", "toList", f"([{_ANY}){_LIST}"),
        _kotlin("iterable", "`Iterable<T>.toList(): List<T>`", "CollectionsKt", "toList", f"(Ljava/lang/Iterable;){_LIST}"),
        _kotlin("map", "`Map<out K, V>.toList(): List<Pair<K, V>>`", "MapsKt", "toList", f"({_MAP}){_LIST}"),
        _kotlin("sequence", "`Sequence<T>.toList(): List<T>`", "SequencesKt", "toList", f"({_SEQUENCE}){_LIST}"),
    )),
    LibraryQuestion("first", (
        _kotlin("list", "`List<T>.first(): T`", "CollectionsKt", "first", f"({_LIST}){_ANY}"),
        _kotlin("iterable", "`Iterable<T>.first(): T`", "CollectionsKt", "first", f"(Ljava/lang/Iterable;){_ANY}"),
        _kotlin("sequence", "`Sequence<T>.first(): T`", "SequencesKt", "first", f"({_SEQUENCE}){_ANY}"),
    )),
    LibraryQuestion("sequences", (
        _kotlin("map", "`Sequence<T>.map(transform: (T) -> R): Sequence<R>`", "SequencesKt", "map",
                f"({_SEQUENCE}Lkotlin/jvm/functions/Function1;){_SEQUENCE}"),
        _kotlin("filter", "`Sequence<T>.filter(predicate: (T) -> Boolean): Sequence<T>`", "SequencesKt", "filter",
                f"({_SEQUENCE}Lkotlin/jvm/functions/Function1;){_SEQUENCE}"),
        _kotlin("as_sequence", "`Iterable<T>.asSequence(): Sequence<T>`", "CollectionsKt", "asSequence", f"(Ljava/lang/Iterable;){_SEQUENCE}"),
    )),
    LibraryQuestion("maps", (
        _kotlin("from_iterable", "`Iterable<Pair<K, V>>.toMap(): Map<K, V>`", "MapsKt", "toMap", f"(Ljava/lang/Iterable;){_MAP}"),
        _kotlin("one_pair", "`mapOf(pair: Pair<K, V>): Map<K, V>`", "MapsKt", "mapOf", f"(Lkotlin/Pair;){_MAP}"),
        _kotlin("many_pairs", "`mapOf(vararg pairs: Pair<K, V>): Map<K, V>`", "MapsKt", "mapOf", f"([Lkotlin/Pair;){_MAP}"),
    )),
    LibraryQuestion("text", (
        _kotlin("equals", "`String?.equals(other: String?, ignoreCase: Boolean = false): Boolean`", "StringsKt", "equals",
                "(Ljava/lang/String;Ljava/lang/String;Z)Z"),
        LibraryFunction("date_format", "`java.time.format.DateTimeFormatter.format(TemporalAccessor)`", "java/time/format/DateTimeFormatter",
                        "format", "(Ljava/time/temporal/TemporalAccessor;)Ljava/lang/String;", _spelled("format")),
        LibraryFunction("url_encode", "`java.net.URLEncoder.encode(String, Charset)`", "java/net/URLEncoder", "encode",
                        "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;", _spelled("encode")),
    )),
    LibraryQuestion("atomics", (
        LibraryFunction("reference", "`java.util.concurrent.atomic.AtomicReference.get()`", "java/util/concurrent/atomic/AtomicReference",
                        "get", f"(){_ANY}", _spelled("get")),
        LibraryFunction("flag", "`java.util.concurrent.atomic.AtomicBoolean.get()`", "java/util/concurrent/atomic/AtomicBoolean",
                        "get", "()Z", _spelled("get")),
        LibraryFunction("supplier", "`java.util.function.Supplier.get()`", "java/util/function/Supplier", "get", f"(){_ANY}", _spelled("get")),
    )),
)


def library_sites(methods: Iterable[JvmMethod], files: Files, function: LibraryFunction) -> frozenset[str]:
    """The source lines whose code calls the function. A line past the end of its file is inlined library code."""
    wanted = (function.owner, function.name, function.descriptor)
    sites = set()
    for method in methods:
        for target, line in method.calls:
            if (target.owner, target.name, target.descriptor) == wanted and method.path in files and line <= len(files[method.path]):
                sites.add(f"{method.path}:{line}")
        for target, path, line in method.inlined:
            if (target.owner, target.name, target.descriptor) == wanted and path in files:
                sites.add(f"{path}:{line}")
    def spelled(site: str) -> bool:
        path, _, line = site.rpartition(":")
        return re.search(function.spelling, files[path][int(line) - 1]) is not None

    return frozenset(filter(spelled, sites))


def in_scope(sites: Iterable[str]) -> frozenset[str]:
    return frozenset(s for s in sites if s.split("/", 1)[0] in LIBRARY_SCOPE and "/src/main/" in s)


def library_cases(methods: Sequence[JvmMethod], files: Files) -> list[Case]:
    cases = []
    for question in LIBRARY_QUESTIONS:
        rows = "\n".join(f"- `{f.label}`: {f.description}" for f in question.functions)
        cases.append(
            Case(
                f"library-uses-{question.id}", Suite.LIBRARY_USES, Workspace.HTTP4K,
                "A library changes the behavior of the functions below. Each call still compiles, so no build reports a call "
                f"that we miss.\nFind every line that calls each function, in the main source sets below {' and '.join(LIBRARY_SCOPE)}. "
                "Leave out callable references, imports and documentation, and each call of another function with the same name, "
                f"also of another overload.\n{rows}\n"
                "Each list holds the `path:line` of the function name in each call. Two calls on one line are one item.",
                {}, {f.label: in_scope(library_sites(methods, files, f)) for f in question.functions},
            )
        )
    return cases


# untested-functions

@dataclass(frozen=True)
class UntestedQuestion:
    id: str
    workspace: Workspace
    # The files whose functions the case is about.
    directory: str
    # The code whose calls count as a test.
    tests: tuple[str, ...]


_HTTP4K_TESTS = (f"{MODULE}/src/test",)
_KONSIST_MAIN = f"{KONSIST_MODULE}/src/main/kotlin/com/lemonappdev/konsist"
_KONSIST_TESTS = tuple(f"{KONSIST_MODULE}/src/{name}" for name in ("test", "apiTest", "integrationTest", "konsistTest"))
UNTESTED = (
    *(UntestedQuestion(f"http4k-{name}", Workspace.HTTP4K, f"{MAIN}/{name}", _HTTP4K_TESTS) for name in ("core", "lens", "filter", "routing")),
    *(UntestedQuestion(f"konsist-{name.replace('/', '-')}", Workspace.KONSIST, f"{_KONSIST_MAIN}/{name}", _KONSIST_TESTS)
      for name in ("api/architecture", "api/provider", "core/architecture", "core/container", "core/util")),
)


# Code can call these with `==` or in a string template. The compiler gives no warning there, so the key would miss the call.
CALLED_WITHOUT_A_NAME = frozenset({"equals", "hashCode", "toString"})


def untested_cases(uses: Mapping[Workspace, Mapping[str, oracle.Compiled]], files: Mapping[Workspace, Files]) -> list[Case]:
    cases = []
    for question in UNTESTED:
        known = uses[question.workspace]
        found = headers({f: lines for f, lines in files[question.workspace].items() if f.startswith(f"{question.directory}/")})
        declared = [h for h in found if h.name not in CALLED_WITHOUT_A_NAME]
        inside = [h for h in declared if f"{h.site}:{h.name}" in known]
        # The marked compile cannot mark a function with a deprecation of its own or on a function type, so the question names it.
        unknown = [f"`{h.site}`" for h in declared if h not in inside]
        left_out = f"Also leave out {' and '.join(unknown)}.\n" if unknown else ""
        tests = tuple(f"{name}/" for name in question.tests)
        untested = frozenset(
            h.site for h in inside if not any(u.path.startswith(tests) and u.kind is oracle.UseKind.USE for u in known[f"{h.site}:{h.name}"].uses)
        )
        cases.append(
            Case(
                f"untested-functions-{question.id}", Suite.UNTESTED, question.workspace,
                f"We want to know which functions below {question.directory} no test calls directly.\n"
                f"List every function that a file below this directory declares and that no code under {' or '.join(question.tests)} calls. "
                "Look at each call that the Kotlin compiler binds to exactly that function, also in a property initializer, a lambda or a "
                "helper of the tests. A call of an overload, or of a function with the same name on another type, is "
                "no call of it. If the compiler binds a call to an override that the source declares, it is a call of the override only. "
                "A class or object that implements an interface with `by` declares no override, so a call through it is a call of the "
                "interface function. An infix or operator call counts. A callable reference such as `::name` does not count.\n"
                "Leave out constructors, properties, local functions, and each `equals`, `hashCode` and `toString`. A member of an object "
                "expression is no local function.\n"
                f"{left_out}`functions` holds the `path:line` of the `fun` keyword of each one.",
                {}, {"functions": untested},
            )
        )
    return cases


# call-replacement


def replacement_cases() -> list[Case]:
    made = replacement.project()
    fate = replacement.Fate
    return [
        Case(
            f"call-replacement-{verb}", Suite.CALL_REPLACEMENT, Workspace.REPLACEMENT,
            f"We migrate the top-level function `{replacement.old(verb)}(id: String?, fallback: Document? = null)` of package "
            f"`shop.legacy` with a tool that applies one rule:\n"
            f"`{replacement.old(verb)}(X, null)` becomes `shop.api.{verb}(shop.api.Key(X))`, for each argument expression X.\n"
            "The tool writes exactly this text in place of the call. It changes nothing else, also no import, and it changes one call "
            "at a time. The order of named arguments does not matter.\n"
            "Tell the tool what to do with each use of the function in app/src. The uses are the calls that the compiler binds to this overload, "
            "and the callable references to it. Imports are no uses.\n"
            "- `change`: the second argument is the literal `null`, the file still compiles after the change, and each other call and "
            "name in the file still binds to the same declaration.\n"
            "- `stay`: each other use. A use also stays if the change deletes a comment.\n"
            "Each list holds the `path:line` of the function name in the use. Two uses on one line are one item. "
            "Leave out each call of another function that has the same name.",
            {},
            {"change": made.sites(verb, fate.CHANGE), "stay": made.sites(verb, fate.STAY_BY_RULE, fate.STAY_BY_COMPILER)},
        )
        for verb in replacement.VERBS
    ]


# rule-baseline


@dataclass(frozen=True)
class Rule:
    id: str
    file: str
    line: int
    name: str
    key: str

    @property
    def document(self) -> oracle.Record:
        return {
            "type": "RULE_FILE", "format": 1, "id": self.id,
            "constraint": {
                "type": "NO_DIRECT_CALLS", "target": {"declaration_key": self.key},
                "scope": {"directory": MODULE, "source_policy": "PRODUCTION_AND_TEST", "generated_sources": "INCLUDE"},
            },
        }


RULES = (
    Rule("no-filter-then-filter", "core/Http4k.kt", 13, "then",
         "v1:function:org.http4k.core.then:[org.http4k.core.Filter](org.http4k.core.Filter)"),
    Rule("no-filter-then-routes", "core/Http4k.kt", 17, "then",
         "v1:function:org.http4k.core.then:[org.http4k.core.Filter](org.http4k.routing.RoutingHttpHandler)"),
    Rule("no-one-way-map", "lens/lensSpec.kt", 85, "map",
         "v1:function:org.http4k.lens.LensSpec.map:<NEXT>(kotlin.Function1<OUT,NEXT>)"),
    Rule("no-body-to-lens", "lens/body.kt", 88, "toLens", "v1:function:org.http4k.lens.BiDiBodyLensSpec.toLens:()"),
    Rule("no-message-with", "core/http.kt", 407, "with",
         "v1:function:org.http4k.core.with:<T:org.http4k.core.HttpMessage>[T](vararg kotlin.Function1<T,T>)"),
)

_TYPE_HEADER = re.compile(r"^\s*(?:@\S+\s+)*(?:\w+\s+)*?(?:class|interface|object)\s+(?P<name>`[^`]+`|\w+)")
_COMPANION = re.compile(r"^\s*(?:\w+\s+)*companion object\b(?:\s+(?P<name>\w+))?")
_MEMBER = re.compile(r"^\s*(?:@\S+\s+)*(?:\w+\s+)*?(?:fun|val|var)\s+(?:<.*?>\s+)?(?:[^=(`]*\.)?(?P<name>`[^`]+`|\w+)")
_PACKAGE = re.compile(r"^package\s+([\w.]+)")


def holder(lines: Sequence[str], line: int) -> str:
    """The qualified name of the outermost function or property that holds a line, found by its indentation."""
    names = [_package(lines)]
    for text in [*reversed(_ancestors(lines, line)), lines[line - 1]]:
        if companion := _COMPANION.match(text):
            names.append(companion["name"] or "Companion")
        elif declared := _TYPE_HEADER.match(text):
            names.append(declared["name"].strip("`"))
        elif member := _MEMBER.match(text) or _ON_FUNCTION_TYPE.search(text):
            return ".".join([*names, member["name"].strip("`")])
    raise Undecided(f"NO_HOLDER: {line}: {lines[line - 1].strip()}")


def entry_name(key: str) -> str:
    """The qualified name in a declaration key, such as `a.B.c` in `v1:function:a.B.c:[a.D](kotlin.Int)`."""
    found = re.fullmatch(r"v1:\w+:(.+?)(?::[<\[(].*)?", key)
    if found is None:
        raise Undecided(f"UNKNOWN_KEY: {key}")
    return found[1]


@dataclass(frozen=True)
class Entry:
    key: str
    calls: int


def read_baseline(path: Path) -> list[Entry]:
    document = json.loads(path.read_text(encoding="utf-8"))
    if document.get("type") != "RULE_BASELINE":
        raise SystemExit(f"NO_BASELINE: {path} is no baseline")
    return [Entry(e["declaration_key"], e["calls"]) for e in document["entries"]]


def held_uses(rule: Rule, uses: Mapping[str, oracle.Compiled], files: Files) -> dict[str, list[str]]:
    """The compiler's calls of the function of a rule, under the qualified name of the declaration that holds each one."""
    found: dict[str, list[str]] = defaultdict(list)
    for use in sorted(uses[f"{MAIN}/{rule.file}:{rule.line}:{rule.name}"].uses):
        if not use.path.startswith(f"{MODULE}/"):  # The rules cover this directory only.
            continue
        if use.kind is not oracle.UseKind.USE:
            raise Undecided(f"{rule.id}: {use.path}:{use.line} is no direct call")
        found[holder(files[use.path], use.line)].append(f"{use.path}:{use.line}")
    return found


def check_baseline(rule: Rule, entries: Sequence[Entry], held: Mapping[str, Sequence[str]]) -> list[str]:
    """Each declaration for which the baseline and the compiler do not have the same number of calls."""
    listed: Counter[str] = Counter()
    for entry in entries:
        listed[entry_name(entry.key)] += entry.calls
    return [f"{rule.id} {name}: baseline {listed[name]}, compiler {len(held.get(name, ()))} {list(held.get(name, ()))}"
            for name in sorted(listed.keys() | held.keys()) if listed[name] != len(held.get(name, ()))]


@dataclass(frozen=True)
class Drift:
    """A baseline that no longer fits the code, and the three kinds of difference that this program put into it."""

    entries: tuple[Entry, ...]
    unlisted: frozenset[str]
    exceeded: frozenset[str]
    stale: frozenset[str]


UNLISTED, EXCEEDED, STALE = 3, 2, 3


def drift(entries: Sequence[Entry], held: Mapping[str, Sequence[str]], chooser: random.Random) -> Drift:
    """Change some entries. An entry whose name another entry shares stays, because its calls have no single holder."""
    names = Counter(entry_name(e.key) for e in entries)
    free = [e for e in entries if names[entry_name(e.key)] == 1]
    chooser.shuffle(free)
    exceeded = {e.key for e in [e for e in free if e.calls > 1][:EXCEEDED]}
    rest = [e for e in free if e.key not in exceeded]
    removed, stale = {e.key for e in rest[:UNLISTED]}, {e.key for e in rest[UNLISTED : UNLISTED + STALE]}
    changed = [Entry(e.key, e.calls - (e.key in exceeded) + (e.key in stale)) for e in entries if e.key not in removed]
    calls = frozenset(site for key in removed for site in held[entry_name(key)])
    return Drift(tuple(changed), calls, frozenset(exceeded), frozenset(stale))


def _file_text(document: oracle.Record) -> str:
    return json.dumps(document, indent=1, ensure_ascii=False) + "\n"


@dataclass(frozen=True)
class DriftedRule:
    rule: Rule
    drift: Drift

    @property
    def inputs(self) -> dict[str, str]:
        old = {"type": "RULE_BASELINE", "format": 1, "rule": self.rule.id, "target": self.rule.key,
               "entries": [{"declaration_key": e.key, "calls": e.calls} for e in self.drift.entries]}
        return {f"{self.rule.id}.json": _file_text(self.rule.document), f"{self.rule.id}.baseline.json": _file_text(old)}

    def named(self, items: Iterable[str]) -> frozenset[str]:
        return frozenset(f"{self.rule.id} {item}" for item in items)


def drifted_rule(rule: Rule, case: str, baselines: Path, uses: Mapping[str, oracle.Compiled], files: Files) -> DriftedRule:
    entries, held = read_baseline(baselines / f"{rule.id}.baseline.json"), held_uses(rule, uses, files)
    wrong = check_baseline(rule, entries, held)
    if wrong:
        raise SystemExit("BASELINE_DIFFERS: " + "; ".join(wrong))
    return DriftedRule(rule, drift(entries, held, random.Random(f"{SEED}-{case}-{rule.id}")))


def baseline_cases(baselines: Path, uses: Mapping[str, oracle.Compiled], files: Files) -> list[Case]:
    """One case for each rule that stays out. Each case has a drift of its own in each other rule."""
    cases = []
    for absent in RULES:
        made = [drifted_rule(rule, absent.id, baselines, uses, files) for rule in RULES if rule is not absent]
        names = ", ".join(f"`{m.rule.id}`" for m in made)
        cases.append(
            Case(
                f"rule-baseline-without-{absent.id}", Suite.RULE_BASELINE, Workspace.HTTP4K,
                f"The directory INPUTS holds {len(made)} rules: {names}. Each rule RULE.json forbids direct calls of one Kotlin function "
                "in one directory. Its baseline RULE.baseline.json accepts the calls that existed when we made it: for each function or "
                "property that holds such calls, `calls` is their number. A key names the parameter types, so it stands for one "
                "overload. The code and the baselines no longer agree. Find each difference, in main, test and testFixtures. "
                "Start each item with the name of its rule and one space.\n"
                "- `unlisted`: `RULE path:line` of each call in a function or property that has no entry.\n"
                "- `exceeded`: `RULE declaration_key` of each entry whose function or property has more calls than `calls`.\n"
                "- `stale`: `RULE declaration_key` of each entry whose function or property has fewer calls than `calls`.\n"
                "A call in a lambda, a local function or an object expression belongs to the outermost function or property "
                "around it. The line of a call is the line of the function name.",
                {name: text for m in made for name, text in m.inputs.items()},
                {"unlisted": frozenset().union(*(m.named(m.drift.unlisted) for m in made)),
                 "exceeded": frozenset().union(*(m.named(m.drift.exceeded) for m in made)),
                 "stale": frozenset().union(*(m.named(m.drift.stale) for m in made))},
            )
        )
    return cases


# The commands.


def _uses(batch: Path) -> dict[str, oracle.Compiled]:
    """The uses of each function that the compile could mark."""
    return {probe.id: probe for probe in batch_oracle.read_batch(batch) if isinstance(probe, oracle.Compiled)}


@dataclass(frozen=True)
class Prepared:
    """What a freeze reads: two compiled checkouts, the compiler's uses for each, and the baselines that agree with the code."""

    http4k: Path
    http4k_batch: Path
    konsist: Path
    konsist_batch: Path
    baselines: Path


def all_cases(given: Prepared) -> list[Case]:
    files = {Workspace.HTTP4K: read_files(given.http4k), Workspace.KONSIST: read_files(given.konsist)}
    uses = {Workspace.HTTP4K: _uses(given.http4k_batch), Workspace.KONSIST: _uses(given.konsist_batch)}
    program = closure_oracle.read_program(given.http4k)
    methods, _ = truth.module_methods(given.http4k, MODULE, ["main"], whole_program=True)
    http4k = Workspace.HTTP4K
    return [
        *type_cases(program, files[http4k]), *library_cases(methods, files[http4k]), *untested_cases(uses, files),
        *baseline_cases(given.baselines, uses[http4k], files[http4k]), *replacement_cases(),
    ]


def check_revision(checkout: Path, revision: str) -> None:
    done = subprocess.run(["git", "rev-parse", "HEAD"], cwd=checkout, capture_output=True, text=True, check=True)
    if done.stdout.strip() != revision:
        raise SystemExit(f"WRONG_REVISION: {checkout} is at {done.stdout.strip()}, and the cases need {revision}")


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("rules").add_argument("--out", type=Path, required=True)
    freezer = commands.add_parser("freeze")
    for name in ("--http4k", "--http4k-batch", "--konsist", "--konsist-batch", "--baselines"):
        freezer.add_argument(name, type=lambda text: Path(text).resolve(), required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "rules":
        arguments.out.mkdir(parents=True, exist_ok=True)
        for rule in RULES:
            (arguments.out / f"{rule.id}.json").write_text(_file_text(rule.document), encoding="utf-8")
        return 0
    given = Prepared(arguments.http4k, arguments.http4k_batch, arguments.konsist, arguments.konsist_batch, arguments.baselines)
    check_revision(given.http4k, REVISION)
    check_revision(given.konsist, KONSIST_REVISION)
    cases = all_cases(given)
    freeze(cases, {"http4k": {"repository": REPOSITORY, "revision": REVISION}, "seed": SEED, "replacement_seed": replacement.SEED,
                   "konsist": {"repository": KONSIST_REPOSITORY, "revision": KONSIST_REVISION}})
    for case in cases:
        print(case.id, case.size, sep="\t")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
