"""Prove the skill-to-site snippet projection and each of its rejections."""

from pathlib import Path

import pytest

from skill_snippets import (
    ROOT,
    SKILL,
    SNIPPETS,
    Failure,
    Projected,
    Rejection,
    Snippet,
    header,
    project,
    write,
)

SKILL_TEXT = """# Guide

## Callers
#topic/callbacks/attribution

A caller runs the call.

```sh
# a shell comment, not a heading
kast query --name target
```

### Details — Read rows

Read `{"a":1}` and `<T>` as code.
See [the page](https://example.com/page).

## Next
Other text.
"""


def test_a_section_body_ends_at_the_next_heading_and_keeps_its_code() -> None:
    projected = project(SKILL_TEXT, (Snippet("callers", "## Callers"),))
    assert projected == (
        Projected(
            Snippet("callers", "## Callers"),
            header(Snippet("callers", "## Callers"))
            + "A caller runs the call.\n\n```sh\n# a shell comment, not a heading\n"
            + "kast query --name target\n```\n",
        ),
    )


def test_code_spans_and_absolute_links_are_admitted() -> None:
    snippet = Snippet("rows", "### Details — Read rows")
    projected = project(SKILL_TEXT, (snippet,))
    assert not isinstance(projected, Rejection)
    assert projected[0].text.endswith(
        'Read `{"a":1}` and `<T>` as code.\nSee [the page](https://example.com/page).\n'
    )


def test_the_header_names_the_source_and_the_regeneration_command() -> None:
    assert header(Snippet("rows", "### Details — Read rows")) == (
        '{/* Generated from agent-tools/skills/kast/public-cli.md, section "Details — Read rows". '
        "Edit the skill, then run `mise run generated --write skill-snippets`. */}\n\n"
    )


@pytest.mark.parametrize(
    ("text", "heading", "failure", "detail"),
    [
        (SKILL_TEXT, "## Absent", Failure.HEADING_MISSING, "## Absent"),
        ("## Twice\na\n## Twice\nb\n", "## Twice", Failure.HEADING_REPEATED, "## Twice"),
        ("## Empty\n#topic/x\n\n## Next\nb\n", "## Empty", Failure.EMPTY_SECTION, "## Empty"),
        ("## Open\n```sh\nkast find\n", "## Open", Failure.UNCLOSED_FENCE, "```"),
        (
            "## Link\nSee [x](recipes.md#select).\n",
            "## Link",
            Failure.RELATIVE_LINK,
            "recipes.md#select",
        ),
        ("## Anchor\nSee [x](#rules).\n", "## Anchor", Failure.RELATIVE_LINK, "#rules"),
        (
            "## Brace\nUse {value} here.\n",
            "## Brace",
            Failure.MDX_SYNTAX,
            "{} in: Use {value} here.",
        ),
        ("## Tag\nA <Card> here.\n", "## Tag", Failure.MDX_SYNTAX, "<> in: A <Card> here."),
    ],
)
def test_each_unsafe_section_rejects_the_projection(
    text: str, heading: str, failure: Failure, detail: str
) -> None:
    assert project(text, (Snippet("s", heading),)) == Rejection(failure, "s", detail)


def test_a_rejected_snippet_rejects_the_snippets_before_it() -> None:
    snippets = (Snippet("callers", "## Callers"), Snippet("absent", "## Absent"))
    assert project(SKILL_TEXT, snippets) == Rejection(
        Failure.HEADING_MISSING, "absent", "## Absent"
    )


def test_every_declared_snippet_projects_from_the_shipped_skill() -> None:
    assert len({snippet.name for snippet in SNIPPETS}) == len(SNIPPETS)
    assert len({snippet.heading for snippet in SNIPPETS}) == len(SNIPPETS)
    projected = project((ROOT / SKILL).read_text(encoding="utf-8"), SNIPPETS)
    assert not isinstance(projected, Rejection), projected
    assert [item.snippet for item in projected] == list(SNIPPETS)


def test_write_replaces_the_owned_directory_contents(tmp_path: Path) -> None:
    directory = tmp_path / "docs/public/snippets/skill"
    directory.mkdir(parents=True)
    (directory / "retired.mdx").write_text("old\n")
    (directory / "notes.txt").write_text("kept\n")
    item = Projected(Snippet("callers", "## Callers"), "body\n")
    assert write(tmp_path, (item,)) is None
    assert sorted(path.name for path in directory.iterdir()) == ["callers.mdx", "notes.txt"]
    assert (directory / "callers.mdx").read_text() == "body\n"
