package io.github.amichne.kast.distribution.contract.gradle

import java.nio.file.Path
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/**
 * A stopped sibling's imported Gradle model, copied into a new workspace's system directory before its first Host
 * starts. The copied files still name the donor's root [from]. Before the project opens, the Host moves every listed
 * file to [to] and consumes this record, or deletes the files when it cannot move them. [files] are relative to the
 * system directory. The Host decides with its own input comparison whether the moved model is current.
 */
@Serializable
data class GradleModelRelocationRecord(
    val from: String,
    val to: String,
    val files: List<String>,
    @Required @EncodeDefault val schemaVersion: Int = SCHEMA_VERSION,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
        const val FILE_NAME: String = "kast-gradle-model-relocation.json"

        /** The record lives directly in the Host's system directory, beside the project storage it names. */
        fun path(system: Path): Path = system.resolve(FILE_NAME)
    }
}
