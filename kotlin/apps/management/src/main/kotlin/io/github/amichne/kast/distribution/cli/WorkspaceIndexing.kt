package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BASELINE_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.baseline.BaselineIndexing
import io.github.amichne.kast.distribution.contract.baseline.BaselineObstacle
import io.github.amichne.kast.distribution.contract.baseline.BaselineScan
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.distribution.contract.gradle.UncomparedNames
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.streams.asSequence
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The part of IntelliJ's own indexing record that Kast reads. A scan lists each provider with the files that it saw and
 * those that it queued. IntelliJ writes other records of the same form for work that had no scan.
 */
@Serializable private data class IndexingDiagnostic(val projectIndexingActivityHistory: IndexingHistory)

@Serializable private data class IndexingHistory(val scanningStatistics: List<IndexingProvider> = emptyList())

@Serializable
private data class IndexingProvider(
    val providerName: String,
    val numberOfScannedFiles: Long,
    val numberOfFilesForIndexing: Long,
    /** Addresses of the files or directories that the provider reads. The Host's launch options ask for them. */
    val roots: List<String> = emptyList(),
)

private val diagnosticJson = Json { ignoreUnknownKeys = true }

/**
 * Sums every scan in the directory [log] of a Host, and reads its decisions about the Gradle model. A workspace that
 * never indexed has no scan, and that is not an empty queue.
 */
internal fun readIndexing(log: Path, checkout: CheckoutFiles): BaselineIndexing {
    val scanning = log.resolve("indexing-diagnostic")
    val records =
        if (Files.isDirectory(scanning, NOFOLLOW_LINKS)) Files.walk(scanning).use(::diagnostics) else emptyList()
    val scans = records.map(::scannedProviders)
    val providers = scans.filterNotNull().flatten()
    val (own, library) =
        providers.filter { it.providerName.startsWith("Library ") }.partition { checkout.holdsAll(it.roots) }
    val jdk = providers.filter { it.providerName.startsWith("JDK ") }
    // IntelliJ also names providers after its own states, such as the files that a restart found dirty.
    val unknown =
        providers
            .filter { provider -> provider.numberOfFilesForIndexing > 0 }
            .map { it.providerName }
            .filter { name -> KNOWN_PROVIDERS.none(name::startsWith) }
    return BaselineIndexing(
        schemaVersion = BASELINE_SCHEMA_VERSION,
        scans = scans.count { !it.isNullOrEmpty() },
        unread = scans.count { it == null },
        library = library.total(),
        checkoutLibrary = own.total(),
        jdk = jdk.total(),
        queued =
            (library + jdk)
                .filter { it.numberOfFilesForIndexing > 0 }
                .sortedByDescending { it.numberOfFilesForIndexing }
                .take(MAXIMUM_NAMED_PROVIDERS)
                .map { "${it.numberOfFilesForIndexing} files: ${it.providerName}" },
        unknown = unknown.distinct().take(MAXIMUM_NAMED_PROVIDERS),
        obstacles =
            BaselineObstacle.entries.filter { obstacle -> providers.any { obstacle.library in it.providerName } },
        modelReuse = modelReuse(log.resolve("idea.log")),
        uncompared = UncomparedNames.all,
    )
}

/**
 * The files that belong to one checkout. The Kotlin Multiplatform import writes libraries there, under `.kotlin`, on
 * each machine, so no baseline can supply them. A Gradle home or a store within the checkout is not a part of it.
 */
internal class CheckoutFiles(private val root: Path, foreign: List<Path>) {
    private val real = realPath(root)
    private val foreign = foreign.flatMap { listOfNotNull(it.normalize(), realPath(it)) }

    /** True only when [roots] names at least one place and the checkout holds each of them, after symbolic links. */
    fun holdsAll(roots: List<String>): Boolean = roots.isNotEmpty() && roots.all(::holds)

    private fun holds(address: String): Boolean {
        val path = located(address)?.normalize()
        val target = path?.let(::realPath)
        // A link in the Gradle home can lead into the checkout, so the address counts as well as its target.
        return real != null &&
            target != null &&
            target.startsWith(real) &&
            foreign.none { path.startsWith(it) || target.startsWith(it) }
    }

    /** IntelliJ writes a directory of the project relative to [PROJECT_ROOT], and an archive with the end `!/`. */
    private fun located(address: String): Path? =
        try {
            when {
                address.startsWith(JAR) -> root.fileSystem.getPath(address.removePrefix(JAR).substringBefore("!/"))
                address.startsWith(FILE) -> root.fileSystem.getPath(address.removePrefix(FILE))
                address.startsWith(PROJECT_ROOT) -> root.resolve(address.removePrefix(PROJECT_ROOT).removePrefix("/"))
                else -> null
            }
        } catch (_: InvalidPathException) {
            null
        }

    private fun realPath(path: Path): Path? =
        try {
            path.toRealPath()
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val JAR = "jar://"
        const val FILE = "file://"
        const val PROJECT_ROOT = "<project root>"
    }
}

private fun diagnostics(paths: java.util.stream.Stream<Path>): List<Path> =
    paths
        .asSequence()
        .filter { it.fileName.toString().startsWith("diagnostic-") && it.fileName.toString().endsWith(".json") }
        .toList()

private fun List<IndexingProvider>.total() =
    BaselineScan(size, sumOf { it.numberOfScannedFiles }, sumOf { it.numberOfFilesForIndexing })

/** A log can hold text of any encoding, and each character of a decision is one byte. */
private fun modelReuse(log: Path): List<ManagedImportReuse> =
    if (Files.isRegularFile(log, NOFOLLOW_LINKS))
        Files.newBufferedReader(log, Charsets.ISO_8859_1).useLines { lines ->
            ManagedImportReuse.decisions(lines).take(MAXIMUM_DECISIONS).toList()
        }
    else emptyList()

/** Null means that the record could not be read. */
private fun scannedProviders(record: Path): List<IndexingProvider>? =
    try {
        diagnosticJson
            .decodeFromString<IndexingDiagnostic>(Files.readString(record))
            .projectIndexingActivityHistory
            .scanningStatistics
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

/**
 * IntelliJ's names for a dependency, the JDK, the checkout's own sources, and the files of the IDE itself. Work under
 * any other name is unknown, so files that it queues can be those that a baseline should have saved.
 */
private val KNOWN_PROVIDERS = listOf("Library ", "JDK ", "Module ", "Indexable set contributor ")

/** A part of the name that IntelliJ gives to each library of this kind, whatever the kind of its provider is. */
private val BaselineObstacle.library: String
    get() =
        when (this) {
            BaselineObstacle.KOTLIN_NATIVE -> "org.jetbrains.kotlin.native."
        }

private const val MAXIMUM_NAMED_PROVIDERS = 10
private const val MAXIMUM_DECISIONS = 10
