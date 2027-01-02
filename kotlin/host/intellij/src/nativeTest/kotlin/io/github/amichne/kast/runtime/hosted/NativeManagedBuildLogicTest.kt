package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.util.Disposer
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.BuildLogicBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.ImportedBuildLogicEvidence
import io.github.amichne.kast.runtime.hosted.lifecycle.before
import io.github.amichne.kast.runtime.hosted.lifecycle.buildLogicReuse
import io.github.amichne.kast.runtime.hosted.lifecycle.recordImportedBuildLogic
import io.github.amichne.kast.runtime.hosted.workspace.BuildLogicRoots
import io.github.amichne.kast.runtime.hosted.workspace.BuildReads
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutReads
import io.github.amichne.kast.runtime.hosted.workspace.GradleModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.ImportedBuildLogic
import io.github.amichne.kast.runtime.hosted.workspace.ImportedCheckout
import io.github.amichne.kast.runtime.hosted.workspace.ObservedReads
import io.github.amichne.kast.runtime.hosted.workspace.PlaceKind
import io.github.amichne.kast.runtime.hosted.workspace.UnobservedCause
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.runtime.hosted.workspace.refreshModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.watchedBuildSettings
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

/** A saved model is current only for the build logic that its import read. */
private val NOTHING = ObservedReads.Observed(emptyMap(), emptyMap(), emptyMap())

class NativeManagedBuildLogicTest : NativeSmartModeFixtureTest() {
    private lateinit var directory: Path

    override fun setUp() {
        super.setUp()
        directory = Files.createDirectories(Path.of(checkNotNull(project.basePath))).toRealPath()
    }

    private inner class Checkout(name: String, reads: BuildReads = BuildReads.NONE) {
        val root: Path = Files.createDirectory(directory.resolve(name))
        val plugin: Path = write("logic/src/main/kotlin/Convention.kt", "class Convention")
        val script: Path = write("publishing/release.gradle", "version = 1")
        val logic =
            ImportedBuildLogic(
                root = CanonicalWorkspaceRoot.fromCanonicalPath(root).packetQueryRefined(),
                gradleHome = directory.resolve("home"),
                projects = setOf(root.resolve("logic")),
                roots =
                    BuildLogicRoots(
                        sources = setOf(root.resolve("logic/src/main/kotlin")),
                        outputs = setOf(root.resolve("logic/build")),
                    ),
                checkout = CheckoutReads(ImportedCheckout(root), reads),
            )

        fun write(file: String, text: String): Path {
            val path = root.resolve(file)
            Files.createDirectories(path.parent)
            return Files.writeString(path, text)
        }

        fun import(
            before: BuildLogicBeforeImport = BuildLogicBeforeImport.Unknown(HOUR_LATER),
            observed: ObservedReads = NOTHING,
        ) = recordImportedBuildLogic(project = project, logic = logic, before = before, observed = observed)

        /** Each file is newer than this import, as after a write while the import runs. */
        fun seen(): BuildLogicBeforeImport = logic.before(FileTime.from(Instant.EPOCH))
    }

    fun testAModelWithoutARecordedImportIsNotCurrent() {
        assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, Checkout("first").logic))
    }

    fun testAnotherCheckoutKeepsTheModelOnlyWithTheSameBuildLogic() {
        assertEquals(ImportedBuildLogicEvidence.RECORDED, Checkout("first").import())
        val second = Checkout("second")
        assertEquals(ManagedImportReuse.CURRENT, buildLogicReuse(project, second.logic))
        for (file in listOf(second.plugin, second.script)) {
            val imported = Files.readString(file)
            Files.writeString(file, "$imported // edited")
            assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, second.logic))
            Files.writeString(file, imported)
            assertEquals(ManagedImportReuse.CURRENT, buildLogicReuse(project, second.logic))
        }
    }

    fun testAnEditDuringTheImportLeavesNoCurrentModel() {
        val checkout = Checkout("first")
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import())
        val before = checkout.seen()
        Files.writeString(checkout.plugin, "class Edited")
        assertEquals(ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT, checkout.import(before))
        assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, checkout.logic))
    }

    /** The import read the edit, and the text on the disk is again the one of the import before it. */
    fun testAnEditThatIsUndoneDuringTheNextImportLeavesNoCurrentModel() {
        val checkout = Checkout("first")
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import())
        val original = Files.readString(checkout.plugin)
        Files.writeString(checkout.plugin, "class Edited")
        val before = checkout.seen()
        Files.writeString(checkout.plugin, original)
        assertEquals(ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT, checkout.import(before))
        assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, checkout.logic))
    }

    /** No file that is left shows the time of a deletion. */
    fun testADeletionDuringTheFirstImportLeavesNoCurrentModel() {
        val checkout = Checkout("first")
        val before = ImportedBuildLogic.withoutModel(checkout.logic.root, directory.resolve("home")).before(HOUR_LATER)
        val output = checkout.write("logic/build/generated.gradle", "")
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import(before))
        val withOutput =
            ImportedBuildLogic.withoutModel(checkout.logic.root, directory.resolve("home")).before(HOUR_LATER)
        Files.delete(output)
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import(withOutput))
        Files.delete(checkout.script)
        assertEquals(ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT, checkout.import(before))
        assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, checkout.logic))
    }

    /** Such a build changes the time of the file in each import. The first import cannot tell the two apart. */
    fun testABuildThatWritesTheSameTextInEachImportGetsACurrentModel() {
        val checkout = Checkout("first")
        assertEquals(ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT, checkout.import(unknown(Instant.EPOCH)))
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import(checkout.seen()))
        assertEquals(ManagedImportReuse.CURRENT, buildLogicReuse(project, checkout.logic))
    }

    /** A flag that came and went during the import leaves the same disk. The build that writes it itself sees both. */
    fun testAPlaceThatTheBuildFoundOtherwiseLeavesNoCurrentModel() {
        val checkout = Checkout("first", BuildReads.Recorded(emptySet(), setOf("flag.txt"), emptySet()))
        val found = { kind: PlaceKind ->
            ObservedReads.Observed(emptyMap(), mapOf("${checkout.root.resolve("flag.txt")}" to kind), emptyMap())
        }
        val evidence =
            listOf(PlaceKind.ABSENT, PlaceKind.CHANGED, PlaceKind.FILE).map {
                checkout.import(checkout.seen(), found(it))
            }
        val recorded = ImportedBuildLogicEvidence.RECORDED
        assertEquals(listOf(recorded, recorded, ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT), evidence)
        assertEquals(
            ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT,
            checkout.import(observed = found(PlaceKind.CHANGED)),
        )
    }

    fun testAnEditDuringTheImportLeavesTheRunningHostWithAPendingChange() {
        val tracker =
            HostedGradleChangeTracker(project, Checkout("first").logic.root) { GradleModelInputs(emptyList()) }
        Disposer.register(testRootDisposable, tracker)
        for ((evidence, pending) in
            listOf(
                ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT to true,
                ImportedBuildLogicEvidence.RECORDED to false,
            )) {
            tracker.revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED, evidence)
            assertEquals(pending, tracker.revision.pending())
        }
    }

    /** No module owns the directory of the script, so the refresh of the modules does not reach it. */
    fun testARunningHostSeesAnEditedScriptInADirectoryWithoutAModule() {
        val checkout = Checkout("first")
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import())
        val inputs = GradleModelInputs(project.watchedBuildSettings.files.toList())
        val tracker = HostedGradleChangeTracker(project, checkout.logic.root) { inputs }
        Disposer.register(testRootDisposable, tracker)
        refreshModelInputs(inputs.paths)
        assertFalse(tracker.revision.pending())
        Files.writeString(checkout.script, "version = 10")
        refreshModelInputs(inputs.paths)
        assertTrue(tracker.revision.pending())
    }

    fun testARunningHostSeesANewFileInADirectoryThatHeldNone() {
        val checkout = Checkout("first")
        Files.createDirectories(checkout.root.resolve("gradle/custom/versions"))
        assertNewFileIsPending(checkout, checkout.root.resolve("gradle/custom/versions/libs.versions.toml"))
    }

    fun testARunningHostSeesTheFirstInitScriptOfAGradleHome() {
        Files.createDirectory(directory.resolve("home"))
        assertNewFileIsPending(Checkout("first"), directory.resolve("home/init.d/company.gradle"))
    }

    /** A script reads `extra-sources.txt`, asks for `flag.txt` and lists `modules`. Only the import names them. */
    fun testARunningHostSeesAChangeOfEachPlaceThatTheBuildRead() {
        val reads =
            BuildReads.Recorded(
                setOf("extra-sources.txt"),
                setOf("flag.txt", "config/flags/enabled"),
                setOf("modules", "config/listed"),
            )
        for ((name, change) in
            mapOf<String, Checkout.() -> Unit>(
                "text" to
                    {
                        val _ = write("extra-sources.txt", "first\nsecond")
                    },
                "file" to
                    {
                        val _ = write("flag.txt", "text")
                    },
                "directory" to { Files.createDirectory(root.resolve("flag.txt")) },
                "source in a listing" to
                    {
                        val _ = write("modules/Feature.kt", "")
                    },
                "listing" to { Files.createDirectory(root.resolve("modules/added")) },
                "removal" to { Files.delete(root.resolve("extra-sources.txt")) },
                "directory removal" to { Files.delete(root.resolve("config/flags/enabled")) },
                "first listing" to { Files.createDirectory(root.resolve("config/listed")) },
            )) {
            val checkout = Checkout(name, reads)
            val _ = checkout.write("extra-sources.txt", "first")
            val _ = checkout.write("modules/app/build.gradle", "")
            Files.createDirectories(checkout.root.resolve("config/flags/enabled"))
            assertPendingAfter(checkout) { checkout.change() }
            assertEquals(ManagedImportReuse.BUILD_LOGIC_CHANGED, buildLogicReuse(project, checkout.logic))
        }
    }

    fun testTheTextOfAListedFileIsNoInput() {
        val checkout = Checkout("first", BuildReads.Recorded(emptySet(), emptySet(), setOf("modules")))
        val _ = checkout.write("modules/Main.kt", "")
        assertAfter(checkout, pending = false) {
            val _ = checkout.write("modules/Main.kt", "class Main")
        }
    }

    fun testWithoutARecordARunningHostSeesAChangeOfEachFileOfTheCheckout() {
        val unrecorded = BuildReads.Unrecorded(UnobservedCause.NO_GRADLE_LISTENER)
        val checkout = Checkout("first", unrecorded)
        val _ = checkout.write("extra-sources.txt", "first")
        assertPendingAfter(checkout) {
            val _ = checkout.write("extra-sources.txt", "first\nsecond")
        }
        val second = Checkout("second", unrecorded)
        val _ = second.write("docs/readme.txt", "")
        assertPendingAfter(second) {
            val _ = second.write("docs/added.txt", "")
        }
    }

    private fun assertNewFileIsPending(checkout: Checkout, file: Path) =
        assertPendingAfter(checkout) {
            Files.createDirectories(file.parent)
            Files.writeString(file, "text")
        }

    private fun assertPendingAfter(checkout: Checkout, change: () -> Unit) =
        assertAfter(checkout, pending = true, change)

    private fun assertAfter(checkout: Checkout, pending: Boolean, change: () -> Unit) {
        assertEquals(ImportedBuildLogicEvidence.RECORDED, checkout.import())
        val settings = project.watchedBuildSettings
        val inputs =
            GradleModelInputs(
                paths = settings.files.toList(),
                directories = settings.directories,
                isListed = checkout.logic::lists,
                isBuildCode = checkout.logic::holds,
            )
        val tracker = HostedGradleChangeTracker(project, checkout.logic.root) { inputs }
        Disposer.register(testRootDisposable, tracker)
        val looked = inputs.paths + inputs.directories
        refreshModelInputs(looked)
        assertFalse(tracker.revision.pending())
        change()
        refreshModelInputs(looked)
        assertEquals(pending, tracker.revision.pending())
    }

    private companion object {
        val HOUR_LATER: FileTime = FileTime.from(Instant.now().plusSeconds(3_600))

        fun unknown(time: Instant) = BuildLogicBeforeImport.Unknown(FileTime.from(time))
    }
}
