package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineBlob
import io.github.amichne.kast.distribution.contract.baseline.BaselineBuildInputs
import io.github.amichne.kast.distribution.contract.baseline.BaselineCandidate
import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import io.github.amichne.kast.distribution.contract.baseline.BaselineMismatch
import io.github.amichne.kast.distribution.contract.baseline.BaselineRejection
import io.github.amichne.kast.distribution.contract.baseline.BaselineSource
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The Kast build that made a baseline, and the JDK of its Host. It is provenance, and never decides whether a component
 * fits. A manifest of version 1 has no [javaVersion].
 */
@Serializable
internal data class BaselineProducer(val kastVersion: String, val kastRevision: String, val javaVersion: String = "")

/** The Gradle that the producer's wrapper names. */
@Serializable internal data class BaselineGradle(val version: String, val distributionUrl: String)

@Serializable internal data class BaselinePaths(val storeRoot: String, val gradleHome: String)

/** The wire form of a baseline's config document. [admitBaseline] refines it before any use. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class WorkspaceBaselineManifest(
    /** Whether the index holds the Gradle model of the producer's import. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val gradleModel: Boolean = false,
    val blobs: List<BaselineBlob>,
    @Required val schemaVersion: Int = version(gradleModel, blobs),
    @Required val kind: String = KIND,
    val producer: BaselineProducer,
    val source: BaselineSource,
    val storage: IndexStorage,
    val indexFormat: Int,
    val paths: BaselinePaths,
    val gradle: BaselineGradle,
    val buildInputs: String,
) {
    companion object {
        const val KIND = "KAST_WORKSPACE_BASELINE"

        /** Version 2 adds [BaselineComponentKind.GRADLE_JDKS] and the JDK of the producer. */
        const val VERSION = 2

        /** The index holds a Gradle model. A Kast that cannot compare the checkout with it must not read it. */
        const val MODEL_VERSION = 3

        /** Version 4 adds [BaselineComponentKind.GRADLE_BUILD_CACHE], with or without a model. */
        const val BUILD_CACHE_VERSION = 4
        const val OLDEST_VERSION = 1
        const val MAXIMUM_BYTES = 64L shl 10

        /**
         * The index archive that this build writes and reads. A change of its entries or tables needs another value.
         */
        const val INDEX_FORMAT = 1

        /** The lowest version that has each part, so that the oldest possible Kast can read the baseline. */
        fun version(gradleModel: Boolean, blobs: List<BaselineBlob>): Int =
            when {
                blobs.any { it.kind == BaselineComponentKind.GRADLE_BUILD_CACHE } -> BUILD_CACHE_VERSION
                gradleModel -> MODEL_VERSION
                else -> VERSION
            }
    }
}

/** Read alone first, so that a manifest of a later version is unsupported and not invalid. */
@Serializable private data class BaselineVersion(val schemaVersion: Int, val kind: String)

/** A manifest whose paths, digests and quantities are valid, and whose kinds are unique. */
internal class AdmittedBaseline(
    val manifest: WorkspaceBaselineManifest,
    val index: IndexTarget,
    val gradle: GradleWrapper.Declared,
)

internal enum class BaselineDefect {
    UNSUPPORTED_VERSION,
    MANIFEST_INVALID,
}

private val versionJson = Json { ignoreUnknownKeys = true }

internal fun admitBaseline(document: String): Refinement<AdmittedBaseline, BaselineDefect> =
    try {
        val version = versionJson.decodeFromString<BaselineVersion>(document)
        when {
            version.kind != WorkspaceBaselineManifest.KIND -> Refinement.Rejected(BaselineDefect.MANIFEST_INVALID)
            version.schemaVersion !in
                WorkspaceBaselineManifest.OLDEST_VERSION..WorkspaceBaselineManifest.BUILD_CACHE_VERSION ->
                Refinement.Rejected(BaselineDefect.UNSUPPORTED_VERSION)
            else -> refineBaseline(managementJson.decodeFromString<WorkspaceBaselineManifest>(document))
        }
    } catch (_: SerializationException) {
        Refinement.Rejected(BaselineDefect.MANIFEST_INVALID)
    }

private fun refineBaseline(manifest: WorkspaceBaselineManifest): Refinement<AdmittedBaseline, BaselineDefect> {
    val storeRoot = absoluteNormalPath(manifest.paths.storeRoot)
    val gradleHome = absoluteNormalPath(manifest.paths.gradleHome)
    val gradle = GradleWrapper.of(manifest.gradle.distributionUrl)
    val valid =
        runtimeDigest.matches(manifest.storage.distributionSha256) &&
            manifest.storage.platformBuild.isNotBlank() &&
            runtimeDigest.matches(manifest.buildInputs) &&
            manifest.keepsItsVersion() &&
            manifest.texts().none { text -> text.any(Char::isISOControl) } &&
            admittedBlobs(manifest.blobs)
    val absolute = storeRoot is Refinement.Refined && gradleHome is Refinement.Refined
    val declared = gradle is GradleWrapper.Declared && gradle.version == manifest.gradle.version
    return if (valid && absolute && declared)
        Refinement.Refined(
            AdmittedBaseline(manifest, IndexTarget(manifest.storage, storeRoot.value, gradleHome.value), gradle)
        )
    else Refinement.Rejected(BaselineDefect.MANIFEST_INVALID)
}

/** Version 1 has neither of the parts that version 2 adds. Each later version has the part that it is named for. */
private fun WorkspaceBaselineManifest.keepsItsVersion(): Boolean {
    val first = schemaVersion == WorkspaceBaselineManifest.OLDEST_VERSION
    val needed = WorkspaceBaselineManifest.version(gradleModel, blobs)
    return (schemaVersion == needed || (first && needed == WorkspaceBaselineManifest.VERSION)) &&
        producer.javaVersion.isBlank() == first &&
        !(first && blobs.any { it.kind == BaselineComponentKind.GRADLE_JDKS })
}

/** What Kast shows from a manifest. A control character there could forge a line of a plan. */
private fun WorkspaceBaselineManifest.texts(): List<String> =
    listOf(
        producer.kastVersion,
        producer.kastRevision,
        producer.javaVersion,
        source.repository,
        source.revision,
        storage.platformBuild,
        paths.storeRoot,
        paths.gradleHome,
        gradle.version,
        gradle.distributionUrl,
    )

private val blobDigest = Regex("sha256:[0-9a-f]{64}")

private fun admittedBlobs(blobs: List<BaselineBlob>): Boolean =
    blobs.isNotEmpty() && blobs.distinctBy { it.kind }.size == blobs.size && blobs.all(::admittedBlob)

private fun admittedBlob(blob: BaselineBlob): Boolean =
    blobDigest.matches(blob.digest) &&
        runtimeDigest.matches(blob.content) &&
        blob.bytes > 0 &&
        blob.expandedBytes > 0 &&
        blob.entries > 0

/** The Gradle distribution that a checkout's wrapper selects. */
internal sealed interface GradleWrapper {
    data class Declared(val url: String, val version: String) : GradleWrapper

    /** No wrapper, or one whose distribution has no Gradle release name. */
    data object Undeclared : GradleWrapper

    companion object {
        private val DISTRIBUTION =
            Regex("(https?://)(?:[^\\s?#/@]*@)?([^\\s?#@]+/gradle-([0-9][0-9A-Za-z.+-]*)-(?:bin|all)\\.zip)")

        /** A wrapper can sign in through its URL. That credential stays in the wrapper file. */
        fun of(url: String): GradleWrapper =
            when (val match = DISTRIBUTION.matchEntire(url)) {
                null -> Undeclared
                else -> {
                    val (scheme, address, version) = match.destructured
                    Declared(scheme + address, version)
                }
            }
    }
}

/** This machine and checkout, as far as a baseline depends on them. */
internal class BaselineTarget(
    val index: IndexTarget,
    val gradle: GradleWrapper,
    val buildInputs: BuildInputDigest?,
    /** The paths that already exist beneath the Gradle home. */
    val occupied: Set<Path>,
    val seeding: BaselineSeeding,
)

/** Whether a new workspace for the checkout would start from an imported index. */
internal enum class BaselineSeeding {
    OPEN,
    WORKSPACE_EXISTS,
    SNAPSHOT_OCCUPIED,
}

/**
 * Decides each component from its own facts, then from the components that it needs. The table is in the baseline
 * documentation: Gradle's distribution and modules do not record where they are, while its transforms and an index can
 * hold absolute paths.
 */
internal fun assessBaseline(baseline: AdmittedBaseline, target: BaselineTarget): List<BaselineCandidate> {
    val decided = mutableMapOf<BaselineComponentKind, List<BaselineRejection>>()
    // The enum lists each kind after the kinds that it requires.
    for (blob in baseline.manifest.blobs.sortedBy { it.kind }) {
        val unmet = requirements(blob.kind).filter { decided[it].orEmpty().isNotEmpty() }
        val required = unmet.map { BaselineRejection(BaselineMismatch.REQUIREMENT_UNMET, it.name, "rejected") }
        decided[blob.kind] =
            privateHome(target.index).ifEmpty { componentMismatches(blob.kind, baseline, target) + required }
    }
    return baseline.manifest.blobs.map { BaselineCandidate(it, requirements(it.kind), decided.getValue(it.kind)) }
}

private fun privateHome(local: IndexTarget): List<BaselineRejection> =
    if (local.gradleHomeIsPrivate)
        listOf(BaselineRejection(BaselineMismatch.GRADLE_HOME, "a need for a shared home", local.gradleHome.toString()))
    else emptyList()

/** A transform refers to its module, and an index to every archive that it read. No archive is in the build cache. */
private fun requirements(kind: BaselineComponentKind): List<BaselineComponentKind> =
    when (kind) {
        BaselineComponentKind.GRADLE_DISTRIBUTION,
        BaselineComponentKind.GRADLE_MODULES,
        BaselineComponentKind.GRADLE_GENERATED_JARS,
        BaselineComponentKind.GRADLE_JDKS,
        BaselineComponentKind.GRADLE_BUILD_CACHE -> emptyList()
        BaselineComponentKind.GRADLE_TRANSFORMS -> listOf(BaselineComponentKind.GRADLE_MODULES)
        BaselineComponentKind.WORKSPACE_INDEX ->
            listOf(
                BaselineComponentKind.GRADLE_DISTRIBUTION,
                BaselineComponentKind.GRADLE_MODULES,
                BaselineComponentKind.GRADLE_GENERATED_JARS,
                BaselineComponentKind.GRADLE_JDKS,
                BaselineComponentKind.GRADLE_TRANSFORMS,
            )
    }

private fun componentMismatches(
    kind: BaselineComponentKind,
    baseline: AdmittedBaseline,
    target: BaselineTarget,
): List<BaselineRejection> {
    val platform = platformMismatch(baseline.index, target.index)
    val version = versionMismatch(baseline.gradle, target.gradle)
    return when (kind) {
        BaselineComponentKind.GRADLE_DISTRIBUTION ->
            platform + distributionMismatch(baseline.gradle, target.gradle) + occupied(kind, baseline, target)
        BaselineComponentKind.GRADLE_MODULES,
        BaselineComponentKind.GRADLE_GENERATED_JARS,
        BaselineComponentKind.GRADLE_BUILD_CACHE -> platform + version + occupied(kind, baseline, target)
        BaselineComponentKind.GRADLE_JDKS -> platform + occupied(kind, baseline, target)
        BaselineComponentKind.GRADLE_TRANSFORMS ->
            platform +
                version +
                mismatch(
                    BaselineMismatch.GRADLE_HOME,
                    baseline.index.gradleHome.toString(),
                    target.index.gradleHome.toString(),
                ) +
                occupied(kind, baseline, target)
        BaselineComponentKind.WORKSPACE_INDEX ->
            indexMismatches(baseline.index, target.index) +
                version +
                mismatch(
                    BaselineMismatch.INDEX_FORMAT,
                    baseline.manifest.indexFormat.toString(),
                    WorkspaceBaselineManifest.INDEX_FORMAT.toString(),
                ) +
                seedingMismatch(target.seeding)
    }
}

private fun seedingMismatch(seeding: BaselineSeeding): List<BaselineRejection> =
    when (seeding) {
        BaselineSeeding.OPEN -> emptyList()
        BaselineSeeding.WORKSPACE_EXISTS ->
            listOf(BaselineRejection(BaselineMismatch.WORKSPACE_EXISTS, "a new workspace", "a prepared workspace"))
        BaselineSeeding.SNAPSHOT_OCCUPIED ->
            listOf(BaselineRejection(BaselineMismatch.SNAPSHOT_OCCUPIED, "no saved index", "a saved index"))
    }

/** The parts of a Gradle home that a baseline can hold. Go admits the same paths again before it writes. */
internal object GradleHomeLayout {
    /** The path of a Gradle component beneath its Gradle home. An index has none, because import installs it. */
    fun path(kind: BaselineComponentKind, gradle: GradleWrapper.Declared): String? =
        when (kind) {
            BaselineComponentKind.GRADLE_DISTRIBUTION -> "wrapper/dists"
            BaselineComponentKind.GRADLE_MODULES -> "caches/modules-2"
            BaselineComponentKind.GRADLE_GENERATED_JARS -> "caches/${gradle.version}/generated-gradle-jars"
            BaselineComponentKind.GRADLE_JDKS -> "jdks"
            BaselineComponentKind.GRADLE_TRANSFORMS -> "caches/${gradle.version}/transforms"
            BaselineComponentKind.GRADLE_BUILD_CACHE -> "caches/build-cache-1"
            BaselineComponentKind.WORKSPACE_INDEX -> null
        }

    /** The targets that exist, except those that a replacement of each [free] kind releases. */
    fun occupied(
        gradleHome: Path,
        gradle: GradleWrapper.Declared,
        free: Set<BaselineComponentKind> = emptySet(),
    ): Set<Path> =
        (BaselineComponentKind.entries - free)
            .mapNotNull { path(it, gradle) }
            .map(gradleHome::resolve)
            .filter { Files.exists(it, NOFOLLOW_LINKS) }
            .toSet()
}

/** Whether a recipient of a baseline has each archive that its index names. IntelliJ indexes an absent one again. */
internal sealed interface LibraryCoverage {
    data object Complete : LibraryCoverage

    data class Missing(val archives: List<String>) : LibraryCoverage

    /** The index does not name its archives, so nothing shows that a recipient has them. */
    data object Unrecorded : LibraryCoverage
}

internal fun libraryCoverage(
    stamps: ArtifactLibraryStamps,
    kinds: Collection<BaselineComponentKind>,
    gradle: GradleWrapper.Declared,
): LibraryCoverage {
    val roots = kinds.mapNotNull { GradleHomeLayout.path(it, gradle) }
    return when (stamps) {
        ArtifactLibraryStamps.Absent -> LibraryCoverage.Unrecorded
        is ArtifactLibraryStamps.Present -> {
            val missing = stamps.table.files.map { it.path }.filter { path -> roots.none { path.startsWith("$it/") } }
            if (missing.isEmpty()) LibraryCoverage.Complete else LibraryCoverage.Missing(missing)
        }
    }
}

internal fun buildInputsState(baseline: AdmittedBaseline, target: BaselineTarget): BaselineBuildInputs =
    target.buildInputs?.let { compared(it, baseline) } ?: BaselineBuildInputs.UNKNOWN

private fun compared(local: BuildInputDigest, baseline: AdmittedBaseline): BaselineBuildInputs =
    if (local.hex == baseline.manifest.buildInputs) BaselineBuildInputs.CURRENT else BaselineBuildInputs.CHANGED

private fun occupied(
    kind: BaselineComponentKind,
    baseline: AdmittedBaseline,
    target: BaselineTarget,
): List<BaselineRejection> =
    listOfNotNull(GradleHomeLayout.path(kind, baseline.gradle))
        .map(target.index.gradleHome::resolve)
        .filter { it in target.occupied }
        .map { BaselineRejection(BaselineMismatch.TARGET_OCCUPIED, "an absent path", it.toString()) }

private fun distributionMismatch(baseline: GradleWrapper.Declared, local: GradleWrapper): List<BaselineRejection> =
    mismatch(BaselineMismatch.GRADLE_DISTRIBUTION, baseline.url, local.text { it.url })

private fun versionMismatch(baseline: GradleWrapper.Declared, local: GradleWrapper): List<BaselineRejection> =
    mismatch(BaselineMismatch.GRADLE_VERSION, baseline.version, local.text { it.version })

private fun platformMismatch(baseline: IndexTarget, local: IndexTarget): List<BaselineRejection> =
    mismatch(
        BaselineMismatch.PLATFORM,
        baseline.storage.platform.publicName,
        local.storage.platform.publicName,
    )

private fun GradleWrapper.text(select: (GradleWrapper.Declared) -> String): String =
    when (this) {
        is GradleWrapper.Declared -> select(this)
        GradleWrapper.Undeclared -> "no Gradle wrapper"
    }

private fun mismatch(reason: BaselineMismatch, baseline: String, local: String): List<BaselineRejection> =
    if (baseline == local) emptyList() else listOf(BaselineRejection(reason, baseline, local))

/** Import decides with the same function, so a component that fits here is not a mismatch there. */
private fun indexMismatches(artifact: IndexTarget, local: IndexTarget): List<BaselineRejection> =
    when (val decision = decideIndexImport(artifact, local)) {
        is IndexImportDecision.Accepted -> emptyList()
        is IndexImportDecision.Rejected -> decision.mismatches.flatMap { it.rejections(artifact, local) }
    }

private fun IndexMismatch.rejections(from: IndexTarget, to: IndexTarget): List<BaselineRejection> =
    when (this) {
        is IndexMismatch.Storage ->
            platformMismatch(from, to) +
                mismatch(BaselineMismatch.IDE_DISTRIBUTION, artifact.distribution(), local.distribution())
        is IndexMismatch.StoreRoot -> listOf(BaselineRejection(BaselineMismatch.STORE_ROOT, artifact, local))
        is IndexMismatch.GradleHome -> listOf(BaselineRejection(BaselineMismatch.GRADLE_HOME, artifact, local))
    }

private fun IndexStorage.distribution(): String = "$platformBuild sha256:$distributionSha256"
