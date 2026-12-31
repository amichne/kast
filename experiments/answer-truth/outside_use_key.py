"""Make the answer key of `outside_use.py` from one compile and its class files. Nothing here reads a Kast answer.

One build marks every production function of a repository (`batch_oracle.py`), so each compiler warning names one function and
one line that uses it. The class files of the same build are the second source: the calls and the method handles in them name
the target of each use again. A function can enter a case only when both sources give the same modules.

The reasons in `LeftOut` are one rule for all strata. None of them looks at the stratum.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
from collections import Counter, defaultdict
from collections.abc import Iterable, Iterator, Mapping, Sequence
from collections.abc import Set as AbstractSet
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import answer_truth as truth  # First, because it adds the directory of `callsite_oracle`.
import batch_oracle
import closure_oracle
import compiler_oracle as oracle
import tool_suites_freeze as freezer
from batch_oracle import Declared
from callsite_oracle import JvmMethod, MethodId, class_source_map, parse_javap_sets
from outside_use import ROOT, Profile, Stratum

INIT_SCRIPT = ROOT / "key.init.gradle"
Files = Mapping[str, Sequence[str]]

# The bounds of the strata, from the design.
SHARED_FROM = 3
WIDE_FROM = 5
ACC_PUBLIC, ACC_BRIDGE = 0x0001, closure_oracle.ACC_BRIDGE


class SetupError(Exception):
    """The machine or the checkout cannot run the build. The message starts with the name of the reason."""


# The sources and the modules.


def production_files(checkout: Path, profile: Profile) -> dict[str, list[str]]:
    """The Kotlin and Java production files that Git tracks, by path."""
    tracked = subprocess.run(["git", "ls-files", "-z", "*.kt", "*.java"], cwd=checkout, capture_output=True, text=True, check=True).stdout
    return {path: (checkout / path).read_text(encoding="utf-8").split("\n") for path in tracked.split("\0") if path and profile.module_of(path) is not None}


@dataclass(frozen=True)
class Graph:
    """The modules that the build knows, by directory, and the modules that each one can use. A blind spot is no module here."""

    usable: Mapping[str, frozenset[str]]

    def users(self, module: str) -> frozenset[str]:
        return frozenset(name for name, usable in self.usable.items() if module in usable and name != module)

    @staticmethod
    def read(directory: Path, profile: Profile) -> Graph:
        rows = [json.loads(path.read_text(encoding="utf-8")) for path in sorted(directory.glob("*.json"))]
        # A module without one of the classpaths has no production code to compile.
        held = [row for row in rows if row["classpaths"] and row["directory"] and not profile.is_blind_to(row["directory"])]
        directories = {row["path"]: row["directory"] for row in rows}
        return Graph({row["directory"]: frozenset(directories[path] for path in row["usable"]) for row in held})


# The build.


def java_home(jdk: int) -> str:
    name = f"JAVA_HOME_{jdk}"
    value = os.environ.get(name, "").strip()
    if not value:
        raise SetupError(f"MISSING_ENV: set {name} to a JDK {jdk}")
    return value


# Kotlin ignores the case of a suppressed name.
_HIDDEN = re.compile(r'"DEPRECATION"', re.IGNORECASE)
_HIDES_ALL = re.compile(r'(?<=")(?:warnings|all)(?=")', re.IGNORECASE)


def show_warnings(lines: Sequence[str]) -> list[str]:
    """The same text with each suppression of a deprecation made useless. No column moves."""
    shown = [_HIDDEN.sub('"DEPRECATIOX"', text) for text in lines]
    return [_HIDES_ALL.sub(lambda found: "x" * len(found[0]), text) if "Suppress" in text else text for text in shown]


def build(checkout: Path, profile: Profile, files: Files, graph: Path) -> tuple[oracle.Compiled, ...]:
    """Mark each production function, compile everything once, and give each use that the compiler reports."""
    home = java_home(profile.jdk)
    installations = ",".join([home, *map(java_home, profile.toolchains)])
    kotlin = {path: lines for path, lines in files.items() if path.endswith(".kt")}
    functions = batch_oracle.declared(kotlin)
    marked = {path: show_warnings(lines) for path, lines in {**kotlin, **batch_oracle.mark(kotlin, functions)}.items()}
    changed = {path: lines for path, lines in marked.items() if lines != kotlin[path]}
    graph.mkdir(parents=True, exist_ok=True)
    # Incremental compiles and cached tasks print no warning, so each task runs. A daemon would hold the memory that Kast needs next.
    command = ["sh", "./gradlew", "--no-daemon", "--console=plain", "--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false", "--rerun-tasks",
               f"-Dorg.gradle.java.home={home}", f"-Porg.gradle.java.installations.paths={installations}", "-I", str(INIT_SCRIPT), "outsideUseGraph", *profile.build]
    environment = {**os.environ, "JAVA_HOME": home, "OUTSIDE_USE_GRAPH": str(graph), "OUTSIDE_USE_CLASSPATHS": ",".join(profile.classpaths)}
    output = batch_oracle.compile_changed(checkout, changed, command, environment)
    return batch_oracle.parse(output, checkout, functions, marked, truth.line_reader(checkout))


# The class files.


@dataclass(frozen=True)
class ClassFiles:
    """What the class files say about the production functions."""

    # The marked function that each JVM method comes from.
    declared: Mapping[MethodId, str]
    # The production lines that call each function, and the modules that hold it as a method handle.
    calls: Mapping[str, frozenset[str]]
    handles: Mapping[str, frozenset[str]]
    java_handles: frozenset[str]  # The functions that a Java file refers to, such as `Lib::target`.
    # The functions that a type in another module overrides.
    overridden_outside: frozenset[str]
    # The number of Java methods with each name.
    java_names: Mapping[str, int]


class SourceIndex:
    """Finds the source file of a class. Kotlin does not require a directory to match its package."""

    def __init__(self, files: Files, profile: Profile) -> None:
        self._files = files
        self._held: dict[tuple[str, str], list[str]] = defaultdict(list)
        for path in files:
            self._held[profile.module_of(path) or "", path.rpartition("/")[2]].append(path)

    def find(self, package: str, name: str, module: str) -> str | None:
        found = self._held[module, name]
        exact = [path for path in found if path.rpartition("/")[0].endswith(package)]
        if len(exact) > 1 or len(found) > 1:
            written = [path for path in found if _package(self._files[path]) == package.replace("/", ".")]
            exact = written or exact
        chosen = exact or found
        return chosen[0] if len(chosen) == 1 else None

    def count(self, path: str) -> int:
        return len(self._files.get(path, ()))


_PACKAGE = re.compile(r"^\s*package\s+([\w.`]+)")


def _package(lines: Sequence[str]) -> str:
    return next((found[1].replace("`", "") for text in lines if (found := _PACKAGE.match(text))), "")


def _class_directories(checkout: Path, profile: Profile, modules: Iterable[str]) -> list[tuple[str, Path]]:
    return [(module, path) for module in sorted(modules) for name in profile.class_directories
            if (path := checkout / module / name).is_dir() and any(path.rglob("*.class"))]


def _method_id(text: str) -> MethodId:
    """`owner.name descriptor`, as `closure_oracle` writes a target."""
    target, _, descriptor = text.partition(" ")
    owner, _, name = target.rpartition(".")
    return MethodId(owner, name, descriptor)


def place(methods: Iterable[tuple[MethodId, int | None]], headers: Sequence[Declared], renamed: Mapping[str, str]) -> dict[MethodId, str]:
    """The function of one source file that each JVM method comes from.

    A method with code belongs to the nearest header with its name at or above its first line. A method without code has no
    line, so it belongs to a header only when exactly one header of that name is left.
    """
    placed: dict[MethodId, str] = {}
    left: dict[str, list[MethodId]] = defaultdict(list)
    by_name: dict[str, list[Declared]] = defaultdict(list)
    for header in headers:
        by_name[header.name].append(header)
    for method, first_line in methods:
        plain = method.name.removesuffix("$default")
        name = renamed.get(plain, plain).split("-")[0]
        if first_line is None:
            left[name].append(method)
            continue
        nearest = max((h for h in by_name[name] if h.line <= first_line), key=lambda h: h.line, default=None)
        if nearest is not None:
            placed[method] = nearest.id
    taken = set(placed.values())
    for name, bodiless in left.items():
        free = [h for h in by_name[name] if h.id not in taken]
        if len(free) == 1 and len(bodiless) == 1:
            placed[bodiless[0]] = free[0].id
    # An interface function without a body can have a method for its default arguments, and only that method has a line.
    pairs = {plain: method for method in placed if (plain := without_defaults(method)) is not None}
    for method in (method for bodiless in left.values() for method in bodiless if method not in placed and method in pairs):
        placed[method] = placed[pairs[method]]
    return placed


# What `f$default` has after the parameters of `f`: a number that tells which ones the call left out, and an unused marker.
_DEFAULTS = "ILjava/lang/Object;)"


def without_defaults(method: MethodId) -> MethodId | None:
    """The interface method that `I$DefaultImpls.f$default` calls after it filled in the default arguments."""
    owner = method.owner.removesuffix("$DefaultImpls")
    receiver, name = f"(L{owner};", method.name.removesuffix("$default")
    parameters, marks, result = method.descriptor.removeprefix(receiver).rpartition(_DEFAULTS)
    if owner == method.owner or name == method.name or not marks or not method.descriptor.startswith(receiver):
        return None
    return MethodId(owner, name, f"({parameters}){result}")


def read_class_files(checkout: Path, profile: Profile, files: Files, functions: Sequence[Declared], modules: Iterable[str]) -> ClassFiles:
    index, directories = SourceIndex(files, profile), _class_directories(checkout, profile, modules)
    types: dict[str, closure_oracle.ClassType] = {}
    module_of: dict[str, str] = {}
    class_file: dict[str, Path] = {}
    methods_in: dict[str, list[tuple[MethodId, int | None]]] = defaultdict(list)
    java_names: Counter[str] = Counter()
    for module, directory in directories:
        for file in sorted(directory.rglob("*.class")):
            read = closure_oracle.read_class(file.read_bytes())
            types[read.name], module_of[read.name], class_file[read.name] = read, module, file
            source = index.find(read.name.rpartition("/")[0], read.source, module) if read.source else None
            if source is None:
                continue
            if source.endswith(".java"):
                java_names.update({method.name for method in read.methods})
                continue
            methods_in[source] += [(MethodId(read.name, m.name, m.descriptor), m.first_line) for m in read.methods if not m.flags & ACC_BRIDGE]
    headers: dict[str, list[Declared]] = defaultdict(list)
    for function in functions:
        headers[function.file].append(function)
    declared: dict[MethodId, str] = {}
    for path, methods in methods_in.items():
        declared |= place(methods, headers[path], closure_oracle.jvm_names("\n".join(files[path])))

    # One `javap` for each directory is most of the time of this step.
    with ThreadPoolExecutor(os.cpu_count()) as pool:
        printed = list(pool.map(lambda held: (truth.javap(held[1]), held[0]), directories))
    compiled = parse_javap_sets(printed, index.count,
                                lambda package, name, root: index.find(package, name, root), lambda owner: class_source_map(class_file[owner]))
    program = closure_oracle.Program(types, module_of, frozenset(types), {})
    calls = _calls(compiled, declared)
    return ClassFiles(declared, calls, _handles(program, declared), _java_handles(program, declared), _overridden_outside(program, declared), java_names)


def is_bridge(caller: MethodId, target: MethodId) -> bool:
    """Whether the compiler wrote the call, so that a class has the default function that it inherits from an interface.

    `override fun f() = super.f()` has the same shape. The compiler reports that use, so the two sources then disagree and the
    function is in no case.
    """
    receiver = f"(L{target.owner.removesuffix('$DefaultImpls')};"
    return (target.owner.endswith("$DefaultImpls") and caller.name == target.name
            and target.descriptor == receiver + caller.descriptor.removeprefix("("))


def _calls(methods: Iterable[JvmMethod], declared: Mapping[MethodId, str]) -> dict[str, frozenset[str]]:
    found: dict[str, set[str]] = defaultdict(set)
    for method in methods:
        for target, line in method.calls:
            if target in declared and not is_bridge(method.identity, target):
                found[declared[target]].add(f"{method.path}:{line}")
        for target, path, line in method.inlined:
            if target in declared:
                found[declared[target]].add(f"{path}:{line}")
    return {function: frozenset(sites) for function, sites in found.items()}


def _java_handles(program: closure_oracle.Program, declared: Mapping[MethodId, str]) -> frozenset[str]:
    return frozenset(function for name, function in _held(program, declared) if (program.types[name].source or "").endswith(".java"))


def _handles(program: closure_oracle.Program, declared: Mapping[MethodId, str]) -> dict[str, frozenset[str]]:
    found: dict[str, set[str]] = defaultdict(set)
    for name, function in _held(program, declared):
        found[function].add(program.module[name])
    return {function: frozenset(modules) for function, modules in found.items()}


def _held(program: closure_oracle.Program, declared: Mapping[MethodId, str]) -> Iterator[tuple[str, str]]:
    """Each type that holds a method handle of a function, with the function."""
    for name, read in program.types.items():
        for target in map(_method_id, read.handles):
            for owner in (target.owner, *program.above(target.owner)):
                held = MethodId(owner, target.name, target.descriptor)
                if held in declared:
                    yield name, declared[held]
                    break


def _overridden_outside(program: closure_oracle.Program, declared: Mapping[MethodId, str]) -> frozenset[str]:
    """The functions with a method of the same name and number of parameters in a type of another module below their type."""
    by_owner: dict[str, list[tuple[MethodId, str]]] = defaultdict(list)
    for method, function in declared.items():
        by_owner[method.owner].append((method, function))
    found: set[str] = set()
    for name, read in program.types.items():
        names = {(m.name, _parameters(m.descriptor)) for m in read.methods}
        for parent in program.above(name):
            if program.module.get(parent) != program.module[name]:
                found |= {function for method, function in by_owner.get(parent, ()) if (method.name, _parameters(method.descriptor)) in names}
    return frozenset(found)


def _parameters(descriptor: str) -> int:
    return len(re.findall(r"\[*(?:L[^;]+;|[BCDFIJSZ])", descriptor[1 : descriptor.index(")")]))


# The rule.


class LeftOut(Enum):
    """Why a function cannot be in a case."""

    NOT_PUBLIC = "it or a type around it is not public"
    LOCAL = "a function body or an unnamed type holds it"
    INLINE = "the class files hold no call of an inline function"
    NOT_CALLED_BY_NAME = "code calls it without its name"
    OVERRIDE = "a call can bind to it or to the function that it overrides"
    MULTIPLATFORM_PART = "an expect or actual function has more than one declaration"
    LAMBDA_IMPLEMENTS_IT = "a lambda implements the function of a fun interface without its name"
    NO_CLASS_FILE = "no method in the class files belongs to it"
    JAVA_REFERENCE = "a Java file refers to it, and the class files do not give the line"
    OVERRIDDEN_OUTSIDE = "another module overrides it, which is no use but stops the change"
    NOT_IN_GRAPH = "the build does not know its module"
    UNSEEN_NAME = "its name occurs in production code that the build does not compile"
    SOURCES_DISAGREE = "the compiler and the class files name different modules"
    USE_WITHOUT_LINE = "its only uses outside are imports, or are in generated code"
    NO_DEPENDENT_MODULE = "no other module can use it"
    NAME_IN_BETWEEN = "its name is neither shared nor unique"


@dataclass(frozen=True)
class Pooled:
    """A function that can be in a case."""

    site: str
    name: str
    stratum: Stratum
    outside: frozenset[str]
    inside: str | None


@dataclass(frozen=True)
class Disagreement:
    site: str
    name: str
    compiler: tuple[str, ...]
    class_files: tuple[str, ...]


@dataclass(frozen=True)
class Key:
    pooled: tuple[Pooled, ...]
    left_out: Mapping[LeftOut, int]
    # The functions for which both sources gave an answer, and those with two different answers.
    compared: int
    disagreements: tuple[Disagreement, ...]


_MODIFIER = re.compile(r"\b(?P<word>private|protected|internal|inline|operator|override|expect|actual)\b")
_DECLARES = re.compile(r"\b(?:val|var|class|interface|object|typealias)\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?(\w+)")
_MATCH = re.compile(r"::\s*(?P<reference>\w+)|\b(?P<called>\w+)\s*(?:<[^<>\n()]*>\s*)?(?=[({])")
_WORD = re.compile(r"\w+")
_NO_CODE = ("*", "//", "/*", "import ", "package ")


def modifiers(text: str) -> frozenset[str]:
    """The modifiers before the first keyword of a declaration."""
    head = re.split(r"\b(?:fun|class|interface|object)\b", text, maxsplit=1)[0]
    return frozenset(found["word"] for found in _MODIFIER.finditer(re.sub(r'"[^"]*"', "", head)))


HIDDEN = frozenset({"private", "protected", "internal"})


def shape(lines: Sequence[str], function: Declared) -> LeftOut | None:
    """What the source text alone decides."""
    own = modifiers(lines[function.line - 1])
    above = freezer._ancestors(lines, function.line)
    if own & HIDDEN or any(modifiers(text) & HIDDEN for text in above if freezer._TYPE_HEADER.match(text) or freezer._COMPANION.match(text)):
        return LeftOut.NOT_PUBLIC
    if freezer.is_local(lines, function.line) or freezer.in_unnamed_type(lines, function.line):
        return LeftOut.LOCAL
    if "inline" in own:
        return LeftOut.INLINE
    if "operator" in own or function.name in freezer.CALLED_WITHOUT_A_NAME or not re.fullmatch(r"\w+", function.name):
        return LeftOut.NOT_CALLED_BY_NAME
    if "override" in own or function.is_override:
        return LeftOut.OVERRIDE
    if own & {"expect", "actual"}:
        return LeftOut.MULTIPLATFORM_PART
    holder = next((text for text in above if freezer._TYPE_HEADER.match(text)), "")
    return LeftOut.LAMBDA_IMPLEMENTS_IT if re.search(r"\bfun\s+interface\b", holder) else None


def _names(text: str) -> list[str]:
    declared = batch_oracle._DECLARED.search(text) or freezer._ON_FUNCTION_TYPE.search(text)
    return ([declared["name"].strip("`")] if declared else []) + _DECLARES.findall(text)


def declarations(files: Files, java_names: Mapping[str, int]) -> Counter[str]:
    """How many production declarations have each name."""
    found: Counter[str] = Counter(java_names)
    for path, lines in files.items():
        if path.endswith(".kt"):
            found.update(name for text in lines if not text.lstrip().startswith(_NO_CODE) for name in _names(text))
    return found


def text_matches(files: Files, names: AbstractSet[str]) -> Mapping[str, frozenset[str]]:
    """The lines where the text of each name looks like a call, a reference or the header of a function."""
    found: dict[str, set[str]] = defaultdict(set)
    for path, lines in files.items():
        for number, text in enumerate(lines, 1):
            if text.lstrip().startswith(_NO_CODE):
                continue
            for match in _MATCH.finditer(text):
                name = match["reference"] or match["called"]
                if name in names:
                    found[name].add(f"{path}:{number}")
    return {name: frozenset(sites) for name, sites in found.items()}


def stratum(shared: bool, users: int) -> Stratum:
    wide = users >= WIDE_FROM
    if shared:
        return Stratum.SHARED_WIDE if wide else Stratum.SHARED_NARROW
    return Stratum.UNIQUE_WIDE if wide else Stratum.UNIQUE_NARROW


def make_key(profile: Profile, files: Files, probes: Sequence[oracle.Compiled], class_files: ClassFiles, graph: Graph) -> Key:
    functions = {function.id: function for function in batch_oracle.declared({p: lines for p, lines in files.items() if p.endswith(".kt")})}
    names = {function.name for function in functions.values()}
    unseen = {word for path, lines in files.items() if profile.module_of(path) not in graph.usable
              for text in lines for word in _WORD.findall(text)}
    counted, matches = declarations(files, class_files.java_names), text_matches(files, names)
    java_users = {word for path, lines in files.items() if path.endswith(".java") for text in lines for word in _WORD.findall(text)}
    located = frozenset(class_files.declared.values())
    left_out: Counter[LeftOut] = Counter()
    pooled: list[Pooled] = []
    disagreements: list[Disagreement] = []
    compared = 0
    for probe in probes:
        function = functions[probe.id]
        module = profile.module_of(function.file)
        if module is None:
            raise ValueError(f"{function.file} is no production file")
        reason = shape(files[function.file], function)
        if reason is None:
            if module not in graph.usable:
                reason = LeftOut.NOT_IN_GRAPH
            elif function.name in unseen:
                reason = LeftOut.UNSEEN_NAME
            elif probe.id not in located:
                reason = LeftOut.NO_CLASS_FILE
            elif probe.id in class_files.java_handles:
                reason = LeftOut.JAVA_REFERENCE
            elif probe.id in class_files.overridden_outside:
                reason = LeftOut.OVERRIDDEN_OUTSIDE
        if reason is not None:
            left_out[reason] += 1
            continue

        def is_outside(path: str, own: str = module) -> bool:
            return profile.module_of(path) != own

        java = {site for site in class_files.calls.get(probe.id, ()) if site.rpartition(":")[0].endswith(".java")}
        written = {use.site for use in probe.uses if use.kind is not oracle.UseKind.IMPORT and use.path in files} | java
        every = {use.path for use in probe.uses if is_outside(use.path)}
        by_compiler = {m for use in probe.uses if use.kind is not oracle.UseKind.IMPORT if (m := profile.module_of(use.path)) not in (None, module)}
        in_code = {m for site in class_files.calls.get(probe.id, ()) if (m := profile.module_of(site.rpartition(":")[0])) not in (None, module)}
        in_code |= class_files.handles.get(probe.id, frozenset()) - {module}
        java_modules = {m for site in java if (m := profile.module_of(site.rpartition(":")[0])) not in (None, module)}
        compared += 1
        if by_compiler | java_modules != in_code:
            left_out[LeftOut.SOURCES_DISAGREE] += 1
            disagreements.append(Disagreement(f"{function.file}:{function.line}", function.name, tuple(sorted(filter(None, by_compiler | java_modules))),
                                              tuple(sorted(filter(None, in_code)))))
            continue
        outside = frozenset(site for site in written if is_outside(site.rpartition(":")[0]))
        inside = min(written - outside, default=None)
        if not outside and every:
            left_out[LeftOut.USE_WITHOUT_LINE] += 1
            continue
        users = len(graph.users(module))
        if users == 0:
            left_out[LeftOut.NO_DEPENDENT_MODULE] += 1
            continue
        shared = counted[function.name] >= SHARED_FROM
        header = f"{function.file}:{function.line}"
        # Unique: each text match is the header or a use. A library function or a local name can also have the name.
        unique = counted[function.name] == 1 and matches.get(function.name, frozenset()) <= written | {header} and (
            function.name not in java_users or bool(java))
        if not shared and not unique:
            left_out[LeftOut.NAME_IN_BETWEEN] += 1
            continue
        pooled.append(Pooled(header, function.name, stratum(shared, users), outside, inside))
    return Key(tuple(pooled), left_out, compared, tuple(disagreements))
