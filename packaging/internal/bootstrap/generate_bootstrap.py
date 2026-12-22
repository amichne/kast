"""Generate the self-contained public bootstrap from its existing Python owners."""

import argparse
import re
import sys
from collections.abc import Iterable
from pathlib import Path

sys.path.extend(
    [
        str(Path(__file__).resolve().parents[1] / family)
        for family in ("composition", "installation", "product", "runtime")
    ]
    + [str(Path(__file__).resolve().parents[2])]
)

from bootstrap_release import BOOTSTRAP_PINS

HERE = Path(__file__).resolve().parent
INTERNAL = HERE.parent
PACKAGING = INTERNAL.parent
REPOSITORY = PACKAGING.parent

SOURCE_PATHS = {
    "composed_host.py": "composition/composed_host.py",
    "composition_descriptors.py": "composition/composition_descriptors.py",
    "composition_graph.py": "composition/composition_graph.py",
    "composition_index.py": "composition/composition_index.py",
    "composition_platform.py": "composition/composition_platform.py",
    "composition_native.py": "composition/composition_native.py",
    "composition_recipe.py": "composition/composition_recipe.py",
    "composed_host_probe.py": "verification/composed_host_probe.py",
    "runtime_archive.py": "runtime/runtime_archive.py",
    "runtime_base.py": "runtime/runtime_base.py",
}


def validate_members(names: Iterable[str]) -> tuple[str, ...]:
    members = tuple(names)
    if len(set(members)) != len(members) or any(
        not name or Path(name).name != name or name in {".", ".."} or "\\" in name
        for name in members
    ):
        raise ValueError("duplicate or unsafe recipe member")
    return members


def source_file(name: str) -> Path:
    # These recipe inputs stay at the packaging root; the rest live in their family directories.
    if name in {"composed_bundle.py", "managed_headless.py", "uv.lock"}:
        return PACKAGING / name
    relative = SOURCE_PATHS.get(name)
    if relative is None:
        raise ValueError("unknown recipe source member")
    return INTERNAL / relative


def stage_recipe(destination: Path) -> None:
    """Project the existing runtime recipe inventory without changing recorded names."""
    from runtime_base import RECIPE_INPUTS

    members = validate_members(RECIPE_INPUTS)
    files = tuple((name, source_file(name)) for name in members)
    if any(path.is_symlink() or not path.is_file() for _, path in files):
        raise ValueError("missing runtime recipe source")
    destination.mkdir()
    for name, source in files:
        _ = (destination / name).write_bytes(source.read_bytes())


def render() -> bytes:
    """The public installer names only the pinned Go bootstrap of each platform."""
    text = (HERE / "bootstrap.sh.in").read_text()
    mac_bootstrap, linux_bootstrap = BOOTSTRAP_PINS
    for name, value in (
        ("MAC_BOOTSTRAP_URL", mac_bootstrap.url),
        ("MAC_BOOTSTRAP_SHA", mac_bootstrap.sha256),
        ("LINUX_BOOTSTRAP_URL", linux_bootstrap.url),
        ("LINUX_BOOTSTRAP_SHA", linux_bootstrap.sha256),
    ):
        text = text.replace("@" + name + "@", value)
    if re.search(r"@[A-Z_]+@", text):
        raise ValueError("unreplaced installer placeholder")
    return text.encode()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    destination = REPOSITORY / "install.sh"
    expected = render()
    if args.check:
        return 0 if destination.read_bytes() == expected else 1
    _ = destination.write_bytes(expected)
    destination.chmod(0o755)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
