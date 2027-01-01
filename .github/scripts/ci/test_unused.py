"""The unused-code command marks through calls and overrides, and closes only over complete answers."""

from __future__ import annotations

import sys
import unittest
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
from pathlib import Path
from types import ModuleType
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[3] / "config/unused/unused"


def load() -> ModuleType:
    loader = SourceFileLoader("unused", str(SCRIPT))
    spec = spec_from_loader(loader.name, loader)
    assert spec is not None
    module = module_from_spec(spec)
    # A dataclass reads its module by name.
    sys.modules[loader.name] = module
    loader.exec_module(module)
    return module


class UnusedTest(unittest.TestCase):
    def setUp(self) -> None:
        self.unused = load()

    def proof(self, name: str, lines: range, *uses: tuple[str, int], complete: bool = True):
        declaration = self.unused.Declaration("a/src/main/A.kt", lines.start, name)
        return self.unused.Proof(declaration, lines, frozenset(uses), complete)

    def states(self, *proofs) -> dict[str, tuple[str, int]]:
        return {item.name: (str(state), wave) for state, wave, item in self.unused.classify(list(proofs))}

    def test_a_use_in_an_unused_declaration_does_not_keep_its_target(self) -> None:
        states = self.states(
            self.proof("leaf", range(20, 25), ("a/src/main/A.kt", 12)),
            self.proof("middle", range(10, 15), ("a/src/main/A.kt", 2)),
            self.proof("top", range(1, 5)),
            self.proof("kept", range(30, 35), ("a/src/main/A.kt", 3), ("a/src/main/B.kt", 3)),
        )

        self.assertEqual(
            {"top": ("UNUSED", 1), "middle": ("UNUSED", 2), "leaf": ("UNUSED", 3), "kept": ("USED", 0)}, states
        )

    def test_recursion_alone_does_not_keep_a_declaration(self) -> None:
        self.assertEqual(
            {"recursive": ("UNUSED", 1)}, self.states(self.proof("recursive", range(1, 9), ("a/src/main/A.kt", 5)))
        )

    def test_a_cycle_that_nothing_enters_is_one_wave_with_the_helpers_below_it(self) -> None:
        states = self.states(
            self.proof("ping", range(1, 5), ("a/src/main/A.kt", 12)),
            self.proof("pong", range(10, 15), ("a/src/main/A.kt", 2)),
            self.proof("helper", range(20, 25), ("a/src/main/A.kt", 13)),
            self.proof("entered", range(30, 35), ("a/src/main/A.kt", 42), ("a/src/main/B.kt", 3)),
            self.proof("back", range(40, 45), ("a/src/main/A.kt", 32)),
        )

        self.assertEqual(
            {
                "ping": ("UNUSED", 1),
                "pong": ("UNUSED", 1),
                "helper": ("UNUSED", 1),
                "entered": ("USED", 0),
                "back": ("USED", 0),
            },
            states,
        )

    def test_test_source_makes_a_separate_state_for_the_whole_tree(self) -> None:
        states = self.states(
            self.proof("seam", range(1, 5), ("a/src/test/ATest.kt", 9)),
            self.proof("helper", range(10, 15), ("a/src/main/A.kt", 3)),
        )

        self.assertEqual({"seam": ("TEST_ONLY", 1), "helper": ("TEST_ONLY", 2)}, states)

    def test_an_open_answer_proves_nothing_about_itself_or_its_callees(self) -> None:
        states = self.states(
            self.proof("open", range(1, 5), complete=False),
            self.proof("callee", range(10, 15), ("a/src/main/A.kt", 3)),
        )

        self.assertEqual({"open": ("UNDECIDED", 0), "callee": ("USED", 0)}, states)

    def test_a_private_constant_is_searched_in_its_own_file_only(self) -> None:
        lines = {
            "a/src/main/A.kt": ["private const val RADIX = 16", "const val SHARED = 1", "const val ALONE = 2"],
            "a/src/main/B.kt": [
                "private const val RADIX = 10",
                "val digit = RADIX + SHARED",
                "private const val serialVersionUID = 1L",
            ],
        }
        found = self.unused.untraced(list(lines), lines)
        self.assertEqual(
            {("a/src/main/A.kt", "RADIX"), ("a/src/main/A.kt", "ALONE")}, {(d.file, d.name) for d in found}
        )

    def test_the_mark_follows_calls_to_overrides_of_reached_classes_only(self) -> None:
        def method(owner: str, name: str, *calls, types: tuple[str, ...] = ()):
            member = self.unused.Member(owner, name, "()V")
            return self.unused.Method(member, 1, 1, frozenset(calls), frozenset(types))

        def item(name: str, parent: str, *methods):
            return self.unused.ClassFile(name, (parent,), methods, frozenset(), "A.kt", "a")

        run = self.unused.Member("Port", "run", "()V")
        classes = {
            "Main": item("Main", "java/lang/Object", method("Main", "main", run, types=("Used",))),
            "Port": item("Port", "java/lang/Object", method("Port", "run")),
            "Used": item("Used", "Port", method("Used", "run"), method("Used", "extra")),
            "Absent": item("Absent", "Port", method("Absent", "run")),
        }

        live_classes, live = self.unused.reached(classes, set())

        self.assertEqual({"Main", "Port", "Used"}, live_classes)
        self.assertEqual({"Main.main", "Port.run", "Used.run"}, {f"{member.owner}.{member.name}" for member in live})

    def test_a_file_of_dead_top_level_functions_gives_its_functions(self) -> None:
        member = self.unused.Member("io/github/amichne/kast/AKt", "dead", "()V")
        method = self.unused.Method(member, 1, 3, frozenset(), frozenset())
        facade = self.unused.ClassFile(member.owner, ("java/lang/Object",), (method,), frozenset(), "A.kt", "kotlin/a")
        file = "kotlin/a/src/main/kotlin/A.kt"
        with patch.object(self.unused, "text_of", lambda _: "package a\n\nfun dead() {}\n"):
            found = self.unused.candidates({member.owner: facade}, [file])

        self.assertEqual([self.unused.Declaration(file, 3, "dead")], found)

    def test_a_switch_with_a_negative_bound_keeps_the_instruction_boundaries(self) -> None:
        # tableswitch at 0, padding to 4, default, low=-1, high=0, two offsets, then return.
        code = bytes([170, 0, 0, 0]) + b"".join(value.to_bytes(4, signed=True) for value in (20, -1, 0, 20, 20))
        reader = self.unused.Reader(bytes(8) + (1).to_bytes(2))
        reader.data = code + bytes([177])

        self.assertEqual([(170, 0), (177, 24)], list(reader.instructions(0, 25)))


if __name__ == "__main__":
    unittest.main()
