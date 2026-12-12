"""Generate a read-only context map from a trusted checkout. Python 3.12+."""

import argparse
import json
import re
import subprocess
import sys
import textwrap
import tomllib
from collections import Counter
from collections.abc import Iterator
from dataclasses import dataclass, replace
from enum import StrEnum
from pathlib import Path, PurePosixPath

HERE = Path(__file__).resolve().parent
COMPACT_LINES = 100
MAP_LINES = 200
MAP_BYTES = 20_000
STARTER_LINES = 48
STARTER_BYTES = 4000
TASK_LINES = 24
READ_BYTES = 1792
READ_TOKENS = 384


class Reason(StrEnum):
    TAG = "invalid tag"
    TOKENIZER = "tokenizer unavailable"
    SOURCE = "invalid source"
    HEADER = "invalid heading"
    DUPLICATE = "duplicate address"
    UNKNOWN = "unknown address"
    BUDGET = "budget exceeded"


@dataclass(frozen=True)
class Rejection:
    reason: Reason
    location: str


@dataclass(frozen=True)
class Section:
    slug: str
    level: int
    start: int
    stop: int
    source_only: bool = False
    tags: tuple[str, ...] = ()
    declared: tuple[str, ...] = ()


TAG = re.compile(r"[a-z][a-z0-9_-]*(?:/[a-z0-9_-]+)*")


def section_tags(
    path: str, lines: tuple[str, ...], start: int, sections: tuple[Section, ...], skill: bool
) -> tuple[Section, ...] | Rejection:
    """A closer heading replaces only the namespaces it declares."""
    defaults = []
    found_tags = False
    for i in range(1, start):
        if not lines[i].startswith("tags:"):
            continue
        if found_tags:
            return Rejection(Reason.TAG, f"{path}:{i + 1}")
        found_tags = True
        raw = lines[i][5:].strip()
        if raw.startswith("[") and raw.endswith("]"):
            defaults.extend(raw[1:-1].split(",") if raw[1:-1].strip() else [])
        elif not raw:
            for line in lines[i + 1 : start]:
                if not line.lstrip().startswith("- "):
                    break
                defaults.append(line.lstrip()[2:])
        else:
            return Rejection(Reason.TAG, f"{path}:{i + 1}")
    base = {tag.strip().strip("\"'").lower() for tag in defaults}
    if any(not TAG.fullmatch(tag) for tag in base):
        return Rejection(Reason.TAG, path)
    if not skill and not any(t.split("/")[0] == "kind" for t in base):
        base.add("kind/guide" if PurePosixPath(path).name == "AGENTS.md" else "kind/reference")
    stack = [base]
    result = []
    for item in sections:
        del stack[item.level :]
        local = set()
        i = item.start + 1
        if i < item.stop and lines[i].startswith("#"):
            for word in lines[i].split():
                tag = word[1:].lower()
                if not word.startswith("#") or not TAG.fullmatch(tag) or tag in local:
                    return Rejection(Reason.TAG, f"{path}:{i + 1}")
                local.add(tag)
        if skill and not any(t.split("/")[0] == "kind" for t in local):
            kind = {1: "skill", 2: "task", 3: item.slug.split("-")[0]}[item.level]
            local.add("kind/" + kind)
        names = {t.split("/")[0] for t in local}
        inherited = {t for t in stack[-1] if t.split("/")[0] not in names}
        effective = inherited | local
        stack.append(effective)
        result.append(replace(item, tags=tuple(sorted(effective)), declared=tuple(sorted(local))))
    return tuple(result)


@dataclass(frozen=True)
class TagLimits:
    max_tags: int = 64
    per_section: int = 8
    page_size: int = 12


def tag_page(rows: list[str], limit: int, offset: int) -> str | Rejection:
    if not 1 <= limit <= 100 or offset < 0 or (offset and offset >= len(rows)):
        return Rejection(Reason.BUDGET, "limit 1–100 and offset within results required")
    end = min(offset + limit, len(rows))
    summary = f"{offset + 1 if end > offset else 0}–{end} of {len(rows)}"
    if end < len(rows):
        summary += f" | next --offset {end}"
    return bounded([summary, *rows[offset:end]])


@dataclass(frozen=True)
class Document:
    path: str
    lines: tuple[str, ...]
    sections: tuple[Section, ...]

    def lead(self, item: Section) -> str:
        first = item.start + 1
        if first < item.stop and self.lines[first].startswith("#"):
            first += 1
        return "\n".join((self.lines[item.start], *self.lines[first : item.stop])).rstrip()

    def read(self, slug: str) -> str | Rejection:
        # Each node owns only its lead, up to the very next heading.
        chain: list[Section] = []
        for section in self.sections:
            del chain[section.level - 1 :]
            chain.append(section)
            if section.slug == slug:
                if section.source_only:
                    return Rejection(
                        Reason.BUDGET,
                        f"{self.path}#{slug} (source only, lines {section.start + 1}-{section.stop})",
                    )
                return "\n\n".join(self.lead(item) for item in chain)
        return Rejection(Reason.UNKNOWN, f"{self.path}#{slug}")

    def field(self, name: str) -> str:
        if self.lines[0] != "---":
            return ""
        values = [
            line.split(": ", 1)[1].strip().strip('"')
            for line in self.lines[1 : self.lines.index("---", 1)]
            if line.startswith(name + ": ")
        ]
        return values[0] if len(values) == 1 else ""


def parse(path: str, text: str, *, skill: bool = False) -> Document | Rejection:
    lines = tuple(text.splitlines())
    start = 0
    if lines[:1] == ("---",):
        if "---" not in lines[1:]:
            return Rejection(Reason.SOURCE, path)
        start = lines.index("---", 1) + 1
    fence = ""
    headings: list[tuple[str, int, int]] = []
    seen = set()
    examples = set()
    for index in range(start, len(lines)):
        line = lines[index]
        if fence:
            if re.fullmatch(r" {0,3}" + fence + fence[0] + r"*[ \t]*", line):
                fence = ""
            continue
        if match := re.match(r" {0,3}(`{3,}|~{3,})", line):
            if skill and (not headings or headings[-1][0] not in examples):
                return Rejection(Reason.HEADER, f"{path}:{index + 1}")
            fence = match[1]
            continue
        if not (match := re.fullmatch(r" {0,3}(#+)(?:[ \t]+(.*))?", line)):
            continue
        level = len(match[1])
        slug = re.sub("[^a-z0-9]+", "-", (match[2] or "").lower()).strip("-")
        location = f"{path}:{index + 1}"
        previous = headings[-1][1] if headings else 0
        if not slug or level > min(3, previous + 1) or (skill and level == 1 and headings):
            return Rejection(Reason.HEADER, location)
        if skill and level == 3:
            label = re.fullmatch(r"(Example|Details) — (.+)", match[2] or "")
            if not label or not re.search("[a-zA-Z0-9]", label[2]):
                return Rejection(Reason.HEADER, location)
            if label[1] == "Example":
                examples.add(slug)
        if slug in seen:
            return Rejection(Reason.DUPLICATE, location)
        headings.append((slug, level, index))
        seen.add(slug)
    if fence or not headings or any(line.strip() for line in lines[start : headings[0][2]]):
        return Rejection(Reason.HEADER, path)
    ends = [h[2] for h in headings[1:]] + [len(lines)]
    sections = tuple(Section(*h, end) for h, end in zip(headings, ends, strict=True))
    tagged = section_tags(path, lines, start, sections, skill)
    if isinstance(tagged, Rejection):
        return tagged
    doc = Document(path, lines, tagged)
    if skill:
        for item in sections:
            if len(doc.lead(item).splitlines()) == 1:
                return Rejection(Reason.HEADER, f"{path}#{item.slug}")
            body = doc.read(item.slug)
            if isinstance(body, Rejection):
                return body
            if item.stop - item.start > TASK_LINES or len(body.encode()) + 1 > READ_BYTES:
                return Rejection(Reason.BUDGET, f"{path}#{item.slug}")
    return doc


def count_tokens(bodies: list[str]) -> list[int] | Rejection:
    try:
        counts = subprocess.run(
            ["node", str(HERE / "tokens.cjs")],
            input=json.dumps(bodies).encode(),
            capture_output=True,
            check=True,
            timeout=30,
        ).stdout.splitlines()
        if len(counts) == len(bodies) and all(n.isdigit() for n in counts):
            return [int(n) for n in counts]
    except (OSError, subprocess.SubprocessError, ValueError):
        pass
    return Rejection(
        Reason.TOKENIZER, "run npm ci --ignore-scripts --prefix experiments/context-map"
    )


def validate_reads(documents: list[Document], skills: set[str]) -> list[Document] | Rejection:
    # Admit complete responses once, including the newline written by the CLI.
    bodies = []
    for doc in documents:
        for section in doc.sections:
            body = doc.read(section.slug)
            if isinstance(body, Rejection):
                return body
            bodies.append(body + "\n")
    counts = count_tokens(bodies)
    if isinstance(counts, Rejection):
        return counts
    sizes = iter(zip(bodies, counts, strict=True))
    admitted = []
    for doc in documents:
        sections = []
        for item in doc.sections:
            body, tokens = next(sizes)
            size = len(body.encode())
            over = size > READ_BYTES or tokens > READ_TOKENS
            if over and doc.path in skills:
                return Rejection(
                    Reason.BUDGET, f"{doc.path}#{item.slug} ({tokens} tokens, {size} bytes)"
                )
            sections.append(replace(item, source_only=over))
        admitted.append(replace(doc, sections=tuple(sections)))
    return admitted


def map_address(address: str) -> str:
    # GitHub removes the em dash in "Example — Title" but keeps both spaces.
    return re.sub(r"#(example|details)--", r"#\1-", address, count=1)


@dataclass(frozen=True)
class Catalog:
    guides: tuple[Document, ...]
    plugins: tuple[str, ...]
    documents: tuple[Document, ...]

    limits: TagLimits = TagLimits()

    def tagged_sections(self) -> Iterator[tuple[str, Section]]:
        for doc in (*self.guides, *self.documents):
            for section in doc.sections:
                yield f"{doc.path}#{section.slug}", section

    def tags(
        self, address: str | None = None, *, limit: int | None = None, offset: int = 0
    ) -> str | Rejection:
        size = self.limits.page_size if limit is None else limit
        if address is not None:
            address = map_address(address)
            for key, section in self.tagged_sections():
                if key == address:
                    return tag_page([f"#{tag}" for tag in section.tags], size, offset)
            return Rejection(Reason.UNKNOWN, address)
        counts = Counter(tag for _, s in self.tagged_sections() for tag in s.tags)
        return tag_page([f"#{tag} {counts[tag]}" for tag in sorted(counts)], size, offset)

    def search(
        self, query: list[str], *, limit: int | None = None, offset: int = 0
    ) -> str | Rejection:
        wanted = {t.removeprefix("#").lower() for t in query}
        if not wanted or any(not TAG.fullmatch(t) for t in wanted):
            return Rejection(Reason.TAG, "use tags such as topic/callers")
        hits = []
        for key, section in self.tagged_sections():
            matched = [
                tag
                for tag in section.tags
                if any(tag == q or tag.startswith(q + "/") for q in wanted)
            ]
            if not matched:
                continue
            # Prefer a direct declaration over its inherited copies.
            direct = any(tag in section.declared for tag in matched)
            exact = any(tag in wanted for tag in matched)
            row = f"{key}  " + " ".join("#" + tag for tag in matched)
            if section.source_only:
                row += " [source only]"
            hits.append((section.source_only, not direct, not exact, section.level, row))
        return tag_page(
            [hit[-1] for hit in sorted(hits)],
            self.limits.page_size if limit is None else limit,
            offset,
        )

    def scope(self, target: str) -> str | Rejection:
        path = PurePosixPath(target)
        if path.is_absolute() or ".." in path.parts or str(path) != target:
            return Rejection(Reason.SOURCE, target)
        return "\n".join(
            guide.path
            for guide in self.guides
            if PurePosixPath(guide.path).parent in (path, *path.parents)
        )

    def read(self, address: str) -> str | Rejection:
        path, _, slug = map_address(address).partition("#")
        for doc in (*self.guides, *self.documents):
            if doc.path == path:
                if "#" not in address:
                    if len(doc.sections) != 1:
                        return Rejection(Reason.UNKNOWN, address)
                    slug = doc.sections[0].slug
                return doc.read(slug)
        return Rejection(Reason.UNKNOWN, address)

    def outline(self, address: str) -> str | Rejection:
        path, separator, slug = map_address(address).partition("#")
        for doc in (*self.guides, *self.documents):
            if doc.path != path:
                continue
            items = doc.sections
            if separator:
                for i, section in enumerate(items):
                    if section.slug == slug:
                        end = i + 1
                        while end < len(items) and items[end].level > section.level:
                            end += 1
                        items = items[i:end]
                        break
                else:
                    return Rejection(Reason.UNKNOWN, address)
            return bounded([path, *(describe(item) for item in items)])
        return Rejection(Reason.UNKNOWN, address)

    def starter(self) -> str | Rejection:
        families = sorted(
            {
                t.split("/")[1]
                for _, section in self.tagged_sections()
                for t in section.tags
                if t.startswith("topic/")
            }
        )
        rows = [
            "# Kast starter",
            "python3 experiments/context-map/context_map.py COMMAND",
            "read FILE#task or read FILE for one topic. outline FILE#task lists examples and details.",
            "scope PATH lists required guides. Read them before editing. map lists all routes.",
            "tags lists counts. tags FILE#slug shows effective tags. search TAG ... matches any tag or descendant.",
            *(wrap("topic/ prefixes — " + " ".join(families)) if families else []),
            *self.plugins,
            "An asterisk marks source only. Omit it from paths. Use outline for line ranges.",
            "## Guides (AGENTS.md#scope at root and under each directory)",
            *wrap(
                " ".join(
                    str(PurePosixPath(g.path).parent)
                    + next(marker(s) for s in g.sections if s.slug == "scope")
                    for g in self.guides
                    if g.path != "AGENTS.md"
                )
            ),
            "## Tasks",
        ]
        for doc in self.documents:
            if len(doc.sections) > 1:
                rows.append(doc.path)
                rows.extend(
                    wrap(" ".join("#" + s.slug + marker(s) for s in doc.sections if s.level <= 2))
                )
        rows.extend(topics(self.documents))
        return bounded(rows, STARTER_LINES, STARTER_BYTES)

    def render(self, compact: bool = False) -> str | Rejection:
        rows = [
            "# Kast context map",
            "Use python3 experiments/context-map/context_map.py from the checkout.",
            "scope PATH lists required guides in reading order. Read each before editing.",
            "read FILE#slug returns shared instructions and the selected section. Use FILE for a single topic.",
            "outline FILE#slug lists child sections. Query examples require issued references.",
            "An asterisk marks source only. Omit it from addresses. Use outline for line ranges.",
            "## Local plugins",
            *self.plugins,
            "## Instructions by scope",
        ]
        for guide in self.guides:
            row = f"{guide.path} — {guide.field('description')}"
            if not compact or guide.path == "AGENTS.md":
                row += " | " + " ".join("#" + s.slug + marker(s) for s in guide.sections)
            rows.append(row)
        rows.append("## Skills and resources")
        for doc in self.documents:
            if len(doc.sections) == 1:
                continue
            rows.append(doc.path)
            if compact:
                rows.extend(wrap(" ".join("#" + s.slug + marker(s) for s in doc.sections)))
            else:
                rows.extend(describe(s) for s in doc.sections)
        if compact:
            rows.extend(topics(self.documents))
        else:
            rows.extend(
                wrap(
                    " ".join(
                        doc.path + marker(doc.sections[0])
                        for doc in self.documents
                        if len(doc.sections) == 1
                    )
                )
            )
        return bounded(rows, COMPACT_LINES if compact else MAP_LINES)


def marker(section: Section) -> str:
    return "*" if section.source_only else ""


def describe(item: Section) -> str:
    return f"{'  ' * (item.level - 1)}#{item.slug} L{item.start + 1}-{item.stop}" + (
        " [source only]" if item.source_only else ""
    )


def topics(documents: tuple[Document, ...]) -> list[str]:
    groups: dict[str, list[str]] = {}
    for doc in documents:
        if len(doc.sections) == 1:
            file = PurePosixPath(doc.path)
            groups.setdefault(str(file.parent), []).append(file.name + marker(doc.sections[0]))
    rows = []
    for directory, files in groups.items():
        rows.append(directory + "/")
        rows.extend(wrap(" ".join(files)))
    return rows


def bounded(
    rows: list[str], limit: int = MAP_LINES, byte_limit: int = MAP_BYTES
) -> str | Rejection:
    if any(not line.isprintable() for line in rows):
        return Rejection(Reason.SOURCE, "non-printable map entry")
    output = "\n".join(rows)
    size = len(output.encode()) + 1
    if len(rows) > limit or size > byte_limit:
        return Rejection(Reason.BUDGET, f"{len(rows)} lines, {size} bytes")
    return output


def wrap(text: str) -> list[str]:
    return [
        "  " + row
        for row in textwrap.wrap(text, 144, break_long_words=False, break_on_hyphens=False)
    ]


def unique_keys(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate key {key}")
        result[key] = value
    return result


def load(root: Path, config: Path) -> Catalog | Rejection:
    settings = tomllib.loads(config.read_text(encoding="utf-8"))
    options = settings.pop("tags", {})
    if (
        not isinstance(options, dict)
        or set(options) - {"max_tags", "per_section", "page_size"}
        or any(type(v) is not int or v < 1 for v in options.values())
    ):
        return Rejection(Reason.SOURCE, "[tags]")
    limits = TagLimits(**options)
    if limits.page_size > 100:
        return Rejection(Reason.SOURCE, "tags.page_size")
    if (
        set(settings) - {"marketplace", "resources", "plugins"}
        or not isinstance(settings.get("marketplace"), str)
        or not isinstance(settings.get("resources"), list)
        or not all(isinstance(r, str) for r in settings["resources"])
        or not isinstance(settings.get("plugins", []), list)
        or not all(isinstance(p, str) for p in settings.get("plugins", []))
    ):
        return Rejection(Reason.SOURCE, str(config))
    raw = subprocess.check_output(["git", "ls-files", "-z", "--", "*.md", "*.json"], cwd=root)
    tracked = sorted(raw.decode().rstrip("\0").split("\0"))

    def source(path: str) -> str:
        file = root / path
        if (
            path not in tracked
            or not re.fullmatch(r"[a-zA-Z0-9._/-]+", path)
            or file.resolve() != file
            or not file.is_file()
        ):
            raise ValueError(f"expected a tracked regular file: {path}")
        return file.read_text(encoding="utf-8")

    guides = []
    for path in sorted(tracked, key=lambda p: (p.count("/"), p)):
        if PurePosixPath(path).name == "AGENTS.md":
            doc = parse(path, source(path))
            if isinstance(doc, Rejection):
                return doc
            if not doc.field("description") or not any(
                s.slug == "scope" and s.level == 2 for s in doc.sections
            ):
                return Rejection(Reason.SOURCE, path)
            guides.append(doc)
    if not guides or guides[0].path != "AGENTS.md":
        return Rejection(Reason.SOURCE, "AGENTS.md")

    plugins = []
    names = set()
    documents = []
    paths = {g.path for g in guides}
    entries = json.loads(source(settings["marketplace"]), object_pairs_hook=unique_keys)["plugins"]
    if not isinstance(entries, list):
        return Rejection(Reason.SOURCE, settings["marketplace"])
    selected = settings.get("plugins", [entry["name"] for entry in entries])
    if len(set(selected)) != len(selected):
        return Rejection(Reason.DUPLICATE, "plugins")
    missing = set(selected) - {entry["name"] for entry in entries}
    if missing:
        return Rejection(Reason.UNKNOWN, min(missing))
    for entry in sorted(entries, key=lambda e: e["name"]):
        name = entry["name"]
        if name not in selected:
            continue
        origin = entry["source"]
        if not re.fullmatch("[a-zA-Z0-9_-]+", name) or name in names or origin["source"] != "local":
            return Rejection(Reason.SOURCE, name)
        names.add(name)
        base = PurePosixPath(origin["path"])
        manifest = json.loads(
            source(str(base / ".codex-plugin/plugin.json")), object_pairs_hook=unique_keys
        )
        if (
            manifest["name"] != name
            or not isinstance(manifest["description"], str)
            or not manifest["description"].strip()
        ):
            return Rejection(Reason.SOURCE, name)
        plugins.append(f"{name} ({base}) — {manifest['description']}")
        if "hooks" in manifest:
            hook = str(base / manifest["hooks"])
            source(hook)
            plugins.append(f"  hooks {hook}")
        if "skills" not in manifest:
            continue
        folder = base / manifest["skills"]
        files = [p for p in tracked if p.startswith(f"{folder}/") and p.endswith(".md")]
        if not files:
            return Rejection(Reason.SOURCE, str(folder))
        for path in files:
            parent = PurePosixPath(path).parent
            if parent.parent != folder or str(parent / "SKILL.md") not in files:
                return Rejection(Reason.SOURCE, path)
            if path in paths:
                return Rejection(Reason.DUPLICATE, path)
            doc = parse(path, source(path), skill=True)
            if isinstance(doc, Rejection):
                return doc
            if path.endswith("/SKILL.md"):
                if doc.field("name") != parent.name or not doc.field("description"):
                    return Rejection(Reason.SOURCE, path)
                plugins.append(f"  skill {path} — {doc.field('description')}")
            documents.append(doc)
            paths.add(path)

    skills = {doc.path for doc in documents}
    for resource in sorted(settings["resources"]):
        matches = [
            p
            for p in tracked
            if p.endswith(".md") and (p == resource or p.startswith(resource + "/"))
        ]
        if not matches:
            return Rejection(Reason.SOURCE, resource)
        for path in matches:
            if path in paths:
                return Rejection(Reason.DUPLICATE, path)
            doc = parse(path, source(path))
            if isinstance(doc, Rejection):
                return doc
            documents.append(doc)
            paths.add(path)
    vocabulary = set()
    for doc in guides + documents:
        for section in doc.sections:
            if len(section.tags) > limits.per_section:
                return Rejection(
                    Reason.BUDGET, f"{doc.path}#{section.slug} exceeds tags.per_section"
                )
            vocabulary.update(section.tags)
    if len(vocabulary) > limits.max_tags:
        return Rejection(Reason.BUDGET, f"{len(vocabulary)} tags exceed tags.max_tags")
    checked = validate_reads(guides + documents, skills)
    if isinstance(checked, Rejection):
        return checked
    return Catalog(
        tuple(checked[: len(guides)]), tuple(plugins), tuple(checked[len(guides) :]), limits
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=HERE / "pilot.toml")
    commands = parser.add_subparsers(dest="action")
    commands.add_parser("map").add_argument("--compact", action="store_true")
    tags = commands.add_parser("tags", help="list effective tags and counts")
    tags.add_argument("address", nargs="?")
    search = commands.add_parser("search", help="match any requested tag or descendant")
    search.add_argument("tags", nargs="+")
    for sub in (tags, search):
        sub.add_argument("--limit", type=int)
        sub.add_argument("--offset", type=int, default=0)
    commands.add_parser("starter")
    commands.add_parser("outline").add_argument("address")
    commands.add_parser("scope").add_argument("path")
    commands.add_parser("read").add_argument("address")
    args = parser.parse_args()
    try:
        catalog = load(HERE.parents[1], args.config)
    except (
        OSError,
        subprocess.CalledProcessError,
        ValueError,
        TypeError,
        KeyError,
        RecursionError,
    ) as error:
        catalog = Rejection(Reason.SOURCE, str(error))
    if isinstance(catalog, Rejection):
        result = catalog
    elif args.action == "tags":
        result = catalog.tags(args.address, limit=args.limit, offset=args.offset)
    elif args.action == "search":
        result = catalog.search(args.tags, limit=args.limit, offset=args.offset)
    elif args.action == "read":
        result = catalog.read(args.address)
    elif args.action == "outline":
        result = catalog.outline(args.address)
    elif args.action in (None, "starter"):
        result = catalog.starter()
    elif args.action == "scope":
        result = catalog.scope(args.path)
    else:
        result = catalog.render(args.action == "map" and args.compact)
    if isinstance(result, Rejection):
        print(f"{result.reason}: {result.location}", file=sys.stderr)
        return 1
    sys.stdout.buffer.write((result + "\n").encode("utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
