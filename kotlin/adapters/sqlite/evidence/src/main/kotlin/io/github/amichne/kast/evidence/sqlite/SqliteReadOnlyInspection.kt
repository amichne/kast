package io.github.amichne.kast.evidence.sqlite

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

private const val MAXIMUM_DATABASE_BYTES = 64L * 1024 * 1024

/** One mapping from a storage failure to its finite reason for each read-only inspection. */
internal inline fun <T> inspectStorage(
    rejected: (SqliteMutationStateInspectionFailure) -> T,
    inspection: () -> T,
): T =
    try {
        inspection()
    } catch (failure: InspectionRejected) {
        rejected(failure.failure)
    } catch (_: SQLException) {
        rejected(SqliteMutationStateInspectionFailure.STORAGE_UNAVAILABLE)
    } catch (_: java.io.IOException) {
        rejected(SqliteMutationStateInspectionFailure.STORAGE_UNAVAILABLE)
    } catch (_: SecurityException) {
        rejected(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    } catch (_: ReflectiveOperationException) {
        rejected(SqliteMutationStateInspectionFailure.STORAGE_UNAVAILABLE)
    } catch (_: LinkageError) {
        rejected(SqliteMutationStateInspectionFailure.STORAGE_UNAVAILABLE)
    }

/** Whether committed pages exist outside the database file, as after a Host that stopped during a commit. */
internal enum class StoredWal {
    NONE,
    CONTENT,
}

/**
 * Opens [database] for one read transaction. Without WAL content, `immutable` avoids even shared-memory writes. It also
 * ignores WAL, so a database with WAL content opens beside the WAL files that exist already.
 */
internal inline fun <T> readDatabase(database: Path, wal: StoredWal, read: (Connection) -> T): T {
    ensureSqliteDriver()
    val access =
        when (wal) {
            StoredWal.NONE -> "mode=ro&immutable=1"
            StoredWal.CONTENT -> "mode=ro"
        }
    return DriverManager.getConnection("jdbc:sqlite:${database.toUri().toASCIIString()}?$access").use { connection ->
        connection.createStatement().use { it.execute("PRAGMA query_only = ON") }
        connection.autoCommit = false
        read(connection)
    }
}

internal fun inspectDatabasePath(database: Path): String {
    val workspaceDigest =
        database.parent?.fileName?.toString() ?: reject(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    if (!workspaceDigest.matches(Regex("[0-9a-f]{64}"))) reject(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    if (!database.isAbsolute || database.normalize() != database)
        reject(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    if (!Files.isRegularFile(database, NOFOLLOW_LINKS) || database.toRealPath() != database)
        reject(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    if (Files.size(database) > MAXIMUM_DATABASE_BYTES) reject(SqliteMutationStateInspectionFailure.CAPACITY_EXCEEDED)
    return workspaceDigest
}

internal fun storedWal(database: Path): StoredWal {
    val wal = database.resolveSibling("${database.fileName}-wal")
    if (!Files.exists(wal, NOFOLLOW_LINKS)) return StoredWal.NONE
    if (!Files.isRegularFile(wal, NOFOLLOW_LINKS)) reject(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    return if (Files.size(wal) == 0L) StoredWal.NONE else StoredWal.CONTENT
}

// Private filesystem/JDBC effect control flow; the public failure protocol remains closed data.
internal class InspectionRejected(val failure: SqliteMutationStateInspectionFailure) : RuntimeException()

internal fun reject(failure: SqliteMutationStateInspectionFailure): Nothing = throw InspectionRejected(failure)
