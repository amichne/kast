package io.github.amichne.kast.distribution.contract.gradle

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a Host saved about its last import, by the names of the IDE's project properties. The Host decides from these
 * values whether a model is current, so a model that moves to another workspace or into an archive needs all of them.
 */
@Serializable
data class SavedGradleImport(
    @SerialName(IDENTITY) val identity: String,
    /** The digest of the build logic. Absent when the import can have read another content, and in an older model. */
    @SerialName(BUILD_LOGIC) @EncodeDefault(EncodeDefault.Mode.NEVER) val buildLogic: String? = null,
    /** The files that the build read, which [buildLogic] covers. Only the Host reads this value. */
    @SerialName(BUILD_READS) @EncodeDefault(EncodeDefault.Mode.NEVER) val buildReads: String? = null,
    /** A [CheckoutEvidence] of the import. Absent unless the policy of the repository asks for a model that travels. */
    @SerialName(CHECKOUT) @EncodeDefault(EncodeDefault.Mode.NEVER) val checkout: String? = null,
    /**
     * The value of [checkout], which an archive has here. The Host that opens such a model compares it with its own
     * checkout once, because the archive can be of another revision.
     */
    @SerialName(ARCHIVED) @EncodeDefault(EncodeDefault.Mode.NEVER) val archived: String? = null,
) {
    companion object {
        const val IDENTITY: String = "kast.managed.gradle.import.v1"
        const val BUILD_LOGIC: String = "kast.managed.gradle.build-logic.v1"
        const val BUILD_READS: String = "kast.managed.gradle.build-reads.v1"
        const val CHECKOUT: String = "kast.managed.gradle.checkout.v1"
        const val ARCHIVED: String = "kast.managed.gradle.archived.v1"
    }
}

/**
 * The checkout that an import read. [digest] covers every file that a build script can read, and only the directories
 * of Kotlin and Java source. [generatedSources] are the source roots in build output that held source after the import.
 * The Host that uses the model writes [libraries] into its own checkout.
 */
@Serializable
data class ImportedCheckoutRecord(
    val digest: String,
    val generatedSources: List<String>,
    val privateContent: PrivateModelContent,
    val libraries: List<ImportedLibrary>,
)

/** What a model holds that must not leave the machine, as far as Kast can recognize it. */
@Serializable
enum class PrivateModelContent {
    NONE,

    /** The address of a repository has a user name, a password or a query. */
    REPOSITORY_CREDENTIALS,

    /** A plugin of the build gave the IDE run configurations, which have the environment of a program. */
    RUN_CONFIGURATIONS,
}

/** Which checkout an import read. */
@Serializable
sealed interface CheckoutEvidence {
    @Serializable @SerialName("KNOWN") data class Known(val imported: ImportedCheckoutRecord) : CheckoutEvidence

    /** A file changed during the import, or could not be read, so no checkout is known to be the same. */
    @Serializable @SerialName("UNKNOWN") data object Unknown : CheckoutEvidence
}
