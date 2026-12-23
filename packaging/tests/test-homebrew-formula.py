"""The Homebrew formula pins exactly the built bootstrap bytes."""

import hashlib
import tempfile
import unittest
from pathlib import Path

try:
    import homebrew_formula as formula
except ModuleNotFoundError as missing:
    raise SystemExit(
        f"{Path(__file__).name}: module {missing.name} is unavailable; run "
        f"mise run suite packaging/tests/{Path(__file__).name}"
    ) from missing

BASE = "https://github.com/amichne/kast/releases/download/bootstrap-0123456789ab"


class HomebrewFormulaTest(unittest.TestCase):
    def test_the_formula_pins_the_built_files(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            _ = (directory / formula.EXECUTABLE).write_bytes(b"executable")
            _ = (directory / formula.NOTICES).write_bytes(b"notices")
            text = formula.render(directory, "1.0.0-rc.1", BASE)
        for name, content in ((formula.EXECUTABLE, b"executable"), (formula.NOTICES, b"notices")):
            pinned = f'url "{BASE}/{name}"'
            self.assertEqual(1, text.count(pinned))
            following = text.split(pinned, 1)[1]
            self.assertIn(f'sha256 "{hashlib.sha256(content).hexdigest()}"', following)
        self.assertIn('version "1.0.0-rc.1"', text)
        self.assertIn(f'bin.install "{formula.EXECUTABLE}" => "kast"', text)

    def test_an_invalid_input_renders_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            with self.assertRaises(ValueError):
                _ = formula.render(directory, "1.0.0", BASE)
            for version, base in (("1.0", BASE), ("1.0.0", 'https://a/"'), ("1.0.0", "http://a/b")):
                with self.subTest(version=version, base=base), self.assertRaises(ValueError):
                    _ = formula.render(directory, version, base)


if __name__ == "__main__":
    _ = unittest.main()
