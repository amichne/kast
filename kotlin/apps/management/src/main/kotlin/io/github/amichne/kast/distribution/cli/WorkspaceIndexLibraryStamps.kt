package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.GradleLibraryContentTimes
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRecording
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRestoration
import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/*
 * Carry the content digests of indexed Gradle home archives from export to import. IntelliJ indexes an archive again
 * when its time differs from the VFS record, and two machines rarely share those times.
 * [WorkspaceIndexArchive.kt] owns the artifact entries and the VFS record copies.
 */

/** What an exported index holds: the storage of [scope], with [times] in its library records. */
internal data class IndexExportTerms(
    val scope: WorkspaceSeedScope = WorkspaceSeedScope.INDEX,
    val times: ExportedLibraryTimes = ExportedLibraryTimes.AsOnDisk,
)

/** Which time each library record of an exported index has. */
internal sealed interface ExportedLibraryTimes {
    /** The time of the file on this machine. */
    data object AsOnDisk : ExportedLibraryTimes

    /** The time that the bytes of a file give, for each file beneath these directories of the Gradle home. */
    data class OfContent(val directories: List<String>) : ExportedLibraryTimes
}

/**
 * Records the digests of the Gradle home archives that still match the detached VFS copy, and adds the table as one
 * entry. A recipient with the same bytes can then keep their indexes. The records get their exported [times] after it,
 * because the table takes only a file with the time of its record. A failure rejects the whole export.
 */
internal fun writeLibraryStamps(
    container: AdmittedContainer,
    copy: Path,
    times: ExportedLibraryTimes,
    zip: ZipOutputStream,
): Boolean {
    val table = copy.resolve(GradleLibraryStamps.ENTRY)
    val recording =
        decodeToolReport<GradleLibraryStampRecording>(
            runRecordsTool(
                container.runtime,
                container.home,
                STAMP_TOOL,
                listOf("record", copy.toString(), container.gradleHome.toString()),
                STAMP_SECONDS,
            )
        )
    return when (recording) {
        is Refinement.Rejected -> refusedByTool(recording.failure)
        is Refinement.Refined -> {
            System.err.println(containerJson.encodeToString(LibraryStampRecordProgress(recording.value)))
            writeStorageFile(zip, GradleLibraryStamps.ENTRY, table)
            when (times) {
                ExportedLibraryTimes.AsOnDisk -> true
                is ExportedLibraryTimes.OfContent -> settleLibraryTimes(container, copy, times)
            }
        }
    }
}

private fun settleLibraryTimes(
    container: AdmittedContainer,
    copy: Path,
    times: ExportedLibraryTimes.OfContent,
): Boolean {
    val settled =
        decodeToolReport<GradleLibraryContentTimes>(
            runRecordsTool(
                runtime = container.runtime,
                home = container.home,
                tool = STAMP_TOOL,
                arguments = listOf("content", copy.toString(), container.gradleHome.toString()) + times.directories,
                seconds = STAMP_SECONDS,
            )
        )
    return when (settled) {
        is Refinement.Rejected -> refusedByTool(settled.failure)
        is Refinement.Refined -> {
            System.err.println(containerJson.encodeToString(LibraryContentTimeProgress(settled.value)))
            true
        }
    }
}

/** Says why the storage tool gave no report. The caller then rejects its copy of the records. */
private fun refusedByTool(failure: StampToolFailure): Boolean {
    System.err.println(containerJson.encodeToString(LibraryStampToolRefusal(failure)))
    return false
}

/**
 * Gives the staged VFS records the recipient's modification time for each Gradle home archive whose bytes match the
 * producer's digest. Any failure leaves the producer's times, so IntelliJ indexes those archives again.
 */
internal fun restoreLibraryStamps(
    runtime: AdmittedContainerRuntime,
    system: Path,
    gradleHome: Path,
    stamps: ArtifactLibraryStamps,
): LibraryStampRestore {
    val table =
        when (stamps) {
            ArtifactLibraryStamps.Absent -> return LibraryStampRestore.Absent
            is ArtifactLibraryStamps.Present -> stamps.table
        }
    if (!Files.isDirectory(gradleHome, NOFOLLOW_LINKS)) return LibraryStampRestore.GradleHomeAbsent
    var restored: LibraryStampRestore = LibraryStampRestore.Unavailable
    val _ =
        withRecordsCopy(runtime, system) { copy ->
            val file = copy.resolve(GradleLibraryStamps.ENTRY)
            Files.write(file, containerJson.encodeToString(table).toByteArray(), StandardOpenOption.CREATE_NEW)
            val restoration =
                decodeToolReport<GradleLibraryStampRestoration>(
                    runRecordsTool(
                        runtime,
                        copy,
                        STAMP_TOOL,
                        listOf("restore", copy.toString(), gradleHome.toString()),
                        STAMP_SECONDS,
                    )
                )
            when (restoration) {
                is Refinement.Rejected -> refusedByTool(restoration.failure)
                is Refinement.Refined -> {
                    Files.move(
                        copy.resolve(RECORDS_FILE),
                        system.resolve(VFS_RECORDS),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    restored = LibraryStampRestore.Restored(restoration.value)
                    true
                }
            }
        }
    System.err.println(containerJson.encodeToString(LibraryStampRestoreProgress(restored)))
    return restored
}

/** Why the storage tool of the IDE gave no report. */
internal enum class StampToolFailure {
    NOT_RUN,
    ENDED_WITH_FAILURE,
    REPORT_UNREADABLE,
}

private inline fun <reified T> decodeToolReport(observation: ProcessObservation): Refinement<T, StampToolFailure> =
    when (observation) {
        ProcessObservation.Unavailable -> Refinement.Rejected(StampToolFailure.NOT_RUN)
        is ProcessObservation.Exited ->
            if (observation.code != 0) Refinement.Rejected(StampToolFailure.ENDED_WITH_FAILURE)
            else
                try {
                    Refinement.Refined(containerJson.decodeFromString<T>(observation.output.trim()))
                } catch (_: SerializationException) {
                    Refinement.Rejected(StampToolFailure.REPORT_UNREADABLE)
                } catch (_: IllegalArgumentException) {
                    Refinement.Rejected(StampToolFailure.REPORT_UNREADABLE)
                }
    }

/** Whether an artifact carried a library stamp table. Older artifacts have none. */
internal sealed interface ArtifactLibraryStamps {
    data object Absent : ArtifactLibraryStamps

    data class Present(val table: GradleLibraryStamps) : ArtifactLibraryStamps
}

/** What import did with an artifact's library stamp table. */
@Serializable
internal sealed interface LibraryStampRestore {
    /** The artifact has no table, so every record keeps the producer's times. */
    @Serializable @SerialName("ABSENT") data object Absent : LibraryStampRestore

    /** Nothing to compare yet. Every record keeps the producer's times. */
    @Serializable @SerialName("GRADLE_HOME_ABSENT") data object GradleHomeAbsent : LibraryStampRestore

    @Serializable
    @SerialName("RESTORED")
    data class Restored(val restoration: GradleLibraryStampRestoration) : LibraryStampRestore

    /** The IDE's storage tool failed. Every record keeps the producer's times. */
    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : LibraryStampRestore
}

@Serializable
private data class LibraryStampRecordProgress(
    val result: GradleLibraryStampRecording,
    @Required val event: String = "kast_index_library_stamps_recorded",
)

@Serializable
private data class LibraryStampToolRefusal(
    val failure: StampToolFailure,
    @Required val event: String = "kast_index_library_tool_refused",
)

@Serializable
private data class LibraryContentTimeProgress(
    val result: GradleLibraryContentTimes,
    @Required val event: String = "kast_index_library_times_settled",
)

@Serializable
private data class LibraryStampRestoreProgress(
    val result: LibraryStampRestore,
    @Required val event: String = "kast_index_library_stamps_restored",
)

/** Reads the one stamp table that an artifact may carry. A second table rejects the artifact. */
internal fun readStampEntry(
    zip: ZipInputStream,
    stamps: ArtifactLibraryStamps,
): Refinement<ArtifactLibraryStamps, IndexArtifactDefect> =
    when (stamps) {
        is ArtifactLibraryStamps.Present -> Refinement.Rejected(IndexArtifactDefect.ENTRY_REJECTED)
        ArtifactLibraryStamps.Absent ->
            when (val read = readLibraryStamps(zip)) {
                is Refinement.Rejected -> Refinement.Rejected(read.failure)
                is Refinement.Refined -> Refinement.Refined(ArtifactLibraryStamps.Present(read.value))
            }
    }

/** Decodes a bounded table whose paths stay beneath the Gradle home. The Host checks the table and each file again. */
private fun readLibraryStamps(zip: ZipInputStream): Refinement<GradleLibraryStamps, IndexArtifactDefect> {
    val bytes =
        try {
            zip.readNBytes(GradleLibraryStamps.MAXIMUM_BYTES + 1)
        } catch (_: IOException) {
            return Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
        }
    val table = if (bytes.size > GradleLibraryStamps.MAXIMUM_BYTES) null else decodeLibraryStamps(bytes)
    return if (table != null && admissible(table)) Refinement.Refined(table)
    else Refinement.Rejected(IndexArtifactDefect.LIBRARY_STAMPS_INVALID)
}

private fun decodeLibraryStamps(bytes: ByteArray): GradleLibraryStamps? =
    try {
        containerJson.decodeFromString<GradleLibraryStamps>(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: CharacterCodingException) {
        null
    }

private fun admissible(table: GradleLibraryStamps): Boolean =
    table.schemaVersion == GradleLibraryStamps.SCHEMA_VERSION &&
        table.files.size <= GradleLibraryStamps.MAXIMUM_FILES &&
        table.files.distinctBy { it.path }.size == table.files.size &&
        table.files.all { file ->
            file.bytes >= 0 && productDigest(file.sha256) && file.path.split('/').all { IndexEntryPath.plainName(it) }
        }

private const val STAMP_TOOL = "io.github.amichne.kast.runtime.hosted.lifecycle.WorkspaceLibraryStamps"

/** Reading every indexed Gradle archive once can take minutes on a slow disk. */
private const val STAMP_SECONDS = 600L
