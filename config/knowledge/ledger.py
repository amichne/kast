"""Run the pinned Slopsentral claim ledger over this repository, with its site pages included.

`uv run --locked --project config/knowledge python config/knowledge/ledger.py check`

The ledger reads claims from the front matter of `.md` files. The pages of the documentation website are `.mdx` files
and hold their claims in the same way, so three functions of the ledger are replaced here. Each replacement delegates
to the ledger's own code, and none of them changes how a claim is judged.
"""

from __future__ import annotations

import hashlib
import importlib.util
import sys
import urllib.request
from collections.abc import Callable
from enum import Enum
from pathlib import Path, PurePosixPath
from types import ModuleType
from typing import Protocol

REPOSITORY = Path(__file__).resolve().parents[2]
REVISION = "8d3921e45193745cdd36a6868e7f1999080bfa8b"
SHA256 = "0344c09ed8090323c74bf568b0224bc800a71046a060dd0d980e442203ede742"
SOURCE = (
    f"https://raw.githubusercontent.com/amichne/slopsentral/{REVISION}"
    "/source/skills/code-knowledge-base/scripts/knowledge_ledger.py"
)


class LedgerError(Exception):
    """The pinned ledger is absent or is not the file that this repository reviewed."""


class Tree(Protocol):
    """The part of the ledger's file tree that this module reads."""

    def files(self) -> frozenset[str]: ...

    def generated(self, path: str) -> bool: ...


class Replaced(Enum):
    """The functions of the ledger that decide which files hold claims."""

    MARKDOWN = "markdown"
    LEDGERS = "ledgers"
    PARSE_LEDGER = "parse_ledger"


def verified(data: bytes) -> bytes:
    digest = hashlib.sha256(data).hexdigest()
    if digest != SHA256:
        raise LedgerError(f"LEDGER_CHANGED: expected SHA-256 {SHA256}, and found {digest}")
    return data


def fetched(cache: Path) -> Path:
    """The pinned script. Its name holds the digest, and each use checks the content again."""
    script = cache / f"knowledge_ledger_{SHA256[:16]}.py"
    if script.is_file():
        verified(script.read_bytes())
        return script
    try:
        with urllib.request.urlopen(SOURCE, timeout=60) as reply:  # noqa: S310 -- a constant https URL
            data = verified(reply.read())
    except OSError as error:
        raise LedgerError(f"LEDGER_UNAVAILABLE: {SOURCE}: {error}") from error
    cache.mkdir(parents=True, exist_ok=True)
    partial = script.with_suffix(".partial")
    partial.write_bytes(data)
    partial.replace(script)
    return script


def site_page(path: str) -> bool:
    return PurePosixPath(path).suffix == ".mdx"


def imported(script: Path) -> ModuleType:
    spec = importlib.util.spec_from_file_location("knowledge_ledger", script)
    if spec is None or spec.loader is None:
        raise LedgerError(f"LEDGER_UNREADABLE: {script}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def with_site_pages(module: ModuleType) -> ModuleType:
    """Let the ledger read `.mdx` pages as it reads `.md` pages."""
    absent = [name.value for name in Replaced if not callable(getattr(module, name.value, None))]
    if absent:
        raise LedgerError(f"LEDGER_HAS_NO: {', '.join(absent)}")
    markdown = getattr(module, Replaced.MARKDOWN.value)
    ledgers = getattr(module, Replaced.LEDGERS.value)
    parse_ledger = getattr(module, Replaced.PARSE_LEDGER.value)

    def every_page(path: str) -> bool:
        return site_page(path) or markdown(path)

    def every_ledger(tree: Tree) -> list[str]:
        pages = [path for path in tree.files() if site_page(path) and not tree.generated(path)]
        return sorted([*ledgers(tree), *pages])

    def parsed(path: str, text: str, *, start: int = 1) -> object:
        # The ledger calls this function again for the claims inside the front matter, and then `start` is above 1.
        if site_page(path) and start == 1:
            return module.embedded_ledger(path, text.encode())
        return parse_ledger(path, text, start=start)

    replacements: dict[Replaced, Callable[..., object]] = {
        Replaced.MARKDOWN: every_page,
        Replaced.LEDGERS: every_ledger,
        Replaced.PARSE_LEDGER: parsed,
    }
    for name, replacement in replacements.items():
        setattr(module, name.value, replacement)
    return module


def main(arguments: list[str], repository: Path = REPOSITORY) -> int:
    try:
        module = with_site_pages(imported(fetched(REPOSITORY / "build/knowledge")))
    except LedgerError as error:
        print(error, file=sys.stderr)
        return 2
    return module.main(["--repo", str(repository), *arguments])


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
