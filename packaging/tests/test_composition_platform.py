"""Native donors retain the exact operating system and CPU identity."""

import json
import tomllib
from pathlib import Path

import pytest

import composition_recipe
import generate_platform_lines
from composed_bundle import BundleRejected, read_manifest
from composition_platform import (
    DONOR_ORIGIN,
    LAUNCH_PLATFORM_LINE,
    RECORDED_PLATFORM_LINES,
    HostPlatform,
    PlatformLine,
    UnsupportedHost,
    host_platform,
    launch_platform_line,
    recorded_platform_line,
)
from test_composition_bundle import manifest_bytes

REPOSITORY = Path(__file__).resolve().parents[2]


def pinned_baseline_platform_build() -> str:
    """The build that the pinned acceptance baseline's runtimes record."""
    pin = json.loads((REPOSITORY / "config/ci/acceptance-baseline.json").read_text())
    build = pin["platformBuild"]
    assert isinstance(build, str)
    return build


@pytest.mark.parametrize(
    ("build", "launch", "recorded"),
    [
        ("263.8311.190", PlatformLine.IDEA_263, PlatformLine.IDEA_263),
        ("263.1", PlatformLine.IDEA_263, PlatformLine.IDEA_263),
        ("262.10315.125", None, PlatformLine.IDEA_262),
        ("261.22158.277", None, None),
        ("264.1", None, None),
        ("2633.1", None, None),
        ("263", None, None),
        ("263.", None, None),
        ("263.*", None, None),
    ],
)
def test_launch_and_recorded_lines_admit_distinct_builds(
    build: str, launch: PlatformLine | None, recorded: PlatformLine | None
) -> None:
    assert launch_platform_line(build) == launch
    assert recorded_platform_line(build) == recorded


def test_the_launch_line_is_recorded_and_pins_both_build_sources() -> None:
    assert LAUNCH_PLATFORM_LINE in RECORDED_PLATFORM_LINES
    assert len(set(RECORDED_PLATFORM_LINES)) == len(RECORDED_PLATFORM_LINES)
    # The composition donor and the Gradle Host build both compose new products on the launch line.
    assert launch_platform_line(composition_recipe.BUILD) == LAUNCH_PLATFORM_LINE
    catalog = tomllib.loads((REPOSITORY / "gradle/libs.versions.toml").read_text())
    assert launch_platform_line(catalog["versions"]["idea-platform-build"]) == LAUNCH_PLATFORM_LINE


def test_every_layout_keeps_the_license_and_notice_of_its_donor() -> None:
    for target in HostPlatform:
        names = {Path(name).name for name in target.layout.support}
        assert {"LICENSE.txt", "NOTICE.txt"} <= names


def test_no_macos_runtime_is_an_application_bundle() -> None:
    # With Info.plist, macOS judges Kast.app as one application and rejects the vendor's incomplete seal.
    for target in (HostPlatform.MACOS_ARM64, HostPlatform.MACOS_X86_64):
        assert "Info.plist" not in target.layout.support
        assert target.layout.signed_programs == ("MacOS/idea",)


def test_the_cloud_profile_pins_the_linux_donor() -> None:
    pin = json.loads((REPOSITORY / "packaging/cloud/pins.json").read_text())["artifacts"]["idea"]
    assert pin["url"].startswith(DONOR_ORIGIN)
    assert pin["sha256"] == HostPlatform.LINUX_X86_64.layout.archive_sha256
    assert pin["build"] == composition_recipe.BUILD


def test_the_pinned_baseline_records_a_recorded_line() -> None:
    # Upgrade acceptance installs this baseline first; dropping its line breaks every upgrade.
    assert recorded_platform_line(pinned_baseline_platform_build()) is not None


def test_kotlin_receives_the_launch_line_and_the_recorded_lines_as_distinct_types() -> None:
    rendered = generate_platform_lines.render()
    launch = rendered[generate_platform_lines.LAUNCH]
    recorded = rendered[generate_platform_lines.RECORDED]
    assert "enum class LaunchPlatformLine(val line: String)" in launch
    assert "enum class RecordedPlatformLine(val line: String)" in recorded
    assert '    IDEA_263("263")\n}' in launch
    assert '    IDEA_262("262"),\n    IDEA_263("263"),\n}' in recorded


@pytest.mark.parametrize(
    ("system", "machine", "expected"),
    [
        ("Darwin", "arm64", "macos-aarch64"),
        ("Darwin", "x86_64", "macos-x86_64"),
        ("Linux", "aarch64", "linux-aarch64"),
        ("Linux", "arm64", "linux-aarch64"),
        ("Linux", "x86_64", "linux-x86_64"),
        ("Linux", "amd64", "linux-x86_64"),
    ],
)
def test_native_platforms(system: str, machine: str, expected: str) -> None:
    actual = host_platform(system, machine)
    assert isinstance(actual, HostPlatform)
    assert actual.value == expected


def test_unknown_architecture_does_not_fall_back_to_another_cpu() -> None:
    assert host_platform("Linux", "riscv64") == UnsupportedHost("Linux", "riscv64")
    assert isinstance(
        read_manifest(manifest_bytes().replace(b"linux-x86_64", b"linux-riscv64")),
        BundleRejected,
    )
