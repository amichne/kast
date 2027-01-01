"""The adapter lets the pinned ledger judge the claims of a website page, and refuses any other ledger."""

from __future__ import annotations

import subprocess
from pathlib import Path

import pytest

import ledger

PAGE = """---
title: "Page"
type: Page
x-slopsentral-claims: |
  claim limit "The limit is 30."
    in docs/public/page.mdx#limits
    pins symbol source.py::LIMIT
---

## Limits

The limit is 30.
"""


@pytest.fixture
def repository(tmp_path: Path) -> Path:
    subprocess.run(["git", "init", "--quiet", str(tmp_path)], check=True)
    (tmp_path / "docs/public").mkdir(parents=True)
    (tmp_path / "docs/public/page.mdx").write_text(PAGE)
    (tmp_path / "source.py").write_text("LIMIT = 30\n")
    (tmp_path / "AGENTS.md").write_text("# Guide\n\n[Page](docs/public/page.mdx)\n")
    return tmp_path


def test_a_change_of_the_source_makes_the_page_stale(
    repository: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    assert ledger.main(["check"], repository) == 1
    assert "UNCONFIRMED" in capsys.readouterr().out
    assert ledger.main(["confirm", "limit"], repository) == 0
    assert ledger.main(["check"], repository) == 0
    (repository / "source.py").write_text("LIMIT = 60\n")
    capsys.readouterr()
    assert ledger.main(["check"], repository) == 1
    assert "STALE" in capsys.readouterr().out


def test_a_page_that_loses_its_sentence_is_refused(
    repository: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    ledger.main(["confirm", "limit"], repository)
    page = repository / "docs/public/page.mdx"
    page.write_text(
        PAGE.replace("---\n\n## Limits\n\nThe limit is 30.", "---\n\n## Limits\n\nIt is 60.")
    )
    capsys.readouterr()
    assert ledger.main(["check"], repository) == 1
    assert "DETACHED" in capsys.readouterr().out


def test_retract_removes_the_claim_from_the_page(repository: Path) -> None:
    ledger.main(["confirm", "limit"], repository)
    assert ledger.main(["retract", "limit"], repository) == 0
    assert "claim limit" not in (repository / "docs/public/page.mdx").read_text()


def test_another_ledger_is_refused(tmp_path: Path) -> None:
    script = tmp_path / f"knowledge_ledger_{ledger.SHA256[:16]}.py"
    script.write_text("raise SystemExit(0)\n")
    with pytest.raises(ledger.LedgerError, match="LEDGER_CHANGED"):
        ledger.fetched(tmp_path)


def test_a_ledger_without_a_replaced_function_is_refused(tmp_path: Path) -> None:
    script = tmp_path / "other.py"
    script.write_text("def markdown(path):\n    return False\n")
    with pytest.raises(ledger.LedgerError, match="LEDGER_HAS_NO: ledgers, parse_ledger"):
        ledger.with_site_pages(ledger.imported(script))
