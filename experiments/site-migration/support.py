"""Test support: a small Git workspace whose `gradlew` stands in for the compiler.

The stand-in prints one marked Kotlin warning for each line that calls `old(` or indexes with `[`, and one javac
warning for each Java line that calls `getOld(`, but only while the declaration's header carries the mark.
It fails when a file holds the text `DOES_NOT_COMPILE`.
"""

from __future__ import annotations

import subprocess
from pathlib import Path

GRADLEW = r"""#!/bin/sh
root=$(pwd)
if grep -rq DOES_NOT_COMPILE src; then echo "e: file://$root/src/Broken.kt:1:1 Unresolved reference" >&2; exit 1; fi
grep -q '@Deprecated("kast-compiler-oracle")' src/Api.kt || exit 0
# As the real compilers do, report nothing in a file that suppresses the deprecation warning.
for file in src/*.kt; do
  grep -q '"DEPRECATION"' "$file" && continue
  grep -H -n -E 'old\(|\[' "$file" | grep -v 'fun old' | while IFS=: read -r name line rest; do
    echo "w: file://$root/$name:$line:5 'fun old(): Int' is deprecated. kast-compiler-oracle"
  done
done
for file in src/*.java; do
  [ -f "$file" ] || continue
  grep -q '"deprecation"' "$file" && continue
  grep -H -n 'getOld(' "$file" | while IFS=: read -r name line rest; do
    echo "$root/$name:$line: warning: [deprecation] getOld() in Api has been deprecated"
  done
done
exit 0
"""

FILES = {
    "src/Api.kt": "package demo\n\nfun old(): Int = 1\nfun fresh(): Int = 1\n",
    "src/A.kt": "package demo\n\nval a = old()\nval b = old()\n",
    "src/B.kt": "package demo\nimport demo.old as legacy\n\nval c = holder[0]\nval d = old()\n",
    "src/C.java": "class C {\n  int c = Api.getOld();\n}\n",
}
SITES = ["src/A.kt:3", "src/A.kt:4", "src/B.kt:4", "src/B.kt:5", "src/C.java:2"]


def operator_settings(directory: Path) -> dict[str, str]:
    """The environment of an operator whose own Git settings change what a diff, a checkout and an add do."""
    (directory / "ignored").write_text("*.kt\n", encoding="utf-8")
    (directory / "gitconfig").write_text(
        f"[core]\n\tautocrlf = true\n\texcludesFile = {directory / 'ignored'}\n[diff]\n\tnoprefix = true\n\texternal = false\n"
        "[color]\n\tui = always\n", encoding="utf-8")
    return {"GIT_CONFIG_GLOBAL": str(directory / "gitconfig")}


def git(cwd: Path, *arguments: str) -> str:
    done = subprocess.run(["git", "-c", "user.name=test", "-c", "user.email=test@example.invalid", *arguments], cwd=cwd,
                          capture_output=True, text=True, check=True)
    return done.stdout


def workspace(root: Path) -> str:
    """Create the workspace with one commit and return its SHA."""
    root.mkdir(parents=True, exist_ok=True)
    git(root, "init", "-q")
    for name, text in FILES.items():
        (root / name).parent.mkdir(parents=True, exist_ok=True)
        (root / name).write_text(text, encoding="utf-8")
    (root / "gradlew").write_text(GRADLEW, encoding="utf-8")
    (root / "gradlew").chmod(0o755)
    git(root, "add", "-A")
    git(root, "commit", "-q", "-m", "base")
    return git(root, "rev-parse", "HEAD").strip()


def task(base: str) -> dict:
    return {
        "id": "demo-old", "repository": "example/demo", "base_commit": base, "fix_commit": "0" * 40,
        "change": "Replace each use of `old` with `fresh`.",
        "declaration": {"name": "old", "file": "src/Api.kt", "line": 3, "header": "fun old(): Int = 1", "before": "fun ",
                        "jvm_names": ["getOld"]},
        "compile_tasks": ["compileKotlin"],
        "oracle": {"sites": SITES, "must_migrate": SITES, "hidden": ["src/B.kt:4", "src/C.java:2"],
                   "fix_text": {"src/A.kt:3": "val a = fresh()", "src/A.kt:4": "val b = fresh()"}},
    }
