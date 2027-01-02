package io.github.amichne.kast.distribution.contract.baseline

import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The version of every baseline document but the manifest. A reader admits only its own version. */
const val BASELINE_SCHEMA_VERSION: Int = 1

/** One independently transferred part of a workspace baseline. */
@Serializable
enum class BaselineComponentKind {
    GRADLE_DISTRIBUTION,
    GRADLE_MODULES,
    GRADLE_GENERATED_JARS,

    /** The JDKs that Gradle downloaded for the toolchains of a build. */
    GRADLE_JDKS,
    GRADLE_TRANSFORMS,

    /** The task outputs that Gradle saved for builds with `org.gradle.caching=true`. */
    GRADLE_BUILD_CACHE,
    WORKSPACE_INDEX,
}

/**
 * One blob. [bytes], [expandedBytes] and [entries] are exact, so a reader stops at the first excess. [content] digests
 * the paths, modes and bytes without modification times, so two productions of the same files have one value.
 */
@Serializable
data class BaselineBlob(
    val kind: BaselineComponentKind,
    val digest: String,
    val bytes: Long,
    val expandedBytes: Long,
    val entries: Long,
    val content: String,
)

/** Why one component cannot be used on this machine. */
@Serializable
enum class BaselineMismatch {
    PLATFORM,
    IDE_DISTRIBUTION,
    INDEX_FORMAT,
    STORE_ROOT,
    GRADLE_HOME,
    GRADLE_DISTRIBUTION,
    GRADLE_VERSION,

    /** The component's path already exists in the Gradle home. Existing files are never merged or replaced. */
    TARGET_OCCUPIED,

    /** The checkout has a Kast workspace, and a workspace takes an index only when it is created. */
    WORKSPACE_EXISTS,

    /** This machine already saved an index for new workspaces. An import would replace it. */
    SNAPSHOT_OCCUPIED,

    /** This component needs another one that was rejected. */
    REQUIREMENT_UNMET,
}

/** A mismatch with the value that the baseline records and the value of this machine. */
@Serializable data class BaselineRejection(val reason: BaselineMismatch, val baseline: String, val local: String)

/** An empty [rejections] means that the component fits. It is useless without each component of [requires]. */
@Serializable
data class BaselineCandidate(
    val blob: BaselineBlob,
    val requires: List<BaselineComponentKind>,
    val rejections: List<BaselineRejection>,
)

/** Whether the Gradle build files of the checkout are those of the producer. A change never rejects a component. */
@Serializable
enum class BaselineBuildInputs {
    CURRENT,
    CHANGED,

    /** The checkout has too many directories, or a build file could not be read. */
    UNKNOWN,
}

@Serializable data class BaselineSource(val repository: String, val revision: String)

/** What this machine and checkout need from a baseline. The management CLI writes it, and Go reads it. */
@Serializable
data class BaselineWorkspace(
    val schemaVersion: Int,
    val root: String,
    val platform: String,
    val storeRoot: String,
    val gradleHome: String,
    val gradleVersion: String,
    /**
     * The installed Java that runs a Gradle build of Kast. It is the home that the Gradle import of the Host uses, once
     * this machine has that copy, so that one Gradle daemon serves both.
     */
    val javaHome: String,
    /** Every fact that a restored baseline depends on, as one text. A receipt applies while this text is equal. */
    val machine: String,
    /** Whether this checkout already has a Kast workspace. */
    val prepared: Boolean,
    /** The workspace whose saved index this checkout's workspace started from, or an empty string. */
    val seededFrom: String,
    /** Whether a new workspace here would find a saved index. */
    val seedable: Boolean,
    val settings: BaselineSettings,
)

@Serializable
enum class BaselineAssessmentOutcome {
    ASSESSED,

    /** Another version of Kast wrote the manifest. */
    UNSUPPORTED_VERSION,
    MANIFEST_INVALID,
}

/** The management CLI's decision about one manifest. Only [BaselineAssessmentOutcome.ASSESSED] has candidates. */
@Serializable
data class BaselineAssessment(
    val schemaVersion: Int,
    val outcome: BaselineAssessmentOutcome,
    val source: BaselineSource,
    val buildInputs: BaselineBuildInputs,
    val gradleVersion: String,
    /** Whether the index holds the Gradle model of the producer's import. */
    val gradleModel: Boolean,
    val candidates: List<BaselineCandidate>,
)

@Serializable
enum class BaselineImportOutcome {
    INSTALLED,

    /** Another command held the snapshot, and nothing was written. The same import can succeed later. */
    BUSY,

    /**
     * A workspace or another saved index appeared after the plan. It stays, and nothing was written. The detail is the
     * [BaselineMismatch].
     */
    DISPLACED,

    /** The archive is damaged, or belongs to another machine. */
    REJECTED,
}

/** What the import of a staged index did. [donor] is empty unless it was installed. */
@Serializable
data class BaselineImport(
    val schemaVersion: Int,
    val outcome: BaselineImportOutcome,
    val donor: String,
    val detail: String,
)

/** The blobs that Go packed. The management CLI adds the facts of the machine and writes the manifest. */
@Serializable
data class BaselineProduction(
    val schemaVersion: Int,
    val source: BaselineSource,
    val blobs: List<BaselineBlob>,
    /** The exported index archive. */
    val index: String,
)

/** How a consumer treats a baseline. */
@Serializable
enum class BaselineMode {
    @SerialName("auto") AUTO,
    @SerialName("required") REQUIRED,
    @SerialName("off") OFF,
}

/** What was observed about a baseline before the first write. */
@Serializable
enum class BaselineObservation {
    COMPATIBLE,
    PARTLY_COMPATIBLE,
    INCOMPATIBLE,
    ALREADY_RESTORED,
    DISABLED,
    NOT_CONFIGURED,
    UNREACHABLE,
    NOT_FOUND,
    ACCESS_DENIED,
    LAYOUT_ABSENT,
    UNSUPPORTED_VERSION,
    UNPINNED,
    DIGEST_MISMATCH,
    MANIFEST_INVALID,

    /** The import refused the index. Nothing of the baseline remains. */
    INDEX_REJECTED,

    /** This machine could not store the baseline, so a cold start would fail also. */
    STORAGE_UNAVAILABLE,

    /** This machine holds another baseline, and nothing asked for a replacement. */
    ANOTHER_RESTORED,

    /** A replacement would delete a file that neither Gradle nor Kast provably wrote. */
    UNKNOWN_FILES,

    /** A Host or a Gradle daemon uses the files that a replacement would move. */
    IN_USE,
}

@Serializable
enum class BaselineDecision {
    RESTORE,

    /** The requested baseline takes the place of what this machine holds. */
    REPLACE,
    REUSE,

    /** The machine stays as it is, and the command continues. */
    KEEP,
    COLD,
    REFUSE,
}

/** The result of `kast baseline plan --json`. [transferBytes] counts only the components that fit. */
@Serializable
data class BaselinePlan(
    val schemaVersion: Int,
    val mode: BaselineMode,
    val reference: String,
    val decision: BaselineDecision,
    val observation: BaselineObservation,
    val detail: String,
    val transferBytes: Long,
    val digest: String? = null,
    val source: BaselineSource? = null,
    val buildInputs: BaselineBuildInputs? = null,
    val gradleModel: Boolean? = null,
    /** Present when the plan replaces what this machine holds, or says why it cannot. */
    val change: BaselineChange? = null,
    val candidates: List<BaselineCandidate>,
)

/** Records one completed restore. Resume reads this file and contacts no registry. */
@Serializable
data class BaselineReceipt(
    val schemaVersion: Int,
    /** Random, so that two restores of one baseline write different receipts. */
    val id: String,
    val reference: String,
    val digest: String,
    val source: BaselineSource,
    /** [BaselineWorkspace.machine] at the time of the restore. */
    val machine: String,
    /** The donor of the imported index, or an empty string when the restore had no index. */
    val donor: String,
    val restored: List<BaselineRestored>,
    val rejected: List<BaselineCandidate>,
    /** What earlier restores supplied and this one left in place. A receipt of an older Kast does not have it. */
    val earlier: List<BaselineRestored> = emptyList(),
) {
    companion object {
        /** The receipt's path beneath the store root. */
        const val PATH = "shared/baselines/receipt.json"
    }
}

/** One restored component. [target] is its absolute path, or an empty string for the index. */
@Serializable data class BaselineRestored(val blob: BaselineBlob, val target: String)

/** One rename of a complete component. Both paths are absolute and on one file system. */
@Serializable data class BaselineMove(val candidate: BaselineCandidate, val from: String, val to: String)

/** In which direction an interrupted commit continues. */
@Serializable
enum class BaselineJournalAction {
    /** Each target is absent, and a target that appears keeps its files. */
    RESTORE,

    /** Each target moves beneath [BaselineJournal.retired] before the staged component takes its place. */
    REPLACE,

    /** Each retired target returns to its place. */
    UNDO,
}

/**
 * What an interrupted commit must finish. It needs no record of progress: import accepts an index that it already
 * installed, and a move whose [BaselineMove.from] is absent was completed. [receipt] gains the result of each step.
 */
@Serializable
data class BaselineJournal(
    val schemaVersion: Int,
    /** The checkout that the restore was for. The process that finishes it can run in another one. */
    val workspace: String,
    val staging: String,
    /** The staged index archive. [BaselineMove.to] is empty, and so is the list when the restore has no index. */
    val index: List<BaselineMove>,
    val moves: List<BaselineMove>,
    val receipt: BaselineReceipt,
    val action: BaselineJournalAction = BaselineJournalAction.RESTORE,
    /** Where the replaced targets wait until the commit is complete, or an empty string for a restore. */
    val retired: String = "",
    /** The version that is part of two targets, or an empty string for a restore. */
    val gradleVersion: String = "",
    /** The Gradle home of the change, whatever the environment of a later command names. Empty for a restore. */
    val gradleHome: String = "",
) {
    companion object {
        /** The journal's path beneath the store root. While it exists, no workspace can be created. */
        const val PATH = "shared/baselines/journal.json"
    }
}

/** Whether the workspace of the checkout started from a saved index. */
@Serializable
enum class BaselineIndexUse {
    USED,

    /** An index was restored, and the workspace started without it. */
    NOT_USED,

    /** No index was restored. */
    NOT_RESTORED,
}

/**
 * The result of `kast workspace prepare --json`. [gradleHome] is where a Gradle build finds the restored files.
 * [javaHome] is the Java of the Gradle import of Kast. A build with that home and the same JVM options uses its daemon.
 */
@Serializable
data class BaselinePreparation(
    val schemaVersion: Int,
    val plan: BaselinePlan,
    val index: BaselineIndexUse,
    val gradleHome: String,
    val javaHome: String,
)

/** What a build reads and no component of a baseline holds, so that a baseline of it cannot be produced. */
@Serializable
enum class BaselineObstacle {
    /** The platform libraries of a native target are in the Kotlin/Native distribution, outside the Gradle home. */
    KOTLIN_NATIVE
}

/** The files of one provider class that the scans of a workspace saw and queued for indexing. */
@Serializable data class BaselineScan(val providers: Int, val scanned: Long, val queued: Long)

/**
 * What IntelliJ recorded about the indexing of one workspace. [unread] counts records that could not be read, so that a
 * change of their form is never taken for an empty queue.
 */
@Serializable
data class BaselineIndexing(
    val schemaVersion: Int,
    val scans: Int,
    val unread: Int,
    /** The libraries that a baseline has to supply. */
    val library: BaselineScan,
    /** The libraries that the Gradle import wrote into the checkout, which no baseline can hold. */
    val checkoutLibrary: BaselineScan,
    val jdk: BaselineScan,
    /** The providers with the most queued library and JDK files. */
    val queued: List<String>,
    /** Providers of a class that Kast does not know. Their work can be anything, so it is never accepted. */
    val unknown: List<String>,
    val obstacles: List<BaselineObstacle>,
    /** What the Host first decided about the Gradle model, in order. An import gives no decision. */
    val modelReuse: List<ManagedImportReuse>,
    /** The names of [UncomparedNames][io.github.amichne.kast.distribution.contract.gradle.UncomparedNames]. */
    val uncompared: List<String>,
)

/** The result of `kast baseline produce --json`. */
@Serializable
data class BaselineProduced(
    val schemaVersion: Int,
    val reference: String,
    val digest: String,
    val source: BaselineSource,
    val blobs: List<BaselineBlob>,
)
