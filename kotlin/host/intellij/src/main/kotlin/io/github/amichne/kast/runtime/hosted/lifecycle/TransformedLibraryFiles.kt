package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.gradle.ImportedLibrary
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFile
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFileAdmission
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.CheckoutFailure
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.HexFormat

/** Why the libraries of an archived model do not serve this checkout. An import writes its own. */
internal enum class LibraryRestoreFailure {
    /** The archive has a library that its model does not name, or has one twice. */
    OUTSIDE_MODEL,

    /** This machine lacks another library of the model, and only an import can supply it. */
    LIBRARY_ABSENT,

    /** The checkout has another file under the name of a library. */
    DIFFERENT_FILE,

    /** A link or a file takes the place of a directory. */
    DIRECTORY_REPLACED,

    /** The copy beside the model is absent or has another content. */
    COPY_DAMAGED,
    UNWRITABLE,
}

/**
 * The klibs that the Kotlin Gradle plugin extracts into [checkout] during an import, and their copy in [kept], which is
 * private to the Host. These are the only files that Kast writes into a checkout without a request to edit it. Each is
 * one that the skipped import would write.
 */
internal class TransformedLibraryFiles(private val checkout: Path, private val kept: Path) {
    private val extracted = checkout.resolve(ImportedLibrary.CHECKOUT_DIRECTORY)

    /**
     * Copies the [libraries] of the model that the import wrote into the checkout. A copy of an earlier import can
     * stay, and only a name in the returned record belongs to the model.
     */
    fun keep(libraries: Sequence<Path>): Refinement<List<ImportedLibrary>, CheckoutFailure> =
        try {
            Refinement.Refined(libraries.filter { it.parent == extracted }.flatMap(::keep).toList())
        } catch (_: IOException) {
            Refinement.Rejected(CheckoutFailure.UNREADABLE)
        }

    private fun keep(library: Path): List<ImportedLibrary> =
        when (val admitted = ImportedLibraryFile.parse(library.fileName.toString())) {
            // The model then names a file that no archive has, and its consumer imports.
            ImportedLibraryFileAdmission.OtherFile -> emptyList()
            is ImportedLibraryFileAdmission.Admitted -> {
                val modified = Files.getLastModifiedTime(library, NOFOLLOW_LINKS).toMillis()
                val content = content(library)
                Files.createDirectories(kept)
                Files.write(kept.resolve(admitted.file.name), content, CREATE, TRUNCATE_EXISTING, WRITE, NOFOLLOW_LINKS)
                listOf(ImportedLibrary(file = admitted.file, sha256 = digest(content), modifiedMillis = modified))
            }
        }

    /**
     * Writes the absent [libraries] of an archive into the checkout and returns them. Before it writes the first, it
     * decides about each one and about all others that the [model] names, because an import does not replace a file
     * that is present. It follows no link and replaces no file.
     */
    fun restore(
        libraries: List<ImportedLibrary>,
        model: ModelLibraries,
    ): Refinement<List<Path>, LibraryRestoreFailure> =
        try {
            val supplied = libraries.map(::extracted).toSet()
            when {
                supplied.size != libraries.size || !model.imported.containsAll(supplied) ->
                    rejected(LibraryRestoreFailure.OUTSIDE_MODEL)
                !model.external.all(Files::isReadable) || !(model.imported - supplied).all(::isReadableFile) ->
                    rejected(LibraryRestoreFailure.LIBRARY_ABSENT)
                libraries.isEmpty() -> Refinement.Refined(emptyList())
                !directories().all(::isDirectoryOrAbsent) -> rejected(LibraryRestoreFailure.DIRECTORY_REPLACED)
                else -> {
                    val (present, absent) = libraries.partition { Files.exists(extracted(it), NOFOLLOW_LINKS) }
                    when {
                        !present.all { it.isIn(extracted) } -> rejected(LibraryRestoreFailure.DIFFERENT_FILE)
                        !absent.all { it.isIn(kept) } -> rejected(LibraryRestoreFailure.COPY_DAMAGED)
                        else -> Refinement.Refined(absent.map(::write))
                    }
                }
            }
        } catch (_: IOException) {
            rejected(LibraryRestoreFailure.UNWRITABLE)
        }

    private fun rejected(failure: LibraryRestoreFailure) = Refinement.Rejected(failure)

    private fun extracted(library: ImportedLibrary): Path = extracted.resolve(library.file.name)

    /** The directories between the checkout and the libraries. */
    private fun directories(): Sequence<Path> = generateSequence(extracted) { it.parent }.takeWhile { it != checkout }

    private fun isReadableFile(path: Path): Boolean = Files.isRegularFile(path) && Files.isReadable(path)

    private fun isDirectoryOrAbsent(path: Path): Boolean =
        Files.isDirectory(path, NOFOLLOW_LINKS) || Files.notExists(path, NOFOLLOW_LINKS)

    private fun ImportedLibrary.isIn(directory: Path): Boolean {
        val file = directory.resolve(file.name)
        return Files.isRegularFile(file, NOFOLLOW_LINKS) && digest(content(file)) == sha256
    }

    /** The name appears only when the content and the time are complete, because a later start trusts its presence. */
    private fun write(library: ImportedLibrary): Path {
        Files.createDirectories(extracted)
        val staged = Files.createTempFile(extracted, STAGED, null)
        try {
            // A copy between two paths would keep the private mode of the archive. An import uses the default mode.
            Files.newInputStream(kept.resolve(library.file.name), NOFOLLOW_LINKS).use {
                Files.copy(it, staged, REPLACE_EXISTING)
            }
            Files.setLastModifiedTime(staged, FileTime.fromMillis(library.modifiedMillis))
            // Without REPLACE_EXISTING, a file that appeared since the comparison stays.
            return Files.move(staged, extracted(library))
        } finally {
            Files.deleteIfExists(staged)
        }
    }

    private fun content(file: Path): ByteArray =
        Files.newInputStream(file, NOFOLLOW_LINKS)
            .use { it.readNBytes(MAXIMUM_BYTES + 1) }
            .also { if (it.size > MAXIMUM_BYTES) throw IOException("A library is too large") }

    private fun digest(content: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))

    private companion object {
        const val STAGED = ".kast-"
        const val MAXIMUM_BYTES = 256 shl 20
    }
}
