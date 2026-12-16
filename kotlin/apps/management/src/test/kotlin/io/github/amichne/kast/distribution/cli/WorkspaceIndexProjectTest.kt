package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexProjectTest {
    @Test
    fun `the module table must describe an intact local model`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val root = Files.createDirectory(state.resolve("donor"))
        val files = projectFixture(state, root)
        val layout = IndexProjectLayout(root)
        val system = state.resolve("system")
        fun file(suffix: String) = state.resolve(files.keys.single { it.endsWith(suffix) })
        fun rejects(suffix: String, transform: (String) -> String) {
            val path = file(suffix)
            val original = Files.readString(path)
            Files.writeString(path, transform(original))
            assertNull(layout.select(system), suffix)
            Files.writeString(path, original)
        }
        rejects("/modules.xml") { it.replace("ExternalProjectModuleManager", "Other") }
        rejects("/modules.xml") { it.replace("demo.iml", "../demo.iml") }
        rejects("/modules.xml") { it.replace("demo.iml", "remote.iml") }
        rejects("/modules.xml") { "<!DOCTYPE project SYSTEM 'file:///unused'>" + it }
        rejects("/demo.xml") { "<broken" }
        rejects("/demo.xml") { "<module />" }
        rejects("/demo.xml") { it.replace("NewModuleRootManager", "Other") }
        rejects("/libraries.xml") { it.replace("name=\"lib\"", "name=\"other\"") }
        rejects("/gradle.xml") { it.replace("PROJECT_DIR", "USER_HOME") }
        rejects("/workspace.xml") { it.replace("kast.managed.gradle.import.v1", "unrelated") }
        rejects("/misc.xml") { it.replace("true", "false") }
        rejects("/misc.xml") { it.replace("ProjectRootManager", "Other") }
        rejects("/misc.xml") { it.replace("Kast JBR", "") }
        rejects("/misc.xml") { it.replace("JavaSDK", "") }
        // A build with no project library dependencies needs no library table.
        Files.delete(file("/libraries.xml"))
        Files.writeString(
            file("/demo.xml"),
            """<module><component name="NewModuleRootManager">
                <orderEntry type="inheritedJdk" />
                </component></module>""",
        )
        assertNotNull(layout.select(system))
    }
}

internal fun projectFixture(donor: AdmittedContainer): Map<String, String> =
    projectFixture(donor.state, donor.workspace)

/** A valid project archive whose Gradle binary dependencies are absent on the receiving machine. */
internal fun cachedLibraryArtifact(store: ContainerStore, donor: AdmittedContainer, zip: Path): List<Path> {
    Files.writeString(donor.state.resolve("system/index/saved"), "index")
    val project = projectFixture(donor)
    val table = donor.state.resolve(project.keys.single { it.endsWith("/libraries.xml") })
    val first = store.sharedGradleHome.resolve("caches/9/transforms/key/transformed/lib.jar")
    val second = store.sharedGradleHome.resolve("caches/modules-2/files-2.1/lib.jar")
    val relative = donor.workspace.relativize(first)
    Files.writeString(
        table,
        """<component name="libraryTable"><library name="lib">
            <CLASSES>
                <root url="jar://${'$'}PROJECT_DIR$/$relative!/" />
                <root url="jar://$second!/" />
                <root url="jar://${'$'}PROJECT_DIR$/build/unbuilt.jar!/" />
            </CLASSES>
            <SOURCES><root url="jar://$second-sources.jar!/" /></SOURCES>
        </library></component>""",
    )
    val exported =
        exportWorkspaceIndex(store, donor.owned, zip, WorkspaceSeedScope.WORKSPACE) { Refinement.Refined(Unit) }
            as WorkspaceIndexExport.Exported
    assertEquals(2, exported.manifest.schemaVersion)
    return listOf(first, second)
}

private fun projectFixture(state: Path, workspace: Path): Map<String, String> {
    val id = ContainerId.forWorkspace(workspace)
    val idea = "system/kast-projects/${id.text.take(32)}/.idea"
    val cache = "system/projects/donor.${Integer.toHexString(workspace.toString().hashCode())}"
    val external = "$cache/external_build_system"
    val selected = mutableMapOf<String, String>()
    fun write(path: String, text: String, expected: String = text) {
        val file = state.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        selected[path] = expected
    }
    val properties = containerJson.encodeToString(FixtureProperties(FixtureImport("saved-identity", "private-value")))
    val extra = """<component name="Other" value="private-value" />"""
    write(
        "$idea/workspace.xml",
        """<project>$extra<component name="PropertiesComponent"><![CDATA[$properties]]></component></project>""",
        "saved-identity",
    )
    write("$idea/gradle.xml", GRADLE_LINK, "GradleSettings")
    write("$idea/misc.xml", PROJECT_SETTINGS, "ExternalStorageConfigurationManager")
    write(
        "$cache/cache-state.xml",
        """<project><component name="ExternalSystemProjectTracker">tracker</component>$extra</project>""",
        "tracker",
    )
    write("$cache/project-model-cache/cache.data", "workspace-model")
    write("$external/project.dat", "gradle-model")
    write(
        "$external/project/modules.xml",
        """<project><component name="ExternalProjectModuleManager">
            <modules><module filepath="${'$'}PROJECT_DIR$/.idea/modules/demo.iml" /></modules></component></project>""",
        "demo.iml",
    )
    write(
        "$external/modules/demo.xml",
        """<module><component name="NewModuleRootManager">
            <orderEntry type="inheritedJdk" />
            <orderEntry type="library" name="lib" level="project"/>
            </component></module>""",
        "module",
    )
    write(
        "$external/project/libraries.xml",
        """<component name="libraryTable"><library name="lib" /></component>""",
        "libraryTable",
    )
    for (name in listOf("$cache/indexingStamp/indexingStamp.dat", "$idea/trust.xml", "$cache/lock", "system/other")) {
        val file = state.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, "private-value")
    }
    return selected
}

@kotlinx.serialization.Serializable private data class FixtureProperties(val keyToString: FixtureImport)

@kotlinx.serialization.Serializable
private data class FixtureImport(
    @kotlinx.serialization.SerialName("kast.managed.gradle.import.v1") val identity: String,
    val password: String,
)

private const val GRADLE_LINK =
    """<project><component name="GradleSettings">
            <option name="oldSetting" value="private-value" />
            <option name="linkedExternalProjectsSettings"><GradleProjectSettings>
            <option name="externalProjectPath" value="${'$'}PROJECT_DIR$" />
            </GradleProjectSettings></option></component></project>"""

private const val PROJECT_SETTINGS =
    """<project><component name="ExternalStorageConfigurationManager" enabled="true" />
            <component name="ProjectRootManager" version="2" project-jdk-name="Kast JBR" project-jdk-type="JavaSDK"
                       secret="private-value" /></project>"""
