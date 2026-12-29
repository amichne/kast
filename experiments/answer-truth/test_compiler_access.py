"""Keep the compiler-access check separate from plain source and from the answer key."""

import dataclasses
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import ci_routes as routes
import compiler_access as libs
import impact_session
import review_session
import route_report
from name_frequency import Arm
from test_route_report import receipt


class CompilerAccessTest(unittest.TestCase):
    def test_workload_and_screen_are_fixed_and_distinct_from_source(self):
        self.assertEqual(["ready-13", "ready-15", "ready-03", "ready-05", "ready-09", "ready-12"],
                         routes.ready_screen())
        self.assertEqual(18, len(routes.ready_catalog()))
        rows = []
        for name in routes.ready_screen():
            case = routes.lookup(name)
            original = routes.lookup(name.replace("ready-", "routes-"))
            self.assertEqual(dataclasses.replace(case, name=original.name), original)
            self.assertNotIn(original.name, routes.screen())
            for arm in Arm:
                self.assertNotIn("/opt/kotlin", routes.instructions(original, arm))
                self.assertIn("/opt/kotlin/compiler", routes.instructions(case, arm))
                self.assertNotEqual(routes.fingerprint(case, arm), routes.fingerprint(original, arm))
            rows.append(receipt(case, Arm.SOURCE))
        self.assertEqual(6, route_report.analyze(rows, "screen", 0, ready=True)["exact"])
        self.assertEqual(6, route_report.invoke_check(rows, core=False)["source"]["exact"])
        with self.assertRaises(ValueError):
            route_report.analyze(rows, "screen", 0)
        self.assertEqual(12, len(impact_session.route_controls(ready=True)))

    def test_only_pinned_jars_are_visible_and_replacements_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            build = root / "api"
            build.mkdir()
            for role in ("compiler", "test"):
                jar = build / (role + ".jar")
                jar.write_bytes(b"external dependencies")
                (build / (role + ".cp")).write_text(f"{jar}:{build}/classes")
            folder = root / "jars"
            libs.copy_jars(build, folder)
            manifest = libs.inventory(folder)
            libs.verify(folder, manifest)
            self.assertEqual(["compiler/compiler.jar", "deps/test.jar"], sorted(manifest))
            (folder / "deps/test.jar").write_bytes(b"substituted")
            with self.assertRaises(ValueError):
                libs.verify(folder, manifest)
            (folder / "deps/test.jar").write_bytes(b"external dependencies")
            (folder / "answer").touch()
            with self.assertRaises(ValueError):
                libs.verify(folder, manifest)

    @unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg"), "Linux review tools are not installed")
    def test_only_the_compiler_check_mounts_external_libraries(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            for folder in ("src", "episode", "libraries"):
                (base / folder).mkdir()
            (base / "src/Main.kt").write_text("class Sample")
            (base / "libraries/one.jar").write_bytes(b"test")
            episode = base / "episode"
            review_session.isolate(episode, base / "src", ".")
            subprocess.run(review_session.sandbox(episode), input=b"test ! -e /opt/kotlin", check=True)
            (episode / "libraries").symlink_to(base / "libraries")
            subprocess.run(review_session.sandbox(episode),
                           input=b"test -f /opt/kotlin/one.jar && test ! -w /opt/kotlin/one.jar", check=True)

    @unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg") and
                         Path("/etc/java-21-openjdk/security/java.security").exists(),
                         "Requires Debian OpenJDK 21 and Linux review tools")
    def test_compiler_shell_can_launch_java_source_with_the_system_policy(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            src = base / "src"
            src.mkdir()
            (src / "Main.java").write_text("class Main {}")
            episode = base / "episode"
            episode.mkdir()
            review_session.isolate(episode, src, ".")
            script = """
                set -eu
                test ! -w /etc/java-21-openjdk/security/java.security
                test ! -e /etc/java-21-openjdk/management
                echo 'class Demo { public static void main(String[] args) { System.out.print("ok"); }}' > Demo.java
                java Demo.java
            """
            for marker in ("libraries", "system-jdk"):
                with self.subTest(marker=marker):
                    (episode / marker).mkdir()
                    result = subprocess.run(review_session.sandbox(episode), text=True, input=script, capture_output=True)
                    (episode / marker).rmdir()
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual("ok", result.stdout)
