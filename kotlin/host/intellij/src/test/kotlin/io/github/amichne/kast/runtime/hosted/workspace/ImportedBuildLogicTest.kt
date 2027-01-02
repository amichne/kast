package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ContentRootData
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.jetbrains.plugins.gradle.util.isIncludedBuild
import org.jetbrains.plugins.gradle.util.setBuildSrcModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ImportedBuildLogicTest {
    @TempDir lateinit var directory: Path

    private val home: Path by lazy { Files.createDirectories(directory.resolve("home")) }

    /**
     * A build with `buildSrc`, an included build with a nested one and with source outside its directory, a script to
     * apply, and output of each build.
     */
    private inner class Checkout(
        name: String,
        hidden: List<String> = emptyList(),
        reads: BuildReads = BuildReads.NONE,
    ) {
        val root: Path = Files.createDirectories(directory.resolve(name)).toRealPath()
        val logic =
            ImportedBuildLogic.of(
                structure = structure(hidden),
                root = (CanonicalWorkspaceRoot.fromCanonicalPath(root) as Refinement.Refined).value,
                gradleHome = home,
                reads = reads,
            )

        init {
            for (file in BUILD_CODE + OTHER_FILES) write(file, "text of $file\n")
        }

        fun write(file: String, text: String) {
            val path = root.resolve(file)
            Files.createDirectories(path.parent)
            Files.writeString(path, text)
        }

        private fun structure(hidden: List<String>): DataNode<ProjectData> {
            val gradle = IntellijWorkspaceRefreshPort.GRADLE
            val project = DataNode(ProjectKeys.PROJECT, ProjectData(gradle, "fixture", "$root", "$root"), null)
            for (place in listOf("", "app", "buildSrc", "logic", "logic/conventions", "logic/nested")) {
                val at = root.resolve(place).toString()
                val module = ModuleData(":$place", gradle, "JAVA_MODULE", "m$place", at, at)
                if (place == "buildSrc") module.setBuildSrcModule()
                module.isIncludedBuild = place.startsWith("logic")
                val content = ContentRootData(gradle, at)
                content.storePath(ExternalSystemSourceType.EXCLUDED, "$at/build")
                content.storePath(ExternalSystemSourceType.SOURCE, "$at/src/main/kotlin")
                content.storePath(ExternalSystemSourceType.SOURCE, "$at/build/generated/accessors")
                content.storePath(ExternalSystemSourceType.RESOURCE, "$at/src/main/resources")
                content.storePath(ExternalSystemSourceType.TEST, "$at/src/test/kotlin")
                if (place == "") hidden.forEach { content.storePath(ExternalSystemSourceType.EXCLUDED, "$root/$it") }
                val shared = ContentRootData(gradle, "$root/shared")
                shared.storePath(ExternalSystemSourceType.SOURCE, "$root/shared/kotlin")
                val node = project.createChild(ProjectKeys.MODULE, module)
                node.createChild(ProjectKeys.CONTENT_ROOT, content)
                if (place == "logic") node.createChild(ProjectKeys.CONTENT_ROOT, shared)
            }
            return project
        }
    }

    private fun Checkout.read(): BuildLogicReading = (logic.read() as Refinement.Refined).value

    private fun Checkout.digest(): BuildLogicDigest = read().digest

    @Test
    fun `two checkouts with the same build logic agree, whatever their other files hold`() {
        Files.writeString(Files.createDirectory(home.resolve("init.d")).resolve("mirror.gradle.kts"), "")
        val first = Checkout("first")
        // The Gradle home lies between the two in the order of the paths.
        val second = Checkout("w/deeper/second")
        for (file in OTHER_FILES) second.write(file, "other\n")
        assertEquals(first.digest(), second.digest())
    }

    @Test
    fun `a change, an added file and a removed file of build logic each make a difference`() {
        val imported = Checkout("first").digest()
        for ((index, file) in BUILD_CODE.withIndex()) {
            val changed = Checkout("changed$index").apply { write(file, "other\n") }
            assertNotEquals(imported, changed.digest(), "changed $file")
            val removed = Checkout("removed$index").apply { Files.delete(root.resolve(file)) }
            assertNotEquals(imported, removed.digest(), "removed $file")
        }
        val added = Checkout("added").apply { write("logic/conventions/src/main/kotlin/build/New.kt", "") }
        assertNotEquals(imported, added.digest())
    }

    @Test
    fun `an init script of the Gradle home makes a difference`() {
        val checkout = Checkout("first")
        val imported = checkout.digest()
        Files.writeString(Files.createDirectory(home.resolve("init.d")).resolve("mirror.gradle.kts"), "")
        assertNotEquals(imported, checkout.digest())
    }

    @Test
    fun `the time of a reading shows a file that changed and a source directory that lost one`() {
        val checkout = Checkout("first")
        val file = checkout.root.resolve(BUILD_CODE.first())
        val before = checkout.read().lastChange
        while (checkout.read().lastChange == before) {
            Files.writeString(file, "text\n")
            // A tool can restore the time of the last write.
            Files.setLastModifiedTime(file, FileTime.fromMillis(0))
        }
        val changed = checkout.read().lastChange
        val sources = checkout.root.resolve("logic/conventions/src/main/kotlin")
        while (checkout.read().lastChange == changed) Files.delete(Files.createFile(sources.resolve("Gone.kt")))
        assertEquals(Files.getAttribute(sources, "unix:ctime"), checkout.read().lastChange)
    }

    @Test
    fun `the root build cannot hide the source of another build`() {
        val checkout = Checkout("first", hidden = listOf("buildSrc", "logic", "gradle"))
        val imported = checkout.digest()
        for (file in BUILD_CODE.filterNot { it.startsWith("logic/gradle") }) {
            checkout.write(file, "other\n")
            assertNotEquals(imported, checkout.digest(), file)
            checkout.write(file, "text of $file\n")
        }
    }

    @Test
    fun `a linked directory of build logic counts with its content, and a broken link does not`() {
        val checkout = Checkout("first")
        val far = Files.createDirectory(directory.resolve("far"))
        Files.createSymbolicLink(checkout.root.resolve("buildSrc/src/main/kotlin/linked"), far)
        Files.createSymbolicLink(checkout.root.resolve("gradle/.#modules.tsv"), Path.of("nobody@nowhere"))
        assertEquals(Checkout("second").digest(), checkout.digest())
        Files.writeString(far.resolve("Far.kt"), "")
        assertNotEquals(Checkout("third").digest(), checkout.digest())
    }

    @Test
    fun `a linked worktree has its own model and a submodule does not`() {
        val checkout = Checkout("first")
        val imported = checkout.digest()
        checkout.write("other/.git", "gitdir: /repository/.git/worktrees/other\n")
        checkout.write("other/publish.gradle", "")
        assertEquals(imported, checkout.digest())
        checkout.write("scripts/.git", "gitdir: ../../repository/.git/worktrees/first/modules/scripts\n")
        checkout.write("scripts/publish.gradle", "")
        assertNotEquals(imported, checkout.digest())
    }

    @Test
    fun `an event counts where build logic lies and not in its output`() {
        val checkout = Checkout("first")
        val held = { file: String -> checkout.logic.holds(checkout.root.resolve(file).toString()) }
        val sources = BUILD_CODE - "publishing/release.gradle"
        assertEquals(sources, (sources + OTHER_FILES).filter(held))
        val directories = listOf("logic/conventions/src", "gradle", "buildSrc/build", "logic/.gradle", "logicless")
        assertEquals(listOf("logic/conventions/src", "gradle"), directories.filter(held))
        assertEquals(true, checkout.logic.holds(home.resolve("init.d/mirror.gradle.kts").toString()))
    }

    @Test
    fun `a refresh of the sources does not reach the other files`() {
        val checkout = Checkout("first")
        Files.createDirectories(checkout.root.resolve("gradle/custom/empty"))
        val settings = (checkout.logic.settings() as Refinement.Refined).value
        fun names(paths: Set<Path>) = paths.map { checkout.root.relativize(it).toString() }.toSet()
        assertEquals(
            BUILD_CODE.filterNot { "/src/" in it || it.startsWith("shared/") }.toSet(),
            names(settings.files),
        )
        // A new file can appear in a directory that holds none yet.
        val missing = setOf("gradle", "gradle/custom", "gradle/custom/empty") - names(settings.directories)
        assertEquals(emptySet<String>(), missing)
    }

    @Test
    fun `a file that the build read makes a difference, and one that it did not read does not`() {
        val imported = Checkout("first", reads = READS).digest()
        assertEquals(imported, Checkout("second", reads = READS).apply { write("docs/other.md", "") }.digest())
        val changes =
            mapOf<String, Checkout.() -> Unit>(
                "a text" to { write("README.md", "other\n") },
                "a file that was absent" to { write("app/extra-sources.txt", "") },
                "a file that only a test asked for" to { write("app/flag.txt", "") },
                "a directory that only a test asked for" to { Files.createDirectory(root.resolve("app/flag.txt")) },
                "a new name in a listing" to { write("logic/new/settings.txt", "") },
                "a new name of source in a listing" to { write("logic/Feature.kt", "") },
                "a removed file" to { Files.delete(root.resolve("README.md")) },
            )
        for ((change, apply) in changes) {
            val changed = Checkout(change, reads = READS).apply(apply)
            assertNotEquals(imported, changed.digest(), change)
        }
    }

    @Test
    fun `without a record each file of the checkout makes a difference, except source and output`() {
        val unrecorded = BuildReads.Unrecorded(UnobservedCause.NO_GRADLE_LISTENER)
        val imported = Checkout("first", reads = unrecorded).digest()
        val same = Checkout("same", reads = unrecorded)
        same.write("app/src/main/kotlin/App.kt", "other\n")
        same.write("app/build/tmp/generated.gradle.kts", "other\n")
        assertEquals(imported, same.digest())
        assertNotEquals(imported, Checkout("text", reads = unrecorded).apply { write("README.md", "other\n") }.digest())
        assertNotEquals(imported, Checkout("added", reads = unrecorded).apply { write("a/b.txt", "") }.digest())
        val late = same.logic.holds(same.root.resolve("a/b.txt").toString())
        assertEquals(listOf(true, false), listOf(late, same.logic.holds(same.root.resolve("app/A.kt").toString())))
        val watched = (same.logic.settings() as Refinement.Refined).value
        assertEquals(true, same.root.resolve("README.md") in watched.files)
        assertEquals(true, same.root.resolve("app") in watched.directories)
    }

    @Test
    fun `an event counts at each place that the build read`() {
        val checkout = Checkout("first", reads = READS)
        val held = { file: String -> checkout.logic.holds(checkout.root.resolve(file).toString()) }
        val places = listOf("README.md", "app/extra-sources.txt", "app/flag.txt", "app")
        assertEquals(places, (places + "docs" + "logic/new" + "logic/build" + "docs/README.md").filter(held))
        val named = listOf("logic/new", "logic/New.kt", "logic/build", "docs/README.md", "README.md")
        val lists = { file: String -> checkout.logic.lists(checkout.root.resolve(file).toString()) }
        assertEquals(listOf("logic/new", "logic/New.kt"), named.filter(lists))
        val watched = (checkout.logic.settings() as Refinement.Refined).value
        val files = READS.contents + READS.entries
        Files.createDirectory(checkout.root.resolve("app/flag.txt"))
        assertEquals(files, files.filterTo(linkedSetOf()) { checkout.root.resolve(it) in watched.files })
        assertEquals(true, checkout.root.resolve("logic") in watched.directories)
        // A build can also list a directory that is absent.
        val absent = Checkout("absent", reads = BuildReads.Recorded(emptySet(), emptySet(), setOf("modules")))
        val settings = (absent.logic.settings() as Refinement.Refined).value
        assertEquals(true, absent.root.resolve("modules") in settings.directories)
    }

    @Test
    fun `no name in a listed directory looks like an absent directory`() {
        val reads = BuildReads.Recorded(emptySet(), emptySet(), setOf("modules"))
        val states =
            listOf<Checkout.() -> Unit>(
                {},
                { Files.createDirectory(root.resolve("modules")) },
                { write("modules/absent", "") },
            )
        val digests = states.mapIndexed { index, state -> Checkout("state$index", reads = reads).apply(state).digest() }
        assertEquals(states.size, digests.distinct().size)
    }

    @Test
    fun `a place that changes after the build looked at it is not as observed`() {
        fun observed(checkout: Checkout) = { change: Checkout.() -> Unit ->
            fun at(place: String) = checkout.root.resolve(place).toString()
            val found =
                ObservedReads.Observed(
                    contents =
                        mapOf(at("README.md") to PlaceKind.FILE, at("app/extra-sources.txt") to PlaceKind.ABSENT),
                    entries = mapOf(at("app/flag.txt") to PlaceKind.ABSENT, at("docs") to PlaceKind.FILE),
                    listings = mapOf(at("logic") to ObservedListing.Names(names(checkout.root.resolve("logic")))),
                )
            checkout.change()
            checkout.logic.afterImport(found) == PlacesAfterImport.AS_FOUND
        }
        val changes =
            mapOf<String, Checkout.() -> Unit>(
                "nothing" to {},
                "text" to { Files.delete(root.resolve("README.md")) },
                "absent" to { write("app/extra-sources.txt", "") },
                "flag" to { write("app/flag.txt", "") },
                "listing" to { write("logic/new/settings.txt", "") },
                "output" to { write("logic/build/other.txt", "") },
            )
        val kept = changes.filter { (name, change) -> observed(Checkout(name, reads = READS))(change) }.keys
        assertEquals(setOf("nothing", "output"), kept)
    }

    private fun names(directory: Path): Set<String> =
        Files.newDirectoryStream(directory).use { entries -> entries.mapTo(hashSetOf()) { it.fileName.toString() } }

    @Test
    fun `a record leaves out what counts already, output and other directories`() {
        val checkout = Checkout("first")
        fun at(vararg places: String) = places.associate { checkout.root.resolve(it).toString() to PlaceKind.FILE }
        val observed =
            ObservedReads.Observed(
                contents =
                    at("README.md", "app/build.gradle.kts", "app/gradle.properties", "app/src/main/kotlin/App.kt") +
                        at("logic/conventions/src/main/kotlin/Library.kt", "app/build/App.kt") +
                        at("app/build/a.txt", ".gradle/a.bin", "../elsewhere.txt") +
                        ("/etc/os-release" to PlaceKind.FILE),
                entries = at("app/../app/flag.txt"),
                listings = at("logic", "logic/build").mapValues { ObservedListing.Names(emptySet()) },
            )
        assertEquals(
            BuildReads.Recorded(
                setOf("README.md", "app/src/main/kotlin/App.kt"),
                setOf("app/flag.txt"),
                setOf("logic"),
            ),
            checkout.logic.reads(observed),
        )
        val unobserved = ObservedReads.Unobserved(UnobservedCause.NO_GRADLE_LISTENER)
        val unrecorded = BuildReads.Unrecorded(UnobservedCause.NO_GRADLE_LISTENER)
        assertEquals(unrecorded, checkout.logic.reads(observed + unobserved))
        assertEquals(unrecorded, checkout.logic.reads(unobserved + observed))
    }

    private companion object {
        val READS =
            BuildReads.Recorded(
                contents = setOf("README.md", "app/extra-sources.txt"),
                entries = setOf("app/flag.txt"),
                listings = setOf("logic"),
            )

        val BUILD_CODE =
            listOf(
                "buildSrc/src/main/kotlin/Versions.kt",
                "logic/conventions/src/main/kotlin/Library.kt",
                "logic/conventions/src/main/kotlin/build/Order.kt",
                "logic/conventions/src/main/resources/defaults.txt",
                "logic/nested/src/main/kotlin/Nested.kt",
                "logic/gradle/logic.versions.toml",
                "logic/conventions/gradle.properties",
                "shared/kotlin/Shared.kt",
                "gradle/modules.tsv",
                "publishing/release.gradle",
            )

        val OTHER_FILES =
            listOf(
                "gradle/__pycache__/versions.cpython-312.pyc",
                "tools/.venv/lib/python3.12/site-packages/package/build.gradle.kts",
                "README.md",
                "logic/README.md",
                "logic/conventions/src/test/kotlin/LibraryTest.kt",
                "logic/conventions/build/generated/accessors/Accessors.kt",
                "app/src/main/kotlin/App.kt",
                // The project tracker compares it.
                "app/build.gradle.kts",
                "app/build/tmp/generated.gradle.kts",
                "buildSrc/build/classes/Versions.class",
                "logic/conventions/build/libs/conventions.jar",
                "logic/.gradle/checksums.lock",
                "logic/nested/.kotlin/sessions/a.salive",
            )
    }
}
