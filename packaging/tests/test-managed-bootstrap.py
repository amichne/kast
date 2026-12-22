"""Restricted-PATH contracts; scripted executables are not native qualification."""

import hashlib
import os
import shlex
import shutil
import subprocess
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from unittest.mock import patch

try:
    import bootstrap_release as published
    import generate_bootstrap as generator
except ModuleNotFoundError as missing:
    raise SystemExit(
        f"{Path(__file__).name}: module {missing.name} is unavailable; run "
        f"mise run suite packaging/tests/{Path(__file__).name}"
    ) from missing


def script(path: Path, source: str) -> None:
    _ = path.write_text(source)
    path.chmod(0o755)


class RecipeSourceTest(unittest.TestCase):
    def test_recipe_members_reject_duplicate_and_unsafe_paths(self) -> None:
        for names in (("uv.lock", "uv.lock"), ("../outside",), ("/root",)):
            with self.subTest(names=names), self.assertRaises(ValueError):
                _ = generator.validate_members(names)

    def test_unknown_recipe_source_rejects(self) -> None:
        for unknown in ("unknown.py", "install.sh"):
            with self.subTest(unknown=unknown), self.assertRaises(ValueError):
                _ = generator.source_file(unknown)


class BootstrapTest(unittest.TestCase):
    def test_checked_in_installer_is_the_exact_generated_output(self) -> None:
        self.assertEqual(generator.render(), (generator.REPOSITORY / "install.sh").read_bytes())
        # Linux limits each exec argument to 32 pages, including the terminating NUL.
        self.assertLess(len(generator.render()), 131_072)

    def test_unsupported_platform_rejects_before_any_storage_or_transfer(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            tools = root / "tools"
            tools.mkdir()
            script(tools / "uname", '#!/bin/sh\nprintf "unsupported\\n"\n')
            result = subprocess.run(
                ["/bin/bash", str(generator.REPOSITORY / "install.sh")],
                env={
                    "HOME": str(root / "home"),
                    "PATH": str(tools),
                    "TMPDIR": str(root / "absent"),
                },
                capture_output=True,
                text=True,
                timeout=10,
            )
            self.assertEqual(1, result.returncode)
            self.assertIn("supported complete products", result.stderr)
            self.assertEqual([tools], list(root.iterdir()))

    def test_local_artifact_conflicts_reject_before_downloads(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            bootstrap = root / "install.sh"
            _ = bootstrap.write_bytes(generator.render())
            for arguments in (
                ["--local-artifact", str(root), "--channel", "preview"],
                ["--version", "1.2.3", "--local-artifact", str(root)],
                ["--local-artifact"],
            ):
                with self.subTest(arguments=arguments):
                    result = subprocess.run(
                        ["/bin/bash", str(bootstrap), *arguments],
                        env={"HOME": str(root), "PATH": ""},
                        capture_output=True,
                        text=True,
                        timeout=10,
                    )
                    self.assertEqual(1, result.returncode)
                    self.assertIn("select exactly one build", result.stderr)
                    self.assertEqual([bootstrap], list(root.iterdir()))

    def test_every_selection_runs_only_the_pinned_bootstrap(self) -> None:
        for system, machine in (("Darwin", "arm64"), ("Linux", "x86_64")):
            with self.subTest(system=system), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve()
                tools, home, local = root / "tools", root / "home", root / "local"
                for directory in (tools, home, local):
                    directory.mkdir()
                for name in ("mktemp", "rm", "chmod"):
                    tool = shutil.which(name, path=os.defpath)
                    assert tool is not None
                    (tools / name).symlink_to(tool)
                hasher = shutil.which("shasum", path=os.defpath)
                assert hasher is not None
                (tools / "shasum").symlink_to(hasher)
                script(tools / "sha256sum", f'#!/bin/sh\nexec {shlex.quote(hasher)} -a 256 "$@"\n')
                script(
                    tools / "uname",
                    f'#!/bin/sh\ncase "$1" in -s) echo {system};; '
                    f"-m) echo {machine};; *) exit 91;; esac\n",
                )
                # Scripted process-boundary evidence, not the published executable.
                executable = root / "bootstrap"
                script(executable, '#!/bin/sh\nprintf "%s\\n" "$@"\nexit 4\n')
                pins = tuple(
                    replace(pin, sha256=hashlib.sha256(executable.read_bytes()).hexdigest())
                    for pin in published.BOOTSTRAP_PINS
                )
                with patch.object(generator, "BOOTSTRAP_PINS", pins):
                    installer = root / "install.sh"
                    _ = installer.write_bytes(generator.render())
                pin = pins[0] if system == "Darwin" else pins[1]
                log = root / "transfers"
                script(
                    tools / "curl",
                    '#!/bin/sh\nwhile [ "$#" -gt 1 ]; do\n'
                    'if [ "$1" = --output ]; then destination=$2; fi\nshift\ndone\n'
                    f'printf "%s\\n" "$1" >> {shlex.quote(str(log))}\n'
                    f'[ "$1" = {shlex.quote(pin.url)} ] || exit 92\n'
                    # A transfer carries bytes only, so the installer must set the mode itself.
                    f'/bin/cat {shlex.quote(str(executable))} > "$destination"\n',
                )

                def run(
                    *arguments: str,
                    tools: Path = tools,
                    home: Path = home,
                    root: Path = root,
                    log: Path = log,
                    installer: Path = installer,
                ) -> tuple[subprocess.CompletedProcess[str], list[str]]:
                    log.unlink(missing_ok=True)
                    result = subprocess.run(
                        ["/bin/bash", str(installer), *arguments],
                        env={"HOME": str(home), "PATH": str(tools), "TMPDIR": str(root)},
                        capture_output=True,
                        text=True,
                        timeout=30,
                    )
                    self.assertEqual([], list(home.iterdir()))
                    self.assertFalse(list(root.glob("kast-bootstrap.*")))
                    return result, log.read_text().splitlines() if log.exists() else []

                stable = ("--channel", "stable")
                for arguments, forwarded in (
                    ((), stable),
                    (("--json",), ("--json", *stable)),
                    (("--dry-run",), ("--dry-run", *stable)),
                    (("--channel", "preview", "--json", "--dry-run"), None),
                    (("--version", "1.2.3", "--replace-existing"), None),
                    (("--commit", "abcdef0"), None),
                    # A local directory reaches the executable as its absolute physical path.
                    (("--local-artifact", f"{local}/../local"), ("--local-artifact", str(local))),
                ):
                    result, transfers = run(*arguments)
                    # The executable owns the status and the output.
                    self.assertEqual(4, result.returncode, result.stderr)
                    self.assertEqual(
                        ["install", *(arguments if forwarded is None else forwarded)],
                        result.stdout.splitlines(),
                    )
                    self.assertEqual([pin.url], transfers)
                for retired in (("--recover-only",), ("--private-python-archive", "x")):
                    result, transfers = run(*retired)
                    self.assertEqual(1, result.returncode)
                    self.assertIn("unsupported product installation option", result.stderr)
                    self.assertEqual([], transfers)
                # Bytes other than the pinned ones never run.
                script(executable, '#!/bin/sh\nprintf "must not run\\n"\n')
                result, transfers = run()
                self.assertEqual((1, ""), (result.returncode, result.stdout))
                self.assertIn("bootstrap artifact digest mismatch", result.stderr)
                self.assertEqual([pin.url], transfers)

    def test_bootstrap_pins_name_one_published_release_per_target(self) -> None:
        self.assertRegex(published.TAG, r"\Abootstrap-[0-9a-f]{12}\Z")
        self.assertEqual(
            ["macos-aarch64", "linux-x86_64"], [pin.target for pin in published.BOOTSTRAP_PINS]
        )
        for pin in published.BOOTSTRAP_PINS:
            self.assertRegex(pin.sha256, r"\A[0-9a-f]{64}\Z")
            self.assertEqual(
                f"https://github.com/amichne/kast/releases/download/{published.TAG}"
                f"/kast-bootstrap-{pin.target}",
                pin.url,
            )


if __name__ == "__main__":
    _ = unittest.main()
