"""Hand-assembled class files prove the constant lookup scan; unreviewed names stop composition."""

import struct
import zipfile
from pathlib import Path

from composed_host import CompositionFailure, CompositionRejected, native_lookups
from composed_host_probe import (
    LINUX_SYSTEM_LOOKUPS,
    LINUX_UNADMITTED_LOOKUPS,
    linux_core_library,
    unreviewed_lookups,
)
from composition_native import (
    LookupApi,
    NativeLookup,
    NativeLookupScan,
    ScanFailure,
    ScanRejected,
    class_lookups,
    scan,
)

SYMBOL_LOOKUP = "java/lang/foreign/SymbolLookup"
STRING = "Ljava/lang/String;"


class ClassFile:
    """Assemble one class file whose single static method runs the given bytecode."""

    def __init__(self, name: str) -> None:
        self.pool: list[bytes] = []
        self.indexes: dict[bytes, int] = {}
        self.name = self.class_(name)

    def constant(self, entry: bytes, slots: int = 1) -> int:
        if entry not in self.indexes:
            self.indexes[entry] = len(self.pool) + 1
            self.pool.append(entry)
            self.pool.extend([b""] * (slots - 1))
        return self.indexes[entry]

    def utf8(self, value: str) -> int:
        encoded = value.encode()
        return self.constant(struct.pack(">BH", 1, len(encoded)) + encoded)

    def class_(self, name: str) -> int:
        return self.constant(struct.pack(">BH", 7, self.utf8(name)))

    def string(self, value: str) -> int:
        return self.constant(struct.pack(">BH", 8, self.utf8(value)))

    def long(self, value: int) -> int:
        return self.constant(struct.pack(">Bq", 5, value), slots=2)

    def method(self, owner: str, name: str, descriptor: str, *, interface: bool = False) -> int:
        name_type = self.constant(struct.pack(">BHH", 12, self.utf8(name), self.utf8(descriptor)))
        return self.constant(
            struct.pack(">BHH", 11 if interface else 10, self.class_(owner), name_type)
        )

    def build(self, code: bytes) -> bytes:
        method_name, descriptor, attribute = self.utf8("run"), self.utf8("()V"), self.utf8("Code")
        parent = self.class_("java/lang/Object")
        body = struct.pack(">HHI", 8, 4, len(code)) + code + struct.pack(">HH", 0, 0)
        pool = b"".join(entry for entry in self.pool if entry)
        return (
            struct.pack(">IHHH", 0xCAFEBABE, 0, 65, len(self.pool) + 1)
            + pool
            + struct.pack(">HHHH", 0x21, self.name, parent, 0)
            + struct.pack(">H", 0)
            + struct.pack(">HHHHH", 1, 0x09, method_name, descriptor, 1)
            + struct.pack(">HI", attribute, len(body))
            + body
            + struct.pack(">H", 0)
        )


def ldc(index: int) -> bytes:
    return struct.pack(">BB", 18, index) if index < 256 else struct.pack(">BH", 19, index)


def invoke(opcode: int, index: int) -> bytes:
    return struct.pack(">BH", opcode, index)


def symbol_lookup(name: str) -> bytes:
    """SymbolLookup.libraryLookup(name, Arena.global()), as 263's E2pHandles calls it."""
    owner = ClassFile("fixture/E2pHandles")
    arena = owner.method(
        "java/lang/foreign/Arena", "global", "()Ljava/lang/foreign/Arena;", interface=True
    )
    lookup = owner.method(
        SYMBOL_LOOKUP,
        "libraryLookup",
        f"({STRING}Ljava/lang/foreign/Arena;)L{SYMBOL_LOOKUP};",
        interface=True,
    )
    return owner.build(
        ldc(owner.string(name)) + invoke(184, arena) + invoke(184, lookup) + bytes((87, 177))
    )


def system_load(name: str) -> bytes:
    owner = ClassFile("fixture/SystemLoad")
    load = owner.method("java/lang/System", "loadLibrary", f"({STRING})V")
    # A long constant and its pop2 sit between the name and the call.
    return owner.build(
        ldc(owner.string(name))
        + struct.pack(">BH", 20, owner.long(7))
        + bytes((88,))
        + invoke(184, load)
        + bytes((177,))
    )


def jna_load(name: str, owner_class: str = "com/sun/jna/Native") -> bytes:
    owner = ClassFile("fixture/JnaLoad")
    load = owner.method(owner_class, "load", f"({STRING}Ljava/lang/Class;)Lcom/sun/jna/Library;")
    return owner.build(
        ldc(owner.string(name))
        + ldc(owner.class_("fixture/LibC"))
        + invoke(184, load)
        + bytes((87, 177))
    )


def computed_load() -> bytes:
    """A logged message precedes a lookup whose name comes from a field."""
    owner = ClassFile("fixture/ComputedLoad")
    log = owner.method("fixture/Log", "info", f"({STRING})V")
    field = owner.constant(
        struct.pack(
            ">BHH",
            9,
            owner.class_("fixture/Names"),
            owner.constant(struct.pack(">BHH", 12, owner.utf8("NAME"), owner.utf8(STRING))),
        )
    )
    load = owner.method("java/lang/System", "loadLibrary", f"({STRING})V")
    return owner.build(
        ldc(owner.string("loading native support"))
        + invoke(184, log)
        + invoke(178, field)
        + invoke(184, load)
        + bytes((177,))
    )


def path_lookup() -> bytes:
    owner = ClassFile("fixture/PathLookup")
    lookup = owner.method(
        SYMBOL_LOOKUP,
        "libraryLookup",
        f"(Ljava/nio/file/Path;Ljava/lang/foreign/Arena;)L{SYMBOL_LOOKUP};",
        interface=True,
    )
    return owner.build(bytes((1, 1)) + invoke(184, lookup) + bytes((87, 177)))


def jar(path: Path, classes: dict[str, bytes]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        for name, data in classes.items():
            archive.writestr(name, data)


def constants(data: bytes) -> tuple[tuple[LookupApi, str], ...]:
    found = class_lookups(data)
    assert found is not None
    return found.constants


def test_each_lookup_api_records_its_constant_library_name() -> None:
    assert constants(symbol_lookup("libe2p.so.2")) == ((LookupApi.SYMBOL_LOOKUP, "libe2p.so.2"),)
    assert constants(system_load("jnidispatch")) == ((LookupApi.SYSTEM, "jnidispatch"),)
    assert constants(jna_load("c")) == ((LookupApi.JNA_LOAD, "c"),)


def test_a_relocated_jna_copy_is_still_a_lookup() -> None:
    relocated = jna_load("udev", "org/gradle/internal/impldep/com/sun/jna/Native")
    assert constants(relocated) == ((LookupApi.JNA_LOAD, "udev"),)


def test_a_computed_name_is_counted_and_an_earlier_string_is_not_taken_for_it() -> None:
    found = class_lookups(computed_load())
    assert found is not None
    assert (found.owner, found.constants, found.computed) == ("fixture/ComputedLoad", (), 1)


def test_a_path_lookup_is_not_a_library_name_lookup() -> None:
    found = class_lookups(path_lookup())
    assert found is not None
    assert (found.constants, found.computed) == ((), 0)


def test_scan_reads_only_the_named_archives(tmp_path: Path) -> None:
    jar(tmp_path / "lib/a.jar", {"fixture/E2pHandles.class": symbol_lookup("libe2p.so.2")})
    jar(tmp_path / "lib/unselected.jar", {"fixture/SystemLoad.class": system_load("other")})
    result = scan(tmp_path, ("lib/a.jar",))
    assert result == NativeLookupScan(
        (NativeLookup("libe2p.so.2", LookupApi.SYMBOL_LOOKUP, "lib/a.jar", "fixture/E2pHandles"),),
        0,
    )


def test_a_truncated_lookup_class_rejects_the_scan(tmp_path: Path) -> None:
    jar(tmp_path / "lib/a.jar", {"fixture/Broken.class": system_load("c")[:-12]})
    assert scan(tmp_path, ("lib/a.jar",)) == ScanRejected(
        ScanFailure.MALFORMED_CLASS, "lib/a.jar!fixture/Broken.class"
    )
    _ = (tmp_path / "lib/c.jar").write_bytes(b"not a zip")
    assert scan(tmp_path, ("lib/c.jar",)) == ScanRejected(
        ScanFailure.MALFORMED_ARCHIVE, "lib/c.jar"
    )


def test_composition_names_each_unreviewed_lookup_and_its_archive(tmp_path: Path) -> None:
    jar(
        tmp_path / "lib/platform.jar",
        {
            "fixture/E2pHandles.class": symbol_lookup("libe2p.so.2"),
            "fixture/JnaLoad.class": jna_load("libnew.so.1"),
        },
    )
    jar(tmp_path / "lib/util.jar", {"fixture/SystemLoad.class": system_load("kernel32")})
    paths = frozenset({"lib/platform.jar", "lib/util.jar", "lib/notes.txt"})
    assert native_lookups(tmp_path, paths) == CompositionRejected(
        CompositionFailure.UNREVIEWED_NATIVE_LOOKUP, "libnew.so.1 in lib/platform.jar"
    )


def test_composition_keeps_the_reviewed_scan(tmp_path: Path) -> None:
    jar(tmp_path / "lib/platform.jar", {"fixture/E2pHandles.class": symbol_lookup("libe2p.so.2")})
    jar(tmp_path / "lib/util.jar", {"fixture/SystemLoad.class": computed_load()})
    result = native_lookups(tmp_path, frozenset({"lib/platform.jar", "lib/util.jar"}))
    assert isinstance(result, NativeLookupScan)
    assert (result.names, result.computed) == (frozenset({"libe2p.so.2"}), 1)


def test_composition_rejects_a_malformed_selected_class(tmp_path: Path) -> None:
    jar(tmp_path / "lib/a.jar", {"fixture/Broken.class": system_load("c")[:-12]})
    assert native_lookups(tmp_path, frozenset({"lib/a.jar"})) == CompositionRejected(
        CompositionFailure.NATIVE_SCAN_FAILED, "lib/a.jar!fixture/Broken.class"
    )


def test_the_probe_admits_exactly_the_reviewed_system_lookups() -> None:
    assert not LINUX_SYSTEM_LOOKUPS.keys() & LINUX_UNADMITTED_LOOKUPS
    assert unreviewed_lookups(frozenset({"c", "rt", "libe2p.so.2", "kernel32", "libnew"})) == (
        "libnew",
    )
    system = Path("/usr/lib/x86_64-linux-gnu")
    for admitted in ("libc.so.6", "librt.so.1", "libe2p.so.2.3"):
        assert linux_core_library(system / admitted), admitted
    for unadmitted in ("libX11.so.6", "libnotify.so.4", "libudev.so.1", "libcups.so.2"):
        assert not linux_core_library(system / unadmitted), unadmitted
