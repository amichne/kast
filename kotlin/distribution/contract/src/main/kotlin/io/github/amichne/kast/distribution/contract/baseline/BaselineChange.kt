package io.github.amichne.kast.distribution.contract.baseline

import kotlinx.serialization.Serializable

/** A number of entries and the bytes of their files. */
@Serializable data class BaselineTally(val entries: Long, val bytes: Long)

/** A path beneath the Gradle home, and why Kast cannot say who wrote it. */
@Serializable data class BaselineUnknownPath(val path: String, val reason: String)

/** [paths] are the first ones in name order, and [total] counts all of them. */
@Serializable data class BaselineUnknownFiles(val total: Long, val paths: List<BaselineUnknownPath>)

@Serializable
enum class BaselineUserKind {
    HOST,
    GRADLE_DAEMON,
}

/** A process that uses the Gradle home, the directory of its project, and what is known about it. */
@Serializable data class BaselineUser(val kind: BaselineUserKind, val project: String, val detail: String)

/** What a replacement does with the state that this machine holds. */
@Serializable
data class BaselineChange(
    /** The digest of the restored baseline, or an empty string when no receipt names one. */
    val held: String,
    /** The components whose content is already here. They stay in place, and nothing is transferred for them. */
    val stays: List<BaselineComponentKind>,
    /** What Gradle downloaded. Each entry stays unless the new baseline supplies it. */
    val kept: BaselineTally,
    /** What the new baseline replaces, or Gradle makes again without the network. */
    val discarded: BaselineTally,
    val unknown: BaselineUnknownFiles,
    val users: List<BaselineUser>,
)

/** The processes that prevent a replacement. None of them belongs to this checkout after a request to stop its own. */
@Serializable data class BaselineVacancy(val schemaVersion: Int, val users: List<BaselineUser>)

@Serializable
enum class BaselineRetirementOutcome {
    RETIRED,

    /** The workspace is in use or could not be removed. It stays, and the same request can succeed later. */
    BUSY,
}

/** What became of the workspace of a checkout, so that the next one starts from the new index. */
@Serializable
data class BaselineRetirement(val schemaVersion: Int, val outcome: BaselineRetirementOutcome, val detail: String)
