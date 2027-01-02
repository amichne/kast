"""The cases on KotlinPoet, and their keys from class files and source. No key comes from Kast."""

import json
import re
import subprocess
from collections.abc import Callable
from itertools import chain
from pathlib import Path

Site = tuple[str, int]
POET = "com/squareup/kotlinpoet/"
BLOCK = f"L{POET}CodeBlock;"
CLASSES = (
    "kotlinpoet/build/classes/kotlin/jvm/main",
    "interop/ksp/build/classes/kotlin/main",
    "interop/kotlin-metadata/build/classes/kotlin/main",
)
MAIN = "the main sources (src/jvmMain, src/commonMain and the src/main of interop/ksp and interop/kotlin-metadata)"
SUFFIX = "\n\nDo not change any file, and do not build the project."
OWN = (
    " Calls that go to another class with a function of the same name do not belong in the list."
    " Leave out the function's own file's documentation and declarations."
)
ANSWER = (
    ' End your reply with one JSON object and no text after it: {"sites": ["FILE.kt:LINE", ...], "complete": true or'
    " false}. Use the file name without its directory, and write each line once."
    ' Write "complete": true only if the list has every line and no other line.'
)
USES = {"uses", "callers"}


def class_files(project: Path, roots: tuple[str, ...]) -> list[str]:
    """Each class file below ROOTS. One root without classes would make a key or a grade that lacks a module."""
    found = {root: sorted(str(path) for path in (project / root).rglob("*.class")) for root in roots}
    if absent := [root for root, files in found.items() if not files]:
        raise SystemExit(f"CLASSES_ABSENT: compile the project first; AGENTS.md names them: {', '.join(absent)}")
    return list(chain.from_iterable(found.values()))


def javap(project: Path, *options: str) -> list[str]:
    """The text of each class file of the main sources."""
    files = class_files(project, CLASSES)
    done = subprocess.run(["javap", "-p", "-s", *options, *files], capture_output=True, text=True, check=True)
    return re.split(r"(?=^Compiled from )", done.stdout, flags=re.M)[1:]


def sources(project: Path, name: str) -> list[Path]:
    return [
        path
        for path in project.rglob(name)
        if "/src/" in str(path) and "Test" not in str(path) and "/build/" not in str(path)
    ]


def calls(owner: str, name: str, parameters: str = "") -> Callable[[Path], set[Site]]:
    """Each line that calls OWNER.NAME. Inlined copies of a call and `$default` bridges are not calls."""
    wanted = re.compile(re.escape(name) + r"(\$(?!lambda)\w+?)?(\$default)?")
    call = re.compile(r"^\s+(\d+): invoke\w+\s+#\d+(?:,\s+\d+)?\s+// (?:Interface)?Method (\S+)", re.M)

    def settle(project: Path, file: str, line: int) -> Site:
        """The line that spells the name: the compiler can report the first line of a chain."""
        text = sources(project, file)[0].read_text().splitlines()
        for at in range(line, min(line + 12, len(text) + 1)):
            if re.search(rf"\b{name}\b", text[at - 1]):
                return file, at
        return file, 0

    def find(project: Path) -> set[Site]:
        found: set[Site] = set()
        for unit in javap(project, "-c", "-l"):
            file = unit.split('"')[1]
            own = re.search(r"(?:class|interface) ([\w.$]+)", unit)[1].replace(".", "/")
            for method in unit.split("\n\n"):
                if re.search(r"\$default\(", method.split("descriptor:")[0]):
                    continue
                lines = sorted((int(at), int(line)) for line, at in re.findall(r"line (\d+): (\d+)", method))
                for at, target in call.findall(method):
                    member, _, descriptor = target.partition(":")
                    holder, _, called = member.rpartition(".")
                    before = [line for start, line in lines if start <= int(at)]
                    if (holder or own) == POET + owner and wanted.fullmatch(called.strip('"')) and before:
                        if descriptor.startswith(parameters):
                            found.add(settle(project, file, before[-1]))
        return {site for site in found if site[1]}

    return find


def returning_block(project: Path) -> set[Site]:
    found: set[Site] = set()
    for unit in javap(project):
        for name in re.findall(rf"([\w$-]+)\([^\n]*\);\n\s+descriptor: \S*\){BLOCK}", unit):
            function = name.split("$")[0]
            # `emitSignature` is a local function, which the question leaves out.
            if function.startswith("get") or function == "emitSignature":
                continue
            for path in (project / "kotlinpoet/src/jvmMain").rglob(unit.split('"')[1]):
                for at, line in enumerate(path.read_text().splitlines(), 1):
                    if re.search(rf"\bfun (<.*?> )?([\w<>.?, ]+\.)?`?{function}`?\(", line):
                        found.add((path.name, at))
    return found


def building_strings(project: Path) -> set[Site]:
    """`buildCodeString` is inline, so its calls leave no trace in a class file."""
    return {
        (path.name, at)
        for path in (project / "kotlinpoet/src/jvmMain").rglob("*.kt")
        for at, line in enumerate(path.read_text().splitlines(), 1)
        if re.search(r"\bbuildCodeString(\(\w*\))? *\{", line) and "fun buildCodeString" not in line
    }


# Case, family, question, the commands that answer it directly, and the key.
TASKS = (
    (
        "rev-isempty", "review",
        f"The last commit changes CodeBlock.isEmpty. Review it: which lines in {MAIN} call CodeBlock.isEmpty and were"
        " not edited by the commit?" + OWN,
        USES | {"affected"}, calls("CodeBlock", "isEmpty"),
    ),
    (
        "rev-trim", "review",
        f"HEAD changes the default of the parameter of CodeBlock.trim. Which lines in {MAIN} call CodeBlock.trim, so"
        " that the author must check them?" + OWN,
        USES | {"affected"}, calls("CodeBlock", "trim"),
    ),
    (
        "nav-notempty", "navigate",
        f"Where is CodeBlock.isNotEmpty called in {MAIN}?" + OWN,
        USES, calls("CodeBlock", "isNotEmpty"),
    ),
    (
        "nav-annotations", "navigate",
        f"CodeWriter and TypeName each have emitAnnotations. Which lines in {MAIN} call the one of CodeWriter?" + OWN,
        USES, calls("CodeWriter", "emitAnnotations"),
    ),
    (
        "chg-add", "change",
        "We want to rename CodeBlock.Builder.add(codeBlock: CodeBlock) to addBlock and keep the overload"
        f" add(format, args). Which call lines in {MAIN} must change?" + OWN,
        USES, calls("CodeBlock$Builder", "add", f"({BLOCK})"),
    ),
    (
        "chg-modifiers", "change",
        f"CodeWriter.emitModifiers gets a new required parameter. Which call lines in {MAIN} must change?" + OWN,
        USES, calls("CodeWriter", "emitModifiers"),
    ),
    (
        "chg-fbuild", "change",
        f"FunSpec.Builder.build() will return a Result. Which lines in {MAIN} call it and must change?" + OWN,
        USES, calls("FunSpec$Builder", "build"),
    ),
    (
        "inv-codeblock", "inventory",
        "Which functions in kotlinpoet/src/jvmMain return CodeBlock or CodeBlock?, also when the source does not write"
        " the return type? Give the line of each `fun` keyword. Leave out property getters and local functions.",
        {"recipe-collect", "query"}, returning_block,
    ),
    (
        "cb-emitinto", "callbacks",
        "CodeWriter.emitInto takes the lambda `action`. Which lines in kotlinpoet/src/jvmMain pass a lambda to"
        " buildCodeString, in either overload?" + OWN,
        USES, building_strings,
    ),
    (
        "cb-metadata", "callbacks",
        "In interop/kotlin-metadata, ClassInspectorUtil has a function that takes the lambda `body:"
        " MutableCollection<AnnotationSpec>.() -> Unit`. Which lines in the main sources of that module pass a lambda"
        " to it?",
        USES, calls("metadata/classinspectors/ClassInspectorUtil", "createAnnotations"),
    ),
)  # fmt: skip
CONTROLS = (
    ("ctl-version", "Which Kotlin version does the version catalog set?"),
    ("ctl-text", 'Which source file holds the text "must contain none or only one of"?'),
    ("ctl-release", "Summarize RELEASING.md in two sentences."),
)
CASES = [(name, family, question + ANSWER, direct) for name, family, question, direct, _ in TASKS] + [
    (name, "control", question, set()) for name, question in CONTROLS
]
# Lines that an exact reply can name or leave out, because the question permits both readings.
OPTIONAL: dict[str, set[Site]] = {
    "rev-isempty": {("CodeBlock.kt", 67)},
    "nav-notempty": {("TypeSpec.kt", 458)},
    "chg-fbuild": {("TestProcessor.kt", 244)},
}


def keys(project: Path) -> dict[str, set[Site]]:
    return {name: key(project) for name, _, _, _, key in TASKS}


def graded(reply: str, case: str, known: dict[str, set[Site]]) -> tuple[str, set[Site], set[Site]]:
    """TRUSTED is exact and called complete; MISLEADING is called complete and has a fault."""
    wanted, optional = known[case], OPTIONAL.get(case, set())
    objects = re.findall(r"\{[^{}]*\"sites\"[^{}]*\}", reply)
    try:
        answer = json.loads(objects[-1])
        sites = list(chain(answer["sites"]))
        complete = answer["complete"] is True
    except (IndexError, KeyError, TypeError, ValueError):
        return "UNREADABLE", wanted, set()
    named = [re.fullmatch(r"(?:.*/)?([\w.]+\.kt):(\d+)", str(site)) for site in sites]
    got = {(site[1], int(site[2])) if site else ("?", 0) for site in named}
    missed, extra = wanted - optional - got, got - wanted - optional
    if missed or extra:
        return ("MISLEADING" if complete else "WARNED"), missed, extra
    return ("TRUSTED" if complete else "CAUTIOUS"), missed, extra
