package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.ImportedCheckoutRecord
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibrary
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFile
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFileAdmission
import io.github.amichne.kast.distribution.contract.gradle.PrivateModelContent
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    @Test
    fun `a model moves with all that the Host saved about its import`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val root = Files.createDirectory(state.resolve("donor"))
        val files = projectFixture(state, root)
        val workspace = files.keys.single { it.endsWith("/workspace.xml") }.removePrefix("system/")
        val saved = """"${SavedGradleImport.IDENTITY}":"identity""""
        val logic = ""","${SavedGradleImport.BUILD_LOGIC}":"digest""""
        fun moved(properties: String): String {
            Files.writeString(
                state.resolve("system").resolve(workspace),
                """<project><component name="PropertiesComponent">
                    {"keyToString":{$properties}}</component></project>""",
            )
            val selected = checkNotNull(IndexProjectLayout(root).select(state.resolve("system")))
            return java.io.ByteArrayOutputStream().also { selected.write(workspace, it) }.toString()
        }
        assertTrue("""{"keyToString":{$saved$logic}}""" in moved("""$saved$logic,"password":"private-value""""))
        // A model from before the digest moves too. The Host then imports.
        assertTrue("""{"keyToString":{$saved}}""" in moved(saved))
    }

    /** The Host of an archive's recipient sees that the model is foreign, however often the archive moves on. */
    @Test
    fun `only an archive marks the checkout of its import for a comparison`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val root = Files.createDirectory(state.resolve("donor"))
        val files = projectFixture(state, root)
        val workspace = files.keys.single { it.endsWith("/workspace.xml") }.removePrefix("system/")
        val file = state.resolve("system").resolve(workspace)
        val system = state.resolve("system")
        val evidence = CheckoutEvidence.Known(portableCheckout("a"))
        Files.writeString(file, savedImport(checkout = evidence))
        fun selected(use: ModelUse): IndexProjectFiles = checkNotNull(IndexProjectLayout(root).select(system, use))
        fun written(use: ModelUse): String =
            java.io.ByteArrayOutputStream().also { selected(use).write(workspace, it) }.toString()
        assertTrue(SavedGradleImport.CHECKOUT in written(ModelUse.THIS_MACHINE))
        val archived = written(ModelUse.ARCHIVE)
        assertTrue(SavedGradleImport.ARCHIVED in archived)
        assertFalse(SavedGradleImport.CHECKOUT in archived)
        assertEquals(evidence, selected(ModelUse.ARCHIVE).checkout)
        Files.writeString(file, archived)
        // The recipient's own snapshot, and an archive of it, keep the mark and the digest of the same files.
        assertEquals(archived, written(ModelUse.THIS_MACHINE))
        assertEquals(archived, written(ModelUse.ARCHIVE))
        assertEquals(selected(ModelUse.ARCHIVE).project, selected(ModelUse.THIS_MACHINE).project)
    }

    @Test
    fun `an archive has exactly the libraries that its record names`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val root = Files.createDirectory(state.resolve("donor"))
        val files = projectFixture(state, root)
        val workspace = state.resolve(files.keys.single { it.endsWith("/workspace.xml") })
        val system = state.resolve("system")
        val layout = IndexProjectLayout(root)
        val evidence = CheckoutEvidence.Known(portableCheckout("a", listOf(extractedLibrary("lib-commonMain.klib"))))
        Files.writeString(workspace, savedImport(checkout = evidence))
        assertNull(layout.select(system))
        val copies = Files.createDirectory(workspace.resolveSibling(ImportedLibrary.KEPT_DIRECTORY))
        Files.writeString(copies.resolve("lib-commonMain.klib"), "library")
        val selected = checkNotNull(layout.select(system))
        exported(system, selected)
        assertNotNull(layout.verified(system, selected.project))
        val other = Files.writeString(copies.resolve("other.klib"), "library")
        assertNull(layout.verified(system, selected.project))
        Files.delete(other)
        Files.writeString(copies.resolve("lib-commonMain.klib"), "changed")
        assertNull(layout.verified(system, selected.project))
    }

    @Test
    fun `a prepared seed needs every cache JAR it can locate and refuses one it cannot`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val root = Files.createDirectory(state.resolve("donor"))
        val files = projectFixture(state, root)
        val layout = IndexProjectLayout(root)
        val system = state.resolve("system")
        val gradleHome = state.resolve("gradle")
        val jar = gradleHome.resolve("caches/modules-2/files-2.1/lib.jar")
        val table = state.resolve(files.keys.single { it.endsWith("/libraries.xml") })
        fun seeds(vararg urls: String): Boolean {
            Files.writeString(table, libraryTable(*urls))
            val selected = checkNotNull(layout.select(system))
            exported(system, selected)
            return layout.prepared(system, selected.project, gradleHome) != null
        }
        val unbuilt = "jar://${'$'}PROJECT_DIR$/build/unbuilt.jar!/"
        assertTrue(seeds(unbuilt))
        assertFalse(seeds("jar://$jar!/", unbuilt))
        Files.createDirectories(jar.parent)
        Files.createFile(jar)
        assertTrue(seeds("jar://$jar!/", unbuilt))
        assertTrue(seeds("jar://${'$'}PROJECT_DIR$/${root.relativize(jar)}!/"))
        assertFalse(seeds("jar://${gradleHome.resolve("caches")}/../escape.jar!/"))
        // A private Gradle home lies under the Host's user home, where this macro would hide its JARs.
        assertFalse(seeds("jar://${'$'}USER_HOME$/.gradle/caches/modules-2/files-2.1/lib.jar!/"))
        // This dependency lives in a module file, outside the project library table.
        val module = state.resolve(files.keys.single { it.endsWith("/demo.xml") })
        Files.writeString(
            module,
            """<module><component name="NewModuleRootManager">
                <orderEntry type="module-library"><library><CLASSES>
                <root url="jar://${'$'}PROJECT_DIR$/${root.relativize(jar)}!/" />
                </CLASSES></library></orderEntry></component></module>""",
        )
        assertTrue(seeds(unbuilt))
        Files.delete(jar)
        assertFalse(seeds(unbuilt))
    }

    @Test
    fun `library roots name the cache JARs independently of the checkout path`(@TempDir temporary: Path) {
        val state = temporary.toRealPath()
        val gradleHome = state.resolve("gradle")
        val cache = gradleHome.resolve("caches")
        fun roots(root: Path, vararg urls: String): LibraryRoots? {
            val files = projectFixture(root.parent, root)
            Files.writeString(
                root.parent.resolve(files.keys.single { it.endsWith("/libraries.xml") }),
                libraryTable(*urls),
            )
            return IndexProjectLayout(root).libraryRoots(root.parent.resolve("system"), gradleHome)
        }
        val first = Files.createDirectories(state.resolve("one/donor"))
        val second = Files.createDirectories(state.resolve("two/nested/donor"))
        val jar = cache.resolve("modules-2/files-2.1/lib-1.0.jar")
        val relative = "jar://${'$'}PROJECT_DIR$/${first.relativize(jar)}!/"
        val unbuilt = "jar://${'$'}PROJECT_DIR$/build/unbuilt.jar!/"
        val original = checkNotNull(roots(first, relative, unbuilt))
        assertEquals(original, roots(second, "jar://$jar!/"))
        assertNotEquals(original, roots(second, "jar://${cache.resolve("modules-2/files-2.1/lib-2.0.jar")}!/"))
        assertNull(roots(second, "jar://${'$'}USER_HOME$/.gradle/caches/lib.jar!/"))
    }
}

/** Leaves only the selected model files below [system], in the form an export writes them. */
private fun exported(system: Path, selected: IndexProjectFiles) {
    val exported =
        selected.names.associateWith { name ->
            java.io.ByteArrayOutputStream().also { selected.write(name, it) }.toByteArray()
        }
    for (storage in WORKSPACE_PROJECT_STORAGE) Files.walk(system.resolve(storage)).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().forEach(Files::delete)
    }
    for ((name, bytes) in exported) Files.write(system.resolve(name), bytes)
}

internal fun extractedLibrary(name: String): ImportedLibrary {
    val file = (ImportedLibraryFile.parse(name) as ImportedLibraryFileAdmission.Admitted).file
    return ImportedLibrary(file = file, sha256 = "b".repeat(64), modifiedMillis = 1)
}

internal fun portableCheckout(digit: String, libraries: List<ImportedLibrary> = emptyList()) =
    ImportedCheckoutRecord(
        digest = digit.repeat(64),
        generatedSources = emptyList(),
        privateContent = PrivateModelContent.NONE,
        libraries = libraries,
    )

private fun savedImport(checkout: CheckoutEvidence): String {
    val saved = SavedGradleImport("identity", checkout = containerJson.encodeToString<CheckoutEvidence>(checkout))
    val properties = containerJson.encodeToString(mapOf("keyToString" to saved))
    return """<project><component name="PropertiesComponent"><![CDATA[$properties]]></component></project>"""
}

private fun libraryTable(vararg urls: String): String =
    """<component name="libraryTable"><library name="lib"><CLASSES>""" +
        urls.joinToString("") { """<root url="$it" />""" } +
        "</CLASSES></library></component>"

internal fun projectFixture(donor: AdmittedContainer): Map<String, String> =
    projectFixture(donor.state, donor.workspace)

/** A valid project archive whose Gradle binary dependencies are absent on the receiving machine. */
internal fun cachedLibraryArtifact(
    store: ContainerStore,
    donor: AdmittedContainer,
    zip: Path,
    expectedVersion: Int = 2,
    checkout: CheckoutEvidence? = null,
): List<Path> {
    Files.writeString(donor.state.resolve("system/index/saved"), "index")
    val project = projectFixture(donor)
    if (checkout != null)
        Files.writeString(
            donor.state.resolve(project.keys.single { it.endsWith("/workspace.xml") }),
            savedImport(checkout),
        )
    for (name in KeptLibraries("kast-libraries/").names(checkout)) {
        val kept = donor.state.resolve(project.keys.single { it.endsWith("/workspace.xml") }).resolveSibling(name)
        Files.createDirectories(kept.parent)
        Files.writeString(kept, "library")
    }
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
        exportWorkspaceIndex(
            store = store,
            owned = donor.owned,
            output = zip,
            terms = IndexExportTerms(WorkspaceSeedScope.WORKSPACE),
        ) {
            Refinement.Refined(Unit)
        }
            as WorkspaceIndexExport.Exported
    assertEquals(expectedVersion, exported.manifest.schemaVersion)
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
