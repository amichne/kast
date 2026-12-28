"""Boot a composed runtime headless and import the static callback fixture.

Complete-product qualification runs this smoke before installed acceptance. It expands the
qualified runtime archive, starts the runtime's own launcher with the `kast-headless` starter
and disposable config, system, plugins, log and Gradle roots, and asks the Host's lifecycle
endpoint to open a copy of `fixtures/static-callback-fixture`. The Host log then decides
whether the essential plugins and the Kast Host plugin loaded and whether the Gradle import
built its Kotlin platform kinds.

Reading the log and the lifecycle replies is pure and has focused tests. Expansion, the Host
process, its socket and the cleanup are the effect boundary. Passing proves that this one
runtime boots and imports this one fixture; it proves no installed lifecycle or semantic read.
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import time
import zipfile
from collections.abc import Iterable
from dataclasses import asdict, dataclass, field
from enum import StrEnum
from pathlib import Path
from typing import Literal
from xml.etree import ElementTree as ET

if not sys.flags.isolated:
    _PACKAGING = Path(__file__).resolve().parents[2]
    sys.path[:0] = [
        str(_PACKAGING / "internal" / family)
        for family in ("composition", "installation", "product", "runtime", "verification")
    ] + [str(_PACKAGING)]

from composition_platform import HostPlatform, host_platform, launch_platform_line
from composition_recipe import REQUIRED_PLUGINS
from managed_headless import object_fields, object_items

REPOSITORY = Path(__file__).resolve().parents[3]
FIXTURE = "fixtures/static-callback-fixture"
KAST_HOST_PLUGIN = "io.github.amichne.kast.ide-hosted"
KAST_STARTER_PLUGIN = "io.github.amichne.kast.managed-headless"
# The platform core is always essential; composition requires the rest.
REQUIRED_BUNDLED = frozenset({"com.intellij", *REQUIRED_PLUGINS, KAST_STARTER_PLUGIN})
REQUIRED_CUSTOM = frozenset({KAST_HOST_PLUGIN})
CLIENT = "composed-host-boot"
REQUEST = "composed-host-boot-open"
# WorkspacePreparationBudget in the protocol contract: the Host's own preparation limit.
PREPARATION_MILLIS = 17 * 60_000
ENDPOINT_SECONDS = 300
IMPORT_SECONDS = PREPARATION_MILLIS // 1000 + 60
STOP_SECONDS = 120
EXCHANGE_SECONDS = 30
MAXIMUM_REPLY_BYTES = 16 * 1024 * 1024
MAXIMUM_DETAIL = 16
MAXIMUM_RETAINED_BYTES = 1024 * 1024
_PLUGIN = re.compile(r"\(([A-Za-z0-9_.\-]+), [^(),]+\)")
_ESSENTIAL = re.compile(r"STDERR - {2,}([A-Za-z0-9_.\-]+)\s*$")
_UNRESOLVED = re.compile(r"module (\S+)(?: \([^)]*\))? is not resolved")
_REASON = re.compile(r"[A-Z][A-Z_]{0,63}")
_DAEMON = re.compile(r"daemon-([1-9][0-9]{0,9})\.out\.log")


class BootFailure(StrEnum):
    WRONG_PLATFORM = "WRONG_PLATFORM"
    WRONG_PLATFORM_LINE = "WRONG_PLATFORM_LINE"
    EXISTING_EVIDENCE = "EXISTING_EVIDENCE"
    INVALID_RUNTIME = "INVALID_RUNTIME"
    LAUNCH_METADATA = "LAUNCH_METADATA"
    MISSING_ESSENTIAL_PLUGIN = "MISSING_ESSENTIAL_PLUGIN"
    UNRESOLVED_MODULE = "UNRESOLVED_MODULE"
    PLUGIN_EXCEPTION = "PLUGIN_EXCEPTION"
    PLUGIN_EXCLUSION = "PLUGIN_EXCLUSION"
    PLUGINS_UNREPORTED = "PLUGINS_UNREPORTED"
    PLUGIN_NOT_LOADED = "PLUGIN_NOT_LOADED"
    PLATFORM_KIND_LIST_EMPTY = "PLATFORM_KIND_LIST_EMPTY"
    OS_TRUST_UNAVAILABLE = "OS_TRUST_UNAVAILABLE"
    HOST_EXITED = "HOST_EXITED"
    ENDPOINT_TIMEOUT = "ENDPOINT_TIMEOUT"
    EXCHANGE_FAILED = "EXCHANGE_FAILED"
    UNEXPECTED_RESULT = "UNEXPECTED_RESULT"
    IMPORT_BLOCKED = "IMPORT_BLOCKED"
    IMPORT_TIMEOUT = "IMPORT_TIMEOUT"
    IMPORT_UNOBSERVED = "IMPORT_UNOBSERVED"


@dataclass(frozen=True, slots=True)
class BootRejected:
    failure: BootFailure
    detail: tuple[str, ...] = ()


@dataclass(frozen=True, slots=True)
class HostLogFacts:
    """What one Host log reports about plugin loading and the fixture import."""

    resolution: str | None = None
    bundled: frozenset[str] | None = None
    custom: frozenset[str] = frozenset()
    missing_essential: tuple[str, ...] = ()
    unresolved_modules: tuple[str, ...] = ()
    plugin_exceptions: int = 0
    platform_kind_list_empty: bool = False
    import_succeeded: bool = False
    # ConfirmingTrustManager fell back to the JBR roots: TLS ignores the OS trust store.
    os_trust_unavailable: bool = False


def _plugins(text: str) -> frozenset[str]:
    return frozenset(match.group(1) for match in _PLUGIN.finditer(text))


def read_host_log(lines: Iterable[str]) -> HostLogFacts:
    resolution: str | None = None
    bundled: frozenset[str] | None = None
    custom: frozenset[str] = frozenset()
    essential: list[str] = []
    unresolved: list[str] = []
    exceptions = 0
    kinds_empty = imported = in_essential = trust_unavailable = False
    for line in lines:
        if "Missing essential plugin" in line:
            in_essential = True
        elif in_essential and "Please reinstall" in line:
            in_essential = False
        elif in_essential and (match := _ESSENTIAL.search(line)) is not None:
            essential.append(match.group(1))
        if (found := _UNRESOLVED.search(line)) is not None and len(unresolved) < MAXIMUM_DETAIL:
            unresolved.append(found.group(1))
        _, marker, value = line.partition("Plugin set resolution: ")
        if marker:
            resolution = value.strip()
        _, marker, value = line.partition("Loaded bundled plugins: ")
        if marker:
            bundled = _plugins(value)
        _, marker, value = line.partition("Loaded custom plugins: ")
        if marker:
            custom = _plugins(value)
        exceptions += "PluginException" in line
        kinds_empty |= "Platform kind list is empty" in line
        trust_unavailable |= "Unable to build system trusted certificates manager" in line
        _, marker, value = line.partition("kast_workspace_import ")
        if marker:
            imported |= _import_succeeded(value)
    return HostLogFacts(
        resolution,
        bundled,
        custom,
        tuple(essential[:MAXIMUM_DETAIL]),
        tuple(unresolved),
        exceptions,
        kinds_empty,
        imported,
        trust_unavailable,
    )


def _import_succeeded(raw: str) -> bool:
    try:
        value: object = json.loads(raw)
    except json.JSONDecodeError:
        return False
    return value == {"stage": "IMPORT_CALLBACK", "outcome": "SUCCEEDED"}


@dataclass(frozen=True, slots=True)
class LifecyclePending:
    stage: str


@dataclass(frozen=True, slots=True)
class LifecycleOpened:
    root: str


@dataclass(frozen=True, slots=True)
class LifecycleBlocked:
    reason: str


type LifecycleReply = LifecyclePending | LifecycleOpened | LifecycleBlocked | BootRejected


def _text(value: dict[object, object], name: str) -> str | None:
    item = value.get(name)
    return item if isinstance(item, str) and item else None


def read_lifecycle_reply(raw: bytes) -> LifecycleReply:
    """Decode one IdeLifecycleResult frame; any other shape fails closed."""
    try:
        reply: object = json.loads(raw)
    except (json.JSONDecodeError, UnicodeDecodeError):
        return BootRejected(BootFailure.UNEXPECTED_RESULT, ("malformed reply",))
    if not object_fields(reply):
        return BootRejected(BootFailure.UNEXPECTED_RESULT, ("reply is not an object",))
    kind = reply.get("type")
    if kind == "pending" and (stage := _text(reply, "stage")) is not None:
        return LifecyclePending(stage)
    if kind == "blocked" and (reason := _text(reply, "reason")) is not None:
        if _REASON.fullmatch(reason) is not None:
            return LifecycleBlocked(reason)
    target = reply.get("target")
    if kind == "opened" and object_fields(target) and (root := _text(target, "root")) is not None:
        return LifecycleOpened(root)
    return BootRejected(BootFailure.UNEXPECTED_RESULT, (str(kind)[:64],))


type ExchangeOutcome = LifecycleOpened | LifecycleBlocked | BootRejected


@dataclass(frozen=True, slots=True)
class BootQualified:
    bundled: tuple[str, ...]
    custom: tuple[str, ...]


def judge(
    facts: HostLogFacts, exchange: ExchangeOutcome, root: str
) -> BootQualified | BootRejected:
    """Plugin-loading defects outrank the exchange outcome they cause."""
    if facts.missing_essential:
        return BootRejected(BootFailure.MISSING_ESSENTIAL_PLUGIN, facts.missing_essential)
    if facts.unresolved_modules:
        return BootRejected(BootFailure.UNRESOLVED_MODULE, facts.unresolved_modules)
    if facts.plugin_exceptions:
        return BootRejected(BootFailure.PLUGIN_EXCEPTION, (str(facts.plugin_exceptions),))
    if facts.bundled is None or facts.resolution is None:
        return BootRejected(BootFailure.PLUGINS_UNREPORTED)
    if facts.resolution != "no exclusions":
        return BootRejected(BootFailure.PLUGIN_EXCLUSION, (facts.resolution[:512],))
    absent = (REQUIRED_BUNDLED - facts.bundled) | (REQUIRED_CUSTOM - facts.custom)
    if absent:
        return BootRejected(BootFailure.PLUGIN_NOT_LOADED, tuple(sorted(absent)))
    if facts.platform_kind_list_empty:
        return BootRejected(BootFailure.PLATFORM_KIND_LIST_EMPTY)
    if facts.os_trust_unavailable:
        return BootRejected(BootFailure.OS_TRUST_UNAVAILABLE)
    match exchange:
        case BootRejected():
            return exchange
        case LifecycleBlocked(reason):
            return BootRejected(BootFailure.IMPORT_BLOCKED, (reason,))
        case LifecycleOpened(opened) if opened != root:
            return BootRejected(BootFailure.UNEXPECTED_RESULT, ("opened another root",))
        case LifecycleOpened():
            if not facts.import_succeeded:
                return BootRejected(BootFailure.IMPORT_UNOBSERVED)
            return BootQualified(tuple(sorted(facts.bundled)), tuple(sorted(facts.custom)))


@dataclass(frozen=True, slots=True)
class OpenCommand:
    """IdeLifecycleCommand.Open in the Host's wire form."""

    host: str
    root: str
    requestId: str = REQUEST
    client: str = CLIENT
    preparationMillis: int = PREPARATION_MILLIS
    type: Literal["open"] = "open"


@dataclass(frozen=True, slots=True)
class StatusCommand:
    host: str
    requestId: str = REQUEST
    type: Literal["status"] = "status"


def frame(command: OpenCommand | StatusCommand) -> bytes:
    """One HostedFrames request: a big-endian length, then UTF-8 JSON."""
    payload = json.dumps(asdict(command), separators=(",", ":")).encode()
    return struct.pack(">i", len(payload)) + payload


@dataclass(frozen=True, slots=True)
class BootLayout:
    """Disposable roots that satisfy the Host's private-state admission."""

    work: Path
    target: HostPlatform

    @property
    def runtime(self) -> Path:
        return (
            self.work / "runtime" / ("host" if self.target.is_linux else "host/Kast.app/Contents")
        )

    @property
    def state(self) -> Path:
        return self.work / "state"

    @property
    def home(self) -> Path:
        return self.state / "home"

    @property
    def config(self) -> Path:
        return self.home / "config"

    @property
    def plugins(self) -> Path:
        return self.config / "plugins"

    @property
    def workspace(self) -> Path:
        return self.work / "workspace"

    @property
    def gradle(self) -> Path:
        return self.work / "gradle"

    @property
    def launcher(self) -> Path:
        return self.runtime / ("bin/idea" if self.target.is_linux else "MacOS/idea")

    @property
    def java_home(self) -> Path:
        return self.runtime / ("jbr" if self.target.is_linux else "jbr/Contents/Home")

    @property
    def options(self) -> Path:
        return self.work / "idea.vmoptions"

    @property
    def linux_support(self) -> Path:
        return self.runtime / "lib/kast-linux-support"


def vendor_options_path(product_info: bytes, layout: BootLayout) -> Path | BootRejected:
    """The vendor VM options of the one launch entry for this launcher, as the Host reads them."""
    root = layout.runtime if layout.target.is_linux else layout.runtime / "Resources"
    try:
        value: object = json.loads(product_info)
    except (json.JSONDecodeError, UnicodeDecodeError):
        return BootRejected(BootFailure.LAUNCH_METADATA, ("product-info",))
    launches = value.get("launch") if object_fields(value) else None
    selected: list[Path] = []
    for entry in launches if object_items(launches) else []:
        if not object_fields(entry):
            continue
        launcher, options = _text(entry, "launcherPath"), _text(entry, "vmOptionsFilePath")
        if launcher is None or options is None:
            continue
        if Path(os.path.normpath(root / launcher)) == layout.launcher:
            selected.append(Path(os.path.normpath(root / options)))
    if len(selected) != 1 or not selected[0].is_relative_to(layout.runtime):
        return BootRejected(BootFailure.LAUNCH_METADATA, (f"launch entries={len(selected)}",))
    return selected[0]


def vm_options(layout: BootLayout, vendor: list[str]) -> str:
    """Vendor options and the overrides that ManagedHeadlessLaunch adds."""
    state = layout.state
    overrides = [
        "-Djava.awt.headless=true",
        "-Didea.trust.headless.disabled=false",
        "-Didea.trust.disabled=false",
        "-Didea.trust.all.projects=false",
        "-Didea.auto.reload.plugins=false",
        f"-Duser.home={layout.home}",
        f"-Djava.io.tmpdir={state}/tmp",
        f"-Didea.config.path={layout.config}",
        f"-Didea.system.path={state}/system",
        f"-Didea.log.path={state}/log",
        f"-Didea.plugins.path={layout.plugins}",
        "-Dgradle.phased.sync.enabled=false",
        "-Dgradle.output.sync.progress.events=false",
        "-Dgradle.compatibility.update.interval=0",
        "-Didea.plugins.host=https://plugins.invalid",
    ]
    if layout.target.is_linux:
        overrides.append("-Djbr.dbus.enabled=false")
    return "\n".join([*vendor, *overrides]) + "\n"


def launch_environment(layout: BootLayout, linux_support: bool) -> dict[str, str]:
    """The process environment that ManagedHeadlessLaunch gives the Host, without inheritance."""
    java = str(layout.java_home)
    environment = {
        "PATH": f"{java}/bin:/usr/bin:/bin",
        "HOME": str(layout.home),
        "JAVA_HOME": java,
        "IDEA_JDK": java,
        "IDEA_VM_OPTIONS": str(layout.options),
        "GRADLE_USER_HOME": str(layout.gradle),
        "XDG_RUNTIME_DIR": str(layout.state / "tmp"),
        "TMPDIR": str(layout.state / "tmp"),
    }
    if linux_support:
        environment |= {
            "LD_LIBRARY_PATH": str(layout.linux_support / "lib"),
            "FONTCONFIG_FILE": str(layout.state / "fonts.conf"),
            "XDG_CACHE_HOME": str(layout.home / ".cache"),
        }
    return environment


def trust_document(root: Path) -> bytes:
    """The Trusted.Paths grant for exactly the fixture root, as the container profile writes it."""
    application = ET.Element("application")
    component = ET.SubElement(application, "component", name="Trusted.Paths")
    option = ET.SubElement(component, "option", name="TRUSTED_PROJECT_PATHS")
    entries = ET.SubElement(option, "map")
    _ = ET.SubElement(entries, "entry", key=str(root), value="true")
    return ET.tostring(application)


@dataclass(frozen=True, slots=True)
class LifecycleObservation:
    elapsedMillis: int
    type: str
    value: str


@dataclass(frozen=True, slots=True)
class BootReport:
    target: str
    platformBuild: str
    outcome: Literal["QUALIFIED", "REJECTED"]
    failure: BootFailure | None
    detail: tuple[str, ...]
    bundledPlugins: tuple[str, ...]
    customPlugins: tuple[str, ...]
    lifecycle: tuple[LifecycleObservation, ...]
    # The Host and every Gradle daemon it started have exited.
    processesStopped: bool
    elapsedMillis: int
    schemaVersion: Literal[1] = 1


@dataclass
class _Exchange:
    started: float = field(default_factory=time.monotonic)
    observed: list[LifecycleObservation] = field(
        default_factory=lambda: list[LifecycleObservation]()
    )

    def record(self, reply: LifecycleReply) -> None:
        match reply:
            case LifecyclePending(stage):
                entry = ("pending", stage)
            case LifecycleOpened(root):
                entry = ("opened", root)
            case LifecycleBlocked(reason):
                entry = ("blocked", reason)
            case BootRejected(failure):
                entry = ("rejected", failure.value)
        if not self.observed or (self.observed[-1].type, self.observed[-1].value) != entry:
            elapsed = int((time.monotonic() - self.started) * 1000)
            self.observed.append(LifecycleObservation(elapsed, *entry))


def expand_runtime(archive: Path, version: str, target: HostPlatform, work: Path) -> str:
    """Expand a whole or base-referencing runtime archive into work/runtime; returns its build."""
    from managed_product import extract_runtime
    from runtime_base import extract_base, read_reference

    composition = read_reference(archive)
    if composition is None:
        return extract_runtime(archive, work / "runtime", version, target).platformBuild
    if composition.target != target.value:
        raise ValueError("runtime base target")
    base = work / "base"
    metadata = extract_base(archive.parent / composition.base.name, composition, base)
    manifest = extract_runtime(
        archive, work / "runtime", version, target, base=(base, metadata, composition)
    )
    shutil.rmtree(base)
    return manifest.platformBuild


def prepare(layout: BootLayout) -> None:
    """Disposable profile, trust grant, Host plugin copy, fixture copy and launch input."""
    for directory in ("home", "system", "log", "tmp"):
        (layout.state / directory).mkdir(mode=0o700, parents=True)
    _ = shutil.copytree(layout.work / "runtime/components/plugins", layout.plugins)
    _ = shutil.copytree(REPOSITORY / FIXTURE, layout.workspace)
    _ = shutil.copytree(REPOSITORY / "gradle/wrapper", layout.workspace / "gradle/wrapper")
    _ = shutil.copy2(REPOSITORY / "gradlew", layout.workspace / "gradlew")
    (layout.config / "options").mkdir(parents=True)
    _ = (layout.config / "options/trusted-paths.xml").write_bytes(trust_document(layout.workspace))
    layout.gradle.mkdir()
    if layout.target.is_linux and layout.linux_support.is_dir():
        # The bundled fontconfig resolves relative font directories against the working
        # directory, so the Host reads one that names the bundled fonts by absolute path.
        fonts = ET.Element("fontconfig")
        ET.SubElement(fonts, "dir").text = str(layout.linux_support / "fonts")
        ET.SubElement(fonts, "cachedir", prefix="xdg").text = "fontconfig"
        _ = (layout.state / "fonts.conf").write_bytes(ET.tostring(fonts) + b"\n")


def exchange(path: Path, command: OpenCommand | StatusCommand) -> LifecycleReply:
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
            client.settimeout(EXCHANGE_SECONDS)
            client.connect(str(path))
            client.sendall(frame(command))
            header = _receive(client, 4)
            (length,) = struct.unpack(">i", header)
            if not 0 < length <= MAXIMUM_REPLY_BYTES:
                return BootRejected(BootFailure.EXCHANGE_FAILED, (f"reply length={length}",))
            return read_lifecycle_reply(_receive(client, length))
    except OSError as error:
        return BootRejected(BootFailure.EXCHANGE_FAILED, (type(error).__name__,))


def _receive(client: socket.socket, length: int) -> bytes:
    data = bytearray()
    while len(data) < length:
        chunk = client.recv(length - len(data))
        if not chunk:
            raise ConnectionError("short reply")
        data.extend(chunk)
    return bytes(data)


def await_endpoint(
    layout: BootLayout, host: subprocess.Popen[bytes]
) -> tuple[Path, str] | BootRejected:
    from composed_host_probe import endpoint

    path = endpoint(layout.work, "ide-lifecycle", layout.runtime)
    deadline = time.monotonic() + ENDPOINT_SECONDS
    while time.monotonic() < deadline:
        if (code := host.poll()) is not None:
            return BootRejected(BootFailure.HOST_EXITED, (f"exit={code}",))
        try:
            document: object = json.loads(path.read_bytes())
        except (OSError, json.JSONDecodeError):
            document = None
        if object_fields(document):
            sock, lifetime = _text(document, "socket"), _text(document, "host")
            if document.get("type") != "KAST_IDE_ENDPOINT" or document.get("root") != str(
                layout.runtime
            ):
                return BootRejected(BootFailure.EXCHANGE_FAILED, ("foreign endpoint",))
            if sock is not None and lifetime is not None:
                return Path(sock), lifetime
        time.sleep(1)
    return BootRejected(BootFailure.ENDPOINT_TIMEOUT)


def open_fixture(
    layout: BootLayout, host: subprocess.Popen[bytes], record: _Exchange
) -> ExchangeOutcome:
    advertised = await_endpoint(layout, host)
    if isinstance(advertised, BootRejected):
        return advertised
    path, lifetime = advertised
    reply = exchange(path, OpenCommand(lifetime, str(layout.workspace)))
    deadline = time.monotonic() + IMPORT_SECONDS
    while True:
        record.record(reply)
        if not isinstance(reply, LifecyclePending):
            return reply
        if (code := host.poll()) is not None:
            return BootRejected(BootFailure.HOST_EXITED, (f"exit={code}",))
        if time.monotonic() >= deadline:
            return BootRejected(BootFailure.IMPORT_TIMEOUT, (reply.stage,))
        time.sleep(2)
        reply = exchange(path, StatusCommand(lifetime))


def stop(host: subprocess.Popen[bytes]) -> bool:
    """Stop the Host's process group; its Gradle daemon detaches and stops through Gradle."""
    for sent in (signal.SIGTERM, signal.SIGKILL):
        if host.poll() is not None:
            break
        try:
            os.killpg(host.pid, sent)
        except ProcessLookupError:
            break
        try:
            _ = host.wait(timeout=STOP_SECONDS)
        except subprocess.TimeoutExpired:
            continue
    return host.poll() is not None


def gradle_daemons(names: Iterable[str]) -> tuple[int, ...]:
    """Daemon process IDs from the `daemon-<pid>.out.log` names in a Gradle home."""
    return tuple(
        sorted(int(match.group(1)) for name in names if (match := _DAEMON.fullmatch(name)))
    )


def _running(pid: int) -> bool:
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def stop_gradle(layout: BootLayout, environment: dict[str, str], evidence: Path) -> bool:
    """Stop daemons registered in the disposable Gradle home only; true once each has exited."""
    if not (layout.gradle / "daemon").is_dir():
        return True
    daemons = gradle_daemons(path.name for path in (layout.gradle / "daemon").glob("*/*.log"))
    try:
        result = subprocess.run(
            [str(layout.workspace / "gradlew"), "--stop"],
            cwd=layout.workspace,
            env=environment,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            timeout=STOP_SECONDS,
            check=False,
        )
        status = f"exit={result.returncode}\n".encode() + result.stdout[-4096:]
    except (OSError, subprocess.TimeoutExpired) as error:
        status = type(error).__name__.encode() + b"\n"
    _ = (evidence / "gradle-stop.log").write_bytes(status)
    # `--stop` returns before a daemon finishes writing its Gradle home on the way out.
    deadline = time.monotonic() + STOP_SECONDS
    while any(map(_running, daemons)) and time.monotonic() < deadline:
        time.sleep(0.5)
    return not any(map(_running, daemons))


def retain_tail(source: Path, destination: Path) -> None:
    if source.is_symlink() or not source.is_file():
        return
    with source.open("rb") as stream:
        size = stream.seek(0, os.SEEK_END)
        _ = stream.seek(max(0, size - MAXIMUM_RETAINED_BYTES))
        _ = destination.write_bytes(stream.read(MAXIMUM_RETAINED_BYTES))


def host_log(layout: BootLayout) -> HostLogFacts:
    log = layout.state / "log/idea.log"
    if not log.is_file():
        return HostLogFacts()
    with log.open(encoding="utf-8", errors="replace") as lines:
        return read_host_log(lines)


def stage(layout: BootLayout, runtime: Path, version: str) -> str | BootRejected:
    """Expand the runtime and write the launch input; returns the runtime's platform build."""
    try:
        build = expand_runtime(runtime, version, layout.target, layout.work)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        return BootRejected(BootFailure.INVALID_RUNTIME, (str(error)[:256],))
    if launch_platform_line(build) is None:
        return BootRejected(BootFailure.WRONG_PLATFORM_LINE, (build,))
    try:
        prepare(layout)
        product = (layout.runtime / layout.target.layout.product).read_bytes()
        vendor = vendor_options_path(product, layout)
        if isinstance(vendor, BootRejected):
            return vendor
        _ = layout.options.write_text(vm_options(layout, vendor.read_text().splitlines()))
    except (OSError, UnicodeDecodeError) as error:
        return BootRejected(BootFailure.LAUNCH_METADATA, (type(error).__name__,))
    return build


def boot(runtime: Path, target: HostPlatform, version: str, evidence: Path) -> BootReport:
    started = time.monotonic()
    work = Path(tempfile.mkdtemp(prefix="kast-host-boot-")).resolve()
    layout = BootLayout(work, target)
    _ = (evidence / "disposable-root.txt").write_text(f"{work}\n")
    build = stage(layout, runtime, version)
    if isinstance(build, BootRejected):
        shutil.rmtree(work, ignore_errors=True)
        return _report(target, "", build)
    environment = launch_environment(layout, target.is_linux and layout.linux_support.is_dir())
    record = _Exchange()
    with (
        (work / "launcher.stdout").open("wb") as output,
        (work / "launcher.stderr").open("wb") as errors,
    ):
        host = subprocess.Popen(
            [str(layout.launcher), "kast-headless"],
            cwd=layout.state,
            env=environment,
            stdin=subprocess.DEVNULL,
            stdout=output,
            stderr=errors,
            start_new_session=True,
        )
        try:
            outcome = open_fixture(layout, host, record)
        finally:
            stopped = stop(host)
    stopped = stop_gradle(layout, environment, evidence) and stopped
    for source, name in (
        (layout.state / "log/idea.log", "idea.log"),
        (work / "launcher.stdout", "launcher.stdout"),
        (work / "launcher.stderr", "launcher.stderr"),
    ):
        retain_tail(source, evidence / name)
    judged = judge(host_log(layout), outcome, str(layout.workspace))
    # A process that did not stop may still write here; keep its roots for investigation.
    if stopped:
        from composed_host_probe import endpoint

        # The Host leaves its endpoint records under /tmp/kast-<owner of state/home>.
        records = endpoint(work, "ide-lifecycle", layout.runtime).parents[2]
        shutil.rmtree(records, ignore_errors=True)
        shutil.rmtree(work, ignore_errors=True)
    return _report(target, build, judged, tuple(record.observed), stopped, started)


def _report(
    target: HostPlatform,
    build: str,
    judged: BootQualified | BootRejected,
    lifecycle: tuple[LifecycleObservation, ...] = (),
    stopped: bool = True,
    started: float | None = None,
) -> BootReport:
    elapsed = 0 if started is None else int((time.monotonic() - started) * 1000)
    if isinstance(judged, BootQualified):
        return BootReport(
            target.value,
            build,
            "QUALIFIED",
            None,
            (),
            judged.bundled,
            judged.custom,
            lifecycle,
            stopped,
            elapsed,
        )
    return BootReport(
        target.value,
        build,
        "REJECTED",
        judged.failure,
        judged.detail,
        (),
        (),
        lifecycle,
        stopped,
        elapsed,
    )


def main(arguments: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    _ = parser.add_argument("--runtime", type=Path, required=True)
    _ = parser.add_argument(
        "--target", type=HostPlatform, choices=tuple(HostPlatform), required=True
    )
    _ = parser.add_argument("--version", required=True)
    _ = parser.add_argument("--evidence", type=Path, required=True)
    parsed = parser.parse_args(arguments)
    target: HostPlatform = parsed.target
    evidence: Path = parsed.evidence
    native = host_platform(platform.system(), platform.machine())
    if native != target:
        report = _report(target, "", BootRejected(BootFailure.WRONG_PLATFORM, (str(native),)))
    elif evidence.exists() or evidence.is_symlink():
        report = _report(target, "", BootRejected(BootFailure.EXISTING_EVIDENCE))
    else:
        evidence.mkdir(parents=True)
        report = boot(parsed.runtime.resolve(), target, parsed.version, evidence)
        _ = (evidence / "host-boot.json").write_text(json.dumps(asdict(report), indent=2) + "\n")
    print(json.dumps({"composed-host-boot": asdict(report)}), file=sys.stderr)
    return 0 if report.outcome == "QUALIFIED" and report.processesStopped else 1


if __name__ == "__main__":
    raise SystemExit(main())
