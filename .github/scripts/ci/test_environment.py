"""Exercise provider boundaries with a private home and no installer or network access."""

import json
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SESSION = Path("config/cloud-session")
IMAGE = "ghcr.io/example/baseline"
LATEST = f"sha256:{'b' * 64}"


class EnvironmentTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory(prefix="development home ")
        self.addCleanup(directory.cleanup)
        self.home = Path(directory.name)
        self.checkout = self.home / "checkout"
        self.links = self.home / ".local/bin"
        self.tools = self.checkout / SESSION / "kast-cloud-tools"
        self.data = self.home / ".local/share"
        self.calls = self.home / "calls"
        self.calls.touch()
        for path in (".agents/setup", ".agents/resume", SESSION / "setup", SESSION / "environment"):
            destination = self.checkout / path
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / path, destination)
        self.command(self.tools, 'echo "tools $*" >> "$HOME/calls"')
        self.command(self.links / "kast", 'echo "kast $1" >> "$HOME/calls"')
        self.command(self.checkout / "install.sh", 'echo "install $*" >> "$HOME/calls"')
        self.command(
            self.checkout / "config/cloud-seed/kast-cloud-seed",
            'echo "seed $*" >> "$HOME/calls"; exit "${SEED_RESULT:-0}"',
        )
        (self.checkout / "kast-baseline.json").write_text(json.dumps({"baseline": f"{IMAGE}@sha256:{'a' * 64}"}))
        # The registry answers a token request, then a request for the digest of the tag.
        self.command(
            self.home / "bin/curl",
            """
case "${!#}" in
  "https://ghcr.io/token?scope=repository:example/baseline:pull") echo '{"token": "anonymous"}' ;;
  https://ghcr.io/v2/example/baseline/manifests/latest) printf %s "${LATEST-$DEFAULT_LATEST}" ;;
  *) exit 91 ;;
esac""",
        )

    @staticmethod
    def command(path: Path, body: str) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"#!/bin/bash\nset -eu\n{body}\n")
        path.chmod(0o755)

    def invoke(self, path: str, *args: str, **settings: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [self.checkout / path, *args],
            cwd=self.home,
            env={
                "HOME": str(self.home),
                "PATH": f"{self.home}/bin:/usr/bin:/bin",
                "CLOUD_SESSION_KAST_LINK": str(self.home / "launcher"),
                "DEFAULT_LATEST": LATEST,
                **settings,
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def test_both_adapters_must_delegate_the_entire_setup(self) -> None:
        self.command(self.tools.with_name("environment"), 'echo "$*"; exit 17')
        for path in (".agents/setup", "config/cloud-session/setup", ".agents/resume"):
            with self.subTest(adapter=path):
                result = self.invoke(path)
                self.assertEqual(result.returncode, 17, result.stderr)
                self.assertEqual(result.stdout.strip(), Path(path).name)
                self.assertEqual(self.calls.read_text(), "")

    def test_trust_store_makes_each_directory_of_the_store_private(self) -> None:
        shutil.copy2(ROOT / "config/cloud-seed/kast-cloud-seed", self.checkout / "config/cloud-seed/kast-cloud-seed")
        option = "-Djavax.net.ssl.trustStore=/session/cacerts"
        result = self.invoke("config/cloud-seed/kast-cloud-seed", "trust-store", JAVA_TOOL_OPTIONS=option)
        self.assertEqual(result.returncode, 0, result.stderr)
        store = self.data / "kast-workspaces"
        for directory in (store, store / "shared", store / "shared/gradle"):
            self.assertEqual(directory.stat().st_mode & 0o777, 0o700, directory)
        properties = (store / "shared/gradle/gradle.properties").read_text()
        self.assertIn("systemProp.javax.net.ssl.trustStore=/session/cacerts", properties)
        for path, code in (("/session/cacerts", 0), ("/other/cacerts", 1)):
            option = f"-Djavax.net.ssl.trustStore={path}"
            result = self.invoke("config/cloud-seed/kast-cloud-seed", "trust-store", JAVA_TOOL_OPTIONS=option)
            self.assertEqual(result.returncode, code, result.stderr)
            self.assertEqual((store / "shared/gradle/gradle.properties").read_text(), properties)

    def test_only_preflight_rejection_can_fall_back_to_a_cold_install(self) -> None:
        for code, mode in [("3", "required"), ("1", "auto"), ("2", "auto")]:
            with self.subTest(code=code, mode=mode):
                self.calls.write_text("")
                result = self.invoke(".agents/setup", SEED_RESULT=code, DEV_SEED=mode)
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertEqual(self.calls.read_text().splitlines(), ["tools install", "seed restore"])
        self.calls.write_text("")
        result = self.invoke(".agents/setup", SEED_RESULT="3")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("COLD_PREPARATION", result.stderr)
        self.assertEqual(
            self.calls.read_text().splitlines(),
            [
                "tools install",
                "seed restore",
                "install --channel preview",
                "tools prepare",
                "kast workspace",
                "kast stop",
            ],
        )

    def test_existing_store_is_never_overlaid_and_incomplete_restore_is_rejected(self) -> None:
        (self.data / "kast-workspaces").mkdir(parents=True)
        (self.data / "kast").mkdir()
        (self.data / "kast/management.json").touch()
        result = self.invoke(".agents/setup")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("restore=reused", result.stdout)
        self.assertEqual(
            self.calls.read_text().splitlines(), ["tools install", "tools prepare", "kast workspace", "kast stop"]
        )
        self.calls.write_text("")
        (self.data / "kast-cloud-seed.incomplete").touch()
        for operation in ("setup", "resume"):
            result = self.invoke(f".agents/{operation}")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("SEED_INCOMPLETE", result.stderr)
            self.assertEqual(self.calls.read_text(), "")

    def test_a_claude_session_restores_the_pinned_baseline_and_the_other_sessions_restore_the_seed(self) -> None:
        profile = self.home / ".config/kast/environment.sh"
        profile.parent.mkdir(parents=True)
        profile.write_text("export JAVA_HOME=/pinned\n")
        # The setup keeps the standard output of the preparation, so the fixture reports on the other stream.
        self.command(self.links / "kast", 'echo "kast $1 $2 $3 ${4:-}" >> "$HOME/calls"; echo "java=$JAVA_HOME" >&2')
        for mode in ("auto", "required"):
            with self.subTest(mode=mode):
                self.calls.write_text("")
                result = self.invoke("config/cloud-session/setup", DEV_SEED=mode, JAVA_HOME="/older")
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertNotIn("java=/older", result.stderr)
                self.assertEqual(result.stderr.count("java=/pinned"), 3, result.stderr)
                self.assertIn("restore=baseline gradle=passed upgrade=skipped index=passed", result.stdout)
                self.assertEqual(
                    self.calls.read_text().splitlines(),
                    [
                        "tools install",
                        "install --channel preview",
                        "seed trust-store",
                        "tools gradle",
                        "tools properties",
                        f"kast workspace prepare --baseline {mode}",
                        "tools prepare",
                        f"kast workspace wait --workspace {self.checkout}",
                        f"kast stop --workspace {self.checkout} ",
                    ],
                )
        self.calls.write_text("")
        self.invoke(".agents/setup")
        self.assertIn("seed restore", self.calls.read_text().splitlines())
        self.assertNotIn("--baseline", self.calls.read_text())

    def test_a_claude_session_restores_the_newest_baseline_and_the_pin_only_on_request_or_without_the_registry(self) -> None:
        (self.home / ".config/kast").mkdir(parents=True)
        (self.home / ".config/kast/environment.sh").touch()
        self.command(self.links / "kast", 'echo "kast $*" >> "$HOME/calls"')
        pinned = "kast workspace prepare --baseline auto --json"
        for settings, call, message in (
            ({}, f"{pinned} --from {IMAGE}@{LATEST}", f"baseline={IMAGE}@{LATEST}"),
            ({"CLOUD_SESSION_BASELINE": "pinned"}, pinned, "baseline=pinned"),
            ({"LATEST": ""}, pinned, "BASELINE_LATEST_UNKNOWN"),
            ({"LATEST": "sha256:short"}, pinned, "BASELINE_LATEST_UNKNOWN"),
        ):
            with self.subTest(settings=settings):
                shutil.rmtree(self.data, ignore_errors=True)
                self.calls.write_text("")
                result = self.invoke("config/cloud-session/setup", **settings)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(call, self.calls.read_text().splitlines())
                self.assertIn(message, result.stderr)
        self.calls.write_text("")
        result = self.invoke("config/cloud-session/setup", CLOUD_SESSION_BASELINE="other")
        self.assertEqual(result.returncode, 2)
        self.assertIn("INVALID_SESSION_BASELINE: other", result.stderr)
        self.assertEqual(self.calls.read_text(), "")

    def test_a_setup_with_claude_installs_the_plugin_that_starts_kast_with_each_session(self) -> None:
        (self.home / ".config/kast").mkdir(parents=True)
        (self.home / ".config/kast/environment.sh").touch()
        calls = 'echo "kast $1 $2 ${3:-}" >> "$HOME/calls"'
        for path, claude, kast, code, summary in (
            ("config/cloud-session/setup", False, calls, 0, "stop=passed agent=skipped"),
            ("config/cloud-session/setup", True, calls, 0, "stop=passed agent=passed"),
            ("config/cloud-session/setup", True, f"{calls}; [[ $1 != agent ]]", 1, "stop=passed agent=failed"),
            (".agents/setup", True, calls, 0, "stop=passed agent=skipped"),
        ):
            with self.subTest(path=path, summary=summary):
                self.calls.write_text("")
                if claude:
                    self.command(self.home / "bin/claude", "exit 0")
                self.command(self.links / "kast", kast)
                result = self.invoke(path)
                self.assertEqual(result.returncode, code, result.stderr)
                self.assertIn(summary, result.stdout)
                installed = "kast agent install claude" in self.calls.read_text().splitlines()[-1:]
                self.assertEqual(installed, "agent=skipped" not in summary)

    def test_an_unfinished_preparation_continues_only_in_auto(self) -> None:
        (self.home / ".config/kast").mkdir(parents=True)
        (self.home / ".config/kast/environment.sh").touch()
        self.command(
            self.links / "kast",
            'echo "kast $1 $2" >> "$HOME/calls"; [[ $2 != prepare ]] || { mkdir -p "$HOME/.local/share/kast-workspaces/shared/gradle/caches"; exit 4; }',
        )
        for mode, code, summary in (("auto", 0, "restore=baseline gradle=passed"), ("required", 1, "restore=failed")):
            with self.subTest(mode=mode):
                shutil.rmtree(self.data, ignore_errors=True)
                result = self.invoke("config/cloud-session/setup", DEV_SEED=mode)
                self.assertEqual(result.returncode, code, result.stderr)
                self.assertIn(summary, result.stdout)

    def test_a_second_setup_asks_for_a_refused_baseline_again(self) -> None:
        (self.home / ".config/kast").mkdir(parents=True)
        (self.home / ".config/kast/environment.sh").touch()
        self.command(
            self.checkout / "install.sh",
            'mkdir -p "$HOME/.local/share/kast" "$HOME/.local/share/kast-workspaces"; touch "$HOME/.local/share/kast/management.json"',
        )
        self.command(self.links / "kast", 'echo "kast $1 $2" >> "$HOME/calls"; [[ $2 != prepare || -e $HOME/accept ]]')
        for _ in range(2):
            self.calls.write_text("")
            result = self.invoke("config/cloud-session/setup", DEV_SEED="required")
            self.assertEqual(result.returncode, 1, result.stdout)
            self.assertIn("kast workspace prepare", self.calls.read_text().splitlines())
        (self.home / "accept").touch()
        for restore in ("baseline", "reused"):
            result = self.invoke("config/cloud-session/setup", DEV_SEED="required")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn(f"restore={restore}", result.stdout)

    def test_gradle_gets_the_java_that_kast_names_for_its_import(self) -> None:
        profile = self.home / ".config/kast/environment.sh"
        profile.parent.mkdir(parents=True)
        profile.touch()
        report = 'if [[ $2 == prepare ]]; then echo "$DOCUMENT"; fi'
        self.command(self.links / "kast", f'echo "kast $*" >> "$HOME/calls"; {report}')
        named = json.dumps({"gradleHome": "/store/shared/gradle", "javaHome": "/store/shared/jdks/content"})
        result = self.invoke("config/cloud-session/setup", DOCUMENT=named)
        self.assertEqual(result.returncode, 0, result.stderr)
        calls = self.calls.read_text().splitlines()
        # The first Host names the Java. A new Host then imports the build with it before the setup ends.
        self.assertEqual(
            calls[4:],
            [
                "tools properties",
                f"kast workspace prepare --baseline auto --json --from {IMAGE}@{LATEST}",
                "tools java /store/shared/jdks/content",
                f"kast stop --workspace {self.checkout}",
                "tools prepare",
                f"kast workspace wait --workspace {self.checkout}",
                f"kast stop --workspace {self.checkout}",
            ],
        )
        self.assertNotIn("javaHome", result.stdout)
        self.assertFalse((self.data / "kast-cloud-baseline.prepared").exists())
        for document in (json.dumps({"gradleHome": "/store/shared/gradle"}), "The workspace is ready."):
            with self.subTest(document=document):
                shutil.rmtree(self.data)
                self.calls.write_text("")
                result = self.invoke("config/cloud-session/setup", DOCUMENT=document)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("GRADLE_JAVA_UNKNOWN", result.stderr)
                self.assertIn("gradle=passed", result.stdout)
                self.assertNotIn("tools java", self.calls.read_text())
        shutil.rmtree(self.data)
        self.command(self.tools, 'echo "tools $*" >> "$HOME/calls"; [[ $1 != java ]]')
        result = self.invoke("config/cloud-session/setup", DOCUMENT=named)
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("restore=baseline gradle=failed", result.stdout)

    def test_the_system_trust_store_has_one_password_for_each_gradle_client(self) -> None:
        seed = (ROOT / "config/cloud-seed/kast-cloud-seed").read_text()
        store = self.home / "cacerts"
        store.touch()
        constant = "system_trust_store=/etc/ssl/certs/java/cacerts\n"
        self.assertEqual(seed.count(constant), 1)
        script = self.checkout / "config/cloud-seed/kast-cloud-seed"
        script.write_text(seed.replace(constant, f"system_trust_store={shlex.quote(str(store))}\n"))
        for attempt in ("first", "again"):
            with self.subTest(attempt=attempt):
                result = self.invoke("config/cloud-seed/kast-cloud-seed", "trust-store")
                self.assertEqual(result.returncode, 0, result.stderr)
                properties = (self.data / "kast-workspaces/shared/gradle/gradle.properties").read_text()
                self.assertEqual(
                    [line for line in properties.splitlines() if not line.startswith("#")],
                    [
                        f"systemProp.javax.net.ssl.trustStore={store}",
                        "systemProp.javax.net.ssl.trustStoreType=JKS",
                        "systemProp.javax.net.ssl.trustStorePassword=changeit",
                    ],
                )

    def test_a_refused_baseline_stops_the_setup_and_an_unknown_state_starts_nothing(self) -> None:
        (self.home / ".config/kast").mkdir(parents=True)
        (self.home / ".config/kast/environment.sh").touch()
        self.command(self.links / "kast", 'echo "kast $1 $2" >> "$HOME/calls"; [[ $2 != prepare ]]')
        result = self.invoke("config/cloud-session/setup")
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("restore=failed gradle=skipped", result.stdout)
        self.assertEqual(
            self.calls.read_text().splitlines(),
            [
                "tools install",
                "install --channel preview",
                "seed trust-store",
                "tools gradle",
                "tools properties",
                "kast workspace prepare",
            ],
        )
        self.calls.write_text("")
        self.command(self.links / "kast", 'echo "kast $1 $2" >> "$HOME/calls"')
        self.command(self.tools, 'echo "tools $*" >> "$HOME/calls"; [[ $1 != install ]]')
        result = self.invoke("config/cloud-session/setup")
        self.assertEqual(result.returncode, 1)
        self.assertIn("tools=failed restore=baseline", result.stdout)
        self.assertNotIn("tools properties", self.calls.read_text())
        self.calls.write_text("")
        result = self.invoke("config/cloud-session/setup", CLOUD_SESSION_STATE="other")
        self.assertEqual(result.returncode, 2)
        self.assertIn("INVALID_SESSION_STATE: other", result.stderr)
        self.assertEqual(self.calls.read_text(), "")

    def test_foreign_gradle_link_is_preserved(self) -> None:
        shutil.copy2(ROOT / SESSION / "kast-cloud-tools", self.tools)
        (self.data / "kast-workspaces/shared/gradle").mkdir(parents=True)
        unrelated = self.home / "other"
        unrelated.mkdir()
        (self.home / ".gradle").symlink_to(unrelated)
        result = self.invoke("config/cloud-session/kast-cloud-tools", "gradle")
        self.assertIn("GRADLE_HOME_IN_USE", result.stderr)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((self.home / ".gradle").resolve(), unrelated)

    def prepare_matching_worktree(self) -> Path:
        shutil.copy2(ROOT / SESSION / "kast-cloud-tools", self.tools)
        config = self.home / ".config/kast"
        config.mkdir(parents=True)
        (config / "environment.sh").write_text('export JAVA_HOME="$HOME/java"\n')
        (self.links / "python3").symlink_to(sys.executable)
        self.command(self.home / "java/bin/java", "exit 0")
        (self.links / "java").symlink_to(self.home / "java/bin/java")
        target = self.data / "kast-tools/.github/tools/mintlify"
        self.command(target / "node_modules/.bin/mint", "[[ $* == --version ]]; echo 1.0.0")
        (self.links / "mint").symlink_to(target / "node_modules/.bin/mint")
        (target / "node_modules/mint").mkdir()
        (target / "node_modules/mint/package.json").write_text('{"version":"1"}')
        (target / "package-lock.json").touch()
        self.command(
            self.links / "mise",
            """echo "mise $1" >> "$HOME/calls"
[[ $MISE_OFFLINE == 1 ]]
case "$1" in
  trust) ;;
  ls) cat "$HOME/tools.json" ;;
  *) exit 91 ;;
esac""",
        )
        (self.home / "tools.json").write_text(
            json.dumps({"java": [{"installed": True, "version": "11", "install_path": str(self.home / "java")}]})
        )
        sibling = self.home / "sibling"
        mint = sibling / ".github/tools/mintlify/package.json"
        mint.parent.mkdir(parents=True)
        mint.with_name("package-lock.json").touch()
        mint.write_text('{"dependencies":{"mint":"1"}}')
        (sibling / ".python-version").write_text(f"{sys.version_info.major}.{sys.version_info.minor}")
        (sibling / "mise.toml").write_text('[tools]\njava = "11"\n')
        (sibling / "mise.lock").touch()
        for name in ("mise.toml", "mise.lock"):
            shutil.copy2(sibling / name, config / f"{name}.installed")
        return sibling

    def test_changed_mint_lock_rejects_a_working_cli(self) -> None:
        sibling = self.prepare_matching_worktree()
        (sibling / ".github/tools/mintlify/package-lock.json").write_text("changed")
        result = self.invoke(".agents/resume", DEV_CHECKOUT=str(sibling))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("TOOL_MISMATCH: mint", result.stderr)

    def test_a_task_runner_with_other_bytes_is_never_installed(self) -> None:
        shutil.copy2(ROOT / SESSION / "kast-cloud-tools", self.tools)
        # A PATH of only these commands, because the machine that runs the test can have a mise of its own.
        commands = self.home / "bin"
        commands.mkdir(exist_ok=True)
        for name in ("bash", "dirname", "mkdir", "mktemp", "sha512sum"):
            (commands / name).symlink_to(shutil.which(name) or self.fail(f"MISSING_TOOL: {name}"))
        self.command(commands / "dpkg-query", "echo 'install ok installed'")
        self.command(commands / "uname", "echo Linux x86_64")
        self.command(commands / "docker", "exit 0")
        for served, reason in (("echo changed > $5", "MISE_REJECTED"), ("exit 22", "MISE_UNAVAILABLE")):
            with self.subTest(reason=reason):
                self.command(commands / "curl", f'echo "${{!#}}" >> "$HOME/calls"; {served}')
                result = self.invoke("config/cloud-session/environment", "tools", PATH=str(commands))
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn(reason, result.stderr)
                self.assertFalse((self.links / "mise").exists())
        self.assertRegex(self.calls.read_text(), "^https://registry.npmjs.org/@jdxcode/mise-linux-x64/-/")

    def test_reusing_the_image_needs_no_installer_or_daemon_restart(self) -> None:
        sibling = self.prepare_matching_worktree()
        commands = self.home / "bin"
        self.command(commands / "dpkg-query", "echo 'install ok installed'")
        self.command(commands / "uname", "echo Linux x86_64")
        self.command(commands / "dockerd", "exit 92")
        self.command(commands / "docker", 'echo "docker $*" >> "$HOME/calls"')
        self.command(commands / "curl", 'echo ping >> "$HOME/calls"; echo OK')
        result = self.invoke(
            "config/cloud-session/environment", "tools", DEV_CHECKOUT=str(sibling), DEV_START_DOCKER="1"
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("reuse", result.stdout)
        for _ in range(2):
            result = self.invoke(str(self.links / "docker"), "info", DEV_START_DOCKER="1")
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(
            self.calls.read_text().splitlines(), ["mise trust", "mise ls", "ping", "docker info", "ping", "docker info"]
        )

    def test_resume_accepts_a_matching_worktree_and_rejects_changed_pins_without_installing(self) -> None:
        sibling = self.prepare_matching_worktree()
        (sibling / "dirty").write_text("keep")
        result = self.invoke(".agents/resume", DEV_CHECKOUT=str(sibling))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls.read_text().splitlines(), ["mise trust", "mise ls", "kast --version"])
        self.calls.write_text("")
        (sibling / "mise.toml").write_text('[tools]\njava = "12"\n')
        result = self.invoke(".agents/resume", DEV_CHECKOUT=str(sibling))
        self.assertIn("TOOLS_CHANGED", result.stderr)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls.read_text(), "")
        self.assertEqual((sibling / "dirty").read_text(), "keep")


if __name__ == "__main__":
    unittest.main()
