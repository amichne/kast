"""Real repository declarations separate archive support from semantic registrations."""

import zipfile
from dataclasses import replace
from pathlib import Path

from composition_descriptors import (
    DescriptorFailure,
    DescriptorRejected,
    DescriptorSelection,
    Provider,
    parse_xml,
    resolve_module,
    select_descriptors,
)
from composition_graph import ModuleId


LEGACY = "$legacy_jps_module"


def provider(descriptor: bytes, *, legacy_root: bool = False) -> Provider:
    # A 263 plugin's own descriptor module is a legacy JPS module, which no plugin content registers.
    namespace = b' namespace="' + LEGACY.encode() + b'"' if legacy_root else b""
    return Provider(
        "p",
        "p",
        b'<plugin id="p"><plugin-descriptor-module name="root"' + namespace + b"/>"
        b'<module name="packed" loading="embedded"/></plugin>',
        descriptor,
        ("lib/root.jar",),
    )


def test_selected_module_registers_required_dependency_and_omits_unselected_content(
    tmp_path: Path,
) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        for name in ("root", "leaf", "other", "packed"):
            archive.writestr(name + ".xml", '<module name="' + name + '"/>')
        archive.writestr("unselected.xml", "malformed unused descriptor")
    available = frozenset(ModuleId(name) for name in ("root", "leaf", "other", "packed"))
    descriptor = (
        b'<idea-plugin><id>p</id><content namespace="jetbrains"><module name="root"><![CDATA['
        b'<idea-plugin><dependencies><module name="leaf"/></dependencies></idea-plugin>'
        b']]></module><module name="leaf"/><module name="other"/></content></idea-plugin>'
    )
    selected = select_descriptors(
        repository,
        available,
        (provider(descriptor),),
        (ModuleId("root"),),
        ("p",),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert isinstance(selected, DescriptorSelection)
    assert {member.module.identity for member in selected.closure.members} == {
        ModuleId("root"),
        ModuleId("leaf"),
    }
    assert selected.support == (ModuleId("packed"),)
    assert selected.omitted == (ModuleId("other"),)
    output = selected.descriptors[0].descriptor
    assert b"<![CDATA[" in output
    parsed = parse_xml(output, "output")
    assert not isinstance(parsed, DescriptorRejected)
    content = parsed.find("content")
    assert content is not None and content.get("namespace") == "jetbrains"
    assert [node.get("name") for node in parsed.findall("./content/module")] == ["root", "leaf"]


def test_unknown_required_plugin_fails_before_a_descriptor_is_emitted(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr("root.xml", '<module name="root"/>')
    selected = select_descriptors(
        repository,
        frozenset({ModuleId("root")}),
        (provider(b"<idea-plugin><id>p</id><depends>missing</depends></idea-plugin>"),),
        (ModuleId("root"),),
        ("p",),
        b"<idea-plugin/>",
    )
    assert selected == DescriptorRejected(DescriptorFailure.UNKNOWN_PROVIDER, "missing")


def test_compiled_plugin_namespace_dependency_selects_its_provider(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(
            f"start_{LEGACY}.xml",
            f'<module name="start" namespace="{LEGACY}"><dependencies>'
            '<module name="p.alias" namespace="$plugin_descriptor_module"/>'
            "</dependencies></module>",
        )
        archive.writestr(f"root_{LEGACY}.xml", f'<module name="root" namespace="{LEGACY}"/>')
        archive.writestr("packed.xml", '<module name="packed"/>')
    available = frozenset(
        (ModuleId("start", LEGACY), ModuleId("root", LEGACY), ModuleId("packed"))
    )
    descriptor = b'<idea-plugin><id>p</id><module value="p.alias"/></idea-plugin>'
    selected = select_descriptors(
        repository,
        available,
        (provider(descriptor, legacy_root=True),),
        (ModuleId("start", LEGACY),),
        (),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert isinstance(selected, DescriptorSelection)
    assert selected.plugins == ("p",)
    assert {member.module.identity for member in selected.closure.members} == {
        ModuleId("start", LEGACY),
        ModuleId("root", LEGACY),
    }
    assert selected.support == (ModuleId("packed"),)


def test_unknown_compiled_plugin_dependency_rejects_with_its_name(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(
            "start.xml",
            '<module name="start"><dependencies>'
            '<module name="absent.plugin" namespace="$plugin_descriptor_module"/>'
            "</dependencies></module>",
        )
    selected = select_descriptors(
        repository,
        frozenset({ModuleId("start")}),
        (provider(b"<idea-plugin><id>p</id></idea-plugin>"),),
        (ModuleId("start"),),
        (),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert selected == DescriptorRejected(DescriptorFailure.UNKNOWN_PROVIDER, "absent.plugin")


def test_provider_descriptor_include_fails_closed(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(f"root_{LEGACY}.xml", f'<module name="root" namespace="{LEGACY}"/>')
        archive.writestr("packed.xml", '<module name="packed"/>')
    descriptor = (
        b'<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude"><id>p</id>'
        b'<xi:include href="unreviewed.xml"/></idea-plugin>'
    )
    selected = select_descriptors(
        repository,
        frozenset({ModuleId("root", LEGACY), ModuleId("packed")}),
        (provider(descriptor, legacy_root=True),),
        (ModuleId("root", LEGACY),),
        ("p",),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert selected == DescriptorRejected(DescriptorFailure.UNREVIEWED_INCLUDE, "p")


def test_core_leaves_the_xml_alias_to_the_263_xml_plugin(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(f"root_{LEGACY}.xml", f'<module name="root" namespace="{LEGACY}"/>')
        archive.writestr("packed.xml", '<module name="packed"/>')
    selected = select_descriptors(
        repository,
        frozenset({ModuleId("root", LEGACY), ModuleId("packed")}),
        (
            provider(
                b'<idea-plugin><id>p</id><module value="com.intellij.modules.xml"/></idea-plugin>',
                legacy_root=True,
            ),
        ),
        (ModuleId("root", LEGACY),),
        ("p",),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert isinstance(selected, DescriptorSelection)
    core = parse_xml(selected.core, "core")
    assert not isinstance(core, DescriptorRejected)
    assert [node.get("value") for node in core.findall("module")] == [
        "com.intellij.modules.java-capable"
    ]


def test_alias_declared_by_two_loaded_descriptors_rejects(tmp_path: Path) -> None:
    """The loader drops the second claimant, and with it every module only that plugin provides."""
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(f"root_{LEGACY}.xml", f'<module name="root" namespace="{LEGACY}"/>')
        archive.writestr("packed.xml", '<module name="packed"/>')
    selected = select_descriptors(
        repository,
        frozenset({ModuleId("root", LEGACY), ModuleId("packed")}),
        (
            provider(
                b'<idea-plugin><id>p</id><module value="shared.alias"/></idea-plugin>',
                legacy_root=True,
            ),
        ),
        (ModuleId("root", LEGACY),),
        ("p",),
        b'<idea-plugin><id>com.intellij</id><module value="shared.alias"/></idea-plugin>',
    )
    assert selected == DescriptorRejected(DescriptorFailure.AMBIGUOUS_ALIAS, "p shared.alias")


def test_closure_module_without_a_candidate_provider_rejects(tmp_path: Path) -> None:
    """263 moved XML parsing into its own plugin; an unoffered owner must not compose a Host."""
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr(
            "root.xml",
            '<module name="root"><dependencies><module name="parser"/></dependencies></module>',
        )
        archive.writestr("parser.xml", '<module name="parser"/>')
        archive.writestr("packed.xml", '<module name="packed"/>')
    descriptor = (
        b'<idea-plugin><id>p</id><content namespace="jetbrains">'
        b'<module name="root" loading="embedded"/></content></idea-plugin>'
    )
    selected = select_descriptors(
        repository,
        frozenset(ModuleId(name) for name in ("root", "parser", "packed")),
        (provider(descriptor),),
        (ModuleId("root"),),
        ("p",),
        b"<idea-plugin><id>com.intellij</id></idea-plugin>",
    )
    assert selected == DescriptorRejected(DescriptorFailure.UNPROVIDED_MODULE, "parser.xml")


def test_ambiguous_namespace_never_selects_the_first_name_match() -> None:
    assert resolve_module(
        ModuleId("same"),
        frozenset(
            {
                ModuleId("same", "one"),
                ModuleId("same", "two"),
            }
        ),
    ) == DescriptorRejected(DescriptorFailure.AMBIGUOUS_MODULE, "same.xml")


def test_exact_namespace_beats_other_same_name_providers() -> None:
    identity = ModuleId("same", "one")
    assert resolve_module(identity, frozenset({identity, ModuleId("same", "two")})) == identity


def test_provider_header_cannot_change_the_admitted_plugin_identity(tmp_path: Path) -> None:
    repository = tmp_path / "modules.jar"
    with zipfile.ZipFile(repository, "w") as archive:
        archive.writestr("root.xml", '<module name="root"/>')
    foreign = replace(
        provider(b"<idea-plugin><id>p</id></idea-plugin>"),
        header=b'<plugin id="foreign"><plugin-descriptor-module name="root"/></plugin>',
    )
    assert select_descriptors(
        repository,
        frozenset({ModuleId("root")}),
        (foreign,),
        (ModuleId("root"),),
        ("p",),
        b"<idea-plugin/>",
    ) == DescriptorRejected(DescriptorFailure.INVALID_XML, "p")
