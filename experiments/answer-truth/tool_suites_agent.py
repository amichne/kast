"""The Promptfoo provider that runs one session of Claude Code or Codex for one case and one arm.

Each arm gets the same prompt, the same read-only checkout and the same tools. Arm `source` cannot reach Kast. Arm `kast` also
gets the installed `kast` command and the Kast plugin of this checkout, and its use is optional. Arm `guided` is arm `kast` and one line that names
the section of the skill for the task. Arm `kast-before` is arm `kast` with the Kast and the skill of the comparison of 29 December 2026.

Claude Code loads the plugin as after an installation, so the skill costs a session only its description until the agent loads it. Codex gets the
whole skill in the prompt. `Delivery` names the two forms, and `run.json` records the one of the run.

One Kast can be installed at a time. A session of a Kast arm stops before the model if the installed version is not the one of its arm.

A sandbox keeps the answers away from every arm: no session can read this repository, the build output of the checkout, the
result files, the transcripts of other sessions or the rest of the temporary directories. `tool_suites_sandbox.py` makes it on Linux and macOS.

Settings, all from the environment, besides those of `tool_suites_provider.py`:
  TOOL_SUITES_HTTP4K       The clean http4k checkout at the revision of the cases.
  TOOL_SUITES_KONSIST      The clean Konsist checkout at the revision of the cases.
  TOOL_SUITES_REPLACEMENT  The project that `replacement_workspace.py write` made.
  TOOL_SUITES_RECORDS      A directory for the trace of each session. No session can read it.
  TOOL_SUITES_KAST_VERSION The version that arms `kast` and `guided` measure, as `kast --version` prints it.
"""

from __future__ import annotations

import contextlib
import json
import os
import re
import shutil
import signal
import subprocess
import tempfile
import threading
import time
import uuid
from collections.abc import Callable, Iterator, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import IO, cast

import tool_suites_sandbox as sandbox
from tool_suites import CASES, TIME_LIMIT, TIME_LIMIT_SECONDS, Case, Record, Suite, Workspace, by_id
from tool_suites_provider import (
    Delivery, NoAnswer, Session, SetupError, Stamped, Subject, check_delivery, delivery, launch, own_state, read_trace, setting,
)
from tool_suites_sandbox import Sandbox, Seen, View

REPOSITORY = Path(__file__).resolve().parents[2]
# The sessions get this plugin in the place of the installed one, so that a run can measure a change before its release.
PLUGIN = REPOSITORY / "agent-tools"
# Where a plugin has its skill and its hook.
_SKILL, _HOOKS = Path("skills/kast"), Path("hooks/hooks.json")
SKILL = PLUGIN / _SKILL
# What arm `kast-before` measures: the Kast of the first comparison, and the skill that #2034 put on main for it.
BEFORE_VERSION = "0.0.6305"
BEFORE_SKILL_COMMIT = "d5ba3cb6a"
# The name of the directory of one installation's sockets: `HostedEndpointPaths.root` in the distribution contract.
_SOCKETS = re.compile(r"kast-[0-9a-f]{32}")
# A question that each project can answer, with an empty list.
_READY = ("query", "--name", "ToolSuitesReady", "--kind", "class", "--json")
# `kast find`, `kast uses` and the other short commands run a file of the installed skill, and `kast query` does not.
_RECIPE = ("recipe", "collect", "--name", "ToolSuitesReady", "--kind", "class", "--json")
# The recovery text of a coordinator that cannot read the directory of the request.
_UNREACHABLE = "Run the command from a readable directory of the project."

class Arm(Enum):
    SOURCE = "source"
    # Kast with its skill, as an agent gets it after an installation.
    KAST = "kast"
    # The same, and the name of the section that documents the command. The difference from KAST is the cost of finding the command.
    GUIDED = "guided"
    # An older Kast with its own skill. The difference from KAST is the effect of the changes between them.
    BEFORE = "kast-before"


@dataclass(frozen=True)
class Section:
    """A heading in a file that the skill ships."""

    file: str
    heading: str


def guide(suite: Suite) -> Section:
    match suite:
        case Suite.TYPE_FACTS:
            return Section("recipes.md", "Find declarations by annotation, modifier or type")
        case Suite.LIBRARY_USES:
            return Section("recipes.md", "Find uses of a library declaration")
        case Suite.UNTESTED:
            return Section("recipes.md", "Find public functions without direct test calls")
        case Suite.RULE_BASELINE:
            return Section("public-cli.md", "Check a committed rule")
        case Suite.CALL_REPLACEMENT:
            return Section("public-cli.md", "Preview a call replacement")


def checkout(workspace: Workspace) -> Path:
    match workspace:
        case Workspace.HTTP4K:
            return Path(setting("TOOL_SUITES_HTTP4K")).resolve()
        case Workspace.KONSIST:
            return Path(setting("TOOL_SUITES_KONSIST")).resolve()
        case Workspace.REPLACEMENT:
            return Path(setting("TOOL_SUITES_REPLACEMENT")).resolve()


@dataclass(frozen=True)
class Kast:
    """What arm `kast` can reach: the command, the installation with its skill, and the sockets of the Host."""

    command: Path
    installation: Path
    store: Path

    @staticmethod
    def find() -> Kast:
        found = shutil.which("kast")
        if found is None:
            raise SetupError("MISSING_TOOL: kast is not on PATH")
        # Kast resolves its installation from the home directory alone and ignores XDG_DATA_HOME.
        data = Path.home() / ".local" / "share"
        kast = Kast(Path(found), data / "kast", data / "kast-workspaces")
        for path in (kast.skill, kast.store):
            # A wrong path would leave the real installation visible to `source`.
            if not path.is_dir():
                raise SetupError(f"KAST_NOT_INSTALLED: {path} is absent")
        return kast

    @property
    def skill(self) -> Path:
        return self.installation / "installation/share/kast/agent-tools/plugins/kast/skills/kast"


def start_kast(kast: Kast, work: Path) -> None:
    """Start the coordinator and the Host outside every session.

    A session that finds no coordinator starts one in its own sandbox. That one cannot read the checkout of another session.
    """
    asked = subprocess.run([str(kast.command), *_READY],
                           cwd=work, capture_output=True, text=True, check=False, start_new_session=True, timeout=TIME_LIMIT_SECONDS)
    if asked.returncode != 0:
        raise SetupError(f"KAST_NOT_READY: {asked.stdout[-300:]}")


def installed_version(kast: Kast) -> str:
    asked = subprocess.run([str(kast.command), "--version"], capture_output=True, text=True, check=False, timeout=60)
    lines = asked.stdout.split()
    if asked.returncode != 0 or not lines:
        raise SetupError(f"KAST_NOT_READY: {asked.stderr[-300:]}")
    return lines[-1]


def check_version(arm: Arm, kast: Kast) -> str:
    """The version that the session of this arm measures. A session with the wrong one would count for the wrong arm."""
    match arm:
        case Arm.SOURCE:
            return "none"
        case Arm.KAST | Arm.GUIDED:
            wanted = setting("TOOL_SUITES_KAST_VERSION")
        case Arm.BEFORE:
            wanted = BEFORE_VERSION
    found = installed_version(kast)
    if found != wanted:
        raise SetupError(f"WRONG_KAST: arm {arm.value} measures {wanted}, and {found} is installed")
    return found


def plugin_of(arm: Arm, made: Path) -> Path:
    """The plugin that the sessions of this arm get. An older one is written below `made`."""
    match arm:
        case Arm.SOURCE | Arm.KAST | Arm.GUIDED:
            return PLUGIN
        case Arm.BEFORE:
            path = PLUGIN.relative_to(REPOSITORY)
            packed = subprocess.run(["git", "archive", BEFORE_SKILL_COMMIT, str(path)], cwd=REPOSITORY, capture_output=True, check=False)
            if packed.returncode != 0:
                raise SetupError(f"MISSING_COMMIT: fetch {BEFORE_SKILL_COMMIT} into {REPOSITORY}")
            subprocess.run(["tar", "-x", "-C", str(made)], input=packed.stdout, check=True)
            return made / path


@dataclass(frozen=True)
class Place:
    """The new directory of one session, and what is in it."""

    root: Path

    @property
    def inputs(self) -> Path:
        return self.root / "inputs"

    @property
    def plugin(self) -> Path:
        return self.root / "plugin"

    @property
    def skill(self) -> Path:
        return self.plugin / _SKILL

    @property
    def temporary(self) -> Path:
        return self.root / "tmp"

    @staticmethod
    def make(root: Path, case_inputs: Mapping[str, str], plugin: Path | None) -> Place:
        place = Place(root.resolve())
        for path in (place.inputs, place.temporary):
            path.mkdir()
        for name, text in case_inputs.items():
            (place.inputs / name).write_text(text, encoding="utf-8")
        if plugin is not None:
            shutil.copytree(plugin / _SKILL, place.skill)
            (place.plugin / _HOOKS).parent.mkdir()
            shutil.copy(plugin / _HOOKS, place.plugin / _HOOKS)
            # The build makes the full manifest. Claude Code needs the name only, which is a part of the name of the skill.
            manifest = place.plugin / ".claude-plugin" / "plugin.json"
            manifest.parent.mkdir()
            manifest.write_text('{"name": "kast"}\n', encoding="utf-8")
        return place


def isolation(arm: Arm, work: Path, place: Place, records: Path, kast: Kast, writable: Sequence[Path]) -> View:
    """What the session can read and change. `writable` is what its agent program needs."""
    # macOS gives each user another temporary directory besides /tmp.
    temporary = [Path("/tmp"), Path(tempfile.gettempdir())]
    kept, hidden = [work, place.root], [REPOSITORY, records, *own_state(Path.home())]
    changed = [place.temporary, Path("/dev"), *writable]
    match arm:
        case Arm.SOURCE:
            others: list[Path] = [kast.installation, kast.store, place.plugin, *kast_commands()]
        case Arm.KAST | Arm.GUIDED | Arm.BEFORE:
            # The skill of the arm is in the place of the session, and the installed one can differ from it.
            # Its scripts stay, because the short commands of Kast run them.
            others = sorted(kast.skill.glob("*.md"))
            # The Host listens in a directory that Kast makes below /tmp. Each other name there can hold anything.
            sockets = sorted(path for path in Path("/tmp").iterdir() if _SOCKETS.fullmatch(path.name))
            # The installation can be in a temporary directory too.
            kept += [kast.command.resolve(), kast.installation, kast.store, *sockets]
            changed += [kast.installation, kast.store, *sockets]
    for path in hidden:
        # A session can list a kept directory, and the names below a hidden path can say too much.
        shown = next((directory for directory in kept if path.resolve().is_relative_to(directory.resolve())), None)
        if shown is not None:
            raise SetupError(f"ANSWERS_VISIBLE: {path} is in {shown}, which the sessions can read. Move it.")
    # The class files would give the answer to a session that reads them. A session sees their names only.
    return View.of(shown=kept, names=build_directories(work), hidden=[*hidden, *others, *temporary], writable=changed)


def kast_commands() -> list[Path]:
    """Each `kast` on PATH. A machine can have a second one that starts the first."""
    return [path for entry in os.environ.get("PATH", "").split(os.pathsep) if entry and (path := Path(entry) / "kast").exists()]


def build_directories(work: Path) -> list[Path]:
    """The output directories of the build that Git ignores."""
    listed = subprocess.run(["git", "ls-files", "--others", "--ignored", "--exclude-standard", "--directory"],
                            cwd=work, capture_output=True, text=True, check=True).stdout
    return [work / path for path in listed.splitlines() if path.endswith("/")]


def arm_text(arm: Arm, suite: Suite, skill: Path, form: Delivery) -> str:
    """What follows the prompt. A plugin brings its own text, so the prompt says nothing of Kast."""
    match arm:
        case Arm.SOURCE:
            return ""
        case Arm.KAST | Arm.BEFORE:
            return skill_text(skill, form)
        case Arm.GUIDED:
            section = guide(suite)
            return f"{skill_text(skill, form)}\nThe section `{section.heading}` of {skill / section.file} documents a command for this task.\n"


def skill_text(skill: Path, form: Delivery) -> str:
    match form:
        case Delivery.PLUGIN:
            return ""
        case Delivery.PROMPT:
            text = (skill / "SKILL.md").read_text(encoding="utf-8")
            return (
                f"\nThe command `kast` is installed, and this project is ready for it. You can use it or not. "
                f"Its skill is below. The files that it names are in {skill}.\n\n{text}"
            )


@dataclass(frozen=True)
class Task:
    """What a suite gives to one session, besides its prompt. Another suite can make one and use this harness."""

    id: str
    work: Path
    inputs: Mapping[str, str]
    # The text of an arm that follows the prompt. It gets the copy of the skill that the session can read.
    added: Callable[[Path], str]


def task(case: Case, arm: Arm, form: Delivery) -> Task:
    return Task(case.id, checkout(case.workspace), case.inputs, lambda skill: arm_text(arm, case.suite, skill, form))


@dataclass(frozen=True)
class TimedOut:
    """The agent gave no answer before the time limit. This is a result of its arm, and its cost is unknown."""


def stamp(stream: IO[str], started: float, into: list[Stamped]) -> None:
    for line in stream:
        into.append(Stamped(round(time.monotonic() - started, 3), line.rstrip("\n")))


@dataclass(frozen=True)
class Prepared:
    """One session that can start."""

    place: Place
    work: Path
    sandbox: Sandbox
    command: Sequence[str]
    environment: Mapping[str, str]

    def confined(self, command: Sequence[str]) -> list[str]:
        return self.sandbox.around(command)


@contextlib.contextmanager
def prepared(task: Task, arm: Arm, subject: Subject, kast: Kast, records: Path) -> Iterator[Prepared]:
    work = task.work
    with tempfile.TemporaryDirectory(prefix="case-") as made, tempfile.TemporaryDirectory(prefix="case-skill-") as unpacked, \
            tempfile.TemporaryDirectory(prefix="case-rules-") as rules:
        place = Place.make(Path(made), task.inputs, plugin_of(arm, Path(unpacked)))
        started = launch(subject, work, place.root, place.temporary, None if arm is Arm.SOURCE else place.plugin)
        confined = Sandbox.write(isolation(arm, work, place, records, kast, started.writable), Path(rules) / "rules")
        yield Prepared(place, work, confined, started.command, started.environment)


def question(prompt: str, place: Place, added: str) -> str:
    """The text of a session. `added` tells the arm which tools and which skill it has."""
    return (f"{prompt.replace('INPUTS', str(place.inputs))}\nThe temporary directory is {place.temporary}. "
            f"You can write nowhere else.\n{added}")


def run(task: Task, arm: Arm, subject: Subject, prompt: str) -> Session | TimedOut:
    kast, records = Kast.find(), Path(setting("TOOL_SUITES_RECORDS")).resolve()
    check_version(arm, kast)
    records.mkdir(parents=True, exist_ok=True)
    if arm is not Arm.SOURCE:
        start_kast(kast, task.work)
    with prepared(task, arm, subject, kast, records) as ready:
        asked = question(prompt, ready.place, task.added(ready.place.skill))
        trace, seconds, code, errors = _observe(ready.confined(ready.command), ready.environment, asked, ready.work)
    output = "\n".join(line.text for line in trace)
    name = f"{task.id}-{arm.value}-{uuid.uuid4().hex[:8]}"
    (records / f"{name}.jsonl").write_text("".join(json.dumps({"at": line.at, "line": line.text}) + "\n" for line in trace), encoding="utf-8")
    if code is not None and code != 0 and not output:
        raise NoAnswer(f"HARNESS_ERROR: {errors[-300:]}")
    check_delivery(subject, trace, arm is not Arm.SOURCE)
    if code is None:
        return TimedOut()
    if _UNREACHABLE in output:
        raise NoAnswer("KAST_UNREACHABLE: the coordinator could not read the checkout")
    return read_trace(subject, trace, seconds)


def prove_isolation(task: Task, arm: Arm, subject: Subject, kast: Kast, records: Path) -> None:
    """Open the answers and the inputs as a session of this arm would, without a model."""
    records.mkdir(parents=True, exist_ok=True)
    with prepared(task, arm, subject, kast, records) as ready:
        # A session can list these directories, so only a file in each one shows if it can read them.
        found_in = (next((path for path in directory.rglob("*") if path.is_file()), None) for directory in build_directories(ready.work))
        built = [path for path in found_in if path is not None]
        if not built:
            raise SetupError(f"NOT_BUILT: {ready.work} has no build output, and Kast needs it")
        secret = [CASES, REPOSITORY, records, *built]
        needed = [ready.work, ready.place.inputs, ready.place.temporary, Path(ready.command[0])]
        match arm:
            case Arm.SOURCE:
                secret += [kast.command, kast.store, ready.place.plugin]
            case Arm.KAST | Arm.GUIDED | Arm.BEFORE:
                secret.append(kast.skill / "SKILL.md")
                needed += [kast.command, ready.place.skill]
        seen = sandbox.look(ready.sandbox, [*secret, *needed])
        wrong = [str(path) for path, found in zip(secret, seen, strict=False) if found is Seen.READABLE]
        if wrong:
            raise SetupError(f"ANSWERS_VISIBLE: a session of {arm.value} can read {', '.join(wrong[:5])}")
        lost = [str(path) for path, found in zip(needed, seen[len(secret):], strict=True) if found is not Seen.READABLE]
        if lost:
            raise SetupError(f"INPUTS_HIDDEN: a session of {arm.value} cannot read {', '.join(lost)}")
        match arm:
            case Arm.SOURCE:
                pass
            case Arm.KAST | Arm.GUIDED | Arm.BEFORE:
                for command in (_READY, _RECIPE):
                    asked = subprocess.run(ready.confined([str(kast.command), *command]), cwd=ready.work, env=dict(ready.environment),
                                           capture_output=True, text=True, check=False, timeout=TIME_LIMIT_SECONDS)
                    if asked.returncode != 0:
                        raise SetupError(f"KAST_NOT_READY: in the sandbox: kast {command[0]}: {(asked.stdout + asked.stderr)[-300:]}")


def _observe(arguments: Sequence[str], environment: Mapping[str, str], question: str, work: Path) -> tuple[list[Stamped], float, int | None, str]:
    """The stamped output, the seconds, the exit code and the errors of one process. No exit code means that the time limit ended it."""
    trace: list[Stamped] = []
    with tempfile.TemporaryFile("w+", encoding="utf-8") as asked, tempfile.TemporaryFile("w+", encoding="utf-8") as errors:
        asked.write(question)
        asked.seek(0)
        started = time.monotonic()
        # The session gets its own process group, so that nothing that it started stays after the time limit.
        process = subprocess.Popen(arguments, cwd=work, env=dict(environment), stdin=asked, stdout=subprocess.PIPE, stderr=errors, text=True,
                                   start_new_session=True)
        output = cast(IO[str], process.stdout)
        reader = threading.Thread(target=stamp, args=(output, started, trace), daemon=True)
        reader.start()
        code: int | None = None
        try:
            with contextlib.suppress(subprocess.TimeoutExpired):
                code = process.wait(TIME_LIMIT_SECONDS)
            seconds = time.monotonic() - started
        finally:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGKILL)
            process.wait()
            reader.join()
            output.close()
        errors.seek(0)
        return trace, seconds, code, errors.read()


def call_session(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    arm = Arm(cast(Record, options["config"])["arm"])
    case = by_id(str(cast(Record, context["vars"])["case"]))

    def start() -> Session | TimedOut:
        subject = Subject.chosen()
        return run(task(case, arm, delivery(subject.provider)), arm, subject, prompt)

    return respond(start)


def respond(start: Callable[[], Session | TimedOut]) -> Record:
    """The answer to Promptfoo for one session, also when the harness fails."""
    try:
        session = start()
    except (NoAnswer, SetupError, sandbox.NoIsolation) as error:
        return {"error": str(error)}
    match session:
        case TimedOut():
            return {"output": TIME_LIMIT, "metadata": {"end": TIME_LIMIT, "seconds": TIME_LIMIT_SECONDS}}
        case Session():
            return _response(session)


def _response(session: Session) -> Record:
    tokens = session.tokens
    prompt_tokens = tokens.fresh + tokens.cached + tokens.cache_write
    return {
        "output": session.reply,
        "cost": session.usd,
        "tokenUsage": {"total": prompt_tokens + tokens.output, "prompt": prompt_tokens, "completion": tokens.output, "cached": tokens.cached},
        "metadata": {"seconds": session.seconds, "tool_calls": session.tool_calls, "kast_calls": session.kast_calls, "skill_loads": session.skill_loads,
                     "kast_seconds": session.kast_seconds},
    }
