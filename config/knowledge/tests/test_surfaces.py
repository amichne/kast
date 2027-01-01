"""Each wrong page, link or redirect is refused in a copy of the site, and an unchanged copy passes."""

from __future__ import annotations

import json
import shutil
import subprocess
from pathlib import Path

import pytest

import surfaces
from surfaces import Kind, Reader

GUIDE = "---\ntype: Engineering Guide\n---\n\n# Guide\n"


@pytest.fixture
def copy(tmp_path: Path) -> Path:
    subprocess.run(["git", "init", "--quiet", str(tmp_path)], check=True)
    shutil.copy(surfaces.REPOSITORY / "README.md", tmp_path)
    shutil.copytree(surfaces.REPOSITORY / surfaces.SITE, tmp_path / surfaces.SITE)
    (tmp_path / "AGENTS.md").write_text(GUIDE)
    return tmp_path


def kinds(repository: Path) -> set[Kind]:
    return {fault.kind for fault in surfaces.check(repository)[1]}


def append(repository: Path, name: str, text: str) -> None:
    path = repository / name
    path.write_text(path.read_text() + text)


def test_the_repository_passes() -> None:
    read, faults = surfaces.check(surfaces.REPOSITORY)
    assert faults == ()
    assert read > 50


def test_an_unchanged_copy_passes(copy: Path) -> None:
    assert surfaces.check(copy)[1] == ()


@pytest.mark.parametrize(
    "name",
    [
        "docs/notes.md", "experiments/x/README.md", "agent-tools/README.md", "CHANGELOG.md", "docs/public/guide/deep.mdx",
        "report.html", "guidance/deep/guide.md", "README.MD",
    ],
)  # fmt: skip
def test_a_page_outside_the_website_is_refused(copy: Path, name: str) -> None:
    path = copy / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(GUIDE)
    assert kinds(copy) == {Kind.STRAY_PAGE}


def test_a_guide_needs_a_type(copy: Path) -> None:
    (copy / "AGENTS.md").write_text("# Guide\n")
    assert kinds(copy) == {Kind.GUIDE_WITHOUT_TYPE}


@pytest.mark.parametrize(
    "link",
    [
        "[a](https://github.com/amichne/kast)",
        "[a](docs/public/index.mdx)",
        "[a](/answers)",
        "[a](https://kast.michne.com.example.com/)",
        "[a][b]\n\n[b]: https://github.com/amichne/kast\n",
        "https://github.com/amichne/kast/blob/main/AGENTS.md",
        "<https://github.com/amichne/kast>",
        '<a href="https://github.com/amichne/kast">a</a>',
        "[![a](https://img.shields.io/x)](https://kast.michne.com/)",
    ],
)
def test_a_readme_link_goes_to_the_website(copy: Path, link: str) -> None:
    append(copy, "README.md", f"\n{link}\n")
    assert kinds(copy) == {Kind.LINK_LEAVES_THE_SITE}


@pytest.mark.parametrize(
    "link",
    [
        "[a](https://github.com/amichne/kast/blob/main/AGENTS.md)",
        "[a](https://github.com/amichne/kast/issues/1)",
        "[a](answers.mdx)",
        "[a](//example.com)",
        "[a](https://www.jetbrains.com)",
        '<Card href="https://github.com/other/kast">a</Card>',
        "<Card href={'https://example.com'}>a</Card>",
        "<Steps>\n  <Step>\n    <Tip>\n      [a](https://example.com)\n    </Tip>\n  </Step>\n</Steps>",
    ],
)
def test_a_page_link_stays_on_the_website(copy: Path, link: str) -> None:
    append(copy, "docs/public/answers.mdx", f"\n{link}\n")
    assert kinds(copy) == {Kind.LINK_LEAVES_THE_SITE}


@pytest.mark.parametrize(
    "target", ["/absent", "/answers#absent", "#absent", "/answers.mdx", "/images/absent.svg"]
)
def test_a_link_to_nothing_is_refused(copy: Path, target: str) -> None:
    append(copy, "docs/public/index.mdx", f"\n[a]({target})\n")
    assert kinds(copy) == {Kind.LINK_TARGET_ABSENT}


def test_a_command_can_hold_an_address(copy: Path) -> None:
    append(copy, "README.md", "\n```shell\ncurl https://github.com/amichne/kast\n```\n")
    assert surfaces.check(copy)[1] == ()


def edited(copy: Path, change: dict[str, object]) -> set[Kind]:
    path = copy / "docs/public/docs.json"
    path.write_text(json.dumps(json.loads(path.read_text()) | change))
    return kinds(copy)


def test_the_navigation_names_each_page(copy: Path) -> None:
    pages = ["index", "answers", "commands", "baselines", "evidence"]
    assert edited(copy, {"navigation": {"pages": pages}}) == {Kind.PAGE_NOT_IN_NAVIGATION}
    assert edited(copy, {"navigation": {"pages": [*pages, "fix-problems", "absent"]}}) == {
        Kind.PAGE_ABSENT
    }


def test_a_redirect_goes_to_a_page_and_hides_none(copy: Path) -> None:
    absent = {"redirects": [{"source": "/old", "destination": "/absent"}]}
    assert edited(copy, dict(absent)) == {Kind.LINK_TARGET_ABSENT}
    hidden = {"redirects": [{"source": "/answers", "destination": "/"}]}
    assert edited(copy, dict(hidden)) == {Kind.REDIRECT_HIDES_A_PAGE}


def test_the_site_configuration_follows_the_link_rule(copy: Path) -> None:
    change: dict[str, object] = {
        "footer": {"links": [{"href": "https://github.com/amichne/kast/releases"}]}
    }
    assert edited(copy, change) == {Kind.LINK_LEAVES_THE_SITE}


def test_a_check_that_reads_nothing_fails(copy: Path) -> None:
    (copy / "README.md").unlink()
    assert Kind.NOTHING_READ in kinds(copy)


def test_each_reader_has_an_example() -> None:
    examples = {
        "README.md": Reader.PERSON,
        "docs/public/index.mdx": Reader.PERSON,
        "kotlin/AGENTS.md": Reader.AGENT,
        "guidance/testing.md": Reader.AGENT,
        "agent-tools/AGENTS.md": Reader.AGENT,
        "agent-tools/skills/kast/SKILL.md": Reader.PLUGIN,
        "config/kotlin-semantic-coverage/upstream/Readme.md": Reader.VENDORED,
        "docs/guide.md": Reader.NOBODY,
    }
    assert {name: surfaces.reader(name) for name in examples} == examples
    assert set(examples.values()) == set(Reader)
