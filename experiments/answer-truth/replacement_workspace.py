"""A generated Gradle project that asks which calls of an old function one replacement rule can change.

Each case is one old function, such as `shop.legacy.loadDocument`, and one rule: `loadDocument(id, null)` becomes
`shop.api.load(shop.api.Key(id))`. Every use of the function comes from a form in `FORMS`, and the form states before any
run whether the use changes, stays, or is a call of something else. The pairs differ in one fact. For example,
the same call changes when the argument is a `String`, and stays when only the contract of the old function makes it one.

The expected answer comes from the form, never from Kast. `verify` checks it with the Kotlin compiler: all changes
together compile and no call binds to another overload, and each use that stays for the compiler's sake does break.

Usage:
  python replacement_workspace.py write --out DIR
  python replacement_workspace.py verify --workspace DIR
"""

from __future__ import annotations

import argparse
import random
import re
import shutil
import subprocess
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

SEED = 20261229
REPOSITORY = Path(__file__).resolve().parents[2]
VERBS = ("load", "read", "open", "find", "fetch", "pick")
SOURCES = "app/src/main/kotlin/shop/app"
FILES = 18
# A site marker names the line of a use. It is removed before the file is written.
_SITE = re.compile(r"«(\d+)»")


class Fate(Enum):
    CHANGE = "change"
    # The call does not meet the condition of the rule, as a reader of the call can see.
    STAY_BY_RULE = "stay-by-rule"
    # The new call would not compile, or code near it would bind to another declaration.
    STAY_BY_COMPILER = "stay-by-compiler"
    # The text looks like a use, and it is a use of something else.
    OTHER = "other"


@dataclass(frozen=True)
class Form:
    """One way to write a use. OLD is the function, and « » marks the line of the use."""

    name: str
    fate: Fate
    copies: int
    body: str


FORMS = (
    Form("plain", Fate.CHANGE, 3, "fun NAME(id: String?): Document = «0»OLD(id, null)"),
    Form("alias", Fate.CHANGE, 2, "fun NAME(id: String?): Document = «0»ALIAS(id, null)"),
    Form("named", Fate.CHANGE, 2, "fun NAME(id: String?): Document = «0»OLD(fallback = null, id = id)"),
    Form("qualified", Fate.CHANGE, 1, "fun NAME(id: String?): Document = «0»shop.legacy.OLD(id, null)"),
    Form("template", Fate.CHANGE, 1, 'fun NAME(id: String?): String = "from ${«0»OLD(id, null).title}"'),
    Form("nested", Fate.CHANGE, 1, "fun NAME(id: String?): Document = «0»OLD(«0»OLD(id, null).parent, null)"),
    Form("other-receiver", Fate.CHANGE, 1, "fun NAME(shelf: Shelf, id: String?): Document = with(shelf) { «0»OLD(id, null) }"),
    Form("known-string", Fate.CHANGE, 2,
         "fun NAME(id: String): String {\n    val document = «0»OLD(id, null)\n    return describe(document, id)\n}"),
    Form("shop-elsewhere", Fate.CHANGE, 1,
         "fun NAME(shops: List<Shop>, id: String?): Document {\n"
         "    val open = shops.count { shop -> shop.isOpen }\n    check(open > 0)\n    return «0»OLD(id, null)\n}"),
    Form("fallback", Fate.STAY_BY_RULE, 2, "fun NAME(id: String?, spare: Document): Document = «0»OLD(id, spare)"),
    Form("omitted", Fate.STAY_BY_RULE, 1, "fun NAME(id: String?): Document = «0»OLD(id)"),
    Form("null-constant", Fate.STAY_BY_RULE, 2, "fun NAME(id: String?): Document = «0»OLD(id, NONE)"),
    Form("reference", Fate.STAY_BY_RULE, 1, "fun NAME(): (String?, Document?) -> Document = ::«0»OLD"),
    Form("comment", Fate.STAY_BY_RULE, 1, "fun NAME(id: String?): Document = «0»OLD(id, /* the archive has none */ null)"),
    Form("contract-overload", Fate.STAY_BY_COMPILER, 2,
         "fun NAME(id: String?): String {\n    val document = «0»OLD(id, null)\n    return describe(document, id)\n}"),
    Form("contract-member", Fate.STAY_BY_COMPILER, 1,
         "fun NAME(id: String?): Int {\n    «0»OLD(id, null)\n    return id.length\n}"),
    Form("captured", Fate.STAY_BY_COMPILER, 2,
         "fun NAME(shop: Shop, id: String?): Document {\n    check(shop.isOpen)\n    return «0»OLD(id, null)\n}"),
    Form("member", Fate.OTHER, 2, "fun NAME(cache: Cache, id: String?): Document = with(cache) { OLD(id, null) }"),
    Form("overload", Fate.OTHER, 1, "fun NAME(number: Int): Document = OLD(number, null)"),
    Form("local", Fate.OTHER, 1,
         "fun NAME(id: String?): Document {\n    fun OLD(key: String?, spare: Document?) = spare ?: Document(key ?: \"local\")\n"
         "    return OLD(id, null)\n}"),
    Form("mock", Fate.OTHER, 1, "fun NAME(id: String?): Document = shop.mock.OLD(id, null)"),
)


def old(verb: str) -> str:
    return f"{verb}Document"


@dataclass(frozen=True)
class Placed:
    """One use in the written project."""

    verb: str
    form: Form
    path: str
    line: int
    function: str

    @property
    def site(self) -> str:
        return f"{self.path}:{self.line}"


@dataclass(frozen=True)
class Project:
    files: Mapping[str, str]
    uses: tuple[Placed, ...]

    def sites(self, verb: str, *fates: Fate) -> frozenset[str]:
        return frozenset(u.site for u in self.uses if u.verb == verb and u.form.fate in fates)


def _library() -> dict[str, str]:
    legacy = "\n\n".join(
        f"""@OptIn(ExperimentalContracts::class)
fun {old(v)}(id: String?, fallback: Document? = null): Document {{
    contract {{ returns() implies (id != null) }}
    requireNotNull(id)
    return fallback ?: Document(id)
}}

fun {old(v)}(number: Int, fallback: Document?): Document = fallback ?: Document(number.toString())"""
        for v in VERBS
    )
    members = "\n".join(f"    fun {old(v)}(id: String?, fallback: Document?): Document = fallback ?: Document(id ?: name)" for v in VERBS)
    mocks = "\n".join(f'fun {old(v)}(id: String?, fallback: Document?): Document = fallback ?: Document(id ?: "mock")' for v in VERBS)
    api = "\n\n".join(f'fun {v}(key: Key): Document = Document(requireNotNull(key.value))' for v in VERBS)
    main = "app/src/main/kotlin/shop"
    return {
        "settings.gradle.kts": 'rootProject.name = "replacement"\n\ndependencyResolutionManagement {\n    repositories { mavenCentral() }\n}\n\ninclude("app")\n',
        "build.gradle.kts": 'plugins { kotlin("jvm") version "2.5.0" apply false }\n',
        "app/build.gradle.kts": 'plugins { kotlin("jvm") }\n',
        ".gitignore": ".gradle/\n.kotlin/\nbuild/\n",
        f"{main}/model/Model.kt": """package shop.model

class Document(val title: String, val parent: String? = null)

class Shop(val isOpen: Boolean)

class Shelf(val name: String)

class Cache(val name: String) {
"""
        + members
        + """
}

val NONE: Document? = null

fun describe(document: Document, id: String): String = "${document.title} for $id"

fun describe(document: Document, id: Any?): String = "${document.title} for an unknown reader: $id"
""",
        f"{main}/legacy/Documents.kt": "package shop.legacy\n\nimport kotlin.contracts.ExperimentalContracts\n"
        "import kotlin.contracts.contract\nimport shop.model.Document\n\n" + legacy + "\n",
        f"{main}/api/Api.kt": "package shop.api\n\nimport shop.model.Document\n\nclass Key(val value: String?)\n\n" + api + "\n",
        f"{main}/mock/Mocks.kt": "package shop.mock\n\nimport shop.model.Document\n\n" + mocks + "\n",
    }


def project() -> Project:
    """The whole project. The same seed always gives the same files."""
    generator = random.Random(SEED)
    blocks = [(verb, form) for verb in VERBS for form in FORMS for _ in range(form.copies)]
    generator.shuffle(blocks)
    files, uses = _library(), []
    for number in range(FILES):
        # The spread is even, so each case needs each file.
        held = blocks[number::FILES]
        path = f"{SOURCES}/Desk{number + 1}.kt"
        verbs = sorted({verb for verb, _ in held})
        lines = ["package shop.app", "", *(f"import shop.legacy.{old(v)}" for v in verbs),
                 *(f"import shop.legacy.{old(v)} as {v}Entry" for v in verbs),
                 "import shop.model.Cache", "import shop.model.Document", "import shop.model.NONE", "import shop.model.Shelf",
                 "import shop.model.Shop", "import shop.model.describe"]
        for index, (verb, form) in enumerate(held):
            name = f"desk{number + 1}Task{index + 1}"
            lines.append("")
            for text in form.body.split("\n"):
                text = text.replace("NAME", name).replace("OLD", old(verb)).replace("ALIAS", f"{verb}Entry")
                uses += [Placed(verb, form, path, len(lines) + 1, name) for _ in _SITE.findall(text)]
                lines.append(_SITE.sub("", text))
        files[path] = "\n".join(lines) + "\n"
    return Project(files, tuple(uses))


def write(out: Path) -> Project:
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f"WORKSPACE_NOT_EMPTY: {out}")
    made = project()
    for path, text in made.files.items():
        (out / path).parent.mkdir(parents=True, exist_ok=True)
        (out / path).write_text(text, encoding="utf-8")
    shutil.copy(REPOSITORY / "gradlew", out)
    shutil.copytree(REPOSITORY / "gradle" / "wrapper", out / "gradle" / "wrapper")
    for command in (("init", "-q"), ("add", "."), ("-c", "user.name=eval", "-c", "user.email=eval@example.invalid", "commit", "-qm", "base")):
        subprocess.run(["git", *command], cwd=out, check=True)
    return made


def replaced(text: str, verb: str) -> str:
    """One line with each `OLD(id, null)` in it changed as the rule says. The inner call of a nested one changes first."""
    names = rf"(?:shop\.legacy\.)?(?:{old(verb)}|{verb}Entry)"
    call = re.compile(rf"{names}\((?:(?P<id>(?:[^(),]|\([^()]*(?:\([^()]*\))?\))+), null|fallback = null, id = (?P<named>\w+))\)")
    before = None
    while before != text:
        before = text
        text = call.sub(lambda m: f"shop.api.{verb}(shop.api.Key({m['id'] or m['named']}))", text, count=1)
    return text


def apply(files: Mapping[str, str], uses: Iterable[Placed]) -> dict[str, str]:
    changed = {path: text.split("\n") for path, text in files.items()}
    for use in uses:
        lines = changed[use.path]
        lines[use.line - 1] = replaced(lines[use.line - 1], use.verb)
    return {path: "\n".join(lines) for path, lines in changed.items()}


MARK = "replacement-oracle"


def marked(files: Mapping[str, str]) -> dict[str, str]:
    """The overload that a lost contract selects gives a warning at each call."""
    path = "app/src/main/kotlin/shop/model/Model.kt"
    header = "fun describe(document: Document, id: Any?)"
    return {**files, path: files[path].replace(header, f'@Deprecated("{MARK}") {header}')}


@dataclass(frozen=True)
class Compiled:
    ok: bool
    errors: frozenset[tuple[str, int]]
    moved: frozenset[tuple[str, int]]


def compile_with(workspace: Path, files: Mapping[str, str]) -> Compiled:
    for path, text in files.items():
        (workspace / path).write_text(text, encoding="utf-8")
    run = subprocess.run(["./gradlew", "--offline", "--console=plain", "--no-build-cache", "-Pkotlin.incremental=false",
                          ":app:compileKotlin", "--rerun-tasks"], cwd=workspace, capture_output=True, text=True, check=False)
    found: dict[str, set[tuple[str, int]]] = {"e": set(), "w": set()}
    for raw in (run.stdout + run.stderr).splitlines():
        line = re.match(r"([ew]): file://(\S+?):(\d+):\d+ (.*)$", raw)
        if line and (line[1] == "e" or MARK in line[4]):
            found[line[1]].add((Path(line[2]).relative_to(workspace.resolve()).as_posix(), int(line[3])))
    if run.returncode != 0 and not found["e"]:
        raise SystemExit("COMPILE_UNKNOWN: " + (run.stdout + run.stderr)[-2000:])
    return Compiled(run.returncode == 0, frozenset(found["e"]), frozenset(found["w"]))


def _near(use: Placed, places: Iterable[tuple[str, int]]) -> bool:
    """Whether the compiler named the function that holds the use. No form is longer than five lines."""
    return any(path == use.path and use.line <= line <= use.line + 2 for path, line in places)


def verify(workspace: Path) -> list[str]:
    """Each statement of the expected answer that the compiler does not confirm."""
    made = project()
    base = marked(made.files)
    try:
        before = compile_with(workspace, base)
        if not before.ok:
            return [f"the project does not compile: {sorted(before.errors)}"]
        change = [u for u in made.uses if u.form.fate is Fate.CHANGE]
        after = compile_with(workspace, apply(base, change))
        problems = [f"a change breaks {place}" for place in sorted(after.errors | (after.moved - before.moved))]
        # An error can hide the warnings of its module, so the uses that move silently are compiled apart.
        stay = [u for u in made.uses if u.form.fate is Fate.STAY_BY_COMPILER]
        silent = [u for u in stay if u.form.name == "contract-overload"]
        loud = compile_with(workspace, apply(base, [u for u in stay if u not in silent]))
        problems += [f"{u.site} does not fail to compile" for u in stay if u not in silent and not _near(u, loud.errors)]
        quiet = compile_with(workspace, apply(base, silent))
        problems += [f"{u.site} still selects the same overload" for u in silent if not _near(u, quiet.moved - before.moved)]
        return problems + [f"unexpected error {e}" for e in sorted(quiet.errors)]
    finally:
        for path, text in made.files.items():
            (workspace / path).write_text(text, encoding="utf-8")


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("write").add_argument("--out", type=Path, required=True)
    commands.add_parser("verify").add_argument("--workspace", type=Path, required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "write":
        made = write(arguments.out)
        print(f"files={len(made.files)} uses={len(made.uses)}")
        return 0
    problems = verify(arguments.workspace)
    print("\n".join(problems) or "CONFIRMED: the compiler agrees with each expected use")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
