package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.externalSystem.MavenRepositoryData
import com.intellij.openapi.externalSystem.model.ConfigurationDataImpl
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ContentRootData
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.ImportedCheckoutRecord
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.distribution.contract.gradle.PrivateModelContent
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.lifecycle.archivedModelReuse
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Another machine uses a model only for a checkout that gives a build script the same answers. */
class ImportedCheckoutTest {
    @TempDir lateinit var directory: Path

    /** A clone whose Gradle root is `gradle-root`, with a file above it. */
    private inner class Clone(name: String, private val excluded: List<String> = listOf("build")) {
        val top: Path = Files.createDirectories(directory.resolve(name)).toRealPath()
        val root: Path = Files.createDirectories(top.resolve("gradle-root"))

        init {
            Files.createDirectories(top.resolve(".git"))
            for (file in FILES) write(file, "text of $file\n")
        }

        fun write(file: String, text: String) {
            val path = top.resolve(file)
            Files.createDirectories(path.parent)
            Files.writeString(path, text)
        }

        fun checkout(
            build: Path = root,
            repository: String = "https://repo.example/maven",
            settings: Map<String, String> = emptyMap(),
        ): ImportedCheckout =
            ImportedCheckout.of(
                structure = structure(build, repository, Json.encodeToString(settings)),
                root = (CanonicalWorkspaceRoot.fromCanonicalPath(root) as Refinement.Refined).value,
                gradleHome = directory.resolve("home"),
            )

        fun archived(): CheckoutEvidence =
            checkout().let { checkout ->
                CheckoutEvidence.Known(
                    ImportedCheckoutRecord(
                        digest = checkout.found().digest,
                        generatedSources = checkout.generated(),
                        privateContent = checkout.privateContent,
                        libraries = emptyList(),
                    )
                )
            }

        private fun structure(build: Path, repository: String, settings: String): DataNode<ProjectData> {
            val gradle = IntellijWorkspaceRefreshPort.GRADLE
            val project = DataNode(ProjectKeys.PROJECT, ProjectData(gradle, "fixture", "$root", "$root"), null)
            val module =
                project.createChild(ProjectKeys.MODULE, ModuleData(":", gradle, "JAVA_MODULE", "m", "$root", "$build"))
            val content = ContentRootData(gradle, "$root")
            for (path in excluded) content.storePath(ExternalSystemSourceType.EXCLUDED, "$root/$path")
            content.storePath(ExternalSystemSourceType.SOURCE, "$root/src/main/kotlin")
            content.storePath(ExternalSystemSourceType.SOURCE, "$root/build/generated/sources")
            module.createChild(ProjectKeys.CONTENT_ROOT, content)
            project.createChild(MavenRepositoryData.KEY, MavenRepositoryData(gradle, "repository", repository))
            module.createChild(ProjectKeys.CONFIGURATION, ConfigurationDataImpl(gradle, settings))
            return project
        }
    }

    private fun ImportedCheckout.found(): CheckoutReading = (read() as Refinement.Refined).value

    private fun ImportedCheckout.generated(): List<String> = (generatedSources() as Refinement.Refined).value

    private val ImportedCheckout.failure: CheckoutFailure
        get() = (read() as Refinement.Rejected).failure

    private fun reuse(archived: CheckoutEvidence, clone: Clone) = archivedModelReuse(archived, clone.checkout())

    @Test
    fun `the same files at another path keep the model`() {
        val archived = Clone("first").archived()
        val clone = Clone("deeper/second")
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, clone))
        clone.write("gradle-root/src/main/kotlin/App.kt", "class Edited")
        clone.write("gradle-root/src/main/kotlin/New.kt", "class New")
        clone.write("gradle-root/build/reports/problems.html", "output of a local build")
        clone.write("gradle-root/.gradle/checksums.lock", "")
        clone.write(".git/HEAD", "ref: refs/heads/other")
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, clone))
    }

    /** Gradle does not say which files a script reads, so each one counts, also a file above the Gradle root. */
    @Test
    fun `an edited, an absent and a new file each lead to an import`() {
        val archived = Clone("first").archived()
        val files = FILES.filterNot { it.endsWith(".kt") }
        for ((index, file) in files.withIndex()) {
            val edited = Clone("edited$index").apply { write(file, "other") }
            assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, edited), "edited $file")
            // A sparse checkout has no such file, while the index of Git still names it.
            val sparse = Clone("sparse$index").apply { Files.delete(top.resolve(file)) }
            assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, sparse), "absent $file")
        }
        val local = Clone("local").apply { write("gradle-root/local.properties", "sdk.dir=/sdk") }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, local))
    }

    /** `if (file("src/jvmMain").exists())` in a script adds a source set or a target. */
    @Test
    fun `a new directory that holds only source leads to an import`() {
        val archived = Clone("first").archived()
        val clone = Clone("second").apply { write("gradle-root/src/jvmMain/kotlin/Jvm.kt", "class Jvm") }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, clone))
        val moved = Clone("third").apply { Files.delete(top.resolve("gradle-root/src/main/kotlin/App.kt")) }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, moved))
    }

    /** `file("modules").listFiles()` in a settings script makes a module of each directory. Git does not show them. */
    @Test
    fun `a directory without a file that counts leads to an import`() {
        val archived = Clone("first").archived()
        val empty = Clone("second").apply { Files.createDirectories(root.resolve("modules/new")) }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, empty))
        val left = Clone("third").apply { write("gradle-root/modules/old/.gradle/checksums.lock", "") }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, left))
    }

    @Test
    fun `a linked worktree keeps the model of a clone`() {
        val clone = Clone("second").apply { Files.delete(top.resolve(".git")) }
        clone.write(".git", "gitdir: /repository/.git/worktrees/second\n")
        assertEquals(ManagedImportReuse.CURRENT, reuse(Clone("first").archived(), clone))
    }

    /** An import can generate source. The model then names a directory that this checkout does not have. */
    @Test
    fun `absent generated source leads to an import, and the same source made again does not`() {
        val source = "gradle-root/build/generated/sources/Generated.kt"
        val archived = Clone("first").apply { write(source, "class Generated") }.archived()
        val clone = Clone("second")
        assertEquals(ManagedImportReuse.GENERATED_SOURCES_ABSENT, reuse(archived, clone))
        Files.createDirectories(clone.top.resolve(source).parent)
        assertEquals(ManagedImportReuse.GENERATED_SOURCES_ABSENT, reuse(archived, clone))
        clone.write(source, "class Generated")
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, clone))
    }

    @Test
    fun `an import whose files are unknown serves no other checkout`() {
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_UNKNOWN, reuse(CheckoutEvidence.Unknown, Clone("first")))
    }

    @Test
    fun `another place of the Gradle root leads to an import`() {
        val first = Clone("first")
        val moved = Files.createDirectories(directory.resolve("moved")).toRealPath()
        Files.createDirectories(moved.resolve(".git"))
        val other = ImportedCheckout(Files.createDirectories(moved.resolve("other-root")))
        Files.createDirectories(first.top.resolve("empty/.git"))
        val same = ImportedCheckout(Files.createDirectories(first.top.resolve("empty/gradle-root")))
        assertEquals(false, other.found().digest == same.found().digest)
    }

    @Test
    fun `a directory that a project hides from the IDE still counts`() {
        val hidden = listOf("build", "config")
        val archived = Clone("first", hidden).archived()
        val clone = Clone("second", hidden).apply { write("gradle-root/config/modules.txt", "other") }
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, clone))
    }

    @Test
    fun `what a build reads outside the checkout cannot be compared`() {
        val linked = Clone("linked")
        Files.writeString(directory.resolve("shared.txt"), "")
        val link = linked.top.resolve("gradle-root/shared.txt")
        Files.createSymbolicLink(link, Path.of("../../shared.txt"))
        assertEquals(CheckoutFailure.LINK_LEAVES_CHECKOUT, linked.checkout().failure)
        Files.delete(link)
        Files.createSymbolicLink(link, Path.of("../versions.txt"))
        assertEquals(true, linked.checkout().read() is Refinement.Refined)
        val included = linked.checkout(build = directory.resolve("shared-logic"))
        assertEquals(CheckoutFailure.BUILD_OUTSIDE_CHECKOUT, included.failure)
    }

    @Test
    fun `an installed node_modules counts by its presence`() {
        val first = Clone("first").apply { write("gradle-root/node_modules/a/index.js", "1") }
        val second = Clone("second").apply { write("gradle-root/node_modules/a/index.js", "2") }
        assertEquals(ManagedImportReuse.CURRENT, reuse(first.archived(), second))
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(first.archived(), Clone("third")))
    }

    /** A setup script makes the environment from the lock file, and a new clone has none. */
    @Test
    fun `a virtual environment of Python does not count, and its lock file does`() {
        val installed = "gradle-root/config/.venv/lib/python3.12/site-packages/package/__init__.py"
        val lock = "gradle-root/config/uv.lock"
        val archived = Clone("first").apply { write(lock, "1") }.archived()
        val same = Clone("second").apply { listOf(lock, installed).forEach { write(it, "1") } }
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, same))
        assertEquals(
            ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS,
            reuse(archived, Clone("third").apply { write(lock, "2") }),
        )
    }

    /** A build of the producer that runs a Python script leaves the cache, and a new clone has none. */
    @Test
    fun `the cache of Python does not count, and its script does`() {
        val cache = "gradle-root/config/__pycache__/generate.cpython-312.pyc"
        val script = "gradle-root/config/generate.py"
        val archived = Clone("first").apply { listOf(script, cache).forEach { write(it, "1") } }.archived()
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, Clone("second").apply { write(script, "1") }))
        assertEquals(
            ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS,
            reuse(archived, Clone("third").apply { write(script, "2") }),
        )
    }

    @Test
    fun `a file that changes during the import leaves nothing to compare`() {
        val clone = Clone("first")
        val changes =
            mapOf<String, () -> Unit>(
                "an edit" to { clone.write("versions.txt", "other") },
                "a deletion" to { Files.delete(clone.top.resolve("gradle-root/config/modules.txt")) },
                "a new file" to { clone.write("gradle-root/new.txt", "") },
                // `if (file("ios/src").exists())` had another answer when the import evaluated it.
                "a new source directory" to { clone.write("gradle-root/ios/src/Ios.kt", "") },
                // A script can have read the text between the two edits.
                "an edit that is undone" to
                    {
                        val file = clone.top.resolve("versions.txt")
                        val time = Files.getAttribute(file, "unix:ctime")
                        while (Files.getAttribute(file, "unix:ctime") == time) Files.writeString(file, "other")
                    },
            )
        for ((name, change) in changes) {
            val before = ImportedCheckout(clone.root).found()
            change()
            assertEquals(false, clone.checkout().let { it.unchanged(before, it.found()) }, name)
        }
        val before = ImportedCheckout(clone.root).found()
        clone.write("gradle-root/build/libs/fixture.jar", "output of the import")
        assertEquals(true, clone.checkout().let { it.unchanged(before, it.found()) })
    }

    /** The first reading has no model yet, so it skips the output beside a script. The model must confirm it. */
    @Test
    fun `an unread build directory is output or leaves nothing to compare`() {
        val clone = Clone("first").apply { write("gradle-root/build/libs/fixture.jar", "") }
        val before = ImportedCheckout(clone.root).found()
        fun unchanged(checkout: ImportedCheckout) = checkout.unchanged(before, checkout.found())
        assertEquals(true, unchanged(clone.checkout()))
        assertEquals(false, unchanged(ImportedCheckout(clone.root, builds = setOf(clone.root))))
    }

    @Test
    fun `an address with a private part is found, and one without is not`() {
        val clone = Clone("first")
        val addresses =
            mapOf(
                "https://repo.example/maven" to PrivateModelContent.NONE,
                "https://repo.example/@scope/maven" to PrivateModelContent.NONE,
                "file:/home/a/.m2/repository" to PrivateModelContent.NONE,
                "https://user:secret@repo.example/maven" to PrivateModelContent.REPOSITORY_CREDENTIALS,
                "https://token@repo.example/maven" to PrivateModelContent.REPOSITORY_CREDENTIALS,
                "https://repo.example/maven?key=secret" to PrivateModelContent.REPOSITORY_CREDENTIALS,
            )
        assertEquals(addresses, addresses.keys.associateWith { clone.checkout(repository = it).privateContent })
    }

    /** The idea-ext plugin gives them to the IDE, and `envs` of one can have a secret of the producer. */
    @Test
    fun `run configurations of the build are private`() {
        val clone = Clone("first")
        fun content(setting: String) = clone.checkout(settings = mapOf(setting to "value")).privateContent
        assertEquals(PrivateModelContent.NONE, content("encodings"))
        assertEquals(PrivateModelContent.RUN_CONFIGURATIONS, content("runConfigurations"))
    }

    @Test
    fun `only the policy of the repository asks for a model that travels`() {
        val root = Clone("first").root
        val policy = BaselinePolicyFile(root)
        assertEquals(false, policy.asksForPortableModel())
        val later = LaterPolicy(schemaVersion = 1, gradleModel = true, later = 1)
        val silent = BaselinePolicy(schemaVersion = 1)
        val texts = mapOf(Json.encodeToString(later) to true, Json.encodeToString(silent) to false, "damaged" to false)
        for ((text, asked) in texts) {
            Files.writeString(root.resolve(BaselinePolicy.FILE), text)
            assertEquals(asked, policy.asksForPortableModel(), text)
        }
    }

    /** The digest of a baseline exists only after the import, and then a person puts it into the policy. */
    @Test
    fun `the reference of the baseline can follow its import`() {
        val policy = BaselinePolicy(schemaVersion = 1, gradleModel = true)
        // One checkout can have more Gradle roots, each with a baseline of its own.
        fun clone(name: String, policy: String) =
            Clone(name).apply {
                for (root in listOf("gradle-root", "other-root")) write("$root/${BaselinePolicy.FILE}", policy)
            }
        val archived = clone("first", Json.encodeToString(policy)).archived()
        val formatted = Json { prettyPrint = true }
        val pinned = formatted.encodeToString(policy.copy(baseline = "registry.example/kast@sha256:0"))
        assertEquals(ManagedImportReuse.CURRENT, reuse(archived, clone("second", pinned)))
        val other = Json.encodeToString(policy.copy(prepare = listOf(":assemble")))
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, clone("third", other)))
        val later = Json.encodeToString(LaterPolicy(schemaVersion = 1, gradleModel = true, later = 1))
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, clone("fourth", later)))
        assertEquals(ManagedImportReuse.ARCHIVED_CHECKOUT_DIFFERS, reuse(archived, clone("fifth", "damaged")))
    }

    /** The policy of a later Kast, which can have another field. */
    @Serializable private data class LaterPolicy(val schemaVersion: Int, val gradleModel: Boolean, val later: Int)

    private companion object {
        val FILES =
            listOf(
                "versions.txt",
                "gradle-root/build.gradle.kts",
                "gradle-root/README.md",
                "gradle-root/config/modules.txt",
                "gradle-root/src/main/resources/defaults.txt",
                "gradle-root/src/main/kotlin/App.kt",
            )
    }
}
