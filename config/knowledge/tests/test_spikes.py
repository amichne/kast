"""Each way for a spike to spread is refused in a copy, and an unchanged copy passes."""

from __future__ import annotations

import subprocess
from datetime import date, timedelta
from pathlib import Path

import pytest

import spikes
from spikes import REGISTER, SpikeError

MEASURED = date(2027, 1, 1)
ENTRY = """
[probe]
domain = "engine"
question = "Is one way faster?"
compares = ["one way", "the other way"]
issue = 7
subject = ["engine/product.py"]
command = ["replay"]
environment = []
minutes = 1
commit = "0123456789012345678901234567890123456789"
measured = 2027-01-01
expires = 2027-01-31

[probe.results]
answer = "SAME"
"""
HOME = "engine/spikes/probe"


@pytest.fixture
def copy(tmp_path: Path) -> Path:
    subprocess.run(["git", "init", "--quiet", str(tmp_path)], check=True)
    (tmp_path / HOME).mkdir(parents=True)
    (tmp_path / "engine/AGENTS.md").write_text("# Engine\n")
    (tmp_path / "engine/product.py").write_text("x = 1\n")
    (tmp_path / HOME / "AGENTS.md").write_text("# Probe\n")
    command(tmp_path, "echo RESULT answer=SAME")
    (tmp_path / REGISTER).write_text(spikes.render(spikes.parse(ENTRY)))
    return tmp_path


def command(repository: Path, body: str) -> None:
    path = repository / HOME / "replay"
    path.write_text(f"#!/bin/sh\n{body}\n")
    path.chmod(0o755)


def kinds(repository: Path, today: date = MEASURED) -> set[str]:
    return {fault.split(":")[0] for fault in spikes.check(repository, today)}


def test_the_repository_passes() -> None:
    root = spikes.REPOSITORY
    assert spikes.check(root, spikes.day_of_commit(root)) == ()


def test_an_unchanged_copy_passes_until_its_last_day(copy: Path) -> None:
    assert kinds(copy) == set()
    assert kinds(copy, date(2027, 1, 31)) == set()


def test_an_old_spike_fails(copy: Path) -> None:
    assert kinds(copy, date(2027, 2, 1)) == {"EXPIRED"}


def test_a_measurement_after_the_commit_fails(copy: Path) -> None:
    assert kinds(copy, MEASURED - timedelta(days=1)) == {"MEASURED_LATER"}


@pytest.mark.parametrize(
    "name", ["engine/spikes/other/run.py", "spikes/probe/run.py", "engine/spikes/run.py"]
)
def test_a_directory_without_an_entry_fails(copy: Path, name: str) -> None:
    (copy / name).parent.mkdir(parents=True, exist_ok=True)
    (copy / name).write_text("x = 1\n")
    assert kinds(copy) == {"UNREGISTERED"}


@pytest.mark.parametrize("name", ["results.json", "run.log", "README.md", "data.tsv", "tool.jar"])
def test_a_recorded_output_or_a_second_page_fails(copy: Path, name: str) -> None:
    (copy / HOME / name).write_text("x\n")
    assert kinds(copy) == {"NOT_CODE"}


def test_a_large_spike_fails(copy: Path) -> None:
    (copy / HOME / "run.py").write_text("x = 1\n" * spikes.MOST_LINES)
    assert kinds(copy) == {"SPIKE_TOO_LARGE"}
    (copy / HOME / "run.py").unlink()
    (copy / HOME / "AGENTS.md").write_text("x\n" * (spikes.MOST_GUIDE_LINES + 1))
    assert kinds(copy) == {"GUIDE_TOO_LONG"}


def test_too_many_spikes_fail(copy: Path) -> None:
    one = spikes.parse(ENTRY)[0]
    more = [spikes.replace(one, name=f"probe-{number}") for number in range(spikes.MOST_SPIKES)]
    (copy / REGISTER).write_text(spikes.render([one, *more]))
    assert "TOO_MANY_SPIKES" in kinds(copy)


def test_code_outside_cannot_use_a_spike(copy: Path) -> None:
    (copy / "engine/product.py").write_text('run("engine/spikes/probe/replay")\n')
    assert kinds(copy) == {"DEPENDS_ON_A_SPIKE"}


def test_a_missing_part_fails(copy: Path) -> None:
    (copy / HOME / "replay").chmod(0o644)
    (copy / HOME / "AGENTS.md").unlink()
    (copy / "engine/product.py").unlink()
    (copy / "engine/AGENTS.md").unlink()
    assert kinds(copy) == {"NO_COMMAND", "NO_GUIDE", "SUBJECT_ABSENT", "NO_DOMAIN"}


def test_an_entry_without_a_directory_fails(copy: Path) -> None:
    for path in (copy / HOME).iterdir():
        path.unlink()
    assert kinds(copy) == {"SPIKE_ABSENT"}


def test_a_register_with_another_layout_fails(copy: Path) -> None:
    (copy / REGISTER).write_text(ENTRY)
    assert kinds(copy) == {"REGISTER_FORMAT"}
    assert spikes.main(["format"], copy) == 0
    assert kinds(copy) == set()


def test_an_absent_register_fails(copy: Path) -> None:
    (copy / REGISTER).unlink()
    with pytest.raises(SpikeError, match="REGISTER_ABSENT"):
        spikes.check(copy, MEASURED)


@pytest.mark.parametrize(
    ("old", "new"),
    [
        ("2027-01-31", "2027-02-01"),
        ("2027-01-31", "2027-01-01"),
        ('expires = 2027-01-31', 'expires = "never"'),
        ('["one way", "the other way"]', '["one way"]'),
        ("faster?", "faster."),
        ("minutes = 1", "minutes = 0"),
        ("minutes = 1", "minutes = 1\nowner = 1"),
        ('answer = "SAME"', ""),
        ('domain = "engine"', 'domain = "../engine"'),
        ("[probe]", "[Probe]"),
    ],
)  # fmt: skip
def test_a_wrong_entry_is_refused(old: str, new: str) -> None:
    assert old in ENTRY
    with pytest.raises(SpikeError, match="REGISTER_INVALID"):
        spikes.parse(ENTRY.replace(old, new))


def test_a_replay_validates_its_results(copy: Path, capsys: pytest.CaptureFixture[str]) -> None:
    assert spikes.main(["run", "probe"], copy) == 0
    assert "REPRODUCED" in capsys.readouterr().out
    command(copy, "echo RESULT answer=DIFFERENT")
    assert spikes.main(["run", "probe"], copy) == 1
    assert "answer: expected SAME, found DIFFERENT" in capsys.readouterr().out


def test_accept_records_the_results_and_a_new_expiry(copy: Path) -> None:
    command(copy, "echo RESULT answer=DIFFERENT")
    assert spikes.main(["run", "probe", "--accept", "a" * 40], copy) == 0
    (one,) = spikes.register(copy)
    assert (one.results, one.commit) == ({"answer": "DIFFERENT"}, "a" * 40)
    assert one.expires - one.measured == spikes.LONGEST_LIFE


@pytest.mark.parametrize(
    ("body", "failure"),
    [
        ("exit 3", "REPLAY_FAILED"),
        ("echo done", "NO_RESULT"),
        ("echo RESULT a=1; echo RESULT a=2", "NO_RESULT"),
    ],
)
def test_a_replay_without_a_result_is_no_success(copy: Path, body: str, failure: str) -> None:
    command(copy, body)
    with pytest.raises(SpikeError, match=failure):
        spikes.main(["run", "probe", "--accept", "a" * 40], copy)
    assert spikes.register(copy)[0].results == {"answer": "SAME"}


def test_a_missing_setting_is_named(copy: Path) -> None:
    text = (copy / REGISTER).read_text().replace("environment = []", 'environment = ["PROBE_HOST"]')
    (copy / REGISTER).write_text(text)
    with pytest.raises(SpikeError, match="MISSING_ENV: set PROBE_HOST"):
        spikes.main(["run", "probe"], copy)


def test_retire_removes_the_code_and_the_entry_only_when_git_has_them(copy: Path) -> None:
    with pytest.raises(SpikeError, match="NOT_COMMITTED"):
        spikes.main(["retire", "probe"], copy)
    git = ["git", "-C", str(copy), "-c", "user.name=t", "-c", "user.email=t@example.invalid"]
    subprocess.run([*git, "add", "--all"], check=True)
    subprocess.run([*git, "commit", "--quiet", "--message", "t"], check=True)
    assert spikes.main(["retire", "probe"], copy) == 0
    assert not (copy / HOME).exists()
    assert kinds(copy) == set()
