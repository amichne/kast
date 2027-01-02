"""Check where a person can read about Kast, and where each link of those pages goes.

People read two things: `README.md` and the pages of the documentation website. Every other Markdown file is a guide
for agents, text that ships in the agent plugin, or a copy of another project's file. This check fails for each file
that is none of these, so a new page cannot appear beside the website.

`uv run --locked --project config/knowledge python config/knowledge/surfaces.py`
"""

from __future__ import annotations

import json
import re
import subprocess
import sys
from collections.abc import Iterator
from dataclasses import dataclass
from enum import Enum, StrEnum
from pathlib import Path, PurePosixPath
from typing import TypeGuard
from urllib.parse import unquote, urlsplit

import yaml
from markdown_it import MarkdownIt
from markdown_it.token import Token

REPOSITORY = Path(__file__).resolve().parents[2]
README = "README.md"
SITE = "docs/public"
HOST = "kast.michne.com"
PROSE_SUFFIXES = frozenset(
    {
        ".md",
        ".mdx",
        ".markdown",
        ".mdc",
        ".html",
        ".htm",
        ".rst",
        ".adoc",
        ".asciidoc",
        ".org",
        ".pdf",
        ".docx",
        ".ipynb",
    }
)
PLUGIN_TREES = ("agent-tools/", ".agents/skills/", ".claude/skills/")
VENDORED = frozenset({"config/kotlin-semantic-coverage/upstream/Readme.md"})
# The three actions that only GitHub can do. A page of the site can link to them. Nothing else can go on this list
# without a reason that a reader of the site would accept.
GITHUB_ACTIONS = frozenset(
    {
        "https://github.com/amichne/kast",
        "https://github.com/amichne/kast/issues",
        "https://github.com/amichne/kast/security/advisories/new",
    }
)


class Reader(Enum):
    """Who reads a file. The last case has no allowed place."""

    PERSON = "the README or a page of the site"
    AGENT = "a guide for agents"
    PLUGIN = "text that ships in the agent plugin"
    VENDORED = "a copy of another project's file"
    NOBODY = "no allowed reader"


class Kind(StrEnum):
    STRAY_PAGE = "STRAY_PAGE"
    GUIDE_WITHOUT_TYPE = "GUIDE_WITHOUT_TYPE"
    PAGE_NOT_IN_NAVIGATION = "PAGE_NOT_IN_NAVIGATION"
    PAGE_ABSENT = "PAGE_ABSENT"
    LINK_LEAVES_THE_SITE = "LINK_LEAVES_THE_SITE"
    LINK_TARGET_ABSENT = "LINK_TARGET_ABSENT"
    REDIRECT_HIDES_A_PAGE = "REDIRECT_HIDES_A_PAGE"
    NOTHING_READ = "NOTHING_READ"


@dataclass(frozen=True, slots=True, order=True)
class Fault:
    kind: Kind
    path: str
    detail: str


@dataclass(frozen=True, slots=True)
class Page:
    """One page that a person reads: its links with their lines, and the anchors that a link can name."""

    links: tuple[tuple[int, str], ...]
    anchors: frozenset[str]


@dataclass(frozen=True, slots=True)
class Site:
    pages: dict[str, Page]
    assets: frozenset[str]


# Files


def tracked(repository: Path) -> tuple[str, ...]:
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],  # noqa: S607
        cwd=repository,
        capture_output=True,
        check=True,
    )
    names = listed.stdout.decode().split("\0")
    return tuple(sorted(name for name in names if name and (repository / name).is_file()))


def reader(path: str) -> Reader:
    parts = PurePosixPath(path)
    if path == README or (str(parts.parent) == SITE and parts.suffix == ".mdx"):
        return Reader.PERSON
    if parts.name == "AGENTS.md":
        return Reader.AGENT
    if path.startswith(PLUGIN_TREES):
        # An agent loads the skill and its references. Only a person opens a README.
        return Reader.NOBODY if parts.stem.lower() == "readme" else Reader.PLUGIN
    if str(parts.parent) == "guidance" and parts.suffix == ".md":
        return Reader.AGENT
    if path in VENDORED:
        return Reader.VENDORED
    return Reader.NOBODY


_FRONT = re.compile(r"\A---\r?\n(.*?\r?\n)---\r?\n", re.DOTALL)


def has_type(text: str) -> bool:
    """Whether the guide is an Open Knowledge Format concept, which can hold claims."""
    header = _FRONT.match(text)
    if header is None:
        return False
    try:
        fields: object = yaml.safe_load(header[1])
    except yaml.YAMLError:
        return False
    if not _mapping(fields):
        return False
    declared = fields.get("type")
    return isinstance(declared, str) and bool(declared.strip())


# Pages

_ATTRIBUTE = re.compile(r"""\b(?:href|src)=(?:"([^"]*)"|'([^']*)'|\{\s*["'`]([^"'`]*)["'`]\s*\})""")
_ANCHOR = re.compile(r"""\bid=["']([^"']+)["']""")
_BARE_URL = re.compile(r"\bhttps?://[^\s<>\"'`)\]}]+")


def _tokens(tokens: list[Token], line: int = 1) -> Iterator[tuple[int, Token]]:
    for token in tokens:
        here = token.map[0] + 1 if token.map is not None else line
        yield here, token
        yield from _tokens(token.children or [], here)


def _slug(text: str) -> str:
    # Mintlify keeps letters, digits and hyphens. It drops an apostrophe.
    return re.sub(r"[^\w\- ]", "", text.strip().lower()).replace(" ", "-")


def page(text: str) -> Page:
    """Read the links of a page. Code is not a link, so an install command can hold a URL."""
    header = _FRONT.match(text)
    skipped = header[0].count("\n") if header else 0
    body = text[header.end() :] if header else text
    links: list[tuple[int, str]] = []
    anchors: set[str] = set()
    tokens = MarkdownIt("commonmark").enable("table").parse(_without_component_indent(body))
    for line, token in _tokens(tokens):
        here = line + skipped
        match token.type:
            case "text":
                links += [(here, url) for url in _BARE_URL.findall(token.content)]
            case "html_block" | "html_inline":
                values = [
                    next(part for part in groups if part)
                    for groups in _ATTRIBUTE.findall(token.content)
                    if any(groups)
                ]
                links += [(here, value) for value in values]
                links += [
                    (here, url) for url in _BARE_URL.findall(token.content) if url not in values
                ]
                anchors |= set(_ANCHOR.findall(token.content))
            case _:
                target = token.attrGet("href") or token.attrGet("src")
                if isinstance(target, str):
                    links.append((here, target))
    headings = {
        _slug(match)
        for match in re.findall(r"^\s*#{1,6} +(.+?)\s*$", _without_code(body), re.MULTILINE)
    }
    return Page(tuple(links), frozenset(headings | anchors))


def _without_code(body: str) -> str:
    return re.sub(r"^\s*```.*?^\s*```", "", body, flags=re.DOTALL | re.MULTILINE)


def _without_component_indent(body: str) -> str:
    """MDX indents the content of a component. Markdown reads four spaces as code, which would hide a link."""
    lines: list[str] = []
    fence = False
    for line in body.splitlines():
        if line.lstrip().startswith("```"):
            fence = not fence
            lines.append(line.lstrip())
        else:
            lines.append(line if fence else line.lstrip())
    return "\n".join(lines) + "\n"


# The site


def _mapping(value: object) -> TypeGuard[dict[str, object]]:
    return isinstance(value, dict)


def _sequence(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


def _strings(value: object, key: str = "") -> Iterator[tuple[str, str]]:
    if isinstance(value, str):
        yield key, value
    elif _mapping(value):
        for name, item in value.items():
            yield from _strings(item, name)
    elif _sequence(value):
        for item in value:
            yield from _strings(item, key)


def route(name: str) -> str:
    return "/" if name == "index" else f"/{name}"


def absent(target: str, site: Site) -> bool:
    """Whether a root-relative link names no page, anchor or file of the site."""
    parts = urlsplit(target)
    path, anchor = unquote(parts.path) or "/", unquote(parts.fragment)
    found = site.pages.get(path if path == "/" else path.rstrip("/"))
    if found is None:
        return path not in site.assets
    return bool(anchor) and anchor not in found.anchors


def link_fault(path: str, line: int, target: str, site: Site) -> Fault | None:
    """The one rule for a link that a person can follow."""
    place = f"line {line}: {target}"
    if path == README:
        prefix = f"https://{HOST}"
        if not target.startswith(f"{prefix}/"):
            return Fault(Kind.LINK_LEAVES_THE_SITE, path, place)
        return (
            Fault(Kind.LINK_TARGET_ABSENT, path, place)
            if absent(target.removeprefix(prefix), site)
            else None
        )
    if target in GITHUB_ACTIONS:
        return None
    if target.startswith("#"):
        target = f"{route(PurePosixPath(path).stem)}{target}"
    if not target.startswith("/") or target.startswith("//"):
        return Fault(Kind.LINK_LEAVES_THE_SITE, path, place)
    return Fault(Kind.LINK_TARGET_ABSENT, path, place) if absent(target, site) else None


def navigation_faults(document: dict[str, object], site: Site) -> Iterator[Fault]:
    name = f"{SITE}/docs.json"
    listed = {route(value) for key, value in _strings(document.get("navigation")) if key == "pages"}
    for missing in sorted(listed - site.pages.keys()):
        yield Fault(Kind.PAGE_ABSENT, name, missing)
    for hidden in sorted(site.pages.keys() - listed):
        yield Fault(Kind.PAGE_NOT_IN_NAVIGATION, name, hidden)
    for key, value in _strings(
        {field: item for field, item in document.items() if field not in {"$schema", "navigation"}}
    ):
        if key == "source":
            if value in site.pages:
                yield Fault(Kind.REDIRECT_HIDES_A_PAGE, name, value)
        elif value.startswith(("/", "http://", "https://")):
            fault = link_fault(name, 0, value, site)
            if fault is not None:
                yield fault
        else:
            for _, target in page(value).links:
                fault = link_fault(name, 0, target, site)
                if fault is not None:
                    yield fault


def check(repository: Path) -> tuple[int, tuple[Fault, ...]]:
    """The number of files that the check read, and each fault."""
    faults: list[Fault] = []
    people: dict[str, Page] = {}
    names = tracked(repository)
    prose = [name for name in names if PurePosixPath(name).suffix.lower() in PROSE_SUFFIXES]
    for name in prose:
        match reader(name):
            case Reader.PERSON:
                people[name] = page((repository / name).read_text(encoding="utf-8"))
            case Reader.AGENT:
                if not has_type((repository / name).read_text(encoding="utf-8")):
                    faults.append(
                        Fault(Kind.GUIDE_WITHOUT_TYPE, name, "its front matter has no `type`")
                    )
            case Reader.PLUGIN | Reader.VENDORED:
                pass
            case Reader.NOBODY:
                faults.append(
                    Fault(
                        Kind.STRAY_PAGE,
                        name,
                        f"people read {README} and {SITE}/*.mdx; agents read AGENTS.md and guidance/",
                    )
                )
    site = Site(
        {
            route(PurePosixPath(name).stem): value
            for name, value in people.items()
            if name != README
        },
        # The source of a page is no address of the website.
        frozenset(
            name.removeprefix(SITE)
            for name in names
            if name.startswith(f"{SITE}/") and not name.endswith(".mdx")
        ),
    )
    if README not in people or not site.pages or not any(value.links for value in people.values()):
        faults.append(
            Fault(Kind.NOTHING_READ, SITE, "the check found no README, no page or no link")
        )
    for name, value in people.items():
        for line, target in value.links:
            fault = link_fault(name, line, target, site)
            if fault is not None:
                faults.append(fault)
    document: object = json.loads((repository / SITE / "docs.json").read_text(encoding="utf-8"))
    if _mapping(document):
        faults += navigation_faults(document, site)
    else:
        faults.append(Fault(Kind.NOTHING_READ, f"{SITE}/docs.json", "it holds no object"))
    return len(prose), tuple(sorted(faults))


def main() -> int:
    read, faults = check(REPOSITORY)
    for fault in faults:
        print(f"{fault.kind.value}: {fault.path}: {fault.detail}")
    if not faults:
        print(f"surfaces: {read} files, no fault")
    return 1 if faults else 0


if __name__ == "__main__":
    sys.exit(main())
