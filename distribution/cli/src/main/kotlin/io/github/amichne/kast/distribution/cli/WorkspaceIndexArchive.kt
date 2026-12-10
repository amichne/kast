package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/*
 * The ZIP form of a portable index: writing it atomically, reading its manifest first, and extracting only admitted
 * index storage entries into a staged snapshot. [WorkspaceIndexArtifact.kt] owns what the bytes mean.
 */

internal enum class IndexArtifactWrite {
    WRITTEN,
    UNWRITABLE,
}

/** Writes beside [output] and renames, so [output] is either absent, the previous file, or a complete artifact. */
internal fun writeIndexArtifact(
    manifest: WorkspaceIndexManifest,
    system: Path,
    files: List<Path>,
    output: Path,
): IndexArtifactWrite {
    val partial = output.resolveSibling(".${output.fileName}.${UUID.randomUUID()}.partial")
    return try {
        ZipOutputStream(BufferedOutputStream(Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW))).use { zip
            ->
            zip.putNextEntry(ZipEntry(WorkspaceIndexManifest.ENTRY))
            zip.write(containerJson.encodeToString(manifest).toByteArray())
            zip.closeEntry()
            files.forEach { path -> writeStorageEntry(zip, system, path) }
        }
        Files.move(partial, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        IndexArtifactWrite.WRITTEN
    } catch (_: IOException) {
        Files.deleteIfExists(partial)
        IndexArtifactWrite.UNWRITABLE
    }
}

/** Writes one selected path of `system` as a directory entry or a file entry with its bytes. */
private fun writeStorageEntry(zip: ZipOutputStream, system: Path, path: Path) {
    val name = "system/" + system.relativize(path).joinToString("/")
    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
        zip.putNextEntry(ZipEntry("$name/"))
    } else {
        zip.putNextEntry(ZipEntry(name))
        Files.copy(path, zip)
    }
    zip.closeEntry()
}

/** Reading the artifact and writing the store fail for different reasons, so they stay apart. */
internal sealed interface IndexExtraction {
    data class Defect(val defect: IndexArtifactDefect) : IndexExtraction

    data class Store(val failure: ContainerFailure) : IndexExtraction
}

private sealed interface ArtifactEntry {
    data class Next(val entry: ZipEntry) : ArtifactEntry

    data object End : ArtifactEntry
}

private fun nextEntry(zip: ZipInputStream): Refinement<ArtifactEntry, IndexArtifactDefect> =
    try {
        Refinement.Refined(zip.nextEntry?.let(ArtifactEntry::Next) ?: ArtifactEntry.End)
    } catch (_: IOException) {
        Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
    }

internal fun readIndexManifest(zip: ZipInputStream): Refinement<AdmittedIndexManifest, IndexArtifactDefect> {
    val first =
        when (val next = nextEntry(zip)) {
            is Refinement.Rejected -> return next
            is Refinement.Refined -> next.value
        }
    when (first) {
        ArtifactEntry.End -> return Refinement.Rejected(IndexArtifactDefect.MANIFEST_MISSING)
        is ArtifactEntry.Next ->
            if (first.entry.name != WorkspaceIndexManifest.ENTRY)
                return Refinement.Rejected(IndexArtifactDefect.MANIFEST_MISSING)
    }
    val bytes =
        try {
            zip.readNBytes(MAXIMUM_MANIFEST_BYTES + 1)
        } catch (_: IOException) {
            return Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
        }
    if (bytes.size > MAXIMUM_MANIFEST_BYTES) return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    val manifest =
        try {
            containerJson.decodeFromString<WorkspaceIndexManifest>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: SerializationException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        } catch (_: IllegalArgumentException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        } catch (_: CharacterCodingException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        }
    return admitIndexManifest(manifest)
}

/** Writes each admitted entry beneath the private `system` directory of a staged snapshot. */
internal fun extractIndexStorage(zip: ZipInputStream, system: Path): Refinement<Unit, IndexExtraction> {
    val staging = system.parent
    var entries = 0L
    while (true) {
        val entry =
            when (val next = nextEntry(zip)) {
                is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Defect(next.failure))
                is Refinement.Refined ->
                    when (val read = next.value) {
                        ArtifactEntry.End -> break
                        is ArtifactEntry.Next -> read.entry
                    }
            }
        if (++entries > MAXIMUM_PROFILE_FILES)
            return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.CAPACITY_EXCEEDED))
        when (val extracted = extractEntry(zip, staging, entry)) {
            is Refinement.Rejected -> return extracted
            is Refinement.Refined -> Unit
        }
    }
    return if (WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) })
        Refinement.Refined(Unit)
    else Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.STORAGE_INCOMPLETE))
}

/** Admits [entry]'s name and writes it under [staging]; a repeated file entry is rejected, not overwritten. */
private fun extractEntry(zip: ZipInputStream, staging: Path, entry: ZipEntry): Refinement<Unit, IndexExtraction> {
    val admitted =
        when (val path = IndexEntryPath.admit(entry.name)) {
            is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Defect(path.failure))
            is Refinement.Refined -> path.value
        }
    val target = admitted.segments.fold(staging, Path::resolve)
    if (Files.exists(target, NOFOLLOW_LINKS) && !(admitted.directory && Files.isDirectory(target, NOFOLLOW_LINKS)))
        return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.ENTRY_REJECTED))
    return writeEntry(zip, target, admitted.directory)
}

private fun writeEntry(zip: ZipInputStream, target: Path, directory: Boolean): Refinement<Unit, IndexExtraction> {
    val created = containerFiles {
        Files.createDirectories(if (directory) target else target.parent, privateDirectory)
        if (!directory) Files.createFile(target, privateFile)
        Refinement.Refined(Unit)
    }
    when (created) {
        is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Store(created.failure))
        is Refinement.Refined -> if (directory) return created
    }
    // Store effects fail inside containerFiles; only reading the artifact is caught in the copy itself.
    return when (val copied = containerFiles { Refinement.Refined(copyEntry(zip, target)) }) {
        is Refinement.Rejected -> Refinement.Rejected(IndexExtraction.Store(copied.failure))
        is Refinement.Refined -> copied.value
    }
}

private fun copyEntry(zip: ZipInputStream, target: Path): Refinement<Unit, IndexExtraction> {
    Files.newOutputStream(target, StandardOpenOption.WRITE).use { output ->
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val count =
                try {
                    zip.read(buffer)
                } catch (_: IOException) {
                    return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.UNREADABLE))
                }
            if (count < 0) return Refinement.Refined(Unit)
            output.write(buffer, 0, count)
        }
    }
}

/** One admitted entry path: `system`, a seed storage directory, then plain names. */
internal class IndexEntryPath private constructor(val segments: List<String>, val directory: Boolean) {
    companion object {
        fun admit(name: String): Refinement<IndexEntryPath, IndexArtifactDefect> {
            val directory = name.endsWith("/")
            val segments = name.removeSuffix("/").split('/')
            val valid =
                segments.size >= 2 &&
                    segments[0] == "system" &&
                    segments[1] in WORKSPACE_SEED_STORAGE &&
                    segments.all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it && '\u0000' !in it }
            return if (valid) Refinement.Refined(IndexEntryPath(segments, directory))
            else Refinement.Rejected(IndexArtifactDefect.ENTRY_REJECTED)
        }
    }
}

private val privateDirectory = PosixFilePermissions.asFileAttribute(containerDirectoryMode)
private val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
private const val MAXIMUM_MANIFEST_BYTES = 64 * 1024
private const val COPY_BUFFER_BYTES = 64 * 1024
