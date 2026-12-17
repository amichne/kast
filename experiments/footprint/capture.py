"""Retain results from a fresh trial, then uninstall only its verified disposable profile."""

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from check import check
from evidence import extract
from meter import await_exit, subreaper
from storage import inventory


def main():
    import json

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="new output directory")
    parser.add_argument(
        "trial_args", nargs=argparse.REMAINDER, help="arguments for trial.py"
    )
    args = parser.parse_args()
    if "image" in args.trial_args:
        parser.error("use trial.py directly to retain an image")
    args.output.mkdir(mode=0o700)
    scratch = Path(tempfile.mkdtemp(prefix="kast-bench-", dir="/tmp"))
    base = scratch / "run"
    print("Profile retained on failure at", base, flush=True)
    subreaper()
    subprocess.run(
        [sys.executable, Path(__file__).with_name("trial.py"), base, *args.trial_args],
        check=True,
    )
    extract(base)
    if errors := check(base):
        raise RuntimeError(errors)
    data = base / "data"
    (data / "storage.json").write_text(json.dumps(inventory(base), indent=2) + "\n")
    shutil.copytree(data, args.output / "data")
    if errors := check(args.output):
        raise RuntimeError(errors)
    # The runner creates a new HOME, install, store and build home under the private scratch directory.
    home = base / "home"
    command = home / ".local/bin/kast"
    if not command.resolve().is_relative_to(home) or home.is_symlink():
        raise RuntimeError("unexpected installer path")
    subprocess.run(
        [command, "uninstall"],
        cwd=base / "ledger",
        env={"HOME": os.fspath(home), "PATH": "/usr/bin:/bin"},
        stdin=subprocess.DEVNULL,
        check=True,
    )
    await_exit()
    shutil.rmtree(scratch)


if __name__ == "__main__":
    main()
