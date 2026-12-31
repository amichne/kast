package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream

/** What an index archive records about its machine and the Gradle home archives that it read. */
internal class IndexLibraries(val manifest: AdmittedIndexManifest, val stamps: ArtifactLibraryStamps)

/** Reads the two tables of an index archive and skips its storage. */
internal fun readIndexLibraries(
    archive: Path,
    expandedBytes: Long = Long.MAX_VALUE,
): Refinement<IndexLibraries, IndexArtifactDefect> {
    val stream =
        try {
            boundedZip(Files.newInputStream(archive).buffered(), expandedBytes)
        } catch (_: IOException) {
            return Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
        }
    return stream.use { zip ->
        when (val manifest = readIndexManifest(zip)) {
            is Refinement.Rejected -> manifest
            is Refinement.Refined ->
                when (val stamps = findLibraryStamps(zip)) {
                    is Refinement.Rejected -> stamps
                    is Refinement.Refined -> Refinement.Refined(IndexLibraries(manifest.value, stamps.value))
                }
        }
    }
}

private fun findLibraryStamps(zip: ZipInputStream): Refinement<ArtifactLibraryStamps, IndexArtifactDefect> {
    while (true) {
        val next =
            when (val read = nextEntry(zip)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        when (next) {
            ArtifactEntry.End -> return Refinement.Refined(ArtifactLibraryStamps.Absent)
            is ArtifactEntry.Next ->
                if (next.entry.name == GradleLibraryStamps.ENTRY)
                    return readStampEntry(zip, ArtifactLibraryStamps.Absent)
        }
    }
}
