"""The composed Host boot smoke reads its Host log and lifecycle replies without effects.

Log excerpts are copied from installed-acceptance Host logs of the 263 move: a runtime that
lacked an essential plugin, and one whose Gradle import found no Kotlin platform kinds.
"""

from __future__ import annotations

import json
import struct
from pathlib import Path
from xml.etree import ElementTree as ET

import pytest

import composed_host_boot as boot
from composed_host_boot import (
    BootFailure,
    BootLayout,
    BootQualified,
    BootRejected,
    HostLogFacts,
    LifecycleBlocked,
    LifecycleOpened,
    LifecyclePending,
)
from composition_platform import HostPlatform

ROOT = "/work/boot/workspace"
PREFIX = "2026-12-04 20:49:41,600 [    873]   INFO - #c.i.p.i.b.AppStarter - "
HEALTHY = (
    "2026-12-04 20:49:40,999 [    272]   INFO - #c.i.i.p.PluginManager - Plugin set resolution: "
    "no exclusions",
    PREFIX + "Loaded bundled plugins: com.intellij (com.intellij, 263.8311.190), "
    "Gradle (com.intellij.gradle, 263.8311.190), Java (com.intellij.java, 263.8311.190), "
    "Java Native Access (JNA) (com.intellij.modules.jna, 263.8311.190), "
    "Kotlin (org.jetbrains.kotlin, 263.8311.190-IJ), "
    "Gradle for Java (org.jetbrains.plugins.gradle, 263.8311.190), "
    "Kast Managed Headless Startup (io.github.amichne.kast.managed-headless, 0.0.5176)",
    PREFIX + "Loaded custom plugins: Kast Host (io.github.amichne.kast.ide-hosted, 0.0.5176)",
)
IMPORTED = (
    "2026-12-04 20:50:27,124 [  46397]   INFO - #i.g.a.k.r.h.w.WorkspaceRefreshImportCallback - "
    'kast_workspace_import {"stage":"IMPORT_CALLBACK","outcome":"SUCCEEDED"}'
)
MISSING_ESSENTIAL = (
    "2026-12-04 19:27:48,391 [   1282]   INFO - STDERR - **Corrupted Installation**",
    "2026-12-04 19:27:48,391 [   1282]   INFO - STDERR - Missing essential plugin:",
    "2026-12-04 19:27:48,391 [   1282]   INFO - STDERR - ",
    "2026-12-04 19:27:48,391 [   1282]   INFO - STDERR -   com.intellij.java",
    "2026-12-04 19:27:48,392 [   1283]   INFO - STDERR - ",
    "2026-12-04 19:27:48,392 [   1283]   INFO - STDERR - Please reinstall the IDE.",
    "2026-12-04 19:27:48,392 [   1283]   INFO - STDERR - Exclusion traces:",
    "2026-12-04 19:27:48,392 [   1283]   INFO - STDERR - module intellij.xml.parser "
    "(namespace=jetbrains) is not resolved",
    "2026-12-04 19:27:48,392 [   1283]   INFO - STDERR -   └ module intellij.java.frontback.impl "
    "depends on module intellij.xml.parser which is absent",
)
EMPTY_KINDS = (
    "com.intellij.openapi.externalSystem.model.ExternalSystemException: "
    "Platform kind list is empty",
    "2026-12-04 20:50:27,124 [  46397]   INFO - #i.g.a.k.r.h.w.WorkspaceRefreshImportCallback - "
    'kast_workspace_import {"stage":"IMPORT_CALLBACK","outcome":"FAILED"}',
)

# Issue 1597: a Linux Host whose composition omitted intellij.platform.ide.osCertificates.
OS_TRUST_UNAVAILABLE = (
    "2026-12-10 18:30:30,462 [    982] SEVERE - #c.i.u.n.s.ConfirmingTrustManager - Unable to "
    "build system trusted certificates manager, only JVM-bundled roots will be used: Cannot "
    'invoke "com.intellij.util.net.ssl.OsCertificatesService'
    '.getCustomOsSpecificTrustedCertificates()" because the return value of '
    '"com.intellij.util.net.ssl.OsCertificatesService.getInstance()" is null'
)


def facts(*lines: str) -> HostLogFacts:
    return boot.read_host_log(lines)


def test_healthy_boot_reports_plugin_identities_without_display_name_parentheses() -> None:
    read = facts(*HEALTHY, IMPORTED)
    assert read.resolution == "no exclusions"
    assert read.bundled is not None
    assert read.bundled == frozenset(
        {
            "com.intellij",
            "com.intellij.gradle",
            "com.intellij.java",
            "com.intellij.modules.jna",
            "org.jetbrains.kotlin",
            "org.jetbrains.plugins.gradle",
            "io.github.amichne.kast.managed-headless",
        }
    )
    assert read.custom == frozenset({"io.github.amichne.kast.ide-hosted"})
    assert read.import_succeeded and not read.platform_kind_list_empty
    assert boot.judge(read, LifecycleOpened(ROOT), ROOT) == BootQualified(
        tuple(sorted(read.bundled)), ("io.github.amichne.kast.ide-hosted",)
    )


def test_missing_essential_plugin_outranks_the_launch_failure_it_causes() -> None:
    read = facts(*MISSING_ESSENTIAL)
    assert read.missing_essential == ("com.intellij.java",)
    assert read.unresolved_modules == ("intellij.xml.parser",)
    exited = BootRejected(BootFailure.HOST_EXITED, ("exit=1",))
    assert boot.judge(read, exited, ROOT) == BootRejected(
        BootFailure.MISSING_ESSENTIAL_PLUGIN, ("com.intellij.java",)
    )
    unresolved = facts(*HEALTHY, MISSING_ESSENTIAL[-2])
    assert boot.judge(unresolved, LifecycleOpened(ROOT), ROOT) == BootRejected(
        BootFailure.UNRESOLVED_MODULE, ("intellij.xml.parser",)
    )


def test_empty_platform_kind_list_names_the_import_defect() -> None:
    read = facts(*HEALTHY, *EMPTY_KINDS)
    assert read.platform_kind_list_empty and not read.import_succeeded
    blocked = LifecycleBlocked("IMPORT_FAILED")
    assert boot.judge(read, blocked, ROOT) == BootRejected(BootFailure.PLATFORM_KIND_LIST_EMPTY)
    assert boot.judge(facts(*HEALTHY), blocked, ROOT) == BootRejected(
        BootFailure.IMPORT_BLOCKED, ("IMPORT_FAILED",)
    )


def test_a_trust_manager_without_the_os_trust_store_fails_even_after_an_import() -> None:
    read = facts(*HEALTHY, OS_TRUST_UNAVAILABLE, IMPORTED)
    assert read.os_trust_unavailable and read.import_succeeded
    assert not facts(*HEALTHY, IMPORTED).os_trust_unavailable
    assert boot.judge(read, LifecycleOpened(ROOT), ROOT) == BootRejected(
        BootFailure.OS_TRUST_UNAVAILABLE
    )


@pytest.mark.parametrize(
    ("lines", "expected"),
    [
        (
            (*HEALTHY, "com.intellij.diagnostic.PluginException: cannot load class", IMPORTED),
            BootRejected(BootFailure.PLUGIN_EXCEPTION, ("1",)),
        ),
        (
            (HEALTHY[0].replace("no exclusions", "1 excluded"), *HEALTHY[1:], IMPORTED),
            BootRejected(BootFailure.PLUGIN_EXCLUSION, ("1 excluded",)),
        ),
        ((*HEALTHY[1:], IMPORTED), BootRejected(BootFailure.PLUGINS_UNREPORTED)),
        ((HEALTHY[0], HEALTHY[2], IMPORTED), BootRejected(BootFailure.PLUGINS_UNREPORTED)),
        (
            (*HEALTHY[:2], IMPORTED),
            BootRejected(BootFailure.PLUGIN_NOT_LOADED, ("io.github.amichne.kast.ide-hosted",)),
        ),
        (
            (HEALTHY[0], HEALTHY[1].replace("org.jetbrains.kotlin", "other"), HEALTHY[2]),
            BootRejected(BootFailure.PLUGIN_NOT_LOADED, ("org.jetbrains.kotlin",)),
        ),
        (HEALTHY, BootRejected(BootFailure.IMPORT_UNOBSERVED)),
    ],
)
def test_plugin_and_import_evidence_fail_closed(
    lines: tuple[str, ...], expected: BootRejected
) -> None:
    assert boot.judge(facts(*lines), LifecycleOpened(ROOT), ROOT) == expected


def test_exchange_failures_survive_a_healthy_log() -> None:
    read = facts(*HEALTHY, IMPORTED)
    timeout = BootRejected(BootFailure.IMPORT_TIMEOUT, ("IMPORTING",))
    assert boot.judge(read, timeout, ROOT) == timeout
    assert boot.judge(read, LifecycleOpened("/elsewhere"), ROOT) == BootRejected(
        BootFailure.UNEXPECTED_RESULT, ("opened another root",)
    )


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        (
            b'{"type":"pending","requestId":"r","stage":"IMPORTING","host":"h"}',
            LifecyclePending("IMPORTING"),
        ),
        (
            b'{"type":"opened","target":{"host":"h","project":"p","root":"/work/boot/workspace"}}',
            LifecycleOpened(ROOT),
        ),
        (b'{"type":"blocked","reason":"TRUST_REQUIRED"}', LifecycleBlocked("TRUST_REQUIRED")),
        (
            b'{"type":"blocked","reason":"not a failure"}',
            BootRejected(BootFailure.UNEXPECTED_RESULT, ("blocked",)),
        ),
        (b'{"type":"inspected"}', BootRejected(BootFailure.UNEXPECTED_RESULT, ("inspected",))),
        (b"[]", BootRejected(BootFailure.UNEXPECTED_RESULT, ("reply is not an object",))),
        (b"{", BootRejected(BootFailure.UNEXPECTED_RESULT, ("malformed reply",))),
    ],
)
def test_lifecycle_replies_decode_to_closed_variants(raw: bytes, expected: object) -> None:
    assert boot.read_lifecycle_reply(raw) == expected


def test_requests_are_length_prefixed_lifecycle_commands() -> None:
    opened = boot.frame(boot.OpenCommand("host-1", ROOT))
    (length,) = struct.unpack(">i", opened[:4])
    assert length == len(opened) - 4
    assert json.loads(opened[4:]) == {
        "type": "open",
        "host": "host-1",
        "requestId": "composed-host-boot-open",
        "client": "composed-host-boot",
        "root": ROOT,
        "preparationMillis": 1_020_000,
    }
    assert json.loads(boot.frame(boot.StatusCommand("host-1"))[4:]) == {
        "type": "status",
        "host": "host-1",
        "requestId": "composed-host-boot-open",
    }


MAC = BootLayout(Path("/work/boot"), HostPlatform.MACOS_ARM64)
LINUX = BootLayout(Path("/work/boot"), HostPlatform.LINUX_X86_64)


def product_info(*launches: tuple[str, str]) -> bytes:
    entries = [{"launcherPath": path, "vmOptionsFilePath": options} for path, options in launches]
    return json.dumps({"launch": entries}).encode()


def test_vendor_options_belong_to_the_one_launch_entry_for_this_launcher() -> None:
    mac = product_info(("../MacOS/idea", "../bin/idea.vmoptions"), ("../bin/other", "x"))
    expected = Path("/work/boot/runtime/host/Kast.app/Contents/bin/idea.vmoptions")
    assert boot.vendor_options_path(mac, MAC) == expected
    linux = product_info(("bin/idea", "bin/idea64.vmoptions"))
    assert boot.vendor_options_path(linux, LINUX) == Path(
        "/work/boot/runtime/host/bin/idea64.vmoptions"
    )
    for rejected in (
        product_info(),
        product_info(("../MacOS/idea", "a"), ("../MacOS/idea", "b")),
        product_info(("../MacOS/idea", "../../../../escape.vmoptions")),
        b"{",
    ):
        outcome = boot.vendor_options_path(rejected, MAC)
        assert isinstance(outcome, BootRejected)
        assert outcome.failure == BootFailure.LAUNCH_METADATA


def test_launch_input_satisfies_the_private_state_admission() -> None:
    options = boot.vm_options(MAC, ["-Xmx2048m", "-XX:+UseG1GC"]).splitlines()
    assert options[:2] == ["-Xmx2048m", "-XX:+UseG1GC"]
    for expected in (
        "-Djava.awt.headless=true",
        "-Didea.trust.headless.disabled=false",
        "-Duser.home=/work/boot/state/home",
        "-Djava.io.tmpdir=/work/boot/state/tmp",
        "-Didea.config.path=/work/boot/state/home/config",
        "-Didea.system.path=/work/boot/state/system",
        "-Didea.log.path=/work/boot/state/log",
        "-Didea.plugins.path=/work/boot/state/home/config/plugins",
        "-Dgradle.compatibility.update.interval=0",
        "-Didea.plugins.host=https://plugins.invalid",
    ):
        assert expected in options
    assert "-Djbr.dbus.enabled=false" not in options
    assert "-Djbr.dbus.enabled=false" in boot.vm_options(LINUX, []).splitlines()
    java = "/work/boot/runtime/host/Kast.app/Contents/jbr/Contents/Home"
    assert boot.launch_environment(MAC, False) == {
        "PATH": java + "/bin:/usr/bin:/bin",
        "HOME": "/work/boot/state/home",
        "JAVA_HOME": java,
        "IDEA_JDK": java,
        "IDEA_VM_OPTIONS": "/work/boot/idea.vmoptions",
        "GRADLE_USER_HOME": "/work/boot/gradle",
        "XDG_RUNTIME_DIR": "/work/boot/state/tmp",
        "TMPDIR": "/work/boot/state/tmp",
    }
    linux = boot.launch_environment(LINUX, True)
    assert linux["JAVA_HOME"] == "/work/boot/runtime/host/jbr"
    assert linux["LD_LIBRARY_PATH"] == "/work/boot/runtime/host/lib/kast-linux-support/lib"
    assert linux["FONTCONFIG_FILE"] == "/work/boot/state/fonts.conf"


def test_gradle_daemons_are_named_by_their_output_logs_only() -> None:
    names = ("daemon-4242.out.log", "registry.bin", "daemon-0.out.log", "daemon-17.out.log.1")
    assert boot.gradle_daemons((*names, "daemon-7.out.log")) == (7, 4242)


def test_trust_grants_exactly_the_fixture_root() -> None:
    document = ET.fromstring(boot.trust_document(Path('/work/a "b" & <c>')))
    component = document.find("component")
    assert document.tag == "application" and component is not None
    assert component.get("name") == "Trusted.Paths"
    entries = document.findall("component/option[@name='TRUSTED_PROJECT_PATHS']/map/entry")
    assert [(entry.get("key"), entry.get("value")) for entry in entries] == [
        ('/work/a "b" & <c>', "true")
    ]
