package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BASELINE_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.baseline.BaselineIndexing
import io.github.amichne.kast.distribution.contract.baseline.BaselineScan
import java.io.IOException
import java.nio.file.Files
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
)

private val diagnosticJson = Json { ignoreUnknownKeys = true }

/** Sums every scan beneath [log]. A workspace that never indexed has no scan, and that is not an empty queue. */
internal fun readIndexing(log: Path): BaselineIndexing {
    val records = if (Files.isDirectory(log, NOFOLLOW_LINKS)) Files.walk(log).use(::diagnostics) else emptyList()
    val scans = records.map(::scannedProviders)
    val providers = scans.filterNotNull().flatten()
    val library = providers.filter { it.providerName.startsWith("Library ") }
    val jdk = providers.filter { it.providerName.startsWith("JDK ") }
    val unknown = providers.map { it.providerName }.filter { name -> KNOWN_PROVIDERS.none(name::startsWith) }
    return BaselineIndexing(
        schemaVersion = BASELINE_SCHEMA_VERSION,
        scans = scans.count { !it.isNullOrEmpty() },
        unread = scans.count { it == null },
        library = library.total(),
        jdk = jdk.total(),
        queued =
            (library + jdk)
                .filter { it.numberOfFilesForIndexing > 0 }
                .sortedByDescending { it.numberOfFilesForIndexing }
                .take(MAXIMUM_NAMED_PROVIDERS)
                .map { "${it.numberOfFilesForIndexing} files: ${it.providerName}" },
        unknown = unknown.distinct().take(MAXIMUM_NAMED_PROVIDERS),
    )
}

private fun diagnostics(paths: java.util.stream.Stream<Path>): List<Path> =
    paths
        .asSequence()
        .filter { it.fileName.toString().startsWith("diagnostic-") && it.fileName.toString().endsWith(".json") }
        .toList()

private fun List<IndexingProvider>.total() =
    BaselineScan(size, sumOf { it.numberOfScannedFiles }, sumOf { it.numberOfFilesForIndexing })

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
 * any other name is unknown, so it can hide files that a baseline should have saved.
 */
private val KNOWN_PROVIDERS = listOf("Library ", "JDK ", "Module ", "Indexable set contributor ")

private const val MAXIMUM_NAMED_PROVIDERS = 10
