"""Exercise compiler callers, Java references, and rejection through an assembled Host."""

from __future__ import annotations

import hashlib
import json
import os
import re
import stat
import subprocess
import sys
from dataclasses import asdict, dataclass
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [
        str(Path(__file__).resolve().parents[1] / "composition"),
        str(Path(__file__).resolve().parents[2]),
    ]

from composition_platform import HostPlatform
from managed_headless import object_fields, object_items

CALLERS = frozenset({"forwardOnce", "mutualSecond", "aliasWrapper", "mutableAliasWrapper"})
CALLERS_QUERY = (
    "query",
    "--name",
    "invokeCallback",
    "--kind",
    "function",
    "--in",
    "invocation",
    "--source-set",
    "main",
    "--relation",
    "callers",
    "--fields",
    "name,signature,location",
    "--json",
)
LINUX_CORE_LIBRARIES = frozenset(
    {
        "ld-linux-x86-64.so.2",
        "ld-linux-aarch64.so.1",
        "libc.so.6",
        "libdl.so.2",
        "libgcc_s.so.1",
        "libm.so.6",
        "libnss_dns.so.2",
        "libnss_files.so.2",
        "libpthread.so.0",
        "libresolv.so.2",
        "librt.so.1",
        "libz.so.1",
    }
)
# Composition lists the constant library names that the selected donor classes look up
# (composition_native.py) and rejects any name missing from these two reviewed sets.
# A system lookup admits the mapped file names below from the core directories.
LINUX_SYSTEM_LOOKUPS: dict[str, re.Pattern[str]] = {
    "c": re.compile(r"libc\.so\.6"),
    "rt": re.compile(r"librt\.so\.1"),
    # 263's LinuxFileSystem reads ext4 case folding through fgetflags in the distribution's
    # libe2p.so.2; without it the platform logs and reports the case sensitivity as unknown,
    # so the runtime does not ship it.
    "libe2p.so.2": re.compile(r"libe2p\.so\.2(?:\.[0-9]+)*"),
}
# Reviewed names the probe does not admit outside the runtime: a Linux Host maps them from
# its own runtime or not at all, and acceptance rejects any other mapping.
LINUX_UNADMITTED_LOOKUPS = frozenset(
    {
        # Windows, Windows CE, macOS, AIX and Solaris libraries.
        "Advapi32",
        "BluetoothApis",
        "Cfgmgr32",
        "Crypt32",
        "Cryptui",
        "Dxva2",
        "IPHlpAPI",
        "Mpr",
        "Netapi32",
        "NtDll",
        "Ole32",
        "OleAut32",
        "Pdh",
        "PowrProf",
        "Rasapi32",
        "Secur32",
        "Shlwapi",
        "Winspool.drv",
        "Wtsapi32",
        "coredll",
        "gdi32",
        "kernel32",
        "msi",
        "opengl32",
        "psapi",
        "setupapi",
        "shell32",
        "user32",
        "version",
        "wevtapi",
        "wininet",
        "wlanapi",
        "ws2_32",
        "/System/Library/Frameworks/AppKit.framework/AppKit",
        "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation",
        "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics",
        "/System/Library/Frameworks/Foundation.framework/Foundation",
        "/System/Library/Frameworks/IOKit.framework/IOKit",
        "/usr/lib/libobjc.A.dylib",
        "Carbon",
        "CoreFoundation",
        "CoreGraphics",
        "CoreServices",
        "DiskArbitration",
        "IOKit",
        "System",
        "/usr/lib/libperfstat.a(shr.o)",
        "/usr/lib/libperfstat.a(shr_64.o)",
        "kstat",
        "kstat2",
        # Linux desktop, printing and device bindings that a headless Host does not use.
        "X11",
        "Xevie",
        "Xext",
        "Xrender",
        "Xtst",
        "libX11.so.6",
        "libXext.so.6",
        "libXrender.so.1",
        "libnotify.so.4",
        "cups",
        "udev",
        # lz4-java falls back to a copy extracted from its jar outside the runtime.
        "lz4-java",
        # The JBR's jrt-fs.jar loads the runtime's own libjimage.so.
        "jimage",
    }
)
LINUX_CORE_LIBRARY_DIRECTORIES = frozenset(
    {
        Path("/lib/x86_64-linux-gnu"),
        Path("/usr/lib/x86_64-linux-gnu"),
        Path("/lib/aarch64-linux-gnu"),
        Path("/usr/lib/aarch64-linux-gnu"),
    }
)


@dataclass(frozen=True, slots=True)
class HostIdentity:
    pid: int
    started: int
    lifetime: str
    workspace: str
    workspaceLifetime: str
    runtimeHome: str
    profile: str
    launcher: str
    libraries: tuple[str, ...]


def fields(value: object) -> dict[object, object]:
    assert object_fields(value), "Expected a public object"
    return value


def items(value: object) -> list[object]:
    assert object_items(value), "Expected public rows"
    return value


def complete(value: object) -> dict[object, object]:
    result = fields(value)
    assert result.get("type") == "COMPLETE", result
    document = fields(result.get("document"))
    assert fields(document.get("coverage")).get("exhaustive") is True, document
    summary = fields(document.get("original_evidence_summary"))
    assert summary.get("failure_count") == 0 and summary.get("omission_count") == 0, summary
    return document


def rejected_reason(result: subprocess.CompletedProcess[bytes]) -> object:
    value = fields(json.loads(result.stdout))
    assert result.returncode != 0 and value.get("type") == "REJECTED_DOCUMENT", value
    return fields(value.get("document")).get("reason")


def workspace_file(document: dict[object, object], file: object) -> Path:
    """Resolve a file against the live root. A baseline's absolute file replaces that root."""
    root = fields(document.get("live")).get("root")
    assert isinstance(root, str) and isinstance(file, str)
    return Path(root) / file


def caller_names(result: dict[object, object], fixture: Path) -> tuple[str, ...]:
    names: list[str] = []
    expected_file = (
        fixture / "forwarding/src/main/kotlin/fixture/staticcallbacks/forwarding/Forwarding.kt"
    )
    for value in items(result.get("items")):
        row = fields(value)
        name = row.get("name")
        assert isinstance(name, str)
        names.append(name)
        assert workspace_file(result, fields(row.get("location")).get("file")) == expected_file
        connections = items(row.get("connections"))
        assert len(connections) == 1
        edge = fields(connections[0])
        assert edge.get("coverage") == "EXACT_COMPILER_CONFIRMED"
        assert edge.get("provenance") == "K2_AUTHORED_SOURCE"
        assert fields(edge.get("target")).get("qualified_identity") == (
            "fixture.staticcallbacks.invocation.invokeCallback"
        )
    return tuple(sorted(names))


def java_reference_contexts(references: dict[object, object], fixture: Path) -> tuple[str, ...]:
    java = fixture / "invocation/src/main/java/fixture/reference/usage/ReadJavaReferences.java"
    contexts = ("IMPORT", "TYPE", "CODE")
    expected = sorted(
        (match.start(), match.end(), context)
        for match, context in zip(
            re.finditer(r"\bNested\b", java.read_text()), contexts, strict=True
        )
    )
    actual: list[tuple[int, int, str]] = []
    for value in items(references.get("items")):
        occurrence = fields(fields(value).get("occurrence"))
        span = fields(occurrence.get("occurrence"))
        assert workspace_file(references, span.get("file")) == java
        location = fields(span.get("range"))
        start, end, context = (
            location.get("start_inclusive"),
            location.get("end_exclusive"),
            occurrence.get("context"),
        )
        assert isinstance(start, int) and isinstance(end, int) and isinstance(context, str)
        actual.append((start, end, context))
        assert occurrence.get("coverage") == "EXACT_COMPILER_CONFIRMED"
        assert occurrence.get("provenance") == "K2_AUTHORED_SOURCE"
        assert fields(occurrence.get("target")).get("qualified_identity") == (
            "fixture.reference.target.ReferenceOuter.Nested"
        )
    assert sorted(actual) == expected, actual
    return contexts


def endpoint(root: Path, kind: str, identity: Path) -> Path:
    digest = hashlib.sha256(os.fsencode(identity)).hexdigest()[:32]
    owner = hashlib.sha256(os.fsencode(root / "state/home")).hexdigest()[:32]
    family = {"ide-lifecycle": "l", "ide-hosted": "h"}[kind]
    return Path("/tmp").resolve() / ("kast-" + owner) / family / digest / "endpoint.json"


def linux_core_library(path: Path) -> bool:
    return path.parent in LINUX_CORE_LIBRARY_DIRECTORIES and (
        path.name in LINUX_CORE_LIBRARIES
        or re.fullmatch(r"libz\.so\.1(?:\.[0-9]+)+", path.name) is not None
        or any(file.fullmatch(path.name) for file in LINUX_SYSTEM_LOOKUPS.values())
    )


def unreviewed_lookups(names: frozenset[str]) -> tuple[str, ...]:
    """Constant donor lookups that neither set above reviews, in name order."""
    return tuple(sorted(names - LINUX_SYSTEM_LOOKUPS.keys() - LINUX_UNADMITTED_LOOKUPS))


def live_host(
    root: Path,
    fixture: Path,
    target: HostPlatform,
    evidence: Path,
    case: str,
    *,
    runtime_home: Path | None = None,
    gradle_native: Path | None = None,
) -> HostIdentity:
    home = root / target.layout.home if runtime_home is None else runtime_home
    launcher = home / ("bin/idea" if target.is_linux else "MacOS/idea")
    paths = (endpoint(root, "ide-lifecycle", home), endpoint(root, "ide-hosted", fixture))
    documents: list[dict[object, object]] = []
    for path, expected_root in zip(paths, (home, fixture), strict=True):
        document = fields(json.loads(path.read_bytes()))
        assert document.get("type") == "KAST_IDE_ENDPOINT" and document.get("root") == str(
            expected_root
        )
        socket = path.with_name("host.sock")
        attributes = socket.lstat()
        assert document.get("socket") == str(socket)
        assert stat.S_ISSOCK(attributes.st_mode) and attributes.st_uid == os.getuid()
        documents.append(document)
    application, workspace = documents
    identity = fields(fields(application.get("application")).get("runtimeIdentity"))
    pid, started, lifetime, profile = (
        identity.get("pid"),
        identity.get("processStartEpochMillis"),
        identity.get("hostLifetime"),
        identity.get("profile"),
    )
    assert isinstance(pid, int) and pid > 0 and isinstance(started, int) and started > 0
    assert isinstance(lifetime, str) and lifetime and isinstance(profile, str)
    # Hosts no longer advertise a mode; a prior managed Host still names MANAGED_HEADLESS.
    assert identity.get("mode", "MANAGED_HEADLESS") == "MANAGED_HEADLESS", "Host mode"
    assert identity.get("ideaHome") == str(home), "Host IDEA home"
    assert Path(profile).is_relative_to(root / "state/home")
    assert application.get("host") == lifetime
    assert all(document.get("hostPid") == pid for document in documents)
    workspace_lifetime = workspace.get("host")
    assert isinstance(workspace_lifetime, str) and workspace_lifetime
    libraries: tuple[str, ...] = ()
    if target.is_linux:
        proc = Path(f"/proc/{pid}")
        assert (proc / "exe").readlink() == launcher
        mappings = (proc / "maps").read_text()
        libraries = tuple(
            sorted(
                {
                    path
                    for line in mappings.splitlines()
                    if (path := line.split(maxsplit=5)[-1]).startswith("/")
                    and ".so" in Path(path).name
                }
            )
        )
    else:
        running = subprocess.check_output(
            ["/bin/ps", "-p", str(pid), "-o", "comm="], text=True
        ).strip()
        assert running == str(launcher), running
    result = HostIdentity(
        pid,
        started,
        lifetime,
        str(fixture),
        workspace_lifetime,
        str(home),
        profile,
        str(launcher),
        libraries,
    )
    _ = (evidence / (case + ".json")).write_text(json.dumps(asdict(result), indent=2) + "\n")
    if target.is_linux:
        assert str(home / "jbr/lib/server/libjvm.so") in libraries
        external = tuple(
            value
            for value in libraries
            if not Path(value).is_relative_to(root)
            and not Path(value).is_relative_to(home)
            and not (gradle_native is not None and Path(value).is_relative_to(gradle_native))
            and not linux_core_library(Path(value))
        )
        assert not external, external
    return result
