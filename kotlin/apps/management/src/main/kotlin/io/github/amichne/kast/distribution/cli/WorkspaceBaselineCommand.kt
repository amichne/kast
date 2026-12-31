package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BASELINE_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.baseline.BaselineAssessment
import io.github.amichne.kast.distribution.contract.baseline.BaselineAssessmentOutcome
import io.github.amichne.kast.distribution.contract.baseline.BaselineBuildInputs
import io.github.amichne.kast.distribution.contract.baseline.BaselineImport
import io.github.amichne.kast.distribution.contract.baseline.BaselineImportOutcome
import io.github.amichne.kast.distribution.contract.baseline.BaselineIndexing
import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import io.github.amichne.kast.distribution.contract.baseline.BaselineProduction
import io.github.amichne.kast.distribution.contract.baseline.BaselineSettings
import io.github.amichne.kast.distribution.contract.baseline.BaselineSource
import io.github.amichne.kast.distribution.contract.baseline.BaselineWorkspace
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.kernel.Refinement
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Properties
import kotlin.system.exitProcess
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/**
 * The private requests that the Go Control makes while it plans, restores or produces a baseline. Each writes one JSON
 * document, and only `import` changes the store. Go moves the bytes; every fact and decision about compatibility comes
 * from here.
 */
internal fun executeInternalBaseline(arguments: List<String>, environment: Map<String, String>) {
    val answer =
        try {
            answerBaseline(BaselineRequest.parse(arguments), environment)
        } catch (failure: ManagementRejected) {
            System.err.println("kast: ${failure.stage}: ${failure.reason}")
            exitProcess(1)
        }
    println(answer)
}

internal sealed interface BaselineRequest {
    val workspace: Path

    /** Which paths, platform and Gradle does this checkout have? */
    data class Describe(override val workspace: Path) : BaselineRequest

    /** Which components of the manifest in [document] fit? */
    data class Assess(override val workspace: Path, val document: Path) : BaselineRequest

    /** What is the manifest for the packed components in [document]? */
    data class Compose(override val workspace: Path, val document: Path) : BaselineRequest

    /** Install the index archive [document], which expands to [expandedBytes], for new workspaces. */
    data class Import(override val workspace: Path, val document: Path, val expandedBytes: Long) : BaselineRequest

    /** What did IntelliJ index again in this checkout's workspace? */
    data class Indexing(override val workspace: Path) : BaselineRequest

    companion object {
        fun parse(arguments: List<String>): BaselineRequest {
            val operands = arguments.drop(2).iterator()
            fun next(): String = if (operands.hasNext()) operands.next() else throw invalid
            val request =
                when (arguments.getOrNull(1)) {
                    "describe" -> Describe(path(next()))
                    "indexing" -> Indexing(path(next()))
                    "assess" -> Assess(path(next()), path(next()))
                    "compose" -> Compose(path(next()), path(next()))
                    "import" -> Import(path(next()), path(next()), size(next()))
                    else -> throw invalid
                }
            return if (operands.hasNext()) throw invalid else request
        }

        private val invalid
            get() = ManagementRejected("baseline-protocol", "invalid request")

        private fun size(argument: String): Long =
            argument.toLongOrNull()?.takeIf { it >= 0 } ?: throw ManagementRejected("baseline-protocol", "invalid size")

        private fun path(argument: String): Path =
            when (val admitted = absoluteNormalPath(argument)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> throw ManagementRejected("baseline-protocol", "invalid path")
            }
    }
}

private fun answerBaseline(request: BaselineRequest, environment: Map<String, String>): String {
    val installation = baselineInstallation(request.workspace, environment)
    return when (request) {
        is BaselineRequest.Describe -> managementJson.encodeToString(installation.describe())
        is BaselineRequest.Assess ->
            managementJson.encodeToString(installation.assess(boundedDocument(request.document)))
        is BaselineRequest.Compose ->
            managementJson.encodeToString(installation.compose(boundedDocument(request.document)))
        is BaselineRequest.Import -> managementJson.encodeToString(installation.install(request))
        is BaselineRequest.Indexing -> managementJson.encodeToString(installation.indexing())
    }
}

/** The installed product and one checkout, as a baseline sees them. */
internal class BaselineInstallation(
    val product: InstalledProductRuntime,
    val store: ContainerStore,
    val root: Path,
    val target: IndexTarget,
    val gradle: GradleWrapper,
    val heapIsSet: Boolean,
)

@Suppress("ThrowsCount")
private fun baselineInstallation(workspace: Path, environment: Map<String, String>): BaselineInstallation {
    fun reject(failure: ContainerFailure): Nothing = throw ManagementRejected("baseline", failure.name)
    val management =
        when (val resolved = resolveManagementRoot(environment)) {
            is ManagementRootResolution.Selected -> resolved.root
            is ManagementRootResolution.Rejected -> throw ManagementRejected("environment", resolved.failure.reason)
        }
    val selected =
        when (val store = selectIndexStore(management)) {
            is Refinement.Rejected -> reject(store.failure)
            is Refinement.Refined -> store.value
        }
    val canonical = indexWorkspaceRoot(IndexWorkspace.Explicit(workspace))
    val root =
        when (canonical) {
            is Refinement.Rejected -> reject(canonical.failure)
            is Refinement.Refined -> canonical.value
        }
    val gradleHome =
        when (val home = importGradleHome(selected, canonical, environment)) {
            is Refinement.Rejected -> reject(home.failure)
            is Refinement.Refined -> home.value
        }
    return BaselineInstallation(
        product = selected.product,
        store = selected.store,
        root = root.path,
        target = IndexTarget(IndexStorage.of(selected.product.runtime), selected.store.root, gradleHome),
        gradle = gradleWrapper(root.path),
        heapIsSet =
            settingIsEffective(
                installation = selectedInstallation(management).version.path,
                workspace = root,
                environment = environment,
                parameter = ConfigurationParameter.HOST_MAX_HEAP_MIB,
            ),
    )
}

internal fun BaselineInstallation.describe(): BaselineWorkspace =
    BaselineWorkspace(
        schemaVersion = BASELINE_SCHEMA_VERSION,
        root = root.toString(),
        platform = target.storage.platform.publicName,
        storeRoot = target.storeRoot.toString(),
        gradleHome = target.gradleHome.toString(),
        gradleVersion =
            when (gradle) {
                is GradleWrapper.Declared -> gradle.version
                GradleWrapper.Undeclared -> ""
            },
        javaHome = product.runtime.root.resolve(target.storage.platform.javaHome).toString(),
        machine = machine(target, gradle),
        prepared = store.workspace(root) is Refinement.Refined,
        seededFrom = seededFrom(),
        seedable = snapshots().occupied(snapshotKey()),
        settings = settings(baselinePolicy(root)),
    )

private fun BaselineInstallation.snapshots() = WorkspaceSeedSnapshots(store)

private fun BaselineInstallation.snapshotKey(): String =
    WorkspaceSeedSnapshots.snapshotKey(target.storage, target.gradleHome)

/** A heap that this machine already sets wins over the policy, so the policy then has none. */
private fun BaselineInstallation.settings(policy: BaselinePolicy) =
    with(policy) {
        BaselineSettings(
            baseline = baseline,
            trust = trust,
            prepare = prepare,
            generate = generate,
            readiness = readiness,
            hostHeapMib = if (heapIsSet) 0 else hostHeapMib,
        )
    }

/** A repository without the file has every default. A damaged file stops the command, because it can hold the trust. */
internal fun baselinePolicy(root: Path): BaselinePolicy {
    val file = root.resolve(BaselinePolicy.FILE)
    if (Files.notExists(file, NOFOLLOW_LINKS)) return BaselinePolicy(BASELINE_SCHEMA_VERSION)
    val policy =
        try {
            managementJson.decodeFromString<BaselinePolicy>(boundedDocument(file))
        } catch (failure: SerializationException) {
            throw ManagementRejected(BaselinePolicy.FILE, failure.message?.lineSequence()?.first() ?: "invalid")
                .initCause(failure)
        }
    val valid = policy.schemaVersion == BASELINE_SCHEMA_VERSION && policy.hostHeapMib >= 0 && policy.retain > 0
    return if (valid) policy else throw ManagementRejected(BaselinePolicy.FILE, "invalid value")
}

@Suppress("ThrowsCount")
private fun BaselineInstallation.indexing(): BaselineIndexing {
    val owned =
        when (val workspace = store.workspace(root)) {
            is Refinement.Rejected -> throw ManagementRejected("baseline", workspace.failure.name)
            is Refinement.Refined -> workspace.value
        }
    return when (val container = containerFiles { store.admitGeneration(owned) }) {
        is Refinement.Rejected -> throw ManagementRejected("baseline", container.failure.name)
        is Refinement.Refined -> readIndexing(container.value.state.resolve("log/indexing-diagnostic"))
    }
}

private fun machine(target: IndexTarget, gradle: GradleWrapper): String =
    listOf(
            target.storage.platform.publicName,
            target.storage.platformBuild,
            "sha256:${target.storage.distributionSha256}",
            target.storeRoot.toString(),
            target.gradleHome.toString(),
            when (gradle) {
                is GradleWrapper.Declared -> gradle.url
                GradleWrapper.Undeclared -> "no Gradle wrapper"
            },
        )
        .joinToString(" ")

private fun BaselineInstallation.seededFrom(): String =
    when (val owned = store.workspace(root)) {
        is Refinement.Rejected -> ""
        is Refinement.Refined ->
            when (val container = containerFiles { store.admitGeneration(owned.value) }) {
                is Refinement.Rejected -> ""
                is Refinement.Refined -> seedDonor(container.value).orEmpty()
            }
    }

/** Whether a new workspace for [root] would start from an index that an import installs under [key] now. */
internal fun baselineSeeding(
    store: ContainerStore,
    root: Path,
    key: String,
): Refinement<BaselineSeeding, ContainerFailure> =
    when (val owned = store.workspace(root)) {
        is Refinement.Refined -> Refinement.Refined(BaselineSeeding.WORKSPACE_EXISTS)
        is Refinement.Rejected ->
            when {
                owned.failure != ContainerFailure.NOT_FOUND -> owned
                WorkspaceSeedSnapshots(store).occupied(key) -> Refinement.Refined(BaselineSeeding.SNAPSHOT_OCCUPIED)
                else -> Refinement.Refined(BaselineSeeding.OPEN)
            }
    }

private fun BaselineInstallation.seeding(): BaselineSeeding =
    when (val observed = baselineSeeding(store, root, snapshotKey())) {
        is Refinement.Rejected -> throw ManagementRejected("baseline", observed.failure.name)
        is Refinement.Refined -> observed.value
    }

/**
 * The same answer while no workspace can be published. The journal exists by now, and publication examines it under
 * this lock, so each workspace either appears here or is not published.
 */
internal fun committedSeeding(
    store: ContainerStore,
    root: Path,
    key: String,
): Refinement<BaselineSeeding, ContainerFailure> = withContainerLock(store.root) { baselineSeeding(store, root, key) }

internal fun BaselineInstallation.assess(document: String): BaselineAssessment =
    when (val admitted = admitBaseline(document)) {
        is Refinement.Rejected -> unassessed(admitted.failure)
        is Refinement.Refined -> {
            val baseline = admitted.value
            val local =
                BaselineTarget(
                    index = target,
                    gradle = gradle,
                    buildInputs = buildInputDigest(root),
                    occupied = GradleHomeLayout.occupied(target.gradleHome, baseline.gradle),
                    seeding = seeding(),
                )
            BaselineAssessment(
                schemaVersion = BASELINE_SCHEMA_VERSION,
                outcome = BaselineAssessmentOutcome.ASSESSED,
                source = baseline.manifest.source,
                buildInputs = buildInputsState(baseline, local),
                gradleVersion = baseline.gradle.version,
                candidates = assessBaseline(baseline, local),
            )
        }
    }

/** Go holds no nullable field of a JVM document, so an unread manifest has empty facts and no candidate. */
private fun unassessed(defect: BaselineDefect): BaselineAssessment =
    BaselineAssessment(
        schemaVersion = BASELINE_SCHEMA_VERSION,
        outcome =
            when (defect) {
                BaselineDefect.UNSUPPORTED_VERSION -> BaselineAssessmentOutcome.UNSUPPORTED_VERSION
                BaselineDefect.MANIFEST_INVALID -> BaselineAssessmentOutcome.MANIFEST_INVALID
            },
        source = BaselineSource("", ""),
        buildInputs = BaselineBuildInputs.UNKNOWN,
        gradleVersion = "",
        candidates = emptyList(),
    )

/**
 * Imports the staged index of a commit. An earlier attempt can have finished it, and another command can have made a
 * workspace or saved an index since the plan.
 */
private fun BaselineInstallation.install(request: BaselineRequest.Import): BaselineImport {
    val archive = request.document
    val source =
        when (val read = readIndexLibraries(archive, request.expandedBytes)) {
            is Refinement.Rejected -> return importAnswer(BaselineImportOutcome.REJECTED, read.failure.name)
            is Refinement.Refined -> read.value.manifest.source
        }
    if (source.project != null) return importAnswer(BaselineImportOutcome.REJECTED, "HOLDS_A_GRADLE_MODEL")
    return when {
        snapshots().holds(snapshotKey(), source) ->
            importAnswer(BaselineImportOutcome.INSTALLED, "INSTALLED", source.donor)
        else ->
            when (val seeding = committedSeeding(store, root, snapshotKey())) {
                is Refinement.Rejected -> importAnswer(BaselineImportOutcome.BUSY, seeding.failure.name)
                is Refinement.Refined ->
                    when (seeding.value) {
                        BaselineSeeding.WORKSPACE_EXISTS,
                        BaselineSeeding.SNAPSHOT_OCCUPIED ->
                            importAnswer(BaselineImportOutcome.DISPLACED, seeding.value.name)
                        BaselineSeeding.OPEN ->
                            baselineImport(
                                importWorkspaceIndex(
                                    store = store,
                                    runtime = product.runtime,
                                    gradleHome = target.gradleHome,
                                    input = archive,
                                    terms = IndexImportTerms(ExistingSnapshot.KEEP, request.expandedBytes),
                                )
                            )
                    }
            }
    }
}

private fun importAnswer(outcome: BaselineImportOutcome, detail: String, donor: String = "") =
    BaselineImport(schemaVersion = BASELINE_SCHEMA_VERSION, outcome = outcome, donor = donor, detail = detail)

internal fun baselineImport(outcome: WorkspaceIndexImport): BaselineImport =
    when (outcome) {
        is WorkspaceIndexImport.Installed ->
            importAnswer(BaselineImportOutcome.INSTALLED, indexImportFailure(outcome), outcome.donor)
        WorkspaceIndexImport.Busy -> importAnswer(BaselineImportOutcome.BUSY, indexImportFailure(outcome))
        WorkspaceIndexImport.Occupied ->
            importAnswer(BaselineImportOutcome.DISPLACED, BaselineSeeding.SNAPSHOT_OCCUPIED.name)
        is WorkspaceIndexImport.Mismatched,
        is WorkspaceIndexImport.NotFound,
        is WorkspaceIndexImport.Defective,
        is WorkspaceIndexImport.StoreRejected ->
            importAnswer(BaselineImportOutcome.REJECTED, indexImportFailure(outcome))
    }

@Suppress("ThrowsCount")
internal fun BaselineInstallation.compose(document: String): WorkspaceBaselineManifest {
    val production =
        try {
            managementJson.decodeFromString<BaselineProduction>(document)
        } catch (_: SerializationException) {
            throw ManagementRejected("baseline-protocol", "invalid production")
        }
    val declared =
        when (gradle) {
            is GradleWrapper.Declared -> gradle
            GradleWrapper.Undeclared -> throw ManagementRejected("baseline", "GRADLE_WRAPPER_REQUIRED")
        }
    val inputs = buildInputDigest(root) ?: throw ManagementRejected("baseline", "BUILD_INPUTS_UNAVAILABLE")
    requirePortableIndex(production, declared)
    val manifest =
        WorkspaceBaselineManifest(
            producer = BaselineProducer(product.record.version, product.record.sourceRevision),
            source = production.source,
            storage = target.storage,
            indexFormat = WorkspaceBaselineManifest.INDEX_FORMAT,
            paths = BaselinePaths(target.storeRoot.toString(), target.gradleHome.toString()),
            gradle = BaselineGradle(declared.version, declared.url),
            buildInputs = inputs.hex,
            blobs = production.blobs,
        )
    // The producer applies the consumer's admission, so it never publishes a manifest that every consumer refuses.
    return when (val admitted = admitBaseline(managementJson.encodeToString(manifest))) {
        is Refinement.Refined -> admitted.value.manifest
        is Refinement.Rejected -> throw ManagementRejected("baseline-protocol", admitted.failure.name)
    }
}

/** The index must be of this machine, hold no private Gradle model, and name only archives that the baseline has. */
@Suppress("ThrowsCount")
private fun BaselineInstallation.requirePortableIndex(
    production: BaselineProduction,
    gradle: GradleWrapper.Declared,
) {
    val index =
        when (val read = readIndexLibraries(root.resolve(production.index))) {
            is Refinement.Rejected -> throw ManagementRejected("baseline-index", read.failure.name)
            is Refinement.Refined -> read.value
        }
    if (index.manifest.target != target) throw ManagementRejected("baseline-index", "OTHER_MACHINE")
    if (index.manifest.source.project != null) throw ManagementRejected("baseline-index", "HOLDS_A_GRADLE_MODEL")
    when (val coverage = libraryCoverage(index.stamps, production.blobs.map { it.kind }, gradle)) {
        LibraryCoverage.Complete -> Unit
        LibraryCoverage.Unrecorded -> throw ManagementRejected("baseline-index", "ARCHIVES_NOT_RECORDED")
        is LibraryCoverage.Missing ->
            throw ManagementRejected(
                "baseline-index",
                "UNCOVERED_ARCHIVES (${coverage.archives.size}); no component holds these indexed files:\n  " +
                    coverage.archives.take(MAXIMUM_NAMED_ARCHIVES).joinToString("\n  "),
            )
    }
}

internal fun gradleWrapper(root: Path): GradleWrapper =
    try {
        val file = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        val text = readBoundedFile(file, MAXIMUM_WRAPPER_BYTES).orEmpty()
        val properties = Properties().apply { load(StringReader(text)) }
        GradleWrapper.of(properties.getProperty("distributionUrl").orEmpty())
    } catch (_: IllegalArgumentException) {
        // A malformed \u escape: Gradle's own wrapper cannot read this file either.
        GradleWrapper.Undeclared
    }

private fun boundedDocument(path: Path): String =
    readBoundedFile(path, WorkspaceBaselineManifest.MAXIMUM_BYTES)
        ?: throw ManagementRejected("baseline-protocol", "unreadable document")

private const val MAXIMUM_WRAPPER_BYTES = 64L shl 10
private const val MAXIMUM_NAMED_ARCHIVES = 10
