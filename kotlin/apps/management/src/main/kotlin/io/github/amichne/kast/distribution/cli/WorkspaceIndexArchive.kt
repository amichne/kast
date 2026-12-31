package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import io.github.amichne.kast.kernel.Refinement
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/*
 * Write the ZIP atomically, read its manifest first and extract only admitted storage into a staged snapshot.
 * [WorkspaceIndexArtifact.kt] owns what the bytes mean.
 */

internal enum class IndexArtifactWrite {
    WRITTEN,
    UNWRITABLE,
    RECORDS_UNAVAILABLE,
}

/** Writes beside [output] and renames, so [output] is either absent, the previous file, or a complete artifact. */
internal fun writeIndexArtifact(
    manifest: WorkspaceIndexManifest,
    container: AdmittedContainer,
    files: List<Path>,
    project: IndexProjectFiles?,
    output: Path,
): IndexArtifactWrite {
    val partial =
        try {
            Files.createTempFile(output.parent, ".${output.fileName}.", ".partial")
        } catch (_: IOException) {
            return IndexArtifactWrite.UNWRITABLE
        }
    return try {
        ZipOutputStream(BufferedOutputStream(Files.newOutputStream(partial))).use { zip ->
            zip.putNextEntry(ZipEntry(WorkspaceIndexManifest.ENTRY))
            zip.write(containerJson.encodeToString(manifest).toByteArray())
            zip.closeEntry()
            if (!writeIndexStorage(container, files, zip)) return IndexArtifactWrite.RECORDS_UNAVAILABLE
            project?.names?.forEach { name ->
                zip.putNextEntry(ZipEntry("system/$name"))
                project.write(name, zip)
                zip.closeEntry()
            }
        }
        Files.move(partial, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        IndexArtifactWrite.WRITTEN
    } catch (_: IOException) {
        IndexArtifactWrite.UNWRITABLE
    } finally {
        Files.deleteIfExists(partial)
    }
}

private fun writeIndexStorage(container: AdmittedContainer, files: List<Path>, zip: ZipOutputStream): Boolean {
    val system = container.state.resolve("system")
    for (path in files) {
        val name = system.relativize(path).joinToString("/")
        when {
            name.startsWith(VFS_CONTENT) -> continue
            name == VFS_RECORDS -> {
                val ready =
                    withDetachedRecords(container, system) { copy ->
                        writeStorageEntry(zip, name, copy.resolve(RECORDS_FILE))
                        writeLibraryStamps(container, copy, zip)
                    }
                if (!ready) return false
            }
            else -> writeStorageEntry(zip, name, path)
        }
    }
    return true
}

internal fun writeStorageFile(zip: ZipOutputStream, name: String, path: Path) {
    zip.putNextEntry(ZipEntry(name))
    Files.newInputStream(path, NOFOLLOW_LINKS).use { it.copyTo(zip) }
    zip.closeEntry()
}

/** Writes one selected path of `system` as a directory entry or a file entry with its bytes. */
private fun writeStorageEntry(zip: ZipOutputStream, relative: String, path: Path) {
    val name = "system/$relative"
    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
        zip.putNextEntry(ZipEntry("$name/"))
    } else {
        zip.putNextEntry(ZipEntry(name))
        Files.newInputStream(path, NOFOLLOW_LINKS).use { it.copyTo(zip) }
    }
    zip.closeEntry()
}

/**
 * Original v1 snapshots can still serve old source bytes when a new checkout preserves file stamps. Apply the same
 * repair as export only to the new workspace's private copy. A failed repair must discard the whole transferred seed.
 */
internal fun refreshLegacyIndex(container: AdmittedContainer, system: Path): Boolean {
    if (Files.notExists(system.resolve(VFS_CONTENT), NOFOLLOW_LINKS)) return true
    return withDetachedRecords(container, system) { copy ->
        Files.move(copy.resolve(RECORDS_FILE), system.resolve(VFS_RECORDS), StandardCopyOption.REPLACE_EXISTING)
        Files.newDirectoryStream(system.resolve("caches"), "content.dat*").use { entries ->
            entries.forEach(Files::delete)
        }
        true
    }
}

/** Never ship the VFS content store. The matching IDE must clear its references in a copy of the file table. */
internal fun withDetachedRecords(
    container: AdmittedContainer,
    system: Path,
    scratch: Path = system,
    use: (Path) -> Boolean,
): Boolean =
    withRecordsCopy(container.runtime, system, scratch) { copy ->
        val detached =
            runRecordsTool(
                container.runtime,
                container.home,
                DETACH_TOOL,
                listOf(copy.toString(), container.workspace.toString()),
            )
        detached is ProcessObservation.Exited && detached.code == 0 && use(copy)
    }

/** Gives [use] a private directory beneath [scratch] that holds copies of the VFS file and name tables. */
internal fun withRecordsCopy(
    runtime: AdmittedContainerRuntime,
    system: Path,
    scratch: Path = system,
    use: (Path) -> Boolean,
): Boolean {
    val source = system.resolve(VFS_RECORDS)
    if (java.io.File.pathSeparatorChar in runtime.root.toString()) return false
    val names = source.resolveSibling(NAMES_FILE)
    if (!Files.isRegularFile(names, NOFOLLOW_LINKS)) return false
    val copy = Files.createTempDirectory(scratch, "index-records-", privateDirectory)
    try {
        for (file in listOf(source, names)) {
            Files.newInputStream(file, NOFOLLOW_LINKS).use { Files.copy(it, copy.resolve(file.fileName)) }
        }
        return use(copy)
    } finally {
        Files.walk(copy).use { paths -> paths.sorted(Comparator.reverseOrder()).toList().forEach(Files::delete) }
    }
}

/**
 * The plugin's own libraries come first, as its class loader resolves them: the tools need its contract types and its
 * serialization version. The IDE's libraries then supply the platform storage classes.
 */
private fun recordsToolClasspath(runtime: AdmittedContainerRuntime): String =
    listOf(runtime.plugins.resolve("kast-ide-hosted/lib/*"), runtime.home.resolve("lib/*"))
        .joinToString(java.io.File.pathSeparator)

/** Runs one storage tool of the installed Host plugin with the IDE's libraries and none of the caller's options. */
internal fun runRecordsTool(
    runtime: AdmittedContainerRuntime,
    home: Path,
    tool: String,
    arguments: List<String>,
    seconds: Long = DETACH_SECONDS,
): ProcessObservation {
    val command =
        listOf(
            runtime.root.resolve(runtime.manifest.platform.javaHome).resolve("bin/java").toString(),
            "-cp",
            recordsToolClasspath(runtime),
            tool,
        ) + arguments
    // A standalone storage operation needs no inherited Gradle credentials or JVM option variables.
    val child = ProcessBuilder(command)
    child.environment().keys.retainAll(setOf("LANG", "LC_ALL", "LC_CTYPE"))
    child.environment()["HOME"] = home.toString()
    return runBounded(child, seconds)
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
    } catch (_: IllegalArgumentException) {
        Refinement.Rejected(IndexArtifactDefect.ENTRY_REJECTED)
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

/** Writes each admitted entry beneath the private `system` directory of a staged snapshot. */
internal fun extractIndexStorage(
    zip: ZipInputStream,
    system: Path,
    manifest: AdmittedIndexManifest,
): Refinement<ArtifactLibraryStamps, IndexExtraction> {
    val staging = system.parent
    var stamps: ArtifactLibraryStamps = ArtifactLibraryStamps.Absent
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
        stamps =
            when (val step = extractArtifactEntry(zip, staging, entry, manifest, stamps)) {
                is Refinement.Rejected -> return Refinement.Rejected(step.failure)
                is Refinement.Refined -> step.value
            }
    }
    return when (val verified = verifyIndexStorage(system, manifest)) {
        is Refinement.Rejected -> verified
        is Refinement.Refined -> Refinement.Refined(stamps)
    }
}

/** Extracts one storage entry or reads the stamp table, and returns the artifact's stamp table so far. */
private fun extractArtifactEntry(
    zip: ZipInputStream,
    staging: Path,
    entry: ZipEntry,
    manifest: AdmittedIndexManifest,
    stamps: ArtifactLibraryStamps,
): Refinement<ArtifactLibraryStamps, IndexExtraction> {
    if (entry.name == GradleLibraryStamps.ENTRY)
        return when (val read = readStampEntry(zip, stamps)) {
            is Refinement.Rejected -> Refinement.Rejected(IndexExtraction.Defect(read.failure))
            is Refinement.Refined -> Refinement.Refined(read.value)
        }
    return when (val extracted = extractEntry(zip, staging, entry, manifest.layout)) {
        is Refinement.Rejected -> Refinement.Rejected(extracted.failure)
        is Refinement.Refined -> Refinement.Refined(stamps)
    }
}

private fun verifyIndexStorage(system: Path, manifest: AdmittedIndexManifest): Refinement<Unit, IndexExtraction> {
    if (manifest.layout != null && manifest.layout.verified(system, manifest.source.project) == null)
        return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.STORAGE_INCOMPLETE))
    return if (WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) })
        Refinement.Refined(Unit)
    else Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.STORAGE_INCOMPLETE))
}

/** Admit each entry once before writing it beneath the staging directory. */
private fun extractEntry(
    zip: ZipInputStream,
    staging: Path,
    entry: ZipEntry,
    layout: IndexProjectLayout?,
): Refinement<Unit, IndexExtraction> {
    val admitted =
        when (val path = IndexEntryPath.admit(entry.name, layout)) {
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
        fun admit(name: String, project: IndexProjectLayout?): Refinement<IndexEntryPath, IndexArtifactDefect> {
            val directory = name.endsWith("/")
            val segments = name.removeSuffix("/").split('/')
            val relative = name.removePrefix("system/")
            // Legacy index-only files can still contain the original VFS content store.
            val valid =
                segments.size >= 2 &&
                    segments[0] == "system" &&
                    (project == null || !relative.startsWith(VFS_CONTENT)) &&
                    (segments[1] in WORKSPACE_SEED_STORAGE || (!directory && project?.accepts(relative) == true)) &&
                    segments.all(::plainName)
            return if (valid) Refinement.Refined(IndexEntryPath(segments, directory))
            else Refinement.Rejected(IndexArtifactDefect.ENTRY_REJECTED)
        }

        fun plainName(name: String) =
            name.isNotEmpty() && name != "." && name != ".." && '\\' !in name && '\u0000' !in name
    }
}

private val privateDirectory = PosixFilePermissions.asFileAttribute(containerDirectoryMode)
private val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
internal const val VFS_RECORDS = "caches/records.dat"
internal const val RECORDS_FILE = "records.dat"
private const val NAMES_FILE = "names.dat"
private const val DETACH_TOOL = "io.github.amichne.kast.runtime.hosted.lifecycle.WorkspaceIndexRecords"
private const val DETACH_SECONDS = 8L
internal const val VFS_CONTENT = "caches/content.dat"
private const val MAXIMUM_MANIFEST_BYTES = 64 * 1024
private const val COPY_BUFFER_BYTES = 64 * 1024
