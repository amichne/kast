"""Check opt-in service startup with isolated observations of the two private endpoints."""

import json
import os
import shutil
import subprocess
import tempfile
import unittest
from dataclasses import asdict, dataclass
from pathlib import Path

ACCESS = Path(__file__).resolve().parents[3] / "config/cloud-session/access"


@dataclass
class Status:
    BackendState: str
    TailscaleIPs: list[str]


@dataclass
class Preferences:
    RunSSH: bool


@unittest.skipUnless(shutil.which("jq") and shutil.which("flock"), "requires jq and flock")
class AccessTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home = Path(temporary.name)
        self.calls = self.home / "calls"
        self.calls.touch()
        self.command("sudo", r"""
case "$*" in
  "-n install -d -m 700 /var/lib/kast-tailnet") ;;
  "-n setsid -f tailscaled --tun=userspace-networking --statedir=/var/lib/kast-tailnet --socket=/var/lib/kast-tailnet/socket")
    touch running ;;
  "-n tailscale --socket=/var/lib/kast-tailnet/socket debug prefs") cat prefs ;;
  "-n tailscale --socket=/var/lib/kast-tailnet/socket status --json")
    test -e running && cat status ;;
  "-n tailscale --socket=/var/lib/kast-tailnet/socket up --ssh --accept-dns=false --timeout=2m --auth-key=file:/dev/stdin")
    cmp - key ;;
  "-n tailscale --socket=/var/lib/kast-tailnet/socket up --ssh --accept-dns=false --timeout=2m") ;;
  *) exit 97 ;;
esac
""")
        self.command("rex", r"""
case "$*" in
  "server start") ;;
  ls) test ! -e reject ;;
  *) exit 97 ;;
esac
""")
        self.status(Status("Running", ["100.64.0.1"]))
        (self.home / "prefs").write_text(json.dumps(asdict(Preferences(True))))

    def status(self, status: Status) -> None:
        (self.home / "status").write_text(json.dumps(asdict(status)))

    def command(self, name: str, body: str) -> None:
        script = self.home / name
        script.write_text(f'#!/bin/bash\nset -eu\necho "{name} $*" >> calls\n' + body)
        script.chmod(0o755)

    def invoke(self, *args: str, success: bool = True) -> subprocess.CompletedProcess[str]:
        result = subprocess.run(
            [ACCESS, *args], cwd=self.home, capture_output=True, text=True,
            env={"HOME": str(self.home), "PATH": f"{self.home}{os.pathsep}/usr/bin:/bin"},
        )
        self.assertEqual(result.returncode == 0, success, result.stderr)
        return result

    def test_default_resume_needs_no_credentials_or_services(self) -> None:
        self.invoke("resume")
        self.assertEqual(self.calls.read_text(), "")

    def test_secret_is_only_read_from_stdin_and_resume_reuses_the_daemon(self) -> None:
        key = self.home / "key"
        key.write_text("test-only-secret\n")
        result = self.invoke("connect", str(key))
        self.invoke("resume")
        log = self.calls.read_text()
        self.assertNotIn("test-only-secret", result.stdout + result.stderr + log)
        self.assertEqual(log.count("setsid"), 1)
        self.assertEqual(log.count(" up "), 1)
        self.assertEqual(log.count("rex ls"), 2)

    def test_restart_reuses_identity_without_another_login(self) -> None:
        self.invoke("connect")
        (self.home / "running").unlink()
        self.invoke("resume")
        self.assertEqual(self.calls.read_text().count("setsid"), 2)
        self.assertEqual(self.calls.read_text().count(" up "), 1)

    def test_process_status_without_address_is_not_ready(self) -> None:
        self.status(Status("Running", []))
        self.invoke("connect", success=False)
        self.assertNotIn("rex", self.calls.read_text())

    def test_running_tailnet_without_ssh_is_not_ready(self) -> None:
        (self.home / "prefs").write_text(json.dumps(asdict(Preferences(False))))
        self.invoke("connect", success=False)
        self.assertNotIn("rex", self.calls.read_text())

    def test_rex_must_answer_a_request(self) -> None:
        (self.home / "reject").touch()
        self.invoke("connect", success=False)
        self.assertIn("rex ls", self.calls.read_text())
