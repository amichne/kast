package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorage
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorage.NULL_ID
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorageFactory
import com.intellij.platform.util.io.storages.enumerator.DurableStringEnumerator
import io.github.amichne.kast.distribution.contract.GradleLibraryContentTimes
import io.github.amichne.kast.distribution.contract.GradleLibraryFile
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRecording
import io.github.amichne.kast.distribution.contract.GradleLibraryStampRestoration
import io.github.amichne.kast.distribution.contract.GradleLibraryStamps
import io.github.amichne.kast.distribution.contract.libraryContentTime
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.json.Json

/**
 * Operates only on a private copy of a stopped Host's VFS records, with the IDE's own storage implementation. IntelliJ
 * treats an archive as changed when its modification time differs from the VFS record, and then indexes it again. Two
 * machines rarely give the same Gradle cache file the same time. Export records the digest of each archive that still
 * matches its record. Import compares those digests with the recipient's files and gives a matching record the
 * recipient's time. Different bytes keep the producer's time, so IntelliJ still sees the change. A baseline packs files
 * with a time that their bytes give, and its records must have that time too. The Gradle home itself is only read.
 */
internal object WorkspaceLibraryStamps {
    /**
     * `record COPY GRADLE_HOME` or `restore COPY GRADLE_HOME`, with the table at `COPY/kast-library-stamps.json`.
     * `content COPY GRADLE_HOME DIRECTORY...` names directories beneath the Gradle home. Prints the counts as JSON.
     */
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size >= ARGUMENT_COUNT)
        val mode = requireNotNull(StampMode.entries.firstOrNull { it.argument == args[0] })
        val directories = args.drop(ARGUMENT_COUNT)
        require(directories.isNotEmpty() == (mode == StampMode.CONTENT) && directories.all(::plainRelative))
        val copy = ManagedHeadlessHost.canonical(args[1])
        val gradleHome = ManagedHeadlessHost.canonical(args[2])
        require(copy.fileName.toString().startsWith("index-records-"))
        // The table lives only in the private copy, beside the records it describes.
        val table = copy.resolve(GradleLibraryStamps.ENTRY)
        val records = copy.resolve("records.dat")
        val names = copy.resolve("names.dat")
        require(Files.isRegularFile(records, NOFOLLOW_LINKS) && Files.isRegularFile(names, NOFOLLOW_LINKS))
        val report =
            when (mode) {
                StampMode.RECORD -> json.encodeToString(record(records, names, gradleHome, table))
                StampMode.RESTORE -> json.encodeToString(restore(records, names, gradleHome, table))
                StampMode.CONTENT -> json.encodeToString(content(records, names, gradleHome, directories))
            }
        println(report)
    }

    private fun record(records: Path, names: Path, gradleHome: Path, table: Path): GradleLibraryStampRecording {
        val files = mutableListOf<GradleLibraryFile>()
        var stale = 0
        archives(records, names, gradleHome) { relative, storage, id ->
            val file = gradleHome.resolve(relative)
            val observed = observe(file)
            if (observed == null || !observed.matches(storage, id)) {
                stale++
                return@archives
            }
            val digest = digest(file, observed)
            if (digest == null) stale++ else files.add(GradleLibraryFile(relative, observed.bytes, digest))
        }
        require(files.size <= GradleLibraryStamps.MAXIMUM_FILES)
        val encoded = json.encodeToString(GradleLibraryStamps(files.sortedBy { it.path })).toByteArray()
        require(encoded.size <= GradleLibraryStamps.MAXIMUM_BYTES)
        Files.write(table, encoded, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        return GradleLibraryStampRecording(files.size, stale)
    }

    private fun restore(records: Path, names: Path, gradleHome: Path, table: Path): GradleLibraryStampRestoration {
        require(Files.size(table) <= GradleLibraryStamps.MAXIMUM_BYTES)
        val stamps = json.decodeFromString<GradleLibraryStamps>(Files.readString(table))
        require(stamps.schemaVersion == GradleLibraryStamps.SCHEMA_VERSION)
        require(stamps.files.size <= GradleLibraryStamps.MAXIMUM_FILES)
        require(stamps.files.all { plainRelative(it.path) && it.bytes >= 0 && sha256Text.matches(it.sha256) })
        val expected = stamps.files.associateBy { it.path }
        require(expected.size == stamps.files.size)
        var restored = 0
        var current = 0
        var changed = 0
        var absent = 0
        archives(records, names, gradleHome) { relative, storage, id ->
            val stamp = expected[relative] ?: return@archives
            val file = gradleHome.resolve(relative)
            val observed = observe(file)
            when {
                observed == null -> absent++
                observed.bytes != stamp.bytes || storage.getLength(id) != stamp.bytes -> changed++
                storage.getTimestamp(id) == observed.modified -> current++
                // A null digest means the file changed while it was read.
                digest(file, observed) != stamp.sha256 -> changed++
                else -> {
                    storage.setTimestamp(id, observed.modified)
                    check(storage.getTimestamp(id) == observed.modified)
                    restored++
                }
            }
        }
        return GradleLibraryStampRestoration(restored, current, changed, absent)
    }

    /**
     * Gives the record of each file beneath [directories] the time that the bytes of the file give. A file that differs
     * from its record keeps the time of the record, so IntelliJ still sees the change.
     */
    private fun content(
        records: Path,
        names: Path,
        gradleHome: Path,
        directories: List<String>,
    ): GradleLibraryContentTimes {
        val outcomes = mutableListOf<ContentTime>()
        files(records, names, gradleHome) { relative, storage, id ->
            if (directories.any { relative.startsWith("$it/") })
                outcomes.add(storage.settle(id, gradleHome.resolve(relative)))
        }
        return GradleLibraryContentTimes(
            settled = outcomes.count { it == ContentTime.SETTLED },
            stale = outcomes.count { it == ContentTime.STALE },
        )
    }

    private fun PersistentFSRecordsStorage.settle(id: Int, file: Path): ContentTime {
        if (Files.isDirectory(file, NOFOLLOW_LINKS)) return ContentTime.DIRECTORY
        val digest =
            observe(file)?.takeIf { it.matches(this, id) }?.let { digest(file, it) } ?: return ContentTime.STALE
        val time = libraryContentTime(digest).toMillis()
        setTimestamp(id, time)
        check(getTimestamp(id) == time)
        return ContentTime.SETTLED
    }

    private enum class ContentTime {
        SETTLED,
        STALE,

        /** It has no bytes, and IntelliJ compares only its entries. */
        DIRECTORY,
    }

    /** Visits each VFS file record beneath [gradleHome] whose name is that of an archive IntelliJ can index. */
    private fun archives(
        records: Path,
        names: Path,
        gradleHome: Path,
        visit: (String, PersistentFSRecordsStorage, Int) -> Unit,
    ) =
        files(records, names, gradleHome) { relative, storage, id ->
            if (ARCHIVE_SUFFIXES.any { relative.endsWith(it, ignoreCase = true) }) visit(relative, storage, id)
        }

    /** Visits each VFS record beneath [gradleHome]. */
    private fun files(
        records: Path,
        names: Path,
        gradleHome: Path,
        visit: (String, PersistentFSRecordsStorage, Int) -> Unit,
    ) {
        DurableStringEnumerator.open(names).use { table ->
            val path = (listOf(gradleHome.root.toString()) + gradleHome.map(Path::toString)).map(table::tryEnumerate)
            PersistentFSRecordsStorageFactory.storageImplementation().open(records).use { storage ->
                check(storage.wasClosedProperly())
                storage.visitFiles(path.reversed(), table) { relative, id -> visit(relative, storage, id) }
            }
        }
    }

    /** Visits each record beneath the record whose reversed name ids are [home]. */
    private fun PersistentFSRecordsStorage.visitFiles(
        home: List<Int>,
        table: DurableStringEnumerator,
        visit: (String, Int) -> Unit,
    ) {
        val ids = 1..maxAllocatedID()
        val root = ids.firstOrNull { matches(it, home) } ?: return
        for (id in ids) relativePath(id, root, table)?.let { visit(it, id) }
    }

    /** The `/`-separated path beneath [home] of a record, or null for a record that lies elsewhere. */
    private fun PersistentFSRecordsStorage.relativePath(id: Int, home: Int, table: DurableStringEnumerator): String? {
        val nameIds = relativeNames(id, home) ?: return null
        // A record whose name the table cannot resolve has no path to compare.
        val relative = nameIds.mapNotNull { table.valueOf(it) }
        return if (relative.size == nameIds.size) relative.joinToString("/") else null
    }

    /** The name ids from beneath [home] to [id], or null when [id] lies elsewhere. */
    private fun PersistentFSRecordsStorage.relativeNames(id: Int, home: Int): List<Int>? {
        if (id == home) return null
        val reversed = mutableListOf<Int>()
        var current = id
        while (current != NULL_ID) {
            if (current == home) return reversed.reversed()
            reversed.add(getNameId(current))
            current = getParent(current)
        }
        return null
    }

    private fun PersistentFSRecordsStorage.matches(id: Int, path: List<Int>): Boolean {
        var current = id
        for (name in path) {
            if (current == NULL_ID || getNameId(current) != name) return false
            current = getParent(current)
        }
        return current == NULL_ID
    }

    /** The attributes IntelliJ compares, in its units. Null for anything but a regular file. */
    private fun observe(file: Path): Observed? {
        val attributes =
            try {
                Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: java.io.IOException) {
                return null
            }
        if (!attributes.isRegularFile) return null
        return Observed(attributes.size(), attributes.lastModifiedTime().toMillis())
    }

    private data class Observed(val bytes: Long, val modified: Long) {
        fun matches(storage: PersistentFSRecordsStorage, id: Int): Boolean =
            storage.getLength(id) == bytes && storage.getTimestamp(id) == modified
    }

    /** The SHA-256 of [file], or null when it changed while it was read. */
    private fun digest(file: Path, before: Observed): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteBuffer.allocate(BUFFER_BYTES)
        FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW_LINKS).use { channel ->
            while (channel.read(buffer.clear()) >= 0) digest.update(buffer.flip())
        }
        return if (observe(file) == before) HexFormat.of().formatHex(digest.digest()) else null
    }

    private fun plainRelative(path: String): Boolean =
        path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it && '\u0000' !in it }

    private enum class StampMode(val argument: String) {
        RECORD("record"),
        RESTORE("restore"),
        CONTENT("content"),
    }

    private val json = Json { encodeDefaults = true }
    private val sha256Text = Regex("[0-9a-f]{64}")
    private const val ARGUMENT_COUNT = 3
    private val ARCHIVE_SUFFIXES = listOf(".jar", ".zip")
    private const val BUFFER_BYTES = 1 shl 20
}
