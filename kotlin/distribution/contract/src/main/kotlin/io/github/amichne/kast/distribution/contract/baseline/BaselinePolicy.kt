package io.github.amichne.kast.distribution.contract.baseline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which reference a consumer accepts. */
@Serializable
enum class BaselineTrust {
    /** Only a reference with `@sha256:`. A reviewed change in the repository then selects the bytes. */
    @SerialName("digest-pin") DIGEST_PIN,

    /** A tag also. Whoever can write to the registry then selects the bytes. */
    @SerialName("registry") REGISTRY,
}

/**
 * The declaration whose resolution proves that a prepared workspace answers. [file] is relative to the Gradle root.
 * Both are empty when the policy names none.
 */
@Serializable data class BaselineReadiness(val name: String, val file: String)

/**
 * `kast-baseline.json` at the Gradle root: what one repository declares about its baseline. It holds no credential, no
 * mode and no personal setting, because every user of the repository shares it.
 */
@Serializable
data class BaselinePolicy(
    val schemaVersion: Int,
    /** The reference that a consumer restores, or an empty string. */
    val baseline: String = "",
    val trust: BaselineTrust = BaselineTrust.DIGEST_PIN,
    /** Gradle tasks that the producer runs before it opens the workspace. */
    val prepare: List<String> = emptyList(),
    /** Gradle tasks that make generated sources. A consumer runs them again; a baseline never holds their output. */
    val generate: List<String> = emptyList(),
    val readiness: BaselineReadiness = BaselineReadiness("", ""),
    /** The heap of the workspace Host. Zero keeps the product default. */
    val hostHeapMib: Int = 0,
    /**
     * Whether a baseline holds the Gradle model of the import, which a consumer uses only for the files that the import
     * read. The model names repository addresses, task descriptions and compiler arguments, so a repository asks for
     * it.
     */
    val gradleModel: Boolean = false,
    /**
     * Whether a baseline holds the local build cache of Gradle. Its entries are the outputs of tasks, such as the
     * compiled classes of the repository, so a repository asks for it.
     */
    val gradleBuildCache: Boolean = false,
    /** How many verified revisions a publisher keeps. */
    val retain: Int = DEFAULT_RETAINED,
) {
    companion object {
        const val DEFAULT_RETAINED = 5
        const val FILE = "kast-baseline.json"
    }
}

/** A [BaselinePolicy] with every default applied, as Go reads it. */
@Serializable
data class BaselineSettings(
    val baseline: String,
    val trust: BaselineTrust,
    val prepare: List<String>,
    val generate: List<String>,
    val readiness: BaselineReadiness,
    val hostHeapMib: Int,
    val gradleModel: Boolean,
    val gradleBuildCache: Boolean,
)
