package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.GradleLibraryFile
import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import io.github.amichne.kast.distribution.contract.baseline.BaselineBlob
import io.github.amichne.kast.distribution.contract.baseline.BaselineBuildInputs
import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import io.github.amichne.kast.distribution.contract.baseline.BaselineMismatch
import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import io.github.amichne.kast.distribution.contract.baseline.BaselineRejection
import io.github.amichne.kast.distribution.contract.baseline.BaselineSource
import io.github.amichne.kast.distribution.contract.baseline.BaselineTrust
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

/** Each case changes one fact, so its expected set names every component that depends on that fact and no other. */
class WorkspaceBaselineTest {
    @Test
    fun `a matching machine accepts every component`() {
        assertEquals(emptyMap<BaselineComponentKind, Set<BaselineMismatch>>(), rejected(target()))
    }

    @Test
    fun `another home keeps the Gradle distribution and modules`() {
        val moved =
            target(
                index = IndexTarget(STORAGE, Path.of("/home/ubuntu/store"), Path.of("/home/ubuntu/store/shared/gradle"))
            )
        assertEquals(
            mapOf(
                BaselineComponentKind.GRADLE_TRANSFORMS to setOf(BaselineMismatch.GRADLE_HOME),
                BaselineComponentKind.WORKSPACE_INDEX to
                    setOf(
                        BaselineMismatch.STORE_ROOT,
                        BaselineMismatch.GRADLE_HOME,
                        BaselineMismatch.REQUIREMENT_UNMET,
                    ),
            ),
            rejected(moved),
        )
    }

    @Test
    fun `another IDE distribution or index format rejects only the index`() {
        val other = STORAGE.copy(distributionSha256 = "b".repeat(64))
        assertEquals(
            mapOf(BaselineComponentKind.WORKSPACE_INDEX to setOf(BaselineMismatch.IDE_DISTRIBUTION)),
            rejected(target(index = TARGET.copy(storage = other))),
        )
        assertEquals(
            mapOf(BaselineComponentKind.WORKSPACE_INDEX to setOf(BaselineMismatch.INDEX_FORMAT)),
            rejected(target(), MANIFEST.copy(indexFormat = WorkspaceBaselineManifest.INDEX_FORMAT + 1)),
        )
    }

    @Test
    fun `another platform rejects every component`() {
        val rejected =
            rejected(target(index = TARGET.copy(storage = STORAGE.copy(platform = ContainerPlatform.MACOS_ARM64))))
        assertEquals(BaselineComponentKind.entries.toSet(), rejected.keys)
        assertTrue(rejected.values.all { BaselineMismatch.PLATFORM in it })
    }

    @Test
    fun `another Gradle version rejects all but the JDKs and another URL only what needs the distribution`() {
        for (gradle in listOf(GradleWrapper.of(URL.replace("9.9.4", "9.10")), GradleWrapper.Undeclared)) {
            assertEquals(
                mapOf(
                    BaselineComponentKind.GRADLE_DISTRIBUTION to setOf(BaselineMismatch.GRADLE_DISTRIBUTION),
                    BaselineComponentKind.GRADLE_MODULES to setOf(BaselineMismatch.GRADLE_VERSION),
                    BaselineComponentKind.GRADLE_GENERATED_JARS to setOf(BaselineMismatch.GRADLE_VERSION),
                    BaselineComponentKind.GRADLE_TRANSFORMS to
                        setOf(BaselineMismatch.GRADLE_VERSION, BaselineMismatch.REQUIREMENT_UNMET),
                    BaselineComponentKind.WORKSPACE_INDEX to
                        setOf(BaselineMismatch.GRADLE_VERSION, BaselineMismatch.REQUIREMENT_UNMET),
                ),
                rejected(target(gradle = gradle)),
            )
        }
        assertEquals(
            mapOf(
                BaselineComponentKind.GRADLE_DISTRIBUTION to setOf(BaselineMismatch.GRADLE_DISTRIBUTION),
                BaselineComponentKind.WORKSPACE_INDEX to setOf(BaselineMismatch.REQUIREMENT_UNMET),
            ),
            rejected(target(gradle = GradleWrapper.of(URL.replace("-bin", "-all")))),
        )
    }

    @Test
    fun `an existing path rejects its component and each one that needs it`(@TempDir temporary: Path) {
        val home = temporary.toRealPath()
        Files.createDirectories(home.resolve("caches/modules-2"))
        val modules = Path.of("$STORE/shared/gradle/caches/modules-2")
        assertEquals(setOf(home.resolve("caches/modules-2")), GradleHomeLayout.occupied(home, baseline().gradle))
        assertEquals(
            mapOf(
                BaselineComponentKind.GRADLE_MODULES to setOf(BaselineMismatch.TARGET_OCCUPIED),
                BaselineComponentKind.GRADLE_TRANSFORMS to setOf(BaselineMismatch.REQUIREMENT_UNMET),
                BaselineComponentKind.WORKSPACE_INDEX to setOf(BaselineMismatch.REQUIREMENT_UNMET),
            ),
            rejected(target(occupied = setOf(modules))),
        )
        assertEquals(
            mapOf(
                BaselineComponentKind.GRADLE_JDKS to setOf(BaselineMismatch.TARGET_OCCUPIED),
                BaselineComponentKind.WORKSPACE_INDEX to setOf(BaselineMismatch.REQUIREMENT_UNMET),
            ),
            rejected(target(occupied = setOf(Path.of("$STORE/shared/gradle/jdks")))),
        )
    }

    @Test
    fun `a baseline without a component does not require it`() {
        val modules = Path.of("$STORE/shared/gradle/caches/modules-2")
        val alone = MANIFEST.blobs.filter { it.kind == BaselineComponentKind.WORKSPACE_INDEX }
        assertEquals(
            emptyMap<BaselineComponentKind, Set<BaselineMismatch>>(),
            rejected(target(occupied = setOf(modules)), MANIFEST.copy(blobs = alone)),
        )
    }

    @Test
    fun `an index is not replaced and not given to an existing workspace`() {
        val reasons =
            mapOf(
                BaselineSeeding.WORKSPACE_EXISTS to BaselineMismatch.WORKSPACE_EXISTS,
                BaselineSeeding.SNAPSHOT_OCCUPIED to BaselineMismatch.SNAPSHOT_OCCUPIED,
            )
        for ((seeding, reason) in reasons) assertEquals(
            mapOf(BaselineComponentKind.WORKSPACE_INDEX to setOf(reason)),
            rejected(target(seeding = seeding)),
        )
    }

    @Test
    fun `an indexed archive outside every component is uncovered`() {
        fun file(path: String) = GradleLibraryFile(path, 1, "a".repeat(64))
        val covered = file("caches/modules-2/files-2.1/a/a.jar")
        val generated = file("caches/9.9.4/generated-gradle-jars/gradle-api-9.9.4.jar")
        val sibling = file("caches/modules-20/a.jar")
        val stamps = ArtifactLibraryStamps.Present(GradleLibraryStamps(listOf(covered, generated, sibling)))
        val gradle = baseline().gradle
        val all = BaselineComponentKind.entries
        assertEquals(LibraryCoverage.Missing(listOf(sibling.path)), libraryCoverage(stamps, all, gradle))
        assertEquals(
            LibraryCoverage.Missing(listOf(generated.path, sibling.path)),
            libraryCoverage(stamps, listOf(BaselineComponentKind.GRADLE_MODULES), gradle),
        )
        val held = ArtifactLibraryStamps.Present(GradleLibraryStamps(listOf(covered, generated)))
        assertEquals(LibraryCoverage.Complete, libraryCoverage(held, all, gradle))
        assertEquals(LibraryCoverage.Unrecorded, libraryCoverage(ArtifactLibraryStamps.Absent, all, gradle))
    }

    @Test
    fun `a changed build file is reported and rejects nothing`() {
        val changed = target(buildInputs = BuildInputDigest("d".repeat(64)))
        assertEquals(BaselineBuildInputs.CHANGED, buildInputsState(baseline(), changed))
        assertEquals(BaselineBuildInputs.CURRENT, buildInputsState(baseline(), target()))
        assertEquals(BaselineBuildInputs.UNKNOWN, buildInputsState(baseline(), target(buildInputs = null)))
        assertEquals(emptyMap<BaselineComponentKind, Set<BaselineMismatch>>(), rejected(changed))
    }

    @Test
    fun `a published manifest of version 1 is valid and holds nothing of version 2`() {
        val published = checkNotNull(javaClass.getResource("/management/workspace-baseline-v1.json")).readText()
        assertEquals(null, defect(published))
        val first = managementJson.decodeFromString<WorkspaceBaselineManifest>(published)
        val jdks = MANIFEST.blobs.single { it.kind == BaselineComponentKind.GRADLE_JDKS }
        val mixed =
            listOf(
                first.copy(blobs = first.blobs + jdks),
                first.copy(producer = MANIFEST.producer),
                first.copy(schemaVersion = WorkspaceBaselineManifest.VERSION),
            )
        for (manifest in mixed) {
            assertEquals(BaselineDefect.MANIFEST_INVALID, defect(managementJson.encodeToString(manifest)))
        }
    }

    /** An older Kast cannot compare the checkout, so it must not read such a baseline. */
    @Test
    fun `only a baseline with a Gradle model has version 3`() {
        val document = managementJson.encodeToString(MANIFEST)
        assertTrue("\"schemaVersion\":2" in document && "gradleModel" !in document, document)
        val model = MANIFEST.copy(gradleModel = true)
        assertEquals(BaselineDefect.MANIFEST_INVALID, defect(managementJson.encodeToString(model)))
        val third = model.copy(schemaVersion = WorkspaceBaselineManifest.version(gradleModel = true))
        assertTrue("\"schemaVersion\":3" in managementJson.encodeToString(third))
        assertEquals(null, defect(managementJson.encodeToString(third)))
        assertEquals(
            BaselineDefect.MANIFEST_INVALID,
            defect(managementJson.encodeToString(third.copy(gradleModel = false))),
        )
    }

    @Test
    fun `a later version is unsupported and each damaged fact is invalid`() {
        val document = managementJson.encodeToString(MANIFEST)
        assertEquals(
            BaselineDefect.UNSUPPORTED_VERSION,
            defect(document.replace("\"schemaVersion\":2", "\"schemaVersion\":4,\"later\":true")),
        )
        val damaged =
            mapOf(
                "not JSON" to "{",
                "another kind" to document.replace("KAST_WORKSPACE_BASELINE", "OTHER"),
                "an unknown field" to document.replaceFirst("{", "{\"later\":true,"),
                "an unknown component" to document.replace("GRADLE_MODULES", "GRADLE_SECRETS"),
                "a relative store" to document.replace("\"storeRoot\":\"/root", "\"storeRoot\":\"root"),
                "a parent in the store" to document.replace("\"storeRoot\":\"/root", "\"storeRoot\":\"/root/.."),
                "a version that the URL denies" to document.replace("\"version\":\"9.9.4\"", "\"version\":\"9.9.3\""),
                "no component" to managementJson.encodeToString(MANIFEST.copy(blobs = emptyList())),
                "a repeated component" to
                    managementJson.encodeToString(MANIFEST.copy(blobs = MANIFEST.blobs + MANIFEST.blobs.first())),
                "a short digest" to changedBlob { it.copy(digest = "sha256:ab") },
                "a negative size" to changedBlob { it.copy(bytes = -1) },
                "a line break in the source" to
                    managementJson.encodeToString(
                        MANIFEST.copy(source = MANIFEST.source.copy(repository = "https://x\nDecision: reuse"))
                    ),
                "an escape code in the platform build" to
                    managementJson.encodeToString(
                        MANIFEST.copy(storage = MANIFEST.storage.copy(platformBuild = "263\u001b[2K"))
                    ),
                "no entries" to changedBlob { it.copy(entries = 0) },
            )
        for ((name, text) in damaged) assertEquals(BaselineDefect.MANIFEST_INVALID, defect(text), name)
    }

    @Test
    fun `the wrapper file names the Gradle distribution`(@TempDir temporary: Path) {
        assertEquals(GradleWrapper.Undeclared, gradleWrapper(temporary))
        val file = Files.createDirectories(temporary.resolve("gradle/wrapper")).resolve("gradle-wrapper.properties")
        Files.writeString(file, "distributionUrl=${URL.replace(":", "\\:")}\n")
        assertEquals(GradleWrapper.Declared(URL, "9.9.4"), gradleWrapper(temporary))
        Files.writeString(file, "distributionUrl=${URL.replace("https://", "https\\://user:secret@")}\n")
        assertEquals(GradleWrapper.Declared(URL, "9.9.4"), gradleWrapper(temporary))
        Files.writeString(file, "distributionUrl=https\\://example.com/custom.zip\n")
        assertEquals(GradleWrapper.Undeclared, gradleWrapper(temporary))
        Files.writeString(file, "distributionUrl=\\u00zz\n")
        assertEquals(GradleWrapper.Undeclared, gradleWrapper(temporary))
    }

    @Test
    fun `a policy is optional and a damaged one stops`(@TempDir temporary: Path) {
        assertEquals(BaselinePolicy(1), baselinePolicy(temporary))
        val file = temporary.resolve(BaselinePolicy.FILE)
        val policy = BaselinePolicy(1, generate = listOf("kspKotlin"), trust = BaselineTrust.REGISTRY)
        val document = managementJson.encodeToString(policy)
        Files.writeString(file, document)
        assertEquals(policy, baselinePolicy(temporary))
        val damaged =
            listOf(
                "{",
                document.replaceFirst("{", "{\"token\":\"x\","),
                managementJson.encodeToString(policy.copy(schemaVersion = 2)),
                managementJson.encodeToString(policy.copy(retain = 0)),
            )
        for (text in damaged) {
            Files.writeString(file, text)
            assertThrows<ManagementRejected>(text) { baselinePolicy(temporary) }
        }
    }

    @Test
    fun `an import stops at the declared size`(@TempDir temporary: Path) {
        val archive = temporary.resolve("index.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("system/large"))
            zip.write(ByteArray(LARGE))
        }
        fun read(limit: Long): Int =
            boundedZip(Files.newInputStream(archive), limit).use { zip ->
                val _ = zip.nextEntry
                zip.readAllBytes().size
            }
        assertEquals(LARGE, read(LARGE.toLong()))
        assertThrows<IOException> { read(LARGE - 1L) }
    }

    private fun changedBlob(change: (BaselineBlob) -> BaselineBlob): String =
        managementJson.encodeToString(
            MANIFEST.copy(blobs = listOf(change(MANIFEST.blobs.first())) + MANIFEST.blobs.drop(1))
        )

    private fun defect(document: String): BaselineDefect? =
        when (val admitted = admitBaseline(document)) {
            is Refinement.Rejected -> admitted.failure
            is Refinement.Refined -> null
        }

    private fun baseline(manifest: WorkspaceBaselineManifest = MANIFEST): AdmittedBaseline =
        when (val admitted = admitBaseline(managementJson.encodeToString(manifest))) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> error("the fixture is ${admitted.failure}")
        }

    private fun rejected(
        target: BaselineTarget,
        manifest: WorkspaceBaselineManifest = MANIFEST,
    ): Map<BaselineComponentKind, Set<BaselineMismatch>> =
        assessBaseline(baseline(manifest), target)
            .filter { it.rejections.isNotEmpty() }
            .associate { it.blob.kind to it.rejections.map(BaselineRejection::reason).toSet() }

    private fun target(
        index: IndexTarget = TARGET,
        gradle: GradleWrapper = GradleWrapper.of(URL),
        buildInputs: BuildInputDigest? = BuildInputDigest("c".repeat(64)),
        occupied: Set<Path> = emptySet(),
        seeding: BaselineSeeding = BaselineSeeding.OPEN,
    ) =
        BaselineTarget(
            index = index,
            gradle = gradle,
            buildInputs = buildInputs,
            occupied = occupied,
            seeding = seeding,
        )

    private companion object {
        const val LARGE = 100_000
        const val STORE = "/root/.local/share/kast-workspaces"
        const val URL = "https://services.gradle.org/distributions/gradle-9.9.4-bin.zip"
        val STORAGE = IndexStorage(ContainerPlatform.LINUX_X64, "263.8311.190", "a".repeat(64))
        val TARGET = IndexTarget(STORAGE, Path.of(STORE), Path.of("$STORE/shared/gradle"))
        val MANIFEST =
            WorkspaceBaselineManifest(
                producer = BaselineProducer("1.2.3", "e".repeat(40), javaVersion = "25.0.5"),
                source = BaselineSource("https://github.com/example/project", "f".repeat(40)),
                storage = STORAGE,
                indexFormat = WorkspaceBaselineManifest.INDEX_FORMAT,
                paths = BaselinePaths(STORE, "$STORE/shared/gradle"),
                gradle = BaselineGradle("9.9.4", URL),
                buildInputs = "c".repeat(64),
                blobs =
                    BaselineComponentKind.entries.map { kind ->
                        BaselineBlob(
                            kind = kind,
                            digest = "sha256:${"1".repeat(64)}",
                            bytes = 10,
                            expandedBytes = 20,
                            entries = 3,
                            content = "2".repeat(64),
                        )
                    },
            )
    }
}
