package io.github.amichne.kast.evidence.sqlite

import java.sql.ResultSet

/** Non-STRICT SQLite columns can hold text, blobs or fractional values even with INTEGER affinity. */
internal sealed interface StoredInteger {
    data class Exact(val value: Long) : StoredInteger

    data object Invalid : StoredInteger
}

/** JDBC getLong coerces non-integral values, and getInt also truncates valid 64-bit integers. */
internal fun ResultSet.storedInteger(column: String): StoredInteger =
    when (val stored = getObject(column)) {
        is Int -> StoredInteger.Exact(stored.toLong())
        is Long -> StoredInteger.Exact(stored)
        else -> StoredInteger.Invalid
    }
