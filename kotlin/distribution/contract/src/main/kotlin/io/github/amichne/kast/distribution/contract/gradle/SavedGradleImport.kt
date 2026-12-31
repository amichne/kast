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
) {
    companion object {
        const val IDENTITY: String = "kast.managed.gradle.import.v1"
        const val BUILD_LOGIC: String = "kast.managed.gradle.build-logic.v1"
    }
}
