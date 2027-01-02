"""Check the steps of a fresh cloud session and its offline verification."""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import tempfile
import tomllib
import unittest
from copy import deepcopy
from dataclasses import asdict
from pathlib import Path

from cloud_fixtures import Installation, InstalledBuild, complete_answer

ROOT = Path(__file__).resolve().parents[3]
SETUP = ROOT / "config/cloud-session/setup"
TOOLS = ROOT / "config/cloud-session/kast-cloud-tools"
TASKS = ROOT / "config/ci/tasks/cloud-session.toml"
NATIVE_ANSWERS = ROOT / "kotlin/apps/control/src/test/resources/query-presentation-native.json"


@unittest.skipUnless(shutil.which("jq"), "the offline query check requires jq")
class CloudSessionVerificationTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.calls = self.root / "calls"
        self.task = tomllib.loads(TASKS.read_text())["cloud-session:verify"]["run"]
        (self.root / "config/cloud-session").mkdir(parents=True)
        for script in ("verify", "query.sh", "image"):
            shutil.copy2(SETUP.with_name(script), self.root / "config/cloud-session")
        self.command(".agents/resume", 'echo resume >> "$HOME/calls"')
        # The root user of a Claude session and the user of the image have one setup command each.
        self.command("config/cloud-session/setup", 'echo setup >> "$HOME/calls"')
        self.command(".agents/setup", 'echo setup >> "$HOME/calls"')
        self.command("config/cloud-session/access", "[[ $* == verify ]]")
        self.git("init", "-q")
        # The fake container home and the command logs share this temporary checkout.
        (self.root / ".git/info/exclude").write_text("/*\n")
        self.git("commit", "-qm", "checkout", "--allow-empty")
        self.head = self.git("rev-parse", "HEAD")
        self.command("bin/mise", "exit 91")
        self.command("bin/docker", r"""
case "$1 $2" in
  "run --detach") printf '%s\n' "$@" > "$HOME/container"; echo session ;;
  "exec --user") [[ $3 == root ]] ;;
  "rm --force") rm -f "$HOME/kotlin/apps/control/build/install/kast" ;;
  "network disconnect") echo disconnect >> "$HOME/calls" ;;
  "exec --workdir") bash -euo pipefail -c "${!#}" ;;
  *) exit 91 ;;
esac
""")
        self.command("gradlew", """
echo "gradle $*" >> "$HOME/calls"
if [[ $* == *installDist* ]]; then
  if [[ $BUILD_EXIT != 0 ]]; then exit "$BUILD_EXIT"; fi
  mkdir -p kotlin/apps/control/build/install
  ln -s "$HOME/distribution" kotlin/apps/control/build/install/kast
fi
""")
        self.command("distribution/bin/kast", '[[ $* == --version ]]')
        receipt = self.root / ".local/share/kast/management.json"
        receipt.parent.mkdir(parents=True)
        build = InstalledBuild(self.head, str(self.root / "runtime"))
        receipt.write_text(json.dumps(asdict(Installation(build))))
        self.command("runtime/host/jbr/bin/java", """
[[ $3 == io.github.amichne.kast.cli.KastControlMain && $4 == query ]] || exit 91
echo "compiled query" >> "$HOME/calls"
cat "$HOME/compiled-answer"
""")
        self.command(".local/bin/kast", """
echo "kast $1" >> "$HOME/calls"
case "$1" in
  query)
    if [[ $PWD == "$HOME" ]]; then cat "$HOME/answer"
    else jq --arg root "$PWD" '.document.live.root = $root' "$HOME/answer"; fi
    exit "$QUERY_EXIT" ;;
  stop) ;;
  *) exit 91 ;;
esac
""")
        self.answer = complete_answer()
        self.answer["document"]["live"]["root"] = str(self.root.resolve())
        self.compiled_answer = deepcopy(self.answer)

    def git(self, *args: str) -> str:
        return subprocess.check_output(
            ["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.org", *args],
            cwd=self.root, text=True,
        ).strip()

    def command(self, path: str, body: str) -> None:
        script = self.root / path
        script.parent.mkdir(parents=True, exist_ok=True)
        script.write_text("#!/bin/bash\nset -eu\n" + body + "\n")
        script.chmod(0o700)

    def verify(self, build_exit: int = 0, query_exit: int = 0, **settings: str) -> subprocess.CompletedProcess[str]:
        (self.root / "answer").write_text(json.dumps(self.answer))
        (self.root / "compiled-answer").write_text(json.dumps(self.compiled_answer))
        return subprocess.run(
            ["bash", "-c", self.task], cwd=self.root, text=True, capture_output=True, check=False,
            env={
                "HOME": str(self.root),
                "PATH": f"{self.root}/bin:{self.root}/.local/bin:{os.environ['PATH']}",
                "BUILD_EXIT": str(build_exit),
                "QUERY_EXIT": str(query_exit),
                **settings,
            },
        )

    def test_the_container_gets_the_selected_baseline_and_the_home_of_its_user(self) -> None:
        ubuntu = "mirror.gcr.io/library/ubuntu:24.04@sha256:"
        for settings, baseline, selection, checkout, base in (
            ({}, "required", "pinned", "/home/user/kast", ubuntu),
            ({"CLOUD_SESSION_BASELINE": "latest"}, "required", "latest", "/home/user/kast", ubuntu),
            ({"DEV_IMAGE": "candidate", "DEV_BASELINE": "auto"}, "auto", "pinned", "/home/ubuntu/kast", "candidate"),
        ):
            with self.subTest(settings=settings):
                result = self.verify(**settings)
                self.assertEqual(result.returncode, 0, result.stderr)
                arguments = (self.root / "container").read_text().splitlines()
                for name, value in (
                    ("DEV_BASELINE", baseline), ("CLOUD_SESSION_BASELINE", selection), ("CHECKOUT", checkout)
                ):
                    self.assertIn(f"{name}={value}", arguments)
                self.assertTrue(arguments[-3].startswith(base), arguments)
                self.assertIn("compiledCliQuery=complete", result.stdout)
                self.assertIn("siblingQuerySeconds=", result.stdout)
                self.assertIn("resumeSeconds=", result.stdout)

    def test_build_and_first_query_require_a_disconnected_container(self) -> None:
        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls.read_text().splitlines(), [
            "setup", "disconnect", "gradle --offline :cli:installDist", "gradle --stop",
            "kast query", "compiled query", "kast stop", "gradle --offline --quiet help", "gradle --stop",
            "resume", "kast query", "kast stop", "resume",
        ])
        self.assertRegex(result.stdout, r"compileSeconds=\d+")
        self.assertRegex(result.stdout, r"firstQuerySeconds=\d+")
        self.assertRegex(result.stdout, r"compiledCliQuerySeconds=\d+")

    def test_a_failed_compilation_stops_before_the_query(self) -> None:
        result = self.verify(build_exit=7)
        self.assertEqual(result.returncode, 7, result.stderr)
        self.assertNotIn("kast query", self.calls.read_text())
        self.assertRegex(result.stderr, r"agentShellGradleOffline=failed compileSeconds=\d+")

    def test_setup_must_leave_a_clean_checkout(self) -> None:
        self.git("add", "--force", "gradlew")
        self.assert_checkout_rejected()

    def test_setup_must_not_install_the_distribution(self) -> None:
        install = self.root / "kotlin/apps/control/build/install"
        install.mkdir(parents=True)
        (install / "kast").symlink_to(self.root / "distribution")
        self.assert_checkout_rejected()

    def assert_checkout_rejected(self) -> None:
        result = self.verify()
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("CHECKOUT_NOT_CLEAN", result.stderr)
        self.assertEqual(self.calls.read_text().splitlines(), ["setup", "disconnect"])

    def test_a_failed_first_query_reports_its_duration_and_stops(self) -> None:
        result = self.verify(query_exit=1)
        self.assertEqual(result.returncode, 1)
        self.assertRegex(result.stderr, r"KAST_QUERY_FAILED: firstQuerySeconds=\d+")
        self.assertNotIn("compiled query", self.calls.read_text())

    def test_one_item_with_incomplete_evidence_is_rejected(self) -> None:
        self.answer["document"]["status"] = "PARTIAL"
        self.assert_first_query_rejected()

    def use_inline_answer(self) -> None:
        # A direct CLI invocation has an inline preview instead of a retained row window.
        native = json.loads(NATIVE_ANSWERS.read_text())["cases"]["empty"]["reply"]["document"]
        document = self.answer["document"]
        del document["row_window"]
        document["retention"] = native["retention"]
        invocation = document["invocation"] = native["invocation"]
        invocation["accumulated_row_count"] = invocation["preview"]["row_count"] = 1
        invocation["preview"]["encoded_bytes"] = len(json.dumps(document["items"], separators=(",", ":")).encode())

    def test_a_completed_inline_invocation_does_not_need_a_row_window(self) -> None:
        self.use_inline_answer()
        result = self.verify()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("compiledCliQuery=complete", result.stdout)

    def test_an_inline_preview_must_be_the_whole_completed_result(self) -> None:
        self.use_inline_answer()
        original = self.answer
        for section, key, value in (
            ("stop", "type", "TIME_LIMIT_REACHED"),
            ("preview", "type", "PREFIX"),
            ("preview", "row_count", 0),
            (None, "accumulated_row_count", 2),
        ):
            with self.subTest(section=section, key=key):
                self.answer = deepcopy(original)
                invocation = self.answer["document"]["invocation"]
                target = invocation[section] if section else invocation
                target[key] = value
                self.assert_first_query_rejected()

    def test_no_proof_of_row_completion_is_rejected(self) -> None:
        del self.answer["document"]["row_window"]
        self.assert_first_query_rejected()

    def test_a_complete_page_must_cover_the_entire_result_in_this_checkout(self) -> None:
        original = self.answer
        for section, key, value in (
            ("coverage", "exhaustive", False),
            ("original_evidence_summary", "failure_count", 1),
            ("original_evidence_summary", "omission_count", 1),
            ("row_window", "type", "MORE"),
            ("row_window", "total", 2),
            ("row_window", "end", 0),
            ("evidence_window", "type", "DEFERRED_DETAIL"),
            ("evidence_window", "start", 1),
            ("evidence_window", "total", 1),
            ("live", "root", "/other/checkout"),
        ):
            with self.subTest(section=section, key=key):
                self.answer = deepcopy(original)
                self.answer["document"][section][key] = value
                self.assert_first_query_rejected()

    def test_more_than_one_query_document_is_rejected(self) -> None:
        self.command(".local/bin/kast", '[[ $1 == query ]] || exit 91\ncat "$HOME/answer" "$HOME/answer"')
        self.assert_first_query_rejected()

    def assert_first_query_rejected(self) -> None:
        result = self.verify()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("KAST_QUERY_INCOMPLETE", result.stderr)
        self.assertNotIn("query=complete", result.stdout)

    def test_compiled_cli_must_find_the_expected_name_even_in_the_right_file(self) -> None:
        self.compiled_answer["document"]["items"][0]["name"] = "Other"
        result = self.verify()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertIn("KAST_QUERY_INCOMPLETE", result.stderr)
        self.assertIn("query=complete", result.stdout)
        self.assertNotIn("compiledCliQuery=complete", result.stdout)


class CloudSessionSetupTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve() / "home"
        self.checkout: Path = self.home / "kast"
        self.calls: Path = self.home / "calls"
        self.link: Path = self.home / "link"
        self.bin: Path = self.home / "bin"
        self.bin.mkdir(parents=True)
        self.script: Path = self.checkout / "config/cloud-session/setup"
        self.script.parent.mkdir(parents=True)
        shutil.copy2(SETUP, self.script)
        shutil.copy2(SETUP.with_name("environment"), self.script.parent)
        profile = self.home / ".config/kast/environment.sh"
        profile.parent.mkdir(parents=True)
        profile.touch()

    def run_setup(self, *failing: str) -> subprocess.CompletedProcess[str]:
        stubs = {
            self.checkout / "config/cloud-session/kast-cloud-tools": "tools",
            self.home / ".local/bin/kast": "kast",
            self.bin / "mise": "mise",
            self.bin / "claude": "claude",
            self.checkout / "install.sh": "install",
            self.checkout / "gradlew": "gradlew",
        }
        for path, name in stubs.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            rejected = " | ".join(f'"{call}"*' for call in failing) or '"no call fails"'
            path.write_text(
                f'#!/bin/bash\necho "{name} $*" >> "{self.calls}"\ncase "{name} $*" in {rejected}) exit 7 ;; esac\n'
            )
            path.chmod(0o755)
        self.calls.write_text("")
        return subprocess.run(
            ["bash", self.script],
            cwd=self.home,
            env={
                "HOME": str(self.home),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "DEV_BASELINE": "required",
                "CLOUD_SESSION_BASELINE": "pinned",
                "CLOUD_SESSION_KAST_LINK": str(self.link),
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def test_every_step_runs_in_order(self) -> None:
        result = self.run_setup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("tools=passed restore=baseline gradle=passed index=passed stop=passed", result.stdout)
        self.assertRegex(result.stdout, r"stop=passed agent=passed seconds=\d+\n$")
        self.assertEqual(
            self.calls.read_text().splitlines(),
            [
                "tools install",
                "install --channel preview",
                "tools trust-store",
                "tools gradle",
                "tools properties",
                "kast workspace prepare --baseline required --json",
                "tools prepare",
                f"kast workspace wait --workspace {self.checkout}",
                f"kast stop --workspace {self.checkout}",
                "gradlew --stop",
                "kast agent install claude",
            ],
        )
        subprocess.run([self.link, "status"], check=True)
        self.assertEqual(self.calls.read_text().splitlines()[-1], "kast status")

    def test_a_failed_restore_skips_the_steps_that_need_kast(self) -> None:
        for call in ("install --channel", "tools trust-store", "tools gradle", "kast workspace prepare"):
            with self.subTest(step=call):
                result = self.run_setup(call)
                self.assertEqual(result.returncode, 1)
                self.assertIn("tools=passed restore=failed gradle=skipped index=skipped stop=skipped", result.stdout)
                self.assertTrue(self.calls.read_text().splitlines()[-1].startswith(call))
                self.assertFalse(self.link.exists())

    def test_a_later_failure_is_reported_and_the_host_still_stops(self) -> None:
        for call, name, code in (
            ("tools prepare", "gradle", 1),
            ("kast workspace wait", "index", 1),
            ("kast stop", "stop", 1),
            # A session works without the plugin.
            ("kast agent", "agent", 0),
            ("tools install", "tools", 1),
        ):
            with self.subTest(step=name):
                result = self.run_setup(call)
                self.assertEqual(result.returncode, code)
                self.assertIn(f"{name}=failed", result.stdout)
                self.assertEqual(result.stdout.count("=passed"), 4)
                self.assertIn(f"kast stop --workspace {self.checkout}", self.calls.read_text())


class GradleHomeTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast gradle ")
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve()
        self.store: Path = self.home / ".local/share/kast-workspaces/shared/gradle"
        self.gradle: Path = self.home / ".gradle"

    def link(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", TOOLS, "gradle"],
            env={"HOME": str(self.home), "PATH": os.environ["PATH"]},
            text=True,
            capture_output=True,
            check=False,
        )

    def create_store(self) -> None:
        (self.store / "caches").mkdir(parents=True)
        (self.store / "gradle.properties").write_text("systemProp.javax.net.ssl.trustStore=/cacerts\n")

    def test_the_default_gradle_home_is_the_store_with_the_properties_of_both(self) -> None:
        self.create_store()
        (self.gradle / "native").mkdir(parents=True)
        (self.gradle / "gradle.properties").write_text("org.gradle.java.home=/jdk\n")
        for _ in range(2):
            result = self.link()
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.gradle.resolve(), self.store)
        self.assertEqual(
            (self.gradle / "gradle.properties").read_text(),
            "systemProp.javax.net.ssl.trustStore=/cacerts\norg.gradle.java.home=/jdk\n",
        )

    def test_a_gradle_home_in_use_is_left_as_it_is(self) -> None:
        self.create_store()
        kept = self.gradle / "wrapper/dists"
        kept.mkdir(parents=True)
        (self.gradle / "native").mkdir()
        result = self.link()
        self.assertEqual(result.returncode, 1)
        self.assertIn("GRADLE_HOME_IN_USE", result.stderr)
        self.assertTrue(kept.is_dir())
        self.assertTrue((self.gradle / "native").is_dir())

    def test_no_link_points_at_a_store_that_does_not_exist(self) -> None:
        result = self.link()
        self.assertEqual(result.returncode, 1)
        self.assertIn("GRADLE_HOME_MISSING", result.stderr)
        self.assertFalse(self.gradle.exists())


class ContainerToolsTest(unittest.TestCase):
    """Install the container packages against stub apt-get, curl and sleep commands."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory(prefix="kast tools ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.calls = self.root / "calls"
        self.command("uname", "echo Linux x86_64")
        self.command("sudo", 'exec "$@"')
        self.command("dpkg-query", "exit 1")
        for name in ("curl", "sleep"):
            self.command(name, f'echo "{name} $*" >> "{self.calls}"')

    def command(self, name: str, body: str) -> None:
        path = self.bin / name
        path.write_text(f"#!/usr/bin/env bash\n{body}\n")
        path.chmod(0o755)

    def apt_failing(self, failures: int) -> None:
        count = self.root / "apt-count"
        self.command(
            "apt-get",
            f"""echo "apt-get $1" >> "{self.calls}"
[[ $1 == install ]] || exit 0
n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 ))
echo "$n" > "{count}"
(( n > {failures} )) || {{ echo "E: Failed to fetch 404 Not Found" >&2; exit 100; }}""",
        )

    def run_tools(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", ROOT / "config/cloud-session/environment", "packages"],
            env={"HOME": str(self.root), "PATH": f"{self.bin}:{os.environ['PATH']}"},
            text=True,
            capture_output=True,
            check=False,
        )

    def calls_made(self) -> list[str]:
        return [line.split()[0] + " " + line.split()[1] for line in self.calls.read_text().splitlines()]

    def test_a_failed_install_updates_the_index_and_tries_again(self) -> None:
        self.apt_failing(2)
        result = self.run_tools()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr.count("APT_RETRY"), 2)
        self.assertEqual(
            self.calls_made(),
            ["apt-get update", "apt-get install", "sleep 30"] * 2
            + ["apt-get update", "apt-get install"],
        )

    def test_three_failed_attempts_stop_with_the_apt_exit_code(self) -> None:
        self.apt_failing(3)
        result = self.run_tools()
        self.assertEqual(result.returncode, 100)
        self.assertIn("APT_UNAVAILABLE", result.stderr)
        self.assertEqual(self.calls_made().count("apt-get install"), 3)
        self.assertNotIn("curl -LsSf", self.calls_made())

    def test_the_install_names_the_sandbox_of_the_tool_suites(self) -> None:
        # `./gradlew build` runs experiments/answer-truth, whose sessions need bwrap on Linux.
        self.command("apt-get", f'echo "apt-get $*" >> "{self.calls}"')
        result = self.run_tools()
        self.assertEqual(result.returncode, 0, result.stderr)
        installed = [line.split() for line in self.calls.read_text().splitlines() if line.startswith("apt-get install")]
        self.assertEqual(len(installed), 1, installed)
        self.assertIn("bubblewrap", installed[0])



BUILD = "62e357c98d517d185cb41327f8bb140b69fc999c"


class GradleMemoryLimitTest(unittest.TestCase):
    """A home without installed tools: the state that a failed installation leaves behind."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast memory ")
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve()
        self.properties: Path = self.home / ".gradle/gradle.properties"

    def prepare(self, profile: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", TOOLS, "prepare"],
            env={"HOME": str(self.home), "PATH": os.environ["PATH"], "DEV_PROFILE": profile},
            text=True,
            capture_output=True,
            check=False,
        )

    def test_gradle_is_limited_before_the_step_that_needs_the_tools(self) -> None:
        for profile, limits in {
            "thin": ("org.gradle.workers.max=1", "org.gradle.jvmargs=-Xmx2g "),
            "standard": ("org.gradle.workers.max=2", "org.gradle.jvmargs=-Xmx3g "),
            "evaluation": ("org.gradle.workers.max=4", "org.gradle.jvmargs=-Xmx6g "),
        }.items():
            with self.subTest(profile=profile):
                result = self.prepare(profile)
                self.assertEqual(result.returncode, 1)
                self.assertIn("TOOLS_PROFILE_MISSING", result.stderr)
                written = self.properties.read_text()
                for limit in limits:
                    self.assertEqual(written.count(limit), 1, written)
                self.assertEqual(written.count("org.gradle.jvmargs="), 1, written)
                self.assertNotIn("org.gradle.java.home", written)

    def test_an_unknown_profile_writes_no_limit(self) -> None:
        result = self.prepare("huge")
        self.assertEqual(result.returncode, 2)
        self.assertIn("INVALID_DEV_PROFILE", result.stderr)
        self.assertFalse(self.properties.exists())


class GradleDaemonIdentityTest(unittest.TestCase):
    """One Gradle daemon serves two clients only when both ask for the same Java and the same JVM options."""

    LOCALE = "-Duser.language=en -Duser.country=US"

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast identity ")
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve()
        self.properties: Path = self.home / ".gradle/gradle.properties"
        self.properties.parent.mkdir()
        profile = self.home / ".config/kast/environment.sh"
        profile.parent.mkdir(parents=True)
        profile.write_text("export JAVA_HOME=/opt/java\n")
        self.link: Path = self.home / ".local/share/kast-tools/gradle-java"
        self.imported: Path = self.home / ".local/share/kast-workspaces/shared/jdks/content"
        (self.imported / "bin").mkdir(parents=True)
        (self.imported / "bin/java").touch(mode=0o755)

    def run_tools(self, *arguments: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", TOOLS, *arguments],
            # The shell of an agent names a trust store that the Host never sees.
            env={
                "HOME": str(self.home),
                "PATH": os.environ["PATH"],
                "JAVA_TOOL_OPTIONS": "-Djavax.net.ssl.trustStore=/agent/store.p12",
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def only(self, key: str) -> str:
        lines = [line for line in self.properties.read_text().splitlines() if line.startswith(f"{key}=")]
        self.assertEqual(len(lines), 1, self.properties.read_text())
        return lines[0].removeprefix(f"{key}=")

    def test_the_daemon_takes_its_locale_and_trust_store_from_the_gradle_home(self) -> None:
        store = (
            "systemProp.javax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts\n"
            "systemProp.javax.net.ssl.trustStoreType=JKS\n"
            "systemProp.javax.net.ssl.trustStorePassword=changeit\n"
        )
        self.properties.write_text(store)
        for attempt in ("first", "again"):
            with self.subTest(attempt=attempt):
                result = self.run_tools("properties")
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertTrue(
                    self.only("org.gradle.jvmargs").endswith(
                        f" {self.LOCALE} -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts"
                        " -Djavax.net.ssl.trustStoreType=JKS -Djavax.net.ssl.trustStorePassword=changeit"
                    ),
                    self.only("org.gradle.jvmargs"),
                )
                self.assertTrue(self.properties.read_text().startswith(store))
                self.assertEqual(self.gradle_java(), "/opt/java")

    def test_a_gradle_home_without_a_trust_store_names_only_the_locale(self) -> None:
        result = self.run_tools("properties")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.only("org.gradle.jvmargs").endswith(f"-Dfile.encoding=UTF-8 {self.LOCALE}"))
        self.assertNotIn("trustStore", self.properties.read_text())

    def test_a_trust_store_path_that_gradle_would_split_is_refused(self) -> None:
        self.properties.write_text("systemProp.javax.net.ssl.trustStore=/my certificates/cacerts\n")
        result = self.run_tools("properties")
        self.assertEqual(result.returncode, 1)
        self.assertIn("TRUST_STORE_PATH", result.stderr)
        self.assertNotIn("org.gradle.jvmargs", self.properties.read_text())

    def gradle_java(self) -> str:
        """The properties name one link, and the link names the Java."""
        self.assertEqual(self.only("org.gradle.java.home"), str(self.link))
        return os.readlink(self.link)

    def test_the_java_of_the_import_changes_no_byte_of_the_properties(self) -> None:
        self.assertEqual(self.run_tools("properties").returncode, 0)
        self.assertEqual(self.gradle_java(), "/opt/java")
        # The bytes are an input of the imported model. Other bytes make each new session import the build again.
        before = self.properties.read_bytes()
        result = self.run_tools("java", str(self.imported))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.gradle_java(), str(self.imported))
        self.assertEqual(self.properties.read_bytes(), before)
        # The preparation of the tools writes the properties again.
        self.assertEqual(self.run_tools("properties").returncode, 0)
        self.assertEqual(self.gradle_java(), str(self.imported))
        self.assertEqual(self.properties.read_bytes(), before)

    def test_gradle_returns_to_the_java_of_the_tools_when_the_java_of_the_import_is_gone(self) -> None:
        self.assertEqual(self.run_tools("java", str(self.imported)).returncode, 0)
        self.assertEqual(self.run_tools("properties").returncode, 0)
        self.assertNotIn("GRADLE_JAVA_GONE", self.run_tools("resume").stderr)
        # A Gradle home that names a Java that is gone starts no build. The check of a session reports it.
        shutil.rmtree(self.imported)
        for check in ("resume", "check"):
            self.assertIn("GRADLE_JAVA_GONE", self.run_tools(check).stderr)
        result = self.run_tools("properties")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("GRADLE_JAVA_GONE", result.stderr)
        self.assertEqual(self.gradle_java(), "/opt/java")

    def test_a_home_that_names_the_java_without_the_link_is_still_checked(self) -> None:
        self.properties.write_text(
            f"# Kast Gradle import\norg.gradle.java.home={self.imported}\n# End Kast Gradle import\n"
        )
        self.assertNotIn("GRADLE_JAVA_GONE", self.run_tools("resume").stderr)
        shutil.rmtree(self.imported)
        self.assertIn("GRADLE_JAVA_GONE", self.run_tools("resume").stderr)
        self.assertEqual(self.run_tools("properties").returncode, 0)
        self.assertEqual(self.gradle_java(), "/opt/java")

    def test_a_path_without_a_java_changes_nothing(self) -> None:
        self.assertEqual(self.run_tools("properties").returncode, 0)
        before = self.properties.read_text()
        java = self.gradle_java()
        for arguments in (("java", str(self.home / "absent")), ("java",), ("java", "relative/jdk")):
            with self.subTest(arguments=arguments):
                result = self.run_tools(*arguments)
                self.assertNotEqual(result.returncode, 0)
                self.assertRegex(result.stderr, "GRADLE_JAVA_MISSING|USAGE")
                self.assertEqual(self.properties.read_text(), before)
                self.assertEqual(self.gradle_java(), java)


if __name__ == "__main__":
    unittest.main()
