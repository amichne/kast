"""Pinned production analysis roots and reviewed plugin provider containers."""

import zipfile
from pathlib import Path

from composition_descriptors import (
    DescriptorFailure,
    DescriptorRejected,
    DescriptorSelection,
    Provider,
    parse_xml,
    repository_identities,
    select_descriptors,
    xml_bytes,
)
from composition_graph import GraphRejected, ModuleId, ModuleResource, parse_module
from composition_index import IndexRejected, parse_plugin_index
from composition_platform import HostPlatform

BUILD = "263.8311.190"
ARCHIVE_SHA256 = HostPlatform.MACOS_ARM64.layout.archive_sha256

# Roots name semantic, project, index, and backend service owners. Dependencies stay source-owned.
ROOTS = tuple(
    ModuleId(name)
    for name in (
        "intellij.platform.bootstrap",
        "intellij.platform.lang.impl",
        "intellij.platform.externalSystem.impl",
        "intellij.platform.ide.core.plugins",
        "intellij.kotlin.analysis.platform",
        "intellij.kotlin.projectStructure",
        "intellij.kotlin.searching",
        "intellij.kotlin.gradle.tooling",
        "intellij.kotlin.gradle.gradle",
        "kotlin.gradle.gradle-java",
        "intellij.platform.backend",
        "intellij.platform.monolith",
        "intellij.platform.settings.local",
        "intellij.platform.kernel.impl",
        "intellij.platform.backend.workspace.impl",
        "intellij.platform.kernel.backend",
        "intellij.platform.project.backend",
        "intellij.platform.progress.backend",
        "intellij.platform.lang.impl.backend",
        "intellij.platform.editor.backend",
        "intellij.kotlin.codeInsight.base",
        # The inspections of `kast inspection run` and `kast edit cleanup`. It brings the intentions module.
        "intellij.kotlin.codeInsight.inspections",
        # `KotlinDeprecation` reports only what a fix of this module can edit. No module depends on
        # it, and without it the inspection runs and finds nothing.
        "intellij.kotlin.codeInsight.fixes",
        "intellij.platform.indexing.impl",
        # 263 declares the idePlatformKind extension point and its JVM, JS, Wasm, Native and
        # common kinds here; Gradle import fails with an empty platform kind list without it.
        "intellij.kotlin.base.jps",
        # The only provider of the OsCertificatesService application service. No module depends
        # on it, so the closure omits it unless it is a root; without it ConfirmingTrustManager
        # trusts only the JBR roots and ignores the OS trust store and javax.net.ssl.trustStore.
        "intellij.platform.ide.osCertificates",
    )
) + (ModuleId("intellij.platform.starter", "$legacy_jps_module"),)

# These are provider candidates, not unconditional roots. The descriptor closure selects them.
PROVIDERS = (
    ("com.intellij", "", "intellij.idea.community.customization"),
    ("com.intellij.gradle", "gradle-plugin", "intellij.gradle.plugin"),
    ("com.intellij.java", "java", "intellij.java.plugin"),
    ("com.intellij.properties", "properties", "intellij.properties"),
    (
        "intellij.java.aetherDependencyResolver.plugin",
        "java-aetherDependencyResolver-plugin",
        "intellij.java.aetherDependencyResolver.plugin",
    ),
    (
        "com.intellij.structuralSearch",
        "platform-structuralSearch-plugin",
        "intellij.platform.structuralSearch.plugin",
    ),
    (
        "com.intellij.structureView",
        "platform-structureView-plugin",
        "intellij.platform.structureView.plugin",
    ),
    (
        "com.intellij.platform.testRunner",
        "platform-testRunner-plugin",
        "intellij.platform.testRunner.plugin",
    ),
    ("com.intellij.todo", "platform-todo-plugin", "intellij.platform.todo.plugin"),
    # 263 moved these core modules into their own plugins: XML parsing and PSI, VCS and JNA.
    ("com.intellij.xml", "xml-plugin", "intellij.xml.plugin"),
    ("com.intellij.platform.vcs", "platform-vcs-plugin", "intellij.platform.vcs.plugin"),
    ("com.intellij.modules.jna", "jna-plugin", "intellij.jna.plugin"),
    ("org.jetbrains.kotlin", "Kotlin", "intellij.kotlin.plugin"),
    ("org.jetbrains.plugins.gradle", "gradle-java-plugin", "intellij.gradle.java.plugin"),
)

# The plugins composition must select; the composed Host boot smoke requires each to load.
REQUIRED_PLUGINS = ("com.intellij.java", "org.jetbrains.kotlin", "org.jetbrains.plugins.gradle")


XINCLUDE = "{http://www.w3.org/2001/XInclude}include"
# The 263 core descriptor carries only aliases, this UI designer include and content modules.
REVIEWED_CORE_INCLUDES = frozenset({"/META-INF/DesignerCorePlugin.xml"})


def platform_base(core: bytes) -> bytes | DescriptorRejected:
    """The core identity and aliases; selection appends only the content modules it admits."""
    root = parse_xml(core, "com.intellij")
    if isinstance(root, DescriptorRejected):
        return root
    for child in list(root):
        if child.tag == "content":
            root.remove(child)
        elif child.tag == XINCLUDE and child.get("href") in REVIEWED_CORE_INCLUDES:
            root.remove(child)
        elif child.tag not in ("id", "module"):
            return DescriptorRejected(
                DescriptorFailure.UNREVIEWED_INCLUDE, f"com.intellij {child.tag}"
            )
    return xml_bytes(root)


def plan(home: Path) -> DescriptorSelection | DescriptorRejected | GraphRejected | IndexRejected:
    repository = home / "modules/module-descriptors.jar"
    available = repository_identities(repository)
    if isinstance(available, DescriptorRejected):
        return available
    try:
        index = parse_plugin_index((home / "plugins/plugin-classpath.txt").read_bytes())
        if isinstance(index, IndexRejected):
            return index
        by_directory = {plugin.directory: plugin for plugin in index.plugins}
        providers: list[Provider] = []
        with zipfile.ZipFile(repository) as archive:
            for identity, directory, name in PROVIDERS:
                header = archive.read("plugins/" + name + ".xml")
                if identity == "com.intellij":
                    descriptor = index.core_descriptor
                    files: tuple[str, ...] = ()
                else:
                    plugin = by_directory.get(directory)
                    if plugin is None:
                        return DescriptorRejected(DescriptorFailure.UNKNOWN_PROVIDER, identity)
                    descriptor, files = plugin.descriptor, plugin.files
                providers.append(Provider(identity, directory, header, descriptor, files))
        base = platform_base(index.core_descriptor)
        if isinstance(base, DescriptorRejected):
            return base
        return select_descriptors(
            repository,
            available,
            tuple(providers),
            ROOTS,
            REQUIRED_PLUGINS,
            base,
        )
    except (OSError, KeyError, zipfile.BadZipFile):
        return DescriptorRejected(DescriptorFailure.INVALID_REPOSITORY, str(home))


def support_resources(
    home: Path, selection: DescriptorSelection
) -> tuple[ModuleResource, ...] | GraphRejected | DescriptorRejected:
    """Embedded archive bytes do not imply all co-located feature registrations."""
    resources: set[ModuleResource] = set()
    try:
        with zipfile.ZipFile(home / "modules/module-descriptors.jar") as archive:
            for identity in selection.support:
                module = parse_module(archive.read(identity.descriptor), identity)
                if isinstance(module, GraphRejected):
                    return module
                resources.update(module.resources)
        return tuple(sorted(resources))
    except (OSError, KeyError, zipfile.BadZipFile):
        return DescriptorRejected(DescriptorFailure.INVALID_REPOSITORY, str(home))
