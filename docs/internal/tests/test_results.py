import json
from pathlib import Path

import pytest

import results

PAGE = (
    'Kast found <span data-result="uses.exact">2,107</span> with '
    'Kast <span data-result="uses.kast">1.0.2</span>.'
    '<span data-result-claim="uses.wrong = 0"> None was wrong.</span>\n'
)


def repository(
    root: Path, *, exact: int = 2110, wrong: int = 0, report: str, page: str = PAGE
) -> Path:
    document = {
        "format": 1,
        "runs": {
            "uses": {
                "kast": "1.0.3",
                "date": "2027-01-04",
                "report": "report.md",
                "figures": {
                    "exact": {"value": exact, "unit": "lists", "evidence": "{} exact"},
                    "wrong": {"value": wrong, "unit": "lists", "evidence": "{} wrong"},
                },
            }
        },
    }
    (root / "docs/public").mkdir(parents=True)
    (root / "docs/results.json").write_text(json.dumps(document))
    (root / "report.md").write_text(report)
    (root / "README.md").write_text("# Kast\n")
    (root / "docs/public/answers.mdx").write_text(page)
    return root


def test_a_new_result_reaches_the_page_by_its_key(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = repository(tmp_path, report="Kast 1.0.3: 2,110 exact, 0 wrong.")
    assert results.main(root, []) == 1
    assert "docs/public/answers.mdx: run" in capsys.readouterr().out
    assert results.main(root, ["--write"]) == 0
    page = (root / "docs/public/answers.mdx").read_text()
    assert '"uses.exact">2,110<' in page
    assert '"uses.kast">1.0.3<' in page
    assert results.main(root, []) == 0


def test_a_claim_that_a_new_result_breaks_needs_an_author(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = repository(tmp_path, wrong=1, report="Kast 1.0.3: 2,110 exact, 1 wrong.")
    assert results.main(root, ["--write"]) == 1
    assert "rewrite the claim that needs uses.wrong = 0" in capsys.readouterr().out


@pytest.mark.parametrize(
    ("exact", "wrong", "report"),
    [
        (2110, 0, "12,110 exact, 10 wrong."),
        (0, 2110, "2,110 exact, 0 wrong."),
        (2110, 0, "2,110 exact, 0 wrong. An older run: 2,110 exact, 0 wrong."),
    ],
    ids=["part of a longer number", "swapped figures", "two places"],
)
def test_a_figure_must_be_at_one_place_in_its_report(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], exact: int, wrong: int, report: str
) -> None:
    root = repository(tmp_path, exact=exact, wrong=wrong, report=f"Kast 1.0.3: {report}")
    assert results.main(root, ["--write"]) == 1
    output = capsys.readouterr().out
    assert f"report.md does not hold uses.exact once as: {exact:,} exact" in output
    assert f"report.md does not hold uses.wrong once as: {wrong:,} wrong" in output


@pytest.mark.parametrize(
    ("page", "problem"),
    [
        ('<span data-result="uses.absent">1</span>', "has no uses.absent"),
        ('<span data-result="uses.exact">**2,110**</span>', None),
        ("<span data-result={key}>1</span>", "write a marker as"),
        ('<span data-result-claim="uses.kast = 0">x</span>', "cannot compare uses.kast with 0"),
    ],
)
def test_a_marker_that_the_page_cannot_resolve_rejects(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], page: str, problem: str | None
) -> None:
    root = repository(tmp_path, report="Kast 1.0.3: 2,110 exact, 0 wrong.", page=page)
    assert results.main(root, ["--write"]) == (1 if problem else 0)
    if problem:
        assert problem in capsys.readouterr().out


def test_the_repository_pages_hold_the_current_results() -> None:
    assert results.main(results.ROOT, []) == 0
