package io.github.amichne.kast.distribution.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/**
 * The Gradle home archives that a stopped Host had indexed, identified by content. At export each file still had the
 * length and modification time of its VFS record, so its bytes are the bytes IntelliJ indexed. A recipient whose file
 * has the same bytes can give the copied VFS record its own modification time. IntelliJ then reuses the indexes of that
 * archive. Paths are relative to the Gradle home and separate names with `/`.
 */
@Serializable
data class GradleLibraryStamps(
    val files: List<GradleLibraryFile>,
    @Required @EncodeDefault val schemaVersion: Int = SCHEMA_VERSION,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1

        /** The artifact entry that carries the table, beside the index manifest. */
        const val ENTRY: String = "kast-library-stamps.json"

        const val MAXIMUM_BYTES: Int = 32 * 1024 * 1024
        const val MAXIMUM_FILES: Int = 200_000
    }
}

@Serializable data class GradleLibraryFile(val path: String, val bytes: Long, val sha256: String)

/** What export recorded. Counts only, so the report never names a path. */
@Serializable
data class GradleLibraryStampRecording(
    /** Archives whose file matched its VFS record and whose digest the table holds. */
    val recorded: Int,
    /** Archives whose file was absent or differed from its VFS record. The table omits them. */
    val stale: Int,
)

/** What import did with each archive of the recipient's VFS copy that the table names. */
@Serializable
data class GradleLibraryStampRestoration(
    /** Same bytes under another time: the record now has the recipient's time. */
    val restored: Int,
    /** The record already had the recipient's time. */
    val current: Int,
    /** Other bytes or another length: the record keeps the producer's time, so IntelliJ indexes the file again. */
    val changed: Int,
    /** No regular file at that path. Gradle can still create it. */
    val absent: Int,
)

/** What the export of a baseline did with each file record beneath the directories that it packs. */
@Serializable
data class GradleLibraryContentTimes(
    /** The file matched its record, which now has the time that the bytes give. */
    val settled: Int,
    /** The file was absent or differed from its record. The record keeps its time, so IntelliJ sees the change. */
    val stale: Int,
)
